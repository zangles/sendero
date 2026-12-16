package io.github.zangles.sendero.ui

import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.util.Computable

/**
 * Runs [block] on the EDT with the write-intent lock, which file and document changes need.
 * Actions get it from the platform; plain Swing callbacks (mouse listeners, links in empty texts,
 * Swing timers) do not, since 2026.x, and must ask for it.
 */
internal fun <T> withWriteIntent(block: () -> T): T =
    WriteIntentReadAction.compute<T>(Computable { block() })
