package ru.zakon.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentQueryTest {
    @Test
    fun quotesEveryTokenSoFtsOperatorsArePlainText() {
        assertEquals("\"статья\" \"105\"", buildFtsQuery("статья 105"))
        assertEquals("\"NOT\" \"УК\"", buildFtsQuery("NOT УК"))
        assertEquals("\"a\" \"OR\" \"b\"", buildFtsQuery("a* OR b"))
    }

    @Test
    fun punctuationOnlyQueryProducesNoFtsExpression() {
        assertTrue(buildFtsQuery("*** --- \"\" ()").isEmpty())
    }

    @Test
    fun limitsTheNumberOfSearchTokens() {
        assertEquals(
            "\"а\" \"б\" \"в\" \"г\" \"д\" \"е\" \"ж\" \"з\"",
            buildFtsQuery("а б в г д е ж з и к")
        )
    }
}
