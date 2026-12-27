import Foundation
import LiteRTLM
import Observation
import OSLog
import UIKit

let maxInputChars = 1000
var lowRamWarning: String { String(localized: "Este modelo está recomendado para móviles con 8 GB de RAM o más.", bundle: .ui) }
var notUnderstood: String { String(localized: "No he entendido, repite más despacio", bundle: .ui) }
var nothingHeard: String { String(localized: "No he oído nada", bundle: .ui) }
private var holdToTalk: String { String(localized: "Mantén pulsado para hablar", bundle: .ui) }
var ownLanguageDetected: String { String(localized: "Eso parece español. Pídele a tu compañero que diga una frase.", bundle: .ui) }
private let maxNumTokens = 4096
private let lowRamBytes: UInt64 = 7_500_000_000
private let coworkerSpeechRate: Float = 0.9
private let lowVolume: Float = 0.4
private let coworkerKey = "coworker"
private let recentsKey = "recents"
private let gpuFailuresKey = "gpuFailures"
private let maxGpuFailures = 2
private let logger = Logger(subsystem: "dev.heikki.translator", category: "Engine")
/// The user's language is a candidate too, so the user speaking by mistake is recognised (§8.3).
private let detectionCandidates = Languages.all

enum ModelStatus: Equatable {
    /// `partialBytes`: bytes kept from an interrupted download.
    case missing(partialBytes: Int64)
    case needsCellularConsent
    case downloading(bytes: Int64)
    case verifying
    case loading
    case ready
    /// `loadFailed`: the file is present but the engine could not load it.
    case error(String, loadFailed: Bool = false)
}

enum Side {
    case me, coworker
    var other: Side { self == .me ? .coworker : .me }
}

/// One bubble. `transcript` is what was said (or typed); `translation` is shown large and spoken.
struct Turn: Identifiable, Equatable {
    let id: Int
    var side: Side
    var source: Language
    var target: Language
    var transcript = ""
    var translation = ""
    var done = false
    var error: String?
    var typed = false
    /// What the stand-in voice says (`Languages.standIn`), kept for "Repetir".
    var spoken: String?

    /// Never replay a different turn's input or translate it in a different direction.
    func canRetry(retryID: Int?, user: Language, coworker: Language?) -> Bool {
        guard id == retryID, error != nil else { return false }
        return side == .me ? source == user && target == coworker : source == coworker && target == user
    }
}

/// What the app is doing right now; only one turn at a time (SPEC §8.2).
enum Activity: Equatable {
    case idle
    case listening(Side, level: Float = 0, elapsedMs: Int = 0, detecting: Bool = false)
    case translating(Side)
    case detecting
    case speaking(turnId: Int)
}

enum DetectSheet { case ask, failed }

private enum Request {
    case audio(Side, Data)
    case text(String)
}

private struct Runaway: Error {}

/// Greedy and without thinking; the same for every inference.
private func conversationConfig(_ system: String) throws -> ConversationConfig {
    ConversationConfig(
        systemMessage: Message(system, role: .system),
        samplerConfig: try SamplerConfig(topK: 1, topP: 1.0, temperature: 0.0),
        thinkingConfig: ThinkingConfig(enableThinking: false)
    )
}

/// The only state holder of the app: model download, engine, conversation, recorder, speaker and settings.
@Observable @MainActor
final class TranslatorModel {
    let lowRam = ProcessInfo.processInfo.physicalMemory < lowRamBytes

    private(set) var status: ModelStatus = .missing(partialBytes: 0) {
        didSet {
            let busy = status == .verifying || { if case .downloading = status { true } else { false } }()
            UIApplication.shared.isIdleTimerDisabled = busy
        }
    }
    private var savedCoworker: Language?
    var coworker: Language? { savedCoworker == Languages.user ? nil : savedCoworker }

    var canChangeLanguage: Bool {
        switch activity {
        case .idle, .speaking: true
        default: false
        }
    }
    private(set) var recents: [Language] = []
    private(set) var turns: [Turn] = []
    private(set) var retryID: Int?
    private(set) var activity: Activity = .idle
    /// The side whose button pulses: it is their turn to speak.
    private(set) var hint: Side?
    private(set) var detectSheet: DetectSheet?
    /// Just detected; the banner asks "¿Correcto?".
    private(set) var confirmLanguage: Language?
    /// Codes of languages (including "es") without a voice on this phone.
    private(set) var voiceless: Set<String> = []
    private(set) var lowVolumeNotice = false
    /// Short notice shown once.
    var message: String?
    var micDenied = false

    @ObservationIgnored private let downloader = ModelDownloader()
    @ObservationIgnored private let recorder = AudioRecorder()
    @ObservationIgnored private let speaker = Speaker()
    @ObservationIgnored private var engine: Engine?
    @ObservationIgnored private var engineLoad: Task<Engine, Error>?
    @ObservationIgnored private var conversation: Conversation?
    @ObservationIgnored private var downloadTask: Task<Void, Never>?
    @ObservationIgnored private var turnTask: Task<Void, Never>?
    /// The extra inference for a stand-in voice. Any other inference waits for it to end: one at a time.
    @ObservationIgnored private var standInTask: Task<String?, Never>?
    @ObservationIgnored private var stopRequested = false
    /// The finger is on a mic button.
    @ObservationIgnored private var micHeld = false
    @ObservationIgnored private var usesGpu = false
    /// The GPU self-test while it runs. Apart from `conversation`, so that Stop doesn't fail the test.
    @ObservationIgnored private var selfTest: Conversation?
    /// The GPU attempt under way: its key in the preferences and the failures before it.
    @ObservationIgnored private var gpuAttempt: (key: String, failures: Int)?
    /// Set when the app leaves the screen, cleared before each GPU job: that job was cut short and is done again.
    @ObservationIgnored private var wentToBackground = false
    @ObservationIgnored private var cellularAccepted = false
    @ObservationIgnored private var nextTurnId = 1
    /// Kept in memory only, for "Reintentar"; replaced by the next turn (§8.2).
    @ObservationIgnored private var lastRequest: Request?

    init() {
        let defaults = UserDefaults.standard
        savedCoworker = Languages.byCode(defaults.string(forKey: coworkerKey))
        recents = Languages.decodeRecents(defaults.string(forKey: recentsKey)).compactMap { Languages.byCode($0) }
        if downloader.isModelValid() { load() } else { showMissing() }
    }

    // MARK: Download

    func download() {
        guard downloadTask == nil else { return }
        status = .downloading(bytes: downloader.partialBytes())
        let downloader = downloader
        let allowExpensive = cellularAccepted
        downloadTask = Task {
            defer { downloadTask = nil }
            do {
                try await downloader.download(
                    allowExpensive: allowExpensive,
                    onProgress: { bytes in Task { @MainActor in self.progress(bytes) } },
                    onVerifying: { Task { @MainActor in self.status = .verifying } }
                )
                load()
            } catch is CancellationError {
                showMissing()
            } catch DownloadError.expensiveNetwork {
                status = .needsCellularConsent
            } catch {
                status = .error(error.localizedDescription)
            }
        }
    }

    private func progress(_ bytes: Int64) {
        if case .downloading = status { status = .downloading(bytes: bytes) }
    }

    func acceptCellular() {
        cellularAccepted = true
        download()
    }

    func waitForWifi() { showMissing() }

    /// Pauses the download; the next `download()` resumes it.
    func cancelDownload() { downloader.cancel() }

    func retryLoad() {
        guard case .error(_, true) = status else { return }
        load()
    }

    func deleteModelAndDownloadAgain() {
        engine = nil
        downloader.deleteModel()
        showMissing()
    }

    private func showMissing() { status = .missing(partialBytes: downloader.partialBytes()) }

    // MARK: Engine

    private func load() {
        status = .loading
        Task {
            do {
                _ = try await loadedEngine()
                status = .ready
            } catch {
                status = .error(String(localized: "No se ha podido cargar el modelo.", bundle: .ui), loadFailed: true)
            }
        }
    }

    /// Returns the engine, loading it if needed (also after `releaseIfIdle()`).
    private func loadedEngine() async throws -> Engine {
        if let engine { return engine }
        if let engineLoad { return try await engineLoad.value }
        let load = Task {
            if let gpu = await loadGpuEngine() { return gpu }
            return try await createEngine(.cpu())
        }
        engineLoad = load
        defer { engineLoad = nil }
        let engine = try await load.value
        let backend = await engine.engineConfig.backend
        logger.notice("Engine loaded on \(backend?.rawValue ?? "?", privacy: .public)")
        usesGpu = backend == .gpu
        self.engine = engine
        return engine
    }

    private func createEngine(_ backend: Backend) async throws -> Engine {
        let engine = Engine(engineConfig: try EngineConfig(
            modelPath: downloader.modelURL.path,
            backend: backend,
            audioBackend: .cpu(),
            maxNumTokens: maxNumTokens,
            cacheDir: FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].path
        ))
        try await engine.initialize() // runs on the Engine actor, off the main thread
        return engine
    }

    /// iOS refuses GPU work in the background, so it stops here and starts again when the user comes back.
    /// `Engine.initialize()` can't be interrupted; nothing else is sent to the GPU after it.
    func enteredBackground() {
        wentToBackground = true
        micHeld = false
        if case .listening = activity { turnTask?.cancel() }
        stopSpeaking()
        // Not counted from now on: iOS or the user may close the app here, which says nothing about the GPU.
        if let gpuAttempt { UserDefaults.standard.set(gpuAttempt.failures, forKey: gpuAttempt.key) }
        cancelDownload()
        try? selfTest?.cancel()
        if usesGpu { try? conversation?.cancel() }
    }

    /// Waits while the app is in the background. iOS suspends the app there, so this hardly ever runs.
    private func waitForForeground() async {
        while UIApplication.shared.applicationState == .background, !Task.isCancelled {
            try? await Task.sleep(for: .milliseconds(100))
        }
    }

    /// Nil when the GPU can't be used on this phone: the caller then loads the CPU engine (SPEC §4.3).
    private func loadGpuEngine() async -> Engine? {
        // Counted before the attempt and cleared only when it works, because a GPU driver can kill the whole
        // process, which no catch sees. A failed attempt is slow too, so it isn't repeated on every launch.
        // A new build number starts again from zero.
        let build = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        let key = "\(gpuFailuresKey)_\(build)"
        let defaults = UserDefaults.standard
        let failures = defaults.integer(forKey: key)
        guard failures < maxGpuFailures else { return nil }
        gpuAttempt = (key, failures)
        defer { gpuAttempt = nil }
        while true {
            await waitForForeground()
            wentToBackground = false
            defaults.set(failures + 1, forKey: key)
            do {
                let engine = try await createEngine(.gpu)
                if !wentToBackground, try await passesSelfTest(engine) {
                    defaults.removeObject(forKey: key)
                    return engine
                }
            } catch {
                logger.warning("GPU not usable: \(error, privacy: .public)")
            }
            guard wentToBackground else { return nil }
            // Not counted (`enteredBackground`): try again.
            logger.notice("GPU load interrupted by the background")
        }
    }

    /// One tiny turn with text and audio. Some GPUs answer with random words and no error, so the reply itself
    /// is checked. It also warms up the first real turn.
    private func passesSelfTest(_ engine: Engine) async throws -> Bool {
        let conversation = try await engine.createConversation(with: conversationConfig(selfTestInstruction))
        selfTest = conversation
        defer {
            selfTest = nil
            conversation.close()
        }
        // The app may have left the screen before there was a conversation to cancel.
        if wentToBackground { return false }
        let silence = wav([Int16](repeating: 0, count: audioSampleRate / 3)[...])
        var reply = ""
        for try await chunk in conversation.sendMessageStream(
            Message(of: .text(selfTestText), .audioData(silence)), maxOutputTokens: selfTestMaxTokens
        ) {
            // cancel() may have come just before the message was sent, which does nothing.
            if wentToBackground {
                try? conversation.cancel()
                return false
            }
            for case .text(let piece) in chunk.contents { reply += piece }
        }
        if isSelfTestReply(reply) { return true }
        logger.warning("GPU self-test reply: \(reply, privacy: .public)")
        return false
    }

    /// Frees the engine's memory under pressure; the next turn reloads it.
    func releaseIfIdle() {
        guard !isBusy, engineLoad == nil else { return }
        conversation = nil
        engine = nil
    }

    /// Translating or detecting: the engine is in use.
    var isBusy: Bool {
        switch activity {
        case .translating, .detecting: true
        default: false
        }
    }

    // MARK: Language

    func setCoworker(_ language: Language) {
        let codes = Languages.pushRecent(recents.map(\.code), language.code)
        UserDefaults.standard.set(language.code, forKey: coworkerKey)
        UserDefaults.standard.set(Languages.encodeRecents(codes), forKey: recentsKey)
        savedCoworker = language
        confirmLanguage = nil
        recents = codes.compactMap { Languages.byCode($0) }
    }

    /// Takes `language` off the picker's "Recientes"; choosing it again puts it back.
    func removeRecent(_ language: Language) {
        recents.removeAll { $0 == language }
        UserDefaults.standard.set(Languages.encodeRecents(recents.map(\.code)), forKey: recentsKey)
    }

    func openDetection() {
        guard canChangeLanguage else { return }
        if activity != .idle { stopSpeaking() }
        detectSheet = .ask
        confirmLanguage = nil
    }

    func closeDetection() {
        if case .listening(_, _, _, true) = activity {
            micHeld = false
            turnTask?.cancel()
        }
        detectSheet = nil
    }

    func confirmDetected() { confirmLanguage = nil }

    // MARK: Turns

    /// "Hablo yo" / "Habla él" (or the detection mic) pressed: record while held, stop, or barge in (§7.1, §8.2).
    func pressMic(_ side: Side, detecting: Bool = false) {
        micHeld = true
        switch activity {
        case .listening: break
        case .translating(let translatingSide):
            if translatingSide == side { stop() }
        case .speaking(let turnId):
            // Barge-in: the other side answers right away; the same side's button just stops the voice.
            let speakingSide = turns.first { $0.id == turnId }?.side
            stopSpeaking()
            if speakingSide != side || detecting { listen(side, detecting: detecting) }
        case .idle:
            listen(side, detecting: detecting)
        case .detecting:
            break
        }
    }

    func releaseMic(_ side: Side) {
        micHeld = false
        if case .listening(side, _, _, _) = activity { recorder.requestStop() }
    }

    /// VoiceOver and Switch Control can't hold a button: one activation starts, the next one ends.
    func toggleMic(_ side: Side, detecting: Bool = false) {
        if case .listening(side, _, _, _) = activity { releaseMic(side) } else { pressMic(side, detecting: detecting) }
    }

    private func listen(_ side: Side, detecting: Bool) {
        guard status == .ready, coworker != nil || detecting else { return }
        activity = .listening(side, detecting: detecting)
        hint = nil
        message = nil
        turnTask = Task {
            guard await AudioRecorder.requestPermission() else {
                activity = .idle
                micDenied = true
                return
            }
            // Released before the microphone opened: a tap, or the permission was just asked.
            guard micHeld, !Task.isCancelled else {
                activity = .idle
                message = holdToTalk
                return
            }
            let recording: Recording
            do {
                recording = try await recorder.record { level, elapsedMs in
                    guard case .listening(let side, _, _, let detecting) = self.activity else { return }
                    self.activity = .listening(side, level: level, elapsedMs: elapsedMs, detecting: detecting)
                }
            } catch is CancellationError {
                activity = .idle
                return
            } catch {
                activity = .idle
                message = error.localizedDescription
                return
            }
            guard !Task.isCancelled else { activity = .idle; return }
            switch recording {
            case .tooShort:
                activity = .idle
                message = holdToTalk
            // Detection always names a language, even for silence.
            case .speech(_, _, heardSpeech: false) where detecting:
                activity = .idle
                message = nothingHeard
            case .speech(let wav, _, _):
                if detecting { await detect(wav) } else { await translateAudio(side, wav) }
            }
        }
    }

    private func detect(_ wav: Data) async {
        activity = .detecting
        let prompt = Message(of: .text(buildDetectionPrompt(detectionCandidates)), .audioData(wav))
        let raw = (try? await infer(system: detectionSystemInstruction, message: prompt)) ?? ""
        switch parseDetectedLanguage(raw, candidates: detectionCandidates) {
        case nil:
            activity = .idle
            detectSheet = .failed
        case .some(Languages.user):
            activity = .idle
            message = ownLanguageDetected
        case let language?:
            setCoworker(language)
            detectSheet = nil
            confirmLanguage = language
            // The same clip becomes the first bubble, so detection costs no extra turn (§8.3).
            await translateAudio(.coworker, wav)
        }
    }

    private func translateAudio(_ side: Side, _ wav: Data) async {
        guard let coworker else { activity = .idle; return }
        let user = Languages.user
        let (source, target) = side == .me ? (user, coworker) : (coworker, user)
        let id = addTurn(Turn(id: nextId(), side: side, source: source, target: target), activity: .translating(side))
        let prompt = buildSpeechPrompt(source: source, target: target)
        await runTurn(id, request: .audio(side, wav), system: speechSystemInstruction, message: Message(of: .text(prompt), .audioData(wav)), prompt: prompt) { raw, isFinal in
            let parsed = parseSpeechTranslation(raw, target: target, isFinal: isFinal)
            return (parsed.transcript, parsed.translation)
        }
    }

    /// Writing mode (§6.3 C): always typed by the user, from the user's language into the coworker's; spoken like a voice turn.
    func translateText(_ input: String) {
        let text = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let coworker, status == .ready, !text.isEmpty, text.count <= maxInputChars else { return }
        if activity != .idle { stopSpeaking() }
        guard activity == .idle else { return }
        let user = Languages.user
        let id = addTurn(
            Turn(id: nextId(), side: .me, source: user, target: coworker, transcript: text, typed: true),
            activity: .translating(.me)
        )
        turnTask = Task {
            await runTurn(id, request: .text(text), system: buildTextSystemInstruction(source: user, target: coworker), message: Message(text)) { raw, _ in
                (text, cleanTranslation(raw, target: coworker, source: text))
            }
        }
    }

    func retry(_ turnId: Int) {
        guard activity == .idle, let turn = turns.last, turn.id == turnId,
              turn.canRetry(retryID: retryID, user: Languages.user, coworker: coworker),
              let request = lastRequest else { return }
        turns.removeAll { $0.id == turnId }
        switch request {
        case .audio(let side, let wav):
            activity = .translating(side)
            turnTask = Task { await translateAudio(side, wav) }
        case .text(let text): translateText(text)
        }
    }

    /// Streams one inference into turn `id`; `split` maps the raw output to (transcript, translation).
    private func runTurn(_ id: Int, request: Request, system: String, message: Message, prompt: String = "",
                         split: (_ raw: String, _ isFinal: Bool) -> (String, String)) async {
        func fail(_ reason: String) {
            lastRequest = request
            retryID = id
            updateTurn(id) { $0.done = true; $0.translation = ""; $0.error = reason }
            activity = .idle
        }
        let raw: String
        do {
            raw = try await infer(system: system, message: message) { partial in
                if isNoSpeech(partial, prompt: prompt, isFinal: false) { return }
                let (transcript, translation) = split(partial, false)
                updateTurn(id) { $0.transcript = transcript; $0.translation = translation }
            }
        } catch is Runaway {
            fail(notUnderstood)
            return
        } catch {
            fail(String(localized: "No se ha podido traducir.", bundle: .ui))
            return
        }
        if stopRequested {
            stopRequested = false
            // Stopped by the user: keep what was produced, don't speak it.
            turns = turns.compactMap { turn in
                guard turn.id == id else { return turn }
                if turn.translation.isEmpty { return nil }
                var done = turn
                done.done = true
                return done
            }
            activity = .idle
            return
        }
        if isNoSpeech(raw, prompt: prompt) {
            turns.removeAll { $0.id == id }
            activity = .idle
            self.message = nothingHeard
            return
        }
        let (transcript, translation) = split(raw, true)
        if translation.isEmpty {
            updateTurn(id) { $0.transcript = transcript }
            fail(notUnderstood)
            return
        }
        updateTurn(id) { $0.done = true; $0.transcript = transcript; $0.translation = translation }
        guard let turn = turns.first(where: { $0.id == id }) else { activity = .idle; return }
        speak(turn)
    }

    /// One single-shot inference; `onText` gets the accumulated output while it streams.
    private func infer(system: String, message: Message, isStandIn: Bool = false,
                       onText: (String) -> Void = { _ in }) async throws -> String {
        stopRequested = false
        if !isStandIn, let standInTask {
            _ = await standInTask.value
            if stopRequested { return "" }
        }
        while true {
            let engine = try await loadedEngine()
            if usesGpu { await waitForForeground() }
            // Stopped before there was a conversation to cancel.
            if stopRequested || Task.isCancelled { return "" }
            wentToBackground = false
            var out = ""
            do {
                out = try await stream(engine, system: system, message: message, onText: onText)
                if !usesGpu || !wentToBackground { return out }
            } catch {
                guard usesGpu, wentToBackground else { throw error }
            }
            // The library reports the same error for a clean cancel and for GPU work that iOS refused, so the
            // engine may be broken: load it again, with its self-test, and repeat the turn unless it was stopped.
            logger.notice("Turn interrupted by the background")
            conversation = nil
            self.engine = nil
            if stopRequested || Task.isCancelled { return out }
        }
    }

    private var mustStop: Bool { stopRequested || Task.isCancelled || (usesGpu && wentToBackground) }

    private func stream(_ engine: Engine, system: String, message: Message,
                        onText: (String) -> Void) async throws -> String {
        // Single-shot: a fresh conversation per turn keeps history out of the prompt.
        conversation = nil
        let conversation = try await engine.createConversation(with: conversationConfig(system))
        self.conversation = conversation
        // cancel() does nothing before the message is sent.
        if mustStop { return "" }
        var out = ""
        var runaway = false
        let clock = ContinuousClock()
        let start = clock.now
        var first: Duration = .zero
        var tokens = 0
        do {
            for try await chunk in conversation.sendMessageStream(message) {
                if tokens == 0 { first = clock.now - start }
                tokens += 1
                // cancel() may not interrupt prefill; drop anything that arrives after Stop.
                if mustStop {
                    try? conversation.cancel()
                    break
                }
                for case .text(let piece) in chunk.contents { out += piece }
                if isRunaway(out) {
                    runaway = true
                    try? conversation.cancel()
                    break
                }
                onText(out)
            }
        } catch {
            // cancel() ends the stream with an error; that is expected after a stop.
            if !stopRequested && !Task.isCancelled { throw error }
        }
        // Speed only, never the text (SPEC §10).
        let backend = await engine.engineConfig.backend?.rawValue ?? "?"
        logger.notice("Turn on \(backend, privacy: .public): first token \(first / .milliseconds(1), format: .fixed(precision: 0)) ms, total \((clock.now - start) / .milliseconds(1), format: .fixed(precision: 0)) ms, \(tokens) tokens")
        if runaway { throw Runaway() }
        return out
    }

    func stop() {
        guard case .translating = activity else { return }
        stopRequested = true
        try? conversation?.cancel()
    }

    // MARK: Speaking

    func repeatTurn(_ turnId: Int) {
        switch activity {
        case .idle, .speaking: break
        default: return
        }
        if let turn = turns.first(where: { $0.id == turnId && $0.done && $0.error == nil }) { speak(turn) }
    }

    private func speak(_ turn: Turn) {
        guard UIApplication.shared.applicationState != .background else { activity = .idle; return }
        cancelStandIn()
        refreshDevice()
        // The user hears the coworker's words at normal speed; the coworker hears a slower voice.
        let rate: Float = turn.side == .coworker ? 1.0 : coworkerSpeechRate
        // Speaking from now on, also while the voice is looked up, so every way to stop the voice works meanwhile.
        activity = .speaking(turnId: turn.id)
        hint = nil
        let standIn = turn.transcript.isEmpty ? nil : Languages.standIn(for: turn.target).map { language in
            Speaker.StandIn(language: language) { [weak self] in await self?.standInText(for: turn, in: language) }
        }
        speaker.speak(turn.translation, language: turn.target, rate: rate, standIn: standIn) { [weak self] in
            // Finished, or no voice: then the screen is shown instead.
            guard let self, self.activity == .speaking(turnId: turn.id) else { return }
            self.activity = .idle
            self.hint = turn.side.other
        }
    }

    /// What `turn` says in the stand-in `language`. Translated again from the source: rewriting the shown
    /// translation in the other script fails more often, and repeats its mistakes. Nil if unusable or cancelled.
    private func standInText(for turn: Turn, in language: Language) async -> String? {
        if let spoken = turn.spoken { return spoken }
        let previous = standInTask
        let task = Task { () -> String? in
            _ = await previous?.value
            if Task.isCancelled { return nil }
            let system = buildTextSystemInstruction(source: turn.source, target: language)
            guard let raw = try? await infer(system: system, message: Message(turn.transcript), isStandIn: true),
                  !Task.isCancelled else { return nil }
            let text = cleanTranslation(raw, target: language, source: turn.transcript)
            return isReadableByHindiVoice(text) ? text : nil
        }
        standInTask = task
        let text = await task.value
        if standInTask == task { standInTask = nil }
        if let text { updateTurn(turn.id) { $0.spoken = text } }
        return text
    }

    private func cancelStandIn() {
        guard let standInTask else { return }
        standInTask.cancel()
        try? conversation?.cancel()
    }

    func stopSpeaking() {
        cancelStandIn()
        speaker.stop()
        if case .speaking = activity { activity = .idle }
    }

    // MARK: Misc

    /// "Nueva": forget the conversation (it only ever lived in memory).
    func newConversation() {
        guard !isBusy else { return }
        stopSpeaking()
        lastRequest = nil
        retryID = nil
        turns = []
        hint = nil
        confirmLanguage = nil
    }

    /// "Vale" on the low volume notice: not shown again until the volume has been fine once.
    @ObservationIgnored private var volumeDismissed = false

    func dismissLowVolume() {
        volumeDismissed = true
        lowVolumeNotice = false
    }

    /// On launch, on returning to the app and before speaking: installed voices and volume may have changed.
    func refreshDevice() {
        AudioRecorder.configureSession()
        refreshVolume()
        speaker.refreshVoiceless { [weak self] in self?.voiceless = $0 }
    }

    /// Also while the low volume notice is on screen, so that raising the volume takes it away.
    func refreshVolume() {
        let low = AudioRecorder.outputVolume < lowVolume
        if !low { volumeDismissed = false }
        lowVolumeNotice = low && !volumeDismissed
    }

    private func nextId() -> Int {
        defer { nextTurnId += 1 }
        return nextTurnId
    }

    private func addTurn(_ turn: Turn, activity: Activity) -> Int {
        lastRequest = nil
        retryID = nil
        turns.append(turn)
        self.activity = activity
        hint = nil
        return turn.id
    }

    private func updateTurn(_ id: Int, _ change: (inout Turn) -> Void) {
        guard let index = turns.lastIndex(where: { $0.id == id }) else { return }
        change(&turns[index])
    }
}
