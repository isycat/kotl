package com.sunnychung.lib.multiplatform.kotlite.model

/**
 * Bounds on one evaluation, so a script that loops or recurses without end stops with a report instead of running on:
 * [steps] counts the nodes evaluated, [callDepth] the function calls in progress at once.
 */
data class ExecutionLimits(val steps: Long = Long.MAX_VALUE, val callDepth: Int = Int.MAX_VALUE) {
    companion object {
        val NONE = ExecutionLimits()
    }
}
