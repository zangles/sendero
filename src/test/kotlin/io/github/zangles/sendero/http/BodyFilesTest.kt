package io.github.zangles.sendero.http

import com.sun.net.httpserver.HttpServer
import io.github.zangles.sendero.importer.CurlParser
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.storage.RequestYaml
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Files in request bodies: multipart fields and file bodies, sent for real, saved and exported. */
class BodyFilesTest {

    @TempDir
    lateinit var dir: Path

    private lateinit var server: HttpServer
    private val sender = RequestSender(RequestSender.newClient())
    private val base get() = "http://127.0.0.1:${server.address.port}"

    /** What the server got: Content-Type and raw body. */
    private var receivedType = ""
    private var receivedBody = ByteArray(0)

    // Bytes that are not valid UTF-8: they must arrive untouched.
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 1, 2, 0xFF.toByte(), 0xFE.toByte())

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/upload") { exchange ->
            receivedType = exchange.requestHeaders.getFirst("Content-Type").orEmpty()
            receivedBody = exchange.requestBody.readBytes()
            exchange.sendResponseHeaders(204, -1)
            exchange.close()
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private fun send(spec: RequestSpec, baseDir: Path? = dir) =
        sender.send(spec, mapOf("folder" to dir.toString().replace('\\', '/')), baseDir = baseDir).result.get(10, TimeUnit.SECONDS)

    @Test
    fun `multipart sends text and file fields`() {
        Files.createDirectories(dir.resolve("files"))
        Files.write(dir.resolve("files/logo.png"), png)
        Files.writeString(dir.resolve("notes.txt"), "naïve café")
        val spec = RequestSpec(
            name = "t",
            method = "POST",
            url = "$base/upload",
            headers = listOf(KeyValue("Content-Type", "application/json")),
            body = RequestBody(
                BodyType.MULTIPART,
                multipart = listOf(
                    KeyValue("description", "Invoice \"March\""),
                    KeyValue("logo", "files/logo.png", file = true),
                    KeyValue("notes", "{{folder}}/notes.txt", file = true),
                    KeyValue("skipped", "x", enabled = false),
                ),
            ),
        )
        val response = send(spec)
        assertEquals(204, response.statusCode)
        assertTrue(response.warnings.any { "multipart/form-data" in it }, "the JSON Content-Type was replaced: ${response.warnings}")

        val boundary = receivedType.substringAfter("multipart/form-data; boundary=", "")
        assertTrue(boundary.isNotEmpty(), receivedType)
        val text = String(receivedBody, Charsets.ISO_8859_1)
        val parts = text.split("--$boundary").drop(1)
        assertEquals("--\r\n", parts.last(), "closing boundary")
        assertEquals(4, parts.size, "three fields and the end")
        assertEquals("\r\nContent-Disposition: form-data; name=\"description\"\r\n\r\nInvoice \"March\"\r\n", parts[0])
        assertTrue(parts[1].startsWith("\r\nContent-Disposition: form-data; name=\"logo\"; filename=\"logo.png\"\r\nContent-Type: image/png\r\n\r\n"), parts[1])
        val logo = parts[1].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
        assertArrayEquals(png, logo)
        assertTrue(parts[2].contains("name=\"notes\"; filename=\"notes.txt\"\r\nContent-Type: text/plain"), parts[2])
        assertEquals("naïve café", parts[2].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1).toString(Charsets.UTF_8))
    }

    @Test
    fun `a file body is sent as it is, with its content type`() {
        Files.write(dir.resolve("logo.png"), png)
        send(RequestSpec(name = "t", method = "PUT", url = "$base/upload", body = RequestBody(BodyType.FILE, file = "logo.png")))
        assertEquals("image/png", receivedType)
        assertArrayEquals(png, receivedBody)

        // A Content-Type header of the request wins.
        send(RequestSpec(name = "t", method = "PUT", url = "$base/upload", headers = listOf(KeyValue("Content-Type", "application/x-thing")), body = RequestBody(BodyType.FILE, file = "logo.png")))
        assertEquals("application/x-thing", receivedType)
    }

    @Test
    fun `missing files and paths are reported before sending`() {
        fun error(body: RequestBody, baseDir: Path? = dir) =
            assertThrows<RequestBuildException> { send(RequestSpec(name = "t", method = "POST", url = "$base/upload", body = body), baseDir) }.message
        assertEquals("File not found: ${dir.resolve("nope.pdf")}", error(RequestBody(BodyType.FILE, file = "nope.pdf")))
        assertEquals("Choose a file to send", error(RequestBody(BodyType.FILE)))
        assertEquals("Cannot tell where the relative path a.pdf starts", error(RequestBody(BodyType.FILE, file = "a.pdf"), baseDir = null))
        assertEquals(
            "File not found: ${dir.resolve("gone.png")}",
            error(RequestBody(BodyType.MULTIPART, multipart = listOf(KeyValue("f", "gone.png", file = true)))),
        )
        val undefined = error(RequestBody(BodyType.FILE, file = "{{nope}}/a.pdf"))
        assertTrue(undefined!!.startsWith("Undefined variables: {{nope}}"), undefined)
    }

    @Test
    fun `paths are saved relative inside the collection and absolute outside`() {
        val collection = dir.resolve("collection")
        val requestDir = collection.resolve("Gateway/Invoices")
        assertEquals("../files/a.pdf", BodyFiles.pathToStore(collection.resolve("Gateway/files/a.pdf"), requestDir, collection))
        assertEquals("a.pdf", BodyFiles.pathToStore(requestDir.resolve("a.pdf"), requestDir, collection))
        val outside = dir.resolve("Downloads/b.pdf")
        assertEquals(outside.toString().replace('\\', '/'), BodyFiles.pathToStore(outside, requestDir, collection))

        Files.writeString(dir.resolve("home.txt"), "x")
        assertEquals(dir.resolve("home.txt"), BodyFiles.resolve(dir.resolve("home.txt").toString(), null))
        val home = Path.of(System.getProperty("user.home"))
        assertEquals(home.resolve("x.txt").normalize(), assertThrows<RequestBuildException> { BodyFiles.resolve("~/x.txt", null) }.message!!.let {
            Path.of(it.removePrefix("File not found: "))
        })
        assertEquals("application/octet-stream", BodyFiles.contentType(dir.resolve("file.unknownext")))
    }

    @Test
    fun `saved in the request file and back`() {
        val spec = RequestSpec(
            name = "Upload",
            method = "POST",
            url = "http://x.test/upload",
            body = RequestBody(
                BodyType.MULTIPART,
                content = "{}",
                multipart = listOf(KeyValue("name", "Alice"), KeyValue("photo", "../files/alice.jpg", file = true), KeyValue("old", "x.pdf", enabled = false, file = true)),
                file = "C:/Users/x/body.bin",
            ),
        )
        val yaml = RequestYaml.write(spec)
        assertTrue(
            yaml.contains(
                """
                |  multipart:
                |    - key: name
                |      value: Alice
                |    - key: photo
                |      value: ../files/alice.jpg
                |      type: file
                |    - key: old
                |      value: x.pdf
                |      enabled: false
                |      type: file
                |  file: C:/Users/x/body.bin
                """.trimMargin(),
            ),
            yaml,
        )
        assertEquals(spec, RequestYaml.read(yaml, "x"))
        assertEquals(RequestBody(BodyType.FILE, file = "a.png"), RequestYaml.read(RequestYaml.write(RequestSpec("t", body = RequestBody(BodyType.FILE, file = "a.png"))), "t").body)
    }

    @Test
    fun `copy as curl and import it back`() {
        Files.write(dir.resolve("logo.png"), png)
        val path = dir.resolve("logo.png").toString().replace('\\', '/')
        val spec = RequestSpec(
            name = "upload",
            method = "POST",
            url = "http://x.test/upload",
            headers = listOf(KeyValue("Content-Type", "multipart/form-data")),
            body = RequestBody(BodyType.MULTIPART, multipart = listOf(KeyValue("name", "it's @me"), KeyValue("logo", "logo.png", file = true))),
        )
        val curl = CurlExport.toCurl(spec, dir)
        assertEquals(
            """
            curl 'http://x.test/upload' \
              --form-string 'name=it'\''s @me' \
              -F 'logo=@"$path"'
            """.trimIndent(),
            curl,
        )
        val imported = CurlParser.parse(curl).spec
        assertEquals("POST", imported.method)
        assertEquals(listOf(KeyValue("name", "it's @me"), KeyValue("logo", path, file = true)), imported.body.multipart)
        assertEquals(emptyList<KeyValue>(), imported.headers)

        val fileCurl = CurlExport.toCurl(spec.copy(method = "PUT", headers = emptyList(), body = RequestBody(BodyType.FILE, file = "logo.png")), dir)
        assertEquals(
            """
            curl -X PUT 'http://x.test/upload' \
              -H 'Content-Type: image/png' \
              --data-binary '@$path'
            """.trimIndent(),
            fileCurl,
        )
        assertEquals(RequestBody(BodyType.FILE, file = path), CurlParser.parse(fileCurl).spec.body)
    }

    @Test
    fun `curl -F variants and -T`() {
        val imported = CurlParser.parse(
            """curl https://x.test/u -F 'a=1' -F 'doc=@"C:/My Files/a;b.pdf";type=application/pdf' -F 'raw=<body.json' -F "plain=@x.txt;filename=y.txt" -H 'Content-Type: multipart/form-data; boundary=zzz'""",
        )
        assertEquals(
            listOf(KeyValue("a", "1"), KeyValue("doc", "C:/My Files/a;b.pdf", file = true), KeyValue("raw", "body.json", file = true), KeyValue("plain", "x.txt", file = true)),
            imported.spec.body.multipart,
        )
        assertEquals("POST", imported.spec.method)
        assertEquals(emptyList<KeyValue>(), imported.spec.headers, "the multipart Content-Type is set when sending")
        assertTrue(imported.warnings.any { "raw=<file" in it }, imported.warnings.toString())

        val upload = CurlParser.parse("curl -T ./photo.jpg https://x.test/photos/1").spec
        assertEquals("PUT", upload.method)
        assertEquals(RequestBody(BodyType.FILE, file = "./photo.jpg"), upload.body)
    }
}
