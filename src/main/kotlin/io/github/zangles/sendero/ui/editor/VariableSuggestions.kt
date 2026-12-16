package io.github.zangles.sendero.ui.editor

import io.github.zangles.sendero.http.Variables
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.storage.DotEnv

/** A variable offered while typing `{{`: its name and a hint (its value, or why it has none). */
data class VariableSuggestion(val name: String, val hint: String)

/** Variable completion and checks, shared by the text fields and the body editor. Pure Kotlin. */
object VariableSuggestions {

    /** `{{` and the start of a name right before the caret. */
    private val CONTEXT = Regex("""\{\{\s*([\w.$-]*)$""")
    private const val MAX_HINT = 40

    /** The part of a name typed after `{{` before the caret, or null when the caret is not in one. */
    fun partial(textBeforeCaret: String): String? = CONTEXT.find(textBeforeCaret)?.groupValues?.get(1)

    /** Names starting with [partial] first, then names containing it; all of them for an empty [partial]. */
    fun filter(all: List<VariableSuggestion>, partial: String): List<VariableSuggestion> {
        if (partial.isEmpty()) return all
        val starts = all.filter { it.name.startsWith(partial, ignoreCase = true) }
        val contains = all.filter { it !in starts && it.name.contains(partial, ignoreCase = true) }
        return starts + contains
    }

    /** What to insert for [name]: the name and the closing `}}`, unless the text after the caret already has it. */
    fun insertion(name: String, textAfterCaret: String): String =
        if (textAfterCaret.trimStart().startsWith("}}")) name else "$name}}"

    /**
     * The folder's variables (from every environment, so they show before one is chosen), with the
     * active environment's value as hint, then the `env.` ones of its `.env` file [dotEnv], then the dynamic ones.
     */
    fun of(environments: List<Environment>, active: String?, dotEnv: Map<String, String> = emptyMap()): List<VariableSuggestion> {
        val activeEnvironment = environments.firstOrNull { it.name == active }
        val activeValues = activeEnvironment?.values()
        val activeSecrets = activeEnvironment?.secretNames().orEmpty()
        val names = environments.flatMap { env -> env.variables.filter { it.key.isNotBlank() && !DotEnv.isReserved(it.key) }.map { it.key } }.distinct()
        val variables = names.map { name ->
            val hint = when {
                activeValues == null -> "no environment chosen"
                name in activeSecrets -> if (name in activeValues) "secret" else "secret, no value on this machine"
                name !in activeValues -> "not in $active"
                else -> preview(activeValues.getValue(name))
            }
            VariableSuggestion(name, hint)
        }
        // Values from .env files are not shown: they are often credentials.
        val fromFile = dotEnv.keys.map { VariableSuggestion(DotEnv.PREFIX + it, "from .env") }
        return variables + fromFile + Variables.DYNAMIC.map { (name, description) -> VariableSuggestion(name, description) }
    }

    /** Names used in the request that [defined] lacks (dynamic variables are always defined). */
    fun undefined(spec: RequestSpec, defined: Set<String>): List<String> =
        Variables.namesIn(spec).filter { !it.startsWith("$") && it !in defined }

    private fun preview(value: String): String {
        val oneLine = value.replace(Regex("\\s+"), " ")
        return if (oneLine.length > MAX_HINT) oneLine.take(MAX_HINT - 1) + "…" else oneLine.ifEmpty { "empty" }
    }
}
