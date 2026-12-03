package com.example.transcriber.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import ai.moonshine.voice.AssetDownloader
import ai.moonshine.voice.JNI
import ai.moonshine.voice.ModelCache
import ai.moonshine.voice.ModelSpec
import ai.moonshine.voice.TranscriptEvent
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ModelState {
    data object NotLoaded : ModelState
    data class Loading(val progress: Float, val statusText: String) : ModelState
    data object Ready : ModelState
    data class Error(val message: String) : ModelState
}

data class SessionTranscriptSnapshot(
    val finalizedLines: List<String> = emptyList(),
    val partialText: String = ""
)

data class SessionStopResult(
    val text: String,
    val hadAudibleSignal: Boolean,
    val errorMessage: String? = null
)

class ChineseSpeechTranscriber(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val modelSpec = ModelSpec.stt(LANGUAGE_ZH, MODEL_ARCH, false)
    private val downloader = AssetDownloader()

    private val workerScope = CoroutineScope(SupervisorJob())

    private var transcriber: Transcriber? = null

    private val isRecordingFlag = AtomicBoolean(false)
    private val hadAudibleSignalFlag = AtomicBoolean(false)
    @Volatile
    private var lastTranscriptError: String? = null
    @Volatile
    private var activeCaptureThread: Thread? = null
    @Volatile
    private var activeWorkerThread: Thread? = null

    private val sessionLock = Any()
    private var activeStreamHandle: Int = -1
    private val sessionLineTexts = LinkedHashMap<Long, String>()
    private val completedLineIds = HashSet<Long>()

    private val _modelState = MutableStateFlow<ModelState>(ModelState.NotLoaded)
    val modelState: StateFlow<ModelState> = _modelState.asStateFlow()

    private val _sessionSnapshot = MutableStateFlow(SessionTranscriptSnapshot())
    val sessionSnapshot: StateFlow<SessionTranscriptSnapshot> = _sessionSnapshot.asStateFlow()

    private val _inputLevel = MutableStateFlow(0f)
    val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()

    fun isModelCachedLocally(): Boolean {
        val dir = ModelCache.directoryFor(appContext, modelSpec, null)
        return downloader.isModelPresent(dir, modelSpec)
    }

    suspend fun ensureModelLoaded(): Result<Unit> = withContext(Dispatchers.IO) {
        if (transcriber?.isLoaded == true) {
            _modelState.value = ModelState.Ready
            return@withContext Result.success(Unit)
        }

        try {
            val dir = ModelCache.directoryFor(appContext, modelSpec, null)
            val alreadyCached = downloader.isModelPresent(dir, modelSpec)
            if (!alreadyCached) {
                _modelState.value = ModelState.Loading(0f, "正在下载本地中文模型…")
            } else {
                _modelState.value = ModelState.Loading(0.9f, "正在加载本地中文模型…")
            }

            downloader.ensureModelPresent(dir, modelSpec) { relativePath, fileIndex, totalFiles, bytesDownloaded, bytesTotal ->
                val withinFile = if (bytesTotal > 0L) bytesDownloaded.toFloat() / bytesTotal.toFloat() else 0f
                val overall = if (totalFiles > 0) ((fileIndex - 1) + withinFile) / totalFiles.toFloat() else withinFile
                val pct = (overall * 100f).toInt().coerceIn(0, 100)
                _modelState.value = ModelState.Loading(
                    progress = overall.coerceIn(0f, 1f),
                    statusText = "下载本地中文模型 ($pct%) · $relativePath"
                )
            }

            _modelState.value = ModelState.Loading(1f, "正在初始化本地语音引擎…")
            val options = listOf(
                TranscriberOption("max_tokens_per_second", "13.0"),
                TranscriberOption("vad_threshold", "0.32"),
                TranscriberOption("vad_window_duration", "0.4"),
                TranscriberOption("vad_look_behind_sample_count", "12000")
            )
            val loadedTranscriber = Transcriber(options).apply {
                updateInterval = 0.5
                loadFromFiles(dir.absolutePath, MODEL_ARCH)
                addListener(::onTranscriptEvent)
            }

            transcriber = loadedTranscriber
            _modelState.value = ModelState.Ready
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val message = e.message ?: "无法加载本地中文识别模型"
            _modelState.value = ModelState.Error(message)
            Result.failure(e)
        }
    }

    @SuppressLint("MissingPermission")
    fun startSession(onAsyncError: (Throwable) -> Unit) {
        val loaded = transcriber
        check(loaded != null && loaded.isLoaded) { "Model is not loaded yet." }
        if (!isRecordingFlag.compareAndSet(false, true)) return

        hadAudibleSignalFlag.set(false)
        lastTranscriptError = null
        _inputLevel.value = 0f

        synchronized(sessionLock) {
            sessionLineTexts.clear()
            completedLineIds.clear()
            _sessionSnapshot.value = SessionTranscriptSnapshot()
        }

        val audioQueue = LinkedBlockingQueue<FloatArray>()
        val captureFinished = AtomicBoolean(false)
        val errorReported = AtomicBoolean(false)

        fun reportAsyncError(t: Throwable) {
            if (errorReported.compareAndSet(false, true)) {
                isRecordingFlag.set(false)
                _inputLevel.value = 0f
                workerScope.launch(Dispatchers.Main) { onAsyncError(t) }
            }
        }

        val captureThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var audioRecord: AudioRecord? = null
            val conditioner = AudioSignalConditioner()
            var lastMeterUpdateMs = 0L

            try {
                val minBufBytes = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(SAMPLE_RATE_HZ / 2)

                // Large ring buffer (~2s) prevents OS/emulator scheduling jitter from dropping frames.
                val bufferBytes = maxOf(minBufBytes * 4, SAMPLE_RATE_HZ * 2 * 2)
                audioRecord = createAudioRecord(bufferBytes)
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Microphone failed to initialize.")
                }

                audioRecord.startRecording()
                val shortBuffer = ShortArray(CHUNK_SAMPLES)

                while (isRecordingFlag.get() && !Thread.currentThread().isInterrupted) {
                    val readCount = audioRecord.read(shortBuffer, 0, shortBuffer.size)
                    if (readCount > 0) {
                        val processed = conditioner.process(shortBuffer, readCount)
                        if (processed.isAudible) {
                            hadAudibleSignalFlag.set(true)
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastMeterUpdateMs >= METER_UPDATE_INTERVAL_MS) {
                            _inputLevel.value = processed.displayLevel
                            lastMeterUpdateMs = now
                        }
                        audioQueue.offer(processed.samples)
                    } else if (readCount < 0) {
                        throw IllegalStateException("AudioRecord read error: $readCount")
                    }
                }

                try {
                    audioRecord.stop()
                } catch (_: IllegalStateException) {
                }

                // Flush remaining buffered audio after stop
                while (true) {
                    val tailCount = audioRecord.read(shortBuffer, 0, shortBuffer.size, AudioRecord.READ_NON_BLOCKING)
                    if (tailCount > 0) {
                        val processed = conditioner.process(shortBuffer, tailCount)
                        if (processed.isAudible) {
                            hadAudibleSignalFlag.set(true)
                        }
                        audioQueue.offer(processed.samples)
                    } else {
                        break
                    }
                }
            } catch (t: Throwable) {
                reportAsyncError(t)
            } finally {
                captureFinished.set(true)
                _inputLevel.value = 0f
                try {
                    audioRecord?.release()
                } catch (_: Throwable) {
                }
            }
        }, "zh-mic-capture").apply {
            isDaemon = true
        }

        val workerThread = Thread({
            var streamHandle = -1
            val fallbackChunks = ArrayDeque<FloatArray>()
            var fallbackTotalSamples = 0

            try {
                streamHandle = loaded.createStream()
                synchronized(sessionLock) {
                    activeStreamHandle = streamHandle
                }
                loaded.startStream(streamHandle)

                val batch = ArrayList<FloatArray>(16)
                while (!Thread.currentThread().isInterrupted) {
                    val first = audioQueue.poll(40L, TimeUnit.MILLISECONDS)
                    if (first != null) {
                        batch.clear()
                        batch.add(first)
                        audioQueue.drainTo(batch)

                        val coalesced = coalesceChunks(batch)
                        if (coalesced.isNotEmpty()) {
                            fallbackChunks.addLast(coalesced)
                            fallbackTotalSamples += coalesced.size
                            while (fallbackTotalSamples > MAX_FALLBACK_SAMPLES && fallbackChunks.isNotEmpty()) {
                                fallbackTotalSamples -= fallbackChunks.removeFirst().size
                            }

                            loaded.addAudioToStream(streamHandle, coalesced, SAMPLE_RATE_HZ)
                        }
                    } else if (captureFinished.get() && audioQueue.isEmpty()) {
                        break
                    }
                }

                loaded.stopStream(streamHandle)

                val hasLines = synchronized(sessionLock) {
                    sessionLineTexts.values.any { it.isNotBlank() }
                }
                if (!hasLines && hadAudibleSignalFlag.get() && fallbackTotalSamples >= MIN_FALLBACK_SAMPLES) {
                    val fallbackAudio = coalesceChunks(fallbackChunks)
                    try {
                        val fallbackTranscript = loaded.transcribeWithoutStreaming(fallbackAudio, SAMPLE_RATE_HZ)
                        val fallbackLines = fallbackTranscript?.lines
                            ?.mapNotNull { it.text?.trim() }
                            ?.filter { it.isNotEmpty() }
                            .orEmpty()
                        if (fallbackLines.isNotEmpty()) {
                            synchronized(sessionLock) {
                                fallbackLines.forEachIndexed { idx, lineText ->
                                    val syntheticId = -(idx.toLong() + 1L)
                                    sessionLineTexts[syntheticId] = lineText
                                    completedLineIds.add(syntheticId)
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "Fallback non-streaming pass failed", t)
                    }
                }
            } catch (t: Throwable) {
                reportAsyncError(t)
            } finally {
                if (streamHandle >= 0) {
                    try {
                        loaded.freeStream(streamHandle)
                    } catch (_: Throwable) {
                    }
                }
                synchronized(sessionLock) {
                    if (activeStreamHandle == streamHandle) {
                        activeStreamHandle = -1
                    }
                }
            }
        }, "zh-asr-worker").apply {
            isDaemon = true
        }

        activeCaptureThread = captureThread
        activeWorkerThread = workerThread
        workerThread.start()
        captureThread.start()
    }

    suspend fun stopSessionAndCollect(): SessionStopResult = withContext(Dispatchers.IO) {
        isRecordingFlag.set(false)
        _inputLevel.value = 0f

        val captureThread = activeCaptureThread
        val workerThread = activeWorkerThread
        activeCaptureThread = null
        activeWorkerThread = null

        if (captureThread != null && captureThread.isAlive) {
            captureThread.join(2_000L)
        }
        if (workerThread != null && workerThread.isAlive) {
            workerThread.join(15_000L)
        }

        synchronized(sessionLock) {
            val collected = sessionLineTexts.values
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString(separator = "\n")
            sessionLineTexts.clear()
            completedLineIds.clear()
            _sessionSnapshot.value = SessionTranscriptSnapshot()
            SessionStopResult(
                text = collected,
                hadAudibleSignal = hadAudibleSignalFlag.get(),
                errorMessage = lastTranscriptError
            )
        }
    }

    private fun onTranscriptEvent(event: TranscriptEvent) {
        when (event) {
            is TranscriptEvent.LineStarted -> {
                updateLine(event.streamHandle, event.line.id, event.line.text, completed = false)
            }
            is TranscriptEvent.LineUpdated -> {
                updateLine(event.streamHandle, event.line.id, event.line.text, completed = event.line.isComplete)
            }
            is TranscriptEvent.LineTextChanged -> {
                updateLine(event.streamHandle, event.line.id, event.line.text, completed = event.line.isComplete)
            }
            is TranscriptEvent.LineCompleted -> {
                updateLine(event.streamHandle, event.line.id, event.line.text, completed = true)
            }
            is TranscriptEvent.Error -> {
                val msg = event.cause?.message
                if (!msg.isNullOrBlank()) {
                    lastTranscriptError = msg
                }
                Log.w(TAG, "Transcript error on stream ${event.streamHandle}", event.cause)
            }
            is TranscriptEvent.LineSpeakersChanged -> Unit
        }
    }

    private fun updateLine(streamHandle: Int, lineId: Long, rawText: String?, completed: Boolean) {
        val text = rawText?.trim().orEmpty()
        synchronized(sessionLock) {
            if (activeStreamHandle != streamHandle) return

            // If a newer line starts while an older line wasn't explicitly marked complete,
            // treat older lines as finalized for live display ordering.
            if (!completed && sessionLineTexts.isNotEmpty() && !sessionLineTexts.containsKey(lineId)) {
                completedLineIds.addAll(sessionLineTexts.keys)
            }

            if (text.isNotEmpty()) {
                sessionLineTexts[lineId] = text
            }
            if (completed) {
                completedLineIds.add(lineId)
            }

            val finalized = mutableListOf<String>()
            val partials = mutableListOf<String>()
            for ((id, lineText) in sessionLineTexts) {
                if (lineText.isBlank()) continue
                if (completedLineIds.contains(id)) {
                    finalized += lineText
                } else {
                    partials += lineText
                }
            }
            _sessionSnapshot.value = SessionTranscriptSnapshot(
                finalizedLines = finalized,
                partialText = partials.joinToString(" ")
            )
        }
    }

    private fun coalesceChunks(chunks: Collection<FloatArray>): FloatArray {
        if (chunks.isEmpty()) return FloatArray(0)
        if (chunks.size == 1) return chunks.first()
        var total = 0
        for (chunk in chunks) total += chunk.size
        val result = FloatArray(total)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, result, offset, chunk.size)
            offset += chunk.size
        }
        return result
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord {
        val micRec = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes
        )
        if (micRec.state == AudioRecord.STATE_INITIALIZED) {
            return micRec
        }
        micRec.release()
        return AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes
        )
    }

    override fun close() {
        isRecordingFlag.set(false)
        _inputLevel.value = 0f
        activeCaptureThread?.let { thread ->
            if (thread.isAlive) {
                thread.interrupt()
                try {
                    thread.join(1_000L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        activeWorkerThread?.let { thread ->
            if (thread.isAlive) {
                thread.interrupt()
                try {
                    thread.join(1_500L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        activeCaptureThread = null
        activeWorkerThread = null
        transcriber?.close()
        transcriber = null
        workerScope.cancel()
    }

    companion object {
        private const val TAG = "ChineseSpeechTranscriber"
        private const val LANGUAGE_ZH = "zh"
        private const val MODEL_ARCH = JNI.MOONSHINE_MODEL_ARCH_TINY_STREAMING
        private const val SAMPLE_RATE_HZ = 16_000
        private const val CHUNK_SAMPLES = 512
        private const val METER_UPDATE_INTERVAL_MS = 60L
        private const val MAX_FALLBACK_SAMPLES = SAMPLE_RATE_HZ * 30
        private const val MIN_FALLBACK_SAMPLES = SAMPLE_RATE_HZ / 3
    }
}
