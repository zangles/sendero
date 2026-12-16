package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestFiles
import io.github.zangles.sendero.storage.RequestStore
import java.io.IOException

/**
 * Opens `*.request.yaml` files in the request form. The plain text editor stays available as a
 * second tab ("Text") at the bottom of the editor, for hand edits and to fix a broken file.
 */
class RequestFileEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean =
        !file.isDirectory && RequestFiles.isRequestFileName(file.name)

    override fun acceptRequiresReadAction(): Boolean = false

    override fun createEditor(project: Project, file: VirtualFile): FileEditor = RequestFileEditor(project, file)

    override fun getEditorTypeId(): String = "sendero-request"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.PLACE_BEFORE_DEFAULT_EDITOR
}

/** Editor tabs show the request name instead of `name.request.yaml`. */
class RequestTabTitleProvider : EditorTabTitleProvider, DumbAware {
    override fun getEditorTabTitle(project: Project, file: VirtualFile): String? {
        if (!RequestFiles.isRequestFileName(file.name)) return null
        return try {
            RequestStore.getInstance(project).load(file).name
        } catch (_: InvalidRequestFileException) {
            RequestFiles.nameFromFileName(file.name)
        } catch (_: IOException) {
            RequestFiles.nameFromFileName(file.name)
        }
    }
}
