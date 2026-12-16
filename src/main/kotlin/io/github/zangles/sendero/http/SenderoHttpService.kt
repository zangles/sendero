package io.github.zangles.sendero.http

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.util.net.ssl.CertificateManager

/**
 * The HTTP client for the whole IDE. It uses the IDE's SSL context, which trusts the operating
 * system's certificates and the ones accepted in the IDE: local HTTPS sites (Laravel Herd,
 * `mkcert`) work without extra setup.
 */
@Service(Service.Level.APP)
class SenderoHttpService : Disposable {

    private val client = lazy { RequestSender.newClient(CertificateManager.getInstance().sslContext) }

    val sender: RequestSender by lazy { RequestSender(client.value) }

    override fun dispose() {
        if (client.isInitialized()) client.value.shutdownNow()
    }

    companion object {
        fun getInstance(): SenderoHttpService = service()
    }
}
