package io.github.zangles.sendero.importer

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.github.zangles.sendero.http.Variables
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.ui.editor.UrlQuery
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

/**
 * Reads `.http` / `.rest` files: the JetBrains HTTP Client format and the VS Code REST Client one.
 * Requests are separated by `###`; comments before a request become its docs. The environments come
 * from `http-client.env.json` next to the files (the private one gives secret variables).
 */
object HttpFileImporter {

    private val EXTENSIONS = setOf("http", "rest")
    private val METHODS = RequestSpec.METHODS.toSet() + setOf("TRACE", "CONNECT")
    private val OTHER_KINDS = setOf("GRAPHQL", "WEBSOCKET", "GRPC")
    private val FILE_VARIABLE = Regex("""^@([\w.-]+)\s*=\s*(.*)$""")
    private val DIRECTIVE = Regex("""^@([\w-]+)\s*(.*)$""")
    private val HEADER = Regex("""^([^:\s][^:]*):\s?(.*)$""")
    private val DYNAMIC = mapOf("\$guid" to "\$uuid", "\$random.uuid" to "\$uuid", "\$random.integer" to "\$randomInt")
    private val SUPPORTED_DYNAMIC = Variables.DYNAMIC.map { it.first }.toSet()

    fun isHttpFile(path: Path) = path.isRegularFile() && path.extension.lowercase() in EXTENSIONS

    /** True when [dir] holds `.http` files, in it or in its subfolders. */
    fun hasHttpFiles(dir: Path): Boolean = Files.walk(dir).use { paths -> paths.anyMatch(::isHttpFile) }

    /** Files, or one folder: then its `.http` files, each subfolder becoming a folder. */
    @Throws(IOException::class, ImportException::class)
    fun import(paths: List<Path>): ImportedCollection {
        val dir = paths.singleOrNull()?.takeIf { it.isDirectory() }
        val files: List<Pair<List<String>, Path>> = if (dir != null) {
            Files.walk(dir).use { stream -> stream.filter(::isHttpFile).sorted().toList() }.map { file ->
                val folders = file.parent.relativeTo(dir).map { it.name }.filter { it.isNotEmpty() }
                folders + file.nameWithoutExtension to file
            }
        } else {
            val single = paths.size == 1
            paths.filter(::isHttpFile).map { (if (single) emptyList() else listOf(it.nameWithoutExtension)) to it }
        }
        if (files.isEmpty()) throw ImportException("No .http or .rest files were chosen")

        val warnings = ImportWarnings()
        val requests = mutableListOf<ImportedRequest>()
        val fileVariables = linkedMapOf<String, String>()
        for ((folders, file) in files) {
            val parsed = parse(file.readText(), warnings, file.parent)
            requests += parsed.requests.map { ImportedRequest(folders, it) }
            parsed.variables.forEach { (name, value) -> fileVariables.putIfAbsent(name, value) }
        }
        val name = dir?.name ?: if (paths.size == 1) paths.single().nameWithoutExtension else paths.first().parent?.name ?: "Imported"
        val environments = environments(dir ?: paths.first().parent, fileVariables, warnings)
        return ImportedCollection(name, ".http", requests, environments, warnings.toList())
    }

    /** The requests of one file and its `@name = value` variables (REST Client). */
    internal class ParsedFile(val requests: List<RequestSpec>, val variables: Map<String, String>)

    /** [base]: where relative file paths (`< ./file`) start, the folder of the `.http` file. */
    internal fun parse(text: String, warnings: ImportWarnings = ImportWarnings(), base: Path? = null): ParsedFile {
        val requests = mutableListOf<RequestSpec>()
        val variables = linkedMapOf<String, String>()
        var title = ""
        val block = mutableListOf<String>()
        fun flush() {
            request(block, title, variables, warnings, base)?.let { requests += it }
            block.clear()
        }
        for (line in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            if (line.startsWith("###")) {
                flush()
                title = line.removePrefix("###").trim()
            } else {
                block += line
            }
        }
        flush()
        return ParsedFile(requests, variables)
    }

    private fun request(lines: List<String>, title: String, variables: MutableMap<String, String>, warnings: ImportWarnings, fileBase: Path?): RequestSpec? {
        var index = 0
        var name = title
        var timeout: Int? = null
        val docs = mutableListOf<String>()

        // Before the request line: comments (docs and @directives), blank lines and file variables.
        var requestLine: String? = null
        while (index < lines.size) {
            val line = lines[index++]
            val trimmed = line.trim()
            val comment = commentText(trimmed)
            when {
                trimmed.isEmpty() -> if (docs.isNotEmpty()) docs += ""
                comment != null -> {
                    val directive = DIRECTIVE.find(comment.trim())
                    when (directive?.groupValues?.get(1)) {
                        null -> docs += comment.removePrefix(" ")
                        "name" -> name = directive.groupValues[2].trim()
                        "timeout" -> timeout = seconds(directive.groupValues[2])
                        else -> Unit // @no-redirect, @no-log and the like: Sendero has no such options
                    }
                }
                FILE_VARIABLE.matches(trimmed) -> FILE_VARIABLE.find(trimmed)!!.let { variables[it.groupValues[1]] = it.groupValues[2].trim() }
                else -> {
                    requestLine = trimmed
                    break
                }
            }
        }
        val first = requestLine ?: return null

        // GET url HTTP/1.1, or just the URL (GET); the URL may go on in indented lines (?a=1 / &b=2).
        val words = first.split(Regex("\\s+"))
        val method = words.first().uppercase().takeIf { it in METHODS || it in OTHER_KINDS }
        var url = (if (method != null) words.drop(1) else words).filterNot { it.matches(Regex("HTTP/[\\d.]+", RegexOption.IGNORE_CASE)) }.joinToString(" ")
        while (index < lines.size && lines[index].isNotBlank() && lines[index].first().isWhitespace() && lines[index].trim().first() in "?&/") {
            url += lines[index++].trim()
        }
        val requestName = name.ifBlank { CurlParser.nameFor(url) }
        if (method in OTHER_KINDS) {
            warnings.count("Only HTTP requests are imported; these are ${method!!.lowercase()}", requestName)
            return null
        }

        val headers = mutableListOf<KeyValue>()
        while (index < lines.size && lines[index].isNotBlank()) {
            val line = lines[index++].trim()
            if (commentText(line) != null) continue
            HEADER.find(line)?.let { headers += KeyValue(it.groupValues[1].trim(), it.groupValues[2].trim()) }
                ?: warnings.count("Lines that are not headers were left out", requestName)
        }
        val content = body(lines.drop(index), requestName, warnings)

        val auth = takeAuthorization(headers)
        val (base, query) = UrlQuery.split(url)
        val spec = RequestSpec(
            name = requestName,
            method = method ?: "GET",
            url = base,
            params = query,
            auth = auth,
            headers = headers,
            body = requestBody(content, headers, requestName, warnings, fileBase),
            docs = docs.joinToString("\n").trim('\n'),
            timeoutSeconds = timeout,
        )
        return dynamic(spec, requestName, warnings)
    }

    /** The text of a `#` or `//` comment line, or null when it is not one. */
    private fun commentText(trimmed: String): String? = when {
        trimmed.startsWith("//") -> trimmed.removePrefix("//")
        trimmed.startsWith("#") -> trimmed.removePrefix("#")
        else -> null
    }

    /** `600`, `30 s`, `2 m`, `500 ms` as whole seconds. */
    private fun seconds(text: String): Int? {
        val match = Regex("""^(\d+)\s*(ms|s|m)?$""").find(text.trim().lowercase()) ?: return null
        val amount = match.groupValues[1].toLong()
        return when (match.groupValues[2]) {
            "ms" -> ((amount + 999) / 1000).toInt()
            "m" -> (amount * 60).toInt()
            else -> amount.toInt()
        }
    }

    /** The body lines, without response handlers (`> {% … %}`, `> file.js`), redirects (`>>`) and references (`<>`). */
    private fun body(lines: List<String>, name: String, warnings: ImportWarnings): String {
        val body = mutableListOf<String>()
        var inScript = false
        for (line in lines) {
            val trimmed = line.trim()
            when {
                inScript -> if ("%}" in trimmed) inScript = false
                trimmed.startsWith("> {%") || trimmed.startsWith(">{%") -> {
                    warnings.count("Response handler scripts are not imported", name)
                    inScript = "%}" !in trimmed.substringAfter("{%")
                }
                trimmed.startsWith(">>") || trimmed.startsWith("<>") -> Unit
                trimmed.startsWith("> ") -> warnings.count("Response handler scripts are not imported", name)
                else -> body += line
            }
        }
        return body.joinToString("\n").trim('\n')
    }

    private fun requestBody(text: String, headers: MutableList<KeyValue>, name: String, warnings: ImportWarnings, base: Path?): RequestBody {
        if (text.isBlank()) return RequestBody()
        val contentTypeHeader = headers.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value.orEmpty()
        val contentType = contentTypeHeader.lowercase()
        if (contentType.startsWith("multipart/form-data")) return multipart(text, contentTypeHeader, headers, name, warnings, base)
        // The whole body from a file: `< ./photo.png`.
        fileReference(text.trim())?.takeIf { '\n' !in text.trim() }?.let { return RequestBody(BodyType.FILE, file = importedPath(it, base)) }
        var content = text
        if (content.lines().any { fileReference(it.trim()) != null }) {
            warnings.count("Files inside a text body (< file) are not supported: left out", name)
            content = content.lines().filter { fileReference(it.trim()) == null }.joinToString("\n")
        }
        val type = when {
            contentType.startsWith("multipart/") -> {
                warnings.count("$contentType bodies are not supported: left out", name)
                return RequestBody()
            }
            "json" in contentType -> BodyType.JSON
            "xml" in contentType -> BodyType.XML
            "x-www-form-urlencoded" in contentType -> BodyType.FORM_URLENCODED
            contentType.isNotEmpty() -> BodyType.TEXT
            content.trimStart().startsWith("{") || content.trimStart().startsWith("[") -> BodyType.JSON
            else -> BodyType.TEXT
        }
        val default = when (type) {
            BodyType.JSON -> "application/json"
            BodyType.XML -> "application/xml"
            BodyType.FORM_URLENCODED -> "application/x-www-form-urlencoded"
            else -> null
        }
        // The body type sends its Content-Type: drop the header when it says the same.
        if (default != null && contentType.substringBefore(';').trim() == default) headers.removeAll { it.key.equals("Content-Type", ignoreCase = true) }
        if (type == BodyType.FORM_URLENCODED) {
            val form = content.lines().joinToString("").split('&').filter { it.isNotEmpty() }.map { pair ->
                KeyValue(decode(pair.substringBefore('=')), decode(pair.substringAfter('=', "")))
            }
            return RequestBody(type, form = form)
        }
        return RequestBody(type, content)
    }

    /** The path of a `< path` line, or null. */
    private fun fileReference(line: String): String? = line.takeIf { it.startsWith("< ") }?.drop(2)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * A `multipart/form-data` body written out with its boundary: each part becomes a field, a file
     * when its content is `< path`. The Content-Type header goes: Sendero sets it with its own boundary.
     */
    private fun multipart(content: String, contentType: String, headers: MutableList<KeyValue>, name: String, warnings: ImportWarnings, base: Path?): RequestBody {
        val boundary = Regex("""boundary="?([^";]+)"?""", RegexOption.IGNORE_CASE).find(contentType)?.groupValues?.get(1)?.trim()
        if (boundary.isNullOrEmpty()) {
            warnings.count("Multipart bodies without a boundary in Content-Type were left out", name)
            return RequestBody()
        }
        headers.removeAll { it.key.equals("Content-Type", ignoreCase = true) }
        val fields = mutableListOf<KeyValue>()
        var part: MutableList<String>? = null
        fun flushPart() {
            val lines = part ?: return
            val blank = lines.indexOfFirst { it.isBlank() }.let { if (it < 0) lines.size else it }
            val disposition = lines.take(blank).firstOrNull { it.trim().startsWith("Content-Disposition", ignoreCase = true) }.orEmpty()
            val fieldName = Regex("""(?<![\w*])name="([^"]*)"""").find(disposition)?.groupValues?.get(1)
            if (fieldName == null) {
                warnings.count("Multipart parts without a name were left out", name)
                return
            }
            val value = lines.drop(blank + 1).joinToString("\n").trim('\n')
            val file = fileReference(value.trim())?.takeIf { '\n' !in value.trim() }
            fields += if (file != null) KeyValue(fieldName, importedPath(file, base), file = true) else KeyValue(fieldName, value)
        }
        for (line in content.lines()) {
            val trimmed = line.trim()
            when (trimmed) {
                "--$boundary" -> {
                    flushPart()
                    part = mutableListOf()
                }
                "--$boundary--" -> {
                    flushPart()
                    part = null
                }
                else -> part?.add(line)
            }
        }
        flushPart()
        return RequestBody(BodyType.MULTIPART, multipart = fields)
    }

    /** Form values keep their `{{variables}}`: only %xx and + are decoded. */
    private fun decode(text: String) = runCatching { java.net.URLDecoder.decode(text, Charsets.UTF_8) }.getOrDefault(text)

    /** An `Authorization: Bearer …` or `Basic …` header moves to the Auth tab (Basic may be `user pass`, unencoded). */
    private fun takeAuthorization(headers: MutableList<KeyValue>): RequestAuth {
        val index = headers.indexOfFirst { it.key.equals("Authorization", ignoreCase = true) }
        if (index < 0) return RequestAuth()
        val value = headers[index].value.trim()
        val scheme = value.substringBefore(' ').lowercase()
        val rest = value.substringAfter(' ', "").trim()
        val auth = when {
            scheme == "bearer" && rest.isNotEmpty() -> RequestAuth(AuthType.BEARER, token = rest)
            scheme == "basic" && ' ' in rest -> RequestAuth(AuthType.BASIC, username = rest.substringBefore(' '), password = rest.substringAfter(' ').trim())
            scheme == "basic" && rest.isNotEmpty() -> basicDecoded(rest)
            else -> null
        } ?: return RequestAuth()
        headers.removeAt(index)
        return auth
    }

    private fun basicDecoded(encoded: String): RequestAuth? {
        if ("{{" in encoded) return null
        val decoded = runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull() ?: return null
        if (':' !in decoded) return null
        return RequestAuth(AuthType.BASIC, username = decoded.substringBefore(':'), password = decoded.substringAfter(':'))
    }

    /** `{{$guid}}` and the like become Sendero's names; other dynamic and response variables are reported. */
    private fun dynamic(spec: RequestSpec, name: String, warnings: ImportWarnings): RequestSpec {
        fun map(text: String) = Variables.PATTERN.replace(text) { match ->
            val variable = match.groupValues[1]
            val key = variable.substringBefore(' ').substringBefore('(')
            when {
                key in DYNAMIC -> "{{${DYNAMIC.getValue(key)}}}"
                key.startsWith("$") && key !in SUPPORTED_DYNAMIC -> {
                    warnings.count("Dynamic variables Sendero does not have were left as they were", name)
                    match.value
                }
                key.startsWith("$") && key != variable -> {
                    warnings.count("Arguments of dynamic variables were dropped", name)
                    "{{$key}}"
                }
                ".response." in variable -> {
                    warnings.count("Values taken from other responses are not supported", name)
                    match.value
                }
                else -> match.value
            }
        }
        fun map(rows: List<KeyValue>) = rows.map { it.copy(key = map(it.key), value = map(it.value)) }
        return spec.copy(
            url = map(spec.url),
            params = map(spec.params),
            headers = map(spec.headers),
            auth = spec.auth.copy(token = map(spec.auth.token), username = map(spec.auth.username), password = map(spec.auth.password)),
            body = spec.body.copy(content = map(spec.body.content), form = map(spec.body.form), multipart = map(spec.body.multipart)),
        )
    }

    /**
     * `http-client.env.json` (with `$shared` added to each environment) and `http-client.private.env.json`,
     * whose variables become secrets: their values go to the IDE's password store, not to the collection.
     * File variables go into every environment that lacks them, or into one of their own.
     */
    private fun environments(dir: Path?, fileVariables: Map<String, String>, warnings: ImportWarnings): List<Environment> {
        val public = dir?.let { read(it.resolve("http-client.env.json"), warnings) }.orEmpty()
        val secrets = dir?.let { read(it.resolve("http-client.private.env.json"), warnings) }.orEmpty()
        val shared = public["\$shared"].orEmpty()
        val names = (public.keys + secrets.keys).filter { it != "\$shared" }.distinct()
        val environments = names.map { env ->
            val rows = linkedMapOf<String, KeyValue>()
            shared.forEach { (key, value) -> rows[key] = KeyValue(key, value) }
            public[env].orEmpty().forEach { (key, value) -> rows[key] = KeyValue(key, value) }
            // As in the HTTP Client, a private value wins over a public one.
            secrets[env].orEmpty().forEach { (key, value) -> rows[key] = KeyValue(key, value, secret = true) }
            fileVariables.forEach { (key, value) -> rows.putIfAbsent(key, KeyValue(key, value)) }
            Environment(env, rows.values.toList())
        }
        if (environments.isEmpty() && fileVariables.isNotEmpty()) {
            return listOf(Environment("File variables", fileVariables.map { (key, value) -> KeyValue(key, value) }))
        }
        return environments
    }

    /** An env file: environment name -> variables; values that are not text (SSL settings) are skipped. */
    private fun read(file: Path, warnings: ImportWarnings): Map<String, Map<String, String>> {
        if (!file.isRegularFile()) return emptyMap()
        val root = try {
            JsonParser.parseString(file.readText()) as? JsonObject
        } catch (_: RuntimeException) {
            warnings += "${file.name} could not be read: it is not valid JSON"
            null
        } ?: return emptyMap()
        return root.entrySet().filter { it.value is JsonObject }.associate { (env, variables) ->
            env to (variables as JsonObject).entrySet().filter { it.value.isJsonPrimitive }.associate { it.key to it.value.asString }
        }
    }
}
