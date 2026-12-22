package app.ImagePDF.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.ImagePDF.extractor.ExtractionReport
import app.ImagePDF.extractor.LogEntry
import app.ImagePDF.extractor.LogLevel
import app.ImagePDF.extractor.OutputStorage
import app.ImagePDF.extractor.PdfImageExtractor
import app.ImagePDF.extractor.PdfPickResolution
import app.ImagePDF.extractor.PickPdfDocumentsContract
import app.ImagePDF.extractor.SelectedPdfFile
import app.ImagePDF.shizuku.ShizukuQqScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class MainUiState(
    val selectedPdfs: List<SelectedPdfFile> = emptyList(),
    val password: String = "",
    val showPassword: Boolean = false,
    val isRunning: Boolean = false,
    val isCancelling: Boolean = false,
    val progress: Float = 0f,
    val statusText: String = "就绪",
    val logs: List<LogEntry> = listOf(
        LogEntry(0L, "请点击「选择文件」选取目标 .pdf 文档。", LogLevel.MUTED)
    ),
    val hasOutput: Boolean = false,
    val isShizukuAuthorized: Boolean = false,
    val dialogReport: ExtractionReport? = null,
    val infoDialogMessage: String? = null,
    val isAboutDialogOpen: Boolean = false,
    val isClearCacheDialogOpen: Boolean = false
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val logIdCounter = AtomicLong(1L)
    private val stopFlag = AtomicBoolean(false)
    private var extractionJob: Job? = null

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        refreshOutputAvailability()
    }

    fun refreshOutputAvailability() {
        viewModelScope.launch(Dispatchers.IO) {
            val exists = OutputStorage.hasAnyOutput(getApplication())
            _uiState.update { it.copy(hasOutput = exists) }
        }
    }

    fun onPasswordChange(newPassword: String) {
        _uiState.update { it.copy(password = newPassword) }
    }

    fun togglePasswordVisibility() {
        _uiState.update { it.copy(showPassword = !it.showPassword) }
    }

    fun onPdfUrisSelected(uris: List<Uri>) {
        if (_uiState.value.isRunning || uris.isEmpty()) return

        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val resolutions = uris.map { PickPdfDocumentsContract.resolveSelectedPdf(context, it) }
            val accepted = resolutions.filterIsInstance<PdfPickResolution.Accepted>().map { it.file }
            val rejected = resolutions.filterIsInstance<PdfPickResolution.Rejected>()

            val deduped = accepted.distinctBy { it.uri }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })

            val hasOutput = OutputStorage.hasAnyOutput(context)
            val logs = buildList {
                if (deduped.isNotEmpty()) {
                    add(newLog("已载入 ${deduped.size} 个 PDF 文档：", LogLevel.INFO))
                    deduped.forEachIndexed { index, file ->
                        val sizeText = file.sizeBytes
                            ?.let { String.format(Locale.US, "  （%.1f MB）", it / (1024.0 * 1024.0)) }
                            ?: ""
                        add(newLog(String.format(Locale.US, "  %02d. %s%s", index + 1, file.displayName, sizeText), LogLevel.INFO))
                    }
                    add(newLog("若文档已加密，请输入打开密码；未加密文档请留空后执行提取。", LogLevel.MUTED))
                } else {
                    add(newLog("未检测到有效的 .pdf 文档，请重新选择。", LogLevel.WARN))
                }
                rejected.forEach { add(newLog("已跳过 ${it.displayName}：${it.reason}", LogLevel.WARN)) }
            }

            _uiState.update { state ->
                state.copy(
                    selectedPdfs = deduped,
                    logs = logs,
                    progress = 0f,
                    statusText = if (deduped.isNotEmpty()) "就绪" else "未选择文档",
                    hasOutput = hasOutput
                )
            }
        }
    }

    fun startExtraction() {
        val snapshot = _uiState.value
        if (snapshot.isRunning) return
        if (snapshot.selectedPdfs.isEmpty()) {
            _uiState.update {
                it.copy(infoDialogMessage = "请先点击「选择文件」选取目标 .pdf 文档。")
            }
            return
        }

        stopFlag.set(false)
        _uiState.update {
            it.copy(
                isRunning = true,
                isCancelling = false,
                progress = 0f,
                statusText = "校验文档密码与页数…",
                logs = listOf(newLog("▶ 启动提取任务，目标文档数：${snapshot.selectedPdfs.size}", LogLevel.INFO)),
                dialogReport = null
            )
        }

        extractionJob = viewModelScope.launch {
            val context = getApplication<Application>()
            val report = try {
                withContext(Dispatchers.IO) {
                    PdfImageExtractor.extractAll(
                        context = context,
                        pdfs = snapshot.selectedPdfs,
                        password = snapshot.password,
                        stopFlag = stopFlag,
                        onLog = { message, level ->
                            appendLog(message, level)
                        },
                        onProgress = { p ->
                            val fraction = if (p.totalPages > 0) (p.donePages.toFloat() / p.totalPages).coerceIn(0f, 1f) else 0f
                            _uiState.update { state ->
                                state.copy(
                                    progress = fraction,
                                    statusText = "处理中：${p.currentFileName} · 第 ${p.pageNumber}/${p.pageCount} 页 · 总进度 ${p.donePages}/${p.totalPages}"
                                )
                            }
                        },
                        onPhase = { phase ->
                            _uiState.update { state -> state.copy(statusText = phase) }
                        }
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: e::class.java.simpleName
                appendLog("✗ 执行异常：$msg", LogLevel.ERROR)
                _uiState.update { state ->
                    state.copy(
                        isRunning = false,
                        isCancelling = false,
                        statusText = "任务异常终止，请查看执行日志。",
                        infoDialogMessage = "任务执行异常：\n$msg"
                    )
                }
                refreshOutputAvailability()
                return@launch
            }

            val hasOutput = withContext(Dispatchers.IO) {
                OutputStorage.hasAnyOutput(context)
            }

            val finalStatus = when {
                report.cancelled -> "任务已取消：已导出 ${report.exportedImages} 张图像。"
                report.successfulPdfs == 0 && report.failedPdfs.isNotEmpty() -> "提取失败，请查看执行日志。"
                report.failedPdfs.isNotEmpty() || report.failedImages > 0 ->
                    "任务完成（含失败项）：导出 ${report.exportedImages} 张，失败文档 ${report.failedPdfs.size} 个，失败图像 ${report.failedImages} 项。"
                else -> "任务完成：处理 ${report.successfulPdfs} 个文档，导出 ${report.exportedImages} 张图像。"
            }

            val finalProgress = if (!report.cancelled && (report.successfulPdfs > 0 || report.exportedImages > 0)) {
                1f
            } else {
                _uiState.value.progress
            }

            _uiState.update { state ->
                state.copy(
                    isRunning = false,
                    isCancelling = false,
                    progress = finalProgress,
                    statusText = finalStatus,
                    hasOutput = hasOutput || report.exportedImages > 0,
                    dialogReport = report
                )
            }
        }
    }

    fun cancelExtraction() {
        if (!_uiState.value.isRunning || _uiState.value.isCancelling) return
        stopFlag.set(true)
        appendLog("正在中止提取任务…", LogLevel.WARN)
        _uiState.update {
            it.copy(
                isCancelling = true,
                statusText = "正在中止任务…"
            )
        }
    }

    fun dismissReportDialog() = _uiState.update { it.copy(dialogReport = null) }

    fun dismissInfoDialog() = _uiState.update { it.copy(infoDialogMessage = null) }

    fun showInfoDialog(message: String) = _uiState.update { it.copy(infoDialogMessage = message) }

    fun showAboutDialog() = _uiState.update { it.copy(isAboutDialogOpen = true) }

    fun dismissAboutDialog() = _uiState.update { it.copy(isAboutDialogOpen = false) }

    fun showClearCacheDialog() = _uiState.update { it.copy(isClearCacheDialogOpen = true) }

    fun dismissClearCacheDialog() = _uiState.update { it.copy(isClearCacheDialogOpen = false) }

    fun clearPdfCache() {
        if (_uiState.value.isRunning) return
        _uiState.update { it.copy(isClearCacheDialogOpen = false) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = OutputStorage.clearDocumentPdfCache(getApplication())
            val message = when {
                result.deletedCount == 0 && result.failedCount == 0 ->
                    "${OutputStorage.QQ_EXPORT_RELATIVE_PATH} 内没有可清理的缓存文件。"
                result.failedCount == 0 ->
                    "已清空 ${OutputStorage.QQ_EXPORT_RELATIVE_PATH} 内的 ${result.deletedCount} 个缓存文件。"
                else ->
                    "已清理 ${result.deletedCount} 个缓存文件，另有 ${result.failedCount} 个文件因缺少所有权权限无法直接删除。"
            }
            appendLog(message, if (result.failedCount == 0) LogLevel.INFO else LogLevel.WARN)
            _uiState.update { it.copy(infoDialogMessage = message) }
        }
    }

    fun setShizukuAuthorized(authorized: Boolean) = _uiState.update { it.copy(isShizukuAuthorized = authorized) }

    fun startQqScan(onDisconnectShizuku: () -> Unit) {
        val snapshot = _uiState.value
        if (snapshot.isRunning || !snapshot.isShizukuAuthorized) return

        stopFlag.set(false)
        _uiState.update {
            it.copy(
                isRunning = true,
                isCancelling = false,
                progress = 0f,
                statusText = "正在连接 Shizuku 服务…",
                logs = listOf(newLog("▶ 启动 QQ 文件扫描提取任务…", LogLevel.INFO)),
                dialogReport = null
            )
        }

        extractionJob = viewModelScope.launch {
            val context = getApplication<Application>()
            try {
                val result = ShizukuQqScanner.scanAndCopyPdfsToDocuments(
                    context = context,
                    stopFlag = stopFlag,
                    onLog = { message, level -> appendLog(message, level) },
                    onProgress = { done, total, currentName ->
                        val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        _uiState.update { state ->
                            state.copy(
                                progress = fraction,
                                statusText = "扫描提取：$currentName · $done/$total"
                            )
                        }
                    },
                    onPhase = { phase ->
                        _uiState.update { state -> state.copy(statusText = phase) }
                    }
                )

                val summary = when {
                    result.cancelled ->
                        "任务已取消：已提取 ${result.copiedCount} 个，跳过 ${result.skippedCount} 个。"
                    result.totalFound == 0 ->
                        "未在 QQfile_recv 中发现 .pdf 文件。"
                    else ->
                        "QQ 文件扫描完成：共 ${result.totalFound} 个，已提取 ${result.copiedCount} 个，跳过同名 ${result.skippedCount} 个，失败 ${result.failedFiles.size} 个。"
                }

                onDisconnectShizuku()
                appendLog("已自动断开 Shizuku 授权，请点击「选择文件」手动选取 PDF。", LogLevel.MUTED)
                _uiState.update { state ->
                    state.copy(
                        isRunning = false,
                        isCancelling = false,
                        isShizukuAuthorized = false,
                        selectedPdfs = emptyList(),
                        progress = if (!result.cancelled && result.totalFound > 0) 1f else state.progress,
                        statusText = summary,
                        infoDialogMessage = "$summary\n\n目标目录：${OutputStorage.QQ_EXPORT_RELATIVE_PATH}\n\n请通过「选择文件」手动选择需要提取图片的 PDF 文档。"
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: e::class.java.simpleName
                onDisconnectShizuku()
                appendLog("✗ QQ 文件扫描异常：$msg", LogLevel.ERROR)
                appendLog("已自动断开 Shizuku 授权。", LogLevel.MUTED)
                _uiState.update { state ->
                    state.copy(
                        isRunning = false,
                        isCancelling = false,
                        isShizukuAuthorized = false,
                        selectedPdfs = emptyList(),
                        statusText = "QQ 文件扫描异常终止，请查看执行日志。",
                        infoDialogMessage = "QQ 文件扫描失败：\n$msg"
                    )
                }
            }
        }
    }

    private fun appendLog(message: String, level: LogLevel) {
        _uiState.update { it.copy(logs = it.logs + newLog(message, level)) }
    }

    private fun newLog(message: String, level: LogLevel): LogEntry =
        LogEntry(id = logIdCounter.getAndIncrement(), message = message, level = level)

    override fun onCleared() {
        stopFlag.set(true)
        extractionJob?.cancel()
        super.onCleared()
    }
}
