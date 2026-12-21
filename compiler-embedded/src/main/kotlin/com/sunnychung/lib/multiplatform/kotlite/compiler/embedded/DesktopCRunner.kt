package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Deterministic board/host event captured identically by the Kotlin interpreter harness,
 * Pico simulator, and Desktop C harness.
 */
sealed interface BoardEvent {
    data class GpioInit(val pin: Int, val output: Boolean) : BoardEvent
    data class GpioWrite(val pin: Int, val high: Boolean) : BoardEvent
    data class GpioRead(val pin: Int, val value: Boolean) : BoardEvent
    data class AdcRead(val channel: Int, val value: Int) : BoardEvent
    data class SleepMs(val ms: Int, val ticksMs: Int) : BoardEvent
    data class Trace(val tag: Int, val value: Int) : BoardEvent
    data class LogOutput(val message: String) : BoardEvent
    data class WatchdogEnable(val timeoutMs: Int) : BoardEvent
    data class WatchdogFeed(val ticksMs: Int) : BoardEvent
}

data class BoardInputScript(
    val initialGpioIn: Map<Int, Boolean> = emptyMap(),
    val adcSamplesByChannel: Map<Int, List<Int>> = emptyMap(),
    val maxSleeps: Int = 0, // 0 = unlimited
    val maxLedWrites: Int = 0, // 0 = unlimited
    val watchdogInitialTimeoutMs: Int = 0, // >0 arms watchdog from reset (max 8388 ms on RP2040)
) {
    init {
        require(watchdogInitialTimeoutMs in 0..StandardBoardIntrinsics.WATCHDOG_MAX_TIMEOUT_MS) {
            "watchdogInitialTimeoutMs must be in 0..${StandardBoardIntrinsics.WATCHDOG_MAX_TIMEOUT_MS}, got $watchdogInitialTimeoutMs"
        }
    }
}

enum class FaultCategory {
    DIV_BY_ZERO,
    INDEX_OUT_OF_BOUNDS,
    UNREACHABLE,
    NULL_POINTER,
    ILLEGAL_ARGUMENT,
    NO_SUCH_ELEMENT,
    WATCHDOG_TIMEOUT,
}

sealed interface ExecutionOutcome {
    data class Returned(val value: Any?, val events: List<BoardEvent>) : ExecutionOutcome
    data class StoppedByLimit(val events: List<BoardEvent>) : ExecutionOutcome
    data class Faulted(
        val category: FaultCategory,
        val file: String?,
        val line: Int?,
        val events: List<BoardEvent>,
    ) : ExecutionOutcome
}

enum class DesktopCompilerMode {
    GCC,
    CLANG_UBSAN,
}

data class DesktopRunResult(
    val mode: DesktopCompilerMode,
    val outcome: ExecutionOutcome,
    val compilerCommand: List<String>,
    val exitCode: Int,
    val rawStdout: String,
    val rawStderr: String,
)

/**
 * Wraps an [EmittedC11Unit] in a deterministic desktop C11 test harness implementing board
 * GPIO/ADC/clock/trace intrinsics and compiles & runs it with GCC and/or Clang UBSan.
 */
object DesktopCRunner {

    private val UNIT_NAME_REGEX = Regex("^[A-Za-z0-9_-]+$")

    fun compileAndRun(
        unit: EmittedC11Unit,
        mode: DesktopCompilerMode,
        inputs: BoardInputScript = BoardInputScript(),
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        workDir: Path? = null,
    ): DesktopRunResult {
        val ownTemp = workDir == null
        require(UNIT_NAME_REGEX.matches(unit.unitName)) {
            "Invalid unitName '${unit.unitName}': must match ^[A-Za-z0-9_-]+$"
        }
        val dir = workDir ?: Files.createTempDirectory("kotl-desktop-c-")
        try {
            val cPath = dir.resolve(unit.cFileName)
            val hPath = dir.resolve(unit.headerFileName)
            val harnessPath = dir.resolve("kotl_desktop_harness.c")
            Files.write(cPath, unit.cSource.toByteArray(StandardCharsets.UTF_8))
            Files.write(hPath, unit.headerSource.toByteArray(StandardCharsets.UTF_8))
            Files.write(harnessPath, generateHarnessC(unit, inputs).toByteArray(StandardCharsets.UTF_8))

            val exeName = if (toolchains.isWindows) "kotl_test_${mode.name.lowercase()}.exe" else "kotl_test_${mode.name.lowercase()}"
            val exePath = dir.resolve(exeName)

            val compileCmd: List<String>
            when (mode) {
                DesktopCompilerMode.GCC -> {
                    val gcc = toolchains.gcc ?: error("GCC toolchain not found on host ${toolchains.hostOs}")
                    compileCmd = listOf(
                        gcc.path.toString(),
                        "-std=c11", "-O1", "-Wall", "-Wextra", "-Werror",
                        cPath.toString(),
                        harnessPath.toString(),
                        "-o", exePath.toString(),
                    )
                    val compRes = ToolchainDiscovery.runProcess(
                        command = compileCmd,
                        workingDir = dir,
                        prependPathDirs = gcc.extraPathDirs,
                    )
                    if (compRes.exitCode != 0) {
                        error("GCC compilation failed (exit=${compRes.exitCode}):\nSTDOUT:\n${compRes.stdout}\nSTDERR:\n${compRes.stderr}")
                    }
                }
                DesktopCompilerMode.CLANG_UBSAN -> {
                    val clang = toolchains.clang ?: error("Clang toolchain not found on host ${toolchains.hostOs}")
                    if (toolchains.isWindows) {
                        val gcc = toolchains.gcc ?: error("MinGW GCC linker required alongside Clang on Windows")
                        val objPath = dir.resolve("${unit.unitName}_ubsan.o")
                        val clangCmd = listOf(
                            clang.path.toString(),
                            "--target=x86_64-w64-windows-gnu",
                            "-std=c11", "-O1", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined", "-fsanitize-trap=undefined",
                            "-c", cPath.toString(),
                            "-o", objPath.toString(),
                        )
                        val cRes = ToolchainDiscovery.runProcess(
                            command = clangCmd,
                            workingDir = dir,
                            prependPathDirs = clang.extraPathDirs,
                        )
                        if (cRes.exitCode != 0) {
                            error("Clang UBSan compilation failed (exit=${cRes.exitCode}):\nSTDOUT:\n${cRes.stdout}\nSTDERR:\n${cRes.stderr}")
                        }
                        val linkCmd = listOf(
                            gcc.path.toString(),
                            "-std=c11", "-O1", "-Wall", "-Wextra", "-Werror",
                            objPath.toString(),
                            harnessPath.toString(),
                            "-o", exePath.toString(),
                        )
                        val lRes = ToolchainDiscovery.runProcess(
                            command = linkCmd,
                            workingDir = dir,
                            prependPathDirs = gcc.extraPathDirs,
                        )
                        if (lRes.exitCode != 0) {
                            error("MinGW link after Clang UBSan failed (exit=${lRes.exitCode}):\nSTDOUT:\n${lRes.stdout}\nSTDERR:\n${lRes.stderr}")
                        }
                        compileCmd = clangCmd + listOf("&&") + linkCmd
                    } else {
                        compileCmd = listOf(
                            clang.path.toString(),
                            "-std=c11", "-O1", "-Wall", "-Wextra", "-Werror",
                            "-fsanitize=undefined,address",
                            "-fno-sanitize-recover=all",
                            cPath.toString(),
                            harnessPath.toString(),
                            "-o", exePath.toString(),
                        )
                        val cRes = ToolchainDiscovery.runProcess(
                            command = compileCmd,
                            workingDir = dir,
                            prependPathDirs = clang.extraPathDirs,
                        )
                        if (cRes.exitCode != 0) {
                            error("Clang UBSan+ASan compilation failed (exit=${cRes.exitCode}):\nSTDOUT:\n${cRes.stdout}\nSTDERR:\n${cRes.stderr}")
                        }
                    }
                }
            }

            val runPathDirs = if (toolchains.isWindows) toolchains.gcc?.extraPathDirs.orEmpty() else emptyList()
            val runRes = ToolchainDiscovery.runProcess(
                command = listOf(exePath.toString()),
                workingDir = dir,
                prependPathDirs = runPathDirs,
                timeoutSeconds = 30,
            )
            // M5: Explicitly fail on execution timeout before inspecting stdout/exitCode.
            if (runRes.timedOut) {
                error("Desktop C executable timed out in mode $mode:\nSTDOUT:\n${runRes.stdout}\nSTDERR:\n${runRes.stderr}")
            }
            // C4: Any sanitizer/stderr output under CLANG_UBSAN must fail closed immediately.
            if (mode == DesktopCompilerMode.CLANG_UBSAN && runRes.stderr.isNotBlank()) {
                error("Clang UBSan run emitted stderr diagnostics (exit=${runRes.exitCode}):\nSTDERR:\n${runRes.stderr}\nSTDOUT:\n${runRes.stdout}")
            }
            val outcome = parseHarnessOutput(unit, runRes.stdout, runRes.exitCode, runRes.stderr)
            return DesktopRunResult(
                mode = mode,
                outcome = outcome,
                compilerCommand = compileCmd,
                exitCode = runRes.exitCode,
                rawStdout = runRes.stdout,
                rawStderr = runRes.stderr,
            )
        } finally {
            if (ownTemp) {
                dir.toFile().deleteRecursively()
            }
        }
    }

    private fun generateHarnessC(unit: EmittedC11Unit, inputs: BoardInputScript): String {
        val sb = StringBuilder(2048)
        sb.append("#include <stdio.h>\n")
        sb.append("#include <stdlib.h>\n")
        sb.append("#include <stdint.h>\n")
        sb.append("#include <stdbool.h>\n")
        sb.append("#include <inttypes.h>\n")
        sb.append("#include \"${unit.headerFileName}\"\n\n")

        sb.append("static bool g_gpio_out[30] = {0};\n")
        sb.append("static bool g_gpio_val[30] = {")
        sb.append((0 until 30).joinToString(", ") { pin -> if (inputs.initialGpioIn[pin] == true) "true" else "false" })
        sb.append("};\n")
        sb.append("static int32_t g_ticks_ms = INT32_C(0);\n")
        sb.append("static int32_t g_sleep_count = INT32_C(0);\n")
        sb.append("static const int32_t g_max_sleeps = ${formatCInt32(inputs.maxSleeps)};\n")
        sb.append("static int32_t g_led_writes = INT32_C(0);\n")
        sb.append("static const int32_t g_max_led_writes = ${formatCInt32(inputs.maxLedWrites)};\n")
        sb.append("static bool g_wdt_enabled = ${if (inputs.watchdogInitialTimeoutMs > 0) "true" else "false"};\n")
        sb.append("static int32_t g_wdt_timeout_ms = ${formatCInt32(inputs.watchdogInitialTimeoutMs.coerceAtLeast(0))};\n")
        sb.append("static int32_t g_wdt_last_feed_ms = INT32_C(0);\n\n")

        // Scripted ADC channels (RP2040: 5 channels 0..4)
        val hasAdcSamples = (0 until 5).any { inputs.adcSamplesByChannel[it]?.isNotEmpty() == true }
        for (ch in 0 until 5) {
            val samples = inputs.adcSamplesByChannel[ch].orEmpty()
            if (samples.isNotEmpty()) {
                sb.append("static const int32_t g_adc_ch$ch[${samples.size}] = { ")
                sb.append(samples.joinToString(", ") { formatCInt32(it) })
                sb.append(" };\n")
            }
        }
        if (hasAdcSamples) {
            sb.append("static int32_t g_adc_cursor[5] = {0};\n\n")
        } else {
            sb.append("\n")
        }

        sb.append("_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {\n")
        sb.append("    printf(\"FAULT %\" PRIu32 \":%\" PRIu32 \":%\" PRIu32 \"\\n\", file_id, line, code);\n")
        sb.append("    fflush(stdout);\n")
        sb.append("    exit(100 + (int)code);\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_gpio_init(int32_t pin, bool output) {\n")
        sb.append("    if (pin >= 0 && pin < 30) { g_gpio_out[pin] = output; }\n")
        sb.append("    printf(\"EVENT GPIO_INIT %\" PRId32 \" %d\\n\", pin, output ? 1 : 0);\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_gpio_set(int32_t pin, bool high) {\n")
        sb.append("    if (pin >= 0 && pin < 30) { g_gpio_val[pin] = high; }\n")
        sb.append("    printf(\"EVENT GPIO_SET %\" PRId32 \" %d\\n\", pin, high ? 1 : 0);\n")
        sb.append("}\n\n")

        sb.append("bool kotl_board_gpio_get(int32_t pin) {\n")
        sb.append("    bool v = (pin >= 0 && pin < 30) ? g_gpio_val[pin] : false;\n")
        sb.append("    printf(\"EVENT GPIO_GET %\" PRId32 \" %d\\n\", pin, v ? 1 : 0);\n")
        sb.append("    return v;\n")
        sb.append("}\n\n")

        sb.append("int32_t kotl_board_adc_read(int32_t channel) {\n")
        sb.append("    int32_t val = 0;\n")
        sb.append("    switch (channel) {\n")
        for (ch in 0 until 5) {
            val samples = inputs.adcSamplesByChannel[ch].orEmpty()
            if (samples.isNotEmpty()) {
                sb.append("        case $ch: {\n")
                sb.append("            int32_t idx = g_adc_cursor[$ch];\n")
                sb.append("            if (idx >= ${samples.size}) { idx = ${samples.size - 1}; }\n")
                sb.append("            val = g_adc_ch$ch[idx];\n")
                sb.append("            g_adc_cursor[$ch] = idx + 1;\n")
                sb.append("            break;\n")
                sb.append("        }\n")
            }
        }
        sb.append("        default: val = 0; break;\n")
        sb.append("    }\n")
        sb.append("    printf(\"EVENT ADC_READ %\" PRId32 \" %\" PRId32 \"\\n\", channel, val);\n")
        sb.append("    return val;\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_sleep_ms(int32_t ms) {\n")
        sb.append("    if (ms > 0) { g_ticks_ms = (int32_t)((uint32_t)g_ticks_ms + (uint32_t)ms); }\n")
        sb.append("    printf(\"EVENT SLEEP_MS %\" PRId32 \" %\" PRId32 \"\\n\", ms, g_ticks_ms);\n")
        sb.append("    if (g_wdt_enabled && ((uint32_t)g_ticks_ms - (uint32_t)g_wdt_last_feed_ms) >= (uint32_t)g_wdt_timeout_ms) {\n")
        sb.append("        kotl_fault(UINT32_C(0), UINT32_C(0), UINT32_C(7));\n")
        sb.append("    }\n")
        sb.append("    g_sleep_count++;\n")
        sb.append("    if (g_max_sleeps > 0 && g_sleep_count >= g_max_sleeps) {\n")
        sb.append("        printf(\"STOP\\n\");\n")
        sb.append("        fflush(stdout);\n")
        sb.append("        exit(0);\n")
        sb.append("    }\n")
        sb.append("}\n\n")

        sb.append("int32_t kotl_board_ticks_ms(void) {\n")
        sb.append("    return g_ticks_ms;\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_watchdog_enable(int32_t timeout_ms) {\n")
        sb.append("    if (timeout_ms <= 0 || timeout_ms > INT32_C(${StandardBoardIntrinsics.WATCHDOG_MAX_TIMEOUT_MS})) { kotl_fault(UINT32_C(0), UINT32_C(0), UINT32_C(5)); }\n")
        sb.append("    g_wdt_enabled = true;\n")
        sb.append("    g_wdt_timeout_ms = timeout_ms;\n")
        sb.append("    g_wdt_last_feed_ms = g_ticks_ms;\n")
        sb.append("    printf(\"EVENT WDT_ENABLE %\" PRId32 \"\\n\", timeout_ms);\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_watchdog_feed(void) {\n")
        sb.append("    g_wdt_last_feed_ms = g_ticks_ms;\n")
        sb.append("    printf(\"EVENT WDT_FEED %\" PRId32 \"\\n\", g_ticks_ms);\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_trace_event(int32_t tag, int32_t value) {\n")
        sb.append("    printf(\"EVENT TRACE %\" PRId32 \" %\" PRId32 \"\\n\", tag, value);\n")
        sb.append("}\n\n")

        sb.append("int32_t kotl_board_read_adc(void) {\n")
        sb.append("    return kotl_board_adc_read(INT32_C(0));\n")
        sb.append("}\n\n")

        sb.append("void kotl_board_write_led(bool on) {\n")
        sb.append("    kotl_board_gpio_set(INT32_C(25), on);\n")
        sb.append("    g_led_writes++;\n")
        sb.append("    if (g_max_led_writes > 0 && g_led_writes >= g_max_led_writes) {\n")
        sb.append("        printf(\"STOP\\n\");\n")
        sb.append("        fflush(stdout);\n")
        sb.append("        exit(0);\n")
        sb.append("    }\n")
        sb.append("}\n\n")

        sb.append("#ifdef KOTL_HAS_STR_VIEW\n")
        sb.append("static void kotl_print_hex_str(kotl_str_view_t msg) {\n")
        sb.append("    if (msg.byte_len <= 0 || msg.data == NULL) { printf(\"-\"); return; }\n")
        sb.append("    for (int32_t i = 0; i < msg.byte_len; ++i) { printf(\"%02x\", (unsigned int)msg.data[i]); }\n")
        sb.append("}\n")
        sb.append("void kotl_board_write_log(kotl_str_view_t msg) {\n")
        sb.append("    printf(\"EVENT LOG \");\n")
        sb.append("    kotl_print_hex_str(msg);\n")
        sb.append("    printf(\"\\n\");\n")
        sb.append("}\n")
        sb.append("void kotl_board_dma_send_string(kotl_str_view_t msg) {\n")
        sb.append("    kotl_board_write_log(msg);\n")
        sb.append("}\n")
        sb.append("#endif\n\n")

        sb.append("int main(void) {\n")
        sb.append("    kotl_init_globals();\n")
        emitReturnPrint(sb, unit.entryReturnType, "${unit.entryCSymbol}()")
        sb.append("    fflush(stdout);\n")
        sb.append("    return 0;\n")
        sb.append("}\n")
        return sb.toString()
    }

    private fun emitReturnPrint(sb: StringBuilder, retType: IrType, callExpr: String) {
        when (retType) {
            IrType.I32 -> {
                sb.append("    int32_t r = $callExpr;\n")
                sb.append("    printf(\"RETURN I32 %\" PRId32 \"\\n\", r);\n")
            }
            IrType.I64 -> {
                sb.append("    int64_t r = $callExpr;\n")
                sb.append("    printf(\"RETURN I64 %\" PRId64 \"\\n\", r);\n")
            }
            IrType.U32 -> {
                sb.append("    uint32_t r = $callExpr;\n")
                sb.append("    printf(\"RETURN U32 %\" PRIu32 \"\\n\", r);\n")
            }
            IrType.U64 -> {
                sb.append("    uint64_t r = $callExpr;\n")
                sb.append("    printf(\"RETURN U64 %\" PRIu64 \"\\n\", r);\n")
            }
            IrType.BOOL -> {
                sb.append("    bool r = $callExpr;\n")
                sb.append("    printf(\"RETURN BOOL %d\\n\", r ? 1 : 0);\n")
            }
            IrType.UNIT, IrType.VOID -> {
                sb.append("    $callExpr;\n")
                sb.append("    printf(\"RETURN UNIT\\n\");\n")
            }
            is IrType.StrView -> {
                sb.append("    kotl_str_view_t r = $callExpr;\n")
                sb.append("    printf(\"RETURN STR \");\n")
                sb.append("    kotl_print_hex_str(r);\n")
                sb.append("    printf(\"\\n\");\n")
            }
            is IrType.Nullable -> {
                val inner = retType.inner
                val optTag = when (inner) {
                    IrType.I32 -> "kotl_opt_i32_t"
                    IrType.I64 -> "kotl_opt_i64_t"
                    IrType.U32 -> "kotl_opt_u32_t"
                    IrType.U64 -> "kotl_opt_u64_t"
                    IrType.BOOL -> "kotl_opt_bool_t"
                    is IrType.StrView -> "kotl_opt_strview_t"
                    else -> error("Unsupported entry nullable return type $retType")
                }
                sb.append("    $optTag r_opt = $callExpr;\n")
                sb.append("    if (!r_opt.has_value) { printf(\"RETURN NULL\\n\"); } else {\n")
                emitReturnPrint(sb, inner, "r_opt.value")
                sb.append("    }\n")
            }
            is IrType.IntArray, is IrType.StructVal, is IrType.StructRef, is IrType.MutCell ->
                error("Entry function cannot directly print return type $retType")
        }
    }

    private fun decodeHexUtf8(hex: String): String {
        if (hex == "-" || hex.isEmpty()) return ""
        val bytes = ByteArray(hex.length / 2)
        for (i in bytes.indices) {
            bytes[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun formatCInt32(value: Int): String = when {
        value == Int.MIN_VALUE -> "INT32_MIN"
        value < 0 -> "(-INT32_C(${-value}))"
        else -> "INT32_C($value)"
    }

    private fun parseHarnessOutput(
        unit: EmittedC11Unit,
        stdout: String,
        exitCode: Int,
        stderr: String,
    ): ExecutionOutcome {
        val fileById = unit.fileIdByPath.entries.associate { (k, v) -> v to k }
        val events = mutableListOf<BoardEvent>()
        var stopped = false
        var faultOutcome: ExecutionOutcome.Faulted? = null
        var faultCode = -1
        var returned: ExecutionOutcome.Returned? = null

        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split(' ')
            when (parts[0]) {
                "EVENT" -> when (parts[1]) {
                    "GPIO_INIT" -> events += BoardEvent.GpioInit(parts[2].toInt(), parts[3] != "0")
                    "GPIO_SET" -> events += BoardEvent.GpioWrite(parts[2].toInt(), parts[3] != "0")
                    "GPIO_GET" -> events += BoardEvent.GpioRead(parts[2].toInt(), parts[3] != "0")
                    "ADC_READ" -> events += BoardEvent.AdcRead(parts[2].toInt(), parts[3].toInt())
                    "SLEEP_MS" -> events += BoardEvent.SleepMs(parts[2].toInt(), parts[3].toInt())
                    "TRACE" -> events += BoardEvent.Trace(parts[2].toInt(), parts[3].toInt())
                    "LOG" -> events += BoardEvent.LogOutput(decodeHexUtf8(parts.getOrElse(2) { "-" }))
                    "WDT_ENABLE" -> events += BoardEvent.WatchdogEnable(parts[2].toInt())
                    "WDT_FEED" -> events += BoardEvent.WatchdogFeed(parts[2].toInt())
                }
                "STOP" -> stopped = true
                "FAULT" -> {
                    val fparts = parts[1].split(':')
                    val fid = fparts[0].toInt()
                    val ln = fparts[1].toInt()
                    val code = fparts[2].toInt()
                    val cat = when (code) {
                        1 -> FaultCategory.DIV_BY_ZERO
                        2 -> FaultCategory.INDEX_OUT_OF_BOUNDS
                        4 -> FaultCategory.NULL_POINTER
                        5 -> FaultCategory.ILLEGAL_ARGUMENT
                        6 -> FaultCategory.NO_SUCH_ELEMENT
                        7 -> FaultCategory.WATCHDOG_TIMEOUT
                        else -> FaultCategory.UNREACHABLE
                    }
                    faultCode = code
                    faultOutcome = ExecutionOutcome.Faulted(cat, fileById[fid], ln, events.toList())
                }
                "RETURN" -> {
                    val value: Any? = when (parts[1]) {
                        "I32" -> parts[2].toInt()
                        "I64" -> parts[2].toLong()
                        "U32" -> parts[2].toUInt()
                        "U64" -> parts[2].toULong()
                        "BOOL" -> parts[2] != "0"
                        "UNIT" -> Unit
                        "NULL" -> null
                        "STR" -> decodeHexUtf8(parts.getOrElse(2) { "-" })
                        else -> error("Unknown return tag: ${parts[1]}")
                    }
                    returned = ExecutionOutcome.Returned(value, events.toList())
                }
            }
        }

        // M5: Verify exact expected exit code (100 + faultCode) for FAULT outcomes.
        if (faultOutcome != null && exitCode == 100 + faultCode) return faultOutcome
        if (stopped && exitCode == 0) return ExecutionOutcome.StoppedByLimit(events.toList())
        if (returned != null && exitCode == 0) return returned
        error("Desktop C executable crashed/aborted unexpectedly (exit=$exitCode; possible UBSan trap!):\nSTDOUT:\n$stdout\nSTDERR:\n$stderr")
    }
}
