package app.ImagePDF.extractor

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.IOException

object OutputStorage {
    const val OUTPUT_FOLDER_NAME = "ImagePDF"
    val RELATIVE_OUTPUT_PATH = "${Environment.DIRECTORY_PICTURES}/$OUTPUT_FOLDER_NAME"
    val QQ_EXPORT_RELATIVE_PATH = "${Environment.DIRECTORY_DOCUMENTS}/$OUTPUT_FOLDER_NAME"

    enum class ImageFormat(val extension: String, val mimeType: String) {
        JPEG("jpg", "image/jpeg"),
        PNG("png", "image/png")
    }

    fun writeRawBytes(
        context: Context,
        baseName: String,
        format: ImageFormat,
        writer: (java.io.OutputStream) -> Unit
    ): Uri = writeToMediaStore(context.contentResolver, "$baseName.${format.extension}", format.mimeType, writer)

    fun writePngBitmap(
        context: Context,
        fileNameWithExtension: String,
        bitmap: Bitmap
    ): Uri = writeToMediaStore(context.contentResolver, fileNameWithExtension, "image/png") { out ->
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            throw IOException("PNG 编码失败：$fileNameWithExtension")
        }
    }

    fun hasAnyOutput(context: Context): Boolean = queryOutputId(context.contentResolver) != null

    fun listExistingDocumentPdfNames(context: Context): Set<String> {
        val resolver = context.contentResolver
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("$QQ_EXPORT_RELATIVE_PATH%")
        val names = HashSet<String>()
        runCatching {
            resolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    while (cursor.moveToNext()) {
                        cursor.getString(idx)?.takeIf { FilenameUtils.isPdfFilename(it) }?.let(names::add)
                    }
                }
            }
        }
        return names
    }

    data class ClearCacheResult(
        val deletedCount: Int,
        val failedCount: Int
    )

    fun clearDocumentPdfCache(context: Context): ClearCacheResult {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.Files.FileColumns.MIME_TYPE)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("$QQ_EXPORT_RELATIVE_PATH%")
        val targetUris = mutableListOf<Uri>()
        runCatching {
            resolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                val mimeIdx = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                if (idIdx >= 0) {
                    while (cursor.moveToNext()) {
                        val mimeType = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                        if (!mimeType.equals("vnd.android.document/directory", ignoreCase = true)) {
                            targetUris += ContentUris.withAppendedId(collection, cursor.getLong(idIdx))
                        }
                    }
                }
            }
        }
        var deletedCount = 0
        var failedCount = 0
        for (uri in targetUris) {
            val deleted = runCatching { resolver.delete(uri, null, null) > 0 }.getOrDefault(false)
            if (deleted) deletedCount++ else failedCount++
        }
        return ClearCacheResult(deletedCount = deletedCount, failedCount = failedCount)
    }

    fun writeDocumentPdfBytes(
        context: Context,
        displayName: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri("external")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, PickPdfDocumentsContract.PDF_MIME_TYPE)
            put(MediaStore.MediaColumns.RELATIVE_PATH, QQ_EXPORT_RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(collection, values)
            ?: throw IOException("无法在 $QQ_EXPORT_RELATIVE_PATH 中创建文件 $displayName")

        var succeeded = false
        try {
            resolver.openOutputStream(itemUri, "w")?.use { out ->
                writer(out)
                out.flush()
            } ?: throw IOException("无法打开输出流：$displayName")

            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            succeeded = true
            return itemUri
        } finally {
            if (!succeeded) runCatching { resolver.delete(itemUri, null, null) }
        }
    }

    private fun writeToMediaStore(
        resolver: ContentResolver,
        displayName: String,
        mimeType: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        // Delete existing entry with the same name in Pictures/ImagePDF if owned by this app,
        // matching the behavior of overwriting matching filenames without clearing others.
        queryOutputId(resolver, displayName)?.let { id ->
            val existingUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            runCatching { resolver.delete(existingUri, null, null) }
        }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_OUTPUT_PATH)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val itemUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("无法在 $RELATIVE_OUTPUT_PATH 中创建文件 $displayName")

        var succeeded = false
        try {
            resolver.openOutputStream(itemUri, "w")?.use { out ->
                writer(out)
                out.flush()
            } ?: throw IOException("无法打开输出流：$displayName")

            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, publishValues, null, null)
            succeeded = true
            return itemUri
        } finally {
            if (!succeeded) runCatching { resolver.delete(itemUri, null, null) }
        }
    }

    private fun queryOutputId(resolver: ContentResolver, displayName: String? = null): Long? {
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = if (displayName != null) {
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        }
        val args = if (displayName != null) {
            arrayOf(displayName, "$RELATIVE_OUTPUT_PATH%")
        } else {
            arrayOf("$RELATIVE_OUTPUT_PATH%")
        }
        return runCatching {
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                } else {
                    null
                }
            }
        }.getOrNull()
    }
}
