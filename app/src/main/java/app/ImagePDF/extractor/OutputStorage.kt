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

    enum class ImageFormat(val extension: String, val mimeType: String) {
        JPEG("jpg", "image/jpeg"),
        PNG("png", "image/png")
    }

    fun writeRawBytes(
        context: Context,
        baseName: String,
        format: ImageFormat,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        val displayName = "$baseName.${format.extension}"
        return writeToMediaStore(context.contentResolver, displayName, format.mimeType, writer)
    }

    fun writePngBitmap(
        context: Context,
        fileNameWithExtension: String,
        bitmap: Bitmap
    ): Uri {
        return writeToMediaStore(context.contentResolver, fileNameWithExtension, "image/png") { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw IOException("PNG 编码失败：$fileNameWithExtension")
            }
        }
    }

    fun hasAnyOutput(context: Context): Boolean {
        val resolver = context.contentResolver
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("$RELATIVE_OUTPUT_PATH%")
        return runCatching {
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                cursor.moveToFirst()
            } ?: false
        }.getOrDefault(false)
    }

    private fun writeToMediaStore(
        resolver: ContentResolver,
        displayName: String,
        mimeType: String,
        writer: (java.io.OutputStream) -> Unit
    ): Uri {
        // Delete existing entry with the same name in Pictures/ImagePDF if owned by this app,
        // matching the behavior of overwriting matching filenames without clearing others.
        findExistingUri(resolver, displayName)?.let { existingUri ->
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
            if (!succeeded) {
                runCatching { resolver.delete(itemUri, null, null) }
            }
        }
    }

    private fun findExistingUri(resolver: ContentResolver, displayName: String): Uri? {
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(displayName, "$RELATIVE_OUTPUT_PATH%")
        return runCatching {
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
                    ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                } else {
                    null
                }
            }
        }.getOrNull()
    }
}
