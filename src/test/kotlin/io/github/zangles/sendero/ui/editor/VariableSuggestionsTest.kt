package io.github.zangles.sendero.ui.editor

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.ui.response.ResponseFiles
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.net.URI

class VariableSuggestionsTest {

    @Test
    fun `partial name after braces`() {
        assertEquals("", VariableSuggestions.partial("http://{{"))
        assertEquals("base", VariableSuggestions.partial("{{ base"))
        assertEquals("\$uu", VariableSuggestions.partial("x-{{\$uu"))
        assertNull(VariableSuggestions.partial("{{baseUrl}}/api"))
        assertNull(VariableSuggestions.partial("{ base"))
    }

    @Test
    fun `filter, insertion and hints`() {
        val environments = listOf(
            Environment("Local", listOf(KeyValue("baseUrl", "http://gw.test"), KeyValue("apiToken", ""))),
            Environment("Prod", listOf(KeyValue("baseUrl", "https://gw.example"), KeyValue("prodOnly", "x"))),
        )
        val all = VariableSuggestions.of(environments, "Local")
        assertEquals(listOf("baseUrl", "apiToken", "prodOnly", "\$uuid", "\$timestamp", "\$isoTimestamp", "\$randomInt"), all.map { it.name })
        assertEquals(listOf("http://gw.test", "empty", "not in Local"), all.take(3).map { it.hint })
        assertEquals("no environment chosen", VariableSuggestions.of(environments, null).first().hint)
        val withSecrets = listOf(Environment("Local", listOf(KeyValue("apiToken", "s3cr3t", secret = true), KeyValue("other", "", secret = true))))
        assertEquals(listOf("secret", "secret, no value on this machine"), VariableSuggestions.of(withSecrets, "Local").take(2).map { it.hint })

        // Keys of the .env file come as env.NAME, without their value; a reserved own name is left out.
        val withFile = listOf(Environment("Local", listOf(KeyValue("baseUrl", "x"), KeyValue("env.APP_URL", "clash"))))
        val fromFile = VariableSuggestions.of(withFile, "Local", mapOf("APP_URL" to "http://gw.test", "DB_PASSWORD" to "p"))
        assertEquals(listOf("baseUrl" to "x", "env.APP_URL" to "from .env", "env.DB_PASSWORD" to "from .env"), fromFile.take(3).map { it.name to it.hint })
        assertEquals("env.DB_PASSWORD", VariableSuggestions.filter(fromFile, "env.D").first().name)

        // Nothing starts with "t", so the names containing it, in order.
        assertEquals(listOf("apiToken", "\$timestamp", "\$isoTimestamp", "\$randomInt"), VariableSuggestions.filter(all, "t").map { it.name })
        assertEquals(listOf("apiToken", "prodOnly", "\$isoTimestamp", "\$randomInt"), VariableSuggestions.filter(all, "o").map { it.name })
        assertEquals(listOf("baseUrl"), VariableSuggestions.filter(all, "BASE").map { it.name })

        assertEquals("baseUrl}}", VariableSuggestions.insertion("baseUrl", "/api"))
        assertEquals("baseUrl", VariableSuggestions.insertion("baseUrl", " }}/api"))
    }

    @Test
    fun `undefined variables only in what is sent`() {
        val spec = RequestSpec(
            name = "x",
            url = "{{baseUrl}}/{{\$uuid}}",
            headers = listOf(KeyValue("X-A", "{{a}}"), KeyValue("X-Off", "{{off}}", enabled = false)),
            auth = RequestAuth(AuthType.BASIC, token = "{{oldToken}}", username = "{{user}}"),
        )
        assertEquals(listOf("a", "user"), VariableSuggestions.undefined(spec, setOf("baseUrl")))
    }

    @Test
    fun `response file names`() {
        assertEquals("json", ResponseFiles.extension("application/json; charset=utf-8"))
        assertEquals("txt", ResponseFiles.extension(null))
        assertEquals("bin", ResponseFiles.extension("application/octet-stream"))
        assertEquals("42.json", ResponseFiles.defaultName(URI("http://x.test/api/invoices/42"), "json"))
        assertEquals("reporte.pdf", ResponseFiles.defaultName(URI("http://x.test/reporte.pdf"), "bin"))
        assertEquals("response.txt", ResponseFiles.defaultName(URI("http://x.test"), "txt"))
    }
}
