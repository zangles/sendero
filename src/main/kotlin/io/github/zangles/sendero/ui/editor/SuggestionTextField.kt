package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import java.awt.Dimension
import java.awt.Point
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JList
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent

/**
 * A text field that shows suggestions below it while typing. After `{{` it offers [variables];
 * otherwise, values from [suggestions] that match the whole text (header names, for example).
 * The focus stays in the field: ↑/↓ move in the list, Enter or Tab take the item, Esc closes it.
 * Both providers are asked each time, so they can depend on other cells or the active environment.
 */
class SuggestionTextField(
    private val suggestions: () -> List<String> = { emptyList() },
    private val variables: () -> List<VariableSuggestion> = { emptyList() },
    /** For fields outside a table: Tab moves the focus when no list is open (in a table the table does it). */
    private val movesFocusOnTab: Boolean = false,
) : JBTextField() {

    private data class Item(val text: String, val hint: String = "")

    private val model = CollectionListModel<Item>()
    private val list = JBList(model).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        isFocusable = false
        cellRenderer = object : ColoredListCellRenderer<Item>() {
            override fun customizeCellRenderer(list: JList<out Item>, value: Item?, index: Int, selected: Boolean, hasFocus: Boolean) {
                value ?: return
                append(value.text)
                if (value.hint.isNotEmpty()) append("   ${value.hint}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
        }
    }
    private var popup: JBPopup? = null
    private var accepting = false

    /** The part of a variable name typed after `{{` while the list shows variables; null for whole-text suggestions. */
    private var partial: String? = null

    init {
        // Tab must reach the key listener (to take a suggestion) instead of moving the focus first.
        focusTraversalKeysEnabled = false
        document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                if (!accepting) SwingUtilities.invokeLater { updatePopup() }
            }
        })
        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (!isPopupVisible()) {
                    if (movesFocusOnTab && e.keyCode == KeyEvent.VK_TAB) {
                        if (e.isShiftDown) transferFocusBackward() else transferFocus()
                        e.consume()
                    }
                    return
                }
                when (e.keyCode) {
                    KeyEvent.VK_DOWN -> move(+1).also { e.consume() }
                    KeyEvent.VK_UP -> move(-1).also { e.consume() }
                    KeyEvent.VK_ESCAPE -> hidePopup().also { e.consume() }
                    KeyEvent.VK_ENTER -> {
                        val wholeText = partial == null
                        accept()
                        e.consume()
                        // A whole-text suggestion completes the cell: let the table commit it.
                        if (wholeText) postActionEvent()
                    }
                    KeyEvent.VK_TAB -> {
                        val wholeText = partial == null
                        accept()
                        if (!wholeText) e.consume()
                    }
                }
            }
        })
        addFocusListener(object : FocusAdapter() {
            override fun focusLost(e: FocusEvent) = hidePopup()
        })
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseReleased(e: MouseEvent) {
                val index = list.locationToIndex(e.point)
                if (index < 0) return
                list.selectedIndex = index
                val wholeText = partial == null
                accept()
                if (wholeText) postActionEvent()
            }
        })
    }

    fun isPopupVisible(): Boolean = popup?.isVisible == true

    private fun updatePopup() {
        if (!isShowing || !hasFocus()) return hidePopup()
        val caret = caretPosition.coerceIn(0, text.length)
        val typed = VariableSuggestions.partial(text.substring(0, caret))
        val items = if (typed != null) {
            VariableSuggestions.filter(variables(), typed).map { Item(it.name, it.hint) }
        } else {
            HeaderSuggestions.filter(suggestions(), text).map { Item(it) }
        }
        partial = typed
        if (items.isEmpty()) return hidePopup()
        model.replaceAll(items)
        list.selectedIndex = 0
        list.visibleRowCount = minOf(items.size, 8)
        hidePopup() // recreated so its size follows the list
        popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(JBScrollPane(list), null)
            .setRequestFocus(false)
            .setFocusable(false)
            .setCancelOnClickOutside(true)
            .setMinSize(Dimension(width, 0))
            .createPopup()
            .also { it.show(RelativePoint(this, Point(0, height))) }
    }

    private fun move(delta: Int) {
        if (model.size == 0) return
        val index = (list.selectedIndex + delta).coerceIn(0, model.size - 1)
        list.selectedIndex = index
        list.ensureIndexIsVisible(index)
    }

    private fun accept() {
        val item = list.selectedValue ?: return
        val typed = partial
        accepting = true
        try {
            if (typed == null) {
                text = item.text
            } else {
                // Replace the typed part of the name and close the braces.
                val caret = caretPosition.coerceIn(0, text.length)
                val start = caret - typed.length
                val insertion = VariableSuggestions.insertion(item.text, text.substring(caret))
                text = text.substring(0, start) + insertion + text.substring(caret)
                val after = text.indexOf("}}", start + item.text.length)
                caretPosition = if (after >= 0) after + 2 else start + insertion.length
            }
        } finally {
            accepting = false
        }
        hidePopup()
    }

    private fun hidePopup() {
        popup?.cancel()
        popup = null
    }
}
