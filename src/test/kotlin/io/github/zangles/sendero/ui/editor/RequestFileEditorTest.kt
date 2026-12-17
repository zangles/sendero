package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.EditorTextField
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.UIUtil
import com.sun.net.httpserver.HttpServer
import io.github.zangles.sendero.history.HistoryStore
import io.github.zangles.sendero.http.Variables
import io.github.zangles.sendero.importer.CollectionWriter
import io.github.zangles.sendero.importer.ImportedCollection
import io.github.zangles.sendero.importer.ImportedRequest
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestAuth
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.EnvironmentStore
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.storage.RequestYaml
import io.github.zangles.sendero.storage.SecretStore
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

        val file = store.createRequest(root, "GET /api/invoices?page=1")
        assertEquals("GET -api-invoices-page=1.request.yaml", file.name)
        assertEquals("GET /api/invoices?page=1", store.load(file).name)

        val second = store.createRequest(root, "GET /api/invoices?page=1")
        assertEquals("GET -api-invoices-page=1 (2).request.yaml", second.name)

        store.rename(file, "List invoices")
        assertEquals("List invoices.request.yaml", file.name)
        assertEquals("List invoices", store.load(file).name)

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
        server.createContext("/invoices") { exchange ->
            val body = """{"total":2,"query":"${exchange.requestURI.rawQuery}"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val file = store.createRequest(store.getOrCreateRoot(), "Invoices")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val urlField = UIUtil.uiTraverser(editor.component).filter(JBTextField::class.java).first()!!
            urlField.text = "127.0.0.1:${server.address.port}/invoices?page=2"
            val send = UIUtil.uiTraverser(editor.component).filter(JButton::class.java).first { it.text == "Send" }!!
            send.doClick()

            val labels = { UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).map { it.text.orEmpty() }.toList() }
            PlatformTestUtil.waitWithEventsDispatching("no response shown", { "200 OK" in labels() }, 10)
            assertEquals("Send", send.text)
            val viewer = UIUtil.uiTraverser(editor.component).filter(EditorTextField::class.java).toList()
                .first { it.text.contains("\"total\"") }
            assertEquals("{\n  \"total\": 2,\n  \"query\": \"page=2\"\n}", viewer.text)
            assertEquals("127.0.0.1:${server.address.port}/invoices", store.load(file).url) // sending saved the request
        } finally {
            Disposer.dispose(editor)
            server.stop(0)
        }
    }

    fun testEnvironmentVariablesAreUsedWhenSending() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/invoices") { exchange ->
            val body = """{"auth":"${exchange.requestHeaders.getFirst("Authorization")}"}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val environments = EnvironmentStore.getInstance()
        val root = store.getOrCreateRoot()
        val folder = store.createFolder(root, "Gateway")
        val file = store.createRequest(store.createFolder(folder, "Invoices"), "List")
        store.save(
            file,
            store.load(file).copy(url = "{{baseUrl}}/invoices", auth = RequestAuth(AuthType.BEARER, token = "{{token}}")),
        )

        // Environments belong to the top-level folder; top-level requests have none.
        assertEquals(folder, environments.folderOf(file))
        assertNull(environments.folderOf(store.createRequest(root, "Loose")))

        environments.save(folder, listOf(Environment("local", listOf(KeyValue("baseUrl", "http://127.0.0.1:${server.address.port}"), KeyValue("token", "abc")))))
        environments.setActive(folder, "local")
        assertEquals("abc", environments.variablesFor(file)["token"])

        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val combo = UIUtil.uiTraverser(editor.component).filter(ComboBox::class.java).first { it.selectedItem == "local" }
            assertNotNull("the active environment is selected", combo)
            assertEquals("No environment, local, and Manage Environments… last", 3, combo.itemCount)
            UIUtil.uiTraverser(editor.component).filter(JButton::class.java).first { it.text == "Send" }!!.doClick()
            val labels = { UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).map { it.text.orEmpty() }.toList() }
            PlatformTestUtil.waitWithEventsDispatching("no response shown", { "200 OK" in labels() }, 10)
            val viewer = UIUtil.uiTraverser(editor.component).filter(EditorTextField::class.java).toList().first { it.text.contains("auth") }
            assertEquals("{\n  \"auth\": \"Bearer abc\"\n}", viewer.text)

            // The send is in the history, with the request as saved (no token) and the final URL.
            // (Entries of earlier runs may be there too: this one is the one with this server's port.)
            fun sent() = HistoryStore.getInstance().list().firstOrNull { it.spec.name == "List" && ":${server.address.port}/" in it.url }
            PlatformTestUtil.waitWithEventsDispatching("not in the history", { sent() != null }, 10)
            val entry = sent()!!
            assertEquals(200, entry.status)
            assertEquals("local", entry.environment)
            assertEquals("http://127.0.0.1:${server.address.port}/invoices", entry.url)
            assertEquals("{{token}}", entry.spec.auth.token)
            assertEquals("Gateway/Invoices/List.request.yaml", entry.requestPath)
            assertEquals(file, HistoryStore.getInstance().requestFile(entry))
            assertEquals("{\"auth\":\"Bearer abc\"}", String(HistoryStore.getInstance().body(entry)))
        } finally {
            Disposer.dispose(editor)
            server.stop(0)
        }

        // Removing the active environment clears the selection.
        environments.save(folder, listOf(Environment("prod")))
        assertNull(environments.activeName(folder))
    }

    fun testPastingCurlInTheUrlBarReplacesTheRequest() {
        val file = store.createRequest(store.getOrCreateRoot(), "Create invoice")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val urlField = UIUtil.uiTraverser(editor.component).filter(JBTextField::class.java).first()!!
            urlField.text = "http://old"
            urlField.selectAll()
            urlField.replaceSelection("curl 'https://gw.test/api/invoices' \\\n  -H 'authorization: Bearer abc' \\\n  --data-raw '{\"a\":1}'")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

            assertEquals("https://gw.test/api/invoices", urlField.text)
            val saved = store.load(file)
            assertEquals("Create invoice", saved.name) // the name is kept
            assertEquals("POST", saved.method)
            assertEquals(RequestAuth(AuthType.BEARER, token = "abc"), saved.auth)
            assertEquals("{\"a\":1}", saved.body.content)

            // Typing "curl" key by key is just text.
            urlField.text = ""
            "curl x".forEach { urlField.replaceSelection(it.toString()) }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals("curl x", urlField.text)
        } finally {
            Disposer.dispose(editor)
        }
    }

    fun testImportedCollectionIsWrittenAndCanBeImportedAgain() {
        val environments = EnvironmentStore.getInstance()
        val collection = ImportedCollection(
            name = "Importada",
            source = "Bruno",
            requests = listOf(
                ImportedRequest(listOf("Card"), RequestSpec("Create", method = "POST", url = "{{baseUrl}}/x")),
                ImportedRequest(emptyList(), RequestSpec("Ping", url = "{{baseUrl}}/ping")),
                ImportedRequest(emptyList(), RequestSpec("Ping", url = "{{baseUrl}}/ping2")),
            ),
            environments = listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://a"), KeyValue("token", "")))),
            warnings = emptyList(),
        )
        val writer = CollectionWriter()
        assertEquals("Importada" to false, writer.destination(collection))

        val first = writer.write(collection)
        assertEquals(3, first.created)
        assertEquals("POST", store.load(first.folder.findChild("Card")!!.findChild("Create.request.yaml")!!).method)
        assertNotNull("two requests with one name are both kept", first.folder.findChild("Ping (2).request.yaml"))
        assertEquals("Local", environments.activeName(first.folder))

        // The user changes a value; importing again keeps it, adds what is new and leaves requests alone.
        environments.save(first.folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://mine")))))
        val second = writer.write(
            collection.copy(environments = listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://a"), KeyValue("token", "t"))), Environment("Prod"))),
        )
        assertEquals(0, second.created)
        assertEquals(3, second.skipped.size)
        assertEquals(1 to 1, second.environmentsAdded to second.environmentsUpdated)
        assertEquals(listOf(KeyValue("baseUrl", "http://mine"), KeyValue("token", "t")), environments.load(first.folder).first().variables)
        assertEquals("Importada" to true, writer.destination(collection))
    }

    fun testMoveRequestsAndFolders() {
        val root = store.getOrCreateRoot()
        val a = store.createFolder(root, "A")
        val b = store.createFolder(root, "B")
        val request = store.createRequest(a, "Uno")
        assertFalse("already there", store.canMove(request, a))
        assertFalse("not into its own subfolder", store.canMove(root.findChild("A")!!, a))

        store.move(request, b)
        assertEquals(b, request.parent)
        store.move(a, b)
        assertEquals(b, a.parent)
        assertFalse("not into a folder inside it", store.canMove(b, a))

        // A name that is taken in the target is refused instead of overwritten.
        val other = store.createRequest(root, "Uno")
        assertThrows(java.io.IOException::class.java) { store.move(other, b) }
        assertEquals(root, other.parent)
    }

    fun testDocsAndTimeoutTabs() {
        val file = store.createRequest(store.getOrCreateRoot(), "Documentado")
        store.save(file, store.load(file).copy(url = "http://x.test", docs = "Returns **200**.", timeoutSeconds = 5))
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val tabs = UIUtil.uiTraverser(editor.component).filter(com.intellij.ui.components.JBTabbedPane::class.java).first()!!
            assertEquals(listOf("Params", "Auth", "Headers", "Body", "Docs •", "Settings"), (0 until tabs.tabCount).map(tabs::getTitleAt))

            // The timeout field shows the request's own value; emptying it goes back to the default.
            val timeout = UIUtil.uiTraverser(editor.component).filter(JBTextField::class.java).first { it.text == "5" }
            assertEquals("default (${SenderoSettings.getInstance().requestTimeoutSeconds} s)", timeout.emptyText.text)
            timeout.text = ""
            PlatformTestUtil.waitWithEventsDispatching("not saved", { store.load(file).timeoutSeconds == null }, 5)
            assertEquals("Returns **200**.", store.load(file).docs)
        } finally {
            Disposer.dispose(editor)
        }
    }

    fun testSecretsLiveInThePasswordStore() {
        val environments = EnvironmentStore.getInstance()
        val folder = store.createFolder(store.getOrCreateRoot(), "Secrets")
        val file = store.createRequest(folder, "Ping")
        store.save(file, store.load(file).copy(url = "{{baseUrl}}/ping", auth = RequestAuth(AuthType.BEARER, "{{apiToken}}")))

        environments.save(folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://x.test"), KeyValue("apiToken", "", secret = true)))))
        environments.setActive(folder, "Local")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            // A secret without a value on this machine is reported, not sent empty.
            val hint = UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).first { "{{apiToken}}" in it.text.orEmpty() }
            assertEquals("Secrets without a value on this machine: {{apiToken}}. Set them in Manage Environments…", hint.text)

            environments.save(folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://x.test"), KeyValue("apiToken", "s3cr3t", secret = true)))))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertFalse(hint.isVisible)
        } finally {
            Disposer.dispose(editor)
        }
        val yaml = String(folder.findChild("environments.yaml")!!.contentsToByteArray())
        assertFalse(yaml, "s3cr3t" in yaml)
        assertEquals("s3cr3t", environments.variablesFor(file)["apiToken"])
        assertEquals("s3cr3t", SecretStore.getInstance().get("Secrets", "Local", "apiToken"))

        // Renaming the environment moves the secret; a variable no longer secret takes it out of the store.
        environments.save(folder, listOf(Environment("Dev", listOf(KeyValue("apiToken", "s3cr3t", secret = true)))))
        assertNull(SecretStore.getInstance().get("Secrets", "Local", "apiToken"))
        assertEquals("s3cr3t", SecretStore.getInstance().get("Secrets", "Dev", "apiToken"))
        environments.save(folder, listOf(Environment("Dev", listOf(KeyValue("apiToken", "visible")))))
        assertNull(SecretStore.getInstance().get("Secrets", "Dev", "apiToken"))
    }

    fun testUndefinedVariablesAreShownUnderTheUrl() {
        val folder = store.createFolder(store.getOrCreateRoot(), "Vars")
        val file = store.createRequest(folder, "Ping")
        store.save(file, store.load(file).copy(url = "{{baseUrl}}/ping", headers = listOf(KeyValue("X-Key", "{{apiKey}}"))))
        EnvironmentStore.getInstance().save(folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://x.test")))))
        EnvironmentStore.getInstance().setActive(folder, "Local")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val hint = UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).firstOrNull { "{{apiKey}}" in it.text.orEmpty() }
            assertNotNull("the missing variable is reported", hint)
            assertTrue(hint!!.isVisible)
            assertEquals("Not defined in Local: {{apiKey}}", hint.text)

            EnvironmentStore.getInstance().save(folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "http://x.test"), KeyValue("apiKey", "k")))))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertFalse("nothing missing any more", hint.isVisible)
        } finally {
            Disposer.dispose(editor)
        }
    }

    fun testDotEnvFileOfTheEnvironment() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/invoices") { exchange ->
            val body = exchange.requestHeaders.getFirst("Authorization").orEmpty().toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val dotEnv = File(FileUtil.createTempDirectory("sendero", "env"), ".env")
        dotEnv.writeText("APP_URL=http://127.0.0.1:${server.address.port}\nAPI_TOKEN=tok-123\n")
        val environments = EnvironmentStore.getInstance()
        val folder = store.createFolder(store.getOrCreateRoot(), "ConDotEnv")
        val file = store.createRequest(folder, "DotEnvSend")
        val spec = store.load(file).copy(url = "{{env.APP_URL}}/invoices", auth = RequestAuth(AuthType.BEARER, "{{process.env.API_TOKEN}}"))
        store.save(file, spec.copy(headers = listOf(KeyValue("X-Extra", "{{env.EXTRA}}"))))
        environments.save(folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "{{env.APP_URL}}/api")))))
        environments.setActive(folder, "Local")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        val started = java.time.Instant.now()
        try {
            val hint = UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).first { "{{env.EXTRA}}" in it.text.orEmpty() }
            assertEquals("Local has no .env file for {{env.APP_URL}}, {{env.EXTRA}}, {{process.env.API_TOKEN}}: link one in Manage Environments…", hint.text)

            // The link is kept on this machine, not in environments.yaml.
            environments.save(folder, listOf(Environment("Local", listOf(KeyValue("baseUrl", "{{env.APP_URL}}/api")), dotEnvFile = dotEnv.path)))
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals("Not in the .env file of Local: {{env.EXTRA}}", hint.text)
            val yaml = String(folder.findChild("environments.yaml")!!.contentsToByteArray())
            assertFalse(yaml, ".env" in yaml)
            assertEquals(dotEnv.path, environments.load(folder).single().dotEnvFile)
            assertEquals("http://127.0.0.1:${server.address.port}/api", Variables.resolve("{{baseUrl}}", environments.variablesFor(file)))

            store.save(file, spec)
            // The editor loads outside changes asynchronously.
            PlatformTestUtil.waitWithEventsDispatching("{{env.EXTRA}} still reported", { !hint.isVisible }, 10)
            UIUtil.uiTraverser(editor.component).filter(JButton::class.java).first { it.text == "Send" }!!.doClick()
            fun sent() = HistoryStore.getInstance().list().firstOrNull { it.spec.name == "DotEnvSend" && !it.time.isBefore(started) }
            PlatformTestUtil.waitWithEventsDispatching("not in the history", { sent() != null }, 10)
            assertEquals("Bearer tok-123", String(HistoryStore.getInstance().body(sent()!!)))
            assertEquals("the history keeps the variable, not the value", "{{env.APP_URL}}/invoices", sent()!!.url)

            // A missing file is reported as such.
            dotEnv.delete()
            environments.setActive(folder, "Local")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals(".env file not found for {{env.APP_URL}}, {{process.env.API_TOKEN}}: ${dotEnv.path}", hint.text)
        } finally {
            Disposer.dispose(editor)
            server.stop(0)
        }

        // Renaming the environment moves the link; deleting it forgets it.
        environments.save(folder, listOf(Environment("Dev", dotEnvFile = dotEnv.path)))
        assertNull(SenderoSettings.getInstance().dotEnvFile("ConDotEnv", "Local"))
        assertEquals(dotEnv.path, SenderoSettings.getInstance().dotEnvFile("ConDotEnv", "Dev"))
        environments.save(folder, emptyList())
        assertNull(SenderoSettings.getInstance().dotEnvFile("ConDotEnv", "Dev"))
    }

    fun testFilesInTheBodyAreSentFromTheRequestFolder() {
        var received = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/upload") { exchange ->
            received = exchange.requestHeaders.getFirst("Content-Type") + "\n" + String(exchange.requestBody.readBytes())
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("ok".toByteArray()) }
        }
        server.start()
        val folder = store.createFolder(store.getOrCreateRoot(), "Attachments")
        val file = store.createRequest(folder, "Upload")
        File(collectionDir, "collection/Attachments/files").mkdirs()
        File(collectionDir, "collection/Attachments/files/note.txt").writeText("the note text")
        val spec = store.load(file).copy(
            method = "POST",
            url = "http://127.0.0.1:${server.address.port}/upload",
            body = RequestBody(BodyType.MULTIPART, multipart = listOf(KeyValue("title", "Note"), KeyValue("attachment", "files/note.txt", file = true))),
        )
        store.save(file, spec)
        val saved = String(file.contentsToByteArray())
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertEquals("opening the editor does not rewrite the request", saved, String(file.contentsToByteArray()))
            UIUtil.uiTraverser(editor.component).filter(JButton::class.java).first { it.text == "Send" }!!.doClick()
            PlatformTestUtil.waitWithEventsDispatching("nothing received", { received.isNotEmpty() }, 10)
            assertTrue(received, received.startsWith("multipart/form-data; boundary="))
            assertTrue(received, "name=\"attachment\"; filename=\"note.txt\"" in received && "the note text" in received && "Note" in received)

            // A file body, also relative to the request.
            received = ""
            store.save(file, spec.copy(body = RequestBody(BodyType.FILE, file = "files/note.txt")))
            PlatformTestUtil.waitWithEventsDispatching("the editor did not load the file body", {
                UIUtil.uiTraverser(editor.component).filter(JBLabel::class.java).any { "note.txt ·" in it.text.orEmpty() }
            }, 10)
            UIUtil.uiTraverser(editor.component).filter(JButton::class.java).first { it.text == "Send" }!!.doClick()
            PlatformTestUtil.waitWithEventsDispatching("nothing received", { received.isNotEmpty() }, 10)
            assertEquals("text/plain\nthe note text", received)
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

    fun testTheDividerIsNotHeldBackByTheTabsWidth() {
        val file = store.createRequest(store.getOrCreateRoot(), "Ping")
        val editor = RequestFileEditorProvider().createEditor(project, file) as RequestFileEditor
        try {
            val splitter = UIUtil.uiTraverser(editor.component).filter(OnePixelSplitter::class.java).first()!!
            // The row of tabs makes the request side over 600 px wide at least: side by side, honoring
            // that left the divider (almost) nowhere to go.
            assertTrue(splitter.firstComponent.minimumSize.width > 300)
            assertFalse(splitter.isHonorMinimumSize)
        } finally {
            Disposer.dispose(editor)
        }
    }
}
