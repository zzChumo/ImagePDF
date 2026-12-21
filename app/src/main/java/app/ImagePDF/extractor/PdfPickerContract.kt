package app.ImagePDF.extractor

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContract

data class SelectedPdfFile(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long?
)

/**
 * Opens Android's system document picker strictly filtered to `.pdf` (`application/pdf`).
 * Non-PDF files are disabled/unselectable in the system picker, and returned URIs are
 * additionally validated for `.pdf` extension or `application/pdf` MIME type.
 */
class PickPdfDocumentsContract : ActivityResultContract<Unit, List<Uri>>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = PDF_MIME_TYPE
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(PDF_MIME_TYPE))
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        if (resultCode != Activity.RESULT_OK || intent == null) {
            return emptyList()
        }
        val uris = LinkedHashSet<Uri>()
        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                clip.getItemAt(index)?.uri?.let { uris.add(it) }
            }
        }
        intent.data?.let { uris.add(it) }
        return uris.toList()
    }

    companion object {
        const val PDF_MIME_TYPE = "application/pdf"

        fun resolveSelectedPdf(context: Context, uri: Uri): PdfPickResolution {
            val resolver = context.contentResolver
            var displayName: String? = null
            var sizeBytes: Long? = null

            runCatching {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            sizeBytes = cursor.getLong(sizeIdx)
                        }
                    }
                }
            }

            val finalName = displayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "document.pdf"

            val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
            val hasPdfExtension = FilenameUtils.isPdfFilename(finalName)
            val isPdfMime = mimeType.equals(PDF_MIME_TYPE, ignoreCase = true)

            if (!hasPdfExtension) {
                return PdfPickResolution.Rejected(
                    displayName = finalName,
                    reason = "不支持的文件扩展名（仅允许 .pdf，MIME: ${mimeType ?: "unknown"}）"
                )
            }
            if (mimeType != null && !isPdfMime && mimeType != "application/octet-stream") {
                return PdfPickResolution.Rejected(
                    displayName = finalName,
                    reason = "MIME 类型不匹配（$mimeType）"
                )
            }

            runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            return PdfPickResolution.Accepted(
                SelectedPdfFile(
                    uri = uri,
                    displayName = finalName,
                    sizeBytes = sizeBytes
                )
            )
        }
    }
}

sealed interface PdfPickResolution {
    data class Accepted(val file: SelectedPdfFile) : PdfPickResolution
    data class Rejected(val displayName: String, val reason: String) : PdfPickResolution
}
