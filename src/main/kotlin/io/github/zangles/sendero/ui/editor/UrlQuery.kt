package io.github.zangles.sendero.ui.editor

import io.github.zangles.sendero.model.KeyValue

/**
 * Keeps the URL bar and the Params table in step, as Postman does: the bar shows the base URL plus
 * the enabled params; typing a query in the bar updates the table, and editing the table rewrites
 * the query in the bar. Values are shown as typed (no percent-encoding: that happens when sending).
 */
object UrlQuery {

    /** Splits the URL bar text into the base URL and the params typed after `?`. */
    fun split(text: String): Pair<String, List<KeyValue>> {
        val q = text.indexOf('?')
        if (q < 0) return text to emptyList()
        val params = text.substring(q + 1)
            .split('&')
            .filter { it.isNotEmpty() }
            .map { part ->
                val eq = part.indexOf('=')
                if (eq < 0) KeyValue(part, "") else KeyValue(part.substring(0, eq), part.substring(eq + 1))
            }
        return text.substring(0, q) to params
    }

    /** The URL bar text for a base URL and its params: only enabled rows with a key or a value. */
    fun compose(base: String, params: List<KeyValue>): String {
        val query = params
            .filter { it.enabled && (it.key.isNotEmpty() || it.value.isNotEmpty()) }
            .joinToString("&") { if (it.value.isEmpty()) it.key else "${it.key}=${it.value}" }
        return if (query.isEmpty()) base else "$base?$query"
    }

    /**
     * The table rows after the query in the bar changed to [typed]. Enabled rows that are shown in the
     * bar are replaced in order; disabled rows (not shown in the bar) and blank rows stay where they are.
     */
    fun merge(existing: List<KeyValue>, typed: List<KeyValue>): List<KeyValue> {
        val pending = typed.iterator()
        val result = mutableListOf<KeyValue>()
        for (row in existing) {
            val shownInBar = row.enabled && (row.key.isNotEmpty() || row.value.isNotEmpty())
            when {
                !shownInBar -> result += row
                pending.hasNext() -> result += pending.next()
                // An enabled row whose text was removed from the bar: drop it.
            }
        }
        pending.forEachRemaining { result += it }
        return result
    }
}
