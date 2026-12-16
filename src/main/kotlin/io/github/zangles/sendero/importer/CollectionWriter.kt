package io.github.zangles.sendero.importer

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.storage.EnvironmentStore
import io.github.zangles.sendero.storage.InvalidRequestFileException
import io.github.zangles.sendero.storage.RequestFiles
import io.github.zangles.sendero.storage.RequestStore
import java.io.IOException

/**
 * Writes an imported collection as a project folder (a top-level folder named after the collection)
 * of the Sendero collection. Importing again is safe: an existing folder is reused, requests that
 * already exist are left as they are, and existing environments only get the variables they lack.
 */
class CollectionWriter(
    private val store: RequestStore = RequestStore.getInstance(),
    private val environments: EnvironmentStore = EnvironmentStore.getInstance(),
) {

    class Result(
        val folder: VirtualFile,
        val created: Int,
        /** Paths, inside the folder, of requests that already existed and were kept. */
        val skipped: List<String>,
        val environmentsAdded: Int,
        val environmentsUpdated: Int,
    )

    /** The folder an import of [collection] writes to, and whether it exists already. */
    fun destination(collection: ImportedCollection): Pair<String, Boolean> {
        val name = RequestFiles.sanitize(collection.name, fallback = "Imported")
        return name to (store.findRoot()?.let { childFolder(it, name) } != null)
    }

    @RequiresEdt
    @Throws(IOException::class, InvalidRequestFileException::class)
    fun write(collection: ImportedCollection): Result {
        val top = folder(store.getOrCreateRoot(), collection.name)
        val createdNow = mutableSetOf<VirtualFile>()
        val skipped = mutableListOf<String>()
        for (request in collection.requests) {
            var parent = top
            for (name in request.folders) parent = folder(parent, name)
            val fileName = RequestFiles.sanitize(request.spec.name) + RequestFiles.EXTENSION
            val existing = parent.children.firstOrNull { it.name.equals(fileName, ignoreCase = true) }
            if (existing != null && existing !in createdNow) {
                skipped += (request.folders + request.spec.name).joinToString(" / ")
                continue
            }
            // Two requests with one name in one folder of the import: both are kept.
            val file = store.createRequest(parent, request.spec.name)
            store.save(file, request.spec)
            createdNow += file
        }
        val (added, updated) = mergeEnvironments(top, collection.environments)
        return Result(top, createdNow.size, skipped, added, updated)
    }

    private fun mergeEnvironments(folder: VirtualFile, imported: List<Environment>): Pair<Int, Int> {
        if (imported.isEmpty()) return 0 to 0
        val merged = environments.load(folder).toMutableList()
        var added = 0
        var updated = 0
        for (env in imported) {
            val index = merged.indexOfFirst { it.name == env.name }
            if (index < 0) {
                merged += env
                added++
                continue
            }
            val existing = merged[index]
            val missing = env.variables.filter { variable -> existing.variables.none { it.key == variable.key } }
            if (missing.isNotEmpty()) {
                merged[index] = existing.copy(variables = existing.variables + missing)
                updated++
            }
        }
        if (added + updated > 0) environments.save(folder, merged)
        if (environments.activeName(folder) == null) environments.setActive(folder, imported.first().name)
        return added to updated
    }

    private fun folder(parent: VirtualFile, name: String): VirtualFile =
        childFolder(parent, RequestFiles.sanitize(name, fallback = "New Folder")) ?: store.createFolder(parent, name)

    private fun childFolder(parent: VirtualFile, sanitized: String): VirtualFile? =
        parent.children.firstOrNull { it.isDirectory && it.name.equals(sanitized, ignoreCase = true) }
}
