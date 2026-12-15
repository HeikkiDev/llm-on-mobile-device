package dev.heikki.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguagesTest {
    @Test
    fun entriesAreCompleteAndUnique() {
        assertEquals(Languages.all.size, Languages.all.map { it.code }.toSet().size)
        assertTrue(Languages.spanish in Languages.all && Languages.english in Languages.all)
        Languages.all.forEach {
            assertTrue(it.code, it.spanishName.isNotBlank() && it.englishName.isNotBlank())
            assertTrue(it.code, it.nativeName.isNotBlank())
        }
        assertEquals("ur", Languages.all.first().code)
    }

    @Test
    fun searchMatchesSpanishEnglishNativeAndCode() {
        assertEquals(listOf("ps"), Languages.search(" pastun ").map { it.code })
        assertEquals(listOf("ps"), Languages.search("PASHTO").map { it.code })
        assertEquals(listOf("ur"), Languages.search("اردو").map { it.code })
        assertEquals(listOf("pa-Arab"), Languages.search("pa-arab").map { it.code })
        // The user's own language (the UI language) is never offered as the coworker's.
        assertEquals(Languages.alphabetical - Languages.spanish, Languages.search(""))
        assertTrue(Languages.search("ingles").contains(Languages.english))
        assertTrue(Languages.search("xyz").isEmpty())
    }

    @Test
    fun englishUiNamesAreUniqueAndSorted() {
        assertEquals(Languages.all.size, Languages.all.map { it.englishLabel }.toSet().size)
        assertEquals(Languages.all.size, Languages.all.map { it.spanishName }.toSet().size)
        assertEquals("Punjabi (Pakistan)", Languages.byCode("pa-Arab")!!.displayName(english = true))
        assertEquals("Panyabí (Pakistán)", Languages.byCode("pa-Arab")!!.displayName(english = false))
        // The prompt name stays the plain English name the model knows (SPEC §6).
        assertEquals("Punjabi", Languages.byCode("pa-Arab")!!.englishName)
        assertEquals(Languages.alphabeticalEnglish - Languages.english, Languages.search("", english = true))
        assertEquals(listOf("es"), Languages.search("spanish", english = true).map { it.code })
        assertEquals("Albanian", Languages.search("", english = true).first().englishLabel)
        assertEquals(listOf("pa", "pa-Arab"), Languages.search("punjabi", english = true).map { it.code })
    }

    @Test
    fun recentsAreDedupedCappedAndMostRecentFirst() {
        var recents = emptyList<String>()
        for (code in listOf("ur", "hi", "ar", "ro", "en", "fr", "hi")) recents = Languages.pushRecent(recents, code)
        assertEquals(listOf("hi", "fr", "en", "ro", "ar"), recents)
        assertEquals(recents, Languages.decodeRecents(Languages.encodeRecents(recents)))
        assertEquals(listOf("ur"), Languages.decodeRecents("ur,bogus,ur,"))
        assertEquals(emptyList<String>(), Languages.decodeRecents(null))
    }

    @Test
    fun relatedPutsLanguageFirst() {
        assertEquals(listOf("hi", "ur", "pa-Arab", "pa", "sd"), Languages.related(Languages.byCode("hi")!!).map { it.code })
        assertEquals(listOf("en"), Languages.related(Languages.byCode("en")!!).map { it.code })
    }

    @Test
    fun userLanguageFollowsUiLanguage() {
        assertEquals(Languages.spanish, Languages.user(englishUi = false))
        assertEquals(Languages.english, Languages.user(englishUi = true))
    }
}
