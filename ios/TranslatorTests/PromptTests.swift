import Foundation
import Testing
@testable import Translator

struct PromptTests {
    private let spanish = Languages.spanish
    private let urdu = Languages.byCode("ur")!
    private let punjabiPk = Languages.byCode("pa-Arab")!

    @Test func speechPromptUsesAstTemplateWithEnglishNames() {
        let prompt = buildSpeechPrompt(source: spanish, target: urdu)
        #expect(prompt.hasPrefix("Transcribe the following speech segment in Spanish, then translate it into Urdu."))
        #expect(prompt.contains("then output the string 'Urdu: ', then the translation in Urdu."))
    }

    @Test func speechPromptAddsScriptHint() {
        #expect(buildSpeechPrompt(source: punjabiPk, target: spanish).contains("Shahmukhi"))
        #expect(buildTextSystemInstruction(source: spanish, target: punjabiPk).contains("Shahmukhi"))
    }

    @Test func noSpeechMarkerIsAskedForAndRecognized() {
        #expect(speechSystemInstruction.hasSuffix("output only: \(noSpeechMarker)"))
        #expect(buildSpeechPrompt(source: spanish, target: punjabiPk).hasSuffix("output only: \(noSpeechMarker)"))
        #expect(isNoSpeech("[SILENCE]"))
        #expect(isNoSpeech("[SILENCE]\nUrdu: خاموشی"))
        #expect(isNoSpeech("Urdu: [SILENCE]"))
        // Real words, even about silence, are speech.
        #expect(!isNoSpeech("No\nUrdu: نہیں"))
        #expect(!isNoSpeech("Silencio\nEnglish: Silence"))
        #expect(!isNoSpeech(""))
        // Never shown while it streams in.
        #expect(isNoSpeech("Urdu: [SIL", isFinal: false))
        #expect(!isNoSpeech("Urdu: [SIL"))
        #expect(!isNoSpeech("Trae [dos] cajas", isFinal: false))
    }

    @Test func repeatedInstructionsAreNoSpeech() {
        let prompt = buildSpeechPrompt(source: spanish, target: punjabiPk)
        let echo = "When formatting the answer, first output the transcription in Spanish, then one newline"
        #expect(isNoSpeech(echo, prompt: prompt))
        #expect(isNoSpeech("\(echo)\nSpanish: Cuando formatee la respuesta", prompt: prompt))
        for n in 1...echo.count { #expect(isNoSpeech(String(echo.prefix(n)), prompt: prompt, isFinal: false)) }
        // A short answer that also appears in the prompt is only held back while it streams.
        #expect(!isNoSpeech("then", prompt: prompt))
        #expect(!isNoSpeech("Trae la escalera y el martillo.", prompt: prompt))
        #expect(!isNoSpeech("Sí", prompt: prompt, isFinal: false))
    }

    @Test func detectionPromptListsCodes() {
        let prompt = buildDetectionPrompt([urdu, spanish])
        #expect(prompt.contains("nothing else: ur, es."))
        #expect(prompt.contains("answer: unknown"))
    }

    @Test func textInstructionGoesFromUserLanguageToCoworker() {
        let instruction = buildTextSystemInstruction(source: spanish, target: Languages.byCode("fr")!)
        #expect(instruction.contains("Translate the user's text from Spanish into French."))
        #expect(!instruction.contains("Otherwise"))
        #expect(buildTextSystemInstruction(source: Languages.english, target: urdu).contains("from English into Urdu."))
    }

    @Test func parsesSpeechTranslationShapes() {
        let expected = SpeechTranslation(transcript: "Where is it?", translation: "¿Dónde está?")
        #expect(parseSpeechTranslation("Where is it?\nSpanish: ¿Dónde está?", target: spanish) == expected)
        #expect(parseSpeechTranslation("Where is it?\n\n\nspanish:  \"¿Dónde está?\" ", target: spanish) == expected)
        #expect(parseSpeechTranslation("Where is it?\nEspañol: ¿Dónde está?", target: spanish) == expected)
        #expect(parseSpeechTranslation("Where is it? Spanish: ¿Dónde está?", target: spanish) == expected)
        #expect(parseSpeechTranslation("Where is it?\n¿Dónde está?", target: spanish) == expected)
        #expect(parseSpeechTranslation("¿Dónde está?", target: spanish) == SpeechTranslation(transcript: "", translation: "¿Dónde está?"))
        #expect(parseSpeechTranslation("Ponlo ahí\nاردو: وہاں رکھو", target: urdu)
            == SpeechTranslation(transcript: "Ponlo ahí", translation: "وہاں رکھو"))
    }

    @Test func streamingParseKeepsFirstLineAsTranscript() {
        #expect(parseSpeechTranslation("Where is", target: spanish, isFinal: false)
            == SpeechTranslation(transcript: "Where is", translation: ""))
        #expect(parseSpeechTranslation("Where is it?\nSpanish: ¿Dón", target: spanish, isFinal: false)
            == SpeechTranslation(transcript: "Where is it?", translation: "¿Dón"))
    }

    @Test func parsesDetectedLanguage() {
        let candidates = Languages.all
        #expect(parseDetectedLanguage("ur", candidates: candidates) == urdu)
        #expect(parseDetectedLanguage(" UR.\n", candidates: candidates) == urdu)
        #expect(parseDetectedLanguage("`pa-Arab`", candidates: candidates) == punjabiPk)
        #expect(parseDetectedLanguage("**Urdu**", candidates: candidates) == urdu)
        #expect(parseDetectedLanguage("es", candidates: candidates) == spanish)
        #expect(parseDetectedLanguage("unknown", candidates: candidates) == nil)
        #expect(parseDetectedLanguage("I think", candidates: candidates) == nil)
        #expect(parseDetectedLanguage("", candidates: candidates) == nil)
    }

    @Test func cleanStripsLabelsAndWrappingQuotes() {
        #expect(cleanTranslation("  Translation: Hola \n", target: spanish) == "Hola")
        #expect(cleanTranslation("Spanish: \"Hola\"", target: spanish) == "Hola")
        #expect(cleanTranslation("«Hola»", target: spanish) == "Hola")
        let text = "Dijo \"hola\" y se fue.\nLuego: nada."
        #expect(cleanTranslation(text, target: spanish) == text)
    }

    @Test func hindiVoiceReadsOnlyDevanagari() {
        #expect(isReadableByHindiVoice("मुझे 10 बजे से पहले 3 डिब्बे चाहिए, प्लीज़।"))
        #expect(isReadableByHindiVoice("Juan को बुलाओ"))
        #expect(!isReadableByHindiVoice("تم کل کس وقت آ رہے ہو؟"))
        #expect(!isReadableByHindiVoice("अच्छा काम کیا۔"))
        #expect(!isReadableByHindiVoice("Tum kal kis waqt aa rahe ho?"))
        #expect(!isReadableByHindiVoice(""))
    }

    @Test func detectsRunawayRepetition() {
        #expect(isRunaway("Urdu: براہ کرم " + String(repeating: "لاء ", count: 30)))
        #expect(isRunaway(String(repeating: "a", count: maxOutputChars + 1)))
        #expect(!isRunaway("Pon el cemento junto al muro y luego trae más ladrillos, por favor. Mañana empezamos a las ocho."))
        #expect(!isRunaway("short"))
    }

    @Test func cleanKeepsQuotesThatAlsoAppearInside() {
        let text = "\"Sí\" o \"No\""
        #expect(cleanTranslation(text, target: spanish, source: "\"Yes\" or \"No\"") == text)
        #expect(cleanTranslation(text, target: spanish) == text)
    }

    @Test func cleanKeepsQuotesTheSourceHad() {
        #expect(cleanTranslation("\"Hola\"", target: spanish, source: "\"Hello\"") == "\"Hola\"")
        #expect(cleanTranslation("«Hola»", target: spanish, source: "“Hello”") == "«Hola»")
        #expect(cleanTranslation("\"Hola\"", target: spanish, source: "Hello") == "Hola")
    }

    @Test func cleanKeepsLabelTheSourceHad() {
        #expect(cleanTranslation("Spanish: hola", target: spanish, source: "Spanish: hello") == "Spanish: hola")
        #expect(cleanTranslation("Spanish: hola", target: spanish, source: "hello") == "hola")
    }

    @Test func selfTestAcceptsOnlyTheTranslation() {
        #expect(selfTestInstruction.contains("from Spanish into Urdu."))
        #expect(isSelfTestReply("مجھے پانی چاہیے۔"))
        #expect(isSelfTestReply("مجھے پانی چاہیے\n"))
        #expect(!isSelfTestReply(""))
        #expect(!isSelfTestReply("Necesito agua"))
        #expect(!isSelfTestReply("设施设施设施设施"))
        #expect(!isSelfTestReply("مجھے پانی чаہیے Steakmargin"))
    }
}
