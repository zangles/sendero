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

class BrunoImporterTest {

    @TempDir
    lateinit var dir: Path

    private fun file(path: String, text: String) {
        val target = dir.resolve(path)
        target.parent.createDirectories()
        target.writeText(text.trimIndent() + "\n")
    }

    @Test
    fun `yaml collection`() {
        file(
            "opencollection.yml",
            """
            opencollection: 1.0.0
            info:
              name: gateway
            request:
              headers:
                - name: Accept
                  value: application/json
                - name: X-Trace
                  value: collection
            """,
        )
        file("Card/folder.yml", "info:\n  name: Card\n  type: folder\n  seq: 2\n\nrequest: {}")
        file(
            "Card/Create.yml",
            """
            info:
              name: Create pre-invoice
              type: http
              seq: 1
            http:
              method: post
              url: "{{baseUrl}}/api/card/:id/pre-invoice?debug=1"
              params:
                - name: debug
                  value: "1"
                  type: query
                - name: verbose
                  value: "true"
                  type: query
                  disabled: true
                - name: id
                  value: "3"
                  type: path
              headers:
                - name: X-Trace
                  value: request
              auth:
                type: bearer
                token: "{{apiToken}}"
              body:
                type: json
                data: |-
                  {
                    "id": 3
                  }
            settings:
              encodeUrl: true
              timeout: 2500
            docs: |-
              Creates the **pre-invoice**.

              Body: `cardId`.
            """,
        )
        file(
            "Admin/folder.yml",
            """
            info:
              name: Administration
              type: folder
            request:
              auth:
                type: basic
                username: admin
                password: "{{password}}"
            """,
        )
        file(
            "Admin/Login.yml",
            """
            info:
              name: Login
              type: http
            http:
              method: POST
              url: "{{baseUrl}}/login"
              auth: inherit
              body:
                type: form-urlencoded
                data:
                  - name: user
                    value: alice
            runtime:
              scripts:
                - type: after-response
                  code: bru.setVar("token", res.body.token)
            """,
        )
        file("Admin/Socket.yml", "info:\n  name: Socket\n  type: websocket\n")
        file(
            "environments/Local.yml",
            """
            name: Local
            variables:
              - name: baseUrl
                value: http://gw.test
              - secret: true
                name: apiToken
                description: ""
            """,
        )

        val collection = BrunoImporter.import(dir)
        assertEquals("gateway", collection.name)
        val create = collection.requests.single { it.spec.name == "Create pre-invoice" }
        assertEquals(listOf("Card"), create.folders)
        with(create.spec) {
            assertEquals("POST", method)
            assertEquals("{{baseUrl}}/api/card/3/pre-invoice", url)
            assertEquals(listOf(KeyValue("debug", "1"), KeyValue("verbose", "true", enabled = false)), params)
            // Collection headers first, the request's own win by name.
            assertEquals(listOf(KeyValue("Accept", "application/json"), KeyValue("X-Trace", "request")), headers)
            assertEquals(RequestAuth(AuthType.BEARER, token = "{{apiToken}}"), auth)
            assertEquals(RequestBody(BodyType.JSON, "{\n  \"id\": 3\n}"), body)
            assertEquals("Creates the **pre-invoice**.\n\nBody: `cardId`.", docs)
            assertEquals(3, timeoutSeconds) // 2500 ms, rounded up
        }
        val login = collection.requests.single { it.spec.name == "Login" }
        assertEquals(listOf("Administration"), login.folders)
        assertEquals(RequestAuth(AuthType.BASIC, username = "admin", password = "{{password}}"), login.spec.auth)
        assertEquals(listOf(KeyValue("user", "alice")), login.spec.body.form)
        assertEquals(2, collection.requests.size) // the websocket one is left out

        assertEquals(listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://gw.test"), KeyValue("apiToken", "", secret = true)))), collection.environments)
        val warnings = collection.warnings.joinToString("\n")
        assertTrue("apiToken" in warnings && "websocket" in warnings && "Scripts" in warnings, warnings)
    }

    @Test
    fun `classic bru collection`() {
        file("bruno.json", """{ "version": "1", "name": "Classic", "type": "collection" }""")
        file(
            "collection.bru",
            """
            headers {
              Accept: application/json
            }

            auth {
              mode: bearer
            }

            auth:bearer {
              token: {{token}}
            }
            """,
        )
        file("Users/folder.bru", "meta {\n  name: Users\n}\n")
        file(
            "Users/Get user.bru",
            """
            meta {
              name: Get user
              type: http
              seq: 1
            }

            get {
              url: {{baseUrl}}/users/:id?page=1
              body: none
              auth: inherit
            }

            params:query {
              page: 1
              ~limit: 10
            }

            params:path {
              id: 7
            }

            headers {
              ~X-Debug: 1
            }
            """,
        )
        file(
            "Users/Create user.bru",
            """
            meta {
              name: Create user
              type: http
            }

            post {
              url: {{baseUrl}}/users
              body: json
              auth: none
            }

            body:json {
              {
                "name": "Alice",
                "tags": ["a"]
              }
            }

            docs {
              Creates a user.
            }
            """,
        )
        file(
            "Users/Login.bru",
            """
            meta {
              name: Login
            }

            post {
              url: {{baseUrl}}/login
              body: formUrlEncoded
              auth: basic
            }

            auth:basic {
              username: alice
              password: hunter2
            }

            body:form-urlencoded {
              grant: password
              ~scope: all
            }

            script:post-response {
              bru.setVar("token", res.body.token);
            }
            """,
        )
        file(
            "environments/Local.bru",
            """
            vars {
              baseUrl: http://localhost
              ~old: x
            }
            vars:secret [
              token
            ]
            """,
        )

        val collection = BrunoImporter.import(dir)
        assertEquals("Classic", collection.name)
        val get = collection.requests.single { it.spec.name == "Get user" }.spec
        assertEquals("{{baseUrl}}/users/7", get.url)
        assertEquals(listOf(KeyValue("page", "1"), KeyValue("limit", "10", enabled = false)), get.params)
        assertEquals(listOf(KeyValue("Accept", "application/json"), KeyValue("X-Debug", "1", enabled = false)), get.headers)
        assertEquals(RequestAuth(AuthType.BEARER, token = "{{token}}"), get.auth)

        val create = collection.requests.single { it.spec.name == "Create user" }
        assertEquals(listOf("Users"), create.folders)
        assertEquals(RequestAuth(), create.spec.auth)
        assertEquals("Creates a user.", create.spec.docs)
        assertEquals("{\n  \"name\": \"Alice\",\n  \"tags\": [\"a\"]\n}", create.spec.body.content)

        val login = collection.requests.single { it.spec.name == "Login" }.spec
        assertEquals(RequestAuth(AuthType.BASIC, username = "alice", password = "hunter2"), login.auth)
        assertEquals(listOf(KeyValue("grant", "password"), KeyValue("scope", "all", enabled = false)), login.body.form)

        assertEquals(
            listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://localhost"), KeyValue("old", "x", enabled = false), KeyValue("token", "", secret = true)))),
            collection.environments,
        )
        assertTrue(collection.warnings.any { "token" in it } && collection.warnings.any { "Scripts" in it }, collection.warnings.toString())
    }

    @Test
    fun `multipart and file bodies, with paths from the collection folder`() {
        val base = dir.toString().replace('\\', '/')
        file("bruno.json", """{ "version": "1", "name": "Attachments", "type": "collection" }""")
        file(
            "Upload.bru",
            """
            meta {
              name: Upload
              type: http
            }

            post {
              url: http://x.test/upload
              body: multipartForm
              auth: none
            }

            body:multipart-form {
              firstName: Alice
              photo: @file(files/photo.jpg)
              ~docs: @file(a.pdf|sub/b.pdf)
            }
            """,
        )
        file(
            "Binary.bru",
            """
            meta {
              name: Binary
              type: http
            }

            put {
              url: http://x.test/binary
              body: file
              auth: none
            }

            body:file {
              ~file: @file(other.bin)
              file: @file(files/data.bin) @contentType(application/octet-stream)
            }
            """,
        )
        val classic = BrunoImporter.import(dir).requests.associateBy { it.spec.name }
        assertEquals(
            RequestBody(
                BodyType.MULTIPART,
                multipart = listOf(
                    KeyValue("firstName", "Alice"),
                    KeyValue("photo", "$base/files/photo.jpg", file = true),
                    KeyValue("docs", "$base/a.pdf", enabled = false, file = true),
                    KeyValue("docs", "$base/sub/b.pdf", enabled = false, file = true),
                ),
            ),
            classic.getValue("Upload").spec.body,
        )
        assertEquals(RequestBody(BodyType.FILE, file = "$base/files/data.bin"), classic.getValue("Binary").spec.body)

        val yamlDir = dir.resolve("yaml")
        file("yaml/opencollection.yml", "opencollection: 1.0.0\ninfo:\n  name: y")
        file(
            "yaml/Upload.yml",
            """
            info:
              name: Upload
              type: http
            http:
              method: post
              url: http://x.test/upload
              body:
                type: multipart-form
                data:
                  - name: firstName
                    type: text
                    value: Alice
                  - name: photos
                    type: file
                    value:
                      - files/a.jpg
                      - /abs/b.jpg
            """,
        )
        file(
            "yaml/Binary.yml",
            """
            info:
              name: Binary
              type: http
            http:
              method: put
              url: http://x.test/binary
              body:
                type: file
                data:
                  - filePath: other.bin
                    selected: false
                  - filePath: files/data.bin
                    contentType: application/octet-stream
                    selected: true
            """,
        )
        val yaml = BrunoImporter.import(yamlDir).requests.associateBy { it.spec.name }
        val yamlBase = yamlDir.toString().replace('\\', '/')
        assertEquals(
            listOf(
                KeyValue("firstName", "Alice"),
                KeyValue("photos", "$yamlBase/files/a.jpg", file = true),
                KeyValue("photos", yamlDir.resolve("/abs/b.jpg").normalize().toString().replace('\\', '/'), file = true),
            ),
            yaml.getValue("Upload").spec.body.multipart,
        )
        assertEquals(RequestBody(BodyType.FILE, file = "$yamlBase/files/data.bin"), yaml.getValue("Binary").spec.body)
    }

    @Test
    fun `what was chosen decides the importer`() {
        file("opencollection.yml", "info:\n  name: x\n")
        assertEquals("Bruno", CollectionImport.read(listOf(dir.resolve("opencollection.yml"))).source)
        assertEquals("Bruno", CollectionImport.read(listOf(dir)).source)
        assertThrows<ImportException> { CollectionImport.read(listOf(dir.resolve("environments").also { it.createDirectories() })) }
    }
}
