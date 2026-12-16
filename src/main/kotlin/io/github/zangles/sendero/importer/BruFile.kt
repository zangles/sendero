package io.github.zangles.sendero.importer

import io.github.zangles.sendero.model.KeyValue

/**
 * A file in Bruno's classic `.bru` language: named blocks such as `meta { … }`, `headers { … }`,
 * `body:json { … }` or `vars:secret [ … ]`. Dictionary blocks hold `key: value` lines (`~` marks
 * a disabled one, `'''` opens a multi-line value); text blocks (bodies, scripts, docs) hold raw text
 * indented by two spaces; list blocks hold comma-separated names.
 */
internal class BruFile private constructor(private val blocks: Map<String, Block>) {

    private sealed interface Block
    private class Dict(val entries: List<KeyValue>) : Block
    private class Text(val text: String) : Block
    private class Items(val items: List<String>) : Block

    val names: Set<String> get() = blocks.keys

    fun has(name: String) = name in blocks

    fun dict(name: String): List<KeyValue> = (blocks[name] as? Dict)?.entries.orEmpty()

    fun value(block: String, key: String): String? = dict(block).firstOrNull { it.key == key }?.value

    fun text(name: String): String? = (blocks[name] as? Text)?.text

    fun items(name: String): List<String> = (blocks[name] as? Items)?.items.orEmpty()

    companion object {
        private val BLOCK_START = Regex("""^([A-Za-z][\w:\-]*)\s*([{\[])\s*$""")
        private val NOT_TEXT_BODIES = setOf("body:form-urlencoded", "body:multipart-form", "body:file")

        private fun isText(name: String) =
            name == "docs" || name == "tests" || name.startsWith("script:") || (name.startsWith("body:") && name !in NOT_TEXT_BODIES)

        fun parse(text: String): BruFile {
            val lines = text.replace("\r\n", "\n").split('\n')
            val blocks = linkedMapOf<String, Block>()
            var i = 0
            while (i < lines.size) {
                val match = BLOCK_START.matchEntire(lines[i].trimEnd())
                i++
                if (match == null) continue
                val (name, open) = match.destructured
                val close = if (open == "{") "}" else "]"
                val body = mutableListOf<String>()
                // The block ends at its closing bracket alone at the start of a line; content is indented.
                while (i < lines.size && lines[i].trimEnd() != close) body += lines[i++]
                i++
                blocks[name] = when {
                    open == "[" -> Items(body.joinToString("\n").split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() })
                    isText(name) -> Text(body.joinToString("\n") { it.removePrefix("  ") }.trimEnd())
                    else -> Dict(dictionary(body))
                }
            }
            return BruFile(blocks)
        }

        private fun dictionary(body: List<String>): List<KeyValue> {
            val entries = mutableListOf<KeyValue>()
            var j = 0
            while (j < body.size) {
                val raw = body[j++].trim()
                if (raw.isEmpty()) continue
                val enabled = !raw.startsWith("~")
                val entry = raw.removePrefix("~")
                val colon = entry.indexOf(':')
                if (colon < 0) continue
                val key = entry.substring(0, colon).trim().removeSurrounding("\"")
                var value = entry.substring(colon + 1).trim()
                if (value == "'''") {
                    val multi = mutableListOf<String>()
                    while (j < body.size && body[j].trim() != "'''") multi += body[j++]
                    j++
                    value = multi.joinToString("\n").trimIndent()
                }
                entries += KeyValue(key, value, enabled)
            }
            return entries
        }
    }
}
