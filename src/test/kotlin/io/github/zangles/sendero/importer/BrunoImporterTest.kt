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
        file("Tarjeta/folder.yml", "info:\n  name: Tarjeta\n  type: folder\n  seq: 2\n\nrequest: {}")
        file(
            "Tarjeta/Crear.yml",
            """
            info:
              name: Crear prefacturacion
              type: http
              seq: 1
            http:
              method: post
              url: "{{baseUrl}}/api/tarjeta/:id/prefacturacion?debug=1"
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

              Body: `idTarjeta`.
            """,
        )
        file(
            "Admin/folder.yml",
            """
            info:
              name: Administración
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
                    value: ana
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
        val crear = collection.requests.single { it.spec.name == "Crear prefacturacion" }
        assertEquals(listOf("Tarjeta"), crear.folders)
        with(crear.spec) {
            assertEquals("POST", method)
            assertEquals("{{baseUrl}}/api/tarjeta/3/prefacturacion", url)
            assertEquals(listOf(KeyValue("debug", "1"), KeyValue("verbose", "true", enabled = false)), params)
            // Collection headers first, the request's own win by name.
            assertEquals(listOf(KeyValue("Accept", "application/json"), KeyValue("X-Trace", "request")), headers)
            assertEquals(RequestAuth(AuthType.BEARER, token = "{{apiToken}}"), auth)
            assertEquals(RequestBody(BodyType.JSON, "{\n  \"id\": 3\n}"), body)
            assertEquals("Creates the **pre-invoice**.\n\nBody: `idTarjeta`.", docs)
            assertEquals(3, timeoutSeconds) // 2500 ms, rounded up
        }
        val login = collection.requests.single { it.spec.name == "Login" }
        assertEquals(listOf("Administración"), login.folders)
        assertEquals(RequestAuth(AuthType.BASIC, username = "admin", password = "{{password}}"), login.spec.auth)
        assertEquals(listOf(KeyValue("user", "ana")), login.spec.body.form)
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
        file("Users/folder.bru", "meta {\n  name: Usuarios\n}\n")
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
                "name": "Ana",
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
              username: ana
              password: secreto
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
        assertEquals(listOf("Usuarios"), create.folders)
        assertEquals(RequestAuth(), create.spec.auth)
        assertEquals("Creates a user.", create.spec.docs)
        assertEquals("{\n  \"name\": \"Ana\",\n  \"tags\": [\"a\"]\n}", create.spec.body.content)

        val login = collection.requests.single { it.spec.name == "Login" }.spec
        assertEquals(RequestAuth(AuthType.BASIC, username = "ana", password = "secreto"), login.auth)
        assertEquals(listOf(KeyValue("grant", "password"), KeyValue("scope", "all", enabled = false)), login.body.form)

        assertEquals(
            listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://localhost"), KeyValue("old", "x", enabled = false), KeyValue("token", "", secret = true)))),
            collection.environments,
        )
        assertTrue(collection.warnings.any { "token" in it } && collection.warnings.any { "Scripts" in it }, collection.warnings.toString())
    }

    @Test
    fun `what was chosen decides the importer`() {
        file("opencollection.yml", "info:\n  name: x\n")
        assertEquals("Bruno", CollectionImport.read(listOf(dir.resolve("opencollection.yml"))).source)
        assertEquals("Bruno", CollectionImport.read(listOf(dir)).source)
        assertThrows<ImportException> { CollectionImport.read(listOf(dir.resolve("environments").also { it.createDirectories() })) }
    }
}
