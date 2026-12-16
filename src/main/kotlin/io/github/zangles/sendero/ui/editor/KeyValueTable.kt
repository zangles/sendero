package io.github.zangles.sendero.ui.editor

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
import javax.swing.DefaultCellEditor
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JTable
import javax.swing.KeyStroke
import javax.swing.table.AbstractTableModel
import javax.swing.table.TableCellEditor
import javax.swing.table.TableCellRenderer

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
    private val onChange: () -> Unit,
) {
    private val model = Model()
    private val passwordEditor = DefaultCellEditor(JBPasswordField()).apply { clickCountToStart = 1 }
    private val table = object : JBTable(model) {
        override fun getCellEditor(row: Int, column: Int): TableCellEditor =
            if (column == COLUMN_VALUE && isSecret(row)) passwordEditor else super.getCellEditor(row, column)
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

        if (secrets) {
            table.columnModel.getColumn(COLUMN_SECRET).apply {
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

        component = ToolbarDecorator.createDecorator(table)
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

    private inner class Model : AbstractTableModel(), EditableModel {
        val items = mutableListOf<KeyValue>()

        override fun getRowCount() = items.size + 1
        override fun getColumnCount() = if (secrets) 4 else 3

        override fun getColumnName(column: Int): String = when (column) {
            0 -> ""
            1 -> SenderoBundle.message("editor.table.key")
            COLUMN_SECRET -> SenderoBundle.message("env.dialog.secret")
            else -> SenderoBundle.message("editor.table.value")
        }

        override fun getColumnClass(column: Int): Class<*> =
            if (column == 0 || column == COLUMN_SECRET) Boolean::class.javaObjectType else String::class.java

        override fun isCellEditable(row: Int, column: Int) = (column != 0 && column != COLUMN_SECRET) || !isGhost(row)

        override fun getValueAt(row: Int, column: Int): Any? {
            if (isGhost(row)) return if (column == 0 || column == COLUMN_SECRET) null else ""
            val kv = items[row]
            return when (column) {
                0 -> kv.enabled
                1 -> kv.key
                COLUMN_SECRET -> kv.secret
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
                COLUMN_SECRET -> kv.copy(secret = value as? Boolean ?: false)
                else -> kv.copy(value = value?.toString().orEmpty())
            }
            if (updated != kv) {
                items[row] = updated
                fireTableRowsUpdated(row, row)
                onChange()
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
                column != COLUMN_VALUE || !isSecret(row) -> append(text, attributes)
                text.isEmpty() -> append(SenderoBundle.message("env.dialog.secret.noValue"), SimpleTextAttributes.GRAYED_ITALIC_ATTRIBUTES)
                else -> append("\u2022".repeat(8), attributes)
            }
        }
    }

    private companion object {
        const val REMOVE_ROWS = "sendero.removeRows"
        const val COLUMN_VALUE = 2
        const val COLUMN_SECRET = 3
    }
}
