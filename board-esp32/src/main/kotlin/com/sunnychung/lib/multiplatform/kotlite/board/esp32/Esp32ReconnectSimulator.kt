package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.board.pico.BoardTargetDefinition
import com.sunnychung.lib.multiplatform.kotlite.compiler.CompiledIrResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11EmitOptions
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11Emitter
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DesktopCompilerMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.EmittedC11Unit
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.FaultCategory
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlan
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.stdlib.array.IntArrayValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Deterministic ESP32-C3 simulation event recorded identically by `:interpreter`, Desktop GCC,
 * and Desktop Clang UBSan harnesses.
 */
sealed interface Esp32Event {
    data class NetPoll(val eventCode: Int) : Esp32Event
    data class WifiReconnect(val connected: Boolean) : Esp32Event
    data class NetEnqueued(val topicId: Int, val payloadValue: Int, val queueDepth: Int) : Esp32Event
    data class NetBackpressureReject(val topicId: Int, val payloadValue: Int, val queueDepth: Int) : Esp32Event
    data class NetQueueDrained(val drainedCount: Int) : Esp32Event
    data class GpioSet(val pin: Int, val high: Boolean) : Esp32Event
    data class SleepMs(val ms: Int, val ticksMs: Int) : Esp32Event
    data class WatchdogFeed(val ticksMs: Int) : Esp32Event
    data class Trace(val tag: Int, val value: Int) : Esp32Event
}

/**
 * Scripted ESP32-C3 network & backpressure load driver shared identically between `:interpreter`
 * and Desktop C11 (`GCC` + `Clang UBSan`).
 */
data class Esp32LoadScript(
    val queueCapacity: Int = 8,
    val drainEveryPolls: Int = 6,
    val events: List<Int> = emptyList(),
    val maxPolls: Int = 0, // 0 = run until entry function returns; >0 = stop cleanly at maxPolls
    val initialWifiConnected: Boolean = true,
) {
    init {
        require(queueCapacity >= 1) { "queueCapacity must be >= 1, got $queueCapacity" }
        require(drainEveryPolls >= 0) { "drainEveryPolls must be >= 0, got $drainEveryPolls" }
        require(maxPolls >= 0) { "maxPolls must be >= 0, got $maxPolls" }
    }
}

sealed interface Esp32ExecutionOutcome {
    val events: List<Esp32Event>

    data class Returned(
        val value: Any?,
        override val events: List<Esp32Event>,
    ) : Esp32ExecutionOutcome

    data class StoppedByLimit(
        override val events: List<Esp32Event>,
    ) : Esp32ExecutionOutcome

    data class Faulted(
        val category: FaultCategory,
        val file: String?,
        val line: Int?,
        override val events: List<Esp32Event>,
    ) : Esp32ExecutionOutcome
}

data class Esp32DesktopRunResult(
    val mode: DesktopCompilerMode,
    val outcome: Esp32ExecutionOutcome,
    val compilerCommand: List<String>,
    val exitCode: Int,
    val rawStdout: String,
    val rawStderr: String,
)

data class Esp32LoadMetrics(
    val reconnectCount: Int,
    val enqueuedCount: Int,
    val backpressureRejectCount: Int,
    val drainCount: Int,
    val maxObservedQueueDepth: Int,
    val watchdogFeedCount: Int,
    val traceEventCount: Int,
)

data class Esp32DifferentialResult(
    val compiledIr: CompiledIrResult,
    val emittedUnit: EmittedC11Unit,
    val storagePlan: StoragePlan,
    val interpreterOutcome: Esp32ExecutionOutcome,
    val gccRun: Esp32DesktopRunResult?,
    val ubsanRun: Esp32DesktopRunResult?,
    val metrics: Esp32LoadMetrics,
)

private class Esp32SimulationStopSignal : RuntimeException()

/**
 * Deterministic ESP32-C3 reconnect, callback, and bounded-queue backpressure simulator &
 * differential verification runner across:
 * 1. `:interpreter` (`KotlFrontendV1.createModuleInterpreter`)
 * 2. Desktop C11 (`GCC -std=c11 -Wall -Wextra -Werror`)
 * 3. Desktop C11 (`Clang UBSan`: `-fsanitize=undefined -fsanitize-trap=undefined` on Windows,
 *    `-fsanitize=undefined,address -fno-sanitize-recover=all` on Linux/macOS)
 *
 * Asserts bit-exact return value and ordered [Esp32Event] trace equality across all three runtimes,
 * and validates bounded callback & storage invariants via [StorageAnalyzer] + [StoragePlanValidator].
 */
object Esp32ReconnectSimulator {

    private val BIND_POS = SourcePosition("<esp32-bindings>", 1, 1)

    fun runAndVerify(
        modules: List<ModuleUnit>,
        script: Esp32LoadScript,
        entryFunctionName: String = "main",
        entryCallExpr: String = "$entryFunctionName()",
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        unitName: String = "kotl_esp32_app",
        profile: BoardTargetDefinition = Esp32C3BoardProfile.DEFINITION,
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
        maxFormattedStringBytes: Int = 256,
        libraryModules: List<LibraryModule> = defaultStdlibModules(),
    ): Esp32DifferentialResult {
        // 1. Run in :interpreter with deterministic ESP32-C3 network/backpressure/callback bindings
        val interpOutcome = runInInterpreter(modules, script, entryCallExpr, libraryModules)

        // 2. Compile to IR, verify StorageAnalyzer + StoragePlanValidator, and emit freestanding C11
        val checkEnv = DifferentialTester.createCheckEnvironment(profile.allowedIntrinsics)
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = !profile.noFloat,
                intrinsics = profile.allowedIntrinsics,
                entryFunctionName = entryFunctionName,
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
                sequenceLoweringMode = sequenceLoweringMode,
                maxFormattedStringBytes = maxFormattedStringBytes,
                maxStaticArrayLength = profile.maxStaticArrayLength,
            ),
        )
        val budgets = profile.toStorageBudgetConfig(profile.clangFlags)
        val storageRes = StorageAnalyzer.analyze(
            module = compiled.module,
            budgets = budgets,
            contracts = profile.storageContracts,
            compilerFlags = profile.clangFlags,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        )
        val plan = storageRes.requirePassed()
        StoragePlanValidator.validate(
            module = compiled.module,
            plan = plan,
            budgets = budgets,
            contracts = profile.storageContracts,
            compilerFlags = profile.clangFlags,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        ).requireValid()

        val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = unitName))

        // 3. Compile & run under Desktop GCC and Desktop Clang UBSan
        val gccRun = if (toolchains.hasDesktopGcc) {
            compileAndRunDesktop(emitted, DesktopCompilerMode.GCC, script, toolchains)
        } else null
        val ubsanRun = if (toolchains.hasDesktopUbsan) {
            compileAndRunDesktop(emitted, DesktopCompilerMode.CLANG_UBSAN, script, toolchains)
        } else null

        if (gccRun != null) {
            assertOutcomesMatch("GCC", interpOutcome, gccRun.outcome)
        }
        if (ubsanRun != null) {
            assertOutcomesMatch("CLANG_UBSAN", interpOutcome, ubsanRun.outcome)
        }

        val metrics = computeMetrics(interpOutcome.events)
        return Esp32DifferentialResult(
            compiledIr = compiled,
            emittedUnit = emitted,
            storagePlan = plan,
            interpreterOutcome = interpOutcome,
            gccRun = gccRun,
            ubsanRun = ubsanRun,
            metrics = metrics,
        )
    }

    fun runInInterpreter(
        modules: List<ModuleUnit>,
        script: Esp32LoadScript,
        entryCallExpr: String = "main()",
        libraryModules: List<LibraryModule> = defaultStdlibModules(),
    ): Esp32ExecutionOutcome {
        val events = mutableListOf<Esp32Event>()
        val env = createInterpreterEnvironment(script, events, libraryModules)
        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = entryCallExpr)
        return try {
            val rv = interp.eval()
            Esp32ExecutionOutcome.Returned(unwrapValue(rv), events.toList())
        } catch (_: Esp32SimulationStopSignal) {
            Esp32ExecutionOutcome.StoppedByLimit(events.toList())
        } catch (t: Throwable) {
            val fault = classifyInterpreterFault(t)
                ?: throw AssertionError("Unexpected ESP32 interpreter exception: ${t::class.qualifiedName}: ${t.message}", t)
            Esp32ExecutionOutcome.Faulted(fault, file = null, line = null, events = events.toList())
        }
    }

    private fun defaultStdlibModules(): List<LibraryModule> = listOf(AllStdLibModules { })

    private fun createInterpreterEnvironment(
        script: Esp32LoadScript,
        eventsOut: MutableList<Esp32Event>,
        libraryModules: List<LibraryModule>,
    ): ExecutionEnvironment {
        var wifiConnected = script.initialWifiConnected
        var queueDepth = 0
        var pollCount = 0
        var eventCursor = 0
        var ticksMs = 0
        val gpioVal = BooleanArray(Esp32C3BoardProfile.GPIO_PIN_COUNT)
        var registeredHandler: LambdaValue? = null

        return ExecutionEnvironment.trusted {
            for (mod in libraryModules) {
                install(mod)
            }

            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "wifiConnected",
                    returnType = "Boolean",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ ->
                        BooleanValue(wifiConnected, interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "wifiReconnect",
                    returnType = "Boolean",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ ->
                        wifiConnected = true
                        eventsOut += Esp32Event.WifiReconnect(true)
                        BooleanValue(true, interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "netTryEnqueue",
                    returnType = "Boolean",
                    parameterTypes = listOf(
                        CustomFunctionParameter("topicId", "Int"),
                        CustomFunctionParameter("payloadValue", "Int"),
                    ),
                    executable = { interpreter, _, args, _ ->
                        val topicId = (args[0] as IntValue).value
                        val payloadValue = (args[1] as IntValue).value
                        val ok = if (queueDepth < script.queueCapacity) {
                            queueDepth++
                            eventsOut += Esp32Event.NetEnqueued(topicId, payloadValue, queueDepth)
                            true
                        } else {
                            eventsOut += Esp32Event.NetBackpressureReject(topicId, payloadValue, queueDepth)
                            false
                        }
                        BooleanValue(ok, interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "netPollEvent",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ ->
                        if (script.maxPolls > 0 && pollCount >= script.maxPolls) {
                            throw Esp32SimulationStopSignal()
                        }
                        pollCount++
                        val ev = if (script.drainEveryPolls > 0 && (pollCount % script.drainEveryPolls) == 0 && queueDepth > 0) {
                            val drained = queueDepth
                            queueDepth = 0
                            eventsOut += Esp32Event.NetQueueDrained(drained)
                            Esp32NetEventCode.QUEUE_DRAINED
                        } else {
                            val nextEv = if (eventCursor < script.events.size) {
                                script.events[eventCursor++]
                            } else {
                                Esp32NetEventCode.NONE
                            }
                            when (nextEv) {
                                Esp32NetEventCode.DISCONNECTED -> wifiConnected = false
                                Esp32NetEventCode.CONNECTED -> wifiConnected = true
                                Esp32NetEventCode.QUEUE_DRAINED -> if (queueDepth > 0) {
                                    val drained = queueDepth
                                    queueDepth = 0
                                    eventsOut += Esp32Event.NetQueueDrained(drained)
                                }
                            }
                            nextEv
                        }
                        eventsOut += Esp32Event.NetPoll(ev)
                        IntValue(ev, interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "netQueueDepth",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ ->
                        IntValue(queueDepth, interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "gpioSet",
                    returnType = "Unit",
                    parameterTypes = listOf(
                        CustomFunctionParameter("pin", "Int"),
                        CustomFunctionParameter("high", "Boolean"),
                    ),
                    executable = { _, _, args, _ ->
                        val pin = (args[0] as IntValue).value
                        val high = (args[1] as BooleanValue).value
                        if (pin in gpioVal.indices) {
                            gpioVal[pin] = high
                        }
                        eventsOut += Esp32Event.GpioSet(pin, high)
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "sleepMs",
                    returnType = "Unit",
                    parameterTypes = listOf(CustomFunctionParameter("ms", "Int")),
                    executable = { _, _, args, _ ->
                        val ms = (args[0] as IntValue).value
                        if (ms > 0) {
                            ticksMs = (ticksMs.toUInt() + ms.toUInt()).toInt()
                        }
                        eventsOut += Esp32Event.SleepMs(ms, ticksMs)
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "ticksMs",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ ->
                        IntValue(ticksMs, interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "watchdogFeed",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        eventsOut += Esp32Event.WatchdogFeed(ticksMs)
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "traceEvent",
                    returnType = "Unit",
                    parameterTypes = listOf(
                        CustomFunctionParameter("tag", "Int"),
                        CustomFunctionParameter("value", "Int"),
                    ),
                    executable = { _, _, args, _ ->
                        val tag = (args[0] as IntValue).value
                        val value = (args[1] as IntValue).value
                        eventsOut += Esp32Event.Trace(tag, value)
                        UnitValue
                    },
                ),
            )
            // Bounded callback runtime helpers matching C11Emitter finite slots
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "registerHandler",
                    returnType = "Unit",
                    parameterTypes = listOf(CustomFunctionParameter("handler", "() -> Unit")),
                    executable = { _, _, args, _ ->
                        registeredHandler = args[0] as LambdaValue
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "dispatchHandler",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        registeredHandler?.execute(emptyArray())
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "clearHandler",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        registeredHandler = null
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = "Sequence<Int>",
                    functionName = "toIntArray",
                    returnType = "IntArray",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val seq = (receiver as DelegatedValue<Sequence<RuntimeValue>>).value
                        val list = seq.map { (it as IntValue).value }.toList()
                        IntArrayValue(list.toIntArray(), interpreter.symbolTable())
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = "List<Int>",
                    functionName = "toIntArray",
                    returnType = "IntArray",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val list = (receiver as DelegatedValue<List<RuntimeValue>>).value
                        val arr = IntArray(list.size) { idx -> (list[idx] as IntValue).value }
                        IntArrayValue(arr, interpreter.symbolTable())
                    },
                ),
            )
        }
    }

    fun compileAndRunDesktop(
        unit: EmittedC11Unit,
        mode: DesktopCompilerMode,
        script: Esp32LoadScript,
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        workDir: Path? = null,
    ): Esp32DesktopRunResult {
        val ownTemp = workDir == null
        val dir = workDir ?: Files.createTempDirectory("kotl-esp32-desktop-")
        try {
            val cPath = dir.resolve(unit.cFileName)
            val hPath = dir.resolve(unit.headerFileName)
            val harnessPath = dir.resolve("kotl_esp32_desktop_harness.c")
            Files.write(cPath, unit.cSource.toByteArray(StandardCharsets.UTF_8))
            Files.write(hPath, unit.headerSource.toByteArray(StandardCharsets.UTF_8))
            Files.write(harnessPath, generateDesktopHarnessC(unit, script).toByteArray(StandardCharsets.UTF_8))

            val exeName = if (toolchains.isWindows) {
                "kotl_esp32_${mode.name.lowercase()}.exe"
            } else {
                "kotl_esp32_${mode.name.lowercase()}"
            }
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
                    val res = ToolchainDiscovery.runProcess(
                        command = compileCmd,
                        workingDir = dir,
                        prependPathDirs = gcc.extraPathDirs,
                    )
                    if (res.exitCode != 0) {
                        error("ESP32 Desktop GCC compile failed (exit=${res.exitCode}):\nSTDOUT:\n${res.stdout}\nSTDERR:\n${res.stderr}")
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
                            error("ESP32 Clang UBSan compile failed (exit=${cRes.exitCode}):\nSTDOUT:\n${cRes.stdout}\nSTDERR:\n${cRes.stderr}")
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
                            error("ESP32 MinGW link after Clang UBSan failed (exit=${lRes.exitCode}):\nSTDOUT:\n${lRes.stdout}\nSTDERR:\n${lRes.stderr}")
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
                            error("ESP32 Clang UBSan+ASan compile failed (exit=${cRes.exitCode}):\nSTDOUT:\n${cRes.stdout}\nSTDERR:\n${cRes.stderr}")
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
            if (runRes.timedOut) {
                error("ESP32 desktop C executable timed out in mode $mode:\nSTDOUT:\n${runRes.stdout}\nSTDERR:\n${runRes.stderr}")
            }
            if (mode == DesktopCompilerMode.CLANG_UBSAN && runRes.stderr.isNotBlank()) {
                error("ESP32 Clang UBSan emitted stderr diagnostics (exit=${runRes.exitCode}):\nSTDERR:\n${runRes.stderr}\nSTDOUT:\n${runRes.stdout}")
            }
            val outcome = parseHarnessOutput(unit, runRes.stdout, runRes.exitCode, runRes.stderr)
            return Esp32DesktopRunResult(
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

    private fun generateDesktopHarnessC(unit: EmittedC11Unit, script: Esp32LoadScript): String {
        val sb = StringBuilder(4096)
        sb.append("#include <stdio.h>\n")
        sb.append("#include <stdlib.h>\n")
        sb.append("#include <stdint.h>\n")
        sb.append("#include <stdbool.h>\n")
        sb.append("#include <inttypes.h>\n")
        sb.append("#include \"${unit.headerFileName}\"\n\n")

        sb.append("bool kotl_esp32_wifi_connected(void);\n")
        sb.append("bool kotl_esp32_wifi_reconnect(void);\n")
        sb.append("bool kotl_esp32_net_try_enqueue(int32_t topic_id, int32_t payload_value);\n")
        sb.append("int32_t kotl_esp32_net_poll_event(void);\n")
        sb.append("int32_t kotl_esp32_net_queue_depth(void);\n")
        sb.append("void kotl_esp32_gpio_set(int32_t pin, bool high);\n")
        sb.append("void kotl_esp32_sleep_ms(int32_t ms);\n")
        sb.append("int32_t kotl_esp32_ticks_ms(void);\n")
        sb.append("void kotl_esp32_watchdog_feed(void);\n")
        sb.append("void kotl_esp32_trace_event(int32_t tag, int32_t value);\n\n")

        sb.append("static bool g_wifi_connected = ${if (script.initialWifiConnected) "true" else "false"};\n")
        sb.append("static const int32_t g_queue_cap = ${formatCInt32(script.queueCapacity)};\n")
        sb.append("static const int32_t g_drain_every = ${formatCInt32(script.drainEveryPolls)};\n")
        sb.append("static const int32_t g_max_polls = ${formatCInt32(script.maxPolls)};\n")
        sb.append("static int32_t g_queue_depth = INT32_C(0);\n")
        sb.append("static int32_t g_ring_tail = INT32_C(0);\n")
        sb.append("static volatile int32_t g_ring_topic[${script.queueCapacity}];\n")
        sb.append("static volatile int32_t g_ring_payload[${script.queueCapacity}];\n")
        sb.append("static int32_t g_poll_count = INT32_C(0);\n")
        sb.append("static int32_t g_event_cursor = INT32_C(0);\n")
        sb.append("static int32_t g_ticks_ms = INT32_C(0);\n")
        sb.append("static volatile bool g_gpio_val[${Esp32C3BoardProfile.GPIO_PIN_COUNT}] = { false };\n")

        if (script.events.isNotEmpty()) {
            sb.append("static const int32_t g_events[${script.events.size}] = { ")
            sb.append(script.events.joinToString(", ") { formatCInt32(it) })
            sb.append(" };\n")
            sb.append("static const int32_t g_event_count = ${formatCInt32(script.events.size)};\n\n")
        } else {
            sb.append("static const int32_t g_events[1] = { INT32_C(0) };\n")
            sb.append("static const int32_t g_event_count = INT32_C(0);\n\n")
        }

        sb.append("_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {\n")
        sb.append("    printf(\"FAULT %\" PRIu32 \":%\" PRIu32 \":%\" PRIu32 \"\\n\", file_id, line, code);\n")
        sb.append("    fflush(stdout);\n")
        sb.append("    exit(100 + (int)code);\n")
        sb.append("}\n\n")

        sb.append("bool kotl_esp32_wifi_connected(void) {\n")
        sb.append("    return g_wifi_connected;\n")
        sb.append("}\n\n")

        sb.append("bool kotl_esp32_wifi_reconnect(void) {\n")
        sb.append("    g_wifi_connected = true;\n")
        sb.append("    printf(\"EVENT WIFI_RECONNECT 1\\n\");\n")
        sb.append("    return true;\n")
        sb.append("}\n\n")

        sb.append("bool kotl_esp32_net_try_enqueue(int32_t topic_id, int32_t payload_value) {\n")
        sb.append("    if (g_queue_depth < g_queue_cap) {\n")
        sb.append("        g_ring_topic[g_ring_tail] = topic_id;\n")
        sb.append("        g_ring_payload[g_ring_tail] = payload_value;\n")
        sb.append("        g_ring_tail += INT32_C(1);\n")
        sb.append("        if (g_ring_tail >= g_queue_cap) { g_ring_tail = INT32_C(0); }\n")
        sb.append("        g_queue_depth += INT32_C(1);\n")
        sb.append("        printf(\"EVENT NET_ENQ %\" PRId32 \" %\" PRId32 \" %\" PRId32 \"\\n\", topic_id, payload_value, g_queue_depth);\n")
        sb.append("        return true;\n")
        sb.append("    }\n")
        sb.append("    printf(\"EVENT NET_BP_REJECT %\" PRId32 \" %\" PRId32 \" %\" PRId32 \"\\n\", topic_id, payload_value, g_queue_depth);\n")
        sb.append("    return false;\n")
        sb.append("}\n\n")

        sb.append("int32_t kotl_esp32_net_poll_event(void) {\n")
        sb.append("    if (g_max_polls > 0 && g_poll_count >= g_max_polls) {\n")
        sb.append("        printf(\"STOP\\n\");\n")
        sb.append("        fflush(stdout);\n")
        sb.append("        exit(0);\n")
        sb.append("    }\n")
        sb.append("    g_poll_count += INT32_C(1);\n")
        sb.append("    int32_t ev = INT32_C(0);\n")
        sb.append("    if (g_drain_every > 0 && (g_poll_count % g_drain_every) == 0 && g_queue_depth > 0) {\n")
        sb.append("        int32_t drained = g_queue_depth;\n")
        sb.append("        g_queue_depth = INT32_C(0);\n")
        sb.append("        printf(\"EVENT NET_DRAIN %\" PRId32 \"\\n\", drained);\n")
        sb.append("        ev = INT32_C(4);\n")
        sb.append("    } else {\n")
        sb.append("        if (g_event_cursor < g_event_count) {\n")
        sb.append("            ev = g_events[g_event_cursor];\n")
        sb.append("            g_event_cursor += INT32_C(1);\n")
        sb.append("        } else {\n")
        sb.append("            ev = INT32_C(0);\n")
        sb.append("        }\n")
        sb.append("        if (ev == INT32_C(2)) {\n")
        sb.append("            g_wifi_connected = false;\n")
        sb.append("        } else if (ev == INT32_C(1)) {\n")
        sb.append("            g_wifi_connected = true;\n")
        sb.append("        } else if (ev == INT32_C(4) && g_queue_depth > 0) {\n")
        sb.append("            int32_t drained = g_queue_depth;\n")
        sb.append("            g_queue_depth = INT32_C(0);\n")
        sb.append("            printf(\"EVENT NET_DRAIN %\" PRId32 \"\\n\", drained);\n")
        sb.append("        }\n")
        sb.append("    }\n")
        sb.append("    printf(\"EVENT NET_POLL %\" PRId32 \"\\n\", ev);\n")
        sb.append("    return ev;\n")
        sb.append("}\n\n")

        sb.append("int32_t kotl_esp32_net_queue_depth(void) {\n")
        sb.append("    return g_queue_depth;\n")
        sb.append("}\n\n")

        sb.append("void kotl_esp32_gpio_set(int32_t pin, bool high) {\n")
        sb.append("    if (pin >= 0 && pin < ${Esp32C3BoardProfile.GPIO_PIN_COUNT}) { g_gpio_val[pin] = high; }\n")
        sb.append("    printf(\"EVENT GPIO_SET %\" PRId32 \" %d\\n\", pin, high ? 1 : 0);\n")
        sb.append("}\n\n")

        sb.append("void kotl_esp32_sleep_ms(int32_t ms) {\n")
        sb.append("    if (ms > 0) { g_ticks_ms = (int32_t)((uint32_t)g_ticks_ms + (uint32_t)ms); }\n")
        sb.append("    printf(\"EVENT SLEEP_MS %\" PRId32 \" %\" PRId32 \"\\n\", ms, g_ticks_ms);\n")
        sb.append("}\n\n")

        sb.append("int32_t kotl_esp32_ticks_ms(void) {\n")
        sb.append("    return g_ticks_ms;\n")
        sb.append("}\n\n")

        sb.append("void kotl_esp32_watchdog_feed(void) {\n")
        sb.append("    printf(\"EVENT WDT_FEED %\" PRId32 \"\\n\", g_ticks_ms);\n")
        sb.append("}\n\n")

        sb.append("void kotl_esp32_trace_event(int32_t tag, int32_t value) {\n")
        sb.append("    printf(\"EVENT TRACE %\" PRId32 \" %\" PRId32 \"\\n\", tag, value);\n")
        sb.append("}\n\n")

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
            else -> error("Unsupported ESP32 desktop entry return type: $retType")
        }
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
    ): Esp32ExecutionOutcome {
        val fileById = unit.fileIdByPath.entries.associate { (k, v) -> v to k }
        val events = mutableListOf<Esp32Event>()
        var stopped = false
        var faultOutcome: Esp32ExecutionOutcome.Faulted? = null
        var faultCode = -1
        var returned: Esp32ExecutionOutcome.Returned? = null

        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split(' ')
            when (parts[0]) {
                "EVENT" -> when (parts[1]) {
                    "NET_POLL" -> events += Esp32Event.NetPoll(parts[2].toInt())
                    "WIFI_RECONNECT" -> events += Esp32Event.WifiReconnect(parts[2] != "0")
                    "NET_ENQ" -> events += Esp32Event.NetEnqueued(parts[2].toInt(), parts[3].toInt(), parts[4].toInt())
                    "NET_BP_REJECT" -> events += Esp32Event.NetBackpressureReject(parts[2].toInt(), parts[3].toInt(), parts[4].toInt())
                    "NET_DRAIN" -> events += Esp32Event.NetQueueDrained(parts[2].toInt())
                    "GPIO_SET" -> events += Esp32Event.GpioSet(parts[2].toInt(), parts[3] != "0")
                    "SLEEP_MS" -> events += Esp32Event.SleepMs(parts[2].toInt(), parts[3].toInt())
                    "WDT_FEED" -> events += Esp32Event.WatchdogFeed(parts[2].toInt())
                    "TRACE" -> events += Esp32Event.Trace(parts[2].toInt(), parts[3].toInt())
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
                    faultOutcome = Esp32ExecutionOutcome.Faulted(cat, fileById[fid], ln, events.toList())
                }
                "RETURN" -> {
                    val value: Any? = when (parts[1]) {
                        "I32" -> parts[2].toInt()
                        "I64" -> parts[2].toLong()
                        "U32" -> parts[2].toUInt()
                        "U64" -> parts[2].toULong()
                        "BOOL" -> parts[2] != "0"
                        "UNIT" -> Unit
                        else -> error("Unknown ESP32 return tag: ${parts[1]}")
                    }
                    returned = Esp32ExecutionOutcome.Returned(value, events.toList())
                }
            }
        }

        if (faultOutcome != null && exitCode == 100 + faultCode) return faultOutcome
        if (stopped && exitCode == 0) return Esp32ExecutionOutcome.StoppedByLimit(events.toList())
        if (returned != null && exitCode == 0) return returned
        error("ESP32 desktop C executable crashed/aborted unexpectedly (exit=$exitCode; possible UBSan trap!):\nSTDOUT:\n$stdout\nSTDERR:\n$stderr")
    }

    private fun computeMetrics(events: List<Esp32Event>): Esp32LoadMetrics {
        var reconnects = 0
        var enqueued = 0
        var bpRejects = 0
        var drains = 0
        var maxDepth = 0
        var wdtFeeds = 0
        var traces = 0
        for (ev in events) {
            when (ev) {
                is Esp32Event.WifiReconnect -> reconnects++
                is Esp32Event.NetEnqueued -> {
                    enqueued++
                    if (ev.queueDepth > maxDepth) maxDepth = ev.queueDepth
                }
                is Esp32Event.NetBackpressureReject -> {
                    bpRejects++
                    if (ev.queueDepth > maxDepth) maxDepth = ev.queueDepth
                }
                is Esp32Event.NetQueueDrained -> drains++
                is Esp32Event.WatchdogFeed -> wdtFeeds++
                is Esp32Event.Trace -> traces++
                is Esp32Event.NetPoll, is Esp32Event.GpioSet, is Esp32Event.SleepMs -> Unit
            }
        }
        return Esp32LoadMetrics(
            reconnectCount = reconnects,
            enqueuedCount = enqueued,
            backpressureRejectCount = bpRejects,
            drainCount = drains,
            maxObservedQueueDepth = maxDepth,
            watchdogFeedCount = wdtFeeds,
            traceEventCount = traces,
        )
    }

    private fun unwrapValue(rv: RuntimeValue): Any? = when (rv) {
        is IntValue -> rv.value
        is LongValue -> rv.value
        is UIntValue -> rv.value
        is ULongValue -> rv.value
        is BooleanValue -> rv.value
        is StringValue -> rv.value
        is NullValue -> null
        is UnitValue -> Unit
        else -> rv.toString()
    }

    private fun classifyInterpreterFault(t: Throwable): FaultCategory? {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is ArithmeticException) return FaultCategory.DIV_BY_ZERO
            if (cur is IndexOutOfBoundsException) return FaultCategory.INDEX_OUT_OF_BOUNDS
            if (cur is NullPointerException) return FaultCategory.NULL_POINTER
            if (cur is IllegalArgumentException) return FaultCategory.ILLEGAL_ARGUMENT
            if (cur is NoSuchElementException) return FaultCategory.NO_SUCH_ELEMENT
            val clsName = cur::class.simpleName.orEmpty()
            if ("NullPointer" in clsName) return FaultCategory.NULL_POINTER
            val msg = cur.message.orEmpty().lowercase()
            if ("/ by zero" in msg || "division by zero" in msg || "divide by zero" in msg) {
                return FaultCategory.DIV_BY_ZERO
            }
            if ("out of bounds" in msg) return FaultCategory.INDEX_OUT_OF_BOUNDS
            if ("is null" in msg || "null pointer" in msg || "nullpointer" in msg) return FaultCategory.NULL_POINTER
            if ("must be non-negative" in msg || "must be positive" in msg || "requested element count" in msg || "less than zero" in msg) {
                return FaultCategory.ILLEGAL_ARGUMENT
            }
            if ("sequence is empty" in msg || "list is empty" in msg || "no element" in msg || "collection contains no element" in msg) {
                return FaultCategory.NO_SUCH_ELEMENT
            }
            cur = cur.cause
        }
        return null
    }

    private fun assertOutcomesMatch(label: String, expected: Esp32ExecutionOutcome, actual: Esp32ExecutionOutcome) {
        when {
            expected is Esp32ExecutionOutcome.Returned && actual is Esp32ExecutionOutcome.Returned -> {
                if (expected.value != actual.value || expected.events != actual.events) {
                    throw AssertionError(
                        "$label diverged from ESP32 interpreter!\n" +
                            "  expected: value=${expected.value}, eventCount=${expected.events.size}\n" +
                            "  actual:   value=${actual.value}, eventCount=${actual.events.size}",
                    )
                }
            }
            expected is Esp32ExecutionOutcome.StoppedByLimit && actual is Esp32ExecutionOutcome.StoppedByLimit -> {
                if (expected.events != actual.events) {
                    throw AssertionError(
                        "$label event trace diverged on stop limit! expected=${expected.events.size}, actual=${actual.events.size}",
                    )
                }
            }
            expected is Esp32ExecutionOutcome.Faulted && actual is Esp32ExecutionOutcome.Faulted -> {
                if (expected.category != actual.category || expected.events != actual.events) {
                    throw AssertionError(
                        "$label fault diverged from ESP32 interpreter! expected=${expected.category}, actual=${actual.category}",
                    )
                }
            }
            else -> throw AssertionError("$label outcome kind diverged!\n  expected: $expected\n  actual:   $actual")
        }
    }
}
