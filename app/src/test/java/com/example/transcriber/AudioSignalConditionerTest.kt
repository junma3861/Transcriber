package com.example.transcriber

import com.example.transcriber.asr.AudioSignalConditioner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioSignalConditionerTest {

    @Test
    fun silence_isNotAudibleAndNotAmplified() {
        val conditioner = AudioSignalConditioner()
        val silent = ShortArray(512) { 0 }

        val result = conditioner.process(silent, silent.size)

        assertFalse(result.isAudible)
        assertEquals(0f, result.displayLevel, 1e-4f)
        assertTrue(result.samples.all { abs(it) < 1e-6f })
    }

    @Test
    fun dcOffset_isBlocked() {
        val conditioner = AudioSignalConditioner()
        val dcChunk = ShortArray(512) { 4000 }

        // Run a few chunks for the 1st-order DC blocker to settle
        var last = conditioner.process(dcChunk, dcChunk.size)
        repeat(10) {
            last = conditioner.process(dcChunk, dcChunk.size)
        }

        val meanAbs = last.samples.map { abs(it) }.average()
        assertTrue("Expected DC offset to settle near zero, was $meanAbs", meanAbs < 0.01)
    }

    @Test
    fun quietSpeech_isBoostedWithoutClipping() {
        val conditioner = AudioSignalConditioner()
        // Quiet 440 Hz sine wave (~ -34 dBFS, amplitude 650 / 32768 ≈ 0.02)
        val quietTone = ShortArray(512) { idx ->
            (650.0 * sin(2.0 * PI * 440.0 * idx / 16_000.0)).toInt().toShort()
        }

        var result = conditioner.process(quietTone, quietTone.size)
        repeat(12) {
            result = conditioner.process(quietTone, quietTone.size)
        }

        assertTrue(result.isAudible)
        val outputPeak = result.samples.maxOf { abs(it) }
        assertTrue("Expected quiet speech to be boosted > 0.05, was $outputPeak", outputPeak > 0.05f)
        assertTrue("Expected no hard clipping above 0.99, was $outputPeak", outputPeak <= 0.99f)
        assertTrue("Expected visible input meter > 0.25, was ${result.displayLevel}", result.displayLevel > 0.25f)
    }

    @Test
    fun loudSpeech_isNotAttenuatedBelowUnityOrHardClipped() {
        val conditioner = AudioSignalConditioner()
        val loudTone = ShortArray(512) { idx ->
            (20_000.0 * sin(2.0 * PI * 440.0 * idx / 16_000.0)).toInt().toShort()
        }

        val result = conditioner.process(loudTone, loudTone.size)

        assertTrue(result.isAudible)
        val outputPeak = result.samples.maxOf { abs(it) }
        assertTrue(outputPeak in 0.5f..0.99f)
    }
}
