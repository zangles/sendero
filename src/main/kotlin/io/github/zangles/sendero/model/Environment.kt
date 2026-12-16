package io.github.zangles.sendero.model

/**
 * A named set of variables (`local`, `prod`…) used as `{{name}}` in requests. [dotEnvFile] is a
 * `.env` file whose variables are used as `{{env.NAME}}`: an absolute path on this machine, kept in
 * the IDE settings and never in `environments.yaml`.
 */
data class Environment(
    val name: String,
    val variables: List<KeyValue> = emptyList(),
    val dotEnvFile: String? = null,
) {
    /**
     * Enabled variables with a name; for repeated names the last one wins. A secret without a value
     * (not set on this machine yet) is left out, so it is reported as undefined instead of sent empty.
     */
    fun values(): Map<String, String> =
        variables.filter { it.enabled && it.key.isNotBlank() && !(it.secret && it.value.isEmpty()) }.associate { it.key.trim() to it.value }

    /** Names of the secret variables. */
    fun secretNames(): Set<String> = variables.filter { it.secret && it.key.isNotBlank() }.map { it.key.trim() }.toSet()
}
