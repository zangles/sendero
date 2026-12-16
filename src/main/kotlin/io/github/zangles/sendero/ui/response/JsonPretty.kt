package io.github.zangles.sendero.ui.response

/**
 * Re-indents JSON text. It only moves whitespace around the structural characters outside strings,
 * so it never changes values (numbers keep their exact digits) and survives slightly broken input.
 */
object JsonPretty {

    /** The indented text, or null if [text] does not look like a JSON object or array. */
    fun format(text: String, indent: String = "  "): String? {
        val json = text.trim()
        if (json.isEmpty() || (json[0] != '{' && json[0] != '[')) return null

        val out = StringBuilder(json.length + json.length / 4)
        var level = 0
        var inString = false
        var escaped = false
        fun newLine() {
            out.append('\n')
            repeat(level) { out.append(indent) }
        }

        var i = 0
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                out.append(c)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                i++
                continue
            }
            when (c) {
                '"' -> {
                    inString = true
                    out.append(c)
                }
                '{', '[' -> {
                    val next = nextNonSpace(json, i + 1)
                    val closing = if (c == '{') '}' else ']'
                    if (next < json.length && json[next] == closing) {
                        out.append(c).append(closing) // {} and [] stay on one line
                        i = next
                    } else {
                        out.append(c)
                        level++
                        newLine()
                    }
                }
                '}', ']' -> {
                    level = maxOf(0, level - 1)
                    newLine()
                    out.append(c)
                }
                ',' -> {
                    out.append(c)
                    newLine()
                }
                ':' -> out.append(": ")
                ' ', '\t', '\n', '\r' -> {}
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private fun nextNonSpace(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }
}
