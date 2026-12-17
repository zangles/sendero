package io.github.zangles.sendero.storage

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.Topic
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.settings.SenderoSettings
import java.io.IOException

/**
 * Environments per project folder: each top-level folder of the collection may have an
 * `environments.yaml`, used by every request inside it (subfolders included). The active
 * environment of each folder is remembered in the IDE settings, so switching does not touch files.
 */
@Service(Service.Level.APP)
class EnvironmentStore {

    private val dotEnvCache = DotEnvCache()

    fun interface Listener {
        fun environmentsChanged()
    }

    /** The top-level folder [file] belongs to, or null for files at the top level or outside the collection. */
    fun folderOf(file: VirtualFile): VirtualFile? {
        val root = RequestStore.getInstance().findRoot() ?: return null
        var current: VirtualFile? = if (file.isDirectory) file else file.parent
        while (current != null) {
            if (current == root) return null
            if (current.parent == root) return current
            current = current.parent
        }
        return null
    }

    @Throws(InvalidRequestFileException::class)
    fun load(folder: VirtualFile): List<Environment> {
        val file = folder.findChild(EnvironmentYaml.FILE_NAME) ?: return emptyList()
        val text = runReadActionBlocking {
            FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)
        }
        return withDotEnvFiles(folder, withSecrets(folder, EnvironmentYaml.read(text)))
    }

    /** The environments with the `.env` files linked on this machine. */
    private fun withDotEnvFiles(folder: VirtualFile, environments: List<Environment>): List<Environment> {
        val settings = SenderoSettings.getInstance()
        return environments.map { it.copy(dotEnvFile = settings.dotEnvFile(folder.name, it.name)) }
    }

    /** Remembers the `.env` links, and forgets the ones of renamed or deleted environments. */
    private fun storeDotEnvFiles(folder: VirtualFile, previous: List<Environment>, environments: List<Environment>) {
        val settings = SenderoSettings.getInstance()
        for (env in environments) settings.setDotEnvFile(folder.name, env.name, env.dotEnvFile)
        for (env in previous) if (environments.none { it.name == env.name }) settings.setDotEnvFile(folder.name, env.name, null)
    }

    /** The environments with the values of their secret variables, from the password store. */
    private fun withSecrets(folder: VirtualFile, environments: List<Environment>): List<Environment> {
        if (environments.none { env -> env.variables.any { it.secret } }) return environments
        val secrets = SecretStore.getInstance()
        return environments.map { env ->
            env.copy(variables = env.variables.map { kv ->
                if (kv.secret && kv.key.isNotBlank()) kv.copy(value = secrets.get(folder.name, env.name, kv.key.trim()).orEmpty()) else kv
            })
        }
    }

    /**
     * Puts the secret values in the password store, and takes out the ones no longer used
     * (variable deleted or no longer secret, environment renamed or deleted).
     */
    private fun storeSecrets(folder: VirtualFile, previous: List<Environment>, environments: List<Environment>) {
        val secrets = SecretStore.getInstance()
        val kept = mutableSetOf<Pair<String, String>>()
        for (env in environments) {
            for (kv in env.variables.filter { it.secret && it.key.isNotBlank() }) {
                secrets.set(folder.name, env.name, kv.key.trim(), kv.value)
                kept += env.name to kv.key.trim()
            }
        }
        for (env in previous) {
            for (name in env.secretNames()) if (env.name to name !in kept) secrets.set(folder.name, env.name, name, null)
        }
    }

    @RequiresEdt
    @Throws(IOException::class)
    fun save(folder: VirtualFile, environments: List<Environment>) {
        val previous = try {
            folder.findChild(EnvironmentYaml.FILE_NAME)?.let { file ->
                EnvironmentYaml.read(FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file))
            }.orEmpty()
        } catch (_: InvalidRequestFileException) {
            emptyList()
        }
        storeSecrets(folder, previous, environments)
        storeDotEnvFiles(folder, previous, environments)
        val text = EnvironmentYaml.write(environments)
        WriteCommandAction.writeCommandAction(null as Project?).withName("Save Environments").run<IOException> {
            val file = folder.findChild(EnvironmentYaml.FILE_NAME) ?: folder.createChildData(this, EnvironmentYaml.FILE_NAME)
            val fdm = FileDocumentManager.getInstance()
            val document = fdm.getDocument(file) ?: throw IOException("Cannot open ${file.path}")
            if (document.text != text) {
                document.setText(text)
                fdm.saveDocument(document)
            }
        }
        // A renamed or deleted environment can no longer be the active one.
        val active = activeName(folder)
        if (active != null && environments.none { it.name == active }) setActive(folder, null) else fireChanged()
    }

    fun activeName(folder: VirtualFile): String? = SenderoSettings.getInstance().activeEnvironment(folder.name)

    fun setActive(folder: VirtualFile, name: String?) {
        SenderoSettings.getInstance().setActiveEnvironment(folder.name, name)
        fireChanged()
    }

    /** The active environment of [file]'s folder, with its secret values, if there is one. */
    @Throws(InvalidRequestFileException::class)
    fun activeEnvironmentFor(file: VirtualFile): Environment? {
        val folder = folderOf(file) ?: return null
        val name = activeName(folder) ?: return null
        return load(folder).firstOrNull { it.name == name }
    }

    /** What the `.env` file linked to [environment] gives, or null if it has none. Read again only when it changes. */
    fun dotEnv(environment: Environment?): DotEnvResult? {
        val path = environment?.dotEnvFile?.let(SenderoSettings::parsePath) ?: return null
        return dotEnvCache.read(path)
    }

    /**
     * Every variable of [environment]: its own ones and, as `env.NAME` (and `process.env.NAME`, as
     * Bruno names them), the ones of its `.env` file. The prefix keeps them apart: no name clashes.
     */
    fun allVariables(environment: Environment?): Map<String, String> {
        if (environment == null) return emptyMap()
        return environment.values().filterKeys { !DotEnv.isReserved(it) } + DotEnv.prefixed(dotEnv(environment)?.variables().orEmpty())
    }

    /** The variables of the active environment of [file]'s folder, `.env` ones included (empty if there is none). */
    @Throws(InvalidRequestFileException::class)
    fun variablesFor(file: VirtualFile): Map<String, String> = allVariables(activeEnvironmentFor(file))

    private fun fireChanged() {
        ApplicationManager.getApplication().messageBus.syncPublisher(TOPIC).environmentsChanged()
    }

    companion object {
        @JvmField
        @Topic.AppLevel
        val TOPIC: Topic<Listener> = Topic.create("Sendero environments changed", Listener::class.java)

        fun getInstance(): EnvironmentStore = ApplicationManager.getApplication().getService(EnvironmentStore::class.java)
    }
}
