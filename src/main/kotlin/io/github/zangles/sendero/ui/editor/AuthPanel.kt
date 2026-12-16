package io.github.zangles.sendero.ui.editor

import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPasswordField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.model.AuthType
import io.github.zangles.sendero.model.RequestAuth
import java.awt.BorderLayout
import java.awt.CardLayout
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.event.DocumentEvent

/** The Auth tab: a type (none, Bearer token, Basic) and, below it, the fields of that type. */
class AuthPanel(
    variables: () -> List<VariableSuggestion> = { emptyList() },
    private val onChange: () -> Unit,
) {

    private var updating = false

    private val typeCombo = ComboBox(AuthType.entries.toTypedArray()).apply {
        renderer = object : ColoredListCellRenderer<AuthType>() {
            override fun customizeCellRenderer(list: JList<out AuthType>, value: AuthType?, index: Int, selected: Boolean, hasFocus: Boolean) {
                append(label(value ?: AuthType.NONE))
            }
        }
    }
    private val tokenField = SuggestionTextField(variables = variables, movesFocusOnTab = true)
    private val usernameField = SuggestionTextField(variables = variables, movesFocusOnTab = true)
    private val passwordField = JBPasswordField()
    private val defaultEchoChar = passwordField.echoChar
    private val showPassword = JBCheckBox(SenderoBundle.message("auth.password.show"))

    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)

    val component: JComponent = JPanel(BorderLayout())

    init {
        val typeRow = panel {
            row(SenderoBundle.message("auth.type")) { cell(typeCombo) }
        }
        val none = JBLabel(SenderoBundle.message("auth.none.text")).apply { foreground = UIUtil.getContextHelpForeground() }
        val bearer = panel {
            row(SenderoBundle.message("auth.token")) {
                cell(tokenField).align(AlignX.FILL).comment(SenderoBundle.message("auth.token.comment"))
            }
        }
        val basic = panel {
            row(SenderoBundle.message("auth.username")) { cell(usernameField).align(AlignX.FILL) }
            row(SenderoBundle.message("auth.password")) { cell(passwordField).align(AlignX.FILL) }
            row("") { cell(showPassword) }
        }
        // Each card at the top of its area instead of stretched over the whole tab.
        fun top(content: JComponent) = JPanel(BorderLayout()).apply { add(content, BorderLayout.NORTH) }
        cardPanel.add(top(none), AuthType.NONE.name)
        cardPanel.add(top(bearer), AuthType.BEARER.name)
        cardPanel.add(top(basic), AuthType.BASIC.name)

        component.border = JBUI.Borders.empty(8, 10)
        component.add(typeRow, BorderLayout.NORTH)
        component.add(cardPanel.apply { border = JBUI.Borders.emptyTop(8) }, BorderLayout.CENTER)

        typeCombo.addActionListener {
            showCard()
            changed()
        }
        listOf(tokenField, usernameField, passwordField).forEach { field ->
            field.document.addDocumentListener(object : DocumentAdapter() {
                override fun textChanged(e: DocumentEvent) = changed()
            })
        }
        showPassword.addActionListener {
            passwordField.echoChar = if (showPassword.isSelected) 0.toChar() else defaultEchoChar
        }
        showCard()
    }

    var auth: RequestAuth
        get() = RequestAuth(
            type = typeCombo.item ?: AuthType.NONE,
            token = tokenField.text,
            username = usernameField.text,
            password = String(passwordField.password),
        )
        set(value) {
            updating = true
            try {
                typeCombo.item = value.type
                if (tokenField.text != value.token) tokenField.text = value.token
                if (usernameField.text != value.username) usernameField.text = value.username
                if (String(passwordField.password) != value.password) passwordField.text = value.password
                showCard()
            } finally {
                updating = false
            }
        }

    private fun showCard() = cards.show(cardPanel, (typeCombo.item ?: AuthType.NONE).name)

    private fun changed() {
        if (!updating) onChange()
    }

    companion object {
        fun label(type: AuthType): String = when (type) {
            AuthType.NONE -> SenderoBundle.message("auth.type.none")
            AuthType.BEARER -> SenderoBundle.message("auth.type.bearer")
            AuthType.BASIC -> SenderoBundle.message("auth.type.basic")
        }
    }
}
