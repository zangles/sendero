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
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import io.github.zangles.sendero.SenderoBundle
import io.github.zangles.sendero.importer.CollectionImport
import io.github.zangles.sendero.importer.CollectionWriter
import io.github.zangles.sendero.importer.ImportException
import io.github.zangles.sendero.importer.ImportedCollection
import io.github.zangles.sendero.settings.SenderoSettings
import io.github.zangles.sendero.storage.EnvironmentStore
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestFiles
import io.github.zangles.sendero.storage.RequestStore
import io.github.zangles.sendero.ui.CurlClipboard
import io.github.zangles.sendero.ui.MethodStyle
import io.github.zangles.sendero.ui.cookies.CookiesDialog
import io.github.zangles.sendero.ui.environment.EnvironmentsDialog
import io.github.zangles.sendero.ui.history.HistoryPanel
import io.github.zangles.sendero.ui.importer.CollectionImportDialog
import io.github.zangles.sendero.ui.importer.CurlImportDialog
import io.github.zangles.sendero.ui.withWriteIntent
import java.awt.BorderLayout
import java.awt.Font
import java.awt.Point
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.IOException
import javax.swing.DropMode
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.TransferHandler
import javax.swing.event.DocumentEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel
import org.jetbrains.annotations.Nls

class RequestTreeToolWindowFactory : ToolWindowFactory, DumbAware {
    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        // The collection on top and the history below, in one view; the divider position is remembered.
        val split = OnePixelSplitter(true, "Sendero.ToolWindow.HistorySplit", 0.65f).apply {
            firstComponent = RequestTreePanel(project, toolWindow.disposable)
            secondComponent = HistoryPanel(project, toolWindow.disposable)
        }
        toolWindow.contentManager.addContent(ContentFactory.getInstance().createContent(split, null, false))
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
    val url: String = "",
) : CollectionNode

/**
 * The collection tree: the global request folder (the same in every project). The current
 * project's top-level folder is shown in bold and expanded when the tree first opens.
 */
internal class RequestTreePanel(
    private val project: Project,
    parentDisposable: Disposable,
) : SimpleToolWindowPanel(true, true) {

    private val store = RequestStore.getInstance()
    private val model = DefaultTreeModel(DefaultMutableTreeNode())
    private val tree = Tree(model)
    private var rebuildQueued = false
    private var firstBuild = true
    private val filterField = SearchTextField(false)

    /** The expanded folders when filtering started, restored when the filter is cleared. */
    private var expandedBeforeFilter: Set<String>? = null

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
        // Anywhere on the row counts, not only on its text, as the selection does. Press and release
        // on the same row rather than mouseClicked, which a move of a pixel or two (drag and drop) cancels.
        tree.addMouseListener(object : MouseAdapter() {
            private var pressedRow = -1

            override fun mousePressed(e: MouseEvent) {
                pressedRow = if (SwingUtilities.isLeftMouseButton(e)) rowAt(e.y) else -1
            }

            override fun mouseReleased(e: MouseEvent) {
                val row = pressedRow
                pressedRow = -1
                if (row < 0 || !SwingUtilities.isLeftMouseButton(e) || rowAt(e.y) != row) return
                val node = TreeUtil.getLastUserObject(tree.getPathForRow(row)) as? RequestNode ?: return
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
            NewCollectionAction(),
            importGroup(),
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
            NewCollectionAction(),
            importGroup(),
            Separator.getInstance(),
            duplicate,
            CopyCurlAction(),
            rename,
            OpenYamlAction(),
            EnvironmentsAction(),
            CookiesAction(),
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
        filterField.textEditor.emptyText.text = SenderoBundle.message("tree.filter.placeholder")
        filterField.addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = filterChanged()
        })
        setContent(JPanel(BorderLayout()).apply {
            add(filterField.apply { border = JBUI.Borders.empty(2, 4) }, BorderLayout.NORTH)
            add(ScrollPaneFactory.createScrollPane(tree, true), BorderLayout.CENTER)
        })
        tree.dragEnabled = true
        tree.dropMode = DropMode.ON
        tree.transferHandler = MoveHandler()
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
        val terms = filterTerms()
        // While filtering everything that matches is expanded; the user's expansion comes back after.
        val expanded = when {
            firstBuild -> null
            terms.isNotEmpty() -> expandedBeforeFilter ?: expandedFolders().also { expandedBeforeFilter = it }
            else -> expandedBeforeFilter ?: expandedFolders()
        }
        val selected = (selectedNode())?.file?.url

        val rootNode = DefaultMutableTreeNode()
        root = if (firstBuild) store.refreshAndFindRoot() else store.findRoot()
        root?.let { addChildren(rootNode, it) }
        if (terms.isNotEmpty()) prune(rootNode, terms)
        model.setRoot(rootNode)

        if (terms.isNotEmpty()) {
            TreeUtil.expandAll(tree)
            tree.emptyText.text = SenderoBundle.message("tree.filter.nothing")
        } else {
            restoreExpansion(rootNode, expanded)
            expandedBeforeFilter = null
            tree.emptyText.text = SenderoBundle.message("tree.empty.text")
        }
        firstBuild = false
        selected?.let(::select)
    }

    // ---- filter

    private fun filterTerms(): List<String> = filterField.text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun filterChanged() = queueRebuild()

    /**
     * Keeps what matches every term: requests by method, name or URL, folders by name (with all
     * they hold). Returns whether [node] stays.
     */
    private fun prune(node: DefaultMutableTreeNode, terms: List<String>): Boolean {
        val own = when (val item = node.userObject) {
            is FolderNode -> terms.all { it in item.file.name.lowercase() }
            is RequestNode -> "${item.method} ${item.name} ${item.url}".lowercase().let { text -> terms.all { it in text } }
            else -> false
        }
        if (own) return true
        val children = node.children().toList().map { it as DefaultMutableTreeNode }
        children.filterNot { prune(it, terms) }.forEach(node::remove)
        return node.childCount > 0
    }

    // ---- drag and drop

    /**
     * Moves a dragged request or folder: onto a folder, into it; onto a request, into its folder;
     * onto empty space, to the top level.
     */
    private inner class MoveHandler : TransferHandler() {
        private var dragged: VirtualFile? = null

        override fun getSourceActions(c: JComponent) = MOVE

        override fun createTransferable(c: JComponent): Transferable? {
            val file = selectedNode()?.file ?: return null
            dragged = file
            return StringSelection(file.url)
        }

        override fun exportDone(source: JComponent, data: Transferable?, action: Int) {
            dragged = null
        }

        override fun canImport(support: TransferSupport): Boolean {
            if (!support.isDrop) return false
            val file = dragged ?: return false
            val target = dropTarget(support) ?: return false
            return store.canMove(file, target)
        }

        override fun importData(support: TransferSupport): Boolean {
            if (!canImport(support)) return false
            val file = dragged ?: return false
            val target = dropTarget(support) ?: return false
            // Moving changes files: do it after the drop, in a write-safe moment.
            ApplicationManager.getApplication().invokeLater({
                withWriteIntent {
                    if (guarded { store.move(file, target) } != null) {
                        rebuild()
                        select(file.url)
                    }
                }
            }, project.disposed)
            return true
        }

        private fun dropTarget(support: TransferSupport): VirtualFile? {
            val location = support.dropLocation as? JTree.DropLocation ?: return null
            return when (val node = location.path?.let { TreeUtil.getLastUserObject(it) as? CollectionNode }) {
                is FolderNode -> node.file
                is RequestNode -> node.file.parent
                null -> root
            }
        }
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
        RequestNode(file, spec.name, spec.method, broken = false, url = spec.url)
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

    /** The row at height [y], wherever it is clicked across the row; -1 below the last row. */
    private fun rowAt(y: Int): Int {
        val row = tree.getClosestRowForLocation(0, y)
        val bounds = tree.getRowBounds(row) ?: return -1
        return if (y >= bounds.y && y < bounds.y + bounds.height) row else -1
    }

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

    private fun importCollection() {
        val descriptor = FileChooserDescriptorFactory.createAllButJarContentsDescriptor()
            .withTitle(SenderoBundle.message("import.chooser.title"))
            .withDescription(SenderoBundle.message("import.chooser.description"))
        val chosen = FileChooser.chooseFiles(descriptor, project, null)
        if (chosen.isEmpty()) return
        val paths = chosen.map { it.toNioPath() }
        val collection = try {
            ProgressManager.getInstance().runProcessWithProgressSynchronously<ImportedCollection, Exception>(
                { CollectionImport.read(paths) },
                SenderoBundle.message("import.progress"),
                true,
                project,
            )
        } catch (e: ImportException) {
            Messages.showErrorDialog(project, e.message, SenderoBundle.message("import.error.title"))
            return
        } catch (e: IOException) {
            Messages.showErrorDialog(project, e.message ?: e.toString(), SenderoBundle.message("import.error.title"))
            return
        }
        if (collection.requests.isEmpty() && collection.environments.isEmpty()) {
            Messages.showInfoMessage(project, SenderoBundle.message("import.empty", collection.name), SenderoBundle.message("import.error.title"))
            return
        }
        val writer = CollectionWriter()
        val (folderName, exists) = writer.destination(collection)
        if (!CollectionImportDialog(project, collection, folderName, exists).showAndGet()) return
        val result = guarded { writer.write(collection) } ?: return
        rebuild()
        select(result.folder.url)
        val lines = mutableListOf(SenderoBundle.message("import.done", result.created, result.folder.name))
        if (result.environmentsAdded + result.environmentsUpdated > 0) {
            lines += SenderoBundle.message("import.done.environments", result.environmentsAdded, result.environmentsUpdated)
        }
        if (result.skipped.isNotEmpty()) {
            lines += SenderoBundle.message("import.done.skipped", result.skipped.size, result.skipped.take(5).joinToString("\n"))
        }
        Messages.showInfoMessage(project, lines.joinToString("\n\n"), SenderoBundle.message("import.done.title"))
    }

    private fun importCurl() {
        val imported = CurlImportDialog.ask(project) ?: return
        val parent = targetFolder(forRequest = true) ?: return
        val file = guarded {
            store.createRequest(parent, imported.spec.name).also { store.save(it, imported.spec) }
        } ?: return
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

    /** A folder at the top level, whatever is selected: it has its own environments and cookies. */
    private fun newCollection() {
        val name = Messages.showInputDialog(
            project,
            SenderoBundle.message("tree.dialog.newCollection.message"),
            SenderoBundle.message("tree.dialog.newCollection.title"),
            null,
            SenderoBundle.message("tree.dialog.newCollection.default"),
            null,
        )?.takeIf { it.isNotBlank() } ?: return
        val root = guarded { store.getOrCreateRoot() } ?: return
        val collection = guarded { store.createFolder(root, name) } ?: return
        rebuild()
        select(collection.url)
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
        // getInstance() is a Kotlin companion that changed between 2026.3 builds: ask for the service.
        val manager = project.getService(FileEditorManager::class.java)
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

    private fun importGroup() = DefaultActionGroup(SenderoBundle.message("tree.action.import"), true).apply {
        templatePresentation.icon = AllIcons.ToolbarDecorator.Import
        add(ImportCurlAction())
        add(ImportCollectionAction())
    }

    private inner class ImportCollectionAction : TreeAction(SenderoBundle.message("tree.action.importCollection"), null) {
        override fun actionPerformed(e: AnActionEvent) = importCollection()
    }

    private inner class ImportCurlAction : TreeAction(SenderoBundle.message("tree.action.importCurl"), null) {
        override fun actionPerformed(e: AnActionEvent) = importCurl()
    }

    private inner class NewFolderAction : TreeAction(SenderoBundle.message("tree.action.newFolder"), AllIcons.Actions.NewFolder) {
        override fun actionPerformed(e: AnActionEvent) = newFolder()
    }

    private inner class NewCollectionAction : TreeAction(SenderoBundle.message("tree.action.newCollection"), AllIcons.Nodes.ModuleGroup) {
        override fun actionPerformed(e: AnActionEvent) = newCollection()
    }

    private inner class CopyCurlAction : TreeAction(SenderoBundle.message("tree.action.copyCurl"), null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedNode() is RequestNode
        }

        override fun actionPerformed(e: AnActionEvent) {
            val node = selectedNode() as? RequestNode ?: return
            val (spec, variables) = guarded { store.load(node.file) to EnvironmentStore.getInstance().variablesFor(node.file) } ?: return
            val row = tree.getPathBounds(tree.selectionPath)
            CurlClipboard.copy(spec, variables, store.baseDir(node.file), tree, row?.let { Point(it.x + JBUI.scale(24), it.y) })
        }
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

    private inner class EnvironmentsAction : TreeAction(SenderoBundle.message("tree.action.environments"), AllIcons.General.Settings) {
        private fun folder() = selectedNode()?.let { EnvironmentStore.getInstance().folderOf(it.file) }

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = folder() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            folder()?.let { EnvironmentsDialog.showAndSave(project, it) }
        }
    }

    private inner class CookiesAction : TreeAction(SenderoBundle.message("tree.action.cookies"), null) {
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedNode() != null
        }

        override fun actionPerformed(e: AnActionEvent) {
            selectedNode()?.let { CookiesDialog.show(project, it.file) }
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
