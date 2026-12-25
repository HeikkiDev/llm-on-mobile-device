package dev.heikki.translator

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

// Gemma 4 audio input: 16 kHz mono, at most 30 s (model card). SPEC §7.1.
const val SAMPLE_RATE = 16_000
const val MAX_RECORDING_MS = 30_000

/** Recorded after the button is released, so the last syllable is not cut. */
const val RELEASE_TAIL_MS = 300

/** A shorter press is a tap by someone who doesn't know the button must be held. */
const val MIN_HOLD_MS = 500
const val FRAME_MS = 30
const val FRAME_SAMPLES = SAMPLE_RATE * FRAME_MS / 1000

// VAD tuning (16-bit RMS). Revisit on site (SPEC W5).
private const val SPEECH_FACTOR = 3.0
private const val MIN_SPEECH_RMS = 250.0
private const val SPEECH_FRAMES_TO_START = 3
private const val PADDING_MS = 300

sealed interface Recording {
    /** [heardSpeech] is false when nothing stood out from the background: silence, or a very quiet voice. */
    class Speech(val wav: ByteArray, val heardSpeech: Boolean) : Recording
    data object TooShort : Recording
}

/**
 * Energy-based voice activity detection over 30 ms frames. The noise floor follows the quietest
 * recent frames; "speech" is a few consecutive frames well above it. It only trims the silence around the speech:
 * the button decides when a recording ends. Pure, so it is unit-tested.
 */
class SpeechGate {
    var frames = 0; private set
    var firstSpeechFrame = -1; private set
    var lastSpeechFrame = -1; private set
    private var floor = -1.0
    private var loudRun = 0

    val heardSpeech get() = firstSpeechFrame >= 0

    fun accept(rms: Double) {
        frames++
        if (floor < 0 || rms < floor) floor = rms
        val loud = rms > maxOf(floor * SPEECH_FACTOR, MIN_SPEECH_RMS)
        // Adapt upwards only on quiet frames, so long speech never raises the floor above itself.
        if (!loud) floor += (rms - floor) * 0.05
        loudRun = if (loud) loudRun + 1 else 0
        if (loudRun >= SPEECH_FRAMES_TO_START) {
            if (firstSpeechFrame < 0) firstSpeechFrame = frames - SPEECH_FRAMES_TO_START
            lastSpeechFrame = frames - 1
        }
    }

    /** Sample range to keep: speech plus a little padding, or everything if speech was never detected. */
    fun keptRange(totalSamples: Int): IntRange {
        if (!heardSpeech) return 0 until totalSamples
        val pad = PADDING_MS / FRAME_MS
        val start = maxOf(0, firstSpeechFrame - pad) * FRAME_SAMPLES
        val end = minOf(totalSamples, (lastSpeechFrame + 1 + pad) * FRAME_SAMPLES)
        return start until end
    }

    /** The turn's result once recording ends: trimmed speech as WAV, or [Recording.TooShort]. */
    fun recording(samples: ShortArray, total: Int = samples.size): Recording {
        if (!heardSpeech && total * 1000 / SAMPLE_RATE < MIN_HOLD_MS + RELEASE_TAIL_MS) return Recording.TooShort
        val range = keptRange(total)
        return Recording.Speech(wav(samples, range = range), heardSpeech)
    }
}

fun rms(frame: ShortArray, count: Int = frame.size): Double {
    if (count == 0) return 0.0
    var sum = 0.0
    for (i in 0 until count) sum += frame[i].toDouble() * frame[i]
    return sqrt(sum / count)
}

/** 16-bit PCM mono WAV (44-byte header, little endian). */
fun wav(samples: ShortArray, sampleRate: Int = SAMPLE_RATE, range: IntRange = samples.indices): ByteArray {
    val count = range.last + 1 - range.first
    val dataBytes = count * 2
    val out = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    out.put("RIFF".toByteArray()).putInt(36 + dataBytes).put("WAVEfmt ".toByteArray())
    out.putInt(16).putShort(1).putShort(1)
    out.putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
    out.put("data".toByteArray()).putInt(dataBytes)
    // Write only the trimmed samples directly into the final byte array.
    out.asShortBuffer().put(samples, range.first, count)
    return out.array()
}

/** Records one turn from the microphone. Needs RECORD_AUDIO (checked by the caller). */
class AudioRecorder {
    @Volatile private var stopRequested = false

    /** The button was released: ends the current recording a moment later and keeps what was said. */
    fun requestStop() {
        stopRequested = true
    }

    suspend fun record(onLevel: (level: Float, elapsedMs: Int) -> Unit): Recording {
        stopRequested = false // Before changing threads: a quick tap may ask to stop before the microphone is open.
        return withContext(Dispatchers.IO) { capture(onLevel) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun capture(onLevel: (level: Float, elapsedMs: Int) -> Unit): Recording {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, FRAME_SAMPLES * 2 * 4),
        )
        val all = ShortArray(SAMPLE_RATE * MAX_RECORDING_MS / 1000)
        var total = 0
        val gate = SpeechGate()
        val frame = ShortArray(FRAME_SAMPLES)
        var tailFrames = RELEASE_TAIL_MS / FRAME_MS
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED)
            coroutineContext.ensureActive()
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            while (total < all.size && tailFrames > 0) {
                coroutineContext.ensureActive()
                var filled = 0
                while (filled < FRAME_SAMPLES) {
                    val n = record.read(frame, filled, FRAME_SAMPLES - filled)
                    check(n > 0) { "AudioRecord.read error $n" }
                    filled += n
                }
                val count = minOf(FRAME_SAMPLES, all.size - total)
                frame.copyInto(all, total, 0, count)
                total += count
                val level = rms(frame)
                gate.accept(level)
                onLevel((level / 4000.0).coerceIn(0.0, 1.0).toFloat(), gate.frames * FRAME_MS)
                if (stopRequested) tailFrames--
            }
        } finally {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            } finally {
                record.release()
            }
        }
        return gate.recording(all, total)
    }
}
