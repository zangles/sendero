package io.github.zangles.sendero.http

import io.github.zangles.sendero.importer.CurlParser
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CurlExportTest {

    @Test
    fun `post with json, bearer and query`() {
        val spec = RequestSpec(
            name = "Create",
            method = "POST",
            url = "https://gw.test/api/invoices",
            params = listOf(KeyValue("tipo", "a b"), KeyValue("off", "1", enabled = false)),
            auth = RequestAuth(AuthType.BEARER, token = "abc"),
            headers = listOf(KeyValue("Accept", "application/json"), KeyValue("Host", "x"), KeyValue("X-Off", "1", enabled = false)),
            body = RequestBody(BodyType.JSON, "{\n  \"firstName\": \"it's\"\n}"),
        )
        assertEquals(
            """
            curl 'https://gw.test/api/invoices?tipo=a%20b' \
              -H 'Accept: application/json' \
              -H 'Authorization: Bearer abc' \
              -H 'Content-Type: application/json' \
              --data-raw '{
              "firstName": "it'\''s"
            }'
            """.trimIndent(),
            CurlExport.toCurl(spec),
        )
    }

    @Test
    fun `methods, basic auth and form`() {
        assertEquals("curl 'http://localhost:8000/ping'", CurlExport.toCurl(RequestSpec(name = "p", url = "localhost:8000/ping")))
        assertEquals("curl --head 'http://x.test'", CurlExport.toCurl(RequestSpec(name = "p", method = "HEAD", url = "http://x.test")))
        assertEquals("curl -X DELETE 'http://x.test/1'", CurlExport.toCurl(RequestSpec(name = "p", method = "DELETE", url = "http://x.test/1")))
        assertEquals(
            "curl -X PUT 'http://x.test/login' \\\n  -u 'alice:hun:ter2' \\\n  -H 'Content-Type: application/x-www-form-urlencoded' \\\n  --data-raw 'user=alice&passkey=a%26b'",
            CurlExport.toCurl(
                RequestSpec(
                    name = "p",
                    method = "PUT",
                    url = "http://x.test/login",
                    auth = RequestAuth(AuthType.BASIC, username = "alice", password = "hun:ter2"),
                    body = RequestBody(BodyType.FORM_URLENCODED, form = listOf(KeyValue("user", "alice"), KeyValue("passkey", "a&b"))),
                ),
            ),
        )
    }

    @Test
    fun `undefined variables are not copied`() {
        assertThrows<RequestBuildException> { CurlExport.toCurl(RequestSpec(name = "p", url = "{{baseUrl}}/x")) }
    }

    @Test
    fun `importing the export gives the request back`() {
        val spec = RequestSpec(
            name = "invoices",
            method = "PATCH",
            url = "https://gw.test/api/invoices",
            params = listOf(KeyValue("page", "2")),
            auth = RequestAuth(AuthType.BASIC, username = "alice", password = "x'y"),
            headers = listOf(KeyValue("Accept", "application/json"), KeyValue("X-Trace", "1")),
            body = RequestBody(BodyType.JSON, """{"a": "b"}"""),
        )
        val (imported, warnings) = CurlParser.parse(CurlExport.toCurl(spec))
        assertEquals(spec, imported)
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `the request's own timeout becomes --max-time and back`() {
        val spec = RequestSpec(name = "slow", url = "http://gw.test/slow", timeoutSeconds = 90)
        val curl = CurlExport.toCurl(spec)
        assertEquals("curl 'http://gw.test/slow' \\\n  --max-time 90", curl)
        assertEquals(90, CurlParser.parse(curl).spec.timeoutSeconds)
        assertEquals(null, CurlParser.parse("curl -m 1.5x http://a.test").spec.timeoutSeconds)
        assertEquals(2, CurlParser.parse("curl -sm1.5 http://a.test").spec.timeoutSeconds)
    }
}
