package io.github.zangles.sendero.http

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

class HttpRequestFactoryTest {

    private fun spec(url: String, vararg params: KeyValue) = RequestSpec(name = "t", url = url, params = params.toList())

    @Test
    fun `url gets a scheme and encoded params`() {
        assertEquals(
            "http://localhost:8000/api/invoices?q=a%20b&status=paid&flag&firstName=Jos%C3%A9&r=a%26b%3Dc",
            HttpRequestFactory.buildUri(
                spec(
                    "localhost:8000/api/invoices",
                    KeyValue("q", "a b"), KeyValue("status", "paid"), KeyValue("off", "x", enabled = false),
                    KeyValue("flag", ""), KeyValue("firstName", "José"), KeyValue("r", "a&b=c"),
                ),
            ).toString(),
        )
    }

    @Test
    fun `existing percent escapes are kept`() {
        assertEquals("https://x.test/a%20b/c%20d?v=1%2B1", HttpRequestFactory.buildUri(spec("https://x.test/a%20b/c d", KeyValue("v", "1%2B1"))).toString())
    }

    @Test
    fun `invalid urls are explained`() {
        assertEquals("Enter a URL", assertThrows<RequestBuildException> { HttpRequestFactory.buildUri(spec("  ")) }.message)
        assertThrows<RequestBuildException> { HttpRequestFactory.buildUri(spec("ftp://x")) }
        val e = assertThrows<RequestBuildException> { HttpRequestFactory.buildUri(spec("{{baseUrl}}/api")) }
        assertTrue(e.message!!.contains("{{baseUrl}}"))
    }

    @Test
    fun `default headers and content type`() {
        val built = HttpRequestFactory.build(
            RequestSpec(
                name = "t",
                method = "post",
                url = "http://x",
                headers = listOf(KeyValue("X-Id", "7"), KeyValue("Host", "other"), KeyValue("X-Off", "1", enabled = false)),
                body = RequestBody(BodyType.JSON, "{}"),
            ),
        )
        val request = built.request
        assertEquals("POST", request.method())
        assertEquals("7", request.headers().firstValue("X-Id").get())
        assertEquals("application/json", request.headers().firstValue("Content-Type").get())
        assertEquals("*/*", request.headers().firstValue("Accept").get())
        assertFalse(request.headers().firstValue("X-Off").isPresent)
        assertEquals(1, built.warnings.size) // Host is managed by the client
    }

    @Test
    fun `auth tab becomes the Authorization header`() {
        fun authHeader(auth: RequestAuth, headers: List<KeyValue> = emptyList()) =
            HttpRequestFactory.build(RequestSpec(name = "t", url = "http://x", auth = auth, headers = headers))

        assertEquals("Bearer abc", authHeader(RequestAuth(AuthType.BEARER, token = " abc ")).request.headers().firstValue("Authorization").get())
        assertEquals(
            "Basic am9zw6k6aHVudGVyMg==", // base64("josé:hunter2") in UTF-8
            authHeader(RequestAuth(AuthType.BASIC, username = "josé", password = "hunter2")).request.headers().firstValue("Authorization").get(),
        )
        assertFalse(authHeader(RequestAuth(AuthType.BEARER, token = "")).request.headers().firstValue("Authorization").isPresent)
        assertFalse(authHeader(RequestAuth(AuthType.NONE, token = "kept")).request.headers().firstValue("Authorization").isPresent)

        // A header typed in Headers wins, and the user is told.
        val built = authHeader(RequestAuth(AuthType.BEARER, token = "tab"), listOf(KeyValue("Authorization", "Bearer typed")))
        assertEquals(listOf("Bearer typed"), built.request.headers().allValues("Authorization"))
        assertEquals(1, built.warnings.size)
    }

    @Test
    fun `explicit content type wins`() {
        val request = HttpRequestFactory.build(
            RequestSpec(
                name = "t", method = "PUT", url = "http://x",
                headers = listOf(KeyValue("content-type", "application/vnd.api+json")),
                body = RequestBody(BodyType.JSON, "{}"),
            ),
        ).request
        assertEquals(listOf("application/vnd.api+json"), request.headers().allValues("Content-Type"))
    }
}
