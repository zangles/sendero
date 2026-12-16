package io.github.zangles.sendero.http

import io.github.zangles.sendero.storage.RequestYaml
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** The cookie jars on disk, one YAML file for all of them (jar name -> cookies). Pure: no IDE dependencies. */
class CookieFiles(private val file: Path) {

    /** Empty when the file is missing or cannot be read: cookies are not worth an error. */
    fun read(): Map<String, List<StoredCookie>> {
        if (!file.exists()) return emptyMap()
        return try {
            val root = RequestYaml.yaml().load<Any?>(file.readText()) as? Map<*, *> ?: return emptyMap()
            root.entries.associate { (jar, cookies) ->
                jar.toString() to (cookies as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull(::cookie)
            }.filterValues { it.isNotEmpty() }
        } catch (_: IOException) {
            emptyMap()
        } catch (_: RuntimeException) {
            emptyMap()
        }
    }

    @Throws(IOException::class)
    fun write(jars: Map<String, List<StoredCookie>>) {
        val doc = jars.filterValues { it.isNotEmpty() }.toSortedMap().mapValues { (_, cookies) -> cookies.map(::map) }
        file.parent?.createDirectories()
        // Written aside and moved, so a crash halfway does not lose every cookie.
        val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
        temp.writeText(RequestYaml.yaml().dump(doc))
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun map(cookie: StoredCookie): Map<String, String> = buildMap {
        put("domain", cookie.domain)
        put("path", cookie.path)
        put("name", cookie.name)
        put("value", cookie.value)
        cookie.expires?.let { put("expires", it.toString()) }
        if (cookie.secure) put("secure", "true")
        if (cookie.httpOnly) put("http_only", "true")
    }

    private fun cookie(map: Map<*, *>): StoredCookie? {
        fun str(key: String) = map[key]?.toString().orEmpty()
        val name = str("name").ifEmpty { return null }
        return StoredCookie(
            domain = str("domain"),
            path = str("path").ifEmpty { "/" },
            name = name,
            value = str("value"),
            expires = str("expires").takeIf { it.isNotEmpty() }?.let { runCatching { Instant.parse(it) }.getOrNull() },
            secure = str("secure") == "true",
            httpOnly = str("http_only") == "true",
        )
    }
}
