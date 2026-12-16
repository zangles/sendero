package io.github.zangles.sendero.http

/**
 * Percent-encoding that respects what the user typed, as Postman does: characters that are not
 * allowed are encoded as UTF-8 (`á` → `%C3%A1`, space → `%20`), while `%XX` sequences that are
 * already there are left alone (`%20` stays `%20`, not `%2520`).
 */
object UrlEncoding {

    private const val HEX = "0123456789ABCDEF"

    /** A query parameter name or value: `&`, `=` and `#` are encoded, the rest of the URL syntax is kept. */
    fun queryComponent(text: String): String = encode(text) { isUnreserved(it) || it in "!$'()*+,;:@/?" }

    /** A whole URL without query: only characters that are never valid (spaces, non-ASCII, quotes…) are encoded. */
    fun url(text: String): String = encode(text) { isUnreserved(it) || it in "!$&'()*+,;=:@/?#[]" }

    private fun isUnreserved(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~"

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private fun encode(text: String, allowed: (Char) -> Boolean): String {
        val out = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '%' && i + 2 <= text.lastIndex && isHex(text[i + 1]) && isHex(text[i + 2]) -> {
                    out.append(text, i, i + 3)
                    i += 3
                    continue
                }
                c.code < 128 && allowed(c) -> out.append(c)
                else -> {
                    val codePoint = text.codePointAt(i)
                    for (b in String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)) {
                        val v = b.toInt() and 0xFF
                        out.append('%').append(HEX[v shr 4]).append(HEX[v and 0xF])
                    }
                    i += Character.charCount(codePoint)
                    continue
                }
            }
            i++
        }
        return out.toString()
    }
}
