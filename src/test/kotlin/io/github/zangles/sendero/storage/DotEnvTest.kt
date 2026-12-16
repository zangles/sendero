package io.github.zangles.sendero.storage

import io.github.zangles.sendero.history.HistoryStore
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.RequestSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant

class DotEnvTest {

    @Test
    fun `reads a Laravel env file`() {
        val text = """
            # Application
            APP_NAME="Facturación Gateway"
            APP_ENV=local
            APP_KEY=base64:abc123=
            APP_DEBUG=true
            APP_URL=http://gateway.test

            export DB_HOST=127.0.0.1
            DB_PASSWORD='p@ss # not a comment ${'$'}{APP_ENV}'
            DB_DATABASE=gateway # a comment
            EMPTY=
            EMPTY_COMMENT= # nothing here
            MAIL_FROM_NAME="${'$'}{APP_NAME}"
            API_BASE=${'$'}{APP_URL}/api
            ESCAPES="line1\nline2 \"quoted\" \${'$'}{APP_ENV}"
            CERT="-----BEGIN-----
            abc
            -----END-----"
            not a variable line
            9INVALID=x
            AFTER=ok
        """.trimIndent().replace("\n", "\r\n")

        val env = DotEnv.parse(text)
        assertEquals("Facturación Gateway", env["APP_NAME"])
        assertEquals("local", env["APP_ENV"])
        assertEquals("base64:abc123=", env["APP_KEY"])
        assertEquals("127.0.0.1", env["DB_HOST"])
        assertEquals("p@ss # not a comment \${APP_ENV}", env["DB_PASSWORD"], "single quotes are literal")
        assertEquals("gateway", env["DB_DATABASE"])
        assertEquals("", env["EMPTY"])
        assertEquals("", env["EMPTY_COMMENT"])
        assertEquals("Facturación Gateway", env["MAIL_FROM_NAME"])
        assertEquals("http://gateway.test/api", env["API_BASE"])
        assertEquals("line1\nline2 \"quoted\" \${APP_ENV}", env["ESCAPES"])
        assertEquals("-----BEGIN-----\nabc\n-----END-----", env["CERT"])
        assertEquals("ok", env["AFTER"])
        assertFalse("9INVALID" in env)
        assertEquals(
            listOf("APP_NAME", "APP_ENV", "APP_KEY", "APP_DEBUG", "APP_URL", "DB_HOST", "DB_PASSWORD", "DB_DATABASE", "EMPTY",
                "EMPTY_COMMENT", "MAIL_FROM_NAME", "API_BASE", "ESCAPES", "CERT", "AFTER"),
            env.keys.toList(),
        )
    }

    @Test
    fun `names env variables with a prefix`() {
        val prefixed = DotEnv.prefixed(mapOf("APP_URL" to "http://x.test"))
        assertEquals(mapOf("env.APP_URL" to "http://x.test", "process.env.APP_URL" to "http://x.test"), prefixed)
        assertEquals("APP_URL", DotEnv.keyOf("env.APP_URL"))
        assertEquals("APP_URL", DotEnv.keyOf("process.env.APP_URL"))
        assertNull(DotEnv.keyOf("baseUrl"))
        assertTrue(DotEnv.isReserved(" env.X"))
        assertFalse(DotEnv.isReserved("environment"))
    }

    @Test
    fun `reads the file again only when it changes`(@TempDir dir: Path) {
        val cache = DotEnvCache()
        val file = dir.resolve(".env")
        assertEquals(DotEnvResult.Missing, cache.read(file))
        Files.writeString(file, "A=1\n")
        assertEquals(mapOf("A" to "1"), cache.read(file).variables())
        Files.writeString(file, "A=22\nB=3\n")
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(5)))
        assertEquals(mapOf("A" to "22", "B" to "3"), cache.read(file).variables())
        Files.delete(file)
        assertEquals(DotEnvResult.Missing, cache.read(file))
    }

    @Test
    fun `the history hides the env values the request uses and the credentials`() {
        val dotEnv = mapOf(
            "APP_URL" to "http://gateway.test",
            "APP_ENV" to "local",
            "DB_PASSWORD" to "s3cr3t",
            "CLIENT_ID" to "client-123",
            "UNUSED" to "something",
        )
        val environment = Environment("Local", listOf(KeyValue("baseUrl", "{{env.APP_URL}}/api"), KeyValue("client", "{{process.env.CLIENT_ID}}")))
        val spec = RequestSpec(name = "t", url = "{{baseUrl}}/ping?client={{client}}", auth = RequestAuth(AuthType.BEARER, token = "x"))
        assertEquals(
            mapOf("env.APP_URL" to "http://gateway.test", "env.CLIENT_ID" to "client-123", "env.DB_PASSWORD" to "s3cr3t"),
            HistoryStore.dotEnvSecrets(spec, environment, dotEnv),
        )
    }
}
