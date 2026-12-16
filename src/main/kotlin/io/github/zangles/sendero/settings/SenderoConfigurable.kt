package io.github.zangles.sendero.settings

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.listCellRenderer.textListCellRenderer
import io.github.zangles.sendero.SenderoBundle

/** Settings → Tools → Sendero. */
class SenderoConfigurable : BoundConfigurable(SenderoBundle.message("settings.title")) {

    override fun createPanel(): DialogPanel {
        val settings = SenderoSettings.getInstance()
        return panel {
            row(SenderoBundle.message("settings.folder")) {
                textFieldWithBrowseButton(
                    FileChooserDescriptorFactory.createSingleFolderDescriptor()
                        .withTitle(SenderoBundle.message("settings.folder.chooser")),
                )
                    .bindText({ settings.collectionPath.toString() }, { settings.setCollectionPath(it) })
                    .align(AlignX.FILL)
                    .validationOnApply { field ->
                        val text = field.text.trim()
                        if (text.isNotEmpty() && SenderoSettings.parsePath(text) == null) {
                            error(SenderoBundle.message("settings.folder.invalid"))
                        } else {
                            null
                        }
                    }
                    .comment(SenderoBundle.message("settings.folder.comment", SenderoSettings.defaultCollectionPath().toString()))
            }
            row(SenderoBundle.message("settings.layout")) {
                comboBox(SenderoSettings.ResponseLayout.entries, textListCellRenderer { layout ->
                    when (layout) {
                        SenderoSettings.ResponseLayout.AUTO -> SenderoBundle.message("settings.layout.auto")
                        SenderoSettings.ResponseLayout.BOTTOM -> SenderoBundle.message("settings.layout.bottom")
                        SenderoSettings.ResponseLayout.RIGHT -> SenderoBundle.message("settings.layout.right")
                        null -> ""
                    }
                }).bindItem({ settings.responseLayout }, { settings.responseLayout = it ?: SenderoSettings.ResponseLayout.AUTO })
            }
            row(SenderoBundle.message("settings.history")) {
                intTextField(0..SenderoSettings.MAX_HISTORY_LIMIT)
                    .bindIntText({ settings.historyLimit }, { settings.historyLimit = it })
                    .columns(6)
                    .comment(SenderoBundle.message("settings.history.comment"))
            }
            row(SenderoBundle.message("settings.timeout")) {
                intTextField(0..SenderoSettings.MAX_TIMEOUT_SECONDS)
                    .bindIntText({ settings.requestTimeoutSeconds }, { settings.requestTimeoutSeconds = it })
                    .columns(6)
                    .comment(SenderoBundle.message("settings.timeout.comment"))
            }
        }
    }
}
