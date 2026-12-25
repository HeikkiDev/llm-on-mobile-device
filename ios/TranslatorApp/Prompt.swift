import Foundation

// Prompts (SPEC §6.3). Languages are named in English, which the model follows best.

/// The model's answer to a clip without speech. Asked for twice (instruction and prompt): without it, the model
/// repeats its own prompt or invents a sentence. In brackets, and not "NO SPEECH", which swallowed a spoken "No".
let noSpeechMarker = "[SILENCE]"

let speechSystemInstruction =
    "You are a speech translation engine. Follow the requested output format exactly. Never add explanations. "
    + "If the audio has no speech, output only: \(noSpeechMarker)"

let detectionSystemInstruction = "You identify spoken languages. Answer with a single code."

/// Prompt A: the Gemma 4 model card's speech-translation (AST) template. The audio goes after this text.
func buildSpeechPrompt(source: Language, target: Language) -> String {
    var prompt = """
    Transcribe the following speech segment in \(source.englishName), then translate it into \(target.englishName).
    When formatting the answer, first output the transcription in \(source.englishName), then one newline, \
    then output the string '\(target.englishName): ', then the translation in \(target.englishName).
    """
    for hint in [source.scriptHint, target.scriptHint].compactMap({ $0 }) { prompt += "\n" + hint }
    return prompt + "\nIf there is no speech in the audio, output only: \(noSpeechMarker)"
}

/// True when the model heard no speech; it may write the marker after a label ("Urdu: [SILENCE]").
/// Also when it repeats its instructions (`prompt`), which it sometimes does before the marker or instead of it.
/// While streaming (`isFinal` false) also when the text may be the start of either, so they are never shown.
func isNoSpeech(_ raw: String, prompt: String = "", isFinal: Bool = true) -> Bool {
    if raw.contains(noSpeechMarker) { return true }
    let start = raw.trimmingCharacters(in: .whitespacesAndNewlines).prefix(24)
    if start.count == 24 || !isFinal, !start.isEmpty, prompt.contains(start) { return true }
    guard !isFinal, let bracket = raw.lastIndex(of: "[") else { return false }
    return noSpeechMarker.hasPrefix(raw[bracket...])
}

/// Prompt B: language identification. The audio goes after this text.
func buildDetectionPrompt(_ candidates: [Language] = Languages.all) -> String {
    """
    Identify the language spoken in this audio.
    Answer with ONLY one code from this list, nothing else: \(candidates.map(\.code).joined(separator: ", ")).
    If the language is not in the list, answer: unknown
    """
}

/// Prompt C: typed text, always from the user's language (`source`, the UI language) into the coworker's (`target`).
func buildTextSystemInstruction(source: Language, target: Language) -> String {
    var instruction = """
    You are a translation engine. Translate the user's text from \(source.englishName) into \(target.englishName).
    Rules:
    - Output ONLY the translation. No explanations, notes, quotes, labels, or the original text.
    - Keep the meaning, tone, line breaks, numbers, names and emojis.
    """
    if let hint = target.scriptHint { instruction += "\n- When writing \(target.englishName): " + hint }
    return instruction
}

struct SpeechTranslation: Equatable {
    let transcript: String
    let translation: String
}

/// Splits "transcript\nTarget: translation". While streaming (`isFinal` false) text before the first
/// newline is still the transcript; once final, an output without a newline or label is all translation.
func parseSpeechTranslation(_ raw: String, target: Language, isFinal: Bool = true) -> SpeechTranslation {
    let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    for label in labels(for: target) {
        if let range = text.range(of: label + ":", options: .caseInsensitive) {
            return SpeechTranslation(
                transcript: text[..<range.lowerBound].trimmingCharacters(in: .whitespacesAndNewlines),
                translation: cleanTranslation(String(text[range.upperBound...]), target: target)
            )
        }
    }
    if let newline = text.firstIndex(of: "\n") {
        return SpeechTranslation(
            transcript: text[..<newline].trimmingCharacters(in: .whitespacesAndNewlines),
            translation: cleanTranslation(String(text[text.index(after: newline)...]), target: target)
        )
    }
    return isFinal
        ? SpeechTranslation(transcript: "", translation: cleanTranslation(text, target: target))
        : SpeechTranslation(transcript: text, translation: "")
}

private let answerSeparators = Set(",.;:!?\"'`*()[]")

/// First token of the answer, matched against the candidates' codes (or English names).
func parseDetectedLanguage(_ raw: String, candidates: [Language] = Languages.all) -> Language? {
    let token = raw.lowercased()
        .split(whereSeparator: { $0.isWhitespace || answerSeparators.contains($0) })
        .first.map(String.init)
    guard let token else { return nil }
    return candidates.first { $0.code.lowercased() == token }
        ?? candidates.first { $0.englishName.lowercased() == token }
}

private let quotePairs: [(Character, Character)] = [("\"", "\""), ("“", "”"), ("'", "'"), ("«", "»"), ("「", "」")]

private func labels(for target: Language) -> [String] {
    var labels: [String] = []
    for label in [target.englishName, target.spanishName, target.nativeName] where !labels.contains(label) {
        labels.append(label)
    }
    return labels
}

/// Trims, strips one leading label ("Translation:", "Spanish:") and one pair of wrapping quotes.
/// Leaves text alone when the `source` had the same label or was itself quoted, and keeps quotes
/// that also appear inside (`"Yes" or "No"`).
func cleanTranslation(_ raw: String, target: Language, source: String = "") -> String {
    let source = source.trimmingCharacters(in: .whitespacesAndNewlines)
    var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
    for label in ["Translation"] + labels(for: target) {
        let prefix = label + ":"
        if text.range(of: prefix, options: [.anchored, .caseInsensitive]) != nil {
            if source.range(of: prefix, options: [.anchored, .caseInsensitive]) == nil {
                text = String(text.dropFirst(prefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
            }
            break
        }
    }
    if text.count >= 2, let first = text.first, let last = text.last {
        let sourceQuoted = source.count >= 2
            && quotePairs.contains { source.first == $0.0 && source.last == $0.1 }
        for (open, close) in quotePairs where first == open && last == close {
            let inner = String(text.dropFirst().dropLast())
            if !sourceQuoted && !inner.contains(open) && !inner.contains(close) {
                text = inner.trimmingCharacters(in: .whitespacesAndNewlines)
            }
            break
        }
    }
    return text
}

/// The Hindi voice skips Urdu letters, and the model sometimes answers in them: accept only Devanagari.
func isReadableByHindiVoice(_ text: String) -> Bool {
    let scalars = text.unicodeScalars
    return scalars.contains { (0x0900...0x097F).contains($0.value) }
        && !scalars.contains { (0x0600...0x06FF).contains($0.value) && $0.properties.isAlphabetic }
}

/// Longest output we accept for one turn; anything longer is a runaway generation.
let maxOutputChars = 1500

/// True when the model is stuck: output far too long, or the last 80 characters are one short chunk
/// (≤ 20 chars) repeated, e.g. "لاء لاء لاء …". The caller then stops the generation.
func isRunaway(_ text: String) -> Bool {
    let count = text.count
    if count > maxOutputChars { return true }
    if count < 80 { return false }
    let tail = Array(text.suffix(80))
    return (1...20).contains { p in (p..<tail.count).allSatisfy { tail[$0] == tail[$0 - p] } }
}

/// The GPU engine must translate this before it is used (SPEC §5.2). "Water" is one word in Urdu, so any correct reply has it.
let selfTestText = "Necesito agua"
let selfTestMaxTokens = 32
let selfTestInstruction = buildTextSystemInstruction(source: Languages.byCode("es")!, target: Languages.byCode("ur")!)

/// Broken GPU output is a mix of scripts, so any letter that is not Arabic script fails too.
func isSelfTestReply(_ reply: String) -> Bool {
    reply.contains("پانی") && reply.unicodeScalars.allSatisfy {
        !$0.properties.isAlphabetic || (0x0600...0x06FF).contains($0.value)
    }
}
