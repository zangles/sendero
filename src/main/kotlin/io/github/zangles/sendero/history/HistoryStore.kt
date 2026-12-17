package io.github.zangles.sendero.history

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.messages.Topic
import io.github.zangles.sendero.http.ResponseData
import io.github.zangles.sendero.http.Variables
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.DotEnv
import io.github.zangles.sendero.storage.EnvironmentStore
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestStore
import java.io.IOException
import java.time.Instant

/**
 * The sent-request history, in the IDE's system folder (per machine, outside the collection so it
 * never ends up in a shared folder or a git repository). Files are written off the UI thread.
 */
@Service(Service.Level.APP)
class HistoryStore {

    fun interface Listener {
        fun historyChanged()
    }

    private val files = HistoryFiles(PathManager.getSystemDir().resolve("sendero").resolve("history"))

    /** Records a response to [spec], sent from [file]. */
    fun record(file: VirtualFile, spec: RequestSpec, response: ResponseData) =
        record(entry(file, spec, response.uri.toString(), response.statusCode, null, response.durationMs, response.headers), response.body)

    /** Records a request that got no response (connection refused, timeout…). */
    fun recordError(file: VirtualFile, spec: RequestSpec, message: String) =
        record(entry(file, spec, spec.url, null, message, 0, emptyList()), ByteArray(0))

    fun list(): List<HistoryEntry> = files.list()

    fun body(entry: HistoryEntry): ByteArray = try {
        files.body(entry)
    } catch (e: IOException) {
        thisLogger().warn("Could not read the history body ${entry.id}", e)
        ByteArray(0)
    }

    fun delete(entry: HistoryEntry) = inBackground { files.delete(entry) }

    fun clear() = inBackground { files.clear() }

    /** The collection file an entry was sent from, if it still exists. */
    fun requestFile(entry: HistoryEntry): VirtualFile? {
        val path = entry.requestPath ?: return null
        return RequestStore.getInstance().findRoot()?.findFileByRelativePath(path)?.takeIf { it.isValid && !it.isDirectory }
    }

    private fun entry(file: VirtualFile, spec: RequestSpec, url: String, status: Int?, error: String?, durationMs: Long, headers: List<Pair<String, String>>): HistoryEntry {
        val environments = EnvironmentStore.getInstance()
        // Secret values may be in the final URL (`?api_key={{secret}}`): the history keeps the names.
        val secrets = try {
            environments.activeEnvironmentFor(file)?.let { env ->
                env.variables.filter { it.secret && it.enabled && it.value.isNotEmpty() }.associate { it.key.trim() to it.value } +
                    dotEnvSecrets(spec, env, environments.dotEnv(env)?.variables().orEmpty())
            }
        } catch (_: InvalidRequestFileException) {
            null
        }.orEmpty()
        return HistoryEntry(
            id = "",
            time = Instant.now(),
            requestPath = RequestStore.getInstance().findRoot()?.let { VfsUtilCore.getRelativePath(file, it) },
            environment = environments.folderOf(file)?.let(environments::activeName),
            spec = spec,
            url = Variables.mask(url, secrets),
            status = status,
            error = error,
            durationMs = durationMs,
            responseHeaders = headers,
            bodySize = 0,
            bodyTruncated = false,
        )
    }

    private fun record(entry: HistoryEntry, body: ByteArray) {
        val limit = SenderoSettings.getInstance().historyLimit
        if (limit <= 0) return
        inBackground { files.add(entry, body, limit) }
    }

    private fun inBackground(write: () -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                write()
            } catch (e: IOException) {
                thisLogger().warn("Could not update the Sendero history", e)
            }
            ApplicationManager.getApplication().invokeLater {
                ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).historyChanged()
            }
        }
    }

    companion object {
        @JvmField
        @Topic.AppLevel
        val TOPIC: Topic<Listener> = Topic.create("Sendero history changed", Listener::class.java)

        fun getInstance(): HistoryStore = ApplicationManager.getApplication().getService(HistoryStore::class.java)

        /**
         * The `.env` values to hide in the history, as `env.NAME` -> value: the ones the request uses
         * (directly or through the environment's own variables) and the ones whose name looks like a
         * credential. Not all of them: short, common values (`local`, `true`) would garble the URL.
         */
        fun dotEnvSecrets(spec: RequestSpec, environment: Environment, dotEnv: Map<String, String>): Map<String, String> {
            if (dotEnv.isEmpty()) return emptyMap()
            val own = environment.values()
            val used = Variables.namesIn(spec).toMutableSet()
            var pending = used.toList()
            while (pending.isNotEmpty()) {
                pending = pending.flatMap { name -> own[name]?.let(Variables::names).orEmpty() }.filter(used::add)
            }
            val keys = used.mapNotNull(DotEnv::keyOf).toSet() + dotEnv.keys.filter(DotEnv::looksSensitive)
            return keys.mapNotNull { key -> dotEnv[key]?.let { DotEnv.PREFIX + key to it } }.toMap()
        }
    }
}
