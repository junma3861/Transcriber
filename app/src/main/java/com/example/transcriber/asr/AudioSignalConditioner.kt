package com.example.transcriber.asr

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Cleans up 16 kHz PCM16 microphone audio before feeding Moonshine VAD/ASR:
 * 1. Removes DC offset & sub-12 Hz rumble via a 1st-order high-pass filter.
 * 2. Applies gentle adaptive gain only when speech is present and unusually quiet
 *    (common on Android emulator virtual microphones), without amplifying silence noise floors.
 * 3. Soft-limits peaks to prevent harsh clipping.
 */
internal class AudioSignalConditioner {

    class ProcessedChunk(
        val samples: FloatArray,
        val displayLevel: Float,
        val isAudible: Boolean
    )

    private var prevInput = 0f
    private var prevOutput = 0f
    private var currentGain = 1.0f

    fun reset() {
        prevInput = 0f
        prevOutput = 0f
        currentGain = 1.0f
    }

    fun process(pcm16: ShortArray, count: Int): ProcessedChunk {
        if (count <= 0) {
            return ProcessedChunk(FloatArray(0), 0f, false)
        }

        val filtered = FloatArray(count)
        var sumSq = 0.0
        var peak = 0f

        for (i in 0 until count) {
            val x = pcm16[i] / 32768.0f
            val y = x - prevInput + DC_BLOCK_ALPHA * prevOutput
            prevInput = x
            prevOutput = y
            filtered[i] = y

            val absY = abs(y)
            if (absY > peak) peak = absY
            sumSq += (y * y).toDouble()
        }

        val rawRms = sqrt(sumSq / count).toFloat()
        val isAudible = rawRms >= AUDIBLE_RMS_THRESHOLD || peak >= AUDIBLE_PEAK_THRESHOLD

        if (rawRms > NOISE_GATE_RMS) {
            val rawDesiredGain = (TARGET_SPEECH_RMS / rawRms).coerceIn(1.0f, MAX_GAIN)
            val peakSafeGain = if (peak > 1e-4f) {
                (PEAK_CEILING / peak).coerceAtLeast(1.0f)
            } else {
                MAX_GAIN
            }
            val targetGain = minOf(rawDesiredGain, peakSafeGain)
            val rate = if (targetGain < currentGain) GAIN_ATTACK_ALPHA else GAIN_RELEASE_ALPHA
            currentGain += rate * (targetGain - currentGain)
        } else {
            // Slowly relax gain back to unity during silence so noise floor isn't boosted.
            currentGain += GAIN_IDLE_DECAY * (1.0f - currentGain)
        }

        if (currentGain > 1.001f) {
            for (i in 0 until count) {
                filtered[i] = softLimit(filtered[i] * currentGain)
            }
        }

        val postRms = (rawRms * currentGain).coerceAtLeast(1e-6f)
        val db = 20f * log10(postRms)
        val displayLevel = ((db - METER_MIN_DB) / (METER_MAX_DB - METER_MIN_DB)).coerceIn(0f, 1f)

        return ProcessedChunk(
            samples = filtered,
            displayLevel = displayLevel,
            isAudible = isAudible
        )
    }

    private fun softLimit(sample: Float): Float {
        val magnitude = abs(sample)
        if (magnitude <= SOFT_KNEE) return sample
        val excess = magnitude - SOFT_KNEE
        val compressed = SOFT_KNEE + SOFT_HEADROOM * tanh(excess / SOFT_HEADROOM)
        return sign(sample) * compressed.coerceAtMost(0.99f)
    }

    companion object {
        private const val DC_BLOCK_ALPHA = 0.995f
        private const val AUDIBLE_RMS_THRESHOLD = 0.002f
        private const val AUDIBLE_PEAK_THRESHOLD = 0.008f
        private const val NOISE_GATE_RMS = 0.0025f
        private const val TARGET_SPEECH_RMS = 0.10f
        private const val PEAK_CEILING = 0.85f
        private const val MAX_GAIN = 8.0f
        private const val GAIN_ATTACK_ALPHA = 0.35f
        private const val GAIN_RELEASE_ALPHA = 0.12f
        private const val GAIN_IDLE_DECAY = 0.02f
        private const val SOFT_KNEE = 0.90f
        private const val SOFT_HEADROOM = 0.09f
        private const val METER_MIN_DB = -55f
        private const val METER_MAX_DB = -10f
    }
}
