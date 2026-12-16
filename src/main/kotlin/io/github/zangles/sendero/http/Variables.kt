package io.github.zangles.sendero.http

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestSpec
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/**
 * Replaces `{{name}}` with environment values. Values may use other variables (resolved up to a few
 * levels deep). Built-in dynamic variables, as in Postman and Bruno: `{{$uuid}}`, `{{$timestamp}}`
 * (seconds), `{{$isoTimestamp}}` and `{{$randomInt}}` (0–1000). Unknown names are left as they are,
 * so the request builder can report them.
 */
object Variables {

    val PATTERN = Regex("""\{\{\s*([^{}]+?)\s*}}""")
    private const val MAX_DEPTH = 5

    /** The built-in dynamic variables and what they give. */
    val DYNAMIC = listOf(
        "\$uuid" to "random UUID",
        "\$timestamp" to "Unix time in seconds",
        "\$isoTimestamp" to "current time, ISO 8601",
        "\$randomInt" to "random number 0–1000",
    )

    /** Every variable name in what the request sends: URL, enabled params and headers, the auth and body in use. */
    fun namesIn(spec: RequestSpec): List<String> {
        val rows = spec.params + spec.headers + when (spec.body.type) {
            BodyType.FORM_URLENCODED -> spec.body.form
            BodyType.MULTIPART -> spec.body.multipart
            else -> emptyList()
        }
        val texts = buildList {
            add(spec.url)
            rows.filter { it.enabled }.forEach { add(it.key); add(it.value) }
            if (spec.body.type in setOf(BodyType.JSON, BodyType.XML, BodyType.TEXT)) add(spec.body.content)
            if (spec.body.type == BodyType.FILE) add(spec.body.file)
            when (spec.auth.type) {
                AuthType.BEARER -> add(spec.auth.token)
                AuthType.BASIC -> addAll(listOf(spec.auth.username, spec.auth.password))
                AuthType.NONE -> Unit
            }
        }
        return texts.flatMap(::names).distinct()
    }

    fun resolve(spec: RequestSpec, values: Map<String, String>): RequestSpec {
        // One value per dynamic variable for the whole request: the same {{$uuid}} in the URL and the body match.
        val dynamic = mapOf(
            "\$uuid" to UUID.randomUUID().toString(),
            "\$timestamp" to (System.currentTimeMillis() / 1000).toString(),
            "\$isoTimestamp" to Instant.now().toString(),
            "\$randomInt" to Random.nextInt(0, 1001).toString(),
        )
        val all = dynamic + values
        fun r(text: String) = resolve(text, all)
        fun r(rows: List<KeyValue>) = rows.map { it.copy(key = r(it.key), value = r(it.value)) }
        return spec.copy(
            url = r(spec.url),
            params = r(spec.params),
            headers = r(spec.headers),
            auth = spec.auth.copy(token = r(spec.auth.token), username = r(spec.auth.username), password = r(spec.auth.password)),
            body = spec.body.copy(
                content = r(spec.body.content),
                form = r(spec.body.form),
                multipart = r(spec.body.multipart),
                file = r(spec.body.file),
            ),
        )
    }

    fun resolve(text: String, values: Map<String, String>): String {
        var current = text
        repeat(MAX_DEPTH) {
            val next = PATTERN.replace(current) { match -> values[match.groupValues[1]] ?: match.value }
            if (next == current) return next
            current = next
        }
        return current
    }

    /**
     * [text] with the values of [secrets] (name -> value) put back as `{{name}}`, as typed and
     * URL-encoded: for what is kept after sending (the history), never the secret itself.
     */
    fun mask(text: String, secrets: Map<String, String>): String {
        var masked = text
        // Longest first, so a value inside another one does not break it.
        for ((name, value) in secrets.filterValues { it.length >= 3 }.entries.sortedByDescending { it.value.length }) {
            val forms = listOf(value, UrlEncoding.queryComponent(value), java.net.URLEncoder.encode(value, Charsets.UTF_8)).distinct()
            for (form in forms) masked = masked.replace(form, "{{$name}}")
        }
        return masked
    }

    /** Variable names used in [text], in order of appearance. */
    fun names(text: String): List<String> = PATTERN.findAll(text).map { it.groupValues[1] }.distinct().toList()
}
