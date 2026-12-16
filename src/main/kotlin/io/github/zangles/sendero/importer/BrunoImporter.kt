package io.github.zangles.sendero.importer

import com.google.gson.JsonParser
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestYaml
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

/**
 * Reads a Bruno collection folder, in either of Bruno's formats: the YAML one (`opencollection.yml`,
 * `folder.yml`, one `.yml` per request) or the classic one (`bruno.json`, `folder.bru`, `.bru` files).
 * Folder and collection headers are copied into each request, and their auth into the requests that
 * inherit it, because Sendero has no folder settings.
 */
object BrunoImporter {

    private const val YAML_ROOT = "opencollection.yml"
    private const val BRU_ROOT = "bruno.json"
    private val SKIPPED_DIRS = setOf("environments", "node_modules", ".git")

    fun isCollection(dir: Path): Boolean = dir.resolve(YAML_ROOT).isRegularFile() || dir.resolve(BRU_ROOT).isRegularFile()

    @Throws(ImportException::class, IOException::class)
    fun import(dir: Path): ImportedCollection = when {
        dir.resolve(YAML_ROOT).isRegularFile() -> YamlFormat(dir).read()
        dir.resolve(BRU_ROOT).isRegularFile() -> BruFormat(dir).read()
        else -> throw ImportException("${dir.name} is not a Bruno collection: it has no $YAML_ROOT or $BRU_ROOT")
    }

    private fun subfolders(dir: Path, top: Boolean): List<Path> =
        dir.listDirectoryEntries().filter { it.isDirectory() && !it.name.startsWith(".") && !(top && it.name in SKIPPED_DIRS) }.sorted()

    private fun files(dir: Path, extension: String): List<Path> =
        dir.listDirectoryEntries().filter { it.isRegularFile() && it.extension.equals(extension, ignoreCase = true) }.sorted()

    private fun secretWarning(warnings: ImportWarnings, secrets: Collection<String>) {
        if (secrets.isNotEmpty()) {
            warnings += "Bruno keeps secret values out of its files, so these secrets came without a value: ${secrets.distinct().joinToString(", ")}. " +
                "Set them once in Manage Environments…: they are kept in the IDE's password store, not in the collection"
        }
    }

    private fun processEnvWarning(warnings: ImportWarnings, environments: List<Environment>) {
        val names = environments.flatMap { env -> env.variables.filter { "process.env." in it.value }.map { it.key } }.distinct()
        if (names.isNotEmpty()) {
            warnings += "${names.joinToString(", ")} use {{process.env.…}}, from the .env file of the Bruno collection: " +
                "link that file to each environment in Manage Environments… (Variables from file)"
        }
    }

    // ---- YAML format

    private class YamlFormat(private val root: Path) {
        private val warnings = ImportWarnings()
        private val requests = mutableListOf<ImportedRequest>()

        fun read(): ImportedCollection {
            val collection = mapping(root.resolve(YAML_ROOT))
            val name = collection.map("info").str("name").ifBlank { root.name }
            walk(root, emptyList(), defaults(collection, InheritedParts(), name), top = true)
            val environments = environments()
            processEnvWarning(warnings, environments)
            return ImportedCollection(name, "Bruno", requests, environments, warnings.toList())
        }

        private fun walk(dir: Path, folders: List<String>, inherited: InheritedParts, top: Boolean) {
            for (file in files(dir, "yml") + files(dir, "yaml")) {
                if (file.name == YAML_ROOT || file.nameWithoutExtension == "folder") continue
                val map = mapping(file)
                val info = map.map("info")
                val name = info.str("name").ifBlank { file.nameWithoutExtension }
                val type = info.str("type").ifBlank { "http" }
                if (type != "http") {
                    warnings.count("Only HTTP requests are imported; these are $type", name)
                    continue
                }
                if (map.map("runtime").values.any { (it as? List<*>)?.isNotEmpty() == true }) {
                    warnings.count("Scripts, tests and assertions are not imported", name)
                }
                val spec = parts(name, map.map("http")).toSpec(inherited, warnings)
                requests += ImportedRequest(folders, spec.copy(docs = map.str("docs"), timeoutSeconds = timeout(map.map("settings").str("timeout"))))
            }
            for (sub in subfolders(dir, top)) {
                val folderFile = listOf("folder.yml", "folder.yaml").map(sub::resolve).firstOrNull { it.isRegularFile() }
                val folder = folderFile?.let(::mapping).orEmpty()
                val name = folder.map("info").str("name").ifBlank { sub.name }
                walk(sub, folders + name, defaults(folder, inherited, name), top = false)
            }
        }

        /** The `request:` defaults of `opencollection.yml` or `folder.yml`. */
        private fun defaults(map: Map<*, *>, parent: InheritedParts, where: String): InheritedParts {
            val request = map.map("request")
            return parent.child(rows(request["headers"]), auth(request["auth"], where))
        }

        private fun parts(name: String, http: Map<*, *>): RequestParts {
            val params = (http["params"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
            fun params(type: String) = params.filter { it.str("type").ifBlank { "query" } == type }.map(::row)
            val query = params("query")
            return RequestParts(
                name = name,
                method = http.str("method"),
                url = http.str("url"),
                query = query.ifEmpty { null },
                pathParams = params("path"),
                headers = rows(http["headers"]),
                body = body(name, http.map("body")),
                auth = auth(http["auth"], name) ?: ImportedAuth.Inherit,
            )
        }

        private fun body(name: String, body: Map<*, *>): RequestBody {
            val data = body["data"]
            return when (val type = body.str("type").ifBlank { "none" }) {
                "none" -> RequestBody()
                "json" -> RequestBody(BodyType.JSON, data?.toString().orEmpty())
                "xml" -> RequestBody(BodyType.XML, data?.toString().orEmpty())
                "text" -> RequestBody(BodyType.TEXT, data?.toString().orEmpty())
                "form-urlencoded" -> RequestBody(BodyType.FORM_URLENCODED, form = rows(data))
                "multipart-form" -> RequestBody(BodyType.MULTIPART, multipart = multipartRows(data))
                "file" -> RequestBody(BodyType.FILE, file = filePath(data))
                else -> {
                    warnings.count("Bodies of type $type are not supported yet: left out", name)
                    RequestBody()
                }
            }
        }

        /** null when there is no auth (inherit); `auth: inherit` is a plain string. */
        private fun auth(value: Any?, where: String): ImportedAuth? {
            if (value == null) return null
            if (value is String) return if (value == "inherit") ImportedAuth.Inherit else ImportedAuth.NONE
            val auth = value as? Map<*, *> ?: return null
            // Basic credentials are documented both directly under auth and under `basic:`.
            val basicFields = auth.map("basic").ifEmpty { auth }
            return when (val type = auth.str("type")) {
                "inherit" -> ImportedAuth.Inherit
                "none", "" -> ImportedAuth.NONE
                "bearer" -> bearer(auth.str("token"))
                "basic" -> basic(basicFields.str("username"), basicFields.str("password"))
                "apikey" -> ImportedAuth.ApiKey(auth.str("key"), auth.str("value"), auth.str("placement").startsWith("query"))
                else -> {
                    warnings.count("Auth of type $type is not supported: imported without auth", where)
                    ImportedAuth.NONE
                }
            }
        }

        private fun environments(): List<Environment> {
            val dir = root.resolve("environments")
            if (!dir.isDirectory()) return emptyList()
            val secrets = mutableListOf<String>()
            val environments = (files(dir, "yml") + files(dir, "yaml")).map { file ->
                val map = mapping(file)
                val variables = (map["variables"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map { variable ->
                    val key = variable.str("name")
                    val secret = variable.str("secret") == "true"
                    if (secret && variable.str("value").isEmpty()) secrets += key
                    KeyValue(key, variable.str("value"), enabled = variable.str("enabled") != "false" && variable.str("disabled") != "true", secret = secret)
                }
                Environment(map.str("name").ifBlank { file.nameWithoutExtension }, variables)
            }
            secretWarning(warnings, secrets)
            return environments
        }

        private fun mapping(file: Path): Map<*, *> = try {
            RequestYaml.parseMapping(file.readText())
        } catch (e: InvalidRequestFileException) {
            throw ImportException("${root.relativize(file)}: ${e.message}")
        }

        private fun rows(value: Any?): List<KeyValue> = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().map(::row)

        private fun row(map: Map<*, *>) = KeyValue(map.str("name"), map.str("value"), enabled = map.str("disabled") != "true" && map.str("enabled") != "false")

        /** Multipart fields; a file field may hold several paths (one row each). */
        private fun multipartRows(value: Any?): List<KeyValue> =
            (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().flatMap { map ->
                val base = row(map)
                if (map.str("type") != "file") return@flatMap listOf(base)
                val paths = (map["value"] as? List<*>)?.map { it.toString() } ?: listOf(map.str("value"))
                paths.map { base.copy(value = importedPath(it, root), file = true) }
            }

        /** The selected file of a file body (Bruno keeps a list and marks one). */
        private fun filePath(value: Any?): String {
            val items = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
            val chosen = items.firstOrNull { it.str("selected") != "false" } ?: items.firstOrNull()
            return chosen?.let { importedPath(it.str("filePath").ifEmpty { it.str("value") }, root) }.orEmpty()
        }
    }

    // ---- classic .bru format

    private class BruFormat(private val root: Path) {
        private val warnings = ImportWarnings()
        private val requests = mutableListOf<ImportedRequest>()

        fun read(): ImportedCollection {
            val name = try {
                JsonParser.parseString(root.resolve(BRU_ROOT).readText()).asJsonObject.get("name")?.asString
            } catch (_: RuntimeException) {
                null
            }.orEmpty().ifBlank { root.name }
            val collection = root.resolve("collection.bru").takeIf { it.isRegularFile() }?.let(::bru)
            walk(root, emptyList(), collection?.let { defaults(it, InheritedParts(), name) } ?: InheritedParts(), top = true)
            val environments = environments()
            processEnvWarning(warnings, environments)
            return ImportedCollection(name, "Bruno", requests, environments, warnings.toList())
        }

        private fun walk(dir: Path, folders: List<String>, inherited: InheritedParts, top: Boolean) {
            for (file in files(dir, "bru")) {
                if (file.name == "folder.bru" || file.name == "collection.bru") continue
                val bru = bru(file)
                val name = bru.value("meta", "name").orEmpty().ifBlank { file.nameWithoutExtension }
                val type = bru.value("meta", "type").orEmpty().ifBlank { "http" }
                val methodBlock = METHODS.firstOrNull(bru::has)
                if (type != "http" || methodBlock == null) {
                    warnings.count("Only HTTP requests are imported; these are ${if (type == "http") "of another kind" else type}", name)
                    continue
                }
                if (bru.names.any { it.startsWith("script:") || it == "tests" || it == "assert" || it.startsWith("vars:") }) {
                    warnings.count("Scripts, tests, assertions and request vars are not imported", name)
                }
                val spec = parts(name, methodBlock, bru).toSpec(inherited, warnings)
                requests += ImportedRequest(folders, spec.copy(docs = bru.text("docs").orEmpty(), timeoutSeconds = timeout(bru.value("settings", "timeout").orEmpty())))
            }
            for (sub in subfolders(dir, top)) {
                val folder = sub.resolve("folder.bru").takeIf { it.isRegularFile() }?.let(::bru)
                val name = folder?.value("meta", "name").orEmpty().ifBlank { sub.name }
                walk(sub, folders + name, folder?.let { defaults(it, inherited, name) } ?: inherited, top = false)
            }
        }

        private fun defaults(bru: BruFile, parent: InheritedParts, where: String): InheritedParts {
            if (bru.has("vars:pre-request") || bru.has("script:pre-request")) {
                warnings.count("Folder and collection scripts and vars are not imported", where)
            }
            return parent.child(bru.dict("headers"), bru.value("auth", "mode")?.let { auth(it, bru, where) })
        }

        private fun parts(name: String, method: String, bru: BruFile): RequestParts {
            val query = bru.dict("params:query")
            return RequestParts(
                name = name,
                method = method,
                url = bru.value(method, "url").orEmpty(),
                query = query.ifEmpty { null },
                pathParams = bru.dict("params:path"),
                headers = bru.dict("headers"),
                body = body(name, bru.value(method, "body").orEmpty(), bru),
                auth = auth(bru.value(method, "auth").orEmpty().ifEmpty { "inherit" }, bru, name),
            )
        }

        private fun body(name: String, mode: String, bru: BruFile): RequestBody = when (mode) {
            "", "none" -> RequestBody()
            "json" -> RequestBody(BodyType.JSON, bru.text("body:json").orEmpty())
            "xml" -> RequestBody(BodyType.XML, bru.text("body:xml").orEmpty())
            "text" -> RequestBody(BodyType.TEXT, bru.text("body:text").orEmpty())
            "formUrlEncoded" -> RequestBody(BodyType.FORM_URLENCODED, form = bru.dict("body:form-urlencoded"))
            "multipartForm" -> RequestBody(
                BodyType.MULTIPART,
                multipart = bru.dict("body:multipart-form").flatMap { row ->
                    val paths = fileRefs(row.value) ?: return@flatMap listOf(row)
                    paths.map { row.copy(value = importedPath(it, root), file = true) }
                },
            )
            "file" -> RequestBody(
                BodyType.FILE,
                file = bru.dict("body:file").let { rows -> rows.firstOrNull { it.enabled } ?: rows.firstOrNull() }
                    ?.let { fileRefs(it.value)?.firstOrNull() }?.let { importedPath(it, root) }.orEmpty(),
            )
            else -> {
                warnings.count("Bodies of type $mode are not supported yet: left out", name)
                RequestBody()
            }
        }

        /** The paths of `@file(a.png|b.png) @contentType(…)`, or null when the value is not a file. */
        private fun fileRefs(value: String): List<String>? =
            Regex("""^@file\((.*?)\)""").find(value.trim())?.groupValues?.get(1)?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }

        private fun auth(mode: String, bru: BruFile, where: String): ImportedAuth = when (mode) {
            "inherit" -> ImportedAuth.Inherit
            "none" -> ImportedAuth.NONE
            "bearer" -> bearer(bru.value("auth:bearer", "token").orEmpty())
            "basic" -> basic(bru.value("auth:basic", "username").orEmpty(), bru.value("auth:basic", "password").orEmpty())
            "apikey" -> ImportedAuth.ApiKey(
                bru.value("auth:apikey", "key").orEmpty(),
                bru.value("auth:apikey", "value").orEmpty(),
                bru.value("auth:apikey", "placement").orEmpty().startsWith("query"),
            )
            else -> {
                warnings.count("Auth of type $mode is not supported: imported without auth", where)
                ImportedAuth.NONE
            }
        }

        private fun environments(): List<Environment> {
            val dir = root.resolve("environments")
            if (!dir.isDirectory()) return emptyList()
            val secrets = mutableListOf<String>()
            val environments = files(dir, "bru").map { file ->
                val bru = bru(file)
                val secretNames = bru.items("vars:secret").map { it.removePrefix("~") }
                secrets += secretNames
                Environment(file.nameWithoutExtension, bru.dict("vars") + secretNames.map { KeyValue(it, "", secret = true) })
            }
            secretWarning(warnings, secrets)
            return environments
        }

        private fun bru(file: Path): BruFile = BruFile.parse(Files.readString(file))

        companion object {
            private val METHODS = listOf("get", "post", "put", "patch", "delete", "options", "head", "trace", "connect")
        }
    }
}

/** Bruno keeps the timeout in milliseconds, 0 for its default: Sendero uses whole seconds. */
private fun timeout(milliseconds: String): Int? =
    milliseconds.trim().toLongOrNull()?.takeIf { it > 0 }?.let { ((it + 999) / 1000).toInt() }

private fun Map<*, *>.str(key: String): String = this[key]?.toString().orEmpty()

@Suppress("UNCHECKED_CAST")
private fun Map<*, *>.map(key: String): Map<*, *> = this[key] as? Map<*, *> ?: emptyMap<Any, Any>()

private fun Map<*, *>?.orEmpty(): Map<*, *> = this ?: emptyMap<Any, Any>()
