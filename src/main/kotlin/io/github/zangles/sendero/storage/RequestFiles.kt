package io.github.zangles.sendero.storage

/** File naming rules for the collection folder. Pure Kotlin so it can be unit tested. */
object RequestFiles {

    const val EXTENSION = ".request.yaml"

    private val FORBIDDEN = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val WINDOWS_RESERVED = Regex("""(?i)^(con|prn|aux|nul|com\d|lpt\d)$""")

    fun isRequestFileName(fileName: String): Boolean =
        fileName.endsWith(EXTENSION, ignoreCase = true) && fileName.length > EXTENSION.length

    /** The display name a request file gets when its YAML has no `name`. */
    fun nameFromFileName(fileName: String): String =
        if (isRequestFileName(fileName)) fileName.dropLast(EXTENSION.length) else fileName

    /**
     * A file or folder name that works on Windows, macOS and Linux:
     * `GET /api/invoices?page=1` becomes `GET -api-invoices-page=1`.
     */
    fun sanitize(name: String, fallback: String = "request"): String {
        var s = FORBIDDEN.replace(name, "-").trim().trimEnd('.', ' ')
        if (s.isEmpty()) s = fallback
        if (WINDOWS_RESERVED.matches(s)) s = "${s}_"
        return s.take(120)
    }

    /** `base`, then `base (2)`, `base (3)`… until [exists] says no (compare case-insensitively: Windows). */
    fun unique(base: String, suffix: String = "", exists: (String) -> Boolean): String {
        if (!exists(base + suffix)) return base + suffix
        var i = 2
        while (exists("$base ($i)$suffix")) i++
        return "$base ($i)$suffix"
    }
}
