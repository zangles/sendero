package io.github.zangles.sendero.importer

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * Reads a Postman collection export (v2.0 or v2.1) and, optionally, Postman environment exports.
 * Collection variables become an environment of their own when no environment file comes with
 * the collection, and are added to each environment that does not set them.
 */
object PostmanImporter {

    /** Postman dynamic variables with a Sendero equivalent. */
    private val DYNAMIC = mapOf("\$guid" to "\$uuid", "\$randomUUID" to "\$uuid", "\$timestamp" to "\$timestamp", "\$isoTimestamp" to "\$isoTimestamp", "\$randomInt" to "\$randomInt")
    private val DYNAMIC_PATTERN = Regex("""\{\{\s*(\$[A-Za-z]+)\s*}}""")

    @Throws(ImportException::class, IOException::class)
    fun import(files: List<Path>): ImportedCollection {
        var collection: Pair<Path, JsonObject>? = null
        val environmentFiles = mutableListOf<JsonObject>()
        for (file in files) {
            val json = try {
                JsonParser.parseString(file.readText())
            } catch (e: JsonParseException) {
                throw ImportException("${file.name} is not valid JSON: ${e.message}")
            }
            val obj = json as? JsonObject ?: throw ImportException("${file.name} is not a Postman export")
            when {
                obj.has("item") && obj.has("info") -> {
                    if (collection != null) throw ImportException("Choose one Postman collection at a time (plus its environments)")
                    collection = file to obj
                }
                obj.has("requests") && obj.has("order") -> throw ImportException("${file.name} is a Postman v1 collection: export it again as Collection v2.1")
                obj.has("values") -> environmentFiles += obj
                else -> throw ImportException("${file.name} is neither a Postman collection nor an environment")
            }
        }
        val (file, json) = collection ?: throw ImportException("Choose the collection's JSON export (Export > Collection v2.1); environments may come along")
        return Reader(json, environmentFiles, file.parent).read(file.name.removeSuffix(".json"))
    }

    /** [base]: where relative file paths start (the export's folder; Postman uses its working directory, unknown here). */
    private class Reader(private val collection: JsonObject, private val environmentFiles: List<JsonObject>, private val base: Path?) {
        private val warnings = ImportWarnings()
        private val requests = mutableListOf<ImportedRequest>()

        fun read(fallbackName: String): ImportedCollection {
            val name = collection.obj("info").str("name").ifBlank { fallbackName }
            if (collection.hasScripts()) warnings += "Collection scripts are not imported"
            walk(collection.arr("item"), emptyList(), InheritedParts(auth = auth(collection.get("auth"), name)))
            return ImportedCollection(name, "Postman", requests, environments(), warnings.toList())
        }

        private fun walk(items: JsonArray, folders: List<String>, inherited: InheritedParts) {
            for (element in items) {
                val item = element as? JsonObject ?: continue
                val name = item.str("name").ifBlank { "Request" }
                if (item.has("item")) {
                    if (item.hasScripts()) warnings.count("Folder scripts are not imported", name)
                    walk(item.arr("item"), folders + name, inherited.child(emptyList(), auth(item.get("auth"), name)))
                } else if (item.has("request")) {
                    if (item.hasScripts()) warnings.count("Pre-request scripts and tests are not imported", name)
                    val spec = dynamic(parts(name, item.get("request")).toSpec(inherited, warnings), name)
                    requests += ImportedRequest(folders, spec.copy(docs = description((item.get("request") as? JsonObject)?.get("description"))))
                }
            }
        }

        private fun parts(name: String, element: JsonElement): RequestParts {
            // A request may be just its URL.
            val request = element as? JsonObject ?: JsonObject().apply { addProperty("url", element.asStringOrEmpty()) }
            val url = request.get("url")
            val urlObject = url as? JsonObject
            val headers = (request.get("header") as? JsonArray)?.let(::rows).orEmpty()
            return RequestParts(
                name = name,
                method = request.str("method"),
                url = urlObject?.str("raw") ?: url.asStringOrEmpty(),
                query = urlObject?.takeIf { it.has("query") }?.let { rows(it.arr("query")) },
                pathParams = urlObject?.let { rows(it.arr("variable")) }.orEmpty(),
                headers = headers,
                body = body(name, request.obj("body"), headers),
                auth = auth(request.get("auth"), name) ?: ImportedAuth.Inherit,
            )
        }

        private fun body(name: String, body: JsonObject, headers: List<KeyValue>): RequestBody = when (val mode = body.str("mode")) {
            "" -> RequestBody()
            "raw" -> {
                val content = body.str("raw")
                val language = body.obj("options").obj("raw").str("language")
                val contentType = headers.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value.orEmpty().lowercase()
                val type = when {
                    content.isEmpty() -> BodyType.NONE
                    language == "json" || "json" in contentType -> BodyType.JSON
                    language == "xml" || "xml" in contentType -> BodyType.XML
                    else -> BodyType.TEXT
                }
                if (type == BodyType.NONE) RequestBody() else RequestBody(type, content)
            }
            "urlencoded" -> RequestBody(BodyType.FORM_URLENCODED, form = rows(body.arr("urlencoded")))
            "formdata" -> RequestBody(BodyType.MULTIPART, multipart = formData(body.arr("formdata"), name))
            "file" -> {
                val src = body.obj("file").str("src")
                if (src.isEmpty()) warnings.count("File bodies without a file: choose it in the Body tab", name)
                RequestBody(BodyType.FILE, file = importedPath(src, base))
            }
            else -> {
                warnings.count("Bodies of type $mode are not supported yet: left out", name)
                RequestBody()
            }
        }

        /** null when the item has no auth of its own (it inherits). */
        private fun auth(element: JsonElement?, where: String): ImportedAuth? {
            val auth = element as? JsonObject ?: return null
            val type = auth.str("type")
            // v2.1 lists the fields as [{key, value}]; v2.0 as an object.
            fun field(key: String): String = when (val fields = auth.get(type)) {
                is JsonArray -> fields.filterIsInstance<JsonObject>().firstOrNull { it.str("key") == key }?.str("value").orEmpty()
                is JsonObject -> fields.str(key)
                else -> ""
            }
            return when (type) {
                "noauth" -> ImportedAuth.NONE
                "inherit", "" -> ImportedAuth.Inherit
                "bearer" -> bearer(field("token"))
                "basic" -> basic(field("username"), field("password"))
                "apikey" -> ImportedAuth.ApiKey(field("key"), field("value"), field("in") == "query")
                else -> {
                    warnings.count("Auth of type $type is not supported: imported without auth", where)
                    ImportedAuth.NONE
                }
            }
        }

        private fun environments(): List<Environment> {
            val collectionVariables = rows(collection.arr("variable"))
            val emptySecrets = mutableListOf<String>()
            val environments = environmentFiles.map { env ->
                val variables = env.arr("values").filterIsInstance<JsonObject>().map { value ->
                    val secret = value.str("type") == "secret"
                    if (secret && value.str("value").isEmpty()) emptySecrets += value.str("key")
                    KeyValue(value.str("key"), value.str("value"), enabled = value.get("enabled")?.asBooleanOrNull() != false, secret = secret)
                }
                val missing = collectionVariables.filter { variable -> variables.none { it.key == variable.key } }
                Environment(env.str("name").ifBlank { "Environment" }, variables + missing)
            }
            if (emptySecrets.isNotEmpty()) warnings += "These secrets came without a value: ${emptySecrets.distinct().joinToString(", ")}. Set them in Manage Environments…"
            return environments.ifEmpty {
                if (collectionVariables.isEmpty()) emptyList() else listOf(Environment("Collection variables", collectionVariables))
            }
        }

        /** `{{$guid}}` becomes `{{$uuid}}`; dynamic variables Sendero lacks are reported. */
        private fun dynamic(spec: RequestSpec, name: String): RequestSpec {
            fun map(text: String) = DYNAMIC_PATTERN.replace(text) { match ->
                val replacement = DYNAMIC[match.groupValues[1]]
                if (replacement == null) warnings.count("Dynamic variables Sendero does not have (${match.groupValues[1]}…) were left as they are", name)
                if (replacement == null) match.value else "{{$replacement}}"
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

        /** A description is a string, or an object with its `content`. */
        private fun description(element: JsonElement?): String = when (element) {
            is JsonObject -> element.str("content")
            else -> element.asStringOrEmpty()
        }

        /** form-data fields; a file field may list several files (one row each). */
        private fun formData(array: JsonArray, name: String): List<KeyValue> = array.filterIsInstance<JsonObject>().flatMap { field ->
            val enabled = field.get("disabled")?.asBooleanOrNull() != true
            if (field.str("type") != "file") return@flatMap listOf(KeyValue(field.str("key"), field.str("value"), enabled))
            val paths = when (val src = field.get("src")) {
                is JsonArray -> src.map { it.asStringOrEmpty() }.filter { it.isNotEmpty() }
                null, is com.google.gson.JsonNull -> emptyList()
                else -> listOf(src.asStringOrEmpty()).filter { it.isNotEmpty() }
            }
            if (paths.isEmpty()) warnings.count("File fields without a file: choose them in the Body tab", name)
            paths.ifEmpty { listOf("") }.map { KeyValue(field.str("key"), importedPath(it, base), enabled, file = true) }
        }

        private fun rows(array: JsonArray): List<KeyValue> = array.filterIsInstance<JsonObject>().map {
            KeyValue(it.str("key"), it.str("value"), enabled = it.get("disabled")?.asBooleanOrNull() != true)
        }

        private fun JsonObject.hasScripts(): Boolean = arr("event").filterIsInstance<JsonObject>().any { event ->
            when (val exec = event.obj("script").get("exec")) {
                is JsonArray -> exec.any { it.asStringOrEmpty().isNotBlank() }
                else -> exec.asStringOrEmpty().isNotBlank()
            }
        }
    }
}

private fun JsonObject.str(key: String): String = get(key).asStringOrEmpty()

private fun JsonObject.obj(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject()

private fun JsonObject.arr(key: String): JsonArray = get(key) as? JsonArray ?: JsonArray()

private fun JsonElement?.asStringOrEmpty(): String = if (this != null && isJsonPrimitive) asString else ""

private fun JsonElement.asBooleanOrNull(): Boolean? = if (isJsonPrimitive) asJsonPrimitive.let { if (it.isBoolean) it.asBoolean else it.asString.toBooleanStrictOrNull() } else null
