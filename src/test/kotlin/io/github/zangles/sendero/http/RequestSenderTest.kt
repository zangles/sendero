package io.github.zangles.sendero.http

import com.sun.net.httpserver.HttpServer
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Real requests against a local server: what the server receives and what comes back. */
class RequestSenderTest {

    private lateinit var server: HttpServer
    private val sender = RequestSender(RequestSender.newClient())
    private val release = CountDownLatch(1)
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // Echoes what it received, as text: method, path?query, content type, body.
        server.createContext("/echo") { exchange ->
            val received = buildString {
                appendLine(exchange.requestMethod)
                appendLine(exchange.requestURI.rawPath + "?" + (exchange.requestURI.rawQuery ?: ""))
                appendLine(exchange.requestHeaders.getFirst("Content-Type") ?: "-")
                append(exchange.requestBody.readBytes().toString(Charsets.UTF_8))
            }.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            exchange.responseHeaders.add("X-Seen", "yes")
            exchange.sendResponseHeaders(201, received.size.toLong())
            exchange.responseBody.use { it.write(received) }
        }
        server.createContext("/slow") { exchange ->
            release.await(10, TimeUnit.SECONDS)
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        release.countDown()
        server.stop(0)
    }

    @Test
    fun `sends method, query, headers and json body`() {
        val response = sender.send(
            RequestSpec(
                name = "t",
                method = "POST",
                url = "$base/echo",
                params = listOf(KeyValue("q", "a b")),
                body = RequestBody(BodyType.JSON, """{"status":"paid"}"""),
            ),
        ).result.get(10, TimeUnit.SECONDS)

        assertEquals(201, response.statusCode)
        assertEquals("yes", response.header("x-seen"))
        assertEquals(
            listOf("POST", "/echo?q=a%20b", "application/json", """{"status":"paid"}"""),
            response.text().lines(),
        )
        assertTrue(response.durationMs >= 0)
    }

    @Test
    fun `sends form fields encoded`() {
        val response = sender.send(
            RequestSpec(
                name = "t", method = "POST", url = "$base/echo",
                body = RequestBody(BodyType.FORM_URLENCODED, form = listOf(KeyValue("firstName", "José Pérez"), KeyValue("a", "1&2"))),
            ),
        ).result.get(10, TimeUnit.SECONDS)
        val lines = response.text().lines()
        assertEquals("application/x-www-form-urlencoded", lines[2])
        assertEquals("firstName=Jos%C3%A9+P%C3%A9rez&a=1%262", lines[3])
    }

    @Test
    fun `connection errors are described`() {
        val freePort = ServerSocket(0).use { it.localPort }
        val error = assertThrows<ExecutionException> {
            sender.send(RequestSpec(name = "t", url = "http://127.0.0.1:$freePort/")).result.get(20, TimeUnit.SECONDS)
        }
        assertEquals("Could not connect (is the server running?)", RequestSender.describe(error))
    }

    @Test
    fun `a request can be cancelled`() {
        val inFlight = sender.send(RequestSpec(name = "t", url = "$base/slow"))
        inFlight.cancel()
        assertThrows<CancellationException> { inFlight.result.get(10, TimeUnit.SECONDS) }
    }
}
