package com.example.transcriber.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.transcriber.asr.ChineseSpeechTranscriber
import com.example.transcriber.asr.ModelState
import com.example.transcriber.crypto.PassphraseStore
import com.example.transcriber.data.WorkspaceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

data class TranscriberUiState(
    val workspaceText: String = "",
    val isRecording: Boolean = false,
    val isStopping: Boolean = false,
    val recordingElapsedSeconds: Int = 0,
    val inputLevel: Float = 0f,
    val sessionFinalizedLines: List<String> = emptyList(),
    val sessionPartialText: String = "",
    val modelState: ModelState = ModelState.NotLoaded,
    val hasPassphrase: Boolean = false,
    val hasLockedSavedWorkspace: Boolean = false,
    val isDirty: Boolean = false,
    val isSaving: Boolean = false,
    val lastSavedAtMillis: Long? = null,
    val saveError: String? = null,
    val statusMessage: String? = null,
    val showPassphraseDialog: Boolean = false,
    val passphraseDialogError: String? = null,
    val showDecryptGuideDialog: Boolean = false
)

class TranscriberViewModel(app: Application) : AndroidViewModel(app) {

    private val speechTranscriber = ChineseSpeechTranscriber(app)
    private val passphraseStore = PassphraseStore(app)
    private val repository = WorkspaceRepository(app)
    private val saveMutex = Mutex()

    private val _uiState = MutableStateFlow(TranscriberUiState())
    val uiState: StateFlow<TranscriberUiState> = _uiState.asStateFlow()

    private var timerJob: Job? = null
    private var modelLoadJob: Job? = null

    init {
        observeTranscriber()
        initializeWorkspaceAndModel()
        startPeriodicAutoSave()
    }

    private fun observeTranscriber() {
        viewModelScope.launch {
            speechTranscriber.modelState.collect { modelState ->
                _uiState.update { it.copy(modelState = modelState) }
            }
        }
        viewModelScope.launch {
            speechTranscriber.sessionSnapshot.collect { snapshot ->
                _uiState.update {
                    it.copy(
                        sessionFinalizedLines = snapshot.finalizedLines,
                        sessionPartialText = snapshot.partialText
                    )
                }
            }
        }
        viewModelScope.launch {
            speechTranscriber.inputLevel.collect { level ->
                _uiState.update { it.copy(inputLevel = level) }
            }
        }
    }

    private fun initializeWorkspaceAndModel() {
        viewModelScope.launch {
            val savedExists = withContext(Dispatchers.IO) { repository.hasSavedWorkspace() }
            val passphrase = withContext(Dispatchers.IO) { passphraseStore.getPassphrase() }

            if (passphrase != null) {
                if (savedExists) {
                    try {
                        val loaded = withContext(Dispatchers.IO) {
                            repository.loadWorkspace(passphrase)
                        }
                        _uiState.update {
                            it.copy(
                                workspaceText = loaded,
                                hasPassphrase = true,
                                hasLockedSavedWorkspace = false,
                                isDirty = false,
                                lastSavedAtMillis = System.currentTimeMillis()
                            )
                        }
                    } catch (_: Exception) {
                        _uiState.update {
                            it.copy(
                                hasPassphrase = true,
                                hasLockedSavedWorkspace = true,
                                showPassphraseDialog = true,
                                passphraseDialogError = "无法用当前密钥解密已保存的工作区，请重新输入密码。"
                            )
                        }
                    } finally {
                        passphrase.fill('\u0000')
                    }
                } else {
                    passphrase.fill('\u0000')
                    _uiState.update { it.copy(hasPassphrase = true) }
                }
            } else {
                _uiState.update {
                    it.copy(
                        hasPassphrase = false,
                        hasLockedSavedWorkspace = savedExists,
                        showPassphraseDialog = true
                    )
                }
            }
        }

        loadModel()
    }

    private fun startPeriodicAutoSave() {
        viewModelScope.launch {
            while (isActive) {
                delay(AUTO_SAVE_INTERVAL_MS)
                val state = _uiState.value
                if (state.isDirty && state.hasPassphrase && !state.hasLockedSavedWorkspace) {
                    saveWorkspaceInternal()
                }
            }
        }
    }

    fun loadModel() {
        if (modelLoadJob?.isActive == true) return
        modelLoadJob = viewModelScope.launch {
            speechTranscriber.ensureModelLoaded()
        }
    }

    fun startRecording() {
        val current = _uiState.value
        if (current.isRecording || current.isStopping) return

        if (!current.hasPassphrase || current.hasLockedSavedWorkspace) {
            _uiState.update {
                it.copy(
                    showPassphraseDialog = true,
                    passphraseDialogError = "请先设置或解锁加密密码，再开始语音转录。"
                )
            }
            return
        }

        viewModelScope.launch {
            if (_uiState.value.modelState !is ModelState.Ready) {
                val loadResult = speechTranscriber.ensureModelLoaded()
                if (loadResult.isFailure) {
                    _uiState.update {
                        it.copy(statusMessage = "本地中文模型尚未就绪，请检查首次下载网络。")
                    }
                    return@launch
                }
            }

            try {
                _uiState.update {
                    it.copy(
                        isRecording = true,
                        recordingElapsedSeconds = 0,
                        sessionFinalizedLines = emptyList(),
                        sessionPartialText = "",
                        statusMessage = null
                    )
                }
                startRecordingTimer()
                speechTranscriber.startSession { error ->
                    timerJob?.cancel()
                    _uiState.update {
                        it.copy(
                            isRecording = false,
                            isStopping = false,
                            statusMessage = "录音出错: ${error.message ?: "未知错误"}"
                        )
                    }
                }
            } catch (e: Exception) {
                timerJob?.cancel()
                _uiState.update {
                    it.copy(
                        isRecording = false,
                        isStopping = false,
                        statusMessage = "无法启动录音: ${e.message ?: "请检查麦克风权限"}"
                    )
                }
            }
        }
    }

    fun stopRecording() {
        val current = _uiState.value
        if (!current.isRecording || current.isStopping) return

        timerJob?.cancel()
        _uiState.update { it.copy(isStopping = true) }

        viewModelScope.launch {
            val stopResult = speechTranscriber.stopSessionAndCollect()
            val transcribed = stopResult.text
            if (transcribed.isNotBlank()) {
                _uiState.update { state ->
                    val appended = appendToWorkspace(state.workspaceText, transcribed)
                    state.copy(
                        workspaceText = appended,
                        isRecording = false,
                        isStopping = false,
                        recordingElapsedSeconds = 0,
                        inputLevel = 0f,
                        sessionFinalizedLines = emptyList(),
                        sessionPartialText = "",
                        isDirty = true,
                        statusMessage = "已将转录文本追加到工作区"
                    )
                }
                saveWorkspaceInternal()
            } else {
                val emptyMessage = when {
                    !stopResult.errorMessage.isNullOrBlank() ->
                        "识别异常: ${stopResult.errorMessage}"
                    !stopResult.hadAudibleSignal ->
                        "未检测到麦克风声音（模拟器请开启 Virtual microphone uses host audio input）"
                    else ->
                        "未检测到清晰中文语音，请靠近麦克风并放慢语速重试"
                }
                _uiState.update { state ->
                    state.copy(
                        isRecording = false,
                        isStopping = false,
                        recordingElapsedSeconds = 0,
                        inputLevel = 0f,
                        sessionFinalizedLines = emptyList(),
                        sessionPartialText = "",
                        statusMessage = emptyMessage
                    )
                }
            }
        }
    }

    fun onWorkspaceTextChanged(newText: String) {
        _uiState.update {
            it.copy(
                workspaceText = newText,
                isDirty = true,
                saveError = null
            )
        }
    }

    fun saveNow() {
        viewModelScope.launch {
            if (!_uiState.value.hasPassphrase || _uiState.value.hasLockedSavedWorkspace) {
                _uiState.update {
                    it.copy(
                        showPassphraseDialog = true,
                        passphraseDialogError = "请先设置加密密码后再保存。"
                    )
                }
                return@launch
            }
            saveWorkspaceInternal()
        }
    }

    fun onAppBackgrounded() {
        val state = _uiState.value
        if (state.isDirty && state.hasPassphrase && !state.hasLockedSavedWorkspace) {
            viewModelScope.launch {
                saveWorkspaceInternal()
            }
        }
    }

    fun openPassphraseDialog() {
        _uiState.update { it.copy(showPassphraseDialog = true, passphraseDialogError = null) }
    }

    fun dismissPassphraseDialog() {
        _uiState.update { it.copy(showPassphraseDialog = false, passphraseDialogError = null) }
    }

    fun setOrUnlockPassphrase(passphrase: String) {
        if (passphrase.length < 4) {
            _uiState.update {
                it.copy(passphraseDialogError = "密码至少需要 4 个字符（建议更长）。")
            }
            return
        }

        viewModelScope.launch {
            val chars = passphrase.toCharArray()
            try {
                if (_uiState.value.hasLockedSavedWorkspace && withContext(Dispatchers.IO) { repository.hasSavedWorkspace() }) {
                    val decrypted = withContext(Dispatchers.IO) {
                        repository.loadWorkspace(chars)
                    }
                    withContext(Dispatchers.IO) {
                        passphraseStore.savePassphrase(passphrase)
                    }
                    _uiState.update {
                        it.copy(
                            workspaceText = decrypted,
                            hasPassphrase = true,
                            hasLockedSavedWorkspace = false,
                            isDirty = false,
                            lastSavedAtMillis = System.currentTimeMillis(),
                            showPassphraseDialog = false,
                            passphraseDialogError = null,
                            statusMessage = "已解锁并加载加密工作区"
                        )
                    }
                } else {
                    withContext(Dispatchers.IO) {
                        passphraseStore.savePassphrase(passphrase)
                    }
                    _uiState.update {
                        it.copy(
                            hasPassphrase = true,
                            hasLockedSavedWorkspace = false,
                            showPassphraseDialog = false,
                            passphraseDialogError = null,
                            isDirty = true,
                            statusMessage = "加密密码已保存，工作区将每 ${AUTO_SAVE_INTERVAL_MS / 1000} 秒自动加密保存"
                        )
                    }
                    saveWorkspaceInternal()
                }
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(passphraseDialogError = "密码不正确，无法解密现有工作区。")
                }
            } finally {
                chars.fill('\u0000')
            }
        }
    }

    fun openDecryptGuideDialog() {
        _uiState.update { it.copy(showDecryptGuideDialog = true) }
    }

    fun dismissDecryptGuideDialog() {
        _uiState.update { it.copy(showDecryptGuideDialog = false) }
    }

    fun clearWorkspace() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    workspaceText = "",
                    isDirty = true,
                    statusMessage = "工作区已清空"
                )
            }
            if (_uiState.value.hasPassphrase && !_uiState.value.hasLockedSavedWorkspace) {
                saveWorkspaceInternal()
            } else {
                withContext(Dispatchers.IO) { repository.clearSavedWorkspace() }
                _uiState.update { it.copy(hasLockedSavedWorkspace = false, isDirty = false) }
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    suspend fun prepareEncryptedExportFile(): Result<File> = saveMutex.withLock {
        val state = _uiState.value
        if (!state.hasPassphrase || state.hasLockedSavedWorkspace) {
            _uiState.update {
                it.copy(
                    showPassphraseDialog = true,
                    passphraseDialogError = "请先设置加密密码再导出文件。"
                )
            }
            return Result.failure(IllegalStateException("Passphrase is not set."))
        }

        val passphrase = withContext(Dispatchers.IO) { passphraseStore.getPassphrase() }
            ?: return Result.failure(IllegalStateException("Passphrase missing."))

        return try {
            val file = withContext(Dispatchers.IO) {
                repository.saveWorkspace(state.workspaceText, passphrase)
                repository.createEncryptedExportFile(state.workspaceText, passphrase)
            }
            _uiState.update {
                it.copy(
                    isDirty = false,
                    lastSavedAtMillis = System.currentTimeMillis(),
                    saveError = null
                )
            }
            Result.success(file)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private suspend fun saveWorkspaceInternal() {
        saveMutex.withLock {
            val textSnapshot = _uiState.value.workspaceText
            val passphrase = withContext(Dispatchers.IO) { passphraseStore.getPassphrase() }
                ?: return

            _uiState.update { it.copy(isSaving = true, saveError = null) }
            try {
                withContext(Dispatchers.IO) {
                    repository.saveWorkspace(textSnapshot, passphrase)
                }
                _uiState.update { current ->
                    val stillDirty = current.workspaceText != textSnapshot
                    current.copy(
                        isSaving = false,
                        isDirty = stillDirty,
                        lastSavedAtMillis = System.currentTimeMillis(),
                        saveError = null
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        saveError = e.message ?: "加密保存失败"
                    )
                }
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    private fun startRecordingTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1_000L)
                _uiState.update { it.copy(recordingElapsedSeconds = it.recordingElapsedSeconds + 1) }
            }
        }
    }

    private fun appendToWorkspace(existing: String, addition: String): String {
        val cleanAddition = addition.trim()
        if (cleanAddition.isEmpty()) return existing
        if (existing.isBlank()) return cleanAddition
        val separator = if (existing.endsWith("\n")) "" else "\n"
        return existing + separator + cleanAddition
    }

    override fun onCleared() {
        timerJob?.cancel()
        modelLoadJob?.cancel()
        speechTranscriber.close()
    }

    companion object {
        const val AUTO_SAVE_INTERVAL_MS = 10_000L
    }
}
