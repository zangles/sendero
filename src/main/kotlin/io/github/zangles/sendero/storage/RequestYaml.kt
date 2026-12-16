package io.github.zangles.sendero.storage

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.Tag
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver

/**
 * Reads and writes request files (`*.request.yaml`). Pure Kotlin, no IDE dependencies.
 *
 * Every plain scalar is read as a string: no YAML 1.1 surprises such as `value: on` turning into
 * `true` or `value: 007` into `7`. Empty sections are left out when writing, and multi-line text
 * (bodies) is written as a literal block (`|`) so it stays readable in diffs.
 */
object RequestYaml {

    fun read(text: String, fallbackName: String): RequestSpec {
        val map = parseMapping(text)

        val bodyMap = map["body"] as? Map<*, *> ?: emptyMap<Any, Any>()
        val authMap = map["auth"] as? Map<*, *> ?: emptyMap<Any, Any>()
        val settingsMap = map["settings"] as? Map<*, *> ?: emptyMap<Any, Any>()
        return RequestSpec(
            name = map.string("name").ifBlank { fallbackName },
            method = map.string("method").trim().uppercase().ifEmpty { "GET" },
            url = map.string("url"),
            params = map.keyValues("params"),
            auth = RequestAuth(
                type = AuthType.fromId(authMap.string("type")),
                token = authMap.string("token"),
                username = authMap.string("username"),
                password = authMap.string("password"),
            ),
            headers = map.keyValues("headers"),
            body = RequestBody(
                type = BodyType.fromId(bodyMap.string("type")),
                content = bodyMap.string("content"),
                form = bodyMap.keyValues("form"),
                multipart = bodyMap.keyValues("multipart"),
                file = bodyMap.string("file"),
            ),
            docs = map.string("docs"),
            timeoutSeconds = settingsMap.string("timeout_seconds").trim().toIntOrNull()?.coerceAtLeast(0),
        )
    }

    fun write(spec: RequestSpec): String {
        val doc = linkedMapOf<String, Any>(
            "name" to spec.name,
            "method" to spec.method,
            "url" to spec.url,
        )
        if (spec.params.isNotEmpty()) doc["params"] = spec.params.map(::keyValueMap)

        // Like the body, every field is kept, so switching the type back does not lose what was typed.
        val auth = spec.auth
        if (auth != RequestAuth()) {
            doc["auth"] = buildMap<String, Any> {
                put("type", auth.type.id)
                if (auth.token.isNotEmpty()) put("token", auth.token)
                if (auth.username.isNotEmpty()) put("username", auth.username)
                if (auth.password.isNotEmpty()) put("password", auth.password)
            }
        }
        if (spec.headers.isNotEmpty()) doc["headers"] = spec.headers.map(::keyValueMap)

        val body = spec.body
        if (body != RequestBody()) {
            val bodyDoc = linkedMapOf<String, Any>("type" to body.type.id)
            if (body.content.isNotEmpty()) bodyDoc["content"] = normalizeLineBreaks(body.content)
            if (body.form.isNotEmpty()) bodyDoc["form"] = body.form.map(::keyValueMap)
            if (body.multipart.isNotEmpty()) bodyDoc["multipart"] = body.multipart.map(::keyValueMap)
            if (body.file.isNotEmpty()) bodyDoc["file"] = body.file
            doc["body"] = bodyDoc
        }
        spec.timeoutSeconds?.let { doc["settings"] = mapOf("timeout_seconds" to it.toString()) }
        if (spec.docs.isNotEmpty()) doc["docs"] = normalizeLineBreaks(spec.docs)
        return yaml().dump(doc)
    }

    /** The top-level mapping of a YAML document (empty for an empty document). */
    @Throws(InvalidRequestFileException::class)
    internal fun parseMapping(text: String): Map<*, *> {
        val root = try {
            yaml().load<Any?>(text)
        } catch (e: Exception) {
            throw InvalidRequestFileException(e.message ?: e.toString(), e)
        }
        return root as? Map<*, *> ?: if (root == null) emptyMap<Any, Any>() else
            throw InvalidRequestFileException("Expected a mapping at the top level")
    }

    internal fun keyValueMap(kv: KeyValue): Map<String, String> = buildMap {
        put("key", kv.key)
        put("value", normalizeLineBreaks(kv.value))
        // Written as a string; the reader treats every scalar as text anyway.
        if (!kv.enabled) put("enabled", "false")
        // Multipart fields: the value is a file path.
        if (kv.file) put("type", "file")
    }

    internal fun Map<*, *>.string(key: String): String = when (val v = this[key]) {
        null -> ""
        is Map<*, *>, is List<*> -> ""
        else -> v.toString()
    }

    internal fun Map<*, *>.keyValues(key: String): List<KeyValue> =
        (this[key] as? List<*>).orEmpty().mapNotNull { item ->
            val row = item as? Map<*, *> ?: return@mapNotNull null
            KeyValue(
                key = row.string("key"),
                value = row.string("value"),
                enabled = !row.string("enabled").trim().equals("false", ignoreCase = true),
                file = row.string("type").trim().equals("file", ignoreCase = true),
            )
        }

    internal fun normalizeLineBreaks(s: String): String = s.replace("\r\n", "\n").replace('\r', '\n')

    // SnakeYAML instances are not thread-safe: build one per call (cheap compared to file I/O).
    internal fun yaml(): Yaml {
        val dumper = DumperOptions().apply {
            defaultFlowStyle = DumperOptions.FlowStyle.BLOCK
            indent = 2
            indicatorIndent = 2
            indentWithIndicator = true
            width = 4096
            splitLines = false
            lineBreak = DumperOptions.LineBreak.UNIX
        }
        val loader = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            maxAliasesForCollections = 10
        }
        return Yaml(SafeConstructor(loader), LiteralBlockRepresenter(dumper), dumper, loader, StringsOnlyResolver())
    }

    /** No implicit typing: `true`, `1`, `~` and the like all stay strings. */
    private class StringsOnlyResolver : Resolver() {
        override fun addImplicitResolvers() {}
    }

    /** Multi-line strings as literal blocks; SnakeYAML falls back to quoting when a block is not possible. */
    private class LiteralBlockRepresenter(options: DumperOptions) : Representer(options) {
        override fun representScalar(tag: Tag, value: String, style: DumperOptions.ScalarStyle?): Node =
            super.representScalar(tag, value, if ('\n' in value) DumperOptions.ScalarStyle.LITERAL else style)
    }
}

class InvalidRequestFileException(message: String, cause: Throwable? = null) : Exception(message, cause)
