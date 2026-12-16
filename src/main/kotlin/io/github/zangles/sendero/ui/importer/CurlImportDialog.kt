package io.github.zangles.sendero.ui.importer

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.importer.CurlImport
import io.github.zangles.sendero.importer.CurlParseException
import io.github.zangles.sendero.importer.CurlParser
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.BodyType
import java.awt.BorderLayout
import java.awt.datatransfer.DataFlavor
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

/** Asks for a curl command and shows, as it is typed, what the request will be. */
class CurlImportDialog(project: Project) : DialogWrapper(project) {

    private val textArea = JBTextArea(14, 90).apply {
        lineWrap = true
        font = EditorColorsManager.getInstance().globalScheme.getFont(EditorFontType.PLAIN)
    }
    private val preview = JBLabel().apply {
        verticalAlignment = JBLabel.TOP
        border = JBUI.Borders.emptyTop(8)
    }

    var result: CurlImport? = null
        private set

    init {
        title = SenderoBundle.message("curl.dialog.title")
        setOKButtonText(SenderoBundle.message("curl.dialog.ok"))
        CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)
            ?.takeIf(CurlParser::looksLikeCurl)
            ?.let { textArea.text = it.trim() }
        textArea.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = updatePreview()
        })
        init()
        updatePreview()
    }

    override fun createCenterPanel(): JComponent = JPanel(BorderLayout()).apply {
        add(JBLabel(SenderoBundle.message("curl.dialog.message")).apply { border = JBUI.Borders.emptyBottom(6) }, BorderLayout.NORTH)
        add(JBScrollPane(textArea), BorderLayout.CENTER)
        add(preview, BorderLayout.SOUTH)
    }

    override fun getPreferredFocusedComponent(): JComponent = textArea

    private fun updatePreview() {
        val text = textArea.text
        result = null
        if (text.isBlank()) {
            preview.text = ""
            isOKActionEnabled = false
            return
        }
        try {
            val imported = CurlParser.parse(text)
            result = imported
            preview.foreground = UIUtil.getLabelForeground()
            preview.text = html(imported)
            isOKActionEnabled = true
        } catch (e: CurlParseException) {
            preview.foreground = JBColor.RED
            preview.text = e.message
            isOKActionEnabled = false
        }
    }

    private fun html(imported: CurlImport): String {
        val escape = StringUtil::escapeXmlEntities
        val spec = imported.spec
        val lines = buildString {
            append("<b>").append(escape(spec.method)).append("</b> ").append(escape(spec.url)).append("<br>")
            append(escape(summary(imported)))
            for (warning in imported.warnings) append("<br>⚠ ").append(escape(warning))
        }
        return "<html>$lines</html>"
    }

    companion object {
        /** Shows the dialog; the parsed request, or null when cancelled. */
        fun ask(project: Project): CurlImport? {
            val dialog = CurlImportDialog(project)
            return if (dialog.showAndGet()) dialog.result else null
        }

        /** One line on what was read, such as "2 params · 3 headers · JSON body · Bearer token". */
        fun summary(imported: CurlImport): String {
            val spec = imported.spec
            val parts = mutableListOf<String>()
            if (spec.params.isNotEmpty()) parts += SenderoBundle.message("curl.summary.params", spec.params.size)
            if (spec.headers.isNotEmpty()) parts += SenderoBundle.message("curl.summary.headers", spec.headers.size)
            when (spec.body.type) {
                BodyType.NONE -> Unit
                BodyType.FORM_URLENCODED -> parts += SenderoBundle.message("curl.summary.form", spec.body.form.size)
                BodyType.MULTIPART -> parts += SenderoBundle.message("curl.summary.multipart", spec.body.multipart.size, spec.body.multipart.count { it.file })
                BodyType.FILE -> parts += SenderoBundle.message("curl.summary.file", spec.body.file.substringAfterLast('/').substringAfterLast('\\'))
                else -> parts += SenderoBundle.message("curl.summary.body", spec.body.type.id.uppercase())
            }
            when (spec.auth.type) {
                AuthType.NONE -> Unit
                AuthType.BEARER -> parts += SenderoBundle.message("auth.type.bearer")
                AuthType.BASIC -> parts += SenderoBundle.message("auth.type.basic")
            }
            return parts.joinToString(" · ").ifEmpty { SenderoBundle.message("curl.summary.empty") }
        }
    }
}
