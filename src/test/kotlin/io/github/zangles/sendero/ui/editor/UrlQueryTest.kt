package io.github.zangles.sendero.ui.editor

import io.github.zangles.sendero.model.KeyValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UrlQueryTest {

    @Test
    fun `split separates base and params`() {
        assertEquals("http://x/a" to emptyList<KeyValue>(), UrlQuery.split("http://x/a"))
        assertEquals(
            "{{base}}/a" to listOf(KeyValue("page", "1"), KeyValue("flag", ""), KeyValue("q", "a=b")),
            UrlQuery.split("{{base}}/a?page=1&flag&&q=a=b"),
        )
        assertEquals("http://x" to emptyList<KeyValue>(), UrlQuery.split("http://x?"))
    }

    @Test
    fun `compose shows only enabled rows`() {
        val params = listOf(KeyValue("page", "1"), KeyValue("debug", "1", enabled = false), KeyValue("flag", ""), KeyValue())
        assertEquals("http://x?page=1&flag", UrlQuery.compose("http://x", params))
        assertEquals("http://x", UrlQuery.compose("http://x", emptyList()))
    }

    @Test
    fun `merge keeps disabled rows in place`() {
        val existing = listOf(KeyValue("a", "1"), KeyValue("off", "x", enabled = false), KeyValue("b", "2"))
        assertEquals(
            listOf(KeyValue("a", "10"), KeyValue("off", "x", enabled = false), KeyValue("b", "2"), KeyValue("c", "")),
            UrlQuery.merge(existing, listOf(KeyValue("a", "10"), KeyValue("b", "2"), KeyValue("c", ""))),
        )
        assertEquals(
            listOf(KeyValue("off", "x", enabled = false)),
            UrlQuery.merge(existing, emptyList()),
        )
    }

    @Test
    fun `typing back what compose produced changes nothing`() {
        val params = listOf(KeyValue("a", "1"), KeyValue("off", "x", enabled = false), KeyValue("b", ""))
        val (_, typed) = UrlQuery.split(UrlQuery.compose("http://x", params))
        assertEquals(params, UrlQuery.merge(params, typed))
    }
}
