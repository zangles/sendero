package io.github.zangles.sendero.http

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.RequestSpec

/**
 * Writes a request as a curl command for bash (also Git Bash, WSL and macOS), with the same URL,
 * headers and body that Sendero sends. Variables must be resolved first (see [Variables.resolve]).
 * Sendero's default `Accept` and `User-Agent` are left out: curl sends its own.
 */
object CurlExport {

    @Throws(RequestBuildException::class)
    fun toCurl(spec: RequestSpec): String {
        // Validates the request (undefined variables, bad URL or headers) and gives the final URL.
        val uri = HttpRequestFactory.build(spec).request.uri()
        val method = spec.method.trim().uppercase().ifEmpty { "GET" }
        val body = HttpRequestFactory.bodyText(spec)

        val headers = spec.headers.filter { it.enabled && it.key.isNotBlank() && it.key.trim().lowercase() !in HttpRequestFactory.RESTRICTED_HEADERS }
        fun hasHeader(name: String) = headers.any { it.key.trim().equals(name, ignoreCase = true) }

        val options = mutableListOf<String>()
        for (header in headers) options += "-H ${quote("${header.key.trim()}: ${header.value}")}"
        if (!hasHeader("Authorization")) {
            when (spec.auth.type) {
                AuthType.BASIC -> if (spec.auth.username.isNotEmpty() || spec.auth.password.isNotEmpty()) {
                    options += "-u ${quote("${spec.auth.username}:${spec.auth.password}")}"
                }
                else -> HttpRequestFactory.authorization(spec.auth)?.let { options += "-H ${quote("Authorization: $it")}" }
            }
        }
        spec.timeoutSeconds?.takeIf { it > 0 }?.let { options += "--max-time $it" }
        if (body != null) {
            if (!hasHeader("Content-Type")) options += "-H ${quote("Content-Type: ${body.second}")}"
            options += "--data-raw ${quote(body.first)}"
        }

        // curl infers GET, and POST when there is data; HEAD needs --head (with -X HEAD curl waits for a body).
        val methodOption = when {
            method == "HEAD" -> "--head "
            method == "GET" && body == null -> ""
            method == "POST" && body != null -> ""
            else -> "-X $method "
        }
        val first = "curl $methodOption${quote(uri.toString())}"
        return (listOf(first) + options.map { "  $it" }).joinToString(" \\\n")
    }

    /** Single quotes keep everything literal in bash; a quote inside becomes `'\''`. */
    internal fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"
}
