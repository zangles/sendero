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
        			"name": "Facturas",
        			"item": [
        				{
        					"name": "Ver factura",
        					"event": [ { "listen": "test", "script": { "exec": [ "pm.test('ok', () => {})" ] } } ],
        					"request": {
        						"method": "GET",
        						"header": [ { "key": "X-Id", "value": "{{${'$'}guid}}" }, { "key": "X-Off", "value": "1", "disabled": true } ],
        						"url": {
        							"raw": "{{baseUrl}}/facturas/:id?expand=items&debug=1",
        							"host": [ "{{baseUrl}}" ],
        							"path": [ "facturas", ":id" ],
        							"query": [ { "key": "expand", "value": "items" }, { "key": "debug", "value": "1", "disabled": true } ],
        							"variable": [ { "key": "id", "value": "42" } ]
        						}
        					}
        				},
        				{
        					"name": "Crear factura",
        					"request": {
        						"auth": { "type": "noauth" },
        						"method": "POST",
        						"header": [],
        						"body": { "mode": "raw", "raw": "{\"total\": 10}", "options": { "raw": { "language": "json" } } },
        						"url": "{{baseUrl}}/facturas"
        					}
        				}
        			]
        		},
        		{
        			"name": "Login",
        			"request": {
        				"auth": { "type": "basic", "basic": { "username": "ana", "password": "{{${'$'}randomPassword}}" } },
        				"method": "POST",
        				"body": { "mode": "urlencoded", "urlencoded": [ { "key": "grant", "value": "password" } ] },
        				"url": { "raw": "{{baseUrl}}/login" }
        			}
        		},
        		{
        			"name": "Subir",
        			"request": { "method": "POST", "body": { "mode": "formdata", "formdata": [] }, "url": "{{baseUrl}}/subir" }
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

        val ver = result.requests.single { it.spec.name == "Ver factura" }
        assertEquals(listOf("Facturas"), ver.folders)
        with(ver.spec) {
            assertEquals("{{baseUrl}}/facturas/42", url)
            assertEquals(listOf(KeyValue("expand", "items"), KeyValue("debug", "1", enabled = false)), params)
            assertEquals(listOf(KeyValue("X-Id", "{{${'$'}uuid}}"), KeyValue("X-Off", "1", enabled = false)), headers)
            assertEquals(RequestAuth(AuthType.BEARER, token = "{{token}}"), auth) // from the collection
        }
        val crear = result.requests.single { it.spec.name == "Crear factura" }.spec
        assertEquals(RequestAuth(), crear.auth)
        assertEquals(BodyType.JSON, crear.body.type)
        assertEquals("{{baseUrl}}/facturas", crear.url)

        val login = result.requests.single { it.spec.name == "Login" }
        assertEquals(emptyList<String>(), login.folders)
        assertEquals(RequestAuth(AuthType.BASIC, username = "ana", password = "{{${'$'}randomPassword}}"), login.spec.auth)
        assertEquals(listOf(KeyValue("grant", "password")), login.spec.body.form)
        assertEquals(BodyType.NONE, result.requests.single { it.spec.name == "Subir" }.spec.body.type)

        // Collection variables fill what the environment does not set.
        assertEquals(
            listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://gw.test"), KeyValue("token", "", secret = true), KeyValue("version", "2")))),
            result.environments,
        )
        val warnings = result.warnings.joinToString("\n")
        assertTrue("tests" in warnings && "formdata" in warnings && "randomPassword" in warnings && "token" in warnings, warnings)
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
