package io.github.zangles.sendero.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.util.messages.Topic
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Application settings: where the request collection lives. It is the same for every project and
 * outside all of them, so requests of one project can be used from another. Stored per machine
 * (not synced): the path only makes sense on this computer.
 */
@Service(Service.Level.APP)
@State(name = "Sendero", storages = [Storage("sendero.xml", roamingType = RoamingType.DISABLED)])
class SenderoSettings : SimplePersistentStateComponent<SenderoSettings.SettingsState>(SettingsState()) {

    class SettingsState : BaseState() {
        /** Null: the default folder, [defaultCollectionPath]. */
        var collectionPath by string()

        /** Active environment per top-level folder (folder name -> environment name). */
        var activeEnvironments by map<String, String>()

        /** `.env` file per environment (`folder/environment` -> absolute path). */
        var dotEnvFiles by map<String, String>()

        /** Where the response goes in the request editor; null: [ResponseLayout.AUTO]. */
        var responseLayout by string()

        /** How many sent requests the history keeps; 0 turns it off. */
        var historyLimit by property(DEFAULT_HISTORY_LIMIT)

        /** Seconds to wait for a response when the request does not say; 0: no limit. */
        var requestTimeout by property(DEFAULT_TIMEOUT_SECONDS)
    }

    enum class ResponseLayout { AUTO, BOTTOM, RIGHT }

    var responseLayout: ResponseLayout
        get() = ResponseLayout.entries.firstOrNull { it.name == state.responseLayout } ?: ResponseLayout.AUTO
        set(value) {
            val stored = value.takeIf { it != ResponseLayout.AUTO }?.name
            if (stored == state.responseLayout) return
            state.responseLayout = stored
            ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).layoutChanged()
        }

    var historyLimit: Int
        get() = state.historyLimit.coerceIn(0, MAX_HISTORY_LIMIT)
        set(value) {
            state.historyLimit = value.coerceIn(0, MAX_HISTORY_LIMIT)
        }

    /** Seconds to wait for a response when the request does not say; 0: no limit. */
    var requestTimeoutSeconds: Int
        get() = state.requestTimeout.coerceIn(0, MAX_TIMEOUT_SECONDS)
        set(value) {
            state.requestTimeout = value.coerceIn(0, MAX_TIMEOUT_SECONDS)
        }

    fun interface Listener {
        fun collectionPathChanged()

        fun layoutChanged() {}
    }

    /** The folder with all the requests. */
    val collectionPath: Path
        get() = state.collectionPath?.let(::parsePath) ?: defaultCollectionPath()

    /** Sets the folder; a blank or invalid value, or the default path, go back to the default. */
    fun setCollectionPath(value: String?) {
        val normalized = value?.trim()?.takeIf { text ->
            val path = parsePath(text)
            path != null && path != defaultCollectionPath()
        }
        if (normalized == state.collectionPath) return
        state.collectionPath = normalized
        ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).collectionPathChanged()
    }

    fun activeEnvironment(folder: String): String? = state.activeEnvironments[folder]

    /** Remembers the active environment of a folder; null clears it. */
    fun setActiveEnvironment(folder: String, environment: String?) {
        val updated = state.activeEnvironments.toMutableMap()
        if (environment == null) updated.remove(folder) else updated[folder] = environment
        if (updated != state.activeEnvironments) state.activeEnvironments = updated
    }

    /** The `.env` file linked to an environment of a folder, if any. */
    fun dotEnvFile(folder: String, environment: String): String? = state.dotEnvFiles["$folder/$environment"]

    /** Links a `.env` file to an environment of a folder; null or blank unlinks it. */
    fun setDotEnvFile(folder: String, environment: String, path: String?) {
        val updated = state.dotEnvFiles.toMutableMap()
        val key = "$folder/$environment"
        if (path.isNullOrBlank()) updated.remove(key) else updated[key] = path.trim()
        if (updated != state.dotEnvFiles) state.dotEnvFiles = updated
    }

    companion object {
        const val DEFAULT_HISTORY_LIMIT = 200
        const val MAX_HISTORY_LIMIT = 5000
        const val DEFAULT_TIMEOUT_SECONDS = 60
        const val MAX_TIMEOUT_SECONDS = 3600

        @JvmField
        @Topic.AppLevel
        val TOPIC: Topic<Listener> = Topic.create("Sendero collection path changed", Listener::class.java)

        /** `~/.sendero`: outside the IDE config folder, which changes with every IDE version. */
        fun defaultCollectionPath(): Path = Path.of(System.getProperty("user.home"), ".sendero")

        /** An absolute path, or null if [text] is not one (relative paths depend on the IDE's working directory). */
        fun parsePath(text: String): Path? = try {
            Path.of(text).takeIf { it.isAbsolute }
        } catch (_: InvalidPathException) {
            null
        }

        fun getInstance(): SenderoSettings = ApplicationManager.getApplication().getService(SenderoSettings::class.java)
    }
}
