package io.github.zangles.sendero.http

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestSpec
import java.io.FileNotFoundException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.UUID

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
    fun build(spec: RequestSpec, timeout: Duration? = null, baseDir: Path? = null): BuiltRequest {
        val uri = buildUri(spec)
        val builder = HttpRequest.newBuilder(uri)
        timeout?.let(builder::timeout)
        val warnings = mutableListOf<String>()
        val body = body(spec, baseDir)

        val headers = spec.headers.filter { it.enabled && it.key.isNotBlank() }
        checkVariables(headers.flatMap { listOf(it.key, it.value) })
        for (header in headers) {
            val name = header.key.trim()
            if (name.lowercase() in RESTRICTED_HEADERS) {
                warnings += "The $name header is set by the HTTP client and was not sent"
                continue
            }
            // A multipart body only works with its own boundary in the Content-Type.
            if (body.multipart && name.equals("Content-Type", ignoreCase = true)) {
                if (!header.value.trim().startsWith("multipart/form-data", ignoreCase = true)) {
                    warnings += "The Content-Type header was replaced by multipart/form-data: the body is multipart"
                }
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

        val userContentType = !body.multipart && hasHeader("Content-Type")
        if (body.contentType != null && !userContentType) builder.header("Content-Type", body.contentType)
        builder.method(spec.method.trim().uppercase().ifEmpty { "GET" }, body.publisher)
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

    private class Body(val publisher: HttpRequest.BodyPublisher, val contentType: String?, val multipart: Boolean = false)

    @Throws(RequestBuildException::class)
    private fun body(spec: RequestSpec, baseDir: Path?): Body {
        val body = spec.body
        return when (body.type) {
            BodyType.MULTIPART -> multipart(body.multipart, baseDir)
            BodyType.FILE -> {
                checkVariables(listOf(body.file))
                val file = BodyFiles.resolve(body.file, baseDir)
                Body(ofFile(file), BodyFiles.contentType(file))
            }
            else -> {
                val (text, contentType) = bodyText(spec) ?: return Body(HttpRequest.BodyPublishers.noBody(), null)
                Body(HttpRequest.BodyPublishers.ofString(text, Charsets.UTF_8), contentType)
            }
        }
    }

    /** The enabled multipart fields that are sent: the ones with a name. */
    fun multipartFields(fields: List<KeyValue>): List<KeyValue> = fields.filter { it.enabled && it.key.isNotBlank() }

    /** A `multipart/form-data` body (RFC 7578); files are streamed, not loaded in memory. */
    @Throws(RequestBuildException::class)
    private fun multipart(rows: List<KeyValue>, baseDir: Path?): Body {
        val fields = multipartFields(rows)
        checkVariables(fields.flatMap { listOf(it.key, it.value) })
        val boundary = "----SenderoBoundary" + UUID.randomUUID().toString().replace("-", "")
        val parts = mutableListOf<HttpRequest.BodyPublisher>()
        fun text(s: String) = HttpRequest.BodyPublishers.ofString(s, Charsets.UTF_8)
        for (field in fields) {
            val name = dispositionValue(field.key.trim())
            if (field.file) {
                val file = BodyFiles.resolve(field.value, baseDir)
                parts += text(
                    "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"; filename=\"${dispositionValue(file.fileName.toString())}\"\r\n" +
                        "Content-Type: ${BodyFiles.contentType(file)}\r\n\r\n",
                )
                parts += ofFile(file)
                parts += text("\r\n")
            } else {
                parts += text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n${field.value}\r\n")
            }
        }
        parts += text("--$boundary--\r\n")
        return Body(HttpRequest.BodyPublishers.concat(*parts.toTypedArray()), "multipart/form-data; boundary=$boundary", multipart = true)
    }

    /** Quotes and line breaks escaped as browsers do in `name="…"` and `filename="…"`. */
    private fun dispositionValue(text: String) = text.replace("\"", "%22").replace("\r", "%0D").replace("\n", "%0A")

    private fun ofFile(file: Path): HttpRequest.BodyPublisher = try {
        HttpRequest.BodyPublishers.ofFile(file)
    } catch (_: FileNotFoundException) {
        throw RequestBuildException("File not found: $file")
    }

    /** The body as sent (form fields encoded) and its default Content-Type; null when there is none or it is not text (multipart, file). */
    @Throws(RequestBuildException::class)
    fun bodyText(spec: RequestSpec): Pair<String, String>? {
        val body = spec.body
        return when (body.type) {
            BodyType.NONE, BodyType.MULTIPART, BodyType.FILE -> null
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
