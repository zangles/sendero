package io.github.zangles.sendero.http

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.util.net.ssl.CertificateManager
import java.io.IOException
import java.net.http.HttpClient

/**
 * The HTTP clients of the IDE: one per project folder, each with that folder's cookies, so a
 * session started against one project is not sent to another. They use the IDE's SSL context,
 * which trusts the operating system's certificates and the ones accepted in the IDE: local HTTPS
 * sites (Laravel Herd, `mkcert`) work without extra setup.
 *
 * Cookies are kept in the IDE's system folder, outside the collection: they are session tokens
 * and must not end up in a shared folder or a git repository.
 */
@Service(Service.Level.APP)
class SenderoHttpService : Disposable {

    private val files = CookieFiles(PathManager.getSystemDir().resolve("sendero").resolve("cookies.yaml"))
    private val sslContext by lazy { ApplicationManager.getApplication().getService(CertificateManager::class.java).sslContext }
    private val loadedJars = lazy { files.read().mapValuesTo(mutableMapOf()) { (_, cookies) -> CookieJar(cookies) } }
    private val jars: MutableMap<String, CookieJar> by loadedJars
    private val clients = mutableMapOf<String, HttpClient>()
    private val senders = mutableMapOf<String, RequestSender>()

    /** The sender for the requests of the project folder [jar] ("" for requests at the top level). */
    @Synchronized
    fun sender(jar: String): RequestSender = senders.getOrPut(jar) {
        RequestSender(clients.getOrPut(jar) { RequestSender.newClient(sslContext, cookies(jar).manager) })
    }

    @Synchronized
    fun cookies(jar: String): CookieJar = jars.getOrPut(jar) { CookieJar() }

    /** Writes the cookies if any changed, off the UI thread. */
    fun saveCookies() {
        ApplicationManager.getApplication().executeOnPooledThread { writeCookies() }
    }

    @Synchronized
    private fun writeCookies() {
        if (!loadedJars.isInitialized() || jars.values.none { it.dirty }) return
        try {
            files.write(jars.mapValues { (_, jar) -> jar.list() })
            jars.values.forEach(CookieJar::markSaved)
        } catch (e: IOException) {
            thisLogger().warn("Could not save the Sendero cookies", e)
        }
    }

    @Synchronized
    override fun dispose() {
        writeCookies()
        clients.values.forEach(HttpClient::shutdownNow)
        clients.clear()
        senders.clear()
    }

    companion object {
        fun getInstance(): SenderoHttpService = ApplicationManager.getApplication().getService(SenderoHttpService::class.java)
    }
}
