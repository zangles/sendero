package io.github.zangles.sendero.importer

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.ui.editor.UrlQuery
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** An auth read from Bruno or Postman. */
internal sealed interface ImportedAuth {
    /** Use the folder's or collection's auth. */
    data object Inherit : ImportedAuth

    data class Set(val auth: RequestAuth) : ImportedAuth

    /** An API key: a header, or a query param when [inQuery]. */
    data class ApiKey(val key: String, val value: String, val inQuery: Boolean) : ImportedAuth

    companion object {
        val NONE = Set(RequestAuth())
    }
}

/** The parts of a request as the importers read them, before inheritance is applied. */
internal class RequestParts(
    val name: String,
    val method: String,
    val url: String,
    /** The query params; null to take them from the URL. */
    val query: List<KeyValue>?,
    val pathParams: List<KeyValue>,
    val headers: List<KeyValue>,
    val body: RequestBody,
    val auth: ImportedAuth,
) {
    fun toSpec(inherited: InheritedParts, warnings: ImportWarnings): RequestSpec {
        val (base, typed) = UrlQuery.split(url)
        var params = query ?: typed
        var headers = inherited.headersFor(headers)
        val auth = when (val chosen = if (auth == ImportedAuth.Inherit) inherited.auth ?: ImportedAuth.NONE else auth) {
            ImportedAuth.Inherit -> RequestAuth()
            is ImportedAuth.Set -> chosen.auth
            is ImportedAuth.ApiKey -> {
                if (chosen.inQuery) params = params + KeyValue(chosen.key, chosen.value) else headers = headers + KeyValue(chosen.key, chosen.value)
                RequestAuth()
            }
        }
        return RequestSpec(
            name = name,
            method = method.trim().uppercase().ifEmpty { "GET" },
            url = withPathParams(base, warnings),
            params = params,
            auth = auth,
            headers = headers,
            body = body,
        )
    }

    /** `:id` in the URL becomes the path param's value; Sendero has no path params of its own. */
    private fun withPathParams(base: String, warnings: ImportWarnings): String {
        var result = base
        for (param in pathParams.filter { it.key.isNotEmpty() }) {
            val pattern = Regex(":" + Regex.escape(param.key) + "(?=/|$|#)")
            if (!pattern.containsMatchIn(result)) continue
            if (param.value.isEmpty()) {
                warnings.count("Path params without a value were left as :name in the URL", name)
            } else {
                result = pattern.replace(result, Regex.escapeReplacement(param.value))
            }
        }
        return result
    }
}

/** Headers and auth a folder passes to its requests. */
internal data class InheritedParts(val headers: List<KeyValue> = emptyList(), val auth: ImportedAuth? = null) {

    fun child(headers: List<KeyValue>, auth: ImportedAuth?): InheritedParts =
        InheritedParts(merge(this.headers, headers), if (auth == null || auth == ImportedAuth.Inherit) this.auth else auth)

    fun headersFor(own: List<KeyValue>): List<KeyValue> = merge(headers, own)

    private fun merge(parent: List<KeyValue>, own: List<KeyValue>): List<KeyValue> {
        val ownNames = own.map { it.key.lowercase() }.toSet()
        return parent.filter { it.key.lowercase() !in ownNames } + own
    }
}

internal fun bearer(token: String) = ImportedAuth.Set(RequestAuth(AuthType.BEARER, token = token))

internal fun basic(username: String, password: String) = ImportedAuth.Set(RequestAuth(AuthType.BASIC, username = username, password = password))

/**
 * A file path of the imported collection as Sendero saves it: relative paths start at [base] (where
 * the original collection is), and become absolute, since the requests are written somewhere else.
 * Paths with variables are kept as they are.
 */
internal fun importedPath(path: String, base: Path?): String {
    val text = path.trim()
    if (text.isEmpty() || base == null || "{{" in text) return text
    return try {
        val file = Path.of(text)
        (if (file.isAbsolute) file else base.resolve(file)).normalize().toString().replace('\\', '/')
    } catch (_: InvalidPathException) {
        text
    }
}
