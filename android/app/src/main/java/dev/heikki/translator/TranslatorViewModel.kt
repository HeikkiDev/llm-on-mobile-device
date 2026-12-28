package dev.heikki.translator

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

private const val TAG = "Translator"
private const val MAX_NUM_TOKENS = 4096
private const val LOW_RAM_BYTES = 7_500_000_000L
const val MAX_INPUT_CHARS = 1000
const val WARN_RECORDING_MS = 25_000
private const val COWORKER_SPEECH_RATE = 0.9f
private const val LOW_VOLUME = 0.4f
internal const val PREFS = "settings"
private const val PREF_COWORKER = "coworker"
private const val PREF_RECENTS = "recents"
private const val PREF_GPU_FAILURES = "gpu_failures_"
private const val MAX_GPU_FAILURES = 2

sealed interface ModelStatus {
    data class Missing(val partialBytes: Long) : ModelStatus
    data object NeedsCellularConsent : ModelStatus
    data class Downloading(val bytes: Long, val total: Long) : ModelStatus
    data object Verifying : ModelStatus
    data object Loading : ModelStatus
    data object Ready : ModelStatus
    /** [message] is already in the UI language. [loadFailed]: the file is present but the engine could not load it. */
    data class Error(val message: String, val loadFailed: Boolean = false) : ModelStatus
}

enum class Side { Me, Coworker }

fun Side.other() = if (this == Side.Me) Side.Coworker else Side.Me

/** One bubble. [transcript] is what was said (or typed); [translation] is shown large and spoken. */
data class Turn(
    val id: Long,
    val side: Side,
    val source: Language,
    val target: Language,
    val transcript: String = "",
    val translation: String = "",
    val done: Boolean = false,
    val error: String? = null,
    val typed: Boolean = false,
)

/** What the app is doing right now; only one turn at a time (SPEC §8.2). */
sealed interface Activity {
    data object Idle : Activity
    data class Listening(val side: Side, val level: Float = 0f, val elapsedMs: Int = 0, val detecting: Boolean = false) : Activity
    data class Translating(val side: Side) : Activity
    data object Detecting : Activity
    data class Speaking(val turnId: Long) : Activity
}

/** Stopping playback or inference never requires access to the microphone. */
fun Activity.startsRecording(side: Side, speakingSide: Side?, detecting: Boolean): Boolean = when (this) {
    Activity.Idle -> true
    is Activity.Speaking -> detecting || side != speakingSide
    else -> false
}

enum class DetectSheet { Ask, Failed }

data class UiState(
    val modelStatus: ModelStatus = ModelStatus.Missing(0),
    val lowRam: Boolean = false,
    val coworker: Language? = null,
    val recents: List<Language> = emptyList(),
    val turns: List<Turn> = emptyList(),
    val retryId: Long? = null,
    val activity: Activity = Activity.Idle,
    /** The side whose button pulses: it is their turn to speak. */
    val hint: Side? = null,
    val detectSheet: DetectSheet? = null,
    /** Just detected; the banner asks "¿Correcto?". */
    val confirmLanguage: Language? = null,
    /** Codes of languages (the user's included) without an offline voice on this phone. */
    val voiceless: Set<String> = emptySet(),
    /** Package of the TTS engine Speaker uses (null = phone default); its installer adds voices. */
    val voiceEngine: String? = null,
    /** Codes of voiceless languages whose voice can be downloaded in the engine's settings. */
    val installableVoices: Set<String> = emptySet(),
    val lowVolume: Boolean = false,
    /** Short notice shown once in a snackbar. */
    val message: String? = null,
) {
    val canChangeLanguage: Boolean get() = activity is Activity.Idle || activity is Activity.Speaking
    val speakingSide: Side? get() = (activity as? Activity.Speaking)?.let { speaking ->
        turns.lastOrNull { it.id == speaking.turnId }?.side
    }
}

/** Only the failed turn that owns the retained input can be retried, in its original direction. */
fun Turn.canRetry(retryId: Long?, user: Language, coworker: Language?): Boolean =
    id == retryId && error != null && if (side == Side.Me) source == user && target == coworker
    else source == coworker && target == user

private sealed interface Request {
    class Audio(val side: Side, val wav: ByteArray) : Request
    class Text(val text: String) : Request
}

private class Runaway : Exception()

class TranslatorViewModel(app: Application) : AndroidViewModel(app) {
    private val downloader = ModelDownloader(app.filesDir, app.cacheDir)

    // Single owner of the Engine (litert-lm skill): every engine call runs on this one thread.
    private val executor = Executors.newSingleThreadExecutor()
    private val engineDispatcher = executor.asCoroutineDispatcher()
    private val engineScope = CoroutineScope(SupervisorJob() + engineDispatcher)
    private val mutex = Mutex()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var streaming = false // touched only on the executor thread
    @Volatile private var stopRequested = false
    /** The GPU attempt under way: its key in the preferences and the failures before it. Guarded by `this`, like [onScreen]. */
    private var gpuAttempt: Pair<String, Int>? = null
    private var onScreen = true
    private var downloadJob: Job? = null
    private var turnJob: Job? = null
    private var cellularAccepted = false

    private val recorder = AudioRecorder()
    private val speaker = Speaker(app) { refreshDevice() }
    private var nextTurnId = 1L
    /** Kept in memory only, for "Reintentar"; replaced by the next turn (§8.2). */
    private var lastRequest: Request? = null

    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** UI text in the UI language (res/values = Spanish, res/values-en = English): system language or in-app switch. */
    private fun text(@StringRes id: Int, vararg args: Any): String =
        UiLanguage.wrap(getApplication<Application>()).getString(id, *args)

    /** The user's language: Spanish, or English when the UI is in English (read per turn, so the ES/EN button applies at once). */
    private fun userLanguage(): Language =
        Languages.user(UiLanguage.wrap(getApplication<Application>()).resources.getBoolean(R.bool.english_ui))

    private val _state = MutableStateFlow(
        UiState(
            lowRam = isLowRam(app),
            coworker = savedCoworker(),
            recents = Languages.decodeRecents(prefs.getString(PREF_RECENTS, null)).mapNotNull { Languages.byCode(it) },
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        if (downloader.isModelValid()) load() else showMissing()
    }

    fun download() {
        if (downloadJob?.isActive == true) return
        if (needsNetwork(downloader.partialBytes())) {
            when (networkKind(getApplication())) {
                NetworkKind.None -> return setStatus(ModelStatus.Error(text(R.string.no_connection)))
                NetworkKind.Metered -> if (!cellularAccepted) return setStatus(ModelStatus.NeedsCellularConsent)
                NetworkKind.Unmetered -> Unit
            }
        }
        setStatus(ModelStatus.Downloading(downloader.partialBytes(), MODEL_SIZE_BYTES))
        downloadJob = viewModelScope.launch {
            try {
                downloader.download(
                    onProgress = { setStatus(ModelStatus.Downloading(it, MODEL_SIZE_BYTES)) },
                    onVerifying = { setStatus(ModelStatus.Verifying) },
                )
                load()
            } catch (e: CancellationException) {
                showMissing()
                throw e
            } catch (e: DownloadException) {
                setStatus(ModelStatus.Error(text(e.text, *e.args)))
            } catch (e: Exception) {
                setStatus(ModelStatus.Error(text(R.string.download_failed)))
            }
        }
    }

    fun acceptCellular() {
        cellularAccepted = true
        download()
    }

    fun waitForWifi() = showMissing()

    fun cancelDownload() {
        downloadJob?.cancel()
    }

    fun retryLoad() {
        if ((_state.value.modelStatus as? ModelStatus.Error)?.loadFailed == true) load()
    }

    fun deleteModelAndDownloadAgain() {
        engineScope.launch {
            mutex.withLock {
                release()
                downloader.deleteModel()
            }
            showMissing()
        }
    }

    private fun load() {
        setStatus(ModelStatus.Loading)
        engineScope.launch {
            mutex.withLock {
                try {
                    loadEngine()
                } catch (e: Exception) {
                    setStatus(ModelStatus.Error(text(R.string.model_load_failed), loadFailed = true))
                    return@withLock
                }
                setStatus(ModelStatus.Ready)
            }
        }
    }

    // Call only on engineScope while holding the mutex.
    private suspend fun loadEngine(): Engine {
        engine?.let { return it }
        // Store the engine only after initialize() returns (never close a failed one).
        val loaded = loadGpuEngine() ?: createEngine(Backend.CPU())
        Log.i(TAG, "Engine loaded on ${loaded.engineConfig.backend?.name}")
        engine = loaded
        return loaded
    }

    private fun createEngine(backend: Backend) = Engine(
        EngineConfig(
            modelPath = downloader.modelFile.absolutePath,
            backend = backend,
            audioBackend = Backend.CPU(),
            maxNumTokens = MAX_NUM_TOKENS,
            cacheDir = getApplication<Application>().cacheDir.path,
        )
    ).apply { initialize() }

    /** Null when the GPU can't be used on this phone: the caller then loads the CPU engine (§4.3). */
    private suspend fun loadGpuEngine(): Engine? {
        // Counted before the attempt and cleared only when it works, because a GPU driver can kill the whole
        // process, which no catch sees. A failed attempt is slow too, so it isn't repeated on every launch.
        // Updating the app starts again from zero.
        val key = PREF_GPU_FAILURES + getApplication<Application>().run { packageManager.getPackageInfo(packageName, 0).lastUpdateTime }
        val failures = prefs.getInt(key, 0)
        if (failures >= MAX_GPU_FAILURES) return null
        synchronized(this) {
            gpuAttempt = key to failures
            setOnScreen(onScreen)
        }
        try {
            val gpu = createEngine(Backend.GPU())
            var works = false
            try {
                works = passesSelfTest(gpu)
            } finally {
                if (!works) gpu.close()
            }
            endGpuAttempt(works)
            return gpu.takeIf { works }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "GPU not usable", e)
            endGpuAttempt(works = false)
            return null
        }
    }

    /**
     * Called when the app appears on or leaves the screen. Away from it, the user or the system may close the app at
     * any time, which says nothing about the GPU: a GPU attempt under way counts as failed only while on screen.
     */
    @Synchronized
    fun setOnScreen(visible: Boolean) {
        onScreen = visible
        if (!visible) {
            if (_state.value.activity is Activity.Listening) turnJob?.cancel()
            stopSpeaking()
        }
        val (key, failures) = gpuAttempt ?: return
        prefs.edit().putInt(key, if (visible) failures + 1 else failures).commit()
    }

    /** The attempt ended by itself, so its result counts wherever the app is. */
    @Synchronized
    private fun endGpuAttempt(works: Boolean) {
        val (key, failures) = gpuAttempt ?: return
        gpuAttempt = null
        prefs.edit().apply { if (works) remove(key) else putInt(key, failures + 1) }.apply()
    }

    /**
     * One tiny turn with text and audio. Without OpenCL the engine loads but the first reply fails, and some GPUs
     * answer with random words and no error, so the reply itself is checked. It also warms up the first real turn.
     */
    private suspend fun passesSelfTest(engine: Engine): Boolean {
        val contents = Contents.of(Content.Text(SELF_TEST_TEXT), Content.AudioBytes(wav(ShortArray(SAMPLE_RATE / 3))))
        val reply = StringBuilder()
        engine.createConversation(conversationConfig(SELF_TEST_INSTRUCTION)).use { conv ->
            conv.sendMessageStream(contents, maxOutputToken = SELF_TEST_MAX_TOKENS).collect { reply.append(it.toString()) }
        }
        return isSelfTestReply(reply.toString()).also { if (!it) Log.w(TAG, "GPU self-test reply: $reply") }
    }

    /** Greedy and without thinking; the same for every inference. */
    private fun conversationConfig(system: String) = ConversationConfig(
        systemInstruction = Contents.of(system),
        samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
        thinkingConfig = ThinkingConfig(enableThinking = false),
    )

    // ---- Language ----

    private fun savedCoworker() =
        Languages.byCode(prefs.getString(PREF_COWORKER, null))?.takeUnless { it == userLanguage() }

    /** The system can switch the UI language while this view model survives activity recreation. */
    fun refreshLanguage() {
        val saved = savedCoworker()
        if (saved != _state.value.coworker) {
            _state.update { it.copy(coworker = saved, confirmLanguage = null, hint = null) }
        }
    }

    fun setCoworker(language: Language) {
        if (language == userLanguage()) return
        val recents = Languages.pushRecent(_state.value.recents.map { it.code }, language.code)
        prefs.edit()
            .putString(PREF_COWORKER, language.code)
            .putString(PREF_RECENTS, Languages.encodeRecents(recents))
            .apply()
        _state.update { s -> s.copy(coworker = language, confirmLanguage = null, recents = recents.mapNotNull { Languages.byCode(it) }) }
    }

    /** Takes [language] off the picker's "Recientes"; choosing it again puts it back. */
    fun removeRecent(language: Language) {
        val recents = _state.value.recents - language
        prefs.edit().putString(PREF_RECENTS, Languages.encodeRecents(recents.map { it.code })).apply()
        _state.update { it.copy(recents = recents) }
    }

    fun openDetection() {
        if (!_state.value.canChangeLanguage) return
        if (_state.value.activity !is Activity.Idle) stopSpeaking()
        _state.update { it.copy(detectSheet = DetectSheet.Ask, confirmLanguage = null) }
    }

    fun closeDetection() {
        val activity = _state.value.activity
        if (activity is Activity.Listening && activity.detecting) turnJob?.cancel()
        _state.update { it.copy(detectSheet = null) }
    }

    fun confirmDetected() = _state.update { it.copy(confirmLanguage = null) }

    // ---- Turns ----

    /** "Hablo yo" / "Habla él" (or the detection mic) pressed: record while held, stop, or barge in (§7.1, §8.2). */
    fun pressMic(side: Side, detecting: Boolean = false) {
        when (val activity = _state.value.activity) {
            is Activity.Listening -> Unit
            is Activity.Translating -> if (activity.side == side) stop()
            is Activity.Speaking -> {
                // Barge-in: the other side answers right away; the same side's button just stops the voice.
                val speakingSide = _state.value.speakingSide
                stopSpeaking()
                if (speakingSide != side || detecting) listen(side, detecting)
            }
            Activity.Idle -> listen(side, detecting)
            Activity.Detecting -> Unit
        }
    }

    fun releaseMic(side: Side) {
        if ((_state.value.activity as? Activity.Listening)?.side == side) recorder.requestStop()
    }

    /** A tap, or the permission was just asked: say that the button must be held. */
    fun showHoldToTalk() = _state.update { it.copy(message = text(R.string.hold_to_talk_hint)) }

    private fun listen(side: Side, detecting: Boolean) {
        val s = _state.value
        if (s.modelStatus != ModelStatus.Ready || (s.coworker == null && !detecting)) return
        _state.update { it.copy(activity = Activity.Listening(side, detecting = detecting), hint = null, message = null) }
        turnJob = viewModelScope.launch {
            val recording = try {
                recorder.record { level, elapsedMs ->
                    _state.update {
                        val listening = it.activity as? Activity.Listening ?: return@update it
                        it.copy(activity = listening.copy(level = level, elapsedMs = elapsedMs))
                    }
                }
            } catch (e: CancellationException) {
                setActivity(Activity.Idle)
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(activity = Activity.Idle, message = text(R.string.mic_unavailable)) }
                return@launch
            }
            when (recording) {
                Recording.TooShort -> {
                    setActivity(Activity.Idle)
                    showHoldToTalk()
                }
                is Recording.Speech -> when {
                    !detecting -> translateAudio(side, recording.wav)
                    recording.heardSpeech -> detect(recording.wav)
                    // Detection always names a language, even for silence.
                    else -> _state.update { it.copy(activity = Activity.Idle, message = text(R.string.nothing_heard)) }
                }
            }
        }
    }

    private suspend fun detect(wav: ByteArray) {
        setActivity(Activity.Detecting)
        val raw = try {
            infer(DETECTION_SYSTEM_INSTRUCTION, Contents.of(Content.Text(buildDetectionPrompt(DETECTION_CANDIDATES)), Content.AudioBytes(wav)))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ""
        }
        when (val language = parseDetectedLanguage(raw, DETECTION_CANDIDATES)) {
            null -> _state.update { it.copy(activity = Activity.Idle, detectSheet = DetectSheet.Failed) }
            userLanguage() -> _state.update { it.copy(activity = Activity.Idle, message = text(R.string.own_language_detected)) }
            else -> {
                setCoworker(language)
                _state.update { it.copy(detectSheet = null, confirmLanguage = language) }
                // The same clip becomes the first bubble, so detection costs no extra turn (§8.3).
                translateAudio(Side.Coworker, wav)
            }
        }
    }

    private suspend fun translateAudio(side: Side, wav: ByteArray) {
        val coworker = _state.value.coworker ?: return setActivity(Activity.Idle)
        val user = userLanguage()
        val (source, target) = if (side == Side.Me) user to coworker else coworker to user
        val id = addTurn(Turn(nextTurnId++, side, source, target), Activity.Translating(side))
        val prompt = buildSpeechPrompt(source, target)
        runTurn(id, Request.Audio(side, wav), SPEECH_SYSTEM_INSTRUCTION, Contents.of(Content.Text(prompt), Content.AudioBytes(wav)), prompt) { raw, final ->
            val parsed = parseSpeechTranslation(raw, target, final)
            parsed.transcript to parsed.translation
        }
    }

    /** Writing mode (§6.3 C): always typed by the user, from the user's language into the coworker's; spoken like a voice turn. */
    fun translateText(input: String) {
        val text = input.trim()
        val s = _state.value
        val coworker = s.coworker ?: return
        if (s.modelStatus != ModelStatus.Ready || text.isEmpty() || text.length > MAX_INPUT_CHARS) return
        if (s.activity !is Activity.Idle) stopSpeaking()
        if (_state.value.activity !is Activity.Idle) return
        val user = userLanguage()
        val id = addTurn(
            Turn(nextTurnId++, Side.Me, user, coworker, transcript = text, typed = true),
            Activity.Translating(Side.Me),
        )
        turnJob = viewModelScope.launch {
            runTurn(id, Request.Text(text), buildTextSystemInstruction(user, coworker), Contents.of(text)) { raw, _ ->
                text to cleanTranslation(raw, coworker, text)
            }
        }
    }

    fun retry(turnId: Long) {
        val state = _state.value
        val turn = state.turns.lastOrNull() ?: return
        if (state.activity !is Activity.Idle || turn.id != turnId ||
            !turn.canRetry(state.retryId, userLanguage(), state.coworker)) return
        val request = lastRequest ?: return
        _state.update { s -> s.copy(turns = s.turns.filterNot { it.id == turnId }) }
        when (request) {
            is Request.Audio -> turnJob = viewModelScope.launch { translateAudio(request.side, request.wav) }
            is Request.Text -> translateText(request.text)
        }
    }

    /** Streams one inference into turn [id]; [split] maps the raw output to (transcript, translation). */
    private suspend fun runTurn(
        id: Long,
        request: Request,
        system: String,
        contents: Contents,
        prompt: String = "",
        split: (raw: String, final: Boolean) -> Pair<String, String>,
    ) {
        fun fail(reason: String) {
            lastRequest = request
            updateTurn(id) { it.copy(done = true, translation = "", error = reason) }
            _state.update { it.copy(activity = Activity.Idle, retryId = id) }
        }
        val raw: String
        try {
            raw = infer(system, contents) { partial ->
                if (isNoSpeech(partial, prompt, final = false)) return@infer
                val (transcript, translation) = split(partial, false)
                updateTurn(id) { it.copy(transcript = transcript, translation = translation) }
            }
        } catch (e: CancellationException) {
            fail(text(R.string.not_understood))
            throw e
        } catch (e: Runaway) {
            return fail(text(R.string.not_understood))
        } catch (e: Exception) {
            return fail(text(R.string.translation_failed))
        }
        if (stopRequested) {
            stopRequested = false
            // Stopped by the user: keep what was produced, don't speak it.
            _state.update { s ->
                s.copy(
                    turns = s.turns.mapNotNull { t ->
                        if (t.id != id) t else if (t.translation.isBlank()) null else t.copy(done = true)
                    },
                    activity = Activity.Idle,
                )
            }
            return
        }
        if (isNoSpeech(raw, prompt)) {
            _state.update { s ->
                s.copy(turns = s.turns.filterNot { it.id == id }, activity = Activity.Idle, message = text(R.string.nothing_heard))
            }
            return
        }
        val (transcript, translation) = split(raw, true)
        if (translation.isBlank()) {
            updateTurn(id) { it.copy(transcript = transcript) }
            return fail(text(R.string.not_understood))
        }
        updateTurn(id) { it.copy(done = true, transcript = transcript, translation = translation) }
        speak(_state.value.turns.first { it.id == id })
    }

    /** One single-shot inference on the engine thread; [onText] gets the accumulated output. */
    private suspend fun infer(system: String, contents: Contents, onText: (String) -> Unit = {}): String {
        // Before the switch to the engine thread, which may be busy: a Stop tapped meanwhile must not be erased.
        stopRequested = false
        return withContext(engineDispatcher) {
            // Single-shot: a fresh conversation per turn keeps history out of the prompt.
            val conv = mutex.withLock {
                conversation?.close()
                conversation = null
                val engine = loadEngine()
                // Stopped while the engine was loading, when there was no conversation to cancel yet.
                if (stopRequested) return@withContext ""
                engine.createConversation(conversationConfig(system)).also {
                    conversation = it
                    streaming = true
                }
            }
            val out = StringBuilder()
            var runaway = false
            val start = SystemClock.elapsedRealtime()
            var firstMs = 0L
            var tokens = 0
            try {
                conv.sendMessageStream(contents).collect { chunk ->
                    if (tokens++ == 0) firstMs = SystemClock.elapsedRealtime() - start
                    if (runaway) return@collect
                    // stop() may have cancelled just before the message was sent, which does nothing.
                    if (stopRequested) return@collect conv.cancelProcess()
                    out.append(chunk.toString())
                    if (isRunaway(out)) {
                        runaway = true
                        conv.cancelProcess()
                    } else {
                        onText(out.toString())
                    }
                }
            } catch (e: Exception) {
                // cancelProcess() ends the stream with an exception; that is expected after a stop.
                if (!runaway && !stopRequested) throw e
            } finally {
                streaming = false
            }
            // Speed only, never the text (§10).
            val totalMs = SystemClock.elapsedRealtime() - start
            Log.i(TAG, "Turn on ${engine?.engineConfig?.backend?.name}: first token $firstMs ms, total $totalMs ms, $tokens tokens")
            ensureActive()
            if (runaway) throw Runaway()
            out.toString()
        }
    }

    fun stop() {
        if (_state.value.activity !is Activity.Translating) return
        stopRequested = true
        engineScope.launch { conversation?.cancelProcess() }
    }

    // ---- Speaking ----

    fun repeat(turnId: Long) {
        val activity = _state.value.activity
        if (activity is Activity.Listening || activity is Activity.Translating || activity is Activity.Detecting) return
        _state.value.turns.firstOrNull { it.id == turnId && it.done && it.error == null }?.let { speak(it) }
    }

    private fun speak(turn: Turn) {
        if (!onScreen) return setActivity(Activity.Idle)
        refreshDevice()
        // The user hears the coworker's words at normal speed; the coworker hears a slower voice.
        val rate = if (turn.side == Side.Coworker) 1.0f else COWORKER_SPEECH_RATE
        val started = speaker.speak(turn.translation, turn.target, rate) {
            _state.update {
                if (it.activity == Activity.Speaking(turn.id)) it.copy(activity = Activity.Idle, hint = turn.side.other()) else it
            }
        }
        _state.update {
            if (started) it.copy(activity = Activity.Speaking(turn.id), hint = null)
            else it.copy(activity = Activity.Idle, hint = turn.side.other()) // no voice: the screen is shown instead
        }
    }

    fun stopSpeaking() {
        speaker.stop()
        _state.update { if (it.activity is Activity.Speaking) it.copy(activity = Activity.Idle) else it }
    }

    // ---- Misc ----

    /** "Nueva": forget the conversation (it only ever lived in memory). */
    fun newConversation() {
        if (_state.value.activity is Activity.Translating || _state.value.activity is Activity.Detecting) return
        stopSpeaking()
        lastRequest = null
        _state.update { it.copy(retryId = null, turns = emptyList(), hint = null, confirmLanguage = null) }
    }

    fun messageShown() = _state.update { it.copy(message = null) }

    /** "OK" on the low volume notice: not shown again until the volume has been fine once. */
    private var volumeDismissed = false

    fun dismissLowVolume() {
        volumeDismissed = true
        _state.update { it.copy(lowVolume = false) }
    }

    private var refreshJob: Job? = null

    /** On start, on resume and before speaking: installed voices and volume may have changed. A newer call replaces a running one. */
    fun refreshDevice() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch { refreshDeviceNow() }
    }

    private suspend fun refreshDeviceNow() {
        refreshVolume() // first: reading the voices can take seconds
        speaker.reloadVoices()
        val voicelessLanguages = Languages.all.filterNot { speaker.hasOfflineVoice(it) }
        val voiceless = voicelessLanguages.map { it.code }.toSet()
        val installable = voicelessLanguages.filter { speaker.canInstallVoice(it) }.map { it.code }.toSet()
        _state.update { it.copy(voiceless = voiceless, voiceEngine = speaker.engine, installableVoices = installable) }
    }

    /** Also while the low volume notice is on screen, so that raising the volume takes it away. */
    fun refreshVolume() {
        val audio = getApplication<Application>().getSystemService(AudioManager::class.java)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
            audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        if (volume >= LOW_VOLUME) volumeDismissed = false
        _state.update { it.copy(lowVolume = volume < LOW_VOLUME && !volumeDismissed) }
    }

    /** Frees ~2 GB under memory pressure; the next turn reloads the engine lazily. */
    fun releaseIfIdle() {
        if (_state.value.activity is Activity.Translating || _state.value.activity is Activity.Detecting) return
        engineScope.launch { mutex.withLock { release() } }
    }

    // Call only on engineScope while holding the mutex.
    private suspend fun release() {
        while (streaming) {
            conversation?.cancelProcess()
            delay(100)
        }
        conversation?.close()
        conversation = null
        engine?.close()
        engine = null
    }

    private fun addTurn(turn: Turn, activity: Activity): Long {
        lastRequest = null
        _state.update { it.copy(retryId = null, turns = it.turns + turn, activity = activity, hint = null) }
        return turn.id
    }

    private fun updateTurn(id: Long, change: (Turn) -> Turn) =
        _state.update { s -> s.copy(turns = s.turns.map { if (it.id == id) change(it) else it }) }

    private fun setActivity(activity: Activity) = _state.update { it.copy(activity = activity) }

    private fun showMissing() = setStatus(ModelStatus.Missing(downloader.partialBytes()))

    private fun setStatus(status: ModelStatus) = _state.update { it.copy(modelStatus = status) }

    override fun onCleared() {
        recorder.requestStop()
        speaker.shutdown()
        engineScope.launch {
            mutex.withLock { release() }
            executor.shutdown()
        }.invokeOnCompletion { engineScope.cancel() }
    }
}

/** The user's language is a candidate too, so the user speaking by mistake is recognised (§8.3). */
private val DETECTION_CANDIDATES = Languages.all

private fun isLowRam(app: Application): Boolean {
    val info = ActivityManager.MemoryInfo()
    app.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return info.totalMem < LOW_RAM_BYTES
}
