package io.github.zangles.sendero.history

import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestYaml
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.random.Random

/** One sent request: what was sent, and the response (or why there was none). */
data class HistoryEntry(
    val id: String,
    val time: Instant,
    /** The request file, relative to the collection folder, with `/`; null if it was not in the collection. */
    val requestPath: String?,
    val environment: String?,
    /** The request as saved, with its `{{variables}}`: environment values (tokens) are not copied here. */
    val spec: RequestSpec,
    /** The final URL, with variables resolved. */
    val url: String,
    val status: Int?,
    val error: String?,
    val durationMs: Long,
    val responseHeaders: List<Pair<String, String>>,
    val bodySize: Long,
    /** The body was larger than [HistoryFiles.MAX_BODY] and only its start was kept. */
    val bodyTruncated: Boolean,
)

/**
 * The history on disk: per entry a small `<id>.yaml` and the response body as received in `<id>.body`.
 * Ids sort by time, so the newest entries are the last file names. Pure: no IDE dependencies.
 */
class HistoryFiles(private val dir: Path) {

    @Throws(IOException::class)
    fun add(entry: HistoryEntry, body: ByteArray, limit: Int): HistoryEntry {
        dir.createDirectories()
        val stored = entry.copy(id = newId(entry.time), bodySize = body.size.toLong(), bodyTruncated = body.size > MAX_BODY)
        Files.write(dir.resolve("${stored.id}.body"), if (stored.bodyTruncated) body.copyOf(MAX_BODY) else body)
        dir.resolve("${stored.id}.yaml").writeText(write(stored))
        trim(limit)
        return stored
    }

    /** Newest first. Entries that cannot be read are skipped. */
    fun list(): List<HistoryEntry> {
        if (!dir.isDirectory()) return emptyList()
        return entryFiles().sortedByDescending { it.name }.mapNotNull { file ->
            try {
                read(file.name.removeSuffix(".yaml"), file.readText())
            } catch (_: IOException) {
                null
            } catch (_: InvalidRequestFileException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }
    }

    @Throws(IOException::class)
    fun body(entry: HistoryEntry): ByteArray = dir.resolve("${entry.id}.body").let { if (it.exists()) it.readBytes() else ByteArray(0) }

    @Throws(IOException::class)
    fun delete(entry: HistoryEntry) = delete(entry.id)

    @Throws(IOException::class)
    fun clear() {
        if (dir.isDirectory()) entryFiles().forEach { delete(it.name.removeSuffix(".yaml")) }
    }

    /** Keeps the newest [limit] entries. */
    @Throws(IOException::class)
    fun trim(limit: Int) {
        if (!dir.isDirectory()) return
        entryFiles().sortedByDescending { it.name }.drop(limit.coerceAtLeast(0)).forEach { delete(it.name.removeSuffix(".yaml")) }
    }

    private fun delete(id: String) {
        dir.resolve("$id.yaml").deleteIfExists()
        dir.resolve("$id.body").deleteIfExists()
    }

    private fun entryFiles(): List<Path> = dir.listDirectoryEntries("*.yaml")

    private fun newId(time: Instant): String =
        ID_TIME.format(time) + "-" + Random.nextInt(0x10000).toString(16).padStart(4, '0')

    private fun write(entry: HistoryEntry): String {
        val doc = linkedMapOf<String, Any>("time" to entry.time.toString())
        entry.requestPath?.let { doc["request_path"] = it }
        entry.environment?.let { doc["environment"] = it }
        doc["url"] = entry.url
        entry.status?.let { doc["status"] = it.toString() }
        entry.error?.let { doc["error"] = it }
        doc["duration_ms"] = entry.durationMs.toString()
        doc["body_size"] = entry.bodySize.toString()
        if (entry.bodyTruncated) doc["body_truncated"] = "true"
        if (entry.responseHeaders.isNotEmpty()) doc["headers"] = entry.responseHeaders.map { (name, value) -> mapOf("name" to name, "value" to value) }
        doc["request"] = RequestYaml.write(entry.spec)
        return RequestYaml.yaml().dump(doc)
    }

    private fun read(id: String, text: String): HistoryEntry {
        val map = RequestYaml.parseMapping(text)
        fun str(key: String) = map[key]?.toString()
        val headers = (map["headers"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
            .map { it["name"]?.toString().orEmpty() to it["value"]?.toString().orEmpty() }
        return HistoryEntry(
            id = id,
            time = Instant.parse(str("time")),
            requestPath = str("request_path"),
            environment = str("environment"),
            spec = RequestYaml.read(str("request").orEmpty(), "Request"),
            url = str("url").orEmpty(),
            status = str("status")?.toIntOrNull(),
            error = str("error"),
            durationMs = str("duration_ms")?.toLongOrNull() ?: 0,
            responseHeaders = headers,
            bodySize = str("body_size")?.toLongOrNull() ?: 0,
            bodyTruncated = str("body_truncated") == "true",
        )
    }

    companion object {
        /** Larger bodies are kept cut: the history must not fill the disk. */
        const val MAX_BODY = 2 * 1024 * 1024

        private val ID_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC)
    }
}
