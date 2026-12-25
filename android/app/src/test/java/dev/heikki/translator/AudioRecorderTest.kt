package dev.heikki.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AudioRecorderTest {
    private fun feed(gate: SpeechGate, rms: Double, ms: Int) = repeat(ms / FRAME_MS) { gate.accept(rms) }

    private fun samples(gate: SpeechGate) = ShortArray(gate.frames * FRAME_SAMPLES)

    @Test
    fun longPauseWhileHoldingKeepsBothParts() {
        val gate = SpeechGate()
        feed(gate, 50.0, 600)
        feed(gate, 3000.0, 2000)
        feed(gate, 50.0, 5000)
        feed(gate, 3000.0, 1000)
        val keptMs = gate.keptRange(gate.frames * FRAME_SAMPLES).count() * 1000 / SAMPLE_RATE
        assertTrue("kept $keptMs ms", keptMs in 8000..8600)
    }

    @Test
    fun quickTapIsTooShortButLongerQuietHoldKeepsAudio() {
        val gate = SpeechGate()
        feed(gate, 50.0, 100 + RELEASE_TAIL_MS)
        assertEquals(Recording.TooShort, gate.recording(samples(gate)))
        feed(gate, 50.0, 700)
        // A quiet speaker may stay under the VAD threshold: the audio is sent anyway.
        val quiet = gate.recording(samples(gate)) as Recording.Speech
        assertEquals(44 + 2 * gate.frames * FRAME_SAMPLES, quiet.wav.size)
        assertEquals(false, quiet.heardSpeech)
    }

    @Test
    fun oneShortWordIsNotTooShort() {
        val gate = SpeechGate()
        feed(gate, 50.0, 90)
        feed(gate, 3000.0, 240)
        feed(gate, 50.0, RELEASE_TAIL_MS)
        assertTrue((gate.recording(samples(gate)) as Recording.Speech).heardSpeech)
    }

    @Test
    fun keepsSpeechPlusPaddingOnly() {
        val gate = SpeechGate()
        feed(gate, 50.0, 3000)
        feed(gate, 3000.0, 1500)
        feed(gate, 50.0, 2500)
        val total = gate.frames * FRAME_SAMPLES
        val range = gate.keptRange(total)
        val keptMs = (range.last + 1 - range.first) * 1000 / SAMPLE_RATE
        assertTrue("kept $keptMs ms", keptMs in 1500..2200)
        assertTrue(range.first >= (3000 - 400) * SAMPLE_RATE / 1000)
    }

    @Test
    fun wavHeaderIsPcm16Mono16k() {
        val bytes = wav(ShortArray(10) { it.toShort() })
        assertEquals(44 + 20, bytes.size)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals(36 + 20, b.getInt(4))
        assertEquals("WAVEfmt ", String(bytes, 8, 8))
        assertEquals(16, b.getInt(16))
        assertEquals(1.toShort(), b.getShort(20)) // PCM
        assertEquals(1.toShort(), b.getShort(22)) // mono
        assertEquals(SAMPLE_RATE, b.getInt(24))
        assertEquals(SAMPLE_RATE * 2, b.getInt(28))
        assertEquals(16.toShort(), b.getShort(34))
        assertEquals("data", String(bytes, 36, 4))
        assertEquals(20, b.getInt(40))
        assertEquals(9.toShort(), b.getShort(44 + 18))
    }

    @Test
    fun wavKeepsOnlyTheSignedSamplesInsideTheTrimmedRange() {
        val samples = shortArrayOf(123, Short.MIN_VALUE, -1, 0, Short.MAX_VALUE, 123)
        val bytes = wav(samples, range = 1..4)
        assertEquals(52, bytes.size)
        assertEquals(listOf(0, 128, 255, 255, 0, 0, 255, 127), bytes.drop(44).map { it.toInt() and 255 })
        assertEquals(44, wav(ShortArray(0)).size)
    }

    @Test
    fun rmsOfConstantSignal() {
        assertEquals(1000.0, rms(ShortArray(FRAME_SAMPLES) { 1000 }), 0.001)
        assertEquals(0.0, rms(ShortArray(0)), 0.0)
    }
}
