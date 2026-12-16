package io.github.zangles.sendero.storage

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads `.env` files as Laravel does (vlucas/phpdotenv): `KEY=value`, `export KEY=value`, `#`
 * comments, single quotes (literal), double quotes (escapes, `${VAR}`, several lines) and unquoted
 * values (trimmed, `#` after a space starts a comment, `${VAR}`). Pure Kotlin, no IDE dependencies.
 *
 * Its variables are used as `{{env.NAME}}`, and as `{{process.env.NAME}}` for collections from Bruno.
 */
object DotEnv {

    const val PREFIX = "env."
    const val BRUNO_PREFIX = "process.env."

    private val KEY = Regex("""[A-Za-z_][A-Za-z0-9_.]*""")
    private val REFERENCE = Regex("""\$\{([A-Za-z_][A-Za-z0-9_.]*)}""")

    /** True for names that belong to `.env` files, which environments may not use. */
    fun isReserved(name: String) = name.trim().let { it.startsWith(PREFIX) || it.startsWith(BRUNO_PREFIX) }

    /** The variables as Sendero names them: `env.NAME` and `process.env.NAME`. */
    fun prefixed(variables: Map<String, String>): Map<String, String> =
        variables.flatMap { (name, value) -> listOf(PREFIX + name to value, BRUNO_PREFIX + name to value) }.toMap()

    /** The `.env` name of a Sendero variable (`env.APP_URL` -> `APP_URL`), or null if it is not one. */
    fun keyOf(variable: String): String? = when {
        variable.startsWith(BRUNO_PREFIX) -> variable.removePrefix(BRUNO_PREFIX)
        variable.startsWith(PREFIX) -> variable.removePrefix(PREFIX)
        else -> null
    }

    /** Names that usually hold credentials: their values are masked in the history. */
    fun looksSensitive(key: String) = Regex("(?i)(KEY|SECRET|TOKEN|PASSWORD|PASS|PWD|CREDENTIAL|AUTH)").containsMatchIn(key)

    fun parse(text: String): Map<String, String> {
        val s = text.replace("\r\n", "\n").replace('\r', '\n')
        val result = linkedMapOf<String, String>()
        var i = 0

        fun skipLine() {
            while (i < s.length && s[i] != '\n') i++
            if (i < s.length) i++
        }
        fun skipBlanks() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
        }

        while (i < s.length) {
            skipBlanks()
            if (i >= s.length) break
            if (s[i] == '\n' || s[i] == '#') {
                skipLine()
                continue
            }
            if (s.startsWith("export ", i) || s.startsWith("export\t", i)) {
                i += "export".length
                skipBlanks()
            }
            val key = KEY.matchAt(s, i)?.value
            if (key == null) {
                skipLine()
                continue
            }
            i += key.length
            skipBlanks()
            if (i >= s.length || s[i] != '=') {
                skipLine()
                continue
            }
            i++
            skipBlanks()
            val value = when {
                i < s.length && s[i] == '"' -> {
                    val out = StringBuilder()
                    i++
                    while (i < s.length && s[i] != '"') {
                        if (s[i] == '\\' && i + 1 < s.length) {
                            i++
                            out.append(
                                when (s[i]) {
                                    'n' -> '\n'
                                    'r' -> '\r'
                                    't' -> '\t'
                                    '"', '\\', '$' -> s[i]
                                    else -> "\\${s[i]}"
                                },
                            )
                        } else if (s[i] == '$' && s.startsWith("\${", i)) {
                            val match = REFERENCE.matchAt(s, i)
                            if (match != null) {
                                out.append(result[match.groupValues[1]].orEmpty())
                                i += match.value.length
                                continue
                            }
                            out.append('$')
                        } else {
                            out.append(s[i])
                        }
                        i++
                    }
                    i++ // the closing quote
                    out.toString()
                }
                i < s.length && s[i] == '\'' -> {
                    val end = s.indexOf('\'', i + 1).let { if (it < 0) s.length else it }
                    s.substring(i + 1, end).also { i = end + 1 }
                }
                else -> {
                    val end = s.indexOf('\n', i).let { if (it < 0) s.length else it }
                    var raw = s.substring(i, end)
                    i = end
                    val comment = Regex("""\s#""").find(raw)
                    if (comment != null) raw = raw.substring(0, comment.range.first)
                    if (raw.startsWith("#")) raw = ""
                    interpolate(raw.trim(), result)
                }
            }
            result[key] = value
            skipLine()
        }
        return result
    }

    private fun interpolate(text: String, defined: Map<String, String>) =
        REFERENCE.replace(text) { defined[it.groupValues[1]].orEmpty() }
}

/** What reading a linked `.env` gave. */
sealed interface DotEnvResult {
    data class Found(val variables: Map<String, String>) : DotEnvResult
    data object Missing : DotEnvResult
    data class Unreadable(val message: String) : DotEnvResult

    fun variables(): Map<String, String> = (this as? Found)?.variables.orEmpty()
}

/** Reads `.env` files again only when they change: variables are looked up on every keystroke. */
class DotEnvCache {

    private class Entry(val modified: FileTime, val size: Long, val result: DotEnvResult)

    private val entries = ConcurrentHashMap<Path, Entry>()

    fun read(path: Path): DotEnvResult {
        return try {
            if (!Files.isRegularFile(path)) return DotEnvResult.Missing.also { entries.remove(path) }
            val modified = Files.getLastModifiedTime(path)
            val size = Files.size(path)
            entries[path]?.takeIf { it.modified == modified && it.size == size }?.let { return it.result }
            val result = DotEnvResult.Found(DotEnv.parse(Files.readString(path)))
            entries[path] = Entry(modified, size, result)
            result
        } catch (e: IOException) {
            DotEnvResult.Unreadable(e.message ?: e.toString())
        } catch (e: RuntimeException) {
            DotEnvResult.Unreadable(e.message ?: e.toString())
        }
    }
}
