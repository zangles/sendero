package io.github.zangles.sendero.settings

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.service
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
    }

    fun interface Listener {
        fun collectionPathChanged()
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

    companion object {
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

        fun getInstance(): SenderoSettings = service()
    }
}
