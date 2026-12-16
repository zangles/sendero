package io.github.zangles.sendero.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RequestFilesTest {

    @Test
    fun `sanitize replaces characters Windows rejects`() {
        assertEquals("GET -api-invoices-page=1", RequestFiles.sanitize("GET /api/invoices?page=1"))
        assertEquals("a-b-c", RequestFiles.sanitize("a:b*c"))
        assertEquals("trailing", RequestFiles.sanitize("  trailing.. "))
        assertEquals("request", RequestFiles.sanitize("   "))
        assertEquals("CON_", RequestFiles.sanitize("CON"))
    }

    @Test
    fun `unique adds a counter`() {
        val taken = setOf("Login.request.yaml", "Login (2).request.yaml")
        assertEquals("Login (3).request.yaml", RequestFiles.unique("Login", RequestFiles.EXTENSION) { it in taken })
        assertEquals("Logout.request.yaml", RequestFiles.unique("Logout", RequestFiles.EXTENSION) { it in taken })
    }

    @Test
    fun `request file names`() {
        assertTrue(RequestFiles.isRequestFileName("Login.request.yaml"))
        assertFalse(RequestFiles.isRequestFileName(".request.yaml"))
        assertFalse(RequestFiles.isRequestFileName("config.yaml"))
        assertEquals("Login", RequestFiles.nameFromFileName("Login.request.yaml"))
    }
}
