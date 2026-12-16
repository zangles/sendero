package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBRadioButton
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.ui.withWriteIntent
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import javax.swing.ButtonGroup
import javax.swing.JPanel
import javax.swing.SwingConstants

/** The Body tab: none, form-urlencoded, or raw text (JSON, XML or plain text) in a code editor. */
class BodyPanel(
    project: Project,
    private val variables: () -> List<VariableSuggestion> = { emptyList() },
    private val onChange: () -> Unit,
) {

    private enum class Kind { NONE, FORM, RAW }

    private enum class RawLanguage(val label: String, val bodyType: BodyType, private val fileTypeName: String?) {
        JSON("JSON", BodyType.JSON, "JSON"),
        XML("XML", BodyType.XML, "XML"),
        TEXT("Text", BodyType.TEXT, null);

        val fileType: FileType
            get() = fileTypeName?.let { FileTypeManager.getInstance().getStdFileType(it) } ?: PlainTextFileType.INSTANCE

        override fun toString() = label
    }

    private var updating = false
    private var appliedFileType: FileType = RawLanguage.JSON.fileType

    private val noneButton = JBRadioButton(SenderoBundle.message("editor.body.none"))
    private val formButton = JBRadioButton(SenderoBundle.message("editor.body.form"))
    private val rawButton = JBRadioButton(SenderoBundle.message("editor.body.raw"))
    private val languageCombo = ComboBox(RawLanguage.entries.toTypedArray())

    private val formTable = KeyValueTable(
        SenderoBundle.message("editor.table.key"),
        SenderoBundle.message("editor.table.value"),
        variables = variables,
    ) { changed() }

    private val rawEditor = EditorTextField(EditorFactory.getInstance().createDocument(""), project, RawLanguage.JSON.fileType, false, false).apply {
        setFontInheritedFromLAF(false)
        addSettingsProvider { editor ->
            EditorVariableCompletion.install(editor, variables)
            editor.setVerticalScrollbarVisible(true)
            editor.setHorizontalScrollbarVisible(true)
            editor.settings.isLineNumbersShown = true
            editor.settings.isFoldingOutlineShown = true
            editor.settings.isUseSoftWraps = false
            editor.settings.additionalLinesCount = 1
        }
    }

    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)

    val component = JPanel(BorderLayout())

    init {
        ButtonGroup().apply {
            add(noneButton)
            add(formButton)
            add(rawButton)
        }
        noneButton.isSelected = true
        listOf(noneButton, formButton, rawButton).forEach { it.addActionListener { kindChanged() } }
        languageCombo.addActionListener { withWriteIntent { languageChanged() } }

        rawEditor.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = changed()
        })

        val header = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(6, 4)
            add(noneButton)
            add(formButton)
            add(rawButton)
            add(languageCombo)
        }
        val noneLabel = JBLabel(SenderoBundle.message("editor.body.none.text"), SwingConstants.CENTER).apply {
            foreground = UIUtil.getContextHelpForeground()
        }
        cardPanel.add(noneLabel, Kind.NONE.name)
        cardPanel.add(formTable.component, Kind.FORM.name)
        cardPanel.add(rawEditor, Kind.RAW.name)

        component.add(header, BorderLayout.NORTH)
        component.add(cardPanel, BorderLayout.CENTER)
        showCard()
    }

    var body: RequestBody
        get() {
            formTable.stopEditing()
            val type = when (kind()) {
                Kind.NONE -> BodyType.NONE
                Kind.FORM -> BodyType.FORM_URLENCODED
                Kind.RAW -> (languageCombo.item ?: RawLanguage.JSON).bodyType
            }
            return RequestBody(type = type, content = rawEditor.text, form = formTable.rows)
        }
        set(value) {
            updating = true
            try {
                when (value.type) {
                    BodyType.NONE -> noneButton.isSelected = true
                    BodyType.FORM_URLENCODED -> formButton.isSelected = true
                    BodyType.JSON, BodyType.XML, BodyType.TEXT -> {
                        rawButton.isSelected = true
                        languageCombo.item = RawLanguage.entries.first { it.bodyType == value.type }
                    }
                }
                val content = StringUtil.convertLineSeparators(value.content)
                if (rawEditor.text != content) rawEditor.text = content
                if (formTable.rows != value.form) formTable.rows = value.form
                applyLanguage()
                showCard()
            } finally {
                updating = false
            }
        }

    /** Rows of the form table, for the tab title count. */
    val formRows: List<KeyValue> get() = formTable.rows

    private fun kind(): Kind = when {
        formButton.isSelected -> Kind.FORM
        rawButton.isSelected -> Kind.RAW
        else -> Kind.NONE
    }

    private fun kindChanged() {
        showCard()
        changed()
    }

    private fun languageChanged() {
        applyLanguage()
        changed()
    }

    private fun applyLanguage() {
        val fileType = (languageCombo.item ?: RawLanguage.JSON).fileType
        if (appliedFileType != fileType) {
            appliedFileType = fileType
            rawEditor.setFileType(fileType)
        }
    }

    private fun showCard() {
        languageCombo.isVisible = kind() == Kind.RAW
        cards.show(cardPanel, kind().name)
    }

    private fun changed() {
        if (!updating) onChange()
    }
}
