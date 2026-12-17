package io.github.zangles.sendero.ui.editor

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorNotificationPanel
import com.intellij.ui.JBColor
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.PopupMenuListenerAdapter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.util.ui.JBUI
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.history.HistoryStore
import io.github.zangles.sendero.http.InFlightRequest
import io.github.zangles.sendero.http.RequestBuildException
import io.github.zangles.sendero.http.RequestSender
import io.github.zangles.sendero.http.SenderoHttpService
import io.github.zangles.sendero.importer.CurlParseException
import io.github.zangles.sendero.importer.CurlParser
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestSpec
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.DotEnv
import io.github.zangles.sendero.storage.DotEnvResult
import io.github.zangles.sendero.storage.EnvironmentStore
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestFiles
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.storage.RequestYaml
import io.github.zangles.sendero.ui.CurlClipboard
import io.github.zangles.sendero.ui.MethodStyle
import io.github.zangles.sendero.ui.cookies.CookiesDialog
import io.github.zangles.sendero.ui.environment.EnvironmentsDialog
import io.github.zangles.sendero.ui.importer.CurlImportDialog
import io.github.zangles.sendero.ui.response.ResponsePanel
import io.github.zangles.sendero.ui.withWriteIntent
import java.awt.BorderLayout
import java.awt.Component
import java.awt.FlowLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.beans.PropertyChangeListener
import java.time.Duration
import java.util.concurrent.CancellationException
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSeparator
import javax.swing.KeyStroke
import javax.swing.ListCellRenderer
import javax.swing.Timer
import javax.swing.event.PopupMenuEvent
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.DocumentFilter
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
    private val urlField = SuggestionTextField(variables = ::variableSuggestions, movesFocusOnTab = true).apply {
        emptyText.text = SenderoBundle.message("editor.url.empty")
    }
    private val copyCurlButton = JButton(AllIcons.Actions.Copy).apply {
        toolTipText = SenderoBundle.message("editor.copyCurl.tooltip")
        putClientProperty("JButton.buttonType", "toolbar")
    }
    private val sendButton = JButton(SenderoBundle.message("editor.send")).apply {
        toolTipText = SenderoBundle.message("editor.send.tooltip")
    }

    /** The request being sent, if any: the Send button cancels it. */
    private var inFlight: InFlightRequest? = null

    private val paramsTable = KeyValueTable(
        SenderoBundle.message("editor.table.param.key"),
        SenderoBundle.message("editor.table.value"),
        variables = ::variableSuggestions,
    ) { paramsChanged() }
    private val headersTable = KeyValueTable(
        SenderoBundle.message("editor.table.header.key"),
        SenderoBundle.message("editor.table.value"),
        keySuggestions = HeaderSuggestions.NAMES,
        valueSuggestions = HeaderSuggestions::valuesFor,
        variables = ::variableSuggestions,
    ) { formChanged() }
    private val bodyPanel = BodyPanel(
        project,
        ::variableSuggestions,
        baseDir = { RequestStore.getInstance().baseDir(file) },
        collectionRoot = { RequestStore.getInstance().findRoot()?.let { it.fileSystem.getNioPath(it) } },
    ) { formChanged() }
    private val authPanel = AuthPanel(::variableSuggestions) { formChanged() }
    private val docsPanel = DocsPanel(project) { formChanged() }
    private val settingsPanel = RequestSettingsPanel(onManageCookies = { withWriteIntent { CookiesDialog.show(project, file); refreshCookies() } }) { formChanged() }

    /** Variables the request uses that the active environment lacks. */
    private val undefinedLabel = JBLabel().apply {
        icon = AllIcons.General.Warning
        foreground = JBColor.ORANGE
        border = JBUI.Borders.empty(0, 10, 4, 10)
        isVisible = false
    }

    private val responsePanel = ResponsePanel(project)
    // The request side is at least as wide as its row of tabs: honoring minimum sizes would leave the
    // divider almost nowhere to go side by side. Neither side goes below 15% instead.
    private val splitter = OnePixelSplitter(true, 0.55f, 0.15f, 0.85f).apply { setHonorComponentsMinimumSize(false) }
    private var updatingLayout = false

    /**
     * Environments of the request's project folder: [NO_ENVIRONMENT] first, then the folder's
     * environments, and last, after a separator, [MANAGE_ENVIRONMENTS], which opens the dialog.
     */
    private val environmentCombo = ComboBox<String>().apply { renderer = EnvironmentRenderer() }
    private var updatingEnvironments = false

    /** The combo's active environment, restored after choosing [MANAGE_ENVIRONMENTS]. */
    private var shownEnvironment = NO_ENVIRONMENT

    private val tabs = JBTabbedPane()
    private val errorBanner = EditorNotificationPanel(EditorNotificationPanel.Status.Error).apply { isVisible = false }
    private val root = JPanel(BorderLayout())

    init {
        val urlBar = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
            border = JBUI.Borders.empty(8)
            add(methodCombo, BorderLayout.WEST)
            add(urlField, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(4), 0)).apply {
                add(copyCurlButton)
                add(environmentCombo)
                add(sendButton)
            }, BorderLayout.EAST)
        }
        val north = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(errorBanner)
            add(urlBar)
            add(JPanel(BorderLayout()).apply { add(undefinedLabel, BorderLayout.WEST) })
        }

        tabs.addTab(SenderoBundle.message("editor.tab.params"), paramsTable.component)
        tabs.addTab(SenderoBundle.message("editor.tab.auth"), authPanel.component)
        tabs.addTab(SenderoBundle.message("editor.tab.headers"), headersTable.component)
        tabs.addTab(SenderoBundle.message("editor.tab.body"), bodyPanel.component)
        tabs.addTab(SenderoBundle.message("editor.tab.docs"), docsPanel.component)
        tabs.addTab(SenderoBundle.message("editor.tab.settings"), settingsPanel.component)
        tabs.addChangeListener {
            if (tabs.selectedIndex == TAB_SETTINGS) {
                settingsPanel.refreshDefault()
                refreshCookies()
            }
        }

        splitter.firstComponent = tabs
        splitter.secondComponent = responsePanel.component
        splitter.proportion = savedProportion(vertical = true)
        splitter.addPropertyChangeListener(Splitter.PROP_PROPORTION) {
            if (!updatingLayout) PropertiesComponent.getInstance().setValue(proportionKey(splitter.orientation), splitter.proportion.toString())
        }
        root.add(north, BorderLayout.NORTH)
        root.add(splitter, BorderLayout.CENTER)
        root.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = updateLayout()
        })
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(SenderoSettings.TOPIC, object : SenderoSettings.Listener {
            override fun collectionPathChanged() = Unit
            override fun layoutChanged() = updateLayout()
        })

        sendButton.addActionListener { withWriteIntent { if (inFlight != null) cancelSend() else send() } }
        // Ctrl+Enter sends from anywhere in the editor (also from the body's code editor).
        object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) {
                if (inFlight == null) send()
            }
        }.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK)), root, this)

        environmentCombo.addActionListener { if (!updatingEnvironments) environmentChosen() }
        environmentCombo.addPopupMenuListener(object : PopupMenuListenerAdapter() {
            override fun popupMenuWillBecomeVisible(e: PopupMenuEvent) = refreshEnvironments() // the YAML may have changed
        })
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(EnvironmentStore.TOPIC, EnvironmentStore.Listener { refreshEnvironments() })

        methodCombo.addActionListener { formChanged() }
        copyCurlButton.addActionListener { withWriteIntent { copyAsCurl() } }
        urlField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: SwingDocumentEvent) = urlChanged()
        })
        (urlField.document as? AbstractDocument)?.documentFilter = CurlPasteFilter()

        document?.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!writingDocument) reloadTimer.restart()
            }
        }, this)

        withWriteIntent { reloadFromDocument() }
        refreshEnvironments()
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
            auth = authPanel.auth,
            headers = headersTable.rows,
            body = withWriteIntent { bodyPanel.body }, // reads the code editor's document
            docs = docsPanel.docs,
            timeoutSeconds = settingsPanel.timeoutSeconds,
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

    private fun copyAsCurl() {
        paramsTable.stopEditing()
        headersTable.stopEditing()
        formChanged()
        val variables = try {
            EnvironmentStore.getInstance().variablesFor(file)
        } catch (e: InvalidRequestFileException) {
            responsePanel.showMessage(SenderoBundle.message("env.error.invalid", e.message ?: ""), isError = true)
            return
        }
        CurlClipboard.copy(current, variables, RequestStore.getInstance().baseDir(file), copyCurlButton)
    }

    private fun send() {
        // Commit cell edits in progress and save, so what is sent is what is on disk.
        paramsTable.stopEditing()
        headersTable.stopEditing()
        formChanged()
        save()

        val request = try {
            SenderoHttpService.getInstance().sender(CookiesDialog.jarFor(file)).send(current, EnvironmentStore.getInstance().variablesFor(file), timeout(), RequestStore.getInstance().baseDir(file))
        } catch (e: RequestBuildException) {
            responsePanel.showMessage(e.message.orEmpty(), isError = true)
            return
        } catch (e: InvalidRequestFileException) {
            responsePanel.showMessage(SenderoBundle.message("env.error.invalid", e.message.orEmpty()), isError = true)
            return
        }
        val sentSpec = current
        inFlight = request
        sendButton.text = SenderoBundle.message("editor.cancel")
        responsePanel.showLoading()

        request.result.whenComplete { response, error ->
            ApplicationManager.getApplication().invokeLater({
                if (inFlight !== request) return@invokeLater // cancelled, or the editor was closed
                inFlight = null
                sendButton.text = SenderoBundle.message("editor.send")
                SenderoHttpService.getInstance().saveCookies()
                when {
                    error is CancellationException -> responsePanel.showMessage(SenderoBundle.message("response.cancelled"), isError = false)
                    error != null -> {
                        val message = RequestSender.describe(error) +
                            if (RequestSender.isResponseTimeout(error)) "\n" + SenderoBundle.message("editor.timeout.hint", timeoutSeconds()) else ""
                        responsePanel.showMessage(message, isError = true)
                        HistoryStore.getInstance().recordError(file, sentSpec, message)
                    }
                    else -> {
                        withWriteIntent { responsePanel.showResponse(response) }
                        HistoryStore.getInstance().record(file, sentSpec, response)
                    }
                }
            }, ModalityState.any())
        }
    }

    /** The request's timeout, or the default in the settings; 0: no limit. */
    private fun timeoutSeconds(): Int = current.timeoutSeconds ?: SenderoSettings.getInstance().requestTimeoutSeconds

    private fun timeout(): Duration? = timeoutSeconds().takeIf { it > 0 }?.let { Duration.ofSeconds(it.toLong()) }

    /** The Settings tab says how many cookies the request's project folder keeps. */
    private fun refreshCookies() {
        settingsPanel.showCookies(EnvironmentStore.getInstance().folderOf(file)?.name, SenderoHttpService.getInstance().cookies(CookiesDialog.jarFor(file)).list().size)
    }

    private fun cancelSend() {
        val request = inFlight ?: return
        inFlight = null
        request.cancel()
        sendButton.text = SenderoBundle.message("editor.send")
        responsePanel.showMessage(SenderoBundle.message("response.cancelled"), isError = false)
    }

    // ---- variables

    /** What `{{` offers: the folder's variables, with the active environment's values, and the dynamic ones. */
    private fun variableSuggestions(): List<VariableSuggestion> {
        val store = EnvironmentStore.getInstance()
        val folder = store.folderOf(file) ?: return VariableSuggestions.of(emptyList(), null)
        val environments = try {
            store.load(folder)
        } catch (_: InvalidRequestFileException) {
            emptyList()
        }
        val active = store.activeName(folder)
        val dotEnv = store.dotEnv(environments.firstOrNull { it.name == active })?.variables().orEmpty()
        return VariableSuggestions.of(environments, active, dotEnv)
    }

    /** Shows, under the URL bar, the variables the request uses that the active environment does not define. */
    private fun updateUndefinedVariables() {
        val store = EnvironmentStore.getInstance()
        val environment = try {
            store.activeEnvironmentFor(file)
        } catch (_: InvalidRequestFileException) {
            null
        }
        val undefined = VariableSuggestions.undefined(current, store.allVariables(environment).keys)
        // `{{env.…}}` of an active environment get their own line: the cause is its .env file.
        val (fromFile, own) = undefined.partition { environment != null && DotEnv.isReserved(it) }
        val (secrets, missing) = own.partition { it in environment?.secretNames().orEmpty() }
        undefinedLabel.isVisible = undefined.isNotEmpty()
        if (!undefinedLabel.isVisible) return
        fun names(list: List<String>) = list.joinToString(", ") { "{{$it}}" }
        val folder = store.folderOf(file)
        val active = folder?.let(store::activeName)
        val lines = listOfNotNull(
            missing.takeIf { it.isNotEmpty() }?.let {
                when {
                    folder == null -> SenderoBundle.message("editor.undefined.topLevel", names(it))
                    active == null -> SenderoBundle.message("editor.undefined.noEnvironment", names(it))
                    else -> SenderoBundle.message("editor.undefined", names(it), active)
                }
            },
            secrets.takeIf { it.isNotEmpty() }?.let { SenderoBundle.message("editor.undefined.secret", names(it)) },
            fromFile.takeIf { it.isNotEmpty() }?.let {
                when (val result = store.dotEnv(environment)) {
                    null -> SenderoBundle.message("editor.undefined.dotEnv.noFile", names(it), active.orEmpty())
                    is DotEnvResult.Missing -> SenderoBundle.message("editor.undefined.dotEnv.missing", names(it), environment?.dotEnvFile.orEmpty())
                    is DotEnvResult.Unreadable -> SenderoBundle.message("editor.undefined.dotEnv.unreadable", names(it), result.message)
                    is DotEnvResult.Found -> SenderoBundle.message("editor.undefined.dotEnv", names(it), active.orEmpty())
                }
            },
        )
        undefinedLabel.text = lines.joinToString("   ")
    }

    // ---- layout

    /**
     * Puts the response below the request (vertical splitter) or on its right, as the settings say;
     * in auto mode by the editor's width, with some slack so it does not flip back and forth at the edge.
     */
    private fun updateLayout() {
        val width = root.width
        if (width <= 0) return
        val vertical = when (SenderoSettings.getInstance().responseLayout) {
            SenderoSettings.ResponseLayout.BOTTOM -> true
            SenderoSettings.ResponseLayout.RIGHT -> false
            SenderoSettings.ResponseLayout.AUTO -> if (splitter.orientation) width < JBUI.scale(SIDE_BY_SIDE_WIDTH) else width < JBUI.scale(SIDE_BY_SIDE_WIDTH - 120)
        }
        if (vertical == splitter.orientation) return
        updatingLayout = true
        try {
            splitter.orientation = vertical
            splitter.proportion = savedProportion(vertical)
        } finally {
            updatingLayout = false
        }
    }

    private fun proportionKey(vertical: Boolean) = if (vertical) "Sendero.RequestResponse.Proportion" else "Sendero.RequestResponse.Proportion.SideBySide"

    private fun savedProportion(vertical: Boolean): Float =
        PropertiesComponent.getInstance().getValue(proportionKey(vertical))?.toFloatOrNull()?.takeIf { it in 0.15f..0.85f }
            ?: if (vertical) 0.55f else 0.5f

    // ---- environments

    /** Fills the combo with the folder's environments and selects the active one. */
    private fun refreshEnvironments() {
        val store = EnvironmentStore.getInstance()
        val folder = store.folderOf(file)
        val names = try {
            folder?.let { store.load(it).map { env -> env.name } }.orEmpty()
        } catch (_: InvalidRequestFileException) {
            emptyList() // reported when sending or when opening the dialog
        }
        val active = folder?.let(store::activeName)?.takeIf { it in names } ?: NO_ENVIRONMENT
        val items = listOf(NO_ENVIRONMENT) + names + MANAGE_ENVIRONMENTS
        val model = environmentCombo.model as DefaultComboBoxModel<String>
        withEnvironmentUpdate {
            if ((0 until model.size).map(model::getElementAt) != items) {
                model.removeAllElements()
                model.addAll(items)
            }
            environmentCombo.selectedItem = active
        }
        shownEnvironment = active
        environmentCombo.isEnabled = folder != null
        environmentCombo.toolTipText = if (folder == null) SenderoBundle.message("env.topLevel") else null
        updateUndefinedVariables()
    }

    private fun environmentChosen() {
        val chosen = environmentCombo.selectedItem as? String ?: return
        if (chosen == MANAGE_ENVIRONMENTS) {
            // Not a real choice: put the active environment back and open the dialog once the popup has closed.
            withEnvironmentUpdate { environmentCombo.selectedItem = shownEnvironment }
            ApplicationManager.getApplication().invokeLater({ withWriteIntent { editEnvironments() } }, ModalityState.stateForComponent(root))
            return
        }
        shownEnvironment = chosen
        val store = EnvironmentStore.getInstance()
        val folder = store.folderOf(file) ?: return
        val name = chosen.takeIf { it != NO_ENVIRONMENT }
        if (name != store.activeName(folder)) store.setActive(folder, name)
    }

    private inline fun withEnvironmentUpdate(block: () -> Unit) {
        updatingEnvironments = true
        try {
            block()
        } finally {
            updatingEnvironments = false
        }
    }

    /** "No environment" in grey, the environments, and "Manage Environments…" below a separator. */
    private class EnvironmentRenderer : ListCellRenderer<String> {
        private val label = object : ColoredListCellRenderer<String>() {
            override fun customizeCellRenderer(list: JList<out String>, value: String?, index: Int, selected: Boolean, hasFocus: Boolean) {
                when (value) {
                    null, NO_ENVIRONMENT -> append(SenderoBundle.message("env.none"), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    MANAGE_ENVIRONMENTS -> append(SenderoBundle.message("env.manage"))
                    else -> append(value)
                }
            }
        }
        private val separated = JPanel(BorderLayout())
        private val separator = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(3, 4)
            add(JSeparator(), BorderLayout.CENTER)
        }

        override fun getListCellRendererComponent(
            list: JList<out String>, value: String?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
        ): Component {
            val cell = label.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus)
            // index -1 is the closed combo itself: no separator there.
            if (value != MANAGE_ENVIRONMENTS || index < 0) return cell
            separated.removeAll()
            separated.background = list.background
            separated.add(separator, BorderLayout.NORTH)
            separated.add(cell, BorderLayout.CENTER)
            return separated
        }
    }

    private fun editEnvironments() {
        val folder = EnvironmentStore.getInstance().folderOf(file) ?: return
        EnvironmentsDialog.showAndSave(project, folder)
        refreshEnvironments()
    }

    // ---- curl pasted in the URL bar

    /**
     * A curl command pasted (inserted in one go) into the URL bar replaces the request, as in Postman.
     * Typing "curl" key by key inserts one character at a time, so it is never taken for a paste.
     */
    private inner class CurlPasteFilter : DocumentFilter() {
        override fun insertString(fb: FilterBypass, offset: Int, text: String?, attr: AttributeSet?) {
            if (!takePastedCurl(text)) super.insertString(fb, offset, text, attr)
        }

        override fun replace(fb: FilterBypass, offset: Int, length: Int, text: String?, attrs: AttributeSet?) {
            if (!takePastedCurl(text)) super.replace(fb, offset, length, text, attrs)
        }

        private fun takePastedCurl(text: String?): Boolean {
            if (updatingForm || text == null || text.length < 6 || !CurlParser.looksLikeCurl(text)) return false
            // The document is being changed right now: replace the request once that is over.
            ApplicationManager.getApplication().invokeLater({ withWriteIntent { pasteCurl(text) } }, ModalityState.stateForComponent(root))
            return true
        }
    }

    private fun pasteCurl(text: String) {
        if (project.isDisposed || !file.isValid) return
        val imported = try {
            CurlParser.parse(text)
        } catch (e: CurlParseException) {
            responsePanel.showMessage(SenderoBundle.message("curl.paste.error", e.message ?: ""), isError = true)
            return
        }
        current = imported.spec.copy(name = current.name)
        fillForm(current)
        save()
        val lines = listOf(SenderoBundle.message("curl.paste.done", CurlImportDialog.summary(imported))) + imported.warnings.map { "⚠ $it" }
        responsePanel.showMessage(lines.joinToString("\n"), isError = false)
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
        authPanel.auth = spec.auth
        headersTable.rows = spec.headers
        bodyPanel.body = spec.body
        docsPanel.docs = spec.docs
        settingsPanel.timeoutSeconds = spec.timeoutSeconds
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
        updateUndefinedVariables()
        fun title(key: String, rows: List<KeyValue>): String {
            val count = rows.count { it.enabled && it.key.isNotBlank() }
            val name = SenderoBundle.message(key)
            return if (count == 0) name else SenderoBundle.message("editor.tab.count", name, count)
        }
        tabs.setTitleAt(TAB_PARAMS, title("editor.tab.params", current.params))
        tabs.setTitleAt(TAB_AUTH, if (current.auth.type == AuthType.NONE) SenderoBundle.message("editor.tab.auth") else SenderoBundle.message("editor.tab.auth.type", AuthPanel.label(current.auth.type)))
        tabs.setTitleAt(TAB_HEADERS, title("editor.tab.headers", current.headers))
        tabs.setTitleAt(TAB_DOCS, SenderoBundle.message(if (current.docs.isBlank()) "editor.tab.docs" else "editor.tab.docs.filled"))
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
        const val NO_ENVIRONMENT = ""

        /** Editors at least this wide (unscaled pixels) show the response on the right in auto mode. */
        const val SIDE_BY_SIDE_WIDTH = 1100
        const val TAB_PARAMS = 0
        const val TAB_AUTH = 1
        const val TAB_HEADERS = 2
        const val TAB_DOCS = 4
        const val TAB_SETTINGS = 5
        const val MANAGE_ENVIRONMENTS = "\u0000manage" // cannot be an environment name
    }
}
