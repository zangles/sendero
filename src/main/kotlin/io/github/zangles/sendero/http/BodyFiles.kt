package io.github.zangles.sendero.http

import java.io.IOException
import java.net.URLConnection
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** Files in request bodies (multipart fields and file bodies). Pure: no IDE dependencies. */
object BodyFiles {

    /**
     * The file [path] points to: `~/` is the home folder, and a relative path starts at [baseDir],
     * the folder of the request file. Fails, saying why, when there is no such file.
     */
    @Throws(RequestBuildException::class)
    fun resolve(path: String, baseDir: Path?): Path {
        val text = path.trim()
        if (text.isEmpty()) throw RequestBuildException("Choose a file to send")
        val file = try {
            val expanded = if (text == "~" || text.startsWith("~/") || text.startsWith("~\\")) {
                Path.of(System.getProperty("user.home"), text.drop(1).trimStart('/', '\\'))
            } else {
                Path.of(text)
            }
            when {
                expanded.isAbsolute -> expanded
                baseDir != null -> baseDir.resolve(expanded)
                else -> throw RequestBuildException("Cannot tell where the relative path $text starts")
            }.normalize()
        } catch (_: InvalidPathException) {
            throw RequestBuildException("Invalid file path: $text")
        }
        if (!Files.isRegularFile(file)) throw RequestBuildException("File not found: $file")
        if (!Files.isReadable(file)) throw RequestBuildException("Cannot read the file $file")
        return file
    }

    /** The Content-Type for a file, from the system and then its extension; `application/octet-stream` if unknown. */
    fun contentType(file: Path): String {
        val probed = try {
            Files.probeContentType(file)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
        return probed ?: URLConnection.guessContentTypeFromName(file.fileName.toString()) ?: OCTET_STREAM
    }

    /**
     * How to save a chosen file in the request: relative to [requestDir] when it is inside the
     * collection ([collectionRoot]), so the collection can be moved or shared with its files;
     * absolute otherwise. Always with `/`.
     */
    fun pathToStore(chosen: Path, requestDir: Path?, collectionRoot: Path?): String {
        val file = chosen.toAbsolutePath().normalize()
        if (requestDir != null && collectionRoot != null && file.startsWith(collectionRoot.toAbsolutePath().normalize())) {
            return requestDir.toAbsolutePath().normalize().relativize(file).toString().replace('\\', '/')
        }
        return file.toString().replace('\\', '/')
    }

    const val OCTET_STREAM = "application/octet-stream"
}
