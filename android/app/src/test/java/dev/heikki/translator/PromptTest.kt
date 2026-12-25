package dev.heikki.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTest {
    private val spanish = Languages.spanish
    private val urdu = Languages.byCode("ur")!!
    private val punjabiPk = Languages.byCode("pa-Arab")!!

    @Test
    fun speechPromptUsesAstTemplateWithEnglishNames() {
        val prompt = buildSpeechPrompt(spanish, urdu)
        assertTrue(prompt.startsWith("Transcribe the following speech segment in Spanish, then translate it into Urdu."))
        assertTrue(prompt.contains("then output the string 'Urdu: ', then the translation in Urdu."))
    }

    @Test
    fun speechPromptAddsScriptHint() {
        assertTrue(buildSpeechPrompt(punjabiPk, spanish).contains("Shahmukhi"))
        assertTrue(buildTextSystemInstruction(spanish, punjabiPk).contains("Shahmukhi"))
    }

    @Test
    fun noSpeechMarkerIsAskedForAndRecognized() {
        assertTrue(SPEECH_SYSTEM_INSTRUCTION.endsWith("output only: $NO_SPEECH_MARKER"))
        assertTrue(buildSpeechPrompt(spanish, punjabiPk).endsWith("output only: $NO_SPEECH_MARKER"))
        assertTrue(isNoSpeech("[SILENCE]"))
        assertTrue(isNoSpeech("[SILENCE]\nUrdu: خاموشی"))
        assertTrue(isNoSpeech("Urdu: [SILENCE]"))
        // Real words, even about silence, are speech.
        assertFalse(isNoSpeech("No\nUrdu: نہیں"))
        assertFalse(isNoSpeech("Silencio\nEnglish: Silence"))
        assertFalse(isNoSpeech(""))
        // Never shown while it streams in.
        assertTrue(isNoSpeech("Urdu: [SIL", final = false))
        assertFalse(isNoSpeech("Urdu: [SIL"))
        assertFalse(isNoSpeech("Trae [dos] cajas", final = false))
    }

    @Test
    fun repeatedInstructionsAreNoSpeech() {
        val prompt = buildSpeechPrompt(spanish, punjabiPk)
        val echo = "When formatting the answer, first output the transcription in Spanish, then one newline"
        assertTrue(isNoSpeech(echo, prompt))
        assertTrue(isNoSpeech("$echo\nSpanish: Cuando formatee la respuesta", prompt))
        for (n in 1..echo.length) assertTrue(isNoSpeech(echo.take(n), prompt, final = false))
        // A short answer that also appears in the prompt is only held back while it streams.
        assertFalse(isNoSpeech("then", prompt))
        assertFalse(isNoSpeech("Trae la escalera y el martillo.", prompt))
        assertFalse(isNoSpeech("Sí", prompt, final = false))
    }

    @Test
    fun detectionPromptListsCodes() {
        val prompt = buildDetectionPrompt(listOf(urdu, spanish))
        assertTrue(prompt.contains("nothing else: ur, es."))
        assertTrue(prompt.contains("answer: unknown"))
    }

    @Test
    fun textInstructionGoesFromUserLanguageToCoworker() {
        val instruction = buildTextSystemInstruction(spanish, Languages.byCode("fr")!!)
        assertTrue(instruction.contains("Translate the user's text from Spanish into French."))
        assertFalse(instruction.contains("Otherwise"))
        assertTrue(buildTextSystemInstruction(Languages.english, urdu).contains("from English into Urdu."))
    }

    @Test
    fun parsesSpeechTranslationShapes() {
        val expected = SpeechTranslation("Where is it?", "¿Dónde está?")
        assertEquals(expected, parseSpeechTranslation("Where is it?\nSpanish: ¿Dónde está?", spanish))
        assertEquals(expected, parseSpeechTranslation("Where is it?\n\n\nspanish:  \"¿Dónde está?\" ", spanish))
        assertEquals(expected, parseSpeechTranslation("Where is it?\nEspañol: ¿Dónde está?", spanish))
        assertEquals(expected, parseSpeechTranslation("Where is it? Spanish: ¿Dónde está?", spanish))
        assertEquals(expected, parseSpeechTranslation("Where is it?\n¿Dónde está?", spanish))
        assertEquals(SpeechTranslation("", "¿Dónde está?"), parseSpeechTranslation("¿Dónde está?", spanish))
        assertEquals(SpeechTranslation("Ponlo ahí", "وہاں رکھو"), parseSpeechTranslation("Ponlo ahí\nاردو: وہاں رکھو", urdu))
    }

    @Test
    fun streamingParseKeepsFirstLineAsTranscript() {
        assertEquals(SpeechTranslation("Where is", ""), parseSpeechTranslation("Where is", spanish, final = false))
        assertEquals(SpeechTranslation("Where is it?", "¿Dón"), parseSpeechTranslation("Where is it?\nSpanish: ¿Dón", spanish, final = false))
    }

    @Test
    fun parsesDetectedLanguage() {
        val candidates = Languages.all + spanish
        assertEquals(urdu, parseDetectedLanguage("ur", candidates))
        assertEquals(urdu, parseDetectedLanguage(" UR.\n", candidates))
        assertEquals(punjabiPk, parseDetectedLanguage("`pa-Arab`", candidates))
        assertEquals(urdu, parseDetectedLanguage("**Urdu**", candidates))
        assertEquals(spanish, parseDetectedLanguage("es", candidates))
        assertNull(parseDetectedLanguage("unknown", candidates))
        assertNull(parseDetectedLanguage("I think", candidates))
        assertNull(parseDetectedLanguage("", candidates))
    }

    @Test
    fun cleanStripsLabelsAndWrappingQuotes() {
        assertEquals("Hola", cleanTranslation("  Translation: Hola \n", spanish))
        assertEquals("Hola", cleanTranslation("Spanish: \"Hola\"", spanish))
        assertEquals("Hola", cleanTranslation("«Hola»", spanish))
        val text = "Dijo \"hola\" y se fue.\nLuego: nada."
        assertEquals(text, cleanTranslation(text, spanish))
    }

    @Test
    fun detectsRunawayRepetition() {
        assertTrue(isRunaway("Urdu: براہ کرم " + "لاء ".repeat(30)))
        assertTrue(isRunaway("a".repeat(MAX_OUTPUT_CHARS + 1)))
        assertFalse(isRunaway("Pon el cemento junto al muro y luego trae más ladrillos, por favor. Mañana empezamos a las ocho."))
        assertFalse(isRunaway("short"))
    }

    @Test
    fun cleanKeepsQuotesThatAlsoAppearInside() {
        val text = "\"Sí\" o \"No\""
        assertEquals(text, cleanTranslation(text, spanish, "\"Yes\" or \"No\""))
        assertEquals(text, cleanTranslation(text, spanish))
    }

    @Test
    fun cleanKeepsQuotesTheSourceHad() {
        assertEquals("\"Hola\"", cleanTranslation("\"Hola\"", spanish, "\"Hello\""))
        assertEquals("«Hola»", cleanTranslation("«Hola»", spanish, "“Hello”"))
        assertEquals("Hola", cleanTranslation("\"Hola\"", spanish, "Hello"))
    }

    @Test
    fun cleanKeepsLabelTheSourceHad() {
        assertEquals("Spanish: hola", cleanTranslation("Spanish: hola", spanish, "Spanish: hello"))
        assertEquals("hola", cleanTranslation("Spanish: hola", spanish, "hello"))
    }

    @Test
    fun selfTestAcceptsOnlyTheTranslation() {
        assertTrue(SELF_TEST_INSTRUCTION.contains("from Spanish into Urdu."))
        assertTrue(isSelfTestReply("مجھے پانی چاہیے۔"))
        assertTrue(isSelfTestReply("مجھے پانی چاہیے\n"))
        assertFalse(isSelfTestReply(""))
        assertFalse(isSelfTestReply("Necesito agua"))
        assertFalse(isSelfTestReply("设施设施设施设施"))
        assertFalse(isSelfTestReply("مجھے پانی чаہیے Steakmargin"))
    }
}
