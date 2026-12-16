package io.github.zangles.sendero.storage

import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.storage.RequestYaml.string

/**
 * Reads and writes a folder's `environments.yaml`:
 *
 * ```yaml
 * environments:
 *   - name: local
 *     variables:
 *       - key: baseUrl
 *         value: https://facturacion-gateway.test
 *       - key: apiToken
 *         secret: true
 * ```
 *
 * Same rules as request files: every value is text, empty sections are left out. Secret variables
 * are written without their value, which [EnvironmentStore] keeps in the IDE's password store.
 */
object EnvironmentYaml {

    const val FILE_NAME = "environments.yaml"

    @Throws(InvalidRequestFileException::class)
    fun read(text: String): List<Environment> {
        val map = RequestYaml.parseMapping(text)
        return (map["environments"] as? List<*>).orEmpty().mapNotNull { item ->
            val env = item as? Map<*, *> ?: return@mapNotNull null
            val name = env.string("name").trim()
            if (name.isEmpty()) null else Environment(name, variables(env["variables"]))
        }.distinctBy { it.name }
    }

    fun write(environments: List<Environment>): String {
        val doc = linkedMapOf<String, Any>(
            "environments" to environments.map { env ->
                buildMap<String, Any> {
                    put("name", env.name)
                    if (env.variables.isNotEmpty()) put("variables", env.variables.map(::variableMap))
                }
            },
        )
        return RequestYaml.yaml().dump(doc)
    }

    private fun variables(value: Any?): List<KeyValue> = (value as? List<*>).orEmpty().mapNotNull { item ->
        val row = item as? Map<*, *> ?: return@mapNotNull null
        val secret = row.string("secret").trim().equals("true", ignoreCase = true)
        KeyValue(
            key = row.string("key"),
            // A value written by hand next to secret: true is ignored: the password store has the real one.
            value = if (secret) "" else row.string("value"),
            enabled = !row.string("enabled").trim().equals("false", ignoreCase = true),
            secret = secret,
        )
    }

    private fun variableMap(kv: KeyValue): Map<String, String> = buildMap {
        put("key", kv.key)
        if (kv.secret) put("secret", "true") else put("value", RequestYaml.normalizeLineBreaks(kv.value))
        if (!kv.enabled) put("enabled", "false")
    }
}
