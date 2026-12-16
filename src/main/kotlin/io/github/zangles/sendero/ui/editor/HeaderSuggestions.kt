package io.github.zangles.sendero.ui.editor

/** Header names and common values offered while typing in the Headers table. Pure, for tests. */
object HeaderSuggestions {

    /** Request headers worth suggesting. Host, Connection, Content-Length… are left out: the HTTP client sets them. */
    val NAMES = listOf(
        "Accept", "Accept-Charset", "Accept-Encoding", "Accept-Language", "Authorization",
        "Cache-Control", "Content-Disposition", "Content-Encoding", "Content-Language", "Content-Type",
        "Cookie", "DNT", "Forwarded", "From", "If-Match", "If-Modified-Since", "If-None-Match",
        "If-Range", "If-Unmodified-Since", "Origin", "Pragma", "Prefer", "Proxy-Authorization",
        "Range", "Referer", "User-Agent", "Via",
        "X-Api-Key", "X-Correlation-ID", "X-CSRF-TOKEN", "X-Forwarded-For", "X-Forwarded-Host",
        "X-Forwarded-Proto", "X-HTTP-Method-Override", "X-Request-ID", "X-Requested-With", "X-XSRF-TOKEN",
    )

    private val MEDIA_TYPES = listOf(
        "application/json", "application/xml", "application/x-www-form-urlencoded",
        "multipart/form-data", "text/plain", "text/html", "*/*",
    )

    private val VALUES = mapOf(
        "accept" to MEDIA_TYPES,
        "content-type" to MEDIA_TYPES,
        "authorization" to listOf("Bearer ", "Basic "),
        "accept-encoding" to listOf("gzip, deflate, br", "identity"),
        "accept-language" to listOf("es", "es-AR", "en", "en-US"),
        "cache-control" to listOf("no-cache", "no-store", "max-age=0"),
        "x-requested-with" to listOf("XMLHttpRequest"),
        "prefer" to listOf("return=representation", "return=minimal"),
    )

    fun valuesFor(headerName: String): List<String> = VALUES[headerName.trim().lowercase()].orEmpty()

    /**
     * What to show for [typed]: first the items that start with it, then those that contain it
     * (so `type` finds `Content-Type`). Nothing for an empty text or an exact match.
     */
    fun filter(items: List<String>, typed: String): List<String> {
        val text = typed.trim()
        if (text.isEmpty() || items.any { it.equals(text, ignoreCase = true) }) return emptyList()
        val starts = items.filter { it.startsWith(text, ignoreCase = true) }
        val contains = items.filter { it.contains(text, ignoreCase = true) && it !in starts }
        return starts + contains
    }
}
