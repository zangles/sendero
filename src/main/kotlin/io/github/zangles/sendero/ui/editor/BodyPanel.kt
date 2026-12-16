package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.EditorTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBRadioButton
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.http.BodyFiles
import io.github.zangles.sendero.http.RequestBuildException
import io.github.zangles.sendero.http.Variables
import io.github.zangles.sendero.model.BodyType
import io.github.zangles.sendero.model.KeyValue
import io.github.zangles.sendero.model.RequestBody
import io.github.zangles.sendero.ui.withWriteIntent
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.FlowLayout
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.ButtonGroup
import javax.swing.JPanel
import javax.swing.SwingConstants

/**
 * The Body tab: none, form-urlencoded, multipart (text and file fields), raw text (JSON, XML or
 * plain text) in a code editor, or a file sent as it is. Relative file paths start at [baseDir],
 * the folder of the request file; files picked inside the collection ([collectionRoot]) are saved
 * relative to it, so the collection can be moved with its files.
 */
class BodyPanel(
    private val project: Project,
    private val variables: () -> List<VariableSuggestion> = { emptyList() },
    private val baseDir: () -> Path? = { null },
    private val collectionRoot: () -> Path? = { null },
    private val onChange: () -> Unit,
) {

    private enum class Kind { NONE, FORM, MULTIPART, RAW, FILE }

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
    private val multipartButton = JBRadioButton(SenderoBundle.message("editor.body.multipart"))
    private val rawButton = JBRadioButton(SenderoBundle.message("editor.body.raw"))
    private val fileButton = JBRadioButton(SenderoBundle.message("editor.body.file"))
    private val buttons = listOf(noneButton, formButton, multipartButton, rawButton, fileButton)
    private val languageCombo = ComboBox(RawLanguage.entries.toTypedArray())

    private val picker = object : FilePicker {
        override fun choose(multiple: Boolean): List<String> {
            val descriptor = if (multiple) FileChooserDescriptorFactory.multiFiles() else FileChooserDescriptorFactory.singleFile()
            return FileChooser.chooseFiles(descriptor.withShowHiddenFiles(true), project, null).mapNotNull { chosen ->
                chosen.fileSystem.getNioPath(chosen)?.let { BodyFiles.pathToStore(it, baseDir(), collectionRoot()) }
            }
        }

        // Paths with variables cannot be checked here: they are checked when sending.
        override fun exists(path: String): Boolean = Variables.names(path).isNotEmpty() || fileStatus(path) is FileStatus.Found
    }

    private val formTable = KeyValueTable(
        SenderoBundle.message("editor.table.key"),
        SenderoBundle.message("editor.table.value"),
        variables = variables,
    ) { changed() }

    private val multipartTable = KeyValueTable(
        SenderoBundle.message("editor.table.key"),
        SenderoBundle.message("editor.table.value"),
        variables = variables,
        files = picker,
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

    private val fileField = TextFieldWithBrowseButton().apply {
        textField.columns = 20
        addActionListener { picker.choose(multiple = false).firstOrNull()?.let { text = it } }
        textField.document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: javax.swing.event.DocumentEvent) {
                updateFileInfo()
                changed()
            }
        })
    }
    private val fileInfo = JBLabel().apply {
        foreground = UIUtil.getContextHelpForeground()
        minimumSize = JBUI.size(0, 0)
    }

    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)

    val component = JPanel(BorderLayout())

    init {
        ButtonGroup().apply { buttons.forEach(::add) }
        noneButton.isSelected = true
        buttons.forEach { it.addActionListener { kindChanged() } }
        languageCombo.addActionListener { withWriteIntent { languageChanged() } }

        rawEditor.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = changed()
        })

        val header = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            border = JBUI.Borders.empty(6, 4)
            add(noneButton)
            add(formButton)
            add(multipartButton)
            add(rawButton)
            add(languageCombo)
            add(fileButton)
        }
        val noneLabel = JBLabel(SenderoBundle.message("editor.body.none.text"), SwingConstants.CENTER).apply {
            foreground = UIUtil.getContextHelpForeground()
        }
        val filePanel = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4, 8)
            add(
                FormBuilder.createFormBuilder()
                    .addLabeledComponent(SenderoBundle.message("editor.body.file.label"), fileField)
                    .addComponentToRightColumn(fileInfo, 0)
                    .panel,
                BorderLayout.NORTH,
            )
        }
        cardPanel.add(noneLabel, Kind.NONE.name)
        cardPanel.add(formTable.component, Kind.FORM.name)
        cardPanel.add(multipartTable.component, Kind.MULTIPART.name)
        cardPanel.add(rawEditor, Kind.RAW.name)
        cardPanel.add(filePanel, Kind.FILE.name)

        component.add(header, BorderLayout.NORTH)
        component.add(cardPanel, BorderLayout.CENTER)
        updateFileInfo()
        showCard()
    }

    var body: RequestBody
        get() {
            formTable.stopEditing()
            multipartTable.stopEditing()
            val type = when (kind()) {
                Kind.NONE -> BodyType.NONE
                Kind.FORM -> BodyType.FORM_URLENCODED
                Kind.MULTIPART -> BodyType.MULTIPART
                Kind.RAW -> (languageCombo.item ?: RawLanguage.JSON).bodyType
                Kind.FILE -> BodyType.FILE
            }
            return RequestBody(
                type = type,
                content = rawEditor.text,
                form = formTable.rows,
                multipart = multipartTable.rows,
                file = fileField.text.trim(),
            )
        }
        set(value) {
            updating = true
            try {
                when (value.type) {
                    BodyType.NONE -> noneButton.isSelected = true
                    BodyType.FORM_URLENCODED -> formButton.isSelected = true
                    BodyType.MULTIPART -> multipartButton.isSelected = true
                    BodyType.FILE -> fileButton.isSelected = true
                    BodyType.JSON, BodyType.XML, BodyType.TEXT -> {
                        rawButton.isSelected = true
                        languageCombo.item = RawLanguage.entries.first { it.bodyType == value.type }
                    }
                }
                val content = StringUtil.convertLineSeparators(value.content)
                if (rawEditor.text != content) rawEditor.text = content
                if (formTable.rows != value.form) formTable.rows = value.form
                if (multipartTable.rows != value.multipart) multipartTable.rows = value.multipart
                if (fileField.text.trim() != value.file) fileField.text = value.file
                applyLanguage()
                showCard()
            } finally {
                updating = false
            }
        }

    /** Rows of the form table, for the tab title count. */
    val formRows: List<KeyValue> get() = formTable.rows

    private sealed interface FileStatus {
        data class Found(val file: Path) : FileStatus
        data class Problem(val message: String) : FileStatus
    }

    private fun fileStatus(path: String): FileStatus = try {
        FileStatus.Found(BodyFiles.resolve(path, baseDir()))
    } catch (e: RequestBuildException) {
        FileStatus.Problem(e.message.orEmpty())
    }

    /** Under the file field: name, size and type of the file, or why it cannot be sent. */
    private fun updateFileInfo() {
        val path = fileField.text.trim()
        fileInfo.text = when {
            path.isEmpty() -> SenderoBundle.message("editor.body.file.empty")
            Variables.names(path).isNotEmpty() -> SenderoBundle.message("editor.body.file.variables")
            else -> when (val status = fileStatus(path)) {
                is FileStatus.Found -> {
                    val size = try {
                        StringUtil.formatFileSize(Files.size(status.file))
                    } catch (_: java.io.IOException) {
                        "?"
                    }
                    "${status.file.fileName} · $size · ${BodyFiles.contentType(status.file)}"
                }
                is FileStatus.Problem -> status.message
            }
        }
    }

    private fun kind(): Kind = when {
        formButton.isSelected -> Kind.FORM
        multipartButton.isSelected -> Kind.MULTIPART
        rawButton.isSelected -> Kind.RAW
        fileButton.isSelected -> Kind.FILE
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
        if (kind() == Kind.FILE) updateFileInfo()
        cards.show(cardPanel, kind().name)
    }

    private fun changed() {
        if (!updating) onChange()
    }
}
