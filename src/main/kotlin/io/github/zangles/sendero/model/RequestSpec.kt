package io.github.zangles.sendero.model

/** One row of a key/value table (query params, headers, form fields). Disabled rows are kept but not sent. */
data class KeyValue(
    val key: String = "",
    val value: String = "",
    val enabled: Boolean = true,
    /** Environment variables only: the value lives in the IDE's password store, never in a file. */
    val secret: Boolean = false,
    /** Multipart fields only: [value] is the path of a file to upload (absolute, or relative to the request file). */
    val file: Boolean = false,
)

enum class BodyType(val id: String) {
    NONE("none"),
    JSON("json"),
    XML("xml"),
    TEXT("text"),
    FORM_URLENCODED("form-urlencoded"),
    MULTIPART("multipart"),

    /** The contents of a file, as they are (an image, a PDF, a ZIP…). */
    FILE("file");

    companion object {
        /** Unknown or missing ids fall back to [NONE] so a hand-edited file still opens. */
        fun fromId(id: String?): BodyType = entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: NONE
    }
}

/**
 * The request body. [content] (raw types), [form] (form-urlencoded), [multipart] (text and file
 * fields) and [file] (a file sent as the body) are all kept, so switching the type back and forth
 * in the editor does not lose what was typed, as in Postman. File paths are absolute, or relative
 * to the folder of the request file, and may use variables.
 */
data class RequestBody(
    val type: BodyType = BodyType.NONE,
    val content: String = "",
    val form: List<KeyValue> = emptyList(),
    val multipart: List<KeyValue> = emptyList(),
    val file: String = "",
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
