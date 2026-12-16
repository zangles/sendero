package io.github.zangles.sendero.ui.response

import com.intellij.icons.AllIcons
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.FileSaverDescriptor
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.EditorTextField
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTabbedPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.http.HttpStatus
import io.github.zangles.sendero.http.ResponseData
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagLayout
import java.io.IOException
import java.nio.file.Files
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.table.DefaultTableModel

/** The lower half of the request editor: nothing yet, sending, a message (error or cancelled), or a response. */
class ResponsePanel(private val project: Project) {

    private enum class Card { EMPTY, LOADING, MESSAGE, RESPONSE }

    private val cards = CardLayout()
    val component = JPanel(cards)

    private val messageArea = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        border = JBUI.Borders.empty(12)
    }

    private val statusLabel = JBLabel()
    private val timeLabel = JBLabel()
    private val sizeLabel = JBLabel()
    private val warningLabel = JBLabel().apply { foreground = JBColor.ORANGE }
    private val tabs = JBTabbedPane()

    private val bodyViewer = EditorTextField(EditorFactory.getInstance().createDocument(""), project, PlainTextFileType.INSTANCE, true, false).apply {
        setFontInheritedFromLAF(false)
        addSettingsProvider { editor ->
            editor.setVerticalScrollbarVisible(true)
            editor.setHorizontalScrollbarVisible(true)
            editor.settings.isLineNumbersShown = true
            editor.settings.isFoldingOutlineShown = true
            editor.settings.isUseSoftWraps = false
            editor.settings.isCaretRowShown = false
        }
    }
    private var bodyFileType: FileType = PlainTextFileType.INSTANCE

    private val searchButton = toolbarButton(AllIcons.Actions.Search, SenderoBundle.message("response.search.tooltip"))
    private val saveButton = toolbarButton(AllIcons.Actions.MenuSaveall, SenderoBundle.message("response.save.tooltip"))

    /** The response on show, for saving its body. */
    var shownResponse: ResponseData? = null
        private set

    private val headersModel = object : DefaultTableModel(
        arrayOf(SenderoBundle.message("response.headers.name"), SenderoBundle.message("response.headers.value")), 0,
    ) {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    init {
        val empty = JBPanelWithEmptyText().withEmptyText(SenderoBundle.message("editor.response.empty"))
        val loading = JPanel(GridBagLayout()).apply {
            add(JBLabel(SenderoBundle.message("response.sending"), AnimatedIcon.Default(), SwingConstants.LEFT))
        }
        val message = JPanel(BorderLayout()).apply { add(messageArea, BorderLayout.NORTH) }

        val statusInfo = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(12), JBUI.scale(4))).apply {
            add(statusLabel)
            add(timeLabel)
            add(sizeLabel)
            add(warningLabel)
        }
        val statusActions = JPanel(FlowLayout(FlowLayout.RIGHT, JBUI.scale(2), JBUI.scale(2))).apply {
            add(searchButton)
            add(saveButton)
        }
        val statusBar = JPanel(BorderLayout()).apply {
            add(statusInfo, BorderLayout.CENTER)
            add(statusActions, BorderLayout.EAST)
        }
        searchButton.addActionListener { searchBody() }
        saveButton.addActionListener { saveBody() }
        statusLabel.font = statusLabel.font.deriveFont(Font.BOLD)
        listOf(timeLabel, sizeLabel).forEach { it.foreground = UIUtil.getContextHelpForeground() }

        val headersTable = JBTable(headersModel).apply {
            setShowGrid(true)
            gridColor = JBColor.border()
            tableHeader.reorderingAllowed = false
        }
        tabs.addTab(SenderoBundle.message("response.tab.body"), bodyViewer)
        tabs.addTab(SenderoBundle.message("response.tab.headers"), JBScrollPane(headersTable))

        val response = JPanel(BorderLayout()).apply {
            add(statusBar, BorderLayout.NORTH)
            add(tabs, BorderLayout.CENTER)
        }

        component.add(empty, Card.EMPTY.name)
        component.add(loading, Card.LOADING.name)
        component.add(message, Card.MESSAGE.name)
        component.add(response, Card.RESPONSE.name)
        cards.show(component, Card.EMPTY.name)
    }

    fun showLoading() = cards.show(component, Card.LOADING.name)

    fun showMessage(text: String, isError: Boolean) {
        messageArea.text = text
        messageArea.foreground = if (isError) JBColor.RED else UIUtil.getContextHelpForeground()
        cards.show(component, Card.MESSAGE.name)
    }

    /** Must run with the write-intent lock: it replaces the viewer's document text. */
    fun showResponse(response: ResponseData) {
        shownResponse = response
        searchButton.isEnabled = response.body.isNotEmpty()
        saveButton.isEnabled = response.body.isNotEmpty()
        val code = response.statusCode
        statusLabel.text = "$code ${HttpStatus.phrase(code)}".trim()
        statusLabel.foreground = statusColor(code)
        statusLabel.toolTipText = response.uri.toString()
        timeLabel.text = formatDuration(response.durationMs)
        sizeLabel.text = StringUtil.formatFileSize(response.body.size.toLong())
        warningLabel.text = response.warnings.joinToString("; ")
        warningLabel.isVisible = response.warnings.isNotEmpty()

        val (text, fileType) = displayBody(response)
        if (fileType != bodyFileType) {
            bodyFileType = fileType
            bodyViewer.setFileType(fileType)
        }
        bodyViewer.text = text
        bodyViewer.editor?.let { editor ->
            editor.caretModel.moveToOffset(0)
            editor.scrollingModel.scrollVertically(0)
        }

        headersModel.rowCount = 0
        response.headers.forEach { (name, value) -> headersModel.addRow(arrayOf(name, value)) }
        tabs.setTitleAt(1, SenderoBundle.message("response.tab.headers.count", response.headers.size))

        tabs.selectedIndex = 0
        cards.show(component, Card.RESPONSE.name)
    }

    /** Opens the IDE's find bar on the body, as Ctrl+F does in the viewer. */
    private fun searchBody() {
        tabs.selectedIndex = 0
        val editor = bodyViewer.editor ?: return
        val action = ActionManager.getInstance().getAction(IdeActions.ACTION_FIND) ?: return
        IdeFocusManager.getInstance(project).requestFocus(editor.contentComponent, true).doWhenDone {
            val context = DataManager.getInstance().getDataContext(editor.contentComponent)
            ActionUtil.performAction(action, AnActionEvent.createEvent(action, context, null, ActionPlaces.UNKNOWN, ActionUiKind.NONE, null))
        }
    }

    /** Saves the body as received (not the pretty-printed view) to a file the user picks. */
    private fun saveBody() {
        val response = shownResponse ?: return
        val extension = ResponseFiles.extension(response.contentType)
        val descriptor = FileSaverDescriptor(SenderoBundle.message("response.save.title"), "", extension)
        val target = FileChooserFactory.getInstance().createSaveFileDialog(descriptor, project)
            .save(null as VirtualFile?, ResponseFiles.defaultName(response.uri, extension)) ?: return
        try {
            Files.write(target.file.toPath(), response.body)
            target.virtualFile // refreshes the VFS so the IDE sees the file
        } catch (e: IOException) {
            Messages.showErrorDialog(project, e.message ?: e.toString(), SenderoBundle.message("response.save.title"))
        }
    }

    private fun toolbarButton(icon: Icon, tooltip: String) = JButton(icon).apply {
        toolTipText = tooltip
        putClientProperty("JButton.buttonType", "toolbar")
        isFocusable = false
    }

    private fun displayBody(response: ResponseData): Pair<String, FileType> {
        val contentType = response.contentType?.lowercase().orEmpty()
        if (response.body.isEmpty()) return SenderoBundle.message("response.body.empty") to PlainTextFileType.INSTANCE
        if (isBinary(contentType, response.body)) {
            val type = contentType.substringBefore(';').ifEmpty { "unknown type" }
            return SenderoBundle.message("response.body.binary", type, StringUtil.formatFileSize(response.body.size.toLong())) to PlainTextFileType.INSTANCE
        }
        var text = StringUtil.convertLineSeparators(response.text(MAX_DISPLAY_BYTES))
        val truncated = response.body.size > MAX_DISPLAY_BYTES
        val fileType = when {
            "json" in contentType || (contentType.isEmpty() && text.trimStart().startsWith("{")) -> {
                if (!truncated) text = JsonPretty.format(text) ?: text
                stdFileType("JSON")
            }
            "html" in contentType -> stdFileType("HTML")
            "xml" in contentType -> stdFileType("XML")
            else -> PlainTextFileType.INSTANCE
        }
        if (truncated) {
            text += "\n\n" + SenderoBundle.message(
                "response.body.truncated",
                StringUtil.formatFileSize(MAX_DISPLAY_BYTES.toLong()),
                StringUtil.formatFileSize(response.body.size.toLong()),
            )
        }
        return text to fileType
    }

    private fun isBinary(contentType: String, body: ByteArray): Boolean {
        val textual = contentType.startsWith("text/") || listOf("json", "xml", "javascript", "html", "x-www-form-urlencoded", "yaml", "csv").any { it in contentType }
        if (textual) return false
        if (listOf("image/", "audio/", "video/", "font/", "octet-stream", "pdf", "zip", "gzip").any { it in contentType }) return true
        return (0 until minOf(body.size, 1024)).any { body[it] == 0.toByte() }
    }

    private fun stdFileType(name: String): FileType = FileTypeManager.getInstance().getStdFileType(name)


    private fun formatDuration(ms: Long): String = if (ms < 1000) "$ms ms" else String.format("%.2f s", ms / 1000.0)

    companion object {
        /** The color for an HTTP status: green for 2xx, blue 3xx, orange 4xx, red 5xx. */
        fun statusColor(code: Int): JBColor = when (code) {
            in 200..299 -> JBColor(0x1E8E3E, 0x6AAB73)
            in 300..399 -> JBColor(0x2C64C9, 0x5C92F5)
            in 400..499 -> JBColor(0xB76E00, 0xE0A24A)
            else -> JBColor(0xC9342F, 0xF0716A)
        }

        /** Larger bodies are shown cut: a multi-megabyte document makes the viewer slow. */
        private const val MAX_DISPLAY_BYTES = 5 * 1024 * 1024
    }
}
