package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes

import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.project.DumbAwareAction
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.http.InFlightRequest
import io.github.zangles.sendero.http.RequestBuildException
import io.github.zangles.sendero.http.RequestSender
import io.github.zangles.sendero.http.SenderoHttpService
import io.github.zangles.sendero.ui.response.ResponsePanel
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestFiles
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.storage.RequestYaml
import io.github.zangles.sendero.ui.MethodStyle
import io.github.zangles.sendero.ui.withWriteIntent
import java.awt.BorderLayout
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.beans.PropertyChangeListener
import java.util.concurrent.CancellationException
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.Timer
import javax.swing.event.DocumentEvent as SwingDocumentEvent

/**
 * The request form for a `*.request.yaml` file. The file's document is the source of truth:
 * form changes are written to it (debounced) and saved right away, and outside changes to it
 * (the Text tab, VCS, undo) are loaded back into the form.
 */
class RequestFileEditor(private val project: Project, private val file: VirtualFile) : UserDataHolderBase(), FileEditor {

    private val document: Document? = FileDocumentManager.getInstance().getDocument(file)

    private var current: RequestSpec = RequestSpec(name = RequestFiles.nameFromFileName(file.name))

    /** The form is being filled from [current]: its change events are not edits. */
    private var updatingForm = false

    /** The YAML could not be read: the form is not saved, so the broken text is not overwritten. */
    private var broken = false

    /** Our own write to the document: do not reload it into the form. */
    private var writingDocument = false

    private val saveTimer = Timer(SAVE_DELAY_MS) { requestSave() }.apply { isRepeats = false }
    private val reloadTimer = Timer(RELOAD_DELAY_MS) { withWriteIntent { reloadFromDocument() } }.apply { isRepeats = false }

    private val methodCombo = ComboBox(RequestSpec.METHODS.toTypedArray()).apply {
        renderer = object : ColoredListCellRenderer<String>() {
            override fun customizeCellRenderer(list: JList<out String>, value: String?, index: Int, selected: Boolean, hasFocus: Boolean) {
                val method = value.orEmpty()
                append(method, SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, MethodStyle.color(method)))
            }
        }
    }
    private val urlField = JBTextField().apply {
        emptyText.text = SenderoBundle.message("editor.url.empty")
    }
    private val sendButton = JButton(SenderoBundle.message("editor.send")).apply {
        toolTipText = SenderoBundle.message("editor.send.tooltip")
    }

    /** The request being sent, if any: the Send button cancels it. */
    private var inFlight: InFlightRequest? = null

    private val paramsTable = KeyValueTable(
        SenderoBundle.message("editor.table.param.key"),
        SenderoBundle.message("editor.table.value"),
    ) { paramsChanged() }
    private val headersTable = KeyValueTable(
        SenderoBundle.message("editor.table.header.key"),
        SenderoBundle.message("editor.table.value"),
    ) { formChanged() }
    private val bodyPanel = BodyPanel(project) { formChanged() }

    private val responsePanel = ResponsePanel(project)

    private val tabs = JBTabbedPane()
    private val errorBanner = EditorNotificationPanel(EditorNotificationPanel.Status.Error).apply { isVisible = false }
    private val root = JPanel(BorderLayout())

    init {
        val urlBar = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
            border = JBUI.Borders.empty(8)
            add(methodCombo, BorderLayout.WEST)
            add(urlField, BorderLayout.CENTER)
            add(sendButton, BorderLayout.EAST)
        }
        val north = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(errorBanner)
            add(urlBar)
        }

        tabs.addTab(SenderoBundle.message("editor.tab.params"), paramsTable.component)
        tabs.addTab(SenderoBundle.message("editor.tab.headers"), headersTable.component)
        tabs.addTab(SenderoBundle.message("editor.tab.body"), bodyPanel.component)

        val splitter = OnePixelSplitter(true, "Sendero.RequestResponse.Proportion", 0.55f).apply {
            firstComponent = tabs
            secondComponent = responsePanel.component
        }
        root.add(north, BorderLayout.NORTH)
        root.add(splitter, BorderLayout.CENTER)

        sendButton.addActionListener { withWriteIntent { if (inFlight != null) cancelSend() else send() } }
        // Ctrl+Enter sends from anywhere in the editor (also from the body's code editor).
        object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) {
                if (inFlight == null) send()
            }
        }.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK)), root, this)

        methodCombo.addActionListener { formChanged() }
        urlField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: SwingDocumentEvent) = urlChanged()
        })

        document?.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!writingDocument) reloadTimer.restart()
            }
        }, this)

        withWriteIntent { reloadFromDocument() }
    }

    // ---- form -> model -> document

    private fun urlChanged() {
        if (updatingForm) return
        val (_, typed) = UrlQuery.split(urlField.text)
        withFormUpdate { paramsTable.rows = UrlQuery.merge(paramsTable.rows, typed) }
        formChanged()
    }

    private fun paramsChanged() {
        if (updatingForm) return
        val (base, _) = UrlQuery.split(urlField.text)
        withFormUpdate { urlField.text = UrlQuery.compose(base, paramsTable.rows) }
        formChanged()
    }

    private fun formChanged() {
        if (updatingForm) return
        current = current.copy(
            method = methodCombo.item ?: "GET",
            url = UrlQuery.split(urlField.text).first,
            params = paramsTable.rows,
            headers = headersTable.rows,
            body = withWriteIntent { bodyPanel.body }, // reads the code editor's document
        )
        updateTabTitles()
        saveTimer.restart()
    }

    /** Called by the save timer: write in a write-safe moment. */
    private fun requestSave() {
        ApplicationManager.getApplication().invokeLater({ withWriteIntent { save() } }, ModalityState.stateForComponent(root))
    }

    private fun save() {
        saveTimer.stop()
        val doc = document ?: return
        if (broken || !file.isValid || project.isDisposed) return
        if (doc.text == RequestYaml.write(current)) return
        writingDocument = true
        try {
            RequestStore.getInstance().save(file, current)
        } finally {
            writingDocument = false
        }
    }

    // ---- sending

    private fun send() {
        // Commit cell edits in progress and save, so what is sent is what is on disk.
        paramsTable.stopEditing()
        headersTable.stopEditing()
        formChanged()
        save()

        val request = try {
            SenderoHttpService.getInstance().sender.send(current)
        } catch (e: RequestBuildException) {
            responsePanel.showMessage(e.message.orEmpty(), isError = true)
            return
        }
        inFlight = request
        sendButton.text = SenderoBundle.message("editor.cancel")
        responsePanel.showLoading()

        request.result.whenComplete { response, error ->
            ApplicationManager.getApplication().invokeLater({
                if (inFlight !== request) return@invokeLater // cancelled, or the editor was closed
                inFlight = null
                sendButton.text = SenderoBundle.message("editor.send")
                when {
                    error is CancellationException -> responsePanel.showMessage(SenderoBundle.message("response.cancelled"), isError = false)
                    error != null -> responsePanel.showMessage(RequestSender.describe(error), isError = true)
                    else -> withWriteIntent { responsePanel.showResponse(response) }
                }
            }, ModalityState.any())
        }
    }

    private fun cancelSend() {
        val request = inFlight ?: return
        inFlight = null
        request.cancel()
        sendButton.text = SenderoBundle.message("editor.send")
        responsePanel.showMessage(SenderoBundle.message("response.cancelled"), isError = false)
    }

    // ---- document -> model -> form

    private fun reloadFromDocument() {
        reloadTimer.stop()
        val text = document?.text ?: return
        val spec = try {
            RequestYaml.read(text, RequestFiles.nameFromFileName(file.name))
        } catch (e: InvalidRequestFileException) {
            broken = true
            errorBanner.text = SenderoBundle.message("editor.invalid", e.message ?: "")
            errorBanner.isVisible = true
            return
        }
        broken = false
        errorBanner.isVisible = false
        saveTimer.stop() // the document wins over form edits that were not written yet
        if (spec != current || !formShows(spec)) {
            current = spec
            fillForm(spec)
        }
    }

    private fun formShows(spec: RequestSpec) =
        methodCombo.item == spec.method && UrlQuery.split(urlField.text).first == spec.url && paramsTable.rows == spec.params

    private fun fillForm(spec: RequestSpec) = withFormUpdate {
        if (spec.method !in RequestSpec.METHODS) methodCombo.addItem(spec.method)
        methodCombo.item = spec.method
        val urlText = UrlQuery.compose(spec.url, spec.params)
        if (urlField.text != urlText) urlField.text = urlText
        paramsTable.rows = spec.params
        headersTable.rows = spec.headers
        bodyPanel.body = spec.body
        updateTabTitles()
    }

    private inline fun withFormUpdate(block: () -> Unit) {
        val previous = updatingForm
        updatingForm = true
        try {
            block()
        } finally {
            updatingForm = previous
        }
    }

    private fun updateTabTitles() {
        fun title(key: String, rows: List<KeyValue>): String {
            val count = rows.count { it.enabled && it.key.isNotBlank() }
            val name = SenderoBundle.message(key)
            return if (count == 0) name else SenderoBundle.message("editor.tab.count", name, count)
        }
        tabs.setTitleAt(0, title("editor.tab.params", current.params))
        tabs.setTitleAt(1, title("editor.tab.headers", current.headers))
    }

    // ---- FileEditor

    override fun getComponent(): JComponent = root
    override fun getPreferredFocusedComponent(): JComponent = urlField
    override fun getName(): String = SenderoBundle.message("editor.name")
    override fun getFile(): VirtualFile = file
    override fun setState(state: FileEditorState) {}
    override fun isModified(): Boolean = false
    override fun isValid(): Boolean = file.isValid
    override fun addPropertyChangeListener(listener: PropertyChangeListener) {}
    override fun removePropertyChangeListener(listener: PropertyChangeListener) {}

    override fun deselectNotify() {
        if (saveTimer.isRunning) withWriteIntent { save() }
    }

    override fun dispose() {
        reloadTimer.stop()
        inFlight?.let {
            inFlight = null
            it.cancel()
        }
        if (saveTimer.isRunning) {
            saveTimer.stop()
            val pending = current
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed && file.isValid && !broken) withWriteIntent { RequestStore.getInstance().save(file, pending) }
            }
        }
    }

    private companion object {
        const val SAVE_DELAY_MS = 300
        const val RELOAD_DELAY_MS = 150
    }
}
