package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.storage.RequestYaml

/** Store operations and the form <-> document sync, inside a real (light) IDE project. */
class RequestFileEditorTest : BasePlatformTestCase() {

    private val store get() = RequestStore.getInstance(project)

    fun testCreateRenameDelete() {
        val root = store.getOrCreateRoot()
        assertEquals(RequestStore.ROOT_DIR_NAME, root.name)

        val file = store.createRequest(root, "GET /api/facturas?page=1")
        assertEquals("GET -api-facturas-page=1.request.yaml", file.name)
        assertEquals("GET /api/facturas?page=1", store.load(file).name)

        val second = store.createRequest(root, "GET /api/facturas?page=1")
        assertEquals("GET -api-facturas-page=1 (2).request.yaml", second.name)

        store.rename(file, "Listar facturas")
        assertEquals("Listar facturas.request.yaml", file.name)
        assertEquals("Listar facturas", store.load(file).name)

        val folder = store.createFolder(root, "Auth")
        store.rename(folder, "Login")
        assertEquals("Login", folder.name)

        store.delete(file)
        assertFalse(file.isValid)
    }

    fun testFormChangesAreSavedAndOutsideChangesAreLoaded() {
        val file = store.createRequest(store.getOrCreateRoot(), "Ping")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val urlField = UIUtil.uiTraverser(editor.component).filter(JBTextField::class.java).first()!!

            // Typing in the URL bar fills the params and is written to the file.
            urlField.text = "http://localhost/ping?a=1&b"
            editor.deselectNotify() // saves what is pending
            val saved = store.load(file)
            assertEquals("http://localhost/ping", saved.url)
            assertEquals(listOf(KeyValue("a", "1"), KeyValue("b", "")), saved.params)
            assertFalse(FileDocumentManager.getInstance().isFileModified(file))

            // An outside edit of the YAML (Text tab, VCS) is loaded back into the form.
            val document = FileDocumentManager.getInstance().getDocument(file)!!
            WriteCommandAction.runWriteCommandAction(project) {
                document.setText(RequestYaml.write(saved.copy(url = "http://other", params = listOf(KeyValue("z", "9")))))
            }
            PlatformTestUtil.waitWithEventsDispatching("form not reloaded", { urlField.text == "http://other?z=9" }, 5)
        } finally {
            Disposer.dispose(editor)
        }
    }

    fun testBrokenYamlIsNotOverwritten() {
        val file = store.createRequest(store.getOrCreateRoot(), "Broken")
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("name: [unclosed") }

        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val urlField = UIUtil.uiTraverser(editor.component).filter(JBTextField::class.java).first()!!
            urlField.text = "http://x"
            editor.deselectNotify()
            assertEquals("name: [unclosed", document.text)
        } finally {
            Disposer.dispose(editor)
        }
    }
}
