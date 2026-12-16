package io.github.zangles.sendero.ui.editor

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.ColoredTableCellRenderer
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TableUtil
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.EditableModel
import com.intellij.util.ui.JBUI
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.model.KeyValue
import java.awt.Component
import java.awt.event.ActionEvent
import java.awt.event.KeyEvent
import java.util.Collections
import javax.swing.AbstractAction
import javax.swing.AbstractCellEditor
import javax.swing.DefaultCellEditor
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableCellEditor
import javax.swing.table.TableCellRenderer

/** Picks files for [KeyValueTable]'s file values, and tells whether a value points to one. */
interface FilePicker {
    /** The chosen files as they are saved in the request; empty when cancelled. */
    fun choose(multiple: Boolean): List<String>

    fun exists(path: String): Boolean
}

/**
 * A Postman-style key/value table: a checkbox to enable each row, and an empty row at the end
 * that becomes a real row as soon as something is typed into it. Delete removes the selected rows.
 */
class KeyValueTable(
    private val keyPlaceholder: String,
    private val valuePlaceholder: String,
    /** Offered while typing a key (header names); empty: a plain text field. */
    private val keySuggestions: List<String> = emptyList(),
    /** Offered while typing a value, given the row's key. */
    private val valueSuggestions: (key: String) -> List<String> = { emptyList() },
    /** Offered after `{{` in keys and values. */
    private val variables: () -> List<VariableSuggestion> = { emptyList() },
    /** Environment variables: a Secret column, and secret values masked and typed as passwords. */
    private val secrets: Boolean = false,
    /** Multipart fields: a File column; file values are paths, picked with a file chooser. */
    private val files: FilePicker? = null,
    private val onChange: () -> Unit,
) {
    private val model = Model()
    private val passwordEditor = DefaultCellEditor(JBPasswordField()).apply { clickCountToStart = 1 }
    private val fileEditor = FileCellEditor()
    private val flagColumn = secrets || files != null
    private val table = object : JBTable(model) {
        override fun getCellEditor(row: Int, column: Int): TableCellEditor =
            when {
                column == COLUMN_VALUE && isSecret(row) -> passwordEditor
                column == COLUMN_VALUE && isFile(row) -> fileEditor
                else -> super.getCellEditor(row, column)
            }
    }

    val component: JComponent

    /** Replaces the rows without calling onChange. */
    var rows: List<KeyValue>
        get() = model.items.toList()
        set(value) {
            if (table.isEditing) table.cellEditor?.cancelCellEditing()
            model.items.clear()
            model.items.addAll(value)
            model.fireTableDataChanged()
        }

    init {
        table.setShowGrid(true)
        table.gridColor = JBColor.border()
        table.tableHeader.reorderingAllowed = false
        table.putClientProperty("terminateEditOnFocusLost", true)
        table.surrendersFocusOnKeystroke = true

        table.columnModel.getColumn(0).apply {
            val width = JBUI.scale(32)
            minWidth = width
            maxWidth = width
            cellRenderer = EnabledRenderer()
        }
        val keyEditor = DefaultCellEditor(
            SuggestionTextField({ keySuggestions }, variables),
        ).apply { clickCountToStart = 1 }
        val valueEditor = DefaultCellEditor(
            SuggestionTextField({ valueSuggestions(model.items.getOrNull(table.editingRow)?.key.orEmpty()) }, variables),
        ).apply { clickCountToStart = 1 }
        for (column in 1..2) {
            table.columnModel.getColumn(column).apply {
                cellEditor = if (column == 1) keyEditor else valueEditor
                cellRenderer = TextRenderer()
            }
        }

        if (flagColumn) {
            table.columnModel.getColumn(COLUMN_FLAG).apply {
                val width = JBUI.scale(64)
                minWidth = width
                maxWidth = width
                cellRenderer = EnabledRenderer()
            }
        }

        table.inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), REMOVE_ROWS)
        table.actionMap.put(REMOVE_ROWS, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) {
                if (!table.isEditing) TableUtil.removeSelectedItems(table)
            }
        })

        val decorator = ToolbarDecorator.createDecorator(table)
        if (files != null) {
            decorator.addExtraAction(object : DumbAwareAction(SenderoBundle.message("editor.body.addFiles"), null, AllIcons.Actions.MenuOpen) {
                override fun actionPerformed(e: AnActionEvent) = addFiles(files.choose(multiple = true))
            })
        }
        component = decorator
            .disableAddAction()
            .setRemoveActionUpdater { table.selectedRows.any { it < model.items.size } }
            .setMoveUpActionUpdater { table.selectedRows.all { it in 1 until model.items.size } && table.selectedRowCount > 0 }
            .setMoveDownActionUpdater { table.selectedRows.all { it < model.items.size - 1 } && table.selectedRowCount > 0 }
            .createPanel()
    }

    fun stopEditing() {
        TableUtil.stopEditing(table)
    }

    private fun isGhost(row: Int) = row >= model.items.size

    private fun isSecret(row: Int) = secrets && !isGhost(row) && model.items[row].secret

    private fun isFile(row: Int) = files != null && !isGhost(row) && model.items[row].file

    /** Adds a file field per path: `file` for one, `files[]` for several (as PHP and Laravel take them). */
    private fun addFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        stopEditing()
        val key = if (paths.size == 1) "file" else "files[]"
        val first = model.items.size
        model.items += paths.map { KeyValue(key, it, file = true) }
        model.fireTableRowsInserted(first, model.items.size - 1)
        onChange()
    }

    private inner class Model : AbstractTableModel(), EditableModel {
        val items = mutableListOf<KeyValue>()

        override fun getRowCount() = items.size + 1
        override fun getColumnCount() = if (flagColumn) 4 else 3

        override fun getColumnName(column: Int): String = when (column) {
            0 -> ""
            1 -> SenderoBundle.message("editor.table.key")
            COLUMN_FLAG -> SenderoBundle.message(if (secrets) "env.dialog.secret" else "editor.table.file")
            else -> SenderoBundle.message("editor.table.value")
        }

        override fun getColumnClass(column: Int): Class<*> =
            if (column == 0 || column == COLUMN_FLAG) Boolean::class.javaObjectType else String::class.java

        override fun isCellEditable(row: Int, column: Int) = (column != 0 && column != COLUMN_FLAG) || !isGhost(row)

        override fun getValueAt(row: Int, column: Int): Any? {
            if (isGhost(row)) return if (column == 0 || column == COLUMN_FLAG) null else ""
            val kv = items[row]
            return when (column) {
                0 -> kv.enabled
                1 -> kv.key
                COLUMN_FLAG -> if (secrets) kv.secret else kv.file
                else -> kv.value
            }
        }

        override fun setValueAt(value: Any?, row: Int, column: Int) {
            if (isGhost(row)) {
                val text = value?.toString().orEmpty()
                if (text.isEmpty()) return
                items += if (column == 1) KeyValue(key = text) else KeyValue(value = text)
                fireTableRowsUpdated(row, row)
                fireTableRowsInserted(row + 1, row + 1)
                onChange()
                return
            }
            val kv = items[row]
            val updated = when (column) {
                0 -> kv.copy(enabled = value as? Boolean ?: true)
                1 -> kv.copy(key = value?.toString().orEmpty())
                COLUMN_FLAG -> if (secrets) kv.copy(secret = value as? Boolean ?: false) else kv.copy(file = value as? Boolean ?: false)
                else -> kv.copy(value = value?.toString().orEmpty())
            }
            if (updated != kv) {
                items[row] = updated
                fireTableRowsUpdated(row, row)
                onChange()
                // A field just turned into a file with no path yet: pick the file right away.
                if (column == COLUMN_FLAG && updated.file && !kv.file && updated.value.isBlank() && files != null) {
                    ApplicationManager.getApplication().invokeLater {
                        files.choose(multiple = false).firstOrNull()?.let { setValueAt(it, row, COLUMN_VALUE) }
                    }
                }
            }
        }

        override fun addRow() {
            items += KeyValue()
            fireTableRowsInserted(items.size - 1, items.size - 1)
            onChange()
        }

        override fun removeRow(index: Int) {
            if (isGhost(index)) return
            items.removeAt(index)
            fireTableRowsDeleted(index, index)
            onChange()
        }

        override fun exchangeRows(oldIndex: Int, newIndex: Int) {
            Collections.swap(items, oldIndex, newIndex)
            fireTableRowsUpdated(minOf(oldIndex, newIndex), maxOf(oldIndex, newIndex))
            onChange()
        }

        override fun canExchangeRows(oldIndex: Int, newIndex: Int) = !isGhost(oldIndex) && !isGhost(newIndex)
    }

    /** The checkbox, hidden on the empty last row. */
    private inner class EnabledRenderer : TableCellRenderer {
        private val empty = JLabel().apply { isOpaque = true }

        override fun getTableCellRendererComponent(
            table: JTable, value: Any?, isSelected: Boolean, hasFocus: Boolean, row: Int, column: Int,
        ): Component {
            if (isGhost(row)) {
                empty.background = if (isSelected) table.selectionBackground else table.background
                return empty
            }
            return table.getDefaultRenderer(Boolean::class.javaObjectType)
                .getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column)
        }
    }

    /** Text cells: a grey placeholder on the empty row, grey text on disabled rows. */
    private inner class TextRenderer : ColoredTableCellRenderer() {
        override fun customizeCellRenderer(
            table: JTable, value: Any?, selected: Boolean, hasFocus: Boolean, row: Int, column: Int,
        ) {
            if (isGhost(row)) {
                append(if (column == 1) keyPlaceholder else valuePlaceholder, SimpleTextAttributes.GRAYED_ATTRIBUTES)
                return
            }
            val attributes = if (model.items[row].enabled) SimpleTextAttributes.REGULAR_ATTRIBUTES else SimpleTextAttributes.GRAYED_ATTRIBUTES
            val text = value?.toString().orEmpty()
            when {
                column == COLUMN_VALUE && isFile(row) -> {
                    icon = if (text.isBlank()) AllIcons.FileTypes.Any_type else FileTypeManager.getInstance().getFileTypeByFileName(text.substringAfterLast('/').substringAfterLast('\\')).icon
                    if (text.isBlank()) {
                        append(SenderoBundle.message("editor.body.file.choose"), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
                    } else {
                        append(text, attributes)
                        if (!files!!.exists(text)) append("  " + SenderoBundle.message("editor.body.file.notFound"), SimpleTextAttributes.ERROR_ATTRIBUTES)
                    }
                }
                column != COLUMN_VALUE || !isSecret(row) -> append(text, attributes)
                text.isEmpty() -> append(SenderoBundle.message("env.dialog.secret.noValue"), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
                else -> append("\u2022".repeat(8), attributes)
            }
        }
    }

    /** File values: the path, and a button that opens the file chooser. */
    private inner class FileCellEditor : AbstractCellEditor(), TableCellEditor {
        private var row = -1
        private val field = TextFieldWithBrowseButton().apply {
            addActionListener {
                val chosen = files?.choose(multiple = false)?.firstOrNull() ?: return@addActionListener
                // The chooser took the focus, which may have ended the editing: write to the model.
                val target = row
                if (table.isEditing) cancelCellEditing()
                model.setValueAt(chosen, target, COLUMN_VALUE)
            }
        }

        override fun getTableCellEditorComponent(table: JTable, value: Any?, isSelected: Boolean, row: Int, column: Int): Component {
            this.row = row
            field.text = value?.toString().orEmpty()
            return field
        }

        override fun getCellEditorValue(): Any = field.text
    }

    private companion object {
        const val REMOVE_ROWS = "sendero.removeRows"
        const val COLUMN_VALUE = 2
        const val COLUMN_FLAG = 3
    }
}
