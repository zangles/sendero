package io.github.zangles.sendero.importer

import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** Decides what was chosen: a Bruno collection folder (or its root file), Postman JSON exports, or `.http` files. */
object CollectionImport {

    @Throws(ImportException::class, IOException::class)
    fun read(paths: List<Path>): ImportedCollection {
        if (paths.isEmpty()) throw ImportException("Nothing was chosen")
        val single = paths.singleOrNull()
        val brunoDir = when {
            single == null -> null
            single.isDirectory() -> single
            single.name == "opencollection.yml" || single.name == "bruno.json" -> single.parent
            else -> null
        }
        return when {
            brunoDir != null && BrunoImporter.isCollection(brunoDir) -> BrunoImporter.import(brunoDir)
            paths.all(HttpFileImporter::isHttpFile) -> HttpFileImporter.import(paths)
            single != null && single.isDirectory() && HttpFileImporter.hasHttpFiles(single) -> HttpFileImporter.import(paths)
            paths.all { !it.isDirectory() && it.extension.equals("json", ignoreCase = true) } -> PostmanImporter.import(paths)
            else -> throw ImportException(
                "Choose the folder of a Bruno collection (the one with opencollection.yml or bruno.json), " +
                    "the JSON files exported from Postman (a collection and, optionally, its environments), " +
                    "or .http files (or a folder with them)",
            )
        }
    }
}
