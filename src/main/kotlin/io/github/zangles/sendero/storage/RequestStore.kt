package io.github.zangles.sendero.storage

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import io.github.zangles.sendero.model.RequestSpec
import java.io.IOException

/**
 * The project's request collection: a folder ([ROOT_DIR_NAME]) at the project root, with one
 * `*.request.yaml` file per request and subfolders as groups. Everything goes through the VFS and
 * documents, so undo, Local History and VCS see the changes like any other edit.
 */
@Service(Service.Level.PROJECT)
class RequestStore(private val project: Project) {

    fun findRoot(): VirtualFile? =
        project.guessProjectDir()?.findChild(ROOT_DIR_NAME)?.takeIf { it.isDirectory && it.isValid }

    @RequiresEdt
    @Throws(IOException::class)
    fun getOrCreateRoot(): VirtualFile {
        findRoot()?.let { return it }
        val base = project.guessProjectDir() ?: throw IOException("The project has no base directory")
        return write("Create Request Collection") { base.createChildDirectory(this, ROOT_DIR_NAME) }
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
            val target = RequestFiles.unique(folderName) { it != file.name && parent.hasChild(it) }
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

    @RequiresEdt
    @Throws(IOException::class)
    fun delete(file: VirtualFile) {
        write("Delete") { file.delete(this) }
    }

    private fun VirtualFile.hasChild(name: String): Boolean = children.any { it.name.equals(name, ignoreCase = true) }

    private fun <T> write(commandName: String, block: () -> T): T =
        WriteCommandAction.writeCommandAction(project).withName(commandName).compute<T, IOException> { block() }

    companion object {
        const val ROOT_DIR_NAME = "sendero"

        fun getInstance(project: Project): RequestStore = project.service()
    }
}
