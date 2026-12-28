package com.isycat.kotl.stdlib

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
    tag = "kotl-stdlib",
)

fun setKotlStdlibLogMinLevel(severity: Severity) {
    (log.config as MutableLoggerConfig).minSeverity = severity
}
