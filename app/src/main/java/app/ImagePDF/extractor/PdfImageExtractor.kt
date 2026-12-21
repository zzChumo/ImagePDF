package app.ImagePDF.extractor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.ImageType
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class LogLevel {
    INFO,
    OK,
    WARN,
    ERROR,
    MUTED
}

data class LogEntry(
    val id: Long,
    val message: String,
    val level: LogLevel
)

data class FailedPdfInfo(
    val fileName: String,
    val error: String
)

data class ExtractionReport(
    val ok: Boolean,
    val cancelled: Boolean,
    val totalPdfs: Int,
    val successfulPdfs: Int,
    val failedPdfs: List<FailedPdfInfo>,
    val exportedImages: Int,
    val renderedPages: Int,
    val failedImages: Int,
    val warnings: List<String>,
    val outputDirLabel: String,
    val durationSeconds: Double
)

data class ExtractionProgress(
    val donePages: Int,
    val totalPages: Int,
    val currentFileName: String,
    val pageNumber: Int,
    val pageCount: Int,
    val jobIndex: Int,
    val jobTotal: Int
)

class PdfExtractorException(message: String, cause: Throwable? = null) : Exception(message, cause)
class PdfPasswordException(message: String = "文档密码错误", cause: Throwable? = null) : Exception(message, cause)

object PdfImageExtractor {
    private const val MAX_RENDER_SIDE = 6000f

    private data class PageJob(
        val file: SelectedPdfFile,
        val pageCount: Int
    )

    private data class ImageCandidate(
        val dedupKey: Any,
        val image: PDImageXObject
    )

    suspend fun extractAll(
        context: Context,
        pdfs: List<SelectedPdfFile>,
        password: String,
        stopFlag: AtomicBoolean,
        onLog: (String, LogLevel) -> Unit,
        onProgress: (ExtractionProgress) -> Unit,
        onPhase: (String) -> Unit
    ): ExtractionReport {
        if (!PDFBoxResourceLoader.isReady()) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }

        val startedNanos = System.nanoTime()
        val failedPdfs = mutableListOf<FailedPdfInfo>()
        val warnings = mutableListOf<String>()
        var successfulPdfs = 0
        var exportedImages = 0
        var renderedPages = 0
        var failedImages = 0
        var cancelled = false

        fun finalizeReport(): ExtractionReport {
            val durationSec = ((System.nanoTime() - startedNanos) / 1_000_000_000.0)
            val ok = pdfs.isNotEmpty() && !cancelled && failedPdfs.isEmpty() && failedImages == 0
            return ExtractionReport(
                ok = ok,
                cancelled = cancelled,
                totalPdfs = pdfs.size,
                successfulPdfs = successfulPdfs,
                failedPdfs = failedPdfs.toList(),
                exportedImages = exportedImages,
                renderedPages = renderedPages,
                failedImages = failedImages,
                warnings = warnings.toList(),
                outputDirLabel = OutputStorage.RELATIVE_OUTPUT_PATH,
                durationSeconds = durationSec
            )
        }

        if (pdfs.isEmpty()) {
            warnings += "未选择目标 PDF 文档"
            return finalizeReport()
        }

        val memSetting = MemoryUsageSetting.setupMixed(16L * 1024L * 1024L)
            .setTempDir(context.cacheDir)

        // 第一阶段：校验密码、读取页数，统计总进度。
        onPhase("校验文档密码与页数…")
        onLog("开始校验 ${pdfs.size} 个 PDF 文档的加密状态与页数…", LogLevel.INFO)

        val jobs = mutableListOf<PageJob>()
        for (pdf in pdfs) {
            coroutineContext.ensureActive()
            if (stopFlag.get()) {
                cancelled = true
                break
            }
            var doc: PDDocument? = null
            try {
                doc = openPdf(context, pdf.uri, password, memSetting)
                jobs += PageJob(pdf, doc.numberOfPages)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = when (e) {
                    is PdfPasswordException -> e.message ?: "文档密码错误"
                    else -> FilenameUtils.shortError(e)
                }
                failedPdfs += FailedPdfInfo(pdf.displayName, msg)
                onLog("✗ ${pdf.displayName}：$msg", LogLevel.ERROR)
            } finally {
                runCatching { doc?.close() }
            }
        }

        if (stopFlag.get()) {
            cancelled = true
            onLog("任务已取消。", LogLevel.WARN)
            return finalizeReport()
        }

        if (jobs.isEmpty()) {
            onLog("无可用 PDF 文档。", LogLevel.ERROR)
            return finalizeReport()
        }

        val totalPages = jobs.sumOf { it.pageCount }
        onLog(
            "校验完成：${jobs.size}/${pdfs.size} 个文档可用，共 $totalPages 页。",
            if (jobs.size == pdfs.size) LogLevel.OK else LogLevel.WARN
        )

        // 第二阶段：逐页提取图片。
        onPhase("初始化图像提取任务…")
        var donePages = 0
        val jobTotal = jobs.size

        for ((idx, job) in jobs.withIndex()) {
            coroutineContext.ensureActive()
            if (stopFlag.get()) {
                cancelled = true
                break
            }

            val jobIndex = idx + 1
            val pdf = job.file
            val pageCount = job.pageCount
            onLog("[$jobIndex/$jobTotal] ${pdf.displayName}（$pageCount 页）", LogLevel.INFO)

            var doc: PDDocument? = null
            var nativeRenderer: PdfRenderer? = null
            var nativePfd: ParcelFileDescriptor? = null
            var pdfImages = 0
            var pdfFailed = 0
            val errorsBefore = failedPdfs.size

            try {
                doc = openPdf(context, pdf.uri, password, memSetting)
                if (!doc.isEncrypted) {
                    runCatching {
                        val pfd = context.contentResolver.openFileDescriptor(pdf.uri, "r")
                        if (pfd != null) {
                            nativePfd = pfd
                            nativeRenderer = PdfRenderer(pfd)
                        }
                    }
                } else if (Build.VERSION.SDK_INT >= 35) {
                    runCatching {
                        val pfd = context.contentResolver.openFileDescriptor(pdf.uri, "r")
                        if (pfd != null) {
                            nativePfd = pfd
                            val params = android.graphics.pdf.LoadParams.Builder()
                                .setPassword(password)
                                .build()
                            nativeRenderer = PdfRenderer(pfd, params)
                        }
                    }
                }

                val prefix = FilenameUtils.safeStem(FilenameUtils.stripPdfExtension(pdf.displayName))
                val seenKeys = HashSet<Any>()
                var pdfCompleted = true
                val fallbackRenderer by lazy { PDFRenderer(doc) }

                for (pageIndex in 0 until pageCount) {
                    coroutineContext.ensureActive()
                    if (stopFlag.get()) {
                        cancelled = true
                        pdfCompleted = false
                        break
                    }

                    val pageNumber = pageIndex + 1
                    val page: PDPage?
                    val pageCandidates: List<ImageCandidate>?
                    try {
                        page = doc.getPage(pageIndex)
                        pageCandidates = collectImagesFromResources(page.resources)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val message = "${pdf.displayName} 第 $pageNumber 页解析失败：${FilenameUtils.shortError(e)}"
                        warnings += message
                        failedImages++
                        pdfFailed++
                        onLog("    ⚠ $message", LogLevel.WARN)
                        donePages++
                        onProgress(
                            ExtractionProgress(
                                donePages = donePages,
                                totalPages = totalPages,
                                currentFileName = pdf.displayName,
                                pageNumber = pageNumber,
                                pageCount = pageCount,
                                jobIndex = jobIndex,
                                jobTotal = jobTotal
                            )
                        )
                        continue
                    }

                    if (pageCandidates.isNotEmpty()) {
                        var imageIndex = 0
                        for (candidate in pageCandidates) {
                            coroutineContext.ensureActive()
                            if (stopFlag.get()) {
                                cancelled = true
                                pdfCompleted = false
                                break
                            }
                            if (!seenKeys.add(candidate.dedupKey)) {
                                continue
                            }
                            imageIndex++
                            val baseName = FilenameUtils.formatPageImageBaseName(prefix, pageNumber, imageIndex)
                            try {
                                extractOneImage(context, candidate.image, baseName)
                                pdfImages++
                                exportedImages++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                pdfFailed++
                                failedImages++
                                val message = "${pdf.displayName} 第 $pageNumber 页图像 #$imageIndex 提取失败：${FilenameUtils.shortError(e)}"
                                warnings += message
                                onLog("    ⚠ $message", LogLevel.WARN)
                            }
                        }
                    } else if (!stopFlag.get()) {
                        // 页面没有嵌入图片（例如矢量/文字页）时，渲染整页避免漏页。
                        try {
                            val fileName = FilenameUtils.formatRenderedPageName(prefix, pageNumber)
                            renderPageToPng(
                                context = context,
                                page = page,
                                pageIndex = pageIndex,
                                nativeRenderer = nativeRenderer,
                                pdfBoxRenderer = fallbackRenderer,
                                targetFileName = fileName
                            )
                            pdfImages++
                            exportedImages++
                            renderedPages++
                            onLog("    第 $pageNumber 页无嵌入图像，已渲染为 PNG。", LogLevel.INFO)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            pdfFailed++
                            failedImages++
                            val message = "${pdf.displayName} 第 $pageNumber 页渲染失败：${FilenameUtils.shortError(e)}"
                            warnings += message
                            onLog("    ⚠ $message", LogLevel.WARN)
                        }
                    }

                    donePages++
                    onProgress(
                        ExtractionProgress(
                            donePages = donePages,
                            totalPages = totalPages,
                            currentFileName = pdf.displayName,
                            pageNumber = pageNumber,
                            pageCount = pageCount,
                            jobIndex = jobIndex,
                            jobTotal = jobTotal
                        )
                    )
                }

                if (pdfCompleted) {
                    if (pdfFailed > 0) {
                        onLog("    已导出 $pdfImages 张图像，$pdfFailed 项失败。", LogLevel.WARN)
                    } else {
                        onLog("    已导出 $pdfImages 张图像。", LogLevel.OK)
                    }
                    if (failedPdfs.size == errorsBefore) {
                        successfulPdfs++
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = FilenameUtils.shortError(e)
                failedPdfs += FailedPdfInfo(pdf.displayName, msg)
                onLog("✗ ${pdf.displayName}：$msg", LogLevel.ERROR)
            } finally {
                runCatching { nativeRenderer?.close() }
                runCatching { nativePfd?.close() }
                runCatching { doc?.close() }
            }
        }

        val report = finalizeReport()
        val elapsedStr = String.format(java.util.Locale.US, "%.1f", report.durationSeconds)
        when {
            report.cancelled -> {
                onLog("任务已取消：已导出 ${report.exportedImages} 张图像，耗时 ${elapsedStr}s。", LogLevel.WARN)
            }
            report.failedPdfs.isNotEmpty() || report.failedImages > 0 -> {
                onLog(
                    "执行完成（含失败项）：成功 ${report.successfulPdfs}/${report.totalPdfs} 个文档，导出 ${report.exportedImages} 张图像，失败 ${report.failedImages} 项，耗时 ${elapsedStr}s。",
                    LogLevel.WARN
                )
            }
            else -> {
                onLog(
                    "✓ 执行完成：处理 ${report.successfulPdfs} 个文档，共导出 ${report.exportedImages} 张图像，耗时 ${elapsedStr}s。",
                    LogLevel.OK
                )
            }
        }
        return report
    }

    private fun openPdf(
        context: Context,
        uri: Uri,
        password: String,
        memSetting: MemoryUsageSetting
    ): PDDocument {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw PdfExtractorException("无法打开输入流")
        return stream.use { input ->
            try {
                PDDocument.load(input, password, memSetting)
            } catch (e: InvalidPasswordException) {
                throw PdfPasswordException("文档密码错误", e)
            } catch (e: IOException) {
                throw PdfExtractorException("无法打开文档（${FilenameUtils.shortError(e)}）", e)
            } catch (e: Exception) {
                throw PdfExtractorException("无法打开文档（${FilenameUtils.shortError(e)}）", e)
            }
        }
    }

    private fun collectImagesFromResources(
        resources: PDResources?,
        visitedForms: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
    ): List<ImageCandidate> {
        if (resources == null) return emptyList()
        val result = mutableListOf<ImageCandidate>()
        val xObjectDict = resources.cosObject.getCOSDictionary(COSName.XOBJECT)

        for (name in resources.xObjectNames) {
            val rawEntry = xObjectDict?.getItem(name)
            val xObject = runCatching { resources.getXObject(name) }.getOrNull() ?: continue
            when (xObject) {
                is PDImageXObject -> {
                    val key: Any = if (rawEntry is COSObject) {
                        "${rawEntry.objectNumber}:${rawEntry.generationNumber}"
                    } else {
                        System.identityHashCode(xObject.cosObject)
                    }
                    result += ImageCandidate(dedupKey = key, image = xObject)
                }
                is PDFormXObject -> {
                    if (visitedForms.add(xObject.cosObject)) {
                        result += collectImagesFromResources(xObject.resources, visitedForms)
                    }
                }
            }
        }
        return result
    }

    private fun extractOneImage(
        context: Context,
        image: PDImageXObject,
        targetBaseName: String
    ) {
        if (image.isEmpty) {
            throw PdfExtractorException("图像 XObject 数据为空")
        }

        val softMask = runCatching { image.softMask }.getOrNull()
        val hasMask = runCatching { image.mask != null }.getOrDefault(false)
        val hasNonOpaqueSoftMask = softMask != null && !isSoftMaskFullyOpaque(softMask)

        if (!hasNonOpaqueSoftMask &&
            !hasMask &&
            !image.isStencil &&
            image.decode == null &&
            image.suffix.equals("jpg", ignoreCase = true) &&
            isRgbOrGrayColorSpace(image)
        ) {
            OutputStorage.writeRawBytes(
                context = context,
                baseName = targetBaseName,
                format = OutputStorage.ImageFormat.JPEG
            ) { out ->
                image.createInputStream(listOf(COSName.DCT_DECODE.name)).use { input ->
                    input.copyTo(out)
                }
            }
            return
        }

        val bitmap = image.image ?: throw PdfExtractorException("图像解码失败")
        try {
            OutputStorage.writePngBitmap(
                context = context,
                fileNameWithExtension = "$targetBaseName.png",
                bitmap = bitmap
            )
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    private fun isRgbOrGrayColorSpace(image: PDImageXObject): Boolean {
        val cs = runCatching { image.colorSpace }.getOrNull() ?: return false
        return when {
            cs is PDDeviceGray || cs is PDDeviceRGB -> true
            cs.name == COSName.ICCBASED.name && cs.numberOfComponents in listOf(1, 3) -> true
            else -> false
        }
    }

    private fun isSoftMaskFullyOpaque(softMask: PDImageXObject): Boolean {
        val maskBitmap = runCatching { softMask.opaqueImage }.getOrNull() ?: return false
        return try {
            val w = maskBitmap.width
            val h = maskBitmap.height
            if (w <= 0 || h <= 0) return false
            val row = IntArray(w)
            for (y in 0 until h) {
                maskBitmap.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) {
                    val pixel = row[x]
                    // Grayscale mask converted to ARGB: check red/green/blue brightness == 255
                    if ((pixel and 0xFF) != 0xFF) {
                        return false
                    }
                }
            }
            true
        } finally {
            if (!maskBitmap.isRecycled) {
                maskBitmap.recycle()
            }
        }
    }

    private fun renderPageToPng(
        context: Context,
        page: PDPage,
        pageIndex: Int,
        nativeRenderer: PdfRenderer?,
        pdfBoxRenderer: PDFRenderer,
        targetFileName: String
    ) {
        val box = page.cropBox ?: page.mediaBox
        val longest = max(box.width, box.height).coerceAtLeast(1f)
        val zoom = min(2.0f, MAX_RENDER_SIDE / longest).coerceAtLeast(0.05f)

        val bitmap: Bitmap = if (nativeRenderer != null && pageIndex < nativeRenderer.pageCount) {
            nativeRenderer.openPage(pageIndex).use { nativePage ->
                val outW = max(1, (nativePage.width * zoom).roundToInt())
                val outH = max(1, (nativePage.height * zoom).roundToInt())
                val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                Canvas(bmp).drawColor(Color.WHITE)
                nativePage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        } else {
            pdfBoxRenderer.renderImage(pageIndex, zoom, ImageType.RGB)
        }

        try {
            OutputStorage.writePngBitmap(context, targetFileName, bitmap)
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
