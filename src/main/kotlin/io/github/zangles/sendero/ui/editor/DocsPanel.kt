package io.github.zangles.sendero.ui.editor

import com.intellij.ide.BrowserUtil
import com.intellij.markdown.utils.convertMarkdownToHtml
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.ui.EditorTextField
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.components.JBRadioButton
import com.intellij.util.ui.HTMLEditorKitBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import javax.swing.ButtonGroup
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.event.HyperlinkEvent

/** The Docs tab: notes about the request in Markdown, edited as text or shown rendered. */
class DocsPanel(project: Project, private val onChange: () -> Unit) {

    private var updating = false

    private val editButton = JBRadioButton(SenderoBundle.message("editor.docs.edit"))
    private val previewButton = JBRadioButton(SenderoBundle.message("editor.docs.preview"))

    /** Markdown highlighting when the Markdown plugin is there, plain text otherwise. */
    private val editor = EditorTextField(
        EditorFactory.getInstance().createDocument(""), project, FileTypeManager.getInstance().getFileTypeByExtension("md"), false, false,
    ).apply {
        setFontInheritedFromLAF(false)
        setPlaceholder(SenderoBundle.message("editor.docs.placeholder"))
        setShowPlaceholderWhenFocused(true)
        addSettingsProvider { editor ->
            editor.setVerticalScrollbarVisible(true)
            editor.settings.isUseSoftWraps = true
            editor.settings.isLineNumbersShown = false
            editor.settings.additionalLinesCount = 1
        }
    }

    private val preview = JEditorPane().apply {
        isEditable = false
        editorKit = HTMLEditorKitBuilder().withWordWrapViewFactory().build()
        putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
        border = JBUI.Borders.empty(8, 12)
        background = UIUtil.getPanelBackground()
        addHyperlinkListener { e -> if (e.eventType == HyperlinkEvent.EventType.ACTIVATED) e.url?.let(BrowserUtil::browse) }
    }

    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)

    val component = JPanel(BorderLayout())

    init {
        ButtonGroup().apply {
            add(editButton)
            add(previewButton)
        }
        editButton.isSelected = true
        editButton.addActionListener { showMode() }
        previewButton.addActionListener { showMode() }
        editor.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) {
                if (!updating) onChange()
            }
        })

        cardPanel.add(editor, EDIT)
        cardPanel.add(ScrollPaneFactory.createScrollPane(preview, true), PREVIEW)
        component.add(JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(6, 4)
            add(editButton)
            add(previewButton)
        }, BorderLayout.NORTH)
        component.add(cardPanel, BorderLayout.CENTER)
    }

    /** Setting it from outside shows the rendered docs, or the editor when there are none. */
    var docs: String
        get() = editor.text
        set(value) {
            if (value == editor.text) return
            updating = true
            try {
                editor.text = value
            } finally {
                updating = false
            }
            if (!editor.hasFocus()) (if (value.isBlank()) editButton else previewButton).isSelected = true
            showMode()
        }

    private fun showMode() {
        if (previewButton.isSelected) {
            preview.text = html(editor.text)
            preview.caretPosition = 0
            cards.show(cardPanel, PREVIEW)
        } else {
            cards.show(cardPanel, EDIT)
        }
    }

    private fun html(markdown: String): String =
        if (markdown.isBlank()) "<p>${SenderoBundle.message("editor.docs.empty")}</p>" else convertMarkdownToHtml(markdown)

    private companion object {
        const val EDIT = "edit"
        const val PREVIEW = "preview"
    }
}
