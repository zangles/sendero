package io.github.zangles.sendero.ui.cookies

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.http.SenderoHttpService
import io.github.zangles.sendero.http.StoredCookie
import io.github.zangles.sendero.storage.EnvironmentStore
import java.awt.BorderLayout
import java.awt.Dimension
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel

/** The cookies a project folder keeps: see them, delete some or all. Changes apply on OK. */
class CookiesDialog private constructor(project: Project, private val jar: String, folderName: String?) : DialogWrapper(project) {

    private val cookies = SenderoHttpService.getInstance().cookies(jar).list().toMutableList()
    private val removed = mutableListOf<StoredCookie>()
    private val model = Model()
    private val table = JBTable(model).apply {
        setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION)
        emptyText.text = SenderoBundle.message("cookies.empty")
        columnModel.getColumn(COLUMN_VALUE).preferredWidth = JBUI.scale(260)
    }

    init {
        title = if (folderName == null) SenderoBundle.message("cookies.title.topLevel") else SenderoBundle.message("cookies.title", folderName)
        setOKButtonText(SenderoBundle.message("cookies.save"))
        init()
    }

    override fun createCenterPanel(): JComponent {
        val clear = object : DumbAwareAction(SenderoBundle.message("cookies.clear"), null, AllIcons.Actions.GC) {
            override fun actionPerformed(e: AnActionEvent) {
                removed += cookies
                cookies.clear()
                model.fireTableDataChanged()
            }

            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = cookies.isNotEmpty()
            }

            override fun getActionUpdateThread() = ActionUpdateThread.EDT
        }
        val decorated = ToolbarDecorator.createDecorator(table)
            .disableAddAction()
            .disableUpDownActions()
            .setRemoveAction {
                table.selectedRows.sortedDescending().forEach { removed += cookies.removeAt(it) }
                model.fireTableDataChanged()
            }
            .addExtraAction(clear)
            .createPanel()
        return JPanel(BorderLayout(0, JBUI.scale(6))).apply {
            add(decorated, BorderLayout.CENTER)
            add(JBLabel(SenderoBundle.message("cookies.comment")).apply {
                foreground = UIUtil.getContextHelpForeground()
            }, BorderLayout.SOUTH)
            preferredSize = Dimension(JBUI.scale(720), JBUI.scale(360))
        }
    }

    override fun doOKAction() {
        val service = SenderoHttpService.getInstance()
        val jarCookies = service.cookies(jar)
        removed.forEach(jarCookies::remove)
        service.saveCookies()
        super.doOKAction()
    }

    override fun getDimensionServiceKey() = "Sendero.CookiesDialog"

    private inner class Model : AbstractTableModel() {
        private val columns = listOf("cookies.column.domain", "cookies.column.name", "cookies.column.value", "cookies.column.path", "cookies.column.expires")

        override fun getRowCount() = cookies.size
        override fun getColumnCount() = columns.size
        override fun getColumnName(column: Int): String = SenderoBundle.message(columns[column])

        override fun getValueAt(row: Int, column: Int): Any {
            val cookie = cookies[row]
            return when (column) {
                0 -> cookie.domain
                1 -> cookie.name
                COLUMN_VALUE -> cookie.value
                3 -> cookie.path
                else -> cookie.expires?.let { EXPIRES.format(it.atZone(ZoneId.systemDefault())) } ?: SenderoBundle.message("cookies.session")
            }
        }
    }

    companion object {
        private const val COLUMN_VALUE = 2
        private val EXPIRES: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")

        /** The cookie jar of the project folder [file] is in ("" for requests at the top level). */
        fun jarFor(file: VirtualFile): String = EnvironmentStore.getInstance().folderOf(file)?.name.orEmpty()

        /** Opens the cookies of the project folder [file] (a request or folder) belongs to. */
        fun show(project: Project, file: VirtualFile) {
            val folder = EnvironmentStore.getInstance().folderOf(file)
            CookiesDialog(project, folder?.name.orEmpty(), folder?.name).show()
        }
    }
}
