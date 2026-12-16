package io.github.zangles.sendero.ui.history

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.history.HistoryEntry
import io.github.zangles.sendero.history.HistoryStore
import io.github.zangles.sendero.http.HttpStatus
import io.github.zangles.sendero.ui.MethodStyle
import io.github.zangles.sendero.ui.response.ResponsePanel
import io.github.zangles.sendero.ui.withWriteIntent
import java.awt.BorderLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/** The History tab of the Sendero tool window: sent requests, newest first. */
class HistoryPanel(private val project: Project, parentDisposable: Disposable) : SimpleToolWindowPanel(true, true) {

    private val store = HistoryStore.getInstance()
    private val model = CollectionListModel<HistoryEntry>()
    private val list = JBList(model)
    private val filterField = SearchTextField(false)
    private var all: List<HistoryEntry> = emptyList()

    init {
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = Renderer()
        list.emptyText.text = SenderoBundle.message("history.empty")
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e) && e.clickCount == 2) selected()?.let { withWriteIntent { showDetails(it) } }
            }
        })
        list.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) selected()?.let { withWriteIntent { showDetails(it) } }
            }
        })

        filterField.textEditor.emptyText.text = SenderoBundle.message("history.filter.placeholder")
        filterField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = applyFilter()
        })

        val delete = DeleteAction()
        delete.registerCustomShortcutSet(CommonShortcuts.getDelete(), list)
        val toolbarActions = DefaultActionGroup(ClearAction())
        val popupActions = DefaultActionGroup(DetailsAction(), OpenRequestAction(), Separator.getInstance(), delete)
        val toolbar = ActionManager.getInstance().createActionToolbar("Sendero.History", toolbarActions, true)
        toolbar.targetComponent = list
        // A title, since the history shares the tool window with the collection.
        setToolbar(JPanel(BorderLayout()).apply {
            add(JBLabel(SenderoBundle.message("history.title")).apply {
                font = JBFont.label().asBold()
                border = JBUI.Borders.emptyLeft(8)
            }, BorderLayout.WEST)
            add(toolbar.component, BorderLayout.EAST)
        })
        setContent(JPanel(BorderLayout()).apply {
            add(filterField.apply { border = JBUI.Borders.empty(2, 4) }, BorderLayout.NORTH)
            add(ScrollPaneFactory.createScrollPane(list, true), BorderLayout.CENTER)
        })
        PopupHandler.installPopupMenu(list, popupActions, "Sendero.HistoryPopup")

        ApplicationManager.getApplication().messageBus.connect(parentDisposable)
            .subscribe(HistoryStore.TOPIC, HistoryStore.Listener { reload() })
        reload()
    }

    private fun reload() {
        ApplicationManager.getApplication().executeOnPooledThread {
            val entries = store.list()
            ApplicationManager.getApplication().invokeLater({
                all = entries
                applyFilter()
            }, { project.isDisposed })
        }
    }

    private fun applyFilter() {
        val terms = filterField.text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val selectedId = selected()?.id
        val shown = all.filter { entry ->
            val text = "${entry.spec.method} ${entry.spec.name} ${entry.url} ${entry.status ?: ""} ${entry.environment.orEmpty()}".lowercase()
            terms.all { it in text }
        }
        model.replaceAll(shown)
        shown.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 }?.let { list.selectedIndex = it }
    }

    private fun selected(): HistoryEntry? = list.selectedValue

    private fun showDetails(entry: HistoryEntry) {
        HistoryEntryDialog(project, entry).show()
    }

    private fun openRequest(entry: HistoryEntry) {
        val file = store.requestFile(entry)
        if (file == null) {
            Messages.showInfoMessage(project, SenderoBundle.message("history.request.gone"), SenderoBundle.message("history.title"))
            return
        }
        OpenFileDescriptor(project, file).navigate(true)
    }

    private inner class Renderer : ColoredListCellRenderer<HistoryEntry>() {
        override fun customizeCellRenderer(list: JList<out HistoryEntry>, value: HistoryEntry?, index: Int, selected: Boolean, hasFocus: Boolean) {
            val entry = value ?: return
            append(time(entry), SimpleTextAttributes.GRAYED_ATTRIBUTES)
            append("  ")
            append(MethodStyle.shortLabel(entry.spec.method), SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD or SimpleTextAttributes.STYLE_SMALLER, MethodStyle.color(entry.spec.method)))
            append("  ")
            append(entry.spec.name)
            append("  ")
            if (entry.status != null) {
                append(entry.status.toString(), SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD, ResponsePanel.statusColor(entry.status)))
                append("  ${entry.durationMs} ms", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            } else {
                append(SenderoBundle.message("history.noResponse"), SimpleTextAttributes.ERROR_ATTRIBUTES)
            }
            entry.environment?.let { append("  $it", SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES) }
            toolTipText = listOfNotNull(entry.url, entry.status?.let { "$it ${HttpStatus.phrase(it)}" }, entry.error).joinToString("\n")
        }

        private fun time(entry: HistoryEntry): String {
            val local = entry.time.atZone(ZoneId.systemDefault())
            return if (local.toLocalDate() == LocalDate.now()) TODAY.format(local) else OTHER_DAY.format(local)
        }
    }

    private abstract inner class EntryAction(text: String, icon: javax.swing.Icon? = null) : DumbAwareAction(text, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selected() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            selected()?.let(::perform)
        }

        abstract fun perform(entry: HistoryEntry)
    }

    private inner class DetailsAction : EntryAction(SenderoBundle.message("history.action.details")) {
        override fun perform(entry: HistoryEntry) = showDetails(entry)
    }

    private inner class OpenRequestAction : EntryAction(SenderoBundle.message("history.action.open")) {
        override fun perform(entry: HistoryEntry) = openRequest(entry)
    }

    private inner class DeleteAction : EntryAction(SenderoBundle.message("history.action.delete"), AllIcons.General.Remove) {
        override fun perform(entry: HistoryEntry) = store.delete(entry)
    }

    private inner class ClearAction : DumbAwareAction(SenderoBundle.message("history.action.clear"), null, AllIcons.Actions.GC) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = all.isNotEmpty()
        }

        override fun actionPerformed(e: AnActionEvent) {
            val answer = Messages.showYesNoDialog(
                project, SenderoBundle.message("history.clear.confirm"), SenderoBundle.message("history.title"), Messages.getQuestionIcon(),
            )
            if (answer == Messages.YES) store.clear()
        }
    }

    private companion object {
        val TODAY: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        val OTHER_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    }
}
