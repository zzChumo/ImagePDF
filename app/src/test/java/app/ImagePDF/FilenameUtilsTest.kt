package app.ImagePDF

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.ImagePDF.extractor.FilenameUtils
import app.ImagePDF.extractor.OutputStorage

class FilenameUtilsTest {
    @Test
    fun safeStemMatchesOriginalRules() {
        assertEquals("CON_", FilenameUtils.safeStem("CON"))
        assertEquals("document", FilenameUtils.safeStem("..."))
        assertEquals("name", FilenameUtils.safeStem("name. "))
        assertEquals("a_b_c_d_", FilenameUtils.safeStem("a/b:c*d?"))
        assertEquals("示例文档", FilenameUtils.safeStem("示例文档"))
    }

    @Test
    fun isPdfFilenameStrictlyChecksPdfExtension() {
        assertTrue(FilenameUtils.isPdfFilename("sample.pdf"))
        assertTrue(FilenameUtils.isPdfFilename("SAMPLE.PDF"))
        assertTrue(FilenameUtils.isPdfFilename("示例文档.Pdf"))
        assertFalse(FilenameUtils.isPdfFilename(".pdf"))
        assertFalse(FilenameUtils.isPdfFilename("image.png"))
        assertFalse(FilenameUtils.isPdfFilename("doc.pdf.txt"))
        assertFalse(FilenameUtils.isPdfFilename(null))
    }

    @Test
    fun outputNamingMatchesDesktopFormat() {
        assertEquals("sample_p0001_01", FilenameUtils.formatPageImageBaseName("sample", 1, 1))
        assertEquals("sample_p0012_03", FilenameUtils.formatPageImageBaseName("sample", 12, 3))
        assertEquals("sample_p0002_render.png", FilenameUtils.formatRenderedPageName("sample", 2))
    }

    @Test
    fun jp2DecoderClassIsOnClasspathForPdfBoxJpxFilter() {
        assertNotNull(Class.forName("com.gemalto.jp2.JP2Decoder", false, javaClass.classLoader))
    }

    @Test
    fun outputFolderNameIsImagePdf() {
        assertEquals("ImagePDF", OutputStorage.OUTPUT_FOLDER_NAME)
    }
}
