package com.sunnychung.lib.multiplatform.kotlite

import co.touchlab.kermit.LogWriter
import co.touchlab.kermit.Logger
import co.touchlab.kermit.MutableLoggerConfig
import co.touchlab.kermit.Severity
import co.touchlab.kermit.platformLogWriter

internal val log = Logger(
    config = object : MutableLoggerConfig {
        override var logWriterList: List<LogWriter> = listOf(platformLogWriter())
        override var minSeverity: Severity = Severity.Info
    },
    tag = "kotlite",
)

fun setKotliteLogMinLevel(severity: Severity) {
    (log.config as MutableLoggerConfig).minSeverity = severity
}

internal inline fun logD(message: () -> String) {
    if (log.config.minSeverity <= Severity.Debug) {
        log.d(message())
    }
}

internal inline fun logV(message: () -> String) {
    if (log.config.minSeverity <= Severity.Verbose) {
        log.v(message())
    }
}
