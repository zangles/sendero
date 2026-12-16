package io.github.zangles.sendero.history

import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant

class HistoryFilesTest {

    @TempDir
    lateinit var dir: Path

    private fun entry(name: String, second: Long, status: Int? = 200) = HistoryEntry(
        id = "",
        time = Instant.ofEpochSecond(1_800_000_000 + second),
        requestPath = "gateway/Tarjeta/$name.request.yaml",
        environment = "Local",
        spec = RequestSpec(name, "POST", "{{baseUrl}}/x", headers = listOf(KeyValue("Authorization", "Bearer {{token}}")), body = RequestBody(BodyType.JSON, "{\n  \"a\": 1\n}")),
        url = "http://gw.test/x",
        status = status,
        error = if (status == null) "Connection refused" else null,
        durationMs = 42,
        responseHeaders = listOf("Content-Type" to "application/json", "Set-Cookie" to "a=1", "Set-Cookie" to "b=2"),
        bodySize = 0,
        bodyTruncated = false,
    )

    @Test
    fun `entries come back newest first, as they were`() {
        val files = HistoryFiles(dir)
        files.add(entry("Uno", 1), "{\"ok\":1}".toByteArray(), limit = 10)
        val second = files.add(entry("Dos", 2, status = null), ByteArray(0), limit = 10)

        val list = files.list()
        assertEquals(listOf("Dos", "Uno"), list.map { it.spec.name })
        val uno = list[1]
        assertEquals(entry("Uno", 1).copy(id = uno.id, bodySize = 8), uno)
        assertArrayEquals("{\"ok\":1}".toByteArray(), files.body(uno))
        assertEquals("Connection refused", list[0].error)

        files.delete(second)
        assertEquals(listOf("Uno"), files.list().map { it.spec.name })
        files.clear()
        assertEquals(emptyList<HistoryEntry>(), files.list())
    }

    @Test
    fun `old entries go past the limit and large bodies are cut`() {
        val files = HistoryFiles(dir)
        (1..5L).forEach { files.add(entry("R$it", it), ByteArray(1), limit = 3) }
        assertEquals(listOf("R5", "R4", "R3"), files.list().map { it.spec.name })

        val big = files.add(entry("Big", 10), ByteArray(HistoryFiles.MAX_BODY + 10), limit = 3)
        assertTrue(big.bodyTruncated)
        assertEquals(HistoryFiles.MAX_BODY.toLong() + 10, files.list().first().bodySize)
        assertEquals(HistoryFiles.MAX_BODY, files.body(big).size)
    }
}
