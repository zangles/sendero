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
            ### Listar facturas
            # Devuelve las facturas de una tarjeta.
            # Pagina de a 20.
            GET {{baseUrl}}/api/facturas?page=1
                &estado=pagada
            Accept: application/json
            Authorization: Bearer {{token}}

            ###
            # @name Crear prefacturación
            # @timeout 2 m
            POST {{baseUrl}}/api/tarjeta/prefacturacion HTTP/1.1
            Content-Type: application/json

            {
              "idTarjeta": 3,
              "ref": "{{${'$'}random.uuid}}"
            }

            > {%
                client.global.set("id", response.body.id);
            %}

            ### Login
            POST https://gw.test/login
            Content-Type: application/x-www-form-urlencoded
            Authorization: Basic ana secreto

            user=ana&pass=p%40ss

            ### Subir
            POST https://gw.test/upload
            Content-Type: multipart/form-data; boundary=x

            --x
            ###
            GRAPHQL https://gw.test/graphql

            { me { id } }
            """.trimIndent(),
            warnings,
        )
        val (listar, crear, login, subir) = parsed.requests
        assertEquals(4, parsed.requests.size) // the GraphQL one is left out

        assertEquals("Listar facturas", listar.name)
        assertEquals("GET", listar.method)
        assertEquals("{{baseUrl}}/api/facturas", listar.url)
        assertEquals(listOf(KeyValue("page", "1"), KeyValue("estado", "pagada")), listar.params)
        assertEquals(listOf(KeyValue("Accept", "application/json")), listar.headers)
        assertEquals(RequestAuth(AuthType.BEARER, token = "{{token}}"), listar.auth)
        assertEquals("Devuelve las facturas de una tarjeta.\nPagina de a 20.", listar.docs)

        assertEquals("Crear prefacturación", crear.name)
        assertEquals(120, crear.timeoutSeconds)
        assertEquals(emptyList<KeyValue>(), crear.headers) // the JSON body type sends it
        assertEquals(RequestBody(BodyType.JSON, "{\n  \"idTarjeta\": 3,\n  \"ref\": \"{{\$uuid}}\"\n}"), crear.body)

        assertEquals(RequestAuth(AuthType.BASIC, username = "ana", password = "secreto"), login.auth)
        assertEquals(RequestBody(BodyType.FORM_URLENCODED, form = listOf(KeyValue("user", "ana"), KeyValue("pass", "p@ss"))), login.body)

        assertEquals(RequestBody(), subir.body)
        val text = warnings.toList().joinToString("\n")
        assertTrue("Response handler" in text && "Multipart" in text && "graphql" in text, text)
    }

    @Test
    fun `rest client file with variables, and the env files`() {
        file(
            "api/facturas.http",
            """
            @baseUrl = http://gw.test
            @version = v1

            # @name listar
            GET {{baseUrl}}/{{version}}/facturas
            X-Request-Id: {{${'$'}guid}}
            X-When: {{${'$'}timestamp -1 d}}

            ###

            POST {{baseUrl}}/{{version}}/facturas
            Authorization: Bearer {{listar.response.body.token}}

            {"total": 10}
            """,
        )
        file("api/sub/otra.rest", "GET http://gw.test/ping")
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
        file("api/http-client.private.env.json", """{ "dev": { "token": "super-secreto" } }""")

        val collection = CollectionImport.read(listOf(dir.resolve("api")))
        assertEquals("api", collection.name)
        assertEquals(".http", collection.source)
        assertEquals(listOf(listOf("facturas"), listOf("facturas"), listOf("sub", "otra")), collection.requests.map { it.folders })

        val (listar, crear) = collection.requests.map { it.spec }
        assertEquals("listar", listar.name)
        assertEquals(listOf(KeyValue("X-Request-Id", "{{\$uuid}}"), KeyValue("X-When", "{{\$timestamp}}")), listar.headers)
        assertEquals("POST", crear.method)
        assertEquals(RequestBody(BodyType.JSON, "{\"total\": 10}"), crear.body)
        assertEquals("{{listar.response.body.token}}", crear.auth.token)

        // $shared first, the environment's own values win; private values are secrets; file variables fill the gaps.
        assertEquals(
            listOf(
                Environment("dev", listOf(KeyValue("version", "v2"), KeyValue("baseUrl", "http://localhost:8000"), KeyValue("port", "8000"), KeyValue("token", "super-secreto", secret = true))),
                Environment("prod", listOf(KeyValue("version", "v2"), KeyValue("baseUrl", "https://gw.example"))),
            ),
            collection.environments,
        )
        val text = collection.warnings.joinToString("\n")
        assertTrue("other responses" in text && "Arguments" in text, text)
        // Written to the collection without the secret value.
        val yaml = io.github.zangles.sendero.storage.EnvironmentYaml.write(collection.environments)
        assertTrue("super-secreto" !in yaml && "secret: true" in yaml, yaml)
    }

    @Test
    fun `file variables alone make an environment, and other files are refused`() {
        val single = file("solo.http", "@host = http://a.test\n\nGET {{host}}/x")
        val collection = CollectionImport.read(listOf(single))
        assertEquals("solo", collection.name)
        assertEquals(listOf(emptyList<String>()), collection.requests.map { it.folders })
        assertEquals("x", collection.requests.single().spec.name)
        assertEquals(listOf(Environment("File variables", listOf(KeyValue("host", "http://a.test")))), collection.environments)

        assertThrows<ImportException> { CollectionImport.read(listOf(file("notas.txt", "GET http://a.test"))) }
    }
}
