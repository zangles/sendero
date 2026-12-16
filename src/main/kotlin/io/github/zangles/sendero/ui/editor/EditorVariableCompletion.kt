package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.ui.CollectionListModel
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JList
import javax.swing.KeyStroke
import javax.swing.ListSelectionModel

/**
 * `{{` completion in a code editor (the body): a list of variables at the caret, ↑/↓ to move,
 * Enter or Tab to insert, Esc to close. The keys are actions that only work while the list is open,
 * so otherwise they do what they always do in the editor.
 */
class EditorVariableCompletion private constructor(
    private val editor: Editor,
    private val variables: () -> List<VariableSuggestion>,
) : Disposable {

    private val model = CollectionListModel<VariableSuggestion>()
    private val list = JBList(model).apply {
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        isFocusable = false
        cellRenderer = object : ColoredListCellRenderer<VariableSuggestion>() {
            override fun customizeCellRenderer(list: JList<out VariableSuggestion>, value: VariableSuggestion?, index: Int, selected: Boolean, hasFocus: Boolean) {
                value ?: return
                append(value.name)
                append("   ${value.hint}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
        }
    }
    private var popup: JBPopup? = null
    private var partial: String? = null
    private var inserting = false
    private var disposed = false

    private fun install() {
        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                // The caret moves after the change: look once it has.
                if (!inserting) ApplicationManager.getApplication().invokeLater({ update() }, { disposed || editor.isDisposed })
            }
        }, this@EditorVariableCompletion)
        key(KeyEvent.VK_DOWN) { move(+1) }
        key(KeyEvent.VK_UP) { move(-1) }
        key(KeyEvent.VK_ENTER) { accept() }
        key(KeyEvent.VK_TAB) { accept() }
        key(KeyEvent.VK_ESCAPE) { hide() }
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseReleased(e: MouseEvent) {
                val index = list.locationToIndex(e.point)
                if (index >= 0) {
                    list.selectedIndex = index
                    accept()
                }
            }
        })
        Disposer.register(this) { hide() }
    }

    private fun key(code: Int, run: () -> Unit) {
        object : DumbAwareAction() {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT

            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = popup?.isVisible == true
            }

            override fun actionPerformed(e: AnActionEvent) = run()
        }.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(code, 0)), editor.contentComponent, this)
    }

    private fun update() {
        if (editor.isDisposed || !editor.contentComponent.hasFocus()) return hide()
        val caret = editor.caretModel.offset
        val text = editor.document.charsSequence
        val lineStart = editor.document.getLineStartOffset(editor.document.getLineNumber(caret))
        val typed = VariableSuggestions.partial(text.subSequence(lineStart, caret).toString())
        partial = typed
        val items = typed?.let { VariableSuggestions.filter(variables(), it) }.orEmpty()
        if (items.isEmpty()) return hide()
        model.replaceAll(items)
        list.selectedIndex = 0
        list.visibleRowCount = minOf(items.size, 8)
        hide()
        popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(JBScrollPane(list), null)
            .setRequestFocus(false)
            .setFocusable(false)
            .setCancelOnClickOutside(true)
            .createPopup()
            .also { it.show(JBPopupFactory.getInstance().guessBestPopupLocation(editor)) }
    }

    private fun move(delta: Int) {
        if (model.size == 0) return
        val index = (list.selectedIndex + delta).coerceIn(0, model.size - 1)
        list.selectedIndex = index
        list.ensureIndexIsVisible(index)
    }

    private fun accept() {
        val item = list.selectedValue ?: return hide()
        val typed = partial ?: return hide()
        val document = editor.document
        val caret = editor.caretModel.offset
        val start = caret - typed.length
        val lineEnd = document.getLineEndOffset(document.getLineNumber(caret))
        val insertion = VariableSuggestions.insertion(item.name, document.charsSequence.subSequence(caret, lineEnd).toString())
        inserting = true
        try {
            WriteCommandAction.runWriteCommandAction(editor.project) {
                document.replaceString(start, caret, insertion)
            }
            val after = document.charsSequence.indexOf("}}", start + item.name.length)
            editor.caretModel.moveToOffset(if (after >= 0) after + 2 else start + insertion.length)
        } finally {
            inserting = false
        }
        hide()
    }

    private fun hide() {
        popup?.cancel()
        popup = null
    }

    override fun dispose() {
        disposed = true
    }

    companion object {
        private val INSTALLED = Key.create<EditorVariableCompletion>("Sendero.VariableCompletion")

        /** Adds completion to [editor] once; it goes away with the editor. */
        fun install(editor: Editor, variables: () -> List<VariableSuggestion>) {
            if (editor.getUserData(INSTALLED) != null) return
            val completion = EditorVariableCompletion(editor, variables)
            editor.putUserData(INSTALLED, completion)
            EditorUtil.disposeWithEditor(editor, completion)
            completion.install()
        }
    }
}
