package com.sunnychung.lib.multiplatform.kotlite.model

/**
 * Told of a script's top-level statements as they run, in the order they run: a host that shows a script in parts (a
 * notebook's cells) learns from it which part printed what, and what each statement gave.
 */
interface TopLevelObserver {
    /** The statement at [position] is about to run. */
    fun before(position: SourcePosition)

    /** The statement at [position] ran and gave [value]: `Unit`'s value where it gives none (a declaration). */
    fun after(position: SourcePosition, value: RuntimeValue)
}
