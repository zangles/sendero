package io.github.zangles.sendero.model

/** One row of a key/value table (query params, headers, form fields). Disabled rows are kept but not sent. */
data class KeyValue(
    val key: String = "",
    val value: String = "",
    val enabled: Boolean = true,
    /** Environment variables only: the value lives in the IDE's password store, never in a file. */
    val secret: Boolean = false,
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

enum class AuthType(val id: String) {
    NONE("none"),
    BEARER("bearer"),
    BASIC("basic");

    companion object {
        fun fromId(id: String?): AuthType = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * The Auth tab. Sent as an `Authorization` header: `Bearer <token>` or `Basic <base64(user:password)>`.
 * All fields are kept whatever the type, so switching back and forth does not lose them.
 */
data class RequestAuth(
    val type: AuthType = AuthType.NONE,
    val token: String = "",
    val username: String = "",
    val password: String = "",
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
    val auth: RequestAuth = RequestAuth(),
    val headers: List<KeyValue> = emptyList(),
    val body: RequestBody = RequestBody(),
    /** Notes about the request, in Markdown (the Docs tab). */
    val docs: String = "",
    /** Seconds to wait for the response; null: the default in the settings; 0: no limit. */
    val timeoutSeconds: Int? = null,
) {
    companion object {
        val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS")
    }
}
