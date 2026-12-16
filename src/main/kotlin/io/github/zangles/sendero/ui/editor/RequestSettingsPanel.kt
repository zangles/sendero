package io.github.zangles.sendero.ui.editor

import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.settings.SenderoSettings
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JPanel
import javax.swing.event.DocumentEvent
import javax.swing.text.AbstractDocument
import javax.swing.text.AttributeSet
import javax.swing.text.DocumentFilter

/** The Settings tab of a request: its timeout, and the cookies its project folder keeps. */
class RequestSettingsPanel(onManageCookies: () -> Unit, private val onChange: () -> Unit) {

    private var updating = false

    private val timeoutField = JBTextField(6).apply {
        (document as AbstractDocument).documentFilter = DigitsOnly()
        document.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) {
                if (!updating) onChange()
            }
        })
    }
    private val cookiesLabel = JBLabel()
    private val cookiesLink = ActionLink(SenderoBundle.message("cookies.manage")) { onManageCookies() }

    val component: JPanel = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(10)
        val timeoutRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(6), 0)).apply {
            add(timeoutField)
            add(JBLabel(SenderoBundle.message("editor.settings.seconds")))
        }
        val cookiesRow = JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(8), 0)).apply {
            add(cookiesLabel)
            add(cookiesLink)
        }
        add(FormBuilder.createFormBuilder()
            .addLabeledComponent(SenderoBundle.message("editor.settings.timeout"), timeoutRow)
            .addComponentToRightColumn(hint(SenderoBundle.message("editor.settings.timeout.comment")))
            .addVerticalGap(JBUI.scale(8))
            .addLabeledComponent(SenderoBundle.message("editor.settings.cookies"), cookiesRow)
            .addComponentToRightColumn(hint(SenderoBundle.message("editor.settings.cookies.comment")))
            .panel, BorderLayout.NORTH)
    }

    init {
        refreshDefault()
    }

    /** null when the field is empty: the default in the settings. */
    var timeoutSeconds: Int?
        get() = timeoutField.text.trim().toIntOrNull()?.coerceIn(0, SenderoSettings.MAX_TIMEOUT_SECONDS)
        set(value) {
            val text = value?.toString().orEmpty()
            if (text == timeoutField.text) return
            updating = true
            try {
                timeoutField.text = text
            } finally {
                updating = false
            }
        }

    /** The default timeout may have changed in the settings. */
    fun refreshDefault() {
        val seconds = SenderoSettings.getInstance().requestTimeoutSeconds
        timeoutField.emptyText.text = if (seconds == 0) {
            SenderoBundle.message("editor.settings.timeout.defaultNone")
        } else {
            SenderoBundle.message("editor.settings.timeout.default", seconds)
        }
    }

    fun showCookies(folder: String?, count: Int) {
        cookiesLabel.text = when {
            folder == null -> SenderoBundle.message("editor.settings.cookies.topLevel", count)
            else -> SenderoBundle.message("editor.settings.cookies.count", count, folder)
        }
        cookiesLink.isEnabled = count > 0
    }

    private fun hint(text: String) = JBLabel(text).apply {
        foreground = UIUtil.getContextHelpForeground()
        font = JBUI.Fonts.smallFont()
    }

    private class DigitsOnly : DocumentFilter() {
        override fun insertString(fb: FilterBypass, offset: Int, text: String?, attr: AttributeSet?) {
            super.insertString(fb, offset, digits(fb, text), attr)
        }

        override fun replace(fb: FilterBypass, offset: Int, length: Int, text: String?, attrs: AttributeSet?) {
            super.replace(fb, offset, length, digits(fb, text, length), attrs)
        }

        /** At most 4 digits: up to [SenderoSettings.MAX_TIMEOUT_SECONDS]. */
        private fun digits(fb: FilterBypass, text: String?, replaced: Int = 0): String {
            val digits = text.orEmpty().filter(Char::isDigit)
            return digits.take((4 - (fb.document.length - replaced)).coerceAtLeast(0))
        }
    }
}
