package io.github.zangles.sendero.http

import java.net.CookieManager
import java.net.CookiePolicy
import java.net.CookieStore
import java.net.HttpCookie
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** A cookie as kept on disk and shown in the Cookies dialog. */
data class StoredCookie(
    val domain: String,
    val path: String,
    val name: String,
    val value: String,
    /** null: a session cookie; it is kept anyway, as Postman does, so a login survives an IDE restart. */
    val expires: Instant?,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
)

/**
 * The cookies of one project folder: what the servers set is sent back on the next requests,
 * redirects included (a login answered with a redirect keeps its session cookie). Pure: no IDE
 * dependencies; [manager] goes into the HTTP client.
 */
class CookieJar(cookies: List<StoredCookie> = emptyList()) {

    /** Expiry of each cookie: [HttpCookie] does not expose when it was created, only its max age. */
    private val expiries = ConcurrentHashMap<HttpCookie, Instant>()
    private val store = TrackingStore(CookieManager().cookieStore)

    val manager = CookieManager(store, CookiePolicy.ACCEPT_ORIGINAL_SERVER)

    /** Something changed since the last [markSaved]. */
    @Volatile
    var dirty = false
        private set

    init {
        val now = Instant.now()
        for (cookie in cookies) {
            if (cookie.expires != null && !cookie.expires.isAfter(now)) continue
            val http = HttpCookie(cookie.name, cookie.value).apply {
                domain = cookie.domain
                path = cookie.path
                secure = cookie.secure
                isHttpOnly = cookie.httpOnly
                maxAge = cookie.expires?.let { Duration.between(now, it).seconds.coerceAtLeast(1) } ?: -1
            }
            store.add(uriFor(cookie.domain), http)
        }
        dirty = false
    }

    /** The cookies that have not expired, by domain and name. */
    fun list(): List<StoredCookie> = store.cookies.map { cookie ->
        StoredCookie(
            domain = cookie.domain.orEmpty(),
            path = cookie.path ?: "/",
            name = cookie.name,
            value = cookie.value.orEmpty(),
            expires = expiries[cookie],
            secure = cookie.secure,
            httpOnly = cookie.isHttpOnly,
        )
    }.sortedWith(compareBy({ it.domain.trimStart('.') }, { it.name }))

    fun remove(cookie: StoredCookie) {
        store.cookies.filter { it.name == cookie.name && it.domain.orEmpty() == cookie.domain && (it.path ?: "/") == cookie.path }
            .forEach { store.remove(null, it) }
    }

    fun clear() {
        store.removeAll()
    }

    fun markSaved() {
        dirty = false
    }

    private fun uriFor(domain: String) = URI("http", domain.trimStart('.'), null, null)

    private inner class TrackingStore(private val delegate: CookieStore) : CookieStore by delegate {
        override fun add(uri: URI?, cookie: HttpCookie) {
            // As browsers do: Java takes a cookie with Max-Age for an RFC 2965 one and would send it
            // back as name="value";$Path=…, which servers read as a different value.
            cookie.version = 0
            expiries.remove(cookie)
            if (cookie.maxAge > 0) expiries[cookie] = Instant.now().plusSeconds(cookie.maxAge)
            delegate.add(uri, cookie)
            dirty = true
        }

        override fun remove(uri: URI?, cookie: HttpCookie): Boolean {
            expiries.remove(cookie)
            dirty = true
            return delegate.remove(uri, cookie)
        }

        override fun removeAll(): Boolean {
            expiries.clear()
            dirty = true
            return delegate.removeAll()
        }
    }
}
