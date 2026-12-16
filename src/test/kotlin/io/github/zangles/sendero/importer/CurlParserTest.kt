package io.github.zangles.sendero.importer

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CurlParserTest {

    @Test
    fun `chrome copy as cURL bash`() {
        val command = """
            curl 'https://gw.test/api/invoices?page=2&status=abierta' \
              -H 'accept: application/json' \
              -H 'authorization: Bearer abc.def' \
              -H 'content-type: application/json' \
              -H 'sec-fetch-mode: cors' \
              -H 'priority: u=1, i' \
              --data-raw $'{"firstName":"it\'s","n":1}'
        """.trimIndent()
        val (spec, warnings) = CurlParser.parse(command)
        assertEquals("POST", spec.method)
        assertEquals("https://gw.test/api/invoices", spec.url)
        assertEquals(listOf(KeyValue("page", "2"), KeyValue("status", "abierta")), spec.params)
        assertEquals(RequestAuth(AuthType.BEARER, token = "abc.def"), spec.auth)
        // Content-Type matches the JSON body, so it goes; browser headers stay, unchecked.
        assertEquals(
            listOf(KeyValue("accept", "application/json"), KeyValue("sec-fetch-mode", "cors", enabled = false), KeyValue("priority", "u=1, i", enabled = false)),
            spec.headers,
        )
        assertEquals(BodyType.JSON, spec.body.type)
        assertEquals("""{"firstName":"it's","n":1}""", spec.body.content)
        assertEquals("invoices", spec.name)
        assertEquals(1, warnings.size) // the unchecked browser headers
    }

    @Test
    fun `chrome copy as cURL cmd`() {
        val command = "curl ^\"https://gw.test/api/invoices/42^\" ^\r\n" +
            "  -H ^\"accept: */*^\" ^\r\n" +
            "  -H ^\"content-type: application/json^\" ^\r\n" +
            "  --data-raw ^\"^{^\\^\"firstName^\\^\":^\\^\"a b^\\^\",^\\^\"path^\\^\":^\\^\"C:^\\^\\dir^\\^\"^}^\""
        val (spec, _) = CurlParser.parse(command)
        assertEquals("https://gw.test/api/invoices/42", spec.url)
        assertEquals(listOf(KeyValue("accept", "*/*")), spec.headers)
        assertEquals("""{"firstName":"a b","path":"C:\\dir"}""", spec.body.content)
        assertEquals("invoices 42", spec.name)
    }

    @Test
    fun `flags, basic auth and query data`() {
        val (spec, warnings) = CurlParser.parse(
            """curl -sSL -XPUT -u admin:hun:ter2 -G -d status=abierta --data-urlencode "q=a b&c" -A Sendero http://localhost:8000/api/search""",
        )
        assertEquals("PUT", spec.method)
        assertEquals(RequestAuth(AuthType.BASIC, username = "admin", password = "hun:ter2"), spec.auth)
        assertEquals(listOf(KeyValue("status", "abierta"), KeyValue("q", "a+b%26c")), spec.params)
        assertEquals(BodyType.NONE, spec.body.type)
        assertEquals(listOf(KeyValue("User-Agent", "Sendero")), spec.headers)
        assertTrue(warnings.isEmpty(), warnings.toString())

        assertEquals("HEAD", CurlParser.parse("curl -I https://x.test").spec.method)
        assertEquals("GET", CurlParser.parse("curl.exe https://x.test/").spec.method)
    }

    @Test
    fun `form data without content type`() {
        val form = CurlParser.parse("curl https://x.test/login -d 'user=alice' -d 'passkey=a%26b'").spec
        assertEquals("POST", form.method)
        assertEquals(BodyType.FORM_URLENCODED, form.body.type)
        assertEquals(listOf(KeyValue("user", "alice"), KeyValue("passkey", "a&b")), form.body.form)

        val (json, warnings) = CurlParser.parse("""curl https://x.test/api -d '{"a":1}'""")
        assertEquals(BodyType.JSON, json.body.type)
        assertEquals(1, warnings.size)

        val jsonFlag = CurlParser.parse("""curl https://x.test/api --json '{"a":1}'""").spec
        assertEquals(BodyType.JSON, jsonFlag.body.type)
        assertEquals(listOf(KeyValue("Accept", "application/json")), jsonFlag.headers)
    }

    @Test
    fun `basic header moves to the auth tab, other schemes stay`() {
        val basic = CurlParser.parse("curl https://x.test -H 'Authorization: Basic YWRtaW46aHVudGVyMg=='").spec
        assertEquals(RequestAuth(AuthType.BASIC, username = "admin", password = "hunter2"), basic.auth)
        assertTrue(basic.headers.isEmpty())

        val digest = CurlParser.parse("curl https://x.test -H 'Authorization: Digest abc'").spec
        assertEquals(AuthType.NONE, digest.auth.type)
        assertEquals(listOf(KeyValue("Authorization", "Digest abc")), digest.headers)
    }

    @Test
    fun `what cannot be imported is reported`() {
        val (spec, warnings) = CurlParser.parse("curl -k -F file=@a.pdf -d @body.json --weird https://x.test/upload | jq .")
        assertEquals("https://x.test/upload", spec.url)
        assertEquals(3, warnings.size, warnings.toString())
        assertEquals(listOf(KeyValue("file", "a.pdf", file = true)), spec.body.multipart)
        assertTrue(warnings.any { "body.json" in it } && warnings.any { "--weird" in it } && warnings.any { "-k" in it })
    }

    @Test
    fun `errors`() {
        assertThrows<CurlParseException> { CurlParser.parse("wget https://x.test") }
        assertThrows<CurlParseException> { CurlParser.parse("curl -H 'a: b'") }
        assertThrows<CurlParseException> { CurlParser.parse("curl https://x.test -H") }
        assertFalse(CurlParser.looksLikeCurl("curly"))
        assertTrue(CurlParser.looksLikeCurl("  curl 'x'"))
    }

    @Test
    fun `request names`() {
        assertEquals("pre-invoice", CurlParser.nameFor("https://gw.test/api/pre-invoice"))
        assertEquals("gw.test", CurlParser.nameFor("https://gw.test"))
        assertEquals("users 3f2b8c9e-1a2b-4c3d-8e9f-0a1b2c3d4e5f", CurlParser.nameFor("gw.test/users/3f2b8c9e-1a2b-4c3d-8e9f-0a1b2c3d4e5f/"))
        assertEquals("my invoices", CurlParser.nameFor("https://gw.test/my%20invoices"))
    }
}
