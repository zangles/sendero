package io.github.zangles.sendero.ui

import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.ui.MessageType
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.awt.RelativePoint
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.http.CurlExport
import io.github.zangles.sendero.http.RequestBuildException
import io.github.zangles.sendero.http.Variables
import io.github.zangles.sendero.model.RequestSpec
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import javax.swing.JComponent

/** "Copy as cURL": the request with the active environment's values, to the clipboard. */
object CurlClipboard {

    /** Copies [spec] as curl; says so, or why not, in a balloon over [anchor]. Returns the command, or null. */
    fun copy(spec: RequestSpec, variables: Map<String, String>, baseDir: Path?, anchor: JComponent, at: Point? = null): String? {
        val command = try {
            CurlExport.toCurl(Variables.resolve(spec, variables), baseDir)
        } catch (e: RequestBuildException) {
            balloon(anchor, at, SenderoBundle.message("curl.copy.error", e.message ?: ""), MessageType.ERROR)
            return null
        }
        CopyPasteManager.getInstance().setContents(StringSelection(command))
        balloon(anchor, at, SenderoBundle.message("curl.copy.done"), MessageType.INFO)
        return command
    }

    private fun balloon(anchor: JComponent, at: Point?, text: String, type: MessageType) {
        if (!anchor.isShowing) return
        JBPopupFactory.getInstance()
            .createHtmlTextBalloonBuilder(StringUtil.escapeXmlEntities(text), type, null)
            .setFadeoutTime(if (type == MessageType.ERROR) 6000 else 2500)
            .createBalloon()
            .show(if (at != null) RelativePoint(anchor, at) else RelativePoint.getCenterOf(anchor), Balloon.Position.above)
    }
}
