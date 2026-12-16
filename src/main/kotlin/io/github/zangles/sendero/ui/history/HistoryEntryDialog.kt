package io.github.zangles.sendero.ui.history

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTabbedPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.history.HistoryEntry
import io.github.zangles.sendero.history.HistoryStore
import io.github.zangles.sendero.http.ResponseData
import io.github.zangles.sendero.storage.RequestYaml
import io.github.zangles.sendero.ui.response.ResponsePanel
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.ActionEvent
import java.net.URI
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** A history entry: the response as it came, and the request as it was saved then. */
class HistoryEntryDialog(private val project: Project, private val entry: HistoryEntry) :
    DialogWrapper(project, true, IdeModalityType.MODELESS) {

    private val store = HistoryStore.getInstance()

    init {
        title = SenderoBundle.message("history.dialog.title", entry.spec.name)
        setCancelButtonText(SenderoBundle.message("history.dialog.close"))
        init()
    }

    override fun createActions(): Array<Action> = arrayOf(cancelAction)

    override fun createLeftSideActions(): Array<Action> {
        val open = object : AbstractAction(SenderoBundle.message("history.action.open")) {
            override fun actionPerformed(e: ActionEvent) {
                store.requestFile(entry)?.let { OpenFileDescriptor(project, it).navigate(true) }
                close(OK_EXIT_CODE)
            }
        }
        open.isEnabled = store.requestFile(entry) != null
        return arrayOf(open)
    }

    override fun createCenterPanel(): JComponent {
        val time = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss").format(entry.time.atZone(ZoneId.systemDefault()))
        val info = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.emptyBottom(8)
            add(JBLabel("${entry.spec.method}  ${entry.url}").apply { setCopyable(true) })
            val details = listOfNotNull(time, entry.environment?.let { SenderoBundle.message("history.dialog.environment", it) }, entry.requestPath)
            add(JBLabel(details.joinToString(" · ")).apply { foreground = UIUtil.getContextHelpForeground() })
        }

        val response = ResponsePanel(project)
        if (entry.status != null) {
            val warnings = if (entry.bodyTruncated) listOf(SenderoBundle.message("history.dialog.truncated")) else emptyList()
            response.showResponse(ResponseData(entry.status, entry.responseHeaders, store.body(entry), entry.durationMs, safeUri(entry.url), warnings))
        } else {
            response.showMessage(entry.error ?: SenderoBundle.message("history.noResponse"), isError = true)
        }
        val yamlType = FileTypeManager.getInstance().getFileTypeByExtension("yaml")
        val request = EditorTextField(EditorFactory.getInstance().createDocument(RequestYaml.write(entry.spec)), project, yamlType, true, false)

        val tabs = JBTabbedPane().apply {
            addTab(SenderoBundle.message("history.dialog.response"), response.component)
            addTab(SenderoBundle.message("history.dialog.request"), request)
        }
        return JPanel(BorderLayout()).apply {
            add(info, BorderLayout.NORTH)
            add(tabs, BorderLayout.CENTER)
            preferredSize = Dimension(JBUI.scale(800), JBUI.scale(560))
        }
    }

    override fun getDimensionServiceKey() = "Sendero.HistoryEntryDialog"

    private fun safeUri(text: String): URI = runCatching { URI(text) }.getOrDefault(URI("http://invalid"))
}
