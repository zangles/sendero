package io.github.zangles.sendero.settings

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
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
        }
    }
}
