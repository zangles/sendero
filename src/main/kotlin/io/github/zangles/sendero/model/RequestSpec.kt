package io.github.zangles.sendero.model

/** One row of a key/value table (query params, headers, form fields). Disabled rows are kept but not sent. */
data class KeyValue(
    val key: String = "",
    val value: String = "",
    val enabled: Boolean = true,
)

enum class BodyType(val id: String) {
    NONE("none"),
    JSON("json"),
    XML("xml"),
    TEXT("text"),
    FORM_URLENCODED("form-urlencoded");

    companion object {
        /** Unknown or missing ids fall back to [NONE] so a hand-edited file still opens. */
        fun fromId(id: String?): BodyType = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * The request body. [content] (raw types) and [form] (form-urlencoded) are both kept, so switching
 * the type back and forth in the editor does not lose what was typed, as in Postman.
 */
data class RequestBody(
    val type: BodyType = BodyType.NONE,
    val content: String = "",
    val form: List<KeyValue> = emptyList(),
)

/**
 * A saved request. [url] holds the address without the query string; the query lives in [params]
 * (enabled rows are appended when the request is sent).
 */
data class RequestSpec(
    val name: String,
    val method: String = "GET",
    val url: String = "",
    val params: List<KeyValue> = emptyList(),
    val headers: List<KeyValue> = emptyList(),
    val body: RequestBody = RequestBody(),
) {
    companion object {
        val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
    }
}
