package io.github.zangles.sendero.importer

import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

class PostmanImporterTest {

    @TempDir
    lateinit var dir: Path

    private fun json(name: String, text: String): Path = dir.resolve(name).also { it.writeText(text) }

    // Postman exports indent with tabs.
    private val collection = """
        {
        	"info": { "name": "Gateway", "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json" },
        	"auth": { "type": "bearer", "bearer": [ { "key": "token", "value": "{{token}}", "type": "string" } ] },
        	"variable": [ { "key": "baseUrl", "value": "http://localhost" }, { "key": "version", "value": 2 } ],
        	"item": [
        		{
        			"name": "Invoices",
        			"item": [
        				{
        					"name": "View invoice",
        					"event": [ { "listen": "test", "script": { "exec": [ "pm.test('ok', () => {})" ] } } ],
        					"request": {
        						"method": "GET",
        						"header": [ { "key": "X-Id", "value": "{{${'$'}guid}}" }, { "key": "X-Off", "value": "1", "disabled": true } ],
        						"url": {
        							"raw": "{{baseUrl}}/invoices/:id?expand=items&debug=1",
        							"host": [ "{{baseUrl}}" ],
        							"path": [ "invoices", ":id" ],
        							"query": [ { "key": "expand", "value": "items" }, { "key": "debug", "value": "1", "disabled": true } ],
        							"variable": [ { "key": "id", "value": "42" } ]
        						}
        					}
        				},
        				{
        					"name": "Create invoice",
        					"request": {
        						"auth": { "type": "noauth" },
        						"method": "POST",
        						"header": [],
        						"body": { "mode": "raw", "raw": "{\"total\": 10}", "options": { "raw": { "language": "json" } } },
        						"url": "{{baseUrl}}/invoices"
        					}
        				}
        			]
        		},
        		{
        			"name": "Login",
        			"request": {
        				"auth": { "type": "basic", "basic": { "username": "alice", "password": "{{${'$'}randomPassword}}" } },
        				"method": "POST",
        				"body": { "mode": "urlencoded", "urlencoded": [ { "key": "grant", "value": "password" } ] },
        				"url": { "raw": "{{baseUrl}}/login" }
        			}
        		},
        		{
        			"name": "Upload",
        			"request": { "method": "POST", "body": { "mode": "formdata", "formdata": [ { "key": "firstName", "value": "Alice", "type": "text" }, { "key": "photo", "type": "file", "src": "/home/alice/photo.jpg" }, { "key": "docs[]", "type": "file", "src": ["a.pdf", "sub/b.pdf"], "disabled": true }, { "key": "empty", "type": "file", "src": null } ] }, "url": "{{baseUrl}}/upload" }
        		}
        	]
        }
    """.trimIndent()

    @Test
    fun `collection with folders, inherited auth and environments`() {
        val env = json(
            "local.postman_environment.json",
            """{ "name": "Local", "values": [ { "key": "baseUrl", "value": "http://gw.test", "enabled": true }, { "key": "token", "value": "", "type": "secret", "enabled": true } ], "_postman_variable_scope": "environment" }""",
        )
        val result = PostmanImporter.import(listOf(json("gateway.postman_collection.json", collection), env))
        assertEquals("Gateway", result.name)

        val view = result.requests.single { it.spec.name == "View invoice" }
        assertEquals(listOf("Invoices"), view.folders)
        with(view.spec) {
            assertEquals("{{baseUrl}}/invoices/42", url)
            assertEquals(listOf(KeyValue("expand", "items"), KeyValue("debug", "1", enabled = false)), params)
            assertEquals(listOf(KeyValue("X-Id", "{{${'$'}uuid}}"), KeyValue("X-Off", "1", enabled = false)), headers)
            assertEquals(RequestAuth(AuthType.BEARER, token = "{{token}}"), auth) // from the collection
        }
        val create = result.requests.single { it.spec.name == "Create invoice" }.spec
        assertEquals(RequestAuth(), create.auth)
        assertEquals(BodyType.JSON, create.body.type)
        assertEquals("{{baseUrl}}/invoices", create.url)

        val login = result.requests.single { it.spec.name == "Login" }
        assertEquals(emptyList<String>(), login.folders)
        assertEquals(RequestAuth(AuthType.BASIC, username = "alice", password = "{{${'$'}randomPassword}}"), login.spec.auth)
        assertEquals(listOf(KeyValue("grant", "password")), login.spec.body.form)
        val base = dir.toString().replace('\\', '/')
        assertEquals(
            listOf(
                KeyValue("firstName", "Alice"),
                // Absolute on Linux and macOS; on Windows, from the root of the drive.
                KeyValue("photo", dir.resolve("/home/alice/photo.jpg").normalize().toString().replace('\\', '/'), file = true),
                KeyValue("docs[]", "$base/a.pdf", enabled = false, file = true),
                KeyValue("docs[]", "$base/sub/b.pdf", enabled = false, file = true),
                KeyValue("empty", "", file = true),
            ),
            result.requests.single { it.spec.name == "Upload" }.spec.body.multipart,
        )

        // Collection variables fill what the environment does not set.
        assertEquals(
            listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://gw.test"), KeyValue("token", "", secret = true), KeyValue("version", "2")))),
            result.environments,
        )
        val warnings = result.warnings.joinToString("\n")
        assertTrue("tests" in warnings && "File fields without a file" in warnings && "randomPassword" in warnings && "token" in warnings, warnings)
    }

    @Test
    fun `collection variables become an environment when none comes along`() {
        val result = PostmanImporter.import(listOf(json("c.json", collection)))
        assertEquals(listOf(Environment("Collection variables", listOf(KeyValue("baseUrl", "http://localhost"), KeyValue("version", "2")))), result.environments)
    }

    @Test
    fun `wrong files`() {
        assertThrows<ImportException> { PostmanImporter.import(listOf(json("env.json", """{ "name": "x", "values": [] }"""))) }
        assertThrows<ImportException> { PostmanImporter.import(listOf(json("v1.json", """{ "id": "1", "order": [], "requests": [] }"""))) }
        assertThrows<ImportException> { PostmanImporter.import(listOf(json("bad.json", "{ nope"))) }
    }
}
