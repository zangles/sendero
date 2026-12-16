package io.github.zangles.sendero.ui.importer

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.importer.ImportedCollection
import java.awt.BorderLayout
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** Shows what an import will create, and where, before anything is written. */
class CollectionImportDialog(
    project: Project,
    private val collection: ImportedCollection,
    private val folderName: String,
    private val folderExists: Boolean,
) : DialogWrapper(project) {

    init {
        title = SenderoBundle.message("import.dialog.title", collection.source)
        setOKButtonText(SenderoBundle.message("import.dialog.ok"))
        init()
    }

    override fun createCenterPanel(): JComponent {
        val folders = collection.requests.map { it.folders }.filter { it.isNotEmpty() }
            .flatMap { path -> path.indices.map { path.subList(0, it + 1) } }.distinct().size
        val lines = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            add(JBLabel(SenderoBundle.message("import.dialog.collection", collection.source, collection.name)))
            add(JBLabel(SenderoBundle.message("import.dialog.counts", collection.requests.size, folders, collection.environments.size)))
            if (collection.environments.isNotEmpty()) {
                add(JBLabel(SenderoBundle.message("import.dialog.environments", collection.environments.joinToString(", ") { it.name })))
            }
            add(JBLabel(SenderoBundle.message(if (folderExists) "import.dialog.merge" else "import.dialog.new", folderName)).apply {
                border = JBUI.Borders.emptyTop(8)
            })
            if (folderExists) {
                add(JBLabel(SenderoBundle.message("import.dialog.merge.detail")).apply { foreground = UIUtil.getContextHelpForeground() })
            }
        }
        val panel = JPanel(BorderLayout()).apply { add(lines, BorderLayout.NORTH) }
        if (collection.warnings.isNotEmpty()) {
            val warnings = JBTextArea(collection.warnings.joinToString("\n") { "⚠ $it" }).apply {
                isEditable = false
                lineWrap = true
                wrapStyleWord = true
                rows = minOf(collection.warnings.size * 2, 10)
                columns = 70
            }
            panel.add(JPanel(BorderLayout()).apply {
                border = JBUI.Borders.emptyTop(10)
                add(JBLabel(SenderoBundle.message("import.dialog.warnings")), BorderLayout.NORTH)
                add(JBScrollPane(warnings), BorderLayout.CENTER)
            }, BorderLayout.CENTER)
        }
        return panel
    }
}
