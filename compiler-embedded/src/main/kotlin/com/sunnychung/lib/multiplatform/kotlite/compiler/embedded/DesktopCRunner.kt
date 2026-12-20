package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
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
}

data class BoardInputScript(
    val initialGpioIn: Map<Int, Boolean> = emptyMap(),
    val adcSamplesByChannel: Map<Int, List<Int>> = emptyMap(),
    val maxSleeps: Int = 0, // 0 = unlimited
)

enum class FaultCategory {
    DIV_BY_ZERO,
    INDEX_OUT_OF_BOUNDS,
    UNREACHABLE,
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

    fun compileAndRun(
        unit: EmittedC11Unit,
        mode: DesktopCompilerMode,
        inputs: BoardInputScript = BoardInputScript(),
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        workDir: Path? = null,
    ): DesktopRunResult {
        val ownTemp = workDir == null
        require(Regex("^[A-Za-z0-9_-]+$").matches(unit.unitName)) {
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
        sb.append("static const int32_t g_max_sleeps = ${formatCInt32(inputs.maxSleeps)};\n\n")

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

        sb.append("void kotl_board_trace_event(int32_t tag, int32_t value) {\n")
        sb.append("    printf(\"EVENT TRACE %\" PRId32 \" %\" PRId32 \"\\n\", tag, value);\n")
        sb.append("}\n\n")

        sb.append("int main(void) {\n")
        sb.append("    kotl_init_globals();\n")
        when (unit.entryReturnType) {
            IrType.I32 -> {
                sb.append("    int32_t r = ${unit.entryCSymbol}();\n")
                sb.append("    printf(\"RETURN I32 %\" PRId32 \"\\n\", r);\n")
            }
            IrType.I64 -> {
                sb.append("    int64_t r = ${unit.entryCSymbol}();\n")
                sb.append("    printf(\"RETURN I64 %\" PRId64 \"\\n\", r);\n")
            }
            IrType.U32 -> {
                sb.append("    uint32_t r = ${unit.entryCSymbol}();\n")
                sb.append("    printf(\"RETURN U32 %\" PRIu32 \"\\n\", r);\n")
            }
            IrType.U64 -> {
                sb.append("    uint64_t r = ${unit.entryCSymbol}();\n")
                sb.append("    printf(\"RETURN U64 %\" PRIu64 \"\\n\", r);\n")
            }
            IrType.BOOL -> {
                sb.append("    bool r = ${unit.entryCSymbol}();\n")
                sb.append("    printf(\"RETURN BOOL %d\\n\", r ? 1 : 0);\n")
            }
            IrType.UNIT, IrType.VOID -> {
                sb.append("    ${unit.entryCSymbol}();\n")
                sb.append("    printf(\"RETURN UNIT\\n\");\n")
            }
            is IrType.IntArray -> error("Entry function cannot return IntArray")
        }
        sb.append("    fflush(stdout);\n")
        sb.append("    return 0;\n")
        sb.append("}\n")
        return sb.toString()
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
