package app.ImagePDF

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.ImagePDF.extractor.OutputStorage
import app.ImagePDF.extractor.PickPdfDocumentsContract
import app.ImagePDF.ui.MainScreen
import app.ImagePDF.ui.theme.ImagePdfTheme
import app.ImagePDF.vm.MainViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            ImagePdfTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val pdfPickerLauncher = rememberLauncherForActivityResult(
                    contract = PickPdfDocumentsContract()
                ) { uris ->
                    viewModel.onPdfUrisSelected(uris)
                }

                MainScreen(
                    uiState = uiState,
                    onPickFiles = { pdfPickerLauncher.launch(Unit) },
                    onPasswordChange = viewModel::onPasswordChange,
                    onTogglePasswordVisibility = viewModel::togglePasswordVisibility,
                    onStartExtraction = viewModel::startExtraction,
                    onCancelExtraction = viewModel::cancelExtraction,
                    onOpenOutputFolder = ::openOutputFolder,
                    onDismissReportDialog = viewModel::dismissReportDialog,
                    onDismissInfoDialog = viewModel::dismissInfoDialog
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshOutputAvailability()
    }

    private fun openOutputFolder() {
        val docUri = Uri.parse(
            "content://com.android.externalstorage.documents/document/primary%3APictures%2F${OutputStorage.OUTPUT_FOLDER_NAME}"
        )
        val directoryIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(docUri, "vnd.android.document/directory")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        if (tryStartActivity(directoryIntent)) return

        val galleryIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(galleryIntent)) return

        viewModel.showInfoDialog(
            "输出目录：${OutputStorage.RELATIVE_OUTPUT_PATH}\n\n请通过系统「文件」或「图库」应用查看导出结果。"
        )
    }

    private fun tryStartActivity(intent: Intent): Boolean {
        return runCatching {
            startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
