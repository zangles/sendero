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
            curl 'https://gw.test/api/facturas?page=2&estado=abierta' \
              -H 'accept: application/json' \
              -H 'authorization: Bearer abc.def' \
              -H 'content-type: application/json' \
              -H 'sec-fetch-mode: cors' \
              -H 'priority: u=1, i' \
              --data-raw $'{"nombre":"it\'s","n":1}'
        """.trimIndent()
        val (spec, warnings) = CurlParser.parse(command)
        assertEquals("POST", spec.method)
        assertEquals("https://gw.test/api/facturas", spec.url)
        assertEquals(listOf(KeyValue("page", "2"), KeyValue("estado", "abierta")), spec.params)
        assertEquals(RequestAuth(AuthType.BEARER, token = "abc.def"), spec.auth)
        // Content-Type matches the JSON body, so it goes; browser headers stay, unchecked.
        assertEquals(
            listOf(KeyValue("accept", "application/json"), KeyValue("sec-fetch-mode", "cors", enabled = false), KeyValue("priority", "u=1, i", enabled = false)),
            spec.headers,
        )
        assertEquals(BodyType.JSON, spec.body.type)
        assertEquals("""{"nombre":"it's","n":1}""", spec.body.content)
        assertEquals("facturas", spec.name)
        assertEquals(1, warnings.size) // the unchecked browser headers
    }

    @Test
    fun `chrome copy as cURL cmd`() {
        val command = "curl ^\"https://gw.test/api/facturas/42^\" ^\r\n" +
            "  -H ^\"accept: */*^\" ^\r\n" +
            "  -H ^\"content-type: application/json^\" ^\r\n" +
            "  --data-raw ^\"^{^\\^\"nombre^\\^\":^\\^\"a b^\\^\",^\\^\"ruta^\\^\":^\\^\"C:^\\^\\dir^\\^\"^}^\""
        val (spec, _) = CurlParser.parse(command)
        assertEquals("https://gw.test/api/facturas/42", spec.url)
        assertEquals(listOf(KeyValue("accept", "*/*")), spec.headers)
        assertEquals("""{"nombre":"a b","ruta":"C:\\dir"}""", spec.body.content)
        assertEquals("facturas 42", spec.name)
    }

    @Test
    fun `flags, basic auth and query data`() {
        val (spec, warnings) = CurlParser.parse(
            """curl -sSL -XPUT -u admin:se:creto -G -d estado=abierta --data-urlencode "q=a b&c" -A Sendero http://localhost:8000/api/buscar""",
        )
        assertEquals("PUT", spec.method)
        assertEquals(RequestAuth(AuthType.BASIC, username = "admin", password = "se:creto"), spec.auth)
        assertEquals(listOf(KeyValue("estado", "abierta"), KeyValue("q", "a+b%26c")), spec.params)
        assertEquals(BodyType.NONE, spec.body.type)
        assertEquals(listOf(KeyValue("User-Agent", "Sendero")), spec.headers)
        assertTrue(warnings.isEmpty(), warnings.toString())

        assertEquals("HEAD", CurlParser.parse("curl -I https://x.test").spec.method)
        assertEquals("GET", CurlParser.parse("curl.exe https://x.test/").spec.method)
    }

    @Test
    fun `form data without content type`() {
        val form = CurlParser.parse("curl https://x.test/login -d 'user=ana' -d 'clave=a%26b'").spec
        assertEquals("POST", form.method)
        assertEquals(BodyType.FORM_URLENCODED, form.body.type)
        assertEquals(listOf(KeyValue("user", "ana"), KeyValue("clave", "a&b")), form.body.form)

        val (json, warnings) = CurlParser.parse("""curl https://x.test/api -d '{"a":1}'""")
        assertEquals(BodyType.JSON, json.body.type)
        assertEquals(1, warnings.size)

        val jsonFlag = CurlParser.parse("""curl https://x.test/api --json '{"a":1}'""").spec
        assertEquals(BodyType.JSON, jsonFlag.body.type)
        assertEquals(listOf(KeyValue("Accept", "application/json")), jsonFlag.headers)
    }

    @Test
    fun `basic header moves to the auth tab, other schemes stay`() {
        val basic = CurlParser.parse("curl https://x.test -H 'Authorization: Basic YWRtaW46c2VjcmV0bw=='").spec
        assertEquals(RequestAuth(AuthType.BASIC, username = "admin", password = "secreto"), basic.auth)
        assertTrue(basic.headers.isEmpty())

        val digest = CurlParser.parse("curl https://x.test -H 'Authorization: Digest abc'").spec
        assertEquals(AuthType.NONE, digest.auth.type)
        assertEquals(listOf(KeyValue("Authorization", "Digest abc")), digest.headers)
    }

    @Test
    fun `what cannot be imported is reported`() {
        val (spec, warnings) = CurlParser.parse("curl -k -F file=@a.pdf -d @body.json --weird https://x.test/subir | jq .")
        assertEquals("https://x.test/subir", spec.url)
        assertEquals(4, warnings.size, warnings.toString())
        assertTrue(warnings.any { "-F" in it } && warnings.any { "body.json" in it } && warnings.any { "--weird" in it } && warnings.any { "-k" in it })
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
        assertEquals("prefacturacion", CurlParser.nameFor("https://gw.test/api/prefacturacion"))
        assertEquals("gw.test", CurlParser.nameFor("https://gw.test"))
        assertEquals("usuarios 3f2b8c9e-1a2b-4c3d-8e9f-0a1b2c3d4e5f", CurlParser.nameFor("gw.test/usuarios/3f2b8c9e-1a2b-4c3d-8e9f-0a1b2c3d4e5f/"))
        assertEquals("mis facturas", CurlParser.nameFor("https://gw.test/mis%20facturas"))
    }
}
