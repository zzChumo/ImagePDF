package app.ImagePDF.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import app.ImagePDF.BuildConfig
import app.ImagePDF.extractor.FilenameUtils
import app.ImagePDF.extractor.LogLevel
import app.ImagePDF.extractor.OutputStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

data class QqScanResult(
    val cancelled: Boolean,
    val totalFound: Int,
    val copiedCount: Int,
    val skippedCount: Int,
    val failedFiles: List<Pair<String, String>>
)

object ShizukuQqScanner {
    const val QQ_FILE_RECV_RELATIVE = "Android/data/com.tencent.mobileqq/Tencent/QQfile_recv"

    fun resolveQqDirectoryPath(): String {
        val baseDir = Environment.getExternalStorageDirectory()?.absolutePath
            ?.takeIf { it.isNotBlank() }
            ?: "/storage/emulated/0"
        return "$baseDir/$QQ_FILE_RECV_RELATIVE"
    }

    suspend fun scanAndCopyPdfsToDocuments(
        context: Context,
        stopFlag: AtomicBoolean,
        onLog: (String, LogLevel) -> Unit,
        onProgress: (done: Int, total: Int, currentName: String) -> Unit,
        onPhase: (String) -> Unit
    ): QqScanResult = withContext(Dispatchers.IO) {
        val qqDir = resolveQqDirectoryPath()
        val args = Shizuku.UserServiceArgs(ComponentName(context, QqFileUserService::class.java))
            .daemon(false)
            .processNameSuffix("qq_scanner")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        val deferredService = CompletableDeferred<IQqFileService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) {
                    deferredService.complete(IQqFileService.Stub.asInterface(binder))
                } else {
                    deferredService.completeExceptionally(IllegalStateException("Shizuku 用户服务 Binder 无效"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!deferredService.isCompleted) {
                    deferredService.completeExceptionally(IllegalStateException("Shizuku 用户服务已断开连接"))
                }
            }
        }

        onPhase("正在连接 Shizuku 服务…")
        Shizuku.bindUserService(args, connection)

        var service: IQqFileService? = null
        try {
            service = withTimeout(15_000L) { deferredService.await() }
            coroutineContext.ensureActive()

            onPhase("正在扫描 Documents/ImagePDF 已有文件…")
            val existingNames = OutputStorage.listExistingDocumentPdfNames(context)
                .map { it.lowercase() }
                .toHashSet()
            onLog("目标目录 ${OutputStorage.QQ_EXPORT_RELATIVE_PATH} 已有 ${existingNames.size} 个 PDF。", LogLevel.INFO)

            onPhase("正在扫描 QQfile_recv 目录…")
            onLog("扫描目录：$qqDir（仅顶层 .pdf，不递归子目录）", LogLevel.INFO)
            val pdfNames = service.listTopLevelPdfNames(qqDir).toList()

            if (pdfNames.isEmpty()) {
                onLog("未在 QQfile_recv 中发现 .pdf 文件。", LogLevel.WARN)
                return@withContext QqScanResult(
                    cancelled = false,
                    totalFound = 0,
                    copiedCount = 0,
                    skippedCount = 0,
                    failedFiles = emptyList()
                )
            }

            onLog("共发现 ${pdfNames.size} 个 .pdf 文件，开始导入到 ${OutputStorage.QQ_EXPORT_RELATIVE_PATH}…", LogLevel.INFO)

            var copiedCount = 0
            var skippedCount = 0
            val failedFiles = mutableListOf<Pair<String, String>>()
            var cancelled = false

            for ((idx, fileName) in pdfNames.withIndex()) {
                coroutineContext.ensureActive()
                if (stopFlag.get()) {
                    cancelled = true
                    break
                }

                val done = idx + 1
                onProgress(idx, pdfNames.size, fileName)

                if (!existingNames.add(fileName.lowercase())) {
                    skippedCount++
                    onLog("  [$done/${pdfNames.size}] 跳过同名文件：$fileName", LogLevel.MUTED)
                    onProgress(done, pdfNames.size, fileName)
                    continue
                }

                val sourcePath = "$qqDir/$fileName"
                try {
                    val pfd = service.openFileReadOnly(sourcePath)
                        ?: throw IllegalStateException("无法读取源文件")
                    pfd.use { descriptor ->
                        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                            OutputStorage.writeDocumentPdfBytes(context, fileName) { out ->
                                input.copyTo(out)
                            }
                        }
                    }
                    copiedCount++
                    onLog("  [$done/${pdfNames.size}] ✓ 已提取：$fileName", LogLevel.OK)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = FilenameUtils.shortError(e)
                    failedFiles += fileName to reason
                    onLog("  [$done/${pdfNames.size}] ✗ $fileName：$reason", LogLevel.ERROR)
                }
                onProgress(done, pdfNames.size, fileName)
            }

            if (cancelled) {
                onLog("任务已取消：已提取 $copiedCount 个，跳过 $skippedCount 个。", LogLevel.WARN)
            } else {
                val level = if (failedFiles.isEmpty()) LogLevel.OK else LogLevel.WARN
                onLog(
                    "QQ 文件扫描提取完成：共 ${pdfNames.size} 个，成功 $copiedCount 个，跳过同名 $skippedCount 个，失败 ${failedFiles.size} 个。",
                    level
                )
            }

            QqScanResult(
                cancelled = cancelled,
                totalFound = pdfNames.size,
                copiedCount = copiedCount,
                skippedCount = skippedCount,
                failedFiles = failedFiles
            )
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
        }
    }
}
