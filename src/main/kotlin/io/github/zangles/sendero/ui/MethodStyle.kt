package io.github.zangles.sendero.ui

import com.intellij.ui.JBColor
import java.awt.Color

/** Postman-like colors and short labels for HTTP methods. */
object MethodStyle {

    private val GET = JBColor(0x1E8E3E, 0x6AAB73)
    private val POST = JBColor(0xB76E00, 0xE0A24A)
    private val PUT = JBColor(0x2C64C9, 0x5C92F5)
    private val PATCH = JBColor(0x7D46C9, 0xB18AF2)
    private val DELETE = JBColor(0xC9342F, 0xF0716A)
    private val OTHER = JBColor(0x6C707E, 0x9DA0A8)

    fun color(method: String): Color = when (method.uppercase()) {
        "GET" -> GET
        "POST" -> POST
        "PUT" -> PUT
        "PATCH" -> PATCH
        "DELETE" -> DELETE
        else -> OTHER
    }

    /** Short label for narrow places such as the tree. */
    fun shortLabel(method: String): String = when (val m = method.uppercase()) {
        "DELETE" -> "DEL"
        "OPTIONS" -> "OPT"
        else -> m
    }
}
