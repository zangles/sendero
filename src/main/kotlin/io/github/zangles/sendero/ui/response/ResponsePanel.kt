package io.github.zangles.sendero.ui.response

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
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
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.table.DefaultTableModel

/** The lower half of the request editor: nothing yet, sending, a message (error or cancelled), or a response. */
class ResponsePanel(project: Project) {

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

        val statusBar = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(12), JBUI.scale(4))).apply {
            add(statusLabel)
            add(timeLabel)
            add(sizeLabel)
            add(warningLabel)
        }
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

    private fun statusColor(code: Int) = when (code) {
        in 200..299 -> JBColor(0x1E8E3E, 0x6AAB73)
        in 300..399 -> JBColor(0x2C64C9, 0x5C92F5)
        in 400..499 -> JBColor(0xB76E00, 0xE0A24A)
        else -> JBColor(0xC9342F, 0xF0716A)
    }

    private fun formatDuration(ms: Long): String = if (ms < 1000) "$ms ms" else String.format("%.2f s", ms / 1000.0)

    private companion object {
        /** Larger bodies are shown cut: a multi-megabyte document makes the viewer slow. */
        const val MAX_DISPLAY_BYTES = 5 * 1024 * 1024
    }
}
