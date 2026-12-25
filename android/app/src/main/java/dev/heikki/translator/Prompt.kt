package dev.heikki.translator

import java.util.Locale

// Prompts (SPEC §6.3). Languages are named in English, which the model follows best.

/**
 * The model's answer to a clip without speech. Asked for twice (instruction and prompt): without it, the model
 * repeats its own prompt or invents a sentence. In brackets, and not "NO SPEECH", which swallowed a spoken "No".
 */
const val NO_SPEECH_MARKER = "[SILENCE]"

const val SPEECH_SYSTEM_INSTRUCTION =
    "You are a speech translation engine. Follow the requested output format exactly. Never add explanations. " +
        "If the audio has no speech, output only: $NO_SPEECH_MARKER"

const val DETECTION_SYSTEM_INSTRUCTION = "You identify spoken languages. Answer with a single code."

/** Prompt A: the Gemma 4 model card's speech-translation (AST) template. The audio goes after this text. */
fun buildSpeechPrompt(source: Language, target: Language): String = buildString {
    append("Transcribe the following speech segment in ${source.englishName}, then translate it into ${target.englishName}.\n")
    append("When formatting the answer, first output the transcription in ${source.englishName}, then one newline, ")
    append("then output the string '${target.englishName}: ', then the translation in ${target.englishName}.")
    listOfNotNull(source.scriptHint, target.scriptHint).forEach { append("\n").append(it) }
    append("\nIf there is no speech in the audio, output only: $NO_SPEECH_MARKER")
}

/**
 * True when the model heard no speech; it may write the marker after a label ("Urdu: [SILENCE]").
 * Also when it repeats its instructions ([prompt]), which it sometimes does before the marker or instead of it.
 * While streaming ([final] = false) also when the text may be the start of either, so they are never shown.
 */
fun isNoSpeech(raw: String, prompt: String = "", final: Boolean = true): Boolean {
    if (NO_SPEECH_MARKER in raw) return true
    val start = raw.trim().take(24)
    if ((start.length == 24 || !final) && start.isNotEmpty() && start in prompt) return true
    val bracket = raw.lastIndexOf('[')
    return !final && bracket >= 0 && NO_SPEECH_MARKER.startsWith(raw.substring(bracket))
}

/** Prompt A1: the model card's speech-recognition (ASR) template. The audio goes after this text. */
fun buildTranscriptionPrompt(source: Language): String =
    "Transcribe the following speech segment in ${source.englishName} into ${source.englishName} text.\n" +
        "Follow these specific instructions for formatting the answer:\n" +
        "* Only output the transcription, with no newlines.\n" +
        "* When transcribing numbers, write the digits, i.e. write 1.7 and not one point seven, and write 3 instead of three."

/** Prompt B: language identification. The audio goes after this text. */
fun buildDetectionPrompt(candidates: List<Language> = Languages.all): String =
    "Identify the language spoken in this audio.\n" +
        "Answer with ONLY one code from this list, nothing else: ${candidates.joinToString(", ") { it.code }}.\n" +
        "If the language is not in the list, answer: unknown"

/** Prompt C: typed text, always from the user's language ([source], the UI language) into the coworker's ([target]). */
fun buildTextSystemInstruction(source: Language, target: Language): String = buildString {
    append("You are a translation engine. Translate the user's text from ${source.englishName} into ${target.englishName}.\n")
    append("Rules:\n")
    append("- Output ONLY the translation. No explanations, notes, quotes, labels, or the original text.\n")
    append("- Keep the meaning, tone, line breaks, numbers, names and emojis.")
    target.scriptHint?.let { append("\n- When writing ${target.englishName}: ").append(it) }
}

data class SpeechTranslation(val transcript: String, val translation: String)

/**
 * Splits "transcript\nTarget: translation". While streaming ([final] = false) text before the first
 * newline is still the transcript; once final, an output without a newline or label is all translation.
 */
fun parseSpeechTranslation(raw: String, target: Language, final: Boolean = true): SpeechTranslation {
    val text = raw.trim()
    labelsFor(target).forEach { label ->
        val i = text.indexOf("$label:", ignoreCase = true)
        if (i >= 0) {
            return SpeechTranslation(
                transcript = text.substring(0, i).trim(),
                translation = cleanTranslation(text.substring(i + label.length + 1), target),
            )
        }
    }
    val newline = text.indexOf('\n')
    return when {
        newline >= 0 -> SpeechTranslation(text.substring(0, newline).trim(), cleanTranslation(text.substring(newline + 1), target))
        final -> SpeechTranslation("", cleanTranslation(text, target))
        else -> SpeechTranslation(text, "")
    }
}

/** First token of the answer, matched against the candidates' codes (or English names). */
fun parseDetectedLanguage(raw: String, candidates: List<Language> = Languages.all): Language? {
    val token = raw.trim().lowercase(Locale.ROOT)
        .split(Regex("[\\s,.;:!?\"'`*()\\[\\]]+")).firstOrNull { it.isNotEmpty() } ?: return null
    return candidates.firstOrNull { it.code.lowercase(Locale.ROOT) == token }
        ?: candidates.firstOrNull { it.englishName.lowercase(Locale.ROOT) == token }
}

private val QUOTE_PAIRS = listOf('"' to '"', '“' to '”', '\'' to '\'', '«' to '»', '「' to '」')

private fun labelsFor(target: Language) =
    listOf(target.englishName, target.spanishName, target.nativeName).distinct()

/**
 * Trims, strips one leading label ("Translation:", "Spanish:") and one pair of wrapping quotes.
 * Leaves text alone when the [source] had the same label or was itself quoted, and keeps quotes
 * that also appear inside (`"Yes" or "No"`).
 */
fun cleanTranslation(raw: String, target: Language, source: String = ""): String {
    val src = source.trim()
    var text = raw.trim()
    for (label in listOf("Translation") + labelsFor(target)) {
        val prefix = "$label:"
        if (text.startsWith(prefix, ignoreCase = true)) {
            if (!src.startsWith(prefix, ignoreCase = true)) text = text.substring(prefix.length).trim()
            break
        }
    }
    if (text.length >= 2) {
        val sourceQuoted = src.length >= 2 && QUOTE_PAIRS.any { (open, close) -> src.first() == open && src.last() == close }
        for ((open, close) in QUOTE_PAIRS) {
            if (text.first() == open && text.last() == close) {
                val inner = text.substring(1, text.length - 1)
                if (!sourceQuoted && open !in inner && close !in inner) text = inner.trim()
                break
            }
        }
    }
    return text
}

/** Longest output we accept for one turn; anything longer is a runaway generation. */
const val MAX_OUTPUT_CHARS = 1500

/**
 * True when the model is stuck: output far too long, or the last 80 characters are one short chunk
 * (≤ 20 chars) repeated, e.g. "لاء لاء لاء …". The caller then stops the generation.
 */
fun isRunaway(text: CharSequence): Boolean {
    if (text.length > MAX_OUTPUT_CHARS) return true
    if (text.length < 80) return false
    val tail = text.subSequence(text.length - 80, text.length)
    return (1..20).any { p -> (p until tail.length).all { tail[it] == tail[it - p] } }
}

/** The GPU engine must translate this before it is used (§4.3). "Water" is one word in Urdu, so any correct reply has it. */
const val SELF_TEST_TEXT = "Necesito agua"
const val SELF_TEST_MAX_TOKENS = 32
val SELF_TEST_INSTRUCTION = buildTextSystemInstruction(Languages.spanish, Languages.byCode("ur")!!)

/** Broken GPU output is a mix of scripts, so any letter that is not Arabic script fails too. */
fun isSelfTestReply(reply: String): Boolean =
    "پانی" in reply && reply.all { !it.isLetter() || Character.UnicodeScript.of(it.code) == Character.UnicodeScript.ARABIC }
