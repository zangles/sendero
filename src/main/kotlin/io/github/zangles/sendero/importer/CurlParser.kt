package io.github.zangles.sendero.importer

import io.github.zangles.sendero.http.HttpRequestFactory
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.ui.editor.UrlQuery
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

class CurlParseException(message: String) : Exception(message)

/** A request read from a curl command, and what of the command could not be brought over. */
data class CurlImport(val spec: RequestSpec, val warnings: List<String>)

/**
 * Turns a curl command into a request. Reads the bash form (`\` line breaks, `'…'`, `"…"`, `$'…'`)
 * and the Windows cmd form that browsers copy (`^` line breaks and escapes).
 */
object CurlParser {

    private val CURL_START = Regex("""^\s*curl(\.exe)?(\s|$)""", RegexOption.IGNORE_CASE)

    fun looksLikeCurl(text: String): Boolean = CURL_START.containsMatchIn(text)

    @Throws(CurlParseException::class)
    fun parse(text: String): CurlImport = Parser(tokenize(text)).parse()

    // ---- tokens

    /** Splits the command line into its arguments, undoing the shell's quoting. */
    internal fun tokenize(text: String): List<String> =
        if (Regex("""\^\r?\n""").containsMatchIn(text) || text.contains("^\"")) cmdTokens(text) else bashTokens(text)

    private fun bashTokens(text: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inToken = false
        var i = 0
        fun end() {
            if (inToken) tokens += current.toString()
            current.setLength(0)
            inToken = false
        }
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> end()
                // A pipe or a second command: what follows is not part of the request.
                (c == '|' || c == ';' || c == '>') -> {
                    end()
                    break
                }
                c == '\\' -> {
                    val next = text.getOrNull(i + 1)
                    when (next) {
                        null -> Unit
                        '\n' -> i++ // line continuation
                        '\r' -> i += if (text.getOrNull(i + 2) == '\n') 2 else 1
                        else -> {
                            current.append(next)
                            inToken = true
                            i++
                        }
                    }
                }
                c == '\'' -> {
                    val close = text.indexOf('\'', i + 1).let { if (it < 0) text.length else it }
                    current.append(text, i + 1, close)
                    inToken = true
                    i = close
                }
                c == '$' && text.getOrNull(i + 1) == '\'' -> {
                    i = ansiC(text, i + 2, current)
                    inToken = true
                }
                c == '"' -> {
                    i++
                    while (i < text.length && text[i] != '"') {
                        val ch = text[i]
                        if (ch == '\\' && i + 1 < text.length && text[i + 1] in "\"\\$`\n") {
                            if (text[i + 1] != '\n') current.append(text[i + 1])
                            i += 2
                            continue
                        }
                        current.append(ch)
                        i++
                    }
                    inToken = true
                }
                else -> {
                    current.append(c)
                    inToken = true
                }
            }
            i++
        }
        end()
        return tokens
    }

    /** Reads a `$'…'` string from [start] (after the opening quote); returns the index of the closing quote. */
    private fun ansiC(text: String, start: Int, out: StringBuilder): Int {
        var i = start
        while (i < text.length && text[i] != '\'') {
            val c = text[i]
            if (c != '\\' || i + 1 >= text.length) {
                out.append(c)
                i++
                continue
            }
            val e = text[i + 1]
            i += 2
            when (e) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'e', 'E' -> out.append('\u001b')
                'a' -> out.append('\u0007')
                'b' -> out.append('\b')
                'f' -> out.append('\u000c')
                'v' -> out.append('\u000b')
                '\\', '\'', '"', '?' -> out.append(e)
                'x', 'u', 'U' -> {
                    val max = when (e) { 'x' -> 2; 'u' -> 4; else -> 8 }
                    var end = i
                    while (end < text.length && end - i < max && text[end].isHexDigit()) end++
                    if (end == i) {
                        out.append('\\').append(e)
                    } else {
                        out.appendCodePoint(text.substring(i, end).toInt(16))
                        i = end
                    }
                }
                else -> out.append('\\').append(e)
            }
        }
        return i
    }

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /**
     * The cmd form: `^` escapes the next character and `^` at the end of a line joins it with the
     * next one; then arguments follow the Windows rules (quotes group, `\"` is a literal quote).
     */
    private fun cmdTokens(text: String): List<String> {
        val unescaped = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '^' && i + 1 < text.length) {
                when (text[i + 1]) {
                    '\n' -> i += 2
                    '\r' -> i += if (text.getOrNull(i + 2) == '\n') 3 else 2
                    else -> {
                        unescaped.append(text[i + 1])
                        i += 2
                    }
                }
                continue
            }
            unescaped.append(c)
            i++
        }
        return windowsArguments(unescaped.toString())
    }

    private fun windowsArguments(text: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inToken = false
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' -> {
                    var slashes = 0
                    while (i < text.length && text[i] == '\\') {
                        slashes++
                        i++
                    }
                    if (i < text.length && text[i] == '"') {
                        repeat(slashes / 2) { current.append('\\') }
                        if (slashes % 2 == 1) {
                            current.append('"')
                            i++
                        }
                    } else {
                        repeat(slashes) { current.append('\\') }
                    }
                    inToken = true
                    continue
                }
                c == '"' -> {
                    quoted = !quoted
                    inToken = true
                }
                c.isWhitespace() && !quoted -> {
                    if (inToken) tokens += current.toString()
                    current.setLength(0)
                    inToken = false
                }
                else -> {
                    current.append(c)
                    inToken = true
                }
            }
            i++
        }
        if (inToken) tokens += current.toString()
        return tokens
    }

    // ---- options

    private val IGNORED_FLAGS = setOf(
        "--compressed", "-L", "--location", "--location-trusted", "-s", "--silent", "-S", "--show-error",
        "-v", "--verbose", "-i", "--include", "-f", "--fail", "--fail-with-body", "-g", "--globoff",
        "-N", "--no-buffer", "--path-as-is", "-#", "--progress-bar", "--http1.0", "--http1.1", "--http2",
        "--http2-prior-knowledge", "--http3", "-4", "--ipv4", "-6", "--ipv6", "-O", "--remote-name",
        "-J", "--remote-header-name", "-n", "--netrc", "--no-keepalive", "--tcp-nodelay", "-q", "--disable",
        "--raw", "--tr-encoding", "-Z", "--parallel", "--no-progress-meter", "-0",
    )
    private val IGNORED_WITH_VALUE = setOf(
        "-o", "--output", "--connect-timeout", "--retry", "--retry-delay", "--retry-max-time",
        "-w", "--write-out", "-x", "--proxy", "-U", "--proxy-user", "--cacert", "--capath", "-E", "--cert",
        "--key", "--cert-type", "--key-type", "-c", "--cookie-jar", "--resolve", "--connect-to", "-r", "--range",
        "--limit-rate", "-Y", "--speed-limit", "-y", "--speed-time", "--interface", "--dns-servers",
        "--max-redirs", "--keepalive-time", "--expect100-timeout", "--ciphers", "--tls-max", "--max-filesize",
    )
    private val WITH_VALUE = IGNORED_WITH_VALUE + setOf(
        "-X", "--request", "-H", "--header", "-d", "--data", "--data-ascii", "--data-binary", "--data-raw",
        "--data-urlencode", "--json", "-F", "--form", "--form-string", "-u", "--user", "-A", "--user-agent",
        "-e", "--referer", "-b", "--cookie", "--url", "--oauth2-bearer", "-T", "--upload-file", "-K", "--config",
        "-m", "--max-time", "--unix-socket",
    )

    /** Headers a browser adds that rarely matter to the API: imported unchecked. */
    private fun isBrowserNoise(name: String) = name.lowercase().let { it.startsWith("sec-ch-") || it.startsWith("sec-fetch-") || it == "priority" }

    private class Parser(private val tokens: List<String>) {
        private var method: String? = null
        private var url: String? = null
        private val headers = mutableListOf<KeyValue>()
        private val data = mutableListOf<String>()
        private var json = false
        private var get = false
        private var head = false
        private var auth = RequestAuth()
        private var timeoutSeconds: Int? = null
        private val multipart = mutableListOf<KeyValue>()
        private var bodyFile: String? = null
        private var uploadFile = false
        private val warnings = linkedSetOf<String>()

        fun parse(): CurlImport {
            val command = tokens.firstOrNull()?.substringAfterLast('/')?.substringAfterLast('\\')?.lowercase()
            if (command != "curl" && command != "curl.exe") throw CurlParseException("This is not a curl command: it must start with curl")
            val args = ArrayDeque(tokens.drop(1))
            var positionalOnly = false
            while (args.isNotEmpty()) {
                val token = args.removeFirst()
                when {
                    positionalOnly || !token.startsWith("-") || token == "-" -> positional(token)
                    token == "--" -> positionalOnly = true
                    token.startsWith("--") -> option(token) { args.removeFirstOrNull() ?: missing(token) }
                    else -> shortOptions(token, args)
                }
            }
            return CurlImport(build(), warnings.toList())
        }

        /** `-sSL`, `-XPOST`, `-H value`: several flags in one token, the last one maybe with its value attached. */
        private fun shortOptions(token: String, args: ArrayDeque<String>) {
            var i = 1
            while (i < token.length) {
                val option = "-${token[i]}"
                if (option in WITH_VALUE) {
                    val attached = token.substring(i + 1)
                    option(option) { attached.ifEmpty { args.removeFirstOrNull() ?: missing(option) } }
                    return
                }
                option(option) { missing(option) }
                i++
            }
        }

        private fun missing(option: String): Nothing = throw CurlParseException("$option needs a value")

        /** Reads and drops the value of an option that is not imported. */
        private fun skip(value: () -> String) {
            @Suppress("UNUSED_VARIABLE") val ignored = value()
        }

        private fun positional(token: String) {
            if (url == null) url = token else warnings += "Ignored the extra argument $token"
        }

        private fun option(option: String, value: () -> String) {
            when (option) {
                "-X", "--request" -> method = value().trim().uppercase()
                "-H", "--header" -> header(value())
                "-d", "--data", "--data-ascii", "--data-binary" -> addData(value(), option)
                "--data-raw" -> data += value()
                "--data-urlencode" -> urlencoded(value())
                "--json" -> {
                    json = true
                    addData(value(), option)
                }
                "-F", "--form" -> formField(value(), literal = false)
                "--form-string" -> formField(value(), literal = true)
                "-G", "--get" -> get = true
                "-I", "--head" -> head = true
                "-u", "--user" -> {
                    val credentials = value()
                    val colon = credentials.indexOf(':')
                    auth = if (colon < 0) {
                        warnings += "-u has no password: curl would ask for it; the password is empty"
                        RequestAuth(AuthType.BASIC, username = credentials)
                    } else {
                        RequestAuth(AuthType.BASIC, username = credentials.substring(0, colon), password = credentials.substring(colon + 1))
                    }
                }
                "--oauth2-bearer" -> auth = RequestAuth(AuthType.BEARER, token = value())
                "-A", "--user-agent" -> headers += KeyValue("User-Agent", value())
                "-e", "--referer" -> headers += KeyValue("Referer", value().removeSuffix(";auto"))
                "-b", "--cookie" -> {
                    val cookie = value()
                    if ('=' in cookie) headers += KeyValue("Cookie", cookie) else warnings += "Cookie file $cookie was not read"
                }
                "-m", "--max-time" -> {
                    val seconds = value()
                    timeoutSeconds = seconds.toDoubleOrNull()?.takeIf { it >= 0 }?.let { kotlin.math.ceil(it).toInt() }
                    if (timeoutSeconds == null) warnings += "Ignored the invalid --max-time $seconds"
                }
                "--url" -> positional(value())
                "-T", "--upload-file" -> {
                    val file = value()
                    if (file == "-" || file == ".") warnings += "-T $file reads standard input: left out" else {
                        bodyFile = file
                        uploadFile = true
                    }
                }
                "-K", "--config" -> warnings += "Config file ${value()} (-K) was not read"
                "--unix-socket" -> warnings += "Unix socket ${value()} is not supported: left out"
                "-k", "--insecure" -> warnings += "-k was ignored: Sendero always checks certificates (with the IDE's trusted ones)"
                in IGNORED_FLAGS -> Unit
                in IGNORED_WITH_VALUE -> skip(value)
                else -> warnings += "Ignored the unknown option $option"
            }
        }

        private fun header(line: String) {
            val colon = line.indexOf(':')
            when {
                colon > 0 -> {
                    val value = line.substring(colon + 1).trim()
                    // "Name:" with nothing after it removes a header in curl: nothing to import.
                    if (value.isNotEmpty()) headers += KeyValue(line.substring(0, colon).trim(), value)
                }
                line.endsWith(";") && line.length > 1 -> headers += KeyValue(line.dropLast(1).trim(), "")
                else -> warnings += "Ignored the header \"$line\": it has no name: value"
            }
        }

        private fun addData(value: String, option: String) {
            if (value.startsWith("@") && option == "--data-binary" && value != "16244") {
                bodyFile = value.drop(1)
            } else if (value.startsWith("@")) {
                warnings += "The file ${value.drop(1)} ($option @file) was not read: paste its content in the body"
            } else {
                data += value
            }
        }

        /**
         * `-F name=value`, `-F name=@file;type=…` (a file; quotes allow `;` in the path) and
         * `-F name=<file` (the file's content as a text field: imported as a file). `--form-string`
         * takes the value as it is.
         */
        private fun formField(field: String, literal: Boolean) {
            val eq = field.indexOf('=')
            if (eq <= 0) {
                warnings += "Ignored the form field \"$field\": it has no name=value"
                return
            }
            val name = field.substring(0, eq)
            val value = field.substring(eq + 1)
            if (literal || (!value.startsWith("@") && !value.startsWith("<"))) {
                multipart += KeyValue(name, value)
                return
            }
            if (value.startsWith("<")) warnings += "-F $name=<file sends the file's content as a text field: imported as a file upload"
            val rest = value.drop(1)
            val path = if (rest.startsWith("\"")) {
                val out = StringBuilder()
                var i = 1
                while (i < rest.length && rest[i] != '"') {
                    if (rest[i] == '\\' && i + 1 < rest.length) i++
                    out.append(rest[i++])
                }
                out.toString()
            } else {
                rest.substringBefore(';')
            }
            if (path == "-") warnings += "-F $name=@- reads standard input: choose the file in the Body tab"
            multipart += KeyValue(name, if (path == "-") "" else path, file = true)
        }

        /** `--data-urlencode`: `name=value` encodes the value, `=value` and `value` encode it all. */
        private fun urlencoded(value: String) {
            val eq = value.indexOf('=')
            val at = value.indexOf('@')
            when {
                at >= 0 && (eq < 0 || at < eq) -> warnings += "The file in --data-urlencode $value was not read"
                eq < 0 -> data += encode(value)
                eq == 0 -> data += encode(value.substring(1))
                else -> data += value.substring(0, eq) + "=" + encode(value.substring(eq + 1))
            }
        }

        private fun encode(text: String) = URLEncoder.encode(text, Charsets.UTF_8)

        private fun build(): RequestSpec {
            val address = url?.trim()?.takeIf { it.isNotEmpty() } ?: throw CurlParseException("The command has no URL")
            val (base, query) = UrlQuery.split(address)
            val params = query.toMutableList()
            var content = data.joinToString("&")
            if (get && content.isNotEmpty()) {
                params += UrlQuery.split("?$content").second
                content = ""
            }
            val finalMethod = method ?: when {
                head -> "HEAD"
                uploadFile -> "PUT"
                content.isNotEmpty() || multipart.isNotEmpty() || bodyFile != null -> "POST"
                else -> "GET"
            }

            takeAuthorizationHeader()
            val body = when {
                multipart.isNotEmpty() -> {
                    if (content.isNotEmpty()) warnings += "The command mixes -d and -F, which curl refuses: the -d data was left out"
                    // curl sets it with the boundary; Sendero too.
                    headers.removeAll { it.key.equals("Content-Type", ignoreCase = true) && it.value.trim().startsWith("multipart/form-data", ignoreCase = true) }
                    RequestBody(BodyType.MULTIPART, multipart = multipart.toList())
                }
                bodyFile != null -> RequestBody(BodyType.FILE, file = bodyFile.orEmpty())
                else -> body(content)
            }
            if (json && headers.none { it.key.equals("Accept", ignoreCase = true) }) headers += KeyValue("Accept", "application/json")
            dropDefaultContentType(body.type)

            val noisy = headers.count { isBrowserNoise(it.key) }
            if (noisy > 0) warnings += "$noisy browser headers (sec-fetch-*, sec-ch-*, priority) were imported unchecked"
            val rows = headers.map { row ->
                val name = row.key.lowercase()
                if (isBrowserNoise(name) || name in HttpRequestFactory.RESTRICTED_HEADERS) row.copy(enabled = false) else row
            }
            return RequestSpec(name = nameFor(base), method = finalMethod, url = base, params = params, auth = auth, headers = rows, body = body, timeoutSeconds = timeoutSeconds)
        }

        /** An `Authorization: Bearer …` or `Basic …` header moves to the Auth tab. */
        private fun takeAuthorizationHeader() {
            val index = headers.indexOfFirst { it.key.equals("Authorization", ignoreCase = true) }
            if (index < 0) return
            val value = headers[index].value
            val scheme = value.substringBefore(' ')
            val credentials = value.substringAfter(' ', "").trim()
            val fromHeader = when {
                scheme.equals("Bearer", ignoreCase = true) && credentials.isNotEmpty() -> RequestAuth(AuthType.BEARER, token = credentials)
                scheme.equals("Basic", ignoreCase = true) -> basic(credentials)
                else -> null
            } ?: return
            if (auth.type != AuthType.NONE) return // -u and a header: keep both as curl sends them
            auth = fromHeader
            headers.removeAt(index)
        }

        private fun basic(encoded: String): RequestAuth? {
            val decoded = try {
                String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val colon = decoded.indexOf(':')
            if (colon < 0) return null
            return RequestAuth(AuthType.BASIC, username = decoded.substring(0, colon), password = decoded.substring(colon + 1))
        }

        private fun contentType() = headers.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value?.lowercase()

        private fun body(content: String): RequestBody {
            if (content.isEmpty()) return RequestBody()
            val contentType = contentType()
            return when {
                json || contentType?.contains("json") == true -> RequestBody(BodyType.JSON, content)
                contentType?.contains("xml") == true -> RequestBody(BodyType.XML, content)
                contentType?.contains("x-www-form-urlencoded") == true -> form(content) ?: RequestBody(BodyType.TEXT, content)
                contentType != null -> RequestBody(BodyType.TEXT, content)
                // curl sends -d data as form-urlencoded when no Content-Type is given.
                else -> form(content) ?: if (content.trimStart().let { it.startsWith("{") || it.startsWith("[") }) {
                    warnings += "The command sends JSON without Content-Type, so curl would send it as form data: imported as JSON"
                    RequestBody(BodyType.JSON, content)
                } else {
                    headers += KeyValue("Content-Type", "application/x-www-form-urlencoded")
                    RequestBody(BodyType.TEXT, content)
                }
            }
        }

        /** `a=1&b=2` as form fields (decoded), or null when the data is not that shape. */
        private fun form(content: String): RequestBody? {
            val parts = content.split('&').filter { it.isNotEmpty() }
            if (parts.isEmpty() || !parts.all { FORM_PAIR.matches(it) }) return null
            return try {
                RequestBody(
                    BodyType.FORM_URLENCODED,
                    form = parts.map {
                        val eq = it.indexOf('=')
                        KeyValue(URLDecoder.decode(it.substring(0, eq), Charsets.UTF_8), URLDecoder.decode(it.substring(eq + 1), Charsets.UTF_8))
                    },
                )
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /** A Content-Type equal to what the body type sends anyway only adds noise. */
        private fun dropDefaultContentType(type: BodyType) {
            val default = when (type) {
                BodyType.JSON -> "application/json"
                BodyType.XML -> "application/xml"
                BodyType.FORM_URLENCODED -> "application/x-www-form-urlencoded"
                else -> return
            }
            headers.removeAll { it.key.equals("Content-Type", ignoreCase = true) && it.value.trim().equals(default, ignoreCase = true) }
        }

        companion object {
            private val FORM_PAIR = Regex("""[^=\s{}\[\]"]+=[^\n]*""")
        }
    }

    /** A request name from the URL: its last path segment, with the one before it when that is an id. */
    internal fun nameFor(url: String): String {
        val withoutScheme = url.substringAfter("://")
        val segments = withoutScheme.substringAfter('/', "").split('/').filter { it.isNotEmpty() }
            .map { runCatching { URLDecoder.decode(it, Charsets.UTF_8) }.getOrDefault(it) }
        val last = segments.lastOrNull() ?: return withoutScheme.substringBefore('/').ifEmpty { "Imported Request" }
        val isId = last.all { it.isDigit() } || Regex("""[0-9a-fA-F-]{32,36}""").matches(last)
        return if (isId && segments.size > 1) "${segments[segments.size - 2]} $last" else last
    }
}
