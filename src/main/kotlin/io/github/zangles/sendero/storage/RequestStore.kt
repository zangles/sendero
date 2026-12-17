package io.github.zangles.sendero.storage

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.settings.SenderoSettings
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The request collection: one folder for the whole IDE (see [SenderoSettings]), outside every
 * project, with one `*.request.yaml` file per request and subfolders as groups. By default each
 * project gets a top-level folder named after it. Changes go through the VFS and documents, so
 * undo and Local History see them like any other edit.
 */
@Service(Service.Level.APP)
class RequestStore : Disposable {

    private var watchRequest: LocalFileSystem.WatchRequest? = null
    private var watchedPath: String? = null

    init {
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(SenderoSettings.TOPIC, SenderoSettings.Listener { updateWatch() })
    }

    /** System-independent path of the collection folder (it may not exist yet). */
    val rootPath: String
        get() = FileUtil.toSystemIndependentName(SenderoSettings.getInstance().collectionPath.toString())

    /** The folder of a request file on disk: relative file paths in its body start there. */
    fun baseDir(file: VirtualFile): Path? = file.parent?.let { it.fileSystem.getNioPath(it) }

    fun findRoot(): VirtualFile? {
        val root = LocalFileSystem.getInstance().findFileByNioFile(SenderoSettings.getInstance().collectionPath)
            ?.takeIf { it.isDirectory && it.isValid }
        if (root != null) updateWatch()
        return root
    }

    /** Like [findRoot], but asks the disk first: use it once when a view opens. */
    fun refreshAndFindRoot(): VirtualFile? {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(SenderoSettings.getInstance().collectionPath)
        return findRoot()
    }

    @RequiresEdt
    @Throws(IOException::class)
    fun getOrCreateRoot(): VirtualFile {
        findRoot()?.let { return it }
        val path = SenderoSettings.getInstance().collectionPath
        Files.createDirectories(path)
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)
            ?: throw IOException("Cannot open the folder $path")
        updateWatch()
        return root
    }

    /** Top-level folder name for a project's requests. */
    fun projectFolderName(project: Project): String = RequestFiles.sanitize(project.name, fallback = "project")

    /** The project's folder in the collection, created (with the collection) if needed. */
    @RequiresEdt
    @Throws(IOException::class)
    fun getOrCreateProjectFolder(project: Project): VirtualFile {
        val root = getOrCreateRoot()
        val name = projectFolderName(project)
        root.children.firstOrNull { it.isDirectory && it.name.equals(name, ignoreCase = true) }?.let { return it }
        return write("Create Folder") { root.createChildDirectory(this, name) }
    }

    fun isInCollection(file: VirtualFile): Boolean {
        val root = findRoot() ?: return false
        return VfsUtilCore.isAncestor(root, file, false)
    }

    /** Reads a request file, including unsaved changes if it is open as a document. */
    @Throws(InvalidRequestFileException::class)
    fun load(file: VirtualFile): RequestSpec {
        val text = runReadActionBlocking {
            FileDocumentManager.getInstance().getCachedDocument(file)?.text ?: VfsUtilCore.loadText(file)
        }
        return RequestYaml.read(text, RequestFiles.nameFromFileName(file.name))
    }

    @RequiresEdt
    fun save(file: VirtualFile, spec: RequestSpec) {
        val text = RequestYaml.write(spec)
        write("Save Request") {
            val fdm = FileDocumentManager.getInstance()
            val document = fdm.getDocument(file) ?: throw IOException("Cannot open ${file.path}")
            if (document.text != text) {
                document.setText(text)
                fdm.saveDocument(document)
            }
        }
    }

    /** Creates a request file named after [name] (made unique within [parent]) and returns it. */
    @RequiresEdt
    @Throws(IOException::class)
    fun createRequest(parent: VirtualFile, name: String, method: String = "GET"): VirtualFile {
        val spec = RequestSpec(name = name.trim().ifEmpty { "New Request" }, method = method)
        val fileName = RequestFiles.unique(RequestFiles.sanitize(spec.name), RequestFiles.EXTENSION) { parent.hasChild(it) }
        return write("Create Request") {
            parent.createChildData(this, fileName).also { VfsUtil.saveText(it, RequestYaml.write(spec)) }
        }
    }

    @RequiresEdt
    @Throws(IOException::class)
    fun createFolder(parent: VirtualFile, name: String): VirtualFile {
        val folderName = RequestFiles.unique(RequestFiles.sanitize(name, fallback = "New Folder")) { parent.hasChild(it) }
        return write("Create Folder") { parent.createChildDirectory(this, folderName) }
    }

    /** Renames a folder, or a request (its `name` and its file name, which follows the name). */
    @RequiresEdt
    @Throws(IOException::class)
    fun rename(file: VirtualFile, newName: String) {
        val parent = file.parent ?: throw IOException("Cannot rename ${file.path}")
        if (file.isDirectory) {
            val folderName = RequestFiles.sanitize(newName, fallback = file.name)
            if (folderName == file.name) return
            val target = RequestFiles.unique(folderName) { !it.equals(file.name, ignoreCase = true) && parent.hasChild(it) }
            write("Rename Folder") { file.rename(this, target) }
            return
        }
        val spec = load(file).copy(name = newName.trim().ifEmpty { return })
        save(file, spec)
        val target = RequestFiles.unique(RequestFiles.sanitize(spec.name), RequestFiles.EXTENSION) {
            !it.equals(file.name, ignoreCase = true) && parent.hasChild(it)
        }
        if (target != file.name) write("Rename Request") { file.rename(this, target) }
    }

    /** Whether [file] can be moved into [target]: not into itself, its own subfolder or where it already is. */
    fun canMove(file: VirtualFile, target: VirtualFile): Boolean =
        target.isDirectory && file.parent != target && file != target && !VfsUtilCore.isAncestor(file, target, false)

    /** Moves a request or folder into [target]; refuses when [target] has an item with that name. */
    @RequiresEdt
    @Throws(IOException::class)
    fun move(file: VirtualFile, target: VirtualFile) {
        if (!canMove(file, target)) throw IOException("${file.name} cannot be moved into ${target.name}")
        if (target.hasChild(file.name)) throw IOException("${target.name} already has an item named ${RequestFiles.nameFromFileName(file.name)}")
        write("Move") { file.move(this, target) }
    }

    @RequiresEdt
    @Throws(IOException::class)
    fun delete(file: VirtualFile) {
        write("Delete") { file.delete(this) }
    }

    /** Watch the collection on disk, so changes made outside the IDE (git pull, sync) show up. */
    private fun updateWatch() {
        val path = rootPath
        if (path == watchedPath) return
        val fs = LocalFileSystem.getInstance()
        watchRequest?.let { fs.removeWatchedRoot(it) }
        watchRequest = fs.addRootToWatch(path, true)
        watchedPath = path
    }

    override fun dispose() {
        watchRequest?.let { LocalFileSystem.getInstance().removeWatchedRoot(it) }
        watchRequest = null
    }

    private fun VirtualFile.hasChild(name: String): Boolean = children.any { it.name.equals(name, ignoreCase = true) }

    // No project: the files belong to no project, and undo works from any of them.
    private fun <T> write(commandName: String, block: () -> T): T =
        WriteCommandAction.writeCommandAction(null as Project?).withName(commandName).compute<T, IOException> { block() }

    companion object {
        fun getInstance(): RequestStore = ApplicationManager.getApplication().getService(RequestStore::class.java)
    }
}
