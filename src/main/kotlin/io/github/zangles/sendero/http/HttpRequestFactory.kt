package io.github.zangles.sendero.http

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestSpec
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.time.Duration
import java.util.Base64

/** The request is not complete enough to be sent; [message] says why, for the user. */
class RequestBuildException(message: String) : Exception(message)

/** A request ready to send, and notes for the user (headers that could not be sent). */
class BuiltRequest(val request: HttpRequest, val warnings: List<String>)

/** Turns a saved [RequestSpec] into a `java.net.http` request. Pure: no IDE dependencies. */
object HttpRequestFactory {

    /** Headers `java.net.http` refuses to set: the client manages them itself. */
    internal val RESTRICTED_HEADERS = setOf("connection", "content-length", "expect", "host", "upgrade")

    private val SCHEME = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://""")

    @Throws(RequestBuildException::class)
    fun build(spec: RequestSpec, timeout: Duration? = null): BuiltRequest {
        val uri = buildUri(spec)
        val builder = HttpRequest.newBuilder(uri)
        timeout?.let(builder::timeout)
        val warnings = mutableListOf<String>()

        val headers = spec.headers.filter { it.enabled && it.key.isNotBlank() }
        checkVariables(headers.flatMap { listOf(it.key, it.value) })
        for (header in headers) {
            val name = header.key.trim()
            if (name.lowercase() in RESTRICTED_HEADERS) {
                warnings += "The $name header is set by the HTTP client and was not sent"
                continue
            }
            try {
                builder.header(name, header.value)
            } catch (e: IllegalArgumentException) {
                throw RequestBuildException("Invalid header '$name': ${e.message}")
            }
        }
        fun hasHeader(name: String) = headers.any { it.key.trim().equals(name, ignoreCase = true) }
        if (!hasHeader("Accept")) builder.header("Accept", "*/*")
        if (!hasHeader("User-Agent")) builder.header("User-Agent", "Sendero")
        authorization(spec.auth)?.let { value ->
            if (hasHeader("Authorization")) {
                warnings += "The Authorization header in Headers was sent instead of the Auth tab"
            } else {
                builder.header("Authorization", value)
            }
        }

        val (publisher, contentType) = body(spec)
        if (contentType != null && !hasHeader("Content-Type")) builder.header("Content-Type", contentType)
        builder.method(spec.method.trim().uppercase().ifEmpty { "GET" }, publisher)
        return BuiltRequest(builder.build(), warnings)
    }

    /** The final URL: scheme added if missing (`localhost:8000` → `http://localhost:8000`), enabled params appended and encoded. */
    @Throws(RequestBuildException::class)
    fun buildUri(spec: RequestSpec): URI {
        var base = spec.url.trim().substringBefore('#')
        if (base.isEmpty()) throw RequestBuildException("Enter a URL")
        val params = spec.params.filter { it.enabled && (it.key.isNotEmpty() || it.value.isNotEmpty()) }
        checkVariables(listOf(base) + params.flatMap { listOf(it.key, it.value) })

        if (!SCHEME.containsMatchIn(base)) base = "http://$base"
        val scheme = base.substringBefore("://").lowercase()
        if (scheme != "http" && scheme != "https") throw RequestBuildException("Only http and https URLs are supported")

        val query = params.joinToString("&") { param ->
            val key = UrlEncoding.queryComponent(param.key)
            if (param.value.isEmpty()) key else "$key=${UrlEncoding.queryComponent(param.value)}"
        }
        val text = UrlEncoding.url(base) + if (query.isEmpty()) "" else "?$query"
        val uri = try {
            URI(text)
        } catch (e: Exception) {
            throw RequestBuildException("Invalid URL: ${e.message}")
        }
        if (uri.host.isNullOrEmpty()) throw RequestBuildException("Invalid URL: no host in $text")
        return uri
    }

    private fun body(spec: RequestSpec): Pair<HttpRequest.BodyPublisher, String?> {
        val (text, contentType) = bodyText(spec) ?: return HttpRequest.BodyPublishers.noBody() to null
        return HttpRequest.BodyPublishers.ofString(text, Charsets.UTF_8) to contentType
    }

    /** The body as sent (form fields encoded) and its default Content-Type; null when there is none. */
    @Throws(RequestBuildException::class)
    fun bodyText(spec: RequestSpec): Pair<String, String>? {
        val body = spec.body
        return when (body.type) {
            BodyType.NONE -> null
            BodyType.FORM_URLENCODED -> {
                val fields = body.form.filter { it.enabled && it.key.isNotEmpty() }
                checkVariables(fields.flatMap { listOf(it.key, it.value) })
                fields.joinToString("&") { "${formEncode(it.key)}=${formEncode(it.value)}" } to "application/x-www-form-urlencoded"
            }
            BodyType.JSON, BodyType.XML, BodyType.TEXT -> {
                checkVariables(listOf(body.content))
                val contentType = when (body.type) {
                    BodyType.JSON -> "application/json"
                    BodyType.XML -> "application/xml"
                    else -> "text/plain"
                }
                body.content to contentType
            }
        }
    }

    /** The `Authorization` value for the Auth tab, or null when it sends nothing (no type, or an empty token). */
    @Throws(RequestBuildException::class)
    fun authorization(auth: RequestAuth): String? = when (auth.type) {
        AuthType.NONE -> null
        AuthType.BEARER -> {
            checkVariables(listOf(auth.token))
            auth.token.trim().takeIf { it.isNotEmpty() }?.let { "Bearer $it" }
        }
        AuthType.BASIC -> {
            checkVariables(listOf(auth.username, auth.password))
            if (auth.username.isEmpty() && auth.password.isEmpty()) {
                null
            } else {
                "Basic " + Base64.getEncoder().encodeToString("${auth.username}:${auth.password}".toByteArray(Charsets.UTF_8))
            }
        }
    }

    private fun formEncode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

    /** Variables still in the text were not resolved: say which, instead of sending `{{baseUrl}}` literally. */
    private fun checkVariables(texts: List<String>) {
        val names = texts.flatMap { Variables.names(it) }.distinct()
        if (names.isNotEmpty()) {
            throw RequestBuildException(
                "Undefined variables: " + names.joinToString { "{{$it}}" } +
                    ". Choose an environment next to the URL, or add them with Manage Environments… in that list.",
            )
        }
    }
}
