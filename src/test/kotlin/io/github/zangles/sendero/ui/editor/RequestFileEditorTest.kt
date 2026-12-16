package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.storage.RequestYaml
import com.intellij.openapi.util.io.FileUtil
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBLabel
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import javax.swing.JButton

/** Store operations and the form <-> document sync, inside a real (light) IDE project. */
class RequestFileEditorTest : BasePlatformTestCase() {

    private val store get() = RequestStore.getInstance()
    private lateinit var collectionDir: File

    override fun setUp() {
        super.setUp()
        // The collection is global: point it at a temp folder, never at the real ~/.sendero.
        collectionDir = FileUtil.createTempDirectory("sendero", null, true)
        SenderoSettings.getInstance().setCollectionPath(File(collectionDir, "collection").path)
    }

    override fun tearDown() {
        try {
            SenderoSettings.getInstance().setCollectionPath(null)
        } finally {
            super.tearDown()
        }
    }

    fun testCollectionLivesOutsideTheProject() {
        val root = store.getOrCreateRoot()
        assertEquals(FileUtil.toSystemIndependentName(File(collectionDir, "collection").path), root.path)

        val projectFolder = store.getOrCreateProjectFolder(project)
        assertEquals(root, projectFolder.parent)
        assertEquals(store.projectFolderName(project), projectFolder.name)
        assertEquals(projectFolder, store.getOrCreateProjectFolder(project)) // reused, not duplicated
    }

    fun testCreateRenameDelete() {
        val root = store.getOrCreateRoot()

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

    fun testSendShowsTheResponse() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/facturas") { exchange ->
            val body = """{"total":2,"query":"${exchange.requestURI.rawQuery}"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val file = store.createRequest(store.getOrCreateRoot(), "Facturas")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val urlField = UIUtil.uiTraverser(editor.component).filter(JBTextField::class.java).first()!!
            urlField.text = "127.0.0.1:${server.address.port}/facturas?page=2"
            val send = UIUtil.uiTraverser(editor.component).filter(JButton::class.java).first { it.text == "Send" }!!
            send.doClick()

            val labels = { UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).map { it.text.orEmpty() }.toList() }
            PlatformTestUtil.waitWithEventsDispatching("no response shown", { "200 OK" in labels() }, 10)
            assertEquals("Send", send.text)
            val viewer = UIUtil.uiTraverser(editor.component).filter(EditorTextField::class.java).toList()
                .first { it.text.contains("\"total\"") }
            assertEquals("{\n  \"total\": 2,\n  \"query\": \"page=2\"\n}", viewer.text)
            assertEquals("127.0.0.1:${server.address.port}/facturas", store.load(file).url) // sending saved the request
        } finally {
            Disposer.dispose(editor)
            server.stop(0)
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
