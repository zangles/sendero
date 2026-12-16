package io.github.zangles.sendero.storage

import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EnvironmentYamlTest {

    @Test
    fun `round trip and readable format`() {
        val environments = listOf(
            Environment("local", listOf(KeyValue("baseUrl", "https://gw.test"), KeyValue("token", "007", enabled = false))),
            Environment("prod"),
        )
        val text = EnvironmentYaml.write(environments)
        assertEquals(
            """
            environments:
              - name: local
                variables:
                  - key: baseUrl
                    value: https://gw.test
                  - key: token
                    value: '007'
                    enabled: false
              - name: prod

            """.trimIndent(),
            text,
        )
        assertEquals(environments, EnvironmentYaml.read(text))
    }

    @Test
    fun `nameless and repeated environments are dropped`() {
        val read = EnvironmentYaml.read("environments:\n  - name: a\n  - variables: []\n  - name: a\n  - name: b\n")
        assertEquals(listOf("a", "b"), read.map { it.name })
        assertEquals(emptyList<Environment>(), EnvironmentYaml.read(""))
    }

    @Test
    fun `values keep only enabled named variables`() {
        val env = Environment("x", listOf(KeyValue("a", "1"), KeyValue("b", "2", enabled = false), KeyValue(" ", "3")))
        assertEquals(mapOf("a" to "1"), env.values())
    }

    @Test
    fun `secret values never reach the file`() {
        val environments = listOf(
            Environment("local", listOf(KeyValue("baseUrl", "https://gw.test"), KeyValue("apiToken", "s3cr3t", secret = true))),
        )
        val text = EnvironmentYaml.write(environments)
        assertEquals(
            "environments:\n  - name: local\n    variables:\n      - key: baseUrl\n        value: https://gw.test\n      - key: apiToken\n        secret: true\n",
            text,
        )
        // Read back without the value (the password store has it); a value typed by hand next to secret is ignored.
        assertEquals(listOf(KeyValue("baseUrl", "https://gw.test"), KeyValue("apiToken", "", secret = true)), EnvironmentYaml.read(text).single().variables)
        assertEquals("", EnvironmentYaml.read(text.replace("secret: true", "secret: true\n        value: leaked")).single().variables[1].value)

        // A secret with no value on this machine is not a defined variable.
        val read = EnvironmentYaml.read(text).single()
        assertEquals(mapOf("baseUrl" to "https://gw.test"), read.values())
        assertEquals(setOf("apiToken"), read.secretNames())
        assertEquals(mapOf("baseUrl" to "https://gw.test", "apiToken" to "s3cr3t"), environments.single().values())
    }
}
