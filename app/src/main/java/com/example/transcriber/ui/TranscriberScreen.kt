package com.example.transcriber.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.transcriber.asr.ModelState
import com.example.transcriber.crypto.WorkspaceCrypto
import com.example.transcriber.share.BluetoothShareHelper
import com.example.transcriber.ui.theme.TranscriberTheme
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TranscriberRoute(
    viewModel: TranscriberViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startRecording()
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("需要麦克风权限才能录制中文语音")
            }
        }
    }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { targetUri ->
        if (targetUri == null) return@rememberLauncherForActivityResult
        coroutineScope.launch {
            val exportResult = viewModel.prepareEncryptedExportFile()
            exportResult.fold(
                onSuccess = { tempFile ->
                    try {
                        context.contentResolver.openOutputStream(targetUri)?.use { out ->
                            tempFile.inputStream().use { input -> input.copyTo(out) }
                        }
                        snackbarHostState.showSnackbar("已导出加密文件")
                    } catch (e: Exception) {
                        snackbarHostState.showSnackbar("导出失败: ${e.message}")
                    }
                },
                onFailure = { e ->
                    snackbarHostState.showSnackbar("导出失败: ${e.message}")
                }
            )
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.onAppBackgrounded()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(uiState.statusMessage) {
        val msg = uiState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearStatusMessage()
    }

    TranscriberScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onStartClick = {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.startRecording()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onStopClick = viewModel::stopRecording,
        onWorkspaceChange = viewModel::onWorkspaceTextChanged,
        onSaveNowClick = viewModel::saveNow,
        onCopyWorkspaceClick = {
            if (uiState.workspaceText.isNotEmpty()) {
                copyToClipboard(context, "Transcriber", uiState.workspaceText)
                Toast.makeText(context, "已复制工作区文本", Toast.LENGTH_SHORT).show()
            }
        },
        onBluetoothSendClick = {
            coroutineScope.launch {
                val result = viewModel.prepareEncryptedExportFile()
                result.fold(
                    onSuccess = { exportFile ->
                        when (val outcome = BluetoothShareHelper.shareEncryptedFileViaBluetooth(context, exportFile)) {
                            is BluetoothShareHelper.ShareOutcome.LaunchedBluetooth -> {
                                snackbarHostState.showSnackbar("正在通过蓝牙发送 ${outcome.fileName}")
                            }
                            is BluetoothShareHelper.ShareOutcome.LaunchedChooser -> {
                                snackbarHostState.showSnackbar("请在分享菜单中选择蓝牙发送到电脑 (${outcome.fileName})")
                            }
                            is BluetoothShareHelper.ShareOutcome.Failed -> {
                                snackbarHostState.showSnackbar(outcome.reason)
                            }
                        }
                    },
                    onFailure = { e ->
                        snackbarHostState.showSnackbar(e.message ?: "无法创建加密导出文件")
                    }
                )
            }
        },
        onSaveFileExportClick = {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            saveDocumentLauncher.launch("transcript_$timestamp.trb.enc")
        },
        onRetryModelLoad = viewModel::loadModel,
        onOpenPassphraseDialog = viewModel::openPassphraseDialog,
        onDismissPassphraseDialog = viewModel::dismissPassphraseDialog,
        onConfirmPassphrase = viewModel::setOrUnlockPassphrase,
        onOpenDecryptGuide = viewModel::openDecryptGuideDialog,
        onDismissDecryptGuide = viewModel::dismissDecryptGuideDialog,
        onCopyDecryptScript = {
            copyToClipboard(context, "decrypt.py", WorkspaceCrypto.laptopPythonDecryptSnippet())
            Toast.makeText(context, "已复制 Python 解密脚本", Toast.LENGTH_SHORT).show()
        },
        onClearWorkspace = viewModel::clearWorkspace
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscriberScreen(
    uiState: TranscriberUiState,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onWorkspaceChange: (String) -> Unit,
    onSaveNowClick: () -> Unit,
    onCopyWorkspaceClick: () -> Unit,
    onBluetoothSendClick: () -> Unit,
    onSaveFileExportClick: () -> Unit,
    onRetryModelLoad: () -> Unit,
    onOpenPassphraseDialog: () -> Unit,
    onDismissPassphraseDialog: () -> Unit,
    onConfirmPassphrase: (String) -> Unit,
    onOpenDecryptGuide: () -> Unit,
    onDismissDecryptGuide: () -> Unit,
    onCopyDecryptScript: () -> Unit,
    onClearWorkspace: () -> Unit
) {
    var showClearConfirm by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column {
                        Text(
                            text = "中文转录 · Transcriber",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "本地 AI 识别 · AES-256-GCM 加密",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenPassphraseDialog) {
                        Icon(
                            imageVector = if (uiState.hasPassphrase && !uiState.hasLockedSavedWorkspace) {
                                Icons.Rounded.Lock
                            } else {
                                Icons.Rounded.LockOpen
                            },
                            contentDescription = "加密密码设置",
                            tint = if (uiState.hasPassphrase && !uiState.hasLockedSavedWorkspace) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                    IconButton(onClick = onOpenDecryptGuide) {
                        Icon(
                            imageVector = Icons.Rounded.LaptopMac,
                            contentDescription = "电脑解密说明"
                        )
                    }
                    IconButton(
                        onClick = onSaveFileExportClick,
                        enabled = uiState.workspaceText.isNotEmpty() && uiState.hasPassphrase
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = "另存加密文件"
                        )
                    }
                    IconButton(
                        onClick = { showClearConfirm = true },
                        enabled = uiState.workspaceText.isNotEmpty() && !uiState.isRecording
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "清空工作区"
                        )
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val isBusyStopping = uiState.isStopping
                    val isModelLoading = uiState.modelState is ModelState.Loading

                    if (!uiState.isRecording) {
                        Button(
                            onClick = onStartClick,
                            enabled = !isBusyStopping && !isModelLoading,
                            modifier = Modifier
                                .weight(1.35f)
                                .height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "开始转录 · Start",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    } else {
                        Button(
                            onClick = onStopClick,
                            enabled = !isBusyStopping,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .weight(1.35f)
                                .height(54.dp),
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp)
                        ) {
                            if (isBusyStopping) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onError
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = null
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (isBusyStopping) "正在追加…" else "停止并追加 · Stop",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }

                    FilledTonalButton(
                        onClick = onBluetoothSendClick,
                        enabled = !uiState.isRecording &&
                            !uiState.isStopping &&
                            uiState.workspaceText.isNotEmpty() &&
                            uiState.hasPassphrase &&
                            !uiState.hasLockedSavedWorkspace,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bluetooth,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "蓝牙发送",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatusCard(
                uiState = uiState,
                onRetryModelLoad = onRetryModelLoad,
                onOpenPassphraseDialog = onOpenPassphraseDialog
            )

            AnimatedVisibility(visible = uiState.isRecording || uiState.isStopping) {
                LiveSessionCard(
                    elapsedSeconds = uiState.recordingElapsedSeconds,
                    inputLevel = uiState.inputLevel,
                    finalizedLines = uiState.sessionFinalizedLines,
                    partialText = uiState.sessionPartialText,
                    isStopping = uiState.isStopping
                )
            }

            WorkspaceCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                workspaceText = uiState.workspaceText,
                isDirty = uiState.isDirty,
                isSaving = uiState.isSaving,
                lastSavedAtMillis = uiState.lastSavedAtMillis,
                hasPassphrase = uiState.hasPassphrase,
                isLocked = uiState.hasLockedSavedWorkspace,
                onWorkspaceChange = onWorkspaceChange,
                onSaveNowClick = onSaveNowClick,
                onCopyWorkspaceClick = onCopyWorkspaceClick
            )
        }
    }

    if (uiState.showPassphraseDialog) {
        PassphraseDialog(
            isUnlockMode = uiState.hasLockedSavedWorkspace,
            errorMessage = uiState.passphraseDialogError,
            onDismiss = onDismissPassphraseDialog,
            onConfirm = onConfirmPassphrase
        )
    }

    if (uiState.showDecryptGuideDialog) {
        DecryptGuideDialog(
            onCopyScript = onCopyDecryptScript,
            onDismiss = onDismissDecryptGuide
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空工作区？") },
            text = { Text("此操作会清除当前工作区的所有文本并更新加密存档。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearWorkspace()
                    }
                ) {
                    Text("清空", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun StatusCard(
    uiState: TranscriberUiState,
    onRetryModelLoad: () -> Unit,
    onOpenPassphraseDialog: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (val model = uiState.modelState) {
                ModelState.NotLoaded -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "本地中文 AI 模型待加载",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = onRetryModelLoad, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("加载模型")
                        }
                    }
                }
                is ModelState.Loading -> {
                    Text(
                        text = model.statusText,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    LinearProgressIndicator(
                        progress = { model.progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ModelState.Ready -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "本地中文语音模型已就绪 (离线可用)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                is ModelState.Error -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "模型加载失败: ${model.message}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = onRetryModelLoad, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "重试")
                        }
                    }
                }
            }

            if (!uiState.hasPassphrase || uiState.hasLockedSavedWorkspace) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (uiState.hasLockedSavedWorkspace) {
                            "检测到已加密工作区，请输入密码解锁"
                        } else {
                            "尚未设置加密密码（用于本地自动加密保存和蓝牙传输）"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onOpenPassphraseDialog,
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text(if (uiState.hasLockedSavedWorkspace) "解锁" else "设置密码")
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveSessionCard(
    elapsedSeconds: Int,
    inputLevel: Float,
    finalizedLines: List<String>,
    partialText: String,
    isStopping: Boolean
) {
    val pulseTransition = rememberInfiniteTransition(label = "rec_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .alpha(if (isStopping) 1f else pulseAlpha)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                    )
                    Text(
                        text = if (isStopping) "正在完成最后识别并追加…" else "正在聆听中文语音（点击停止后追加到工作区）",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatElapsed(elapsedSeconds),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.error
                )
            }

            if (!isStopping) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "麦克风音量",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LinearProgressIndicator(
                        progress = { inputLevel.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (inputLevel > 0.12f) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        },
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            val previewText = buildString {
                if (finalizedLines.isNotEmpty()) {
                    append(finalizedLines.joinToString("\n"))
                }
                if (partialText.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append(partialText)
                }
            }

            Text(
                text = previewText.ifBlank { "请开始说话…" },
                style = MaterialTheme.typography.bodyMedium,
                color = if (previewText.isBlank()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 5,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun WorkspaceCard(
    modifier: Modifier = Modifier,
    workspaceText: String,
    isDirty: Boolean,
    isSaving: Boolean,
    lastSavedAtMillis: Long?,
    hasPassphrase: Boolean,
    isLocked: Boolean,
    onWorkspaceChange: (String) -> Unit,
    onSaveNowClick: () -> Unit,
    onCopyWorkspaceClick: () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        tonalElevation = 1.dp,
        shadowElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "工作区 · Workspace (${workspaceText.length} 字)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = when {
                            isSaving -> "正在加密保存…"
                            isLocked -> "等待密码解锁"
                            !hasPassphrase -> "未启用加密保存"
                            isDirty -> "有未保存更改 · 每 10 秒自动加密保存"
                            lastSavedAtMillis != null -> "已加密保存 · ${formatClock(lastSavedAtMillis)}"
                            else -> "工作区已就绪"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row {
                    IconButton(
                        onClick = onSaveNowClick,
                        enabled = !isSaving && !isLocked
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Save,
                            contentDescription = "立即加密保存"
                        )
                    }
                    IconButton(
                        onClick = onCopyWorkspaceClick,
                        enabled = workspaceText.isNotEmpty()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制工作区文本"
                        )
                    }
                }
            }

            OutlinedTextField(
                value = workspaceText,
                onValueChange = onWorkspaceChange,
                enabled = !isLocked,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                placeholder = {
                    Text("按下「开始转录」说中文，点击「停止并追加」后文本会自动追加到这里…")
                },
                textStyle = MaterialTheme.typography.bodyLarge,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                )
            )
        }
    }
}

@Composable
private fun PassphraseDialog(
    isUnlockMode: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (isUnlockMode) "解锁加密工作区" else "设置加密密码")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (isUnlockMode) {
                        "请输入之前设置的加密密码，以解密恢复已保存的工作区。"
                    } else {
                        "文本将使用 AES-256-GCM 加密保存到本地（每 10 秒自动保存），通过蓝牙发送到电脑后需使用此密码解密。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = passphrase,
                    onValueChange = {
                        passphrase = it
                        localError = null
                    },
                    label = { Text("加密密码") },
                    singleLine = true,
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "显示或隐藏密码"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (!isUnlockMode) {
                    OutlinedTextField(
                        value = confirmPassphrase,
                        onValueChange = {
                            confirmPassphrase = it
                            localError = null
                        },
                        label = { Text("确认密码") },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val displayError = localError ?: errorMessage
                if (!displayError.isNullOrBlank()) {
                    Text(
                        text = displayError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (passphrase.length < 4) {
                        localError = "密码至少需要 4 个字符。"
                    } else if (!isUnlockMode && passphrase != confirmPassphrase) {
                        localError = "两次输入的密码不一致。"
                    } else {
                        onConfirm(passphrase)
                    }
                }
            ) {
                Text(if (isUnlockMode) "解锁" else "保存密码")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun DecryptGuideDialog(
    onCopyScript: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("在电脑上解密 .trb.enc 文件") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "通过蓝牙将 .trb.enc 文件发送到电脑后，使用下方 Python 脚本和您设置的密码即可解密还原 UTF-8 中文文本：",
                    style = MaterialTheme.typography.bodySmall
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = WorkspaceCrypto.laptopPythonDecryptSnippet(),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(10.dp)
                    )
                }
                Text(
                    text = "运行命令：python3 decrypt.py transcript_xxxx.trb.enc",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onCopyScript) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("复制脚本")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

private fun formatElapsed(totalSeconds: Int): String {
    val mins = totalSeconds / 60
    val secs = totalSeconds % 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun formatClock(millis: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(millis))

private fun copyToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

@Preview(showBackground = true)
@Composable
private fun TranscriberScreenPreview() {
    TranscriberTheme {
        TranscriberScreen(
            uiState = TranscriberUiState(
                workspaceText = "今天下午三点开会讨论项目进度。\n记得把会议纪要加密后通过蓝牙发到电脑。",
                modelState = ModelState.Ready,
                hasPassphrase = true,
                lastSavedAtMillis = 1764710000000L
            ),
            onStartClick = {},
            onStopClick = {},
            onWorkspaceChange = {},
            onSaveNowClick = {},
            onCopyWorkspaceClick = {},
            onBluetoothSendClick = {},
            onSaveFileExportClick = {},
            onRetryModelLoad = {},
            onOpenPassphraseDialog = {},
            onDismissPassphraseDialog = {},
            onConfirmPassphrase = {},
            onOpenDecryptGuide = {},
            onDismissDecryptGuide = {},
            onCopyDecryptScript = {},
            onClearWorkspace = {}
        )
    }
}
