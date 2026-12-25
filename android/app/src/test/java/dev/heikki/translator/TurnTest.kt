package dev.heikki.translator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTest {
    private val es = Languages.spanish
    private val ur = Languages.byCode("ur")!!
    private val failed = Turn(7L, Side.Me, es, ur, done = true, error = "Failed")

    @Test
    fun retryRequiresTheFailedTurnsOwnInput() {
        assertTrue(failed.canRetry(7L, es, ur))
        assertFalse(failed.canRetry(null, es, ur))
        assertFalse(failed.canRetry(8L, es, ur))
        assertFalse(failed.copy(error = null).canRetry(7L, es, ur))
    }

    @Test
    fun retryNeverChangesDirectionOrLanguages() {
        assertFalse(failed.canRetry(7L, Languages.english, ur))
        assertFalse(failed.canRetry(7L, es, Languages.english))
        assertFalse(failed.canRetry(7L, es, null))
        val answer = failed.copy(side = Side.Coworker, source = ur, target = es)
        assertTrue(answer.canRetry(7L, es, ur))
        assertFalse(answer.canRetry(7L, ur, es))
    }
}
