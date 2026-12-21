package app.ImagePDF

import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader

class ImagePdfApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}
