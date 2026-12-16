package io.github.zangles.sendero.storage

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RequestYamlTest {

    private val full = RequestSpec(
        name = "Listar facturas",
        method = "POST",
        url = "{{baseUrl}}/api/facturas",
        params = listOf(KeyValue("page", "1"), KeyValue("debug", "on", enabled = false)),
        headers = listOf(KeyValue("Accept", "application/json"), KeyValue("X-Code", "007")),
        body = RequestBody(
            type = BodyType.JSON,
            content = "{\n  \"estado\": \"pagada\",\n  \"ids\": [1, 2]\n}",
            form = listOf(KeyValue("a", "b")),
        ),
    )

    @Test
    fun `round trip keeps every field`() {
        assertEquals(full, RequestYaml.read(RequestYaml.write(full), "fallback"))
    }

    @Test
    fun `writes a readable document`() {
        val expected = """
            name: Listar facturas
            method: POST
            url: '{{baseUrl}}/api/facturas'
            params:
              - key: page
                value: 1
              - key: debug
                value: on
                enabled: false
            headers:
              - key: Accept
                value: application/json
              - key: X-Code
                value: '007'
            body:
              type: json
              content: |-
                {
                  "estado": "pagada",
                  "ids": [1, 2]
                }
              form:
                - key: a
                  value: b

        """.trimIndent()
        assertEquals(expected, RequestYaml.write(full))
    }

    @Test
    fun `auth is written after params and keeps every field`() {
        val spec = RequestSpec(
            name = "Login",
            url = "http://x",
            params = listOf(KeyValue("a", "1")),
            auth = RequestAuth(AuthType.BASIC, token = "old", username = "admin", password = "{{password}}"),
        )
        val text = RequestYaml.write(spec)
        assertEquals(
            """
            name: Login
            method: GET
            url: http://x
            params:
              - key: a
                value: 1
            auth:
              type: basic
              token: old
              username: admin
              password: '{{password}}'

            """.trimIndent(),
            text,
        )
        assertEquals(spec, RequestYaml.read(text, "x"))
        assertEquals(RequestAuth(), RequestYaml.read("auth:\n  type: oauth2\n", "x").auth)
    }

    @Test
    fun `docs and timeout go last and come back`() {
        val spec = RequestSpec(name = "x", url = "http://a.test", docs = "# Título\n\nDevuelve **200**.", timeoutSeconds = 0)
        val text = RequestYaml.write(spec)
        assertEquals(
            "name: x\nmethod: GET\nurl: http://a.test\nsettings:\n  timeout_seconds: 0\ndocs: |-\n  # Título\n\n  Devuelve **200**.\n",
            text,
        )
        assertEquals(spec, RequestYaml.read(text, "x"))
        assertEquals(null, RequestYaml.read("name: x\nsettings:\n  timeout_seconds: lots\n", "x").timeoutSeconds)
    }

    @Test
    fun `leaves out empty sections`() {
        val text = RequestYaml.write(RequestSpec(name = "Ping", url = "http://localhost/ping"))
        assertEquals("name: Ping\nmethod: GET\nurl: http://localhost/ping\n", text)
    }

    @Test
    fun `scalars are never typed`() {
        val spec = RequestYaml.read(
            """
            name: 123
            method: get
            url: http://x
            headers:
              - key: X-Flag
                value: yes
              - key: X-Zero
                value: 0012
              - key: X-Empty
                value:
            """.trimIndent(),
            "fallback",
        )
        assertEquals("123", spec.name)
        assertEquals("GET", spec.method)
        assertEquals(listOf("yes", "0012", ""), spec.headers.map { it.value })
        assertTrue(spec.headers.all { it.enabled })
    }

    @Test
    fun `tolerates missing and unknown fields`() {
        val spec = RequestYaml.read("url: http://x\nbody:\n  type: graphql\nextra: 1\n", "From file")
        assertEquals("From file", spec.name)
        assertEquals("GET", spec.method)
        assertEquals(BodyType.NONE, spec.body.type)
        assertEquals(RequestYaml.read("", "Empty"), RequestSpec(name = "Empty"))
    }

    @Test
    fun `windows line breaks become unix`() {
        val spec = RequestSpec(name = "CRLF", body = RequestBody(BodyType.TEXT, "a\r\nb\r\n"))
        val text = RequestYaml.write(spec)
        assertFalse('\r' in text)
        assertEquals("a\nb\n", RequestYaml.read(text, "x").body.content)
    }

    @Test
    fun `invalid yaml is reported`() {
        assertThrows<InvalidRequestFileException> { RequestYaml.read("name: [unclosed", "x") }
        assertThrows<InvalidRequestFileException> { RequestYaml.read("- just\n- a list\n", "x") }
    }
}
