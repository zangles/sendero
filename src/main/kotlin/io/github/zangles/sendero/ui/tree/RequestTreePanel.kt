package io.github.zangles.sendero.ui.tree

import com.intellij.icons.AllIcons
import com.intellij.ide.CommonActionsManager
import com.intellij.ide.DefaultTreeExpander
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestFiles
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.ui.MethodStyle
import io.github.zangles.sendero.ui.withWriteIntent
import org.jetbrains.annotations.Nls
import java.awt.Font
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.IOException
import javax.swing.Icon
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

class RequestTreeToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = RequestTreePanel(project, toolWindow.disposable)
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(panel, null, false))
    }
}

/** What a tree node shows: a folder, or a request read from its YAML file. */
private sealed interface CollectionNode {
    val file: VirtualFile
}

private data class FolderNode(override val file: VirtualFile) : CollectionNode

private data class RequestNode(
    override val file: VirtualFile,
    val name: String,
    val method: String,
    val broken: Boolean,
) : CollectionNode

/**
 * The collection tree: the global request folder (the same in every project). The current
 * project's top-level folder is shown in bold and expanded when the tree first opens.
 */
private class RequestTreePanel(
    private val project: Project,
    parentDisposable: Disposable,
) : SimpleToolWindowPanel(true, true) {

    private val store = RequestStore.getInstance()
    private val model = DefaultTreeModel(DefaultMutableTreeNode())
    private val tree = Tree(model)
    private var rebuildQueued = false
    private var firstBuild = true

    /** The collection folder as of the last rebuild. */
    private var root: VirtualFile? = null

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        tree.cellRenderer = Renderer()
        tree.emptyText.text = SenderoBundle.message("tree.empty.text")
        tree.emptyText.appendSecondaryText(
            SenderoBundle.message("tree.empty.create"),
            SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES,
        ) { withWriteIntent { newRequest() } }
        TreeSpeedSearch.installOn(tree, true) { path -> (TreeUtil.getLastUserObject(path) as? CollectionNode)?.label() ?: "" }

        // A click opens the request (focus stays in the tree); double-click or Enter moves focus to it.
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e)) return
                val path = tree.getPathForLocation(e.x, e.y) ?: return
                val node = TreeUtil.getLastUserObject(path) as? RequestNode ?: return
                withWriteIntent { open(node.file, focus = e.clickCount >= 2) }
            }
        })
        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) (selectedNode() as? RequestNode)?.let { withWriteIntent { open(it.file, focus = true) } }
            }
        })

        val expander = DefaultTreeExpander(tree)
        val toolbarActions = DefaultActionGroup(
            NewRequestAction(),
            NewFolderAction(),
            Separator.getInstance(),
            CommonActionsManager.getInstance().createExpandAllAction(expander, tree),
            CommonActionsManager.getInstance().createCollapseAllAction(expander, tree),
        )
        val duplicate = DuplicateAction()
        val rename = RenameAction()
        val delete = DeleteAction()
        val popupActions = DefaultActionGroup(
            NewRequestAction(),
            NewFolderAction(),
            Separator.getInstance(),
            duplicate,
            rename,
            OpenYamlAction(),
            Separator.getInstance(),
            delete,
        )
        // Keyboard shortcuts work in the tree even though these actions only show in the popup.
        duplicate.registerCustomShortcutSet(CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_D, KeyEvent.CTRL_DOWN_MASK)), tree)
        rename.registerCustomShortcutSet(
            ActionManager.getInstance().getAction(IdeActions.ACTION_RENAME)?.shortcutSet
                ?: CustomShortcutSet(KeyStroke.getKeyStroke(KeyEvent.VK_F6, KeyEvent.SHIFT_DOWN_MASK)),
            tree,
        )
        delete.registerCustomShortcutSet(CommonShortcuts.getDelete(), tree)

        val toolbar = ActionManager.getInstance().createActionToolbar("Sendero.Tree", toolbarActions, true)
        toolbar.targetComponent = tree
        setToolbar(toolbar.component)
        setContent(ScrollPaneFactory.createScrollPane(tree, true))
        PopupHandler.installPopupMenu(tree, popupActions, "Sendero.TreePopup")

        val connection = project.messageBus.connect(parentDisposable)
        connection.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (events.any(::affectsCollection)) queueRebuild()
            }
        })
        connection.subscribe(SenderoSettings.TOPIC, SenderoSettings.Listener {
            firstBuild = true
            queueRebuild()
        })
        queueRebuild()
    }

    // ---- building the tree

    private fun affectsCollection(event: VFileEvent): Boolean {
        val rootPath = store.rootPath
        fun inside(path: String?) = path != null && FileUtil.isAncestor(rootPath, path, false)
        return inside(event.path) || (event is VFileMoveEvent && inside(event.oldPath))
    }

    private fun isProjectFolder(file: VirtualFile): Boolean =
        file.isDirectory && file.parent == root && file.name.equals(store.projectFolderName(project), ignoreCase = true)

    private fun queueRebuild() {
        if (rebuildQueued) return
        rebuildQueued = true
        ApplicationManager.getApplication().invokeLater({
            rebuildQueued = false
            withWriteIntent { rebuild() }
        }, project.disposed)
    }

    private fun rebuild() {
        val expanded = if (firstBuild) null else expandedFolders()
        val selected = (selectedNode())?.file?.url

        val rootNode = DefaultMutableTreeNode()
        root = if (firstBuild) store.refreshAndFindRoot() else store.findRoot()
        root?.let { addChildren(rootNode, it) }
        model.setRoot(rootNode)

        restoreExpansion(rootNode, expanded)
        firstBuild = false
        selected?.let(::select)
    }

    private fun addChildren(parent: DefaultMutableTreeNode, dir: VirtualFile) {
        val (dirs, files) = dir.children.filter { !it.name.startsWith(".") }.partition { it.isDirectory }
        dirs.sortedBy { it.name.lowercase() }.forEach { child ->
            parent.add(DefaultMutableTreeNode(FolderNode(child)).also { addChildren(it, child) })
        }
        files.filter { RequestFiles.isRequestFileName(it.name) }
            .map(::requestNode)
            .sortedBy { it.name.lowercase() }
            .forEach { parent.add(DefaultMutableTreeNode(it, false)) }
    }

    private fun requestNode(file: VirtualFile): RequestNode = try {
        val spec = store.load(file)
        RequestNode(file, spec.name, spec.method, broken = false)
    } catch (_: InvalidRequestFileException) {
        RequestNode(file, RequestFiles.nameFromFileName(file.name), "?", broken = true)
    } catch (_: IOException) {
        RequestNode(file, RequestFiles.nameFromFileName(file.name), "?", broken = true)
    }

    private fun expandedFolders(): Set<String> {
        val result = mutableSetOf<String>()
        TreeUtil.collectExpandedPaths(tree).forEach { path ->
            (TreeUtil.getLastUserObject(path) as? FolderNode)?.let { result += it.file.url }
        }
        return result
    }

    /** [expanded] null: first build, expand the current project's folder (and everything in it). */
    private fun restoreExpansion(node: DefaultMutableTreeNode, expanded: Set<String>?, insideProject: Boolean = false) {
        for (child in node.children()) {
            val treeNode = child as DefaultMutableTreeNode
            val folder = treeNode.userObject as? FolderNode ?: continue
            val inProject = insideProject || isProjectFolder(folder.file)
            if (if (expanded == null) inProject else folder.file.url in expanded) {
                tree.expandPath(TreePath(treeNode.path))
                restoreExpansion(treeNode, expanded, inProject)
            }
        }
    }

    private fun select(url: String) {
        val root = model.root as DefaultMutableTreeNode
        val node = root.depthFirstEnumeration().asSequence()
            .map { it as DefaultMutableTreeNode }
            .firstOrNull { (it.userObject as? CollectionNode)?.file?.url == url } ?: return
        TreeUtil.selectPath(tree, TreePath(node.path))
    }

    private fun selectedNode(): CollectionNode? = TreeUtil.getLastUserObject(tree.selectionPath) as? CollectionNode

    // ---- operations

    /**
     * Where a new item goes: the selected folder, or the folder of the selected request. With nothing
     * selected, requests go to the project's folder (created on first use) and folders to the top level.
     */
    private fun targetFolder(forRequest: Boolean): VirtualFile? = when (val node = selectedNode()) {
        is FolderNode -> node.file
        is RequestNode -> node.file.parent
        null -> null
    } ?: guarded { if (forRequest) store.getOrCreateProjectFolder(project) else store.getOrCreateRoot() }

    private fun newRequest() {
        val name = Messages.showInputDialog(
            project,
            SenderoBundle.message("tree.dialog.newRequest.message"),
            SenderoBundle.message("tree.dialog.newRequest.title"),
            null,
            SenderoBundle.message("tree.dialog.newRequest.default"),
            null,
        )?.takeIf { it.isNotBlank() } ?: return
        val parent = targetFolder(forRequest = true) ?: return
        val file = guarded { store.createRequest(parent, name) } ?: return
        rebuild()
        select(file.url)
        open(file, focus = true)
    }

    private fun newFolder() {
        val name = Messages.showInputDialog(
            project,
            SenderoBundle.message("tree.dialog.newFolder.message"),
            SenderoBundle.message("tree.dialog.newFolder.title"),
            null,
            SenderoBundle.message("tree.dialog.newFolder.default"),
            null,
        )?.takeIf { it.isNotBlank() } ?: return
        val parent = targetFolder(forRequest = false) ?: return
        val folder = guarded { store.createFolder(parent, name) } ?: return
        rebuild()
        select(folder.url)
    }

    private fun duplicate(node: RequestNode) {
        val parent = node.file.parent ?: return
        val file = guarded {
            val spec = store.load(node.file)
            val copyName = SenderoBundle.message("tree.duplicate.suffix", spec.name)
            store.createRequest(parent, copyName).also { store.save(it, spec.copy(name = copyName)) }
        } ?: return
        rebuild()
        select(file.url)
        open(file, focus = false)
    }

    private fun rename(node: CollectionNode) {
        val current = node.label()
        val name = Messages.showInputDialog(
            project,
            SenderoBundle.message("tree.dialog.rename.message"),
            SenderoBundle.message("tree.dialog.rename.title"),
            null,
            current,
            null,
        )?.takeIf { it.isNotBlank() && it != current } ?: return
        guarded { store.rename(node.file, name) }
        rebuild()
        select(node.file.url)
    }

    private fun delete(node: CollectionNode) {
        val message = when (node) {
            is FolderNode -> SenderoBundle.message("tree.dialog.delete.folder", node.label())
            is RequestNode -> SenderoBundle.message("tree.dialog.delete.request", node.label())
        }
        val answer = Messages.showYesNoDialog(
            project, message, SenderoBundle.message("tree.dialog.delete.title"), Messages.getQuestionIcon(),
        )
        if (answer != Messages.YES) return
        guarded { store.delete(node.file) }
        rebuild()
    }

    private fun open(file: VirtualFile, focus: Boolean) {
        if (file.isValid) OpenFileDescriptor(project, file).navigate(focus)
    }

    private fun openYaml(file: VirtualFile) {
        if (!file.isValid) return
        // Open (or reuse) the file, then switch to its plain text tab.
        val manager = FileEditorManager.getInstance(project)
        OpenFileDescriptor(project, file).navigate(true)
        manager.setSelectedEditor(file, TEXT_EDITOR_PROVIDER_ID)
    }

    private fun <T> guarded(block: () -> T): T? = try {
        block()
    } catch (e: IOException) {
        Messages.showErrorDialog(project, e.message ?: e.toString(), SenderoBundle.message("tree.error.title"))
        null
    } catch (e: InvalidRequestFileException) {
        Messages.showErrorDialog(project, e.message ?: e.toString(), SenderoBundle.message("tree.error.title"))
        null
    }

    private fun CollectionNode.label(): String = when (this) {
        is FolderNode -> file.name
        is RequestNode -> name
    }

    // ---- actions

    private abstract inner class TreeAction(@Nls text: String, icon: Icon?) : DumbAwareAction(text, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
    }

    private inner class NewRequestAction : TreeAction(SenderoBundle.message("tree.action.newRequest"), AllIcons.General.Add) {
        override fun actionPerformed(e: AnActionEvent) = newRequest()
    }

    private inner class NewFolderAction : TreeAction(SenderoBundle.message("tree.action.newFolder"), AllIcons.Actions.NewFolder) {
        override fun actionPerformed(e: AnActionEvent) = newFolder()
    }

    private inner class DuplicateAction : TreeAction(SenderoBundle.message("tree.action.duplicate"), AllIcons.Actions.Copy) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedNode() is RequestNode
        }

        override fun actionPerformed(e: AnActionEvent) {
            (selectedNode() as? RequestNode)?.let(::duplicate)
        }
    }

    private inner class RenameAction : TreeAction(SenderoBundle.message("tree.action.rename"), null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedNode() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            selectedNode()?.let(::rename)
        }
    }

    private inner class OpenYamlAction : TreeAction(SenderoBundle.message("tree.action.openYaml"), null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedNode() is RequestNode
        }

        override fun actionPerformed(e: AnActionEvent) {
            (selectedNode() as? RequestNode)?.let { openYaml(it.file) }
        }
    }

    private inner class DeleteAction : TreeAction(SenderoBundle.message("tree.action.delete"), AllIcons.General.Remove) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedNode() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            selectedNode()?.let(::delete)
        }
    }

    // ---- rendering

    private inner class Renderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            when (val node = (value as? DefaultMutableTreeNode)?.userObject) {
                is FolderNode -> {
                    icon = AllIcons.Nodes.Folder
                    if (isProjectFolder(node.file)) {
                        append(node.file.name, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
                        append("  " + SenderoBundle.message("tree.folder.currentProject"), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
                    } else {
                        append(node.file.name)
                    }
                }
                is RequestNode -> {
                    val methodFont = font.deriveFont(Font.BOLD, font.size2D - 1)
                    val methodWidth = getFontMetrics(methodFont).stringWidth("PATCH") + 8
                    append(
                        MethodStyle.shortLabel(node.method),
                        SimpleTextAttributes(SimpleTextAttributes.STYLE_BOLD or SimpleTextAttributes.STYLE_SMALLER, MethodStyle.color(node.method)),
                    )
                    appendTextPadding(methodWidth)
                    if (node.broken) {
                        append(node.name, SimpleTextAttributes.ERROR_ATTRIBUTES)
                        append("  " + SenderoBundle.message("tree.request.invalid"), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES)
                    } else {
                        append(node.name)
                    }
                }
            }
        }
    }
}

/** Id of the platform's plain text editor provider (the "Text" tab). */
private const val TEXT_EDITOR_PROVIDER_ID = "text-editor"
