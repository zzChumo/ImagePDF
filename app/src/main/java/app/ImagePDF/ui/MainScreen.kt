package app.ImagePDF.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ImagePDF.BuildConfig
import app.ImagePDF.R
import app.ImagePDF.extractor.ExtractionReport
import app.ImagePDF.extractor.LogLevel
import app.ImagePDF.extractor.OutputStorage
import app.ImagePDF.vm.MainUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    uiState: MainUiState,
    onPickFiles: () -> Unit,
    onPasswordChange: (String) -> Unit,
    onTogglePasswordVisibility: () -> Unit,
    onStartExtraction: () -> Unit,
    onStartQqScan: () -> Unit,
    onCancelExtraction: () -> Unit,
    onOpenOutputFolder: () -> Unit,
    onRequestShizuku: () -> Unit,
    onClearCacheClick: () -> Unit,
    onConfirmClearCache: () -> Unit,
    onDismissClearCache: () -> Unit,
    onShowAbout: () -> Unit,
    onDismissAbout: () -> Unit,
    onDismissReportDialog: () -> Unit,
    onDismissInfoDialog: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val logListState = rememberLazyListState()
    val topBarScrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var menuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.logs.size) {
        if (uiState.logs.isNotEmpty()) {
            logListState.animateScrollToItem(uiState.logs.lastIndex)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(topBarScrollBehavior.nestedScrollConnection)
            .imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("ImagePDF") },
                actions = {
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = "更多选项"
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Shizuku授权") },
                                onClick = {
                                    menuExpanded = false
                                    onRequestShizuku()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("清除缓存") },
                                enabled = !uiState.isRunning,
                                onClick = {
                                    menuExpanded = false
                                    onClearCacheClick()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("关于") },
                                onClick = {
                                    menuExpanded = false
                                    onShowAbout()
                                }
                            )
                        }
                    }
                },
                scrollBehavior = topBarScrollBehavior
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 操作说明（Filled Card）
            UsageCard(isShizukuAuthorized = uiState.isShizukuAuthorized)

            // 主操作区（Filled Card）
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 文档选择行（文本与右侧按钮垂直居中、同一横轴对齐）
                    val centeredLineHeightStyle = LineHeightStyle(
                        alignment = LineHeightStyle.Alignment.Center,
                        trim = LineHeightStyle.Trim.Both
                    )
                    val centeredPlatformStyle = PlatformTextStyle(includeFontPadding = false)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val hasSelection = uiState.selectedPdfs.isNotEmpty()
                        Text(
                            text = if (hasSelection) "已选择 ${uiState.selectedPdfs.size} 个 PDF 文档" else "未选择 PDF 文档",
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                platformStyle = centeredPlatformStyle,
                                lineHeightStyle = centeredLineHeightStyle
                            ),
                            color = if (hasSelection) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .weight(1f)
                                .align(Alignment.CenterVertically),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        Button(
                            onClick = onPickFiles,
                            enabled = !uiState.isRunning,
                            modifier = Modifier.align(Alignment.CenterVertically),
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_upload_file),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "选择文件",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    platformStyle = centeredPlatformStyle,
                                    lineHeightStyle = centeredLineHeightStyle
                                ),
                                maxLines = 1
                            )
                        }
                    }

                    // 标准 Material Design 3 Filled TextField
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextField(
                            value = uiState.password,
                            onValueChange = onPasswordChange,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !uiState.isRunning,
                            singleLine = true,
                            label = { Text("文档密码") },
                            placeholder = { Text("未加密文档可留空") },
                            visualTransformation = if (uiState.showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    focusManager.clearFocus()
                                    if (!uiState.isRunning) {
                                        if (uiState.isShizukuAuthorized) {
                                            onStartQqScan()
                                        } else if (uiState.selectedPdfs.isNotEmpty()) {
                                            onStartExtraction()
                                        }
                                    }
                                }
                            ),
                            trailingIcon = {
                                IconButton(
                                    onClick = onTogglePasswordVisibility,
                                    enabled = !uiState.isRunning
                                ) {
                                    Icon(
                                        painter = painterResource(
                                            if (uiState.showPassword) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                                        ),
                                        contentDescription = if (uiState.showPassword) "隐藏密码" else "显示密码"
                                    )
                                }
                            },
                            shape = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                        Text(
                            text = "仅用于本地解密所选 PDF 文档，不会被持久化存储。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // 操作按钮行（Filled Button + FilledTonalButton）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                if (uiState.isShizukuAuthorized) onStartQqScan() else onStartExtraction()
                            },
                            enabled = !uiState.isRunning && (uiState.isShizukuAuthorized || uiState.selectedPdfs.isNotEmpty()),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (uiState.isShizukuAuthorized) "开始扫描QQ文件" else "开始提取")
                        }

                        FilledTonalButton(
                            onClick = onCancelExtraction,
                            enabled = uiState.isRunning && !uiState.isCancelling
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("取消")
                        }
                    }

                    FilledTonalButton(
                        onClick = onOpenOutputFolder,
                        enabled = !uiState.isRunning && uiState.hasOutput,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_folder_open),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("打开输出文件夹")
                    }

                    // 进度条与状态文本
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            progress = { uiState.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
                        )
                        Text(
                            text = uiState.statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // 执行日志区域（Filled Surface）
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 300.dp),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        LazyColumn(
                            state = logListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(uiState.logs, key = { it.id }) { entry ->
                                val color = when (entry.level) {
                                    LogLevel.INFO -> MaterialTheme.colorScheme.onSurface
                                    LogLevel.OK -> MaterialTheme.colorScheme.tertiary
                                    LogLevel.WARN -> MaterialTheme.colorScheme.secondary
                                    LogLevel.ERROR -> MaterialTheme.colorScheme.error
                                    LogLevel.MUTED -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(
                                    text = entry.message,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = color
                                )
                            }
                        }
                    }
                }
            }

            // 页脚说明
            Text(
                text = "命名规范：<文档名>_p<4位页码>_<2位序号>.<扩展名> · 原始 JPEG 直出，其余格式及无图页面导出为 PNG",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }

    uiState.dialogReport?.let { report ->
        ResultDialog(
            report = report,
            onDismiss = onDismissReportDialog,
            onOpenOutputFolder = {
                onDismissReportDialog()
                onOpenOutputFolder()
            }
        )
    }

    uiState.infoDialogMessage?.let { message ->
        AlertDialog(
            onDismissRequest = onDismissInfoDialog,
            title = { Text("ImagePDF") },
            text = { Text(message) },
            confirmButton = {
                FilledTonalButton(onClick = onDismissInfoDialog) {
                    Text("确定")
                }
            }
        )
    }

    if (uiState.isAboutDialogOpen) {
        AlertDialog(
            onDismissRequest = onDismissAbout,
            title = { Text("ImagePDF") },
            text = {
                Text(
                    "版本：${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                        "上游仓库：gitee.com/shanghai-zero_0/pdf-image-extractor\n" +
                        "下游仓库：github.com/zzChumo/ImagePDF\n" +
                        "开源许可：MIT License"
                )
            },
            confirmButton = {
                FilledTonalButton(onClick = onDismissAbout) {
                    Text("确定")
                }
            }
        )
    }

    if (uiState.isClearCacheDialogOpen) {
        AlertDialog(
            onDismissRequest = onDismissClearCache,
            title = { Text("清除缓存") },
            text = { Text("是否清空Documents/ImagePDF内的PDF文件缓存？") },
            dismissButton = {
                TextButton(onClick = onDismissClearCache) {
                    Text("取消")
                }
            },
            confirmButton = {
                FilledTonalButton(onClick = onConfirmClearCache) {
                    Text("删除")
                }
            }
        )
    }
}

@Composable
private fun UsageCard(isShizukuAuthorized: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = "操作说明",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            listOf(
                "1. 点击「选择文件」，通过系统文档选择器选取一个或多个 .pdf 文档。",
                "2. 若文档已加密，请在密码栏输入打开密码；未加密文档保持留空。",
                "3. 点击「开始提取」，导出结果将写入 ${OutputStorage.RELATIVE_OUTPUT_PATH}。"
            ).forEach { step ->
                Text(
                    text = step,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            if (isShizukuAuthorized) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Shizuku已授权",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun ResultDialog(
    report: ExtractionReport,
    onDismiss: () -> Unit,
    onOpenOutputFolder: () -> Unit
) {
    val (title, body, canOpenFolder) = when {
        report.cancelled -> Triple(
            "任务已取消",
            "已导出图像：${report.exportedImages} 张\n输出目录：${report.outputDirLabel}",
            report.exportedImages > 0
        )
        report.successfulPdfs == 0 && report.failedPdfs.isNotEmpty() -> {
            val preview = report.failedPdfs.take(5).joinToString("\n") { "${it.fileName}：${it.error}" }
            val extra = if (report.failedPdfs.size > 5) "\n……另有 ${report.failedPdfs.size - 5} 项失败" else ""
            Triple("提取失败", "$preview$extra", false)
        }
        report.failedPdfs.isNotEmpty() || report.failedImages > 0 -> Triple(
            "提取完成（含失败项）",
            "成功文档：${report.successfulPdfs}/${report.totalPdfs}\n" +
                "导出图像：${report.exportedImages} 张\n" +
                "失败图像：${report.failedImages} 项\n" +
                "失败文档：${report.failedPdfs.size} 个\n\n详情请参阅执行日志。",
            report.exportedImages > 0
        )
        else -> Triple(
            "提取完成",
            "处理文档：${report.successfulPdfs}/${report.totalPdfs}\n" +
                "导出图像：${report.exportedImages} 张\n" +
                "输出目录：${report.outputDirLabel}",
            report.exportedImages > 0
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            FilledTonalButton(onClick = if (canOpenFolder) onOpenOutputFolder else onDismiss) {
                Text(if (canOpenFolder) "打开输出文件夹" else "确定")
            }
        },
        dismissButton = if (canOpenFolder) {
            {
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        } else {
            null
        }
    )
}
