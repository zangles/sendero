package io.github.zangles.sendero.ui.response

import io.github.zangles.sendero.storage.RequestFiles
import java.net.URI

/** Names for saving a response body to a file. */
object ResponseFiles {

    private val EXTENSIONS = linkedMapOf(
        "json" to "json", "html" to "html", "xml" to "xml", "csv" to "csv", "yaml" to "yaml", "javascript" to "js",
        "pdf" to "pdf", "zip" to "zip", "png" to "png", "jpeg" to "jpg", "gif" to "gif", "svg" to "svg", "webp" to "webp",
        "text/plain" to "txt", "text/" to "txt",
    )

    /** An extension for the Content-Type (`application/json` → `json`), or `txt`/`bin` when unknown. */
    fun extension(contentType: String?): String {
        val type = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (type.isEmpty()) return "txt"
        return EXTENSIONS.entries.firstOrNull { it.key in type }?.value ?: "bin"
    }

    /** The URL's last path segment (`/api/facturas/42` → `42`), or `response`, with [extension] if it has none. */
    fun defaultName(uri: URI, extension: String): String {
        val last = uri.path.orEmpty().split('/').lastOrNull { it.isNotEmpty() }
        val base = RequestFiles.sanitize(last ?: "response", fallback = "response")
        return if (base.contains('.')) base else "$base.$extension"
    }
}
