package io.github.zangles.sendero.importer

import io.github.zangles.sendero.model.Environment
import io.github.zangles.sendero.model.RequestSpec

class ImportException(message: String) : Exception(message)

/** A request of an imported collection and the folders it sits in, from the collection's top. */
data class ImportedRequest(val folders: List<String>, val spec: RequestSpec)

/** What a Bruno or Postman importer read, before anything is written. */
data class ImportedCollection(
    val name: String,
    /** "Bruno", "Postman" or ".http", for messages. */
    val source: String,
    val requests: List<ImportedRequest>,
    val environments: List<Environment>,
    val warnings: List<String>,
)

/** Collects warnings, folding the repeated per-request ones into one line with a count. */
internal class ImportWarnings {
    private val lines = linkedSetOf<String>()
    private val counted = linkedMapOf<String, MutableList<String>>()

    operator fun plusAssign(line: String) {
        lines += line
    }

    /** One line per [what], with how many requests and the first few names ([where]). */
    fun count(what: String, where: String) {
        counted.getOrPut(what) { mutableListOf() } += where
    }

    fun toList(): List<String> = lines.toList() + counted.map { (what, where) ->
        val names = where.distinct()
        val sample = names.take(3).joinToString(", ") + if (names.size > 3) "…" else ""
        "$what (${names.size}: $sample)"
    }
}
