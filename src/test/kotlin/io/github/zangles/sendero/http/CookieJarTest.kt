package io.github.zangles.sendero.http

import com.sun.net.httpserver.HttpServer
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/** Cookies against a local server, the jar on disk, and the response timeout. */
class CookieJarTest {

    private lateinit var server: HttpServer
    private val release = CountDownLatch(1)
    private val base get() = "http://127.0.0.1:${server.address.port}"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // A login answered with a redirect, as Laravel does: the session cookie comes with the 302.
        server.createContext("/login") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "laravel_session=abc123; Path=/; HttpOnly")
            exchange.responseHeaders.add("Set-Cookie", "remember=yes; Max-Age=3600; Path=/")
            exchange.responseHeaders.add("Location", "/home")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/home") { exchange -> reply(exchange, exchange.requestHeaders["Cookie"].orEmpty().joinToString("; ")) }
        server.createContext("/logout") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "laravel_session=; Max-Age=0; Path=/")
            reply(exchange, "bye")
        }
        server.createContext("/slow") { exchange ->
            release.await(10, TimeUnit.SECONDS)
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
    }

    private fun reply(exchange: com.sun.net.httpserver.HttpExchange, text: String) {
        val bytes = text.toByteArray()
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @AfterEach
    fun stop() {
        release.countDown()
        server.stop(0)
    }

    private fun get(sender: RequestSender, path: String, timeout: Duration? = null) =
        sender.send(RequestSpec(name = "t", url = "$base$path"), timeout = timeout).result.get(10, TimeUnit.SECONDS)

    @Test
    fun `cookies set before a redirect are sent back, also after a restart`(@TempDir dir: Path) {
        val jar = CookieJar()
        val sender = RequestSender(RequestSender.newClient(cookies = jar.manager))

        val home = get(sender, "/login")
        assertEquals(200, home.statusCode)
        assertEquals(setOf("laravel_session=abc123", "remember=yes"), home.text().split("; ").toSet())
        assertTrue(jar.dirty)

        val cookies = jar.list()
        assertEquals(listOf("laravel_session", "remember"), cookies.map { it.name })
        assertNull(cookies[0].expires, "a session cookie")
        assertTrue(cookies[0].httpOnly)
        val expires = cookies[1].expires
        assertNotNull(expires)
        assertTrue(Duration.between(Instant.now(), expires).toMinutes() in 58..60)

        // On disk and back, as when the IDE restarts.
        val files = CookieFiles(dir.resolve("cookies.yaml"))
        files.write(mapOf("Gateway" to cookies, "Empty" to emptyList()))
        val read = files.read()
        assertEquals(setOf("Gateway"), read.keys)
        assertEquals(cookies, read.getValue("Gateway"))
        val restored = CookieJar(read.getValue("Gateway"))
        assertFalse(restored.dirty)
        val again = RequestSender(RequestSender.newClient(cookies = restored.manager))
        assertEquals(setOf("laravel_session=abc123", "remember=yes"), get(again, "/home").text().split("; ").toSet())

        // A server deleting a cookie (Max-Age=0), and deleting one by hand.
        get(again, "/logout")
        assertEquals(listOf("remember"), restored.list().map { it.name })
        restored.remove(restored.list().single())
        assertEquals("", get(again, "/home").text())
    }

    @Test
    fun `expired cookies are not loaded and a broken file reads as empty`(@TempDir dir: Path) {
        val old = StoredCookie("127.0.0.1", "/", "old", "x", Instant.now().minusSeconds(5))
        val fresh = StoredCookie("127.0.0.1", "/", "fresh", "y", Instant.now().plusSeconds(600))
        assertEquals(listOf("fresh"), CookieJar(listOf(old, fresh)).list().map { it.name })

        val file = dir.resolve("cookies.yaml")
        file.toFile().writeText("Gateway: [unclosed")
        assertEquals(emptyMap<String, List<StoredCookie>>(), CookieFiles(file).read())
    }

    @Test
    fun `a slow answer stops at the timeout`() {
        val sender = RequestSender(RequestSender.newClient())
        val error = assertThrows<ExecutionException> { get(sender, "/slow", Duration.ofMillis(300)) }
        assertTrue(RequestSender.isResponseTimeout(error))
        assertEquals("The server did not answer in time", RequestSender.describe(error))
    }
}
