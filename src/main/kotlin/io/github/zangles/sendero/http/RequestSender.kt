package io.github.zangles.sendero.http

import io.github.zangles.sendero.model.RequestSpec
import java.net.ConnectException
import java.net.CookieHandler
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.net.http.HttpConnectTimeoutException
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.channels.UnresolvedAddressException
import java.nio.charset.Charset
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

/** What came back. [body] holds the raw bytes; [text] decodes them with the declared charset. */
class ResponseData(
    val statusCode: Int,
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
    val durationMs: Long,
    val uri: URI,
    val warnings: List<String> = emptyList(),
) {
    val contentType: String? get() = header("Content-Type")

    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    val charset: Charset
        get() {
            val declared = contentType?.split(';')
                ?.map { it.trim() }
                ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
                ?.substringAfter('=')
                ?.trim('"', ' ')
            return declared?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
        }

    fun text(maxBytes: Int = Int.MAX_VALUE): String = String(body, 0, minOf(body.size, maxBytes), charset)
}

/** A request on its way: [result] completes with the response; [cancel] aborts it. */
class InFlightRequest(val result: CompletableFuture<ResponseData>, private val onCancel: () -> Unit) {
    fun cancel() = onCancel()
}

/** Sends requests with a `java.net.http` client. Pure: the IDE wiring lives in [SenderoHttpService]. */
class RequestSender(private val client: HttpClient) {

    /**
     * Sends [spec] with its variables resolved; [timeout] is the wait for the response (null: no
     * limit); relative file paths in the body start at [baseDir], the folder of the request file.
     */
    @Throws(RequestBuildException::class)
    fun send(spec: RequestSpec, variables: Map<String, String> = emptyMap(), timeout: Duration? = null, baseDir: Path? = null): InFlightRequest {
        val built = HttpRequestFactory.build(Variables.resolve(spec, variables), timeout, baseDir)
        val started = System.nanoTime()
        val call = client.sendAsync(built.request, HttpResponse.BodyHandlers.ofByteArray())
        val result = call.thenApply { response ->
            ResponseData(
                statusCode = response.statusCode(),
                headers = response.headers().map().flatMap { (name, values) -> values.map { name to it } },
                body = response.body() ?: ByteArray(0),
                durationMs = (System.nanoTime() - started) / 1_000_000,
                uri = response.uri(),
                warnings = built.warnings,
            )
        }
        return InFlightRequest(result) {
            result.cancel(true) // first, so the result reports a cancellation and not an error
            call.cancel(true)
        }
    }

    companion object {
        fun newClient(sslContext: SSLContext? = null, cookies: CookieHandler? = null): HttpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(15))
            .apply { sslContext?.let(::sslContext) }
            .apply { cookies?.let(::cookieHandler) }
            .build()

        /** The server took longer than the timeout to answer (not a connection timeout). */
        fun isResponseTimeout(error: Throwable): Boolean =
            generateSequence(error) { it.cause }.any { it is HttpTimeoutException && it !is HttpConnectTimeoutException }

        /** A short message for the user instead of a stack trace. */
        fun describe(error: Throwable): String {
            var cause = error
            while ((cause is CompletionException || cause is ExecutionException) && cause.cause != null) cause = cause.cause!!
            val chain = generateSequence(cause) { it.cause }.toList()
            return when {
                chain.any { it is HttpConnectTimeoutException } -> "Connection timed out"
                chain.any { it is HttpTimeoutException } -> "The server did not answer in time"
                chain.any { it is UnresolvedAddressException || it is UnknownHostException } -> "Unknown host"
                chain.any { it is ConnectException } -> "Could not connect (is the server running?)"
                chain.any { it is SSLException } -> "SSL error: " + (chain.first { it is SSLException }.message ?: "handshake failed")
                else -> cause.message?.takeIf { it.isNotBlank() } ?: cause.javaClass.simpleName
            }
        }
    }
}
