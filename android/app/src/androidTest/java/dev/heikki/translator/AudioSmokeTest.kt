package dev.heikki.translator

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Local-only smoke test of Gemma audio (SPEC §11, never in CI): skipped unless the model and
 * WAV clips named `<code>.wav` (e.g. `es.wav`, `ur.wav`) are in the app's `files/smoke/` directory.
 * Results are logged under the tag "AudioSmoke". `-e backend gpu` runs it on the GPU (default: cpu) and
 * `-e repeat 10` repeats every clip, to compare backends and to look for crashes after many turns (README).
 */
@RunWith(AndroidJUnit4::class)
class AudioSmokeTest {
    @Test
    fun translatesAndDetectsSpeechClips() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = File(context.filesDir, MODEL_FILE)
        val clips = File(context.filesDir, "smoke").listFiles { f -> f.extension == "wav" }.orEmpty().sorted()
        assumeTrue(model.length() == MODEL_SIZE_BYTES && clips.isNotEmpty())
        val arguments = InstrumentationRegistry.getArguments()
        val backend = if (arguments.getString("backend") == "gpu") Backend.GPU() else Backend.CPU()
        val repeat = arguments.getString("repeat")?.toInt() ?: 1

        var t = SystemClock.elapsedRealtime()
        val engine = Engine(
            EngineConfig(
                modelPath = model.absolutePath,
                backend = backend,
                audioBackend = Backend.CPU(),
                maxNumTokens = 4096,
                cacheDir = context.cacheDir.path,
            )
        ).apply { initialize() }
        log("${backend.name} engine loaded in ${SystemClock.elapsedRealtime() - t} ms, ${pssMb()} MB")

        fun ask(system: String, prompt: String, wav: ByteArray?): String = runBlocking {
            engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                    thinkingConfig = ThinkingConfig(enableThinking = false),
                )
            ).use { conv ->
                val out = StringBuilder()
                val start = SystemClock.elapsedRealtime()
                var firstMs = 0L
                var tokens = 0
                val contents = if (wav == null) Contents.of(prompt) else Contents.of(Content.Text(prompt), Content.AudioBytes(wav))
                try {
                    conv.sendMessageStream(contents).collect {
                        if (tokens++ == 0) firstMs = SystemClock.elapsedRealtime() - start
                        out.append(it.toString())
                        if (out.length > 600) conv.cancelProcess()
                    }
                } catch (e: Exception) {
                    out.append(" [stopped: ${e.message}]")
                }
                val decodeMs = (SystemClock.elapsedRealtime() - start - firstMs).coerceAtLeast(1)
                log("${backend.name} first token $firstMs ms, ${(tokens - 1) * 1000 / decodeMs} tokens/s ($tokens), ${pssMb()} MB")
                out.toString()
            }
        }

        val urdu = Languages.byCode("ur")!!
        for (clip in List(repeat) { clips }.flatten()) {
            val wav = clip.readBytes()
            val code = clip.nameWithoutExtension.trimEnd { it.isDigit() }
            val spoken = if (code == "es") Languages.spanish else Languages.byCode(code) ?: continue

            t = SystemClock.elapsedRealtime()
            val detected = ask(DETECTION_SYSTEM_INSTRUCTION, buildDetectionPrompt(Languages.all + Languages.spanish), wav)
            log("${clip.name} detect -> '${detected.trim()}' in ${SystemClock.elapsedRealtime() - t} ms")

            val target = if (spoken == Languages.spanish) urdu else Languages.spanish
            t = SystemClock.elapsedRealtime()
            val raw = ask(SPEECH_SYSTEM_INSTRUCTION, buildSpeechPrompt(spoken, target), wav)
            val parsed = parseSpeechTranslation(raw, target)
            log("${clip.name} ${spoken.code}->${target.code} in ${SystemClock.elapsedRealtime() - t} ms raw='$raw' parsed=$parsed")
            if (spoken != Languages.spanish) continue

            t = SystemClock.elapsedRealtime()
            val transcript = ask(SPEECH_SYSTEM_INSTRUCTION, buildTranscriptionPrompt(spoken), wav).trim()
            val asrMs = SystemClock.elapsedRealtime() - t
            t = SystemClock.elapsedRealtime()
            val text = ask(buildTextSystemInstruction(spoken, urdu), transcript, null)
            log("${clip.name} two-step asr ${asrMs} ms '$transcript' + text ${SystemClock.elapsedRealtime() - t} ms '$text'")
        }
        engine.close()
    }

    private fun pssMb() = Debug.getPss() / 1024

    private fun log(msg: String) {
        Log.i("AudioSmoke", msg)
    }
}
