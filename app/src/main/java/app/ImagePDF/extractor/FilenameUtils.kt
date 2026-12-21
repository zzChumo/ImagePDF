package app.ImagePDF.extractor

object FilenameUtils {
    private val INVALID_FILENAME_REGEX = Regex("""[<>:"/\\|?*\u0000-\u001f]""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val RESERVED_NAMES = setOf("CON", "PRN", "AUX", "NUL") +
        (1..9).flatMap { listOf("COM$it", "LPT$it") }

    fun isPdfFilename(name: String?): Boolean {
        val trimmed = name?.trim() ?: return false
        return trimmed.length > 4 && trimmed.endsWith(".pdf", ignoreCase = true)
    }

    fun stripPdfExtension(name: String): String =
        name.trim().let { if (it.endsWith(".pdf", ignoreCase = true)) it.dropLast(4) else it }

    fun safeStem(name: String, maxLen: Int = 72): String {
        var cleaned = INVALID_FILENAME_REGEX.replace(name, "_")
            .trim()
            .trimEnd { it == '.' || it == ' ' }
            .ifEmpty { "document" }
        if (cleaned.uppercase() in RESERVED_NAMES) cleaned += "_"
        if (cleaned.length > maxLen) {
            cleaned = cleaned.substring(0, maxLen).trimEnd { it == '.' || it == ' ' }
        }
        return cleaned.ifEmpty { "document" }
    }

    fun shortError(error: Throwable, limit: Int = 180): String {
        val raw = error.message
            ?.let { WHITESPACE_REGEX.replace(it, " ").trim() }
            ?.takeIf { it.isNotEmpty() }
            ?: error::class.java.simpleName
            ?: "Unknown error"
        return if (raw.length <= limit) raw else raw.substring(0, limit - 1) + "…"
    }

    fun formatPageImageBaseName(stem: String, pageNumber: Int, imageIndex: Int): String =
        "${stem}_p${pageNumber.toString().padStart(4, '0')}_${imageIndex.toString().padStart(2, '0')}"

    fun formatRenderedPageName(stem: String, pageNumber: Int): String =
        "${stem}_p${pageNumber.toString().padStart(4, '0')}_render.png"
}
