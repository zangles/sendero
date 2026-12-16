package io.github.zangles.sendero.ui.response

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class JsonPrettyTest {

    @Test
    fun `indents objects and arrays`() {
        val expected = """
            {
              "id": 1.50,
              "tags": [
                "a",
                "b, c"
              ],
              "empty": {},
              "none": [],
              "text": "x: {y} \"q\" \\"
            }
        """.trimIndent()
        assertEquals(expected, JsonPretty.format("""{"id":1.50,"tags":["a","b, c"],"empty":{ },"none":[],"text":"x: {y} \"q\" \\"}"""))
    }

    @Test
    fun `formatting twice gives the same text`() {
        val once = JsonPretty.format("""[{"a":1},{"b":[true,null]}]""")!!
        assertEquals(once, JsonPretty.format(once))
    }

    @Test
    fun `non json is left alone`() {
        assertNull(JsonPretty.format("<html></html>"))
        assertNull(JsonPretty.format("  "))
    }
}
