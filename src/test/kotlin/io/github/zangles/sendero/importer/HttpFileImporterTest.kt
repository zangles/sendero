package io.github.zangles.sendero.importer

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class HttpFileImporterTest {

    @TempDir
    lateinit var dir: Path

    private fun file(name: String, text: String): Path = dir.resolve(name).also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    @Test
    fun `jetbrains http client file`() {
        val warnings = ImportWarnings()
        val parsed = HttpFileImporter.parse(
            """
            ### List invoices
            # Returns the invoices of a card.
            # Pages of 20.
            GET {{baseUrl}}/api/invoices?page=1
                &status=paid
            Accept: application/json
            Authorization: Bearer {{token}}

            ###
            # @name Create pre-invoice
            # @timeout 2 m
            POST {{baseUrl}}/api/card/pre-invoice HTTP/1.1
            Content-Type: application/json

            {
              "cardId": 3,
              "ref": "{{${'$'}random.uuid}}"
            }

            > {%
                client.global.set("id", response.body.id);
            %}

            ### Login
            POST https://gw.test/login
            Content-Type: application/x-www-form-urlencoded
            Authorization: Basic alice hunter2

            user=alice&pass=p%40ss

            ### Upload
            POST https://gw.test/upload
            Content-Type: multipart/form-data; boundary=x

            --x
            ###
            GRAPHQL https://gw.test/graphql

            { me { id } }
            """.trimIndent(),
            warnings,
        )
        val (list, create, login, upload) = parsed.requests
        assertEquals(4, parsed.requests.size) // the GraphQL one is left out

        assertEquals("List invoices", list.name)
        assertEquals("GET", list.method)
        assertEquals("{{baseUrl}}/api/invoices", list.url)
        assertEquals(listOf(KeyValue("page", "1"), KeyValue("status", "paid")), list.params)
        assertEquals(listOf(KeyValue("Accept", "application/json")), list.headers)
        assertEquals(RequestAuth(AuthType.BEARER, token = "{{token}}"), list.auth)
        assertEquals("Returns the invoices of a card.\nPages of 20.", list.docs)

        assertEquals("Create pre-invoice", create.name)
        assertEquals(120, create.timeoutSeconds)
        assertEquals(emptyList<KeyValue>(), create.headers) // the JSON body type sends it
        assertEquals(RequestBody(BodyType.JSON, "{\n  \"cardId\": 3,\n  \"ref\": \"{{\$uuid}}\"\n}"), create.body)

        assertEquals(RequestAuth(AuthType.BASIC, username = "alice", password = "hunter2"), login.auth)
        assertEquals(RequestBody(BodyType.FORM_URLENCODED, form = listOf(KeyValue("user", "alice"), KeyValue("pass", "p@ss"))), login.body)

        assertEquals(RequestBody(BodyType.MULTIPART), upload.body) // its only part has no name
        val text = warnings.toList().joinToString("\n")
        assertTrue("Response handler" in text && "Multipart" in text && "graphql" in text, text)
    }

    @Test
    fun `rest client file with variables, and the env files`() {
        file(
            "api/invoices.http",
            """
            @baseUrl = http://gw.test
            @version = v1

            # @name list
            GET {{baseUrl}}/{{version}}/invoices
            X-Request-Id: {{${'$'}guid}}
            X-When: {{${'$'}timestamp -1 d}}

            ###

            POST {{baseUrl}}/{{version}}/invoices
            Authorization: Bearer {{list.response.body.token}}

            {"total": 10}
            """,
        )
        file("api/sub/another.rest", "GET http://gw.test/ping")
        file(
            "api/http-client.env.json",
            """
            {
              "${'$'}shared": { "version": "v2" },
              "dev": { "baseUrl": "http://localhost:8000", "port": 8000 },
              "prod": { "baseUrl": "https://gw.example", "SSLConfiguration": { "verifyHostCertificate": true } }
            }
            """,
        )
        file("api/http-client.private.env.json", """{ "dev": { "token": "super-hunter2" } }""")

        val collection = CollectionImport.read(listOf(dir.resolve("api")))
        assertEquals("api", collection.name)
        assertEquals(".http", collection.source)
        assertEquals(listOf(listOf("invoices"), listOf("invoices"), listOf("sub", "another")), collection.requests.map { it.folders })

        val (list, create) = collection.requests.map { it.spec }
        assertEquals("list", list.name)
        assertEquals(listOf(KeyValue("X-Request-Id", "{{\$uuid}}"), KeyValue("X-When", "{{\$timestamp}}")), list.headers)
        assertEquals("POST", create.method)
        assertEquals(RequestBody(BodyType.JSON, "{\"total\": 10}"), create.body)
        assertEquals("{{list.response.body.token}}", create.auth.token)

        // $shared first, the environment's own values win; private values are secrets; file variables fill the gaps.
        assertEquals(
            listOf(
                Environment("dev", listOf(KeyValue("version", "v2"), KeyValue("baseUrl", "http://localhost:8000"), KeyValue("port", "8000"), KeyValue("token", "super-hunter2", secret = true))),
                Environment("prod", listOf(KeyValue("version", "v2"), KeyValue("baseUrl", "https://gw.example"))),
            ),
            collection.environments,
        )
        val text = collection.warnings.joinToString("\n")
        assertTrue("other responses" in text && "Arguments" in text, text)
        // Written to the collection without the secret value.
        val yaml = io.github.zangles.sendero.storage.EnvironmentYaml.write(collection.environments)
        assertTrue("super-hunter2" !in yaml && "secret: true" in yaml, yaml)
    }

    @Test
    fun `multipart and file bodies`() {
        val http = file(
            "api/upload.http",
            """
            ### Upload
            POST http://x.test/upload
            Content-Type: multipart/form-data; boundary=WebAppBoundary

            --WebAppBoundary
            Content-Disposition: form-data; name="firstName"

            Alice
            --WebAppBoundary
            Content-Disposition: form-data; name="photo"; filename="photo.jpg"
            Content-Type: image/jpeg

            < ./files/photo.jpg
            --WebAppBoundary--

            ### Binary
            PUT http://x.test/binary
            Content-Type: application/pdf

            < ../invoice.pdf

            ### Mixed
            POST http://x.test/mixed
            Content-Type: application/json

            {
              "a": 1
            }
            < ./other.json
            """,
        )
        val result = CollectionImport.read(listOf(http))
        val requests = result.requests.associate { it.spec.name to it.spec }
        val apiDir = dir.resolve("api").toString().replace('\\', '/')
        assertEquals(
            RequestBody(BodyType.MULTIPART, multipart = listOf(KeyValue("firstName", "Alice"), KeyValue("photo", "$apiDir/files/photo.jpg", file = true))),
            requests.getValue("Upload").body,
        )
        assertEquals(emptyList<KeyValue>(), requests.getValue("Upload").headers, "Sendero sets the multipart Content-Type")
        assertEquals(RequestBody(BodyType.FILE, file = dir.resolve("invoice.pdf").toString().replace('\\', '/')), requests.getValue("Binary").body)
        assertEquals(listOf(KeyValue("Content-Type", "application/pdf")), requests.getValue("Binary").headers)
        assertEquals(RequestBody(BodyType.JSON, "{\n  \"a\": 1\n}"), requests.getValue("Mixed").body)
        assertTrue(result.warnings.any { "Files inside a text body" in it }, result.warnings.toString())
    }

    @Test
    fun `file variables alone make an environment, and other files are refused`() {
        val single = file("single.http", "@host = http://a.test\n\nGET {{host}}/x")
        val collection = CollectionImport.read(listOf(single))
        assertEquals("single", collection.name)
        assertEquals(listOf(emptyList<String>()), collection.requests.map { it.folders })
        assertEquals("x", collection.requests.single().spec.name)
        assertEquals(listOf(Environment("File variables", listOf(KeyValue("host", "http://a.test")))), collection.environments)

        assertThrows<ImportException> { CollectionImport.read(listOf(file("notes.txt", "GET http://a.test"))) }
    }
}
