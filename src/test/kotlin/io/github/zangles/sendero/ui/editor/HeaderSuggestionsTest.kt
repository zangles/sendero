package io.github.zangles.sendero.ui.editor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HeaderSuggestionsTest {

    @Test
    fun `prefix matches come first, then contains`() {
        val result = HeaderSuggestions.filter(HeaderSuggestions.NAMES, "co")
        assertEquals(listOf("Content-Disposition", "Content-Encoding", "Content-Language", "Content-Type", "Cookie"), result.take(5))
        assertTrue("X-Correlation-ID" in result)
        assertEquals(listOf("Content-Type"), HeaderSuggestions.filter(HeaderSuggestions.NAMES, "type"))
    }

    @Test
    fun `nothing for empty text or exact match`() {
        assertEquals(emptyList<String>(), HeaderSuggestions.filter(HeaderSuggestions.NAMES, " "))
        assertEquals(emptyList<String>(), HeaderSuggestions.filter(HeaderSuggestions.NAMES, "authorization"))
    }

    @Test
    fun `values depend on the header`() {
        assertTrue("application/json" in HeaderSuggestions.valuesFor(" content-type "))
        assertEquals(listOf("XMLHttpRequest"), HeaderSuggestions.valuesFor("X-Requested-With"))
        assertEquals(emptyList<String>(), HeaderSuggestions.valuesFor("X-Custom"))
    }
}
