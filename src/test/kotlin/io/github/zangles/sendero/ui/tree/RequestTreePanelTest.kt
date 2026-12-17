package io.github.zangles.sendero.ui.tree

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.UIUtil
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.RequestStore
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.io.File

class RequestTreePanelTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        // The collection is global: point it at a temp folder, never at the real ~/.sendero.
        SenderoSettings.getInstance().setCollectionPath(File(FileUtil.createTempDirectory("sendero", null, true), "collection").path)
    }

    override fun tearDown() {
        try {
            FileEditorManager.getInstance(project).openFiles.forEach { FileEditorManager.getInstance(project).closeFile(it) }
            SenderoSettings.getInstance().setCollectionPath(null)
        } finally {
            super.tearDown()
        }
    }

    fun testAClickAnywhereOnTheRowOpensTheRequest() {
        val store = RequestStore.getInstance()
        val file = store.createRequest(store.getOrCreateRoot(), "Ping")
        val panel = RequestTreePanel(project, testRootDisposable)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() // the tree is built later
        panel.setSize(600, 400)
        UIUtil.uiTraverser(panel).forEach { it.doLayout() }
        val tree = UIUtil.uiTraverser(panel).filter(Tree::class.java).first()!!
        val rows = (0 until tree.rowCount).map { tree.getPathForRow(it).lastPathComponent.toString() }
        val row = rows.indexOfFirst { "Ping.request.yaml" in it }
        assertTrue("rows: $rows", row >= 0)
        val bounds = tree.getRowBounds(row)
        val editors = FileEditorManager.getInstance(project)

        // Below the last row: nothing opens.
        click(tree, bounds.x + 5, bounds.y + bounds.height * 3)
        assertFalse(editors.isFileOpen(file))

        // Well to the right of the text, on the same row, with a pixel of movement between press and release.
        val x = bounds.x + bounds.width + 120
        val y = bounds.y + bounds.height / 2
        tree.dispatchEvent(mouse(tree, MouseEvent.MOUSE_PRESSED, x, y))
        tree.dispatchEvent(mouse(tree, MouseEvent.MOUSE_RELEASED, x + 1, y))
        assertTrue(editors.isFileOpen(file))
    }

    private fun click(tree: Tree, x: Int, y: Int) {
        tree.dispatchEvent(mouse(tree, MouseEvent.MOUSE_PRESSED, x, y))
        tree.dispatchEvent(mouse(tree, MouseEvent.MOUSE_RELEASED, x, y))
    }

    private fun mouse(tree: Tree, id: Int, x: Int, y: Int) =
        MouseEvent(tree, id, System.currentTimeMillis(), InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, MouseEvent.BUTTON1)
}
