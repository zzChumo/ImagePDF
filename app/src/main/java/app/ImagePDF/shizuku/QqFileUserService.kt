package app.ImagePDF.shizuku

import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.File
import java.io.FileInputStream
import java.io.InputStream

/**
 * Runs inside Shizuku's privileged user service process to list and stream `.pdf` files
 * under `/storage/emulated/0/Android/data/com.tencent.mobileqq/Tencent/QQfile_recv`
 * (top-level only, non-recursive).
 */
@Keep
class QqFileUserService : IQqFileService.Stub() {
    override fun listTopLevelPdfNames(directoryPath: String): Array<String> {
        val dir = File(directoryPath)
        if (!dir.exists() || !dir.isDirectory) return emptyArray()
        return dir.listFiles()
            ?.asSequence()
            ?.filter { file ->
                file.isFile &&
                    !file.name.startsWith(".") &&
                    !file.name.startsWith("~$") &&
                    file.name.length > 4 &&
                    file.name.endsWith(".pdf", ignoreCase = true)
            }
            ?.map { it.name }
            ?.sortedWith(String.CASE_INSENSITIVE_ORDER)
            ?.toList()
            ?.toTypedArray()
            ?: emptyArray()
    }

    override fun openFileReadOnly(filePath: String): ParcelFileDescriptor? {
        val file = File(filePath)
        if (!file.isFile || !file.canRead()) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun destroy() {
        System.exit(0)
    }
}
