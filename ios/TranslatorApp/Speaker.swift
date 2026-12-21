import AVFAudio

/// Thin wrapper over AVSpeechSynthesizer (SPEC §7.2). Its voices are installed on the phone and
/// synthesize on-device; a language without an installed voice gets nil, and the screen is shown instead.
@MainActor
final class Speaker: NSObject, AVSpeechSynthesizerDelegate {
    private let synthesizer = AVSpeechSynthesizer()
    private var onDone: (() -> Void)?
    private var current: AVSpeechUtterance?
    private var voicelessScan: Task<Void, Never>?
    /// Looks up the voice for the next utterance; `stop()` cancels it.
    private var voiceLookup: Task<Void, Never>?

    override init() {
        super.init()
        synthesizer.delegate = self
    }

    /// The best installed voice for `language`, else for its `fallbackVoice` language (Urdu for
    /// Punjabi-Pakistan), or nil.
    nonisolated static func voice(for language: Language, among voices: [AVSpeechSynthesisVoice]) -> AVSpeechSynthesisVoice? {
        if let own = ownVoice(for: language, among: voices) { return own }
        return Languages.byCode(language.fallbackVoice).flatMap { ownVoice(for: $0, among: voices) }
    }

    private nonisolated static func ownVoice(for language: Language, among voices: [AVSpeechSynthesisVoice]) -> AVSpeechSynthesisVoice? {
        voices
            .filter { !$0.voiceTraits.contains(.isNoveltyVoice) }
            .compactMap { voice in language.voiceFit(voice.language).map { (voice, $0) } }
            .max { ($0.1, $0.0.quality.rawValue) < ($1.1, $1.0.quality.rawValue) }?
            .0
    }

    /// The voice list is read off the main thread, here and in `voiceless`: the first read can take minutes
    /// (seen on fresh CI simulators) and would freeze the app. Read fresh each time: voices can be added in Settings.
    nonisolated static func installedVoice(for language: Language) async -> AVSpeechSynthesisVoice? {
        await Task.detached { voice(for: language, among: AVSpeechSynthesisVoice.speechVoices()) }.value
    }

    /// Codes of the given languages that have no installed voice, nor one for their stand-in.
    nonisolated static func voiceless(_ languages: [Language]) async -> Set<String> {
        await Task.detached {
            let voices = AVSpeechSynthesisVoice.speechVoices()
            return Set(languages.filter { language in
                [language, Languages.standIn(for: language)].allSatisfy { $0.flatMap { Speaker.voice(for: $0, among: voices) } == nil }
            }.map(\.code))
        }.value
    }

    /// Runs `scan` and hands its result to `apply`, unless a newer call came in: scans can overlap, and
    /// an older one that ends last must not undo what the newer one found (a voice just installed).
    @discardableResult
    func refreshVoiceless(
        scan: @escaping @Sendable () async -> Set<String> = { await Speaker.voiceless(Languages.all) },
        apply: @escaping (Set<String>) -> Void
    ) -> Task<Void, Never> {
        voicelessScan?.cancel()
        let task = Task {
            let codes = await scan()
            if !Task.isCancelled { apply(codes) }
        }
        voicelessScan = task
        return task
    }

    /// What to say, and in which language, when the text's own language has no voice. `text` is asked for
    /// only if `language` has one; nil = nothing to say.
    struct StandIn {
        let language: Language
        let text: () async -> String?
    }

    /// Speaks `text` as soon as its voice is found (or else `standIn`), replacing any earlier speech. `onDone`
    /// runs when it finishes, or if there is no voice; never after `stop()` or a newer `speak`.
    @discardableResult
    func speak(
        _ text: String, language: Language, rate: Float, standIn: StandIn? = nil,
        findVoice: @escaping @Sendable (Language) async -> AVSpeechSynthesisVoice? = { await Speaker.installedVoice(for: $0) },
        onDone: @escaping () -> Void
    ) -> Task<Void, Never> {
        stop()
        let task = Task {
            var speech = await findVoice(language).map { (voice: $0, text: text) }
            if speech == nil, let standIn, !Task.isCancelled,
               let voice = await findVoice(standIn.language), !Task.isCancelled,
               let text = await standIn.text() {
                speech = (voice, text)
            }
            if Task.isCancelled { return }
            guard let speech else { return onDone() }
            let utterance = AVSpeechUtterance(string: speech.text)
            utterance.voice = speech.voice
            utterance.rate = AVSpeechUtteranceDefaultSpeechRate * rate
            current = utterance
            self.onDone = onDone
            synthesizer.speak(utterance)
        }
        voiceLookup = task
        return task
    }

    func stop() {
        voiceLookup?.cancel()
        voiceLookup = nil
        onDone = nil
        current = nil
        if synthesizer.isSpeaking { synthesizer.stopSpeaking(at: .immediate) }
    }

    private func finished(_ utterance: AVSpeechUtterance) {
        guard utterance === current else { return }
        let callback = onDone
        onDone = nil
        current = nil
        callback?()
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        nonisolated(unsafe) let utterance = utterance
        Task { @MainActor in self.finished(utterance) }
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        nonisolated(unsafe) let utterance = utterance
        Task { @MainActor in self.finished(utterance) }
    }
}
