package io.github.zangles.sendero.ui.environment

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.InputValidator
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.CollectionListModel
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.DotEnv
import io.github.zangles.sendero.storage.DotEnvCache
import io.github.zangles.sendero.storage.DotEnvResult
import io.github.zangles.sendero.storage.EnvironmentStore
import io.github.zangles.sendero.storage.EnvironmentYaml
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.ui.editor.KeyValueTable
import java.awt.BorderLayout
import java.awt.CardLayout
import java.io.IOException
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.event.DocumentEvent

/** Edits the environments of a project folder: the list on the left, the selected one's variables on the right. */
class EnvironmentsDialog private constructor(
    private val project: Project,
    private val folder: VirtualFile,
    initial: List<Environment>,
) : DialogWrapper(project) {

    private val working = initial.toMutableList()
    private val listModel = CollectionListModel(initial.map { it.name })
    private val list = JBList(listModel).apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private val variables = KeyValueTable(
        SenderoBundle.message("env.dialog.variable"),
        SenderoBundle.message("editor.table.value"),
        secrets = true,
    ) {}
    private val dotEnvField = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(
            project,
            FileChooserDescriptorFactory.singleFile().withShowHiddenFiles(true).withTitle(SenderoBundle.message("env.dialog.dotEnv.browse")),
        )
        // A width that does not follow the text: a long path must not push the list aside.
        textField.columns = 20
        textField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = updateDotEnvKeys()
        })
    }
    private val dotEnvKeys = JBLabel().apply {
        foreground = UIUtil.getContextHelpForeground()
        minimumSize = JBUI.size(0, 0)
    }
    private val cards = CardLayout()
    private val right = JPanel(cards)
    private var shown = -1

    init {
        title = SenderoBundle.message("env.dialog.title", folder.name)
        list.addListSelectionListener { e ->
            if (!e.valueIsAdjusting) {
                storeShown()
                show(list.selectedIndex)
            }
        }
        init()
        if (working.isNotEmpty()) list.selectedIndex = 0 else show(-1)
    }

    override fun createCenterPanel(): JComponent {
        val left = ToolbarDecorator.createDecorator(list)
            .setAddAction { addEnvironment() }
            .setRemoveAction { removeEnvironment() }
            .setEditAction { renameEnvironment() }
            .disableUpDownActions()
            .createPanel()

        val empty = JBLabel(SenderoBundle.message("env.dialog.empty"), SwingConstants.CENTER).apply {
            foreground = UIUtil.getContextHelpForeground()
        }
        right.add(empty, EMPTY)
        val dotEnvRow = FormBuilder.createFormBuilder()
            .addLabeledComponent(SenderoBundle.message("env.dialog.dotEnv"), dotEnvField)
            .addComponentToRightColumn(dotEnvKeys, 0)
            .panel.apply { border = JBUI.Borders.emptyBottom(6) }
        right.add(JPanel(BorderLayout()).apply {
            add(dotEnvRow, BorderLayout.NORTH)
            add(variables.component, BorderLayout.CENTER)
        }, TABLE)

        val note = JBLabel(SenderoBundle.message("env.dialog.note", "${folder.name}/${EnvironmentYaml.FILE_NAME}")).apply {
            foreground = UIUtil.getContextHelpForeground()
            border = JBUI.Borders.emptyTop(6)
        }
        return JPanel(BorderLayout()).apply {
            add(OnePixelSplitter(false, 0.3f).apply {
                firstComponent = left
                secondComponent = right
            }, BorderLayout.CENTER)
            add(note, BorderLayout.SOUTH)
            preferredSize = JBUI.size(720, 420)
        }
    }

    override fun getPreferredFocusedComponent(): JComponent = list

    /** The environments as edited, including the variables table being edited. */
    fun result(): List<Environment> {
        storeShown()
        return working.toList()
    }

    private fun storeShown() {
        if (shown !in working.indices) return
        variables.stopEditing()
        working[shown] = working[shown].copy(variables = variables.rows, dotEnvFile = dotEnvField.text.trim().ifEmpty { null })
    }

    private fun show(index: Int) {
        shown = index
        if (index in working.indices) {
            variables.rows = working[index].variables
            dotEnvField.text = working[index].dotEnvFile.orEmpty()
            cards.show(right, TABLE)
        } else {
            cards.show(right, EMPTY)
        }
    }

    /** Under the file field: how many variables the `.env` file has, or why there are none. */
    private fun updateDotEnvKeys() {
        val text = dotEnvField.text.trim()
        val path = SenderoSettings.parsePath(text)
        val result = path?.let { DotEnvCache().read(it) }
        dotEnvKeys.toolTipText = (result as? DotEnvResult.Unreadable)?.message
        dotEnvKeys.text = when {
            text.isEmpty() -> SenderoBundle.message("env.dialog.dotEnv.hint")
            path == null -> SenderoBundle.message("env.dialog.dotEnv.relative")
            else -> when (result) {
                null -> ""
                is DotEnvResult.Missing -> SenderoBundle.message("env.dialog.dotEnv.missing")
                is DotEnvResult.Unreadable -> SenderoBundle.message("env.dialog.dotEnv.unreadable")
                is DotEnvResult.Found -> if (result.variables.isEmpty()) {
                    SenderoBundle.message("env.dialog.dotEnv.noKeys")
                } else {
                    SenderoBundle.message("env.dialog.dotEnv.keys", result.variables.size)
                }
            }
        }
    }

    override fun doOKAction() {
        val environments = result()
        for ((index, env) in environments.withIndex()) {
            val reserved = env.variables.filter { it.key.isNotBlank() && DotEnv.isReserved(it.key) }
            val problem = when {
                reserved.isNotEmpty() -> SenderoBundle.message("env.dialog.reserved", reserved.joinToString(", ") { it.key.trim() }, env.name)
                env.dotEnvFile != null && SenderoSettings.parsePath(env.dotEnvFile) == null -> "${env.name}: " + SenderoBundle.message("env.dialog.dotEnv.relative")
                else -> null
            } ?: continue
            list.selectedIndex = index
            Messages.showErrorDialog(contentPanel, problem, title)
            return
        }
        super.doOKAction()
    }

    private fun askName(title: String, initial: String, current: String? = null): String? =
        Messages.showInputDialog(
            contentPanel,
            SenderoBundle.message("env.dialog.name"),
            title,
            null,
            initial,
            object : InputValidator {
                override fun checkInput(input: String): Boolean {
                    val name = input.trim()
                    return name.isNotEmpty() && (name == current || working.none { it.name == name })
                }

                override fun canClose(input: String) = checkInput(input)
            },
        )?.trim()

    private fun addEnvironment() {
        val suggested = listOf("local", "dev", "staging", "prod").firstOrNull { name -> working.none { it.name == name } } ?: ""
        val name = askName(SenderoBundle.message("env.dialog.add"), suggested) ?: return
        storeShown()
        working += Environment(name)
        listModel.add(name)
        list.selectedIndex = working.lastIndex
    }

    private fun renameEnvironment() {
        val index = list.selectedIndex.takeIf { it in working.indices } ?: return
        val current = working[index].name
        val name = askName(SenderoBundle.message("env.dialog.rename"), current, current) ?: return
        working[index] = working[index].copy(name = name)
        listModel.setElementAt(name, index)
    }

    private fun removeEnvironment() {
        val index = list.selectedIndex.takeIf { it in working.indices } ?: return
        shown = -1 // its table must not be stored back
        working.removeAt(index)
        listModel.remove(index)
        if (working.isEmpty()) show(-1) else list.selectedIndex = minOf(index, working.lastIndex)
    }

    companion object {
        private const val EMPTY = "empty"
        private const val TABLE = "table"

        /** Opens the dialog for [folder] and saves on OK. Needs the write-intent lock (it writes a file). */
        fun showAndSave(project: Project, folder: VirtualFile) {
            val store = EnvironmentStore.getInstance()
            val environments = try {
                store.load(folder)
            } catch (e: InvalidRequestFileException) {
                Messages.showErrorDialog(project, SenderoBundle.message("env.error.invalid", e.message.orEmpty()), SenderoBundle.message("tree.error.title"))
                return
            }
            val dialog = EnvironmentsDialog(project, folder, environments)
            if (!dialog.showAndGet()) return
            try {
                store.save(folder, dialog.result())
            } catch (e: IOException) {
                Messages.showErrorDialog(project, e.message.orEmpty(), SenderoBundle.message("tree.error.title"))
            }
        }
    }
}
