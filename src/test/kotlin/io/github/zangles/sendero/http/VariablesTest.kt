package io.github.zangles.sendero.http

import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VariablesTest {

    private val values = mapOf("baseUrl" to "https://api.test", "token" to "abc", "api" to "{{baseUrl}}/api")

    @Test
    fun `replaces variables everywhere in the request`() {
        val spec = RequestSpec(
            name = "t",
            url = "{{api}}/facturas",
            params = listOf(KeyValue("t", "{{ token }}")),
            headers = listOf(KeyValue("Authorization", "Bearer {{token}}")),
            body = RequestBody(BodyType.JSON, """{"t":"{{token}}"}""", form = listOf(KeyValue("{{token}}", "x"))),
        )
        val resolved = Variables.resolve(spec, values)
        assertEquals("https://api.test/api/facturas", resolved.url)
        assertEquals("abc", resolved.params[0].value)
        assertEquals("Bearer abc", resolved.headers[0].value)
        assertEquals("""{"t":"abc"}""", resolved.body.content)
        assertEquals("abc", resolved.body.form[0].key)
    }

    @Test
    fun `unknown variables stay and cycles stop`() {
        assertEquals("{{missing}}/x", Variables.resolve("{{missing}}/x", values))
        assertEquals(listOf("missing", "other"), Variables.names("{{missing}} {{other}} {{missing}}"))
        val loop = mapOf("a" to "{{b}}", "b" to "{{a}}")
        Variables.resolve("{{a}}", loop) // does not hang
    }

    @Test
    fun `dynamic variables`() {
        val resolved = Variables.resolve(RequestSpec(name = "t", url = "http://x/{{\$uuid}}?ts={{\$timestamp}}"), emptyMap())
        assertTrue(Regex("""http://x/[0-9a-f-]{36}\?ts=\d+""").matches(resolved.url), resolved.url)
    }

    @Test
    fun `secret values are masked back to their names`() {
        val secrets = mapOf("apiKey" to "k3y+v@lue/1", "pin" to "12", "token" to "abc")
        val url = "https://gw.test/api?api_key=k3y%2Bv%40lue%2F1&raw=k3y+v@lue/1&t=abc&pin=12"
        // Too short values (pin) are left: they would match too much.
        assertEquals("https://gw.test/api?api_key={{apiKey}}&raw={{apiKey}}&t={{token}}&pin=12", Variables.mask(url, secrets))
        assertEquals("nothing here", Variables.mask("nothing here", emptyMap()))
    }
}
