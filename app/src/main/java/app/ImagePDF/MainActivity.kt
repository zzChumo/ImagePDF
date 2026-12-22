package app.ImagePDF

import android.content.Intent
import android.content.pm.PackageManager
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
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private var shizukuDisconnectedByApp = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (!shizukuDisconnectedByApp) refreshShizukuStatus()
    }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        viewModel.setShizukuAuthorized(false)
    }
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            viewModel.setShizukuAuthorized(granted)
            if (!granted) viewModel.showInfoDialog("Shizuku 授权未通过。")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        refreshShizukuStatus()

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
                    onStartQqScan = { viewModel.startQqScan(::disconnectShizukuSession) },
                    onCancelExtraction = viewModel::cancelExtraction,
                    onOpenOutputFolder = ::openOutputFolder,
                    onRequestShizuku = ::requestShizukuAuthorization,
                    onClearCacheClick = viewModel::showClearCacheDialog,
                    onConfirmClearCache = viewModel::clearPdfCache,
                    onDismissClearCache = viewModel::dismissClearCacheDialog,
                    onShowAbout = viewModel::showAboutDialog,
                    onDismissAbout = viewModel::dismissAboutDialog,
                    onDismissReportDialog = viewModel::dismissReportDialog,
                    onDismissInfoDialog = viewModel::dismissInfoDialog
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshOutputAvailability()
        if (!shizukuDisconnectedByApp) refreshShizukuStatus()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }

    private fun refreshShizukuStatus() {
        val granted = runCatching {
            Shizuku.pingBinder() &&
                !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        viewModel.setShizukuAuthorized(granted)
    }

    private fun requestShizukuAuthorization() {
        shizukuDisconnectedByApp = false
        runCatching {
            when {
                !Shizuku.pingBinder() ->
                    viewModel.showInfoDialog("未检测到运行中的 Shizuku 服务，请确认已安装并启动 Shizuku。")
                Shizuku.isPreV11() ->
                    viewModel.showInfoDialog("当前 Shizuku 版本过低（低于 v11），请更新后重试。")
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> {
                    viewModel.setShizukuAuthorized(true)
                    viewModel.showInfoDialog("Shizuku 已授权。")
                }
                Shizuku.shouldShowRequestPermissionRationale() ->
                    viewModel.showInfoDialog("Shizuku 授权已被拒绝，请在 Shizuku 应用中手动授予本应用权限。")
                else -> Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
            }
        }.onFailure { error ->
            viewModel.showInfoDialog("Shizuku 授权请求失败：${error.message ?: error::class.java.simpleName}")
        }
    }

    private fun disconnectShizukuSession() {
        shizukuDisconnectedByApp = true
        viewModel.setShizukuAuthorized(false)
    }

    private fun openOutputFolder() {
        val docUri = Uri.parse(
            "content://com.android.externalstorage.documents/document/primary%3APictures%2F${OutputStorage.OUTPUT_FOLDER_NAME}"
        )
        if (tryStartActivity(viewIntent(docUri, "vnd.android.document/directory"))) return
        if (tryStartActivity(viewIntent(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*"))) return

        viewModel.showInfoDialog(
            "输出目录：${OutputStorage.RELATIVE_OUTPUT_PATH}\n\n请通过系统「文件」或「图库」应用查看导出结果。"
        )
    }

    private fun viewIntent(uri: Uri, mimeType: String): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun tryStartActivity(intent: Intent): Boolean =
        runCatching { startActivity(intent); true }.getOrDefault(false)

    companion object {
        private const val SHIZUKU_PERMISSION_REQUEST_CODE = 1001
    }
}
