package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicDeclarations
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.stdlib.array.IntArrayValue
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit

data class DifferentialResult(
    val emittedUnit: EmittedC11Unit,
    val interpreterOutcome: ExecutionOutcome,
    val gccRun: DesktopRunResult?,
    val ubsanRun: DesktopRunResult?,
)

private class SimulationStopSignal : RuntimeException()
private class WatchdogTimeoutSignal : RuntimeException()

/**
 * Compiles and executes the EXACT SAME Kotl program across:
 * 1. `:interpreter` (via `KotlFrontendV1.createModuleInterpreter` with deterministic board bindings)
 * 2. `:compiler` -> `:compiler-embedded` C11 -> GCC executable
 * 3. `:compiler` -> `:compiler-embedded` C11 -> Clang UBSan executable
 *
 * Asserts exact equivalence of return values, ordered board/trace event logs, and terminal fault categories.
 */
object DifferentialTester {

    private val BIND_POS = SourcePosition("<board-bindings>", 1, 1)

    fun runAndVerify(
        modules: List<ModuleUnit>,
        entryFunctionName: String = "main",
        entryCallExpr: String = "$entryFunctionName()",
        inputs: BoardInputScript = BoardInputScript(),
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        unitName: String = "kotl_diff_app",
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
        profile: LoweringProfile = LoweringProfile.PHASE7_IDIOMATIC,
        maxFormattedStringBytes: Int = 256,
    ): DifferentialResult {
        // 1. Run in :interpreter with deterministic fake board bindings
        val interpOutcome = runInInterpreter(modules, entryCallExpr, inputs, intrinsics)

        // 2. Check & export CheckedProgramGraphV1 via KotlFrontendV1, lower, prune, verify, emit C11
        val checkEnv = createCheckEnvironment(intrinsics)
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = false,
                intrinsics = intrinsics,
                entryFunctionName = entryFunctionName,
                pruneUnreachableBeforeLowering = true,
                profile = profile,
                sequenceLoweringMode = sequenceLoweringMode,
                maxFormattedStringBytes = maxFormattedStringBytes,
            ),
        )
        val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = unitName))

        // 3. Compile & run via GCC and Clang UBSan
        val gccRun = if (toolchains.hasDesktopGcc) {
            DesktopCRunner.compileAndRun(emitted, DesktopCompilerMode.GCC, inputs, toolchains)
        } else null
        val ubsanRun = if (toolchains.hasDesktopUbsan) {
            DesktopCRunner.compileAndRun(emitted, DesktopCompilerMode.CLANG_UBSAN, inputs, toolchains)
        } else null

        if (gccRun != null) {
            assertOutcomesMatch("GCC", interpOutcome, gccRun.outcome)
        }
        if (ubsanRun != null) {
            assertOutcomesMatch("CLANG_UBSAN", interpOutcome, ubsanRun.outcome)
        }

        return DifferentialResult(
            emittedUnit = emitted,
            interpreterOutcome = interpOutcome,
            gccRun = gccRun,
            ubsanRun = ubsanRun,
        )
    }

    fun runInInterpreter(
        modules: List<ModuleUnit>,
        entryCallExpr: String = "main()",
        inputs: BoardInputScript = BoardInputScript(),
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    ): ExecutionOutcome {
        val events = mutableListOf<BoardEvent>()
        val env = createEnvironmentWithBoardBindings(inputs, events, intrinsics)
        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = entryCallExpr)
        return try {
            val rv = interp.eval()
            ExecutionOutcome.Returned(unwrapValue(rv), events.toList())
        } catch (_: SimulationStopSignal) {
            ExecutionOutcome.StoppedByLimit(events.toList())
        } catch (_: WatchdogTimeoutSignal) {
            ExecutionOutcome.Faulted(FaultCategory.WATCHDOG_TIMEOUT, file = null, line = null, events = events.toList())
        } catch (t: Throwable) {
            val fault = classifyInterpreterFault(t)
                ?: throw AssertionError("Unexpected interpreter exception: ${t::class.qualifiedName}: ${t.message}", t)
            ExecutionOutcome.Faulted(fault, file = null, line = null, events = events.toList())
        }
    }

    fun createCheckEnvironment(
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
        memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
    ): ExecutionEnvironment = ExecutionEnvironment.trusted(
        policy = SandboxPolicy.trusted().narrow {
            memory {
                requireExplicitReclaim = memoryExplicitness.requireExplicitReclaim
                requireExplicitBorrow = memoryExplicitness.requireExplicitBorrow
                requireExplicitSurrender = memoryExplicitness.requireExplicitSurrender
                applyToDependencies = memoryExplicitness.applyToDependencies
            }
        },
    ) {
        install(AllStdLibModules { })
        IntrinsicDeclarations.registerForChecking(this, intrinsics)
    }

    fun createEnvironmentWithBoardBindings(
        inputs: BoardInputScript,
        eventsOut: MutableList<BoardEvent>,
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    ): ExecutionEnvironment {
        val gpioVal = BooleanArray(30) { pin -> inputs.initialGpioIn[pin] == true }
        val adcCursors = IntArray(5)
        var ticksMs = 0
        var sleepCount = 0
        var ledWriteCount = 0
        var wdtEnabled = inputs.watchdogInitialTimeoutMs > 0
        var wdtTimeoutMs = inputs.watchdogInitialTimeoutMs.coerceAtLeast(0)
        var wdtLastFeedMs = 0
        var registeredHandler: LambdaValue? = null
        val allowedNames = intrinsics.map { it.kotlinName }.toSet()

        fun readAdcChannel(ch: Int): Int {
            val samples = inputs.adcSamplesByChannel[ch].orEmpty()
            val v = if (ch in 0..4 && samples.isNotEmpty()) {
                val idx = adcCursors[ch].coerceAtMost(samples.lastIndex)
                adcCursors[ch] = idx + 1
                samples[idx]
            } else {
                0
            }
            eventsOut += BoardEvent.AdcRead(ch, v)
            return v
        }

        return ExecutionEnvironment.trusted {
            install(AllStdLibModules { })

            if ("gpioInit" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "gpioInit",
                        returnType = "Unit",
                        parameterTypes = listOf(
                            CustomFunctionParameter("pin", "Int"),
                            CustomFunctionParameter("output", "Boolean"),
                        ),
                        executable = { _, _, args, _ ->
                            val pin = (args[0] as IntValue).value
                            val output = (args[1] as BooleanValue).value
                            eventsOut += BoardEvent.GpioInit(pin, output)
                            UnitValue
                        },
                    )
                )
            }
            if ("gpioSet" in allowedNames) {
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
                            if (pin in 0..29) gpioVal[pin] = high
                            eventsOut += BoardEvent.GpioWrite(pin, high)
                            UnitValue
                        },
                    )
                )
            }
            if ("gpioGet" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "gpioGet",
                        returnType = "Boolean",
                        parameterTypes = listOf(CustomFunctionParameter("pin", "Int")),
                        executable = { interpreter, _, args, _ ->
                            val pin = (args[0] as IntValue).value
                            val v = if (pin in 0..29) gpioVal[pin] else false
                            eventsOut += BoardEvent.GpioRead(pin, v)
                            BooleanValue(v, interpreter.symbolTable())
                        },
                    )
                )
            }
            if ("adcRead" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "adcRead",
                        returnType = "Int",
                        parameterTypes = listOf(CustomFunctionParameter("channel", "Int")),
                        executable = { interpreter, _, args, _ ->
                            val ch = (args[0] as IntValue).value
                            IntValue(readAdcChannel(ch), interpreter.symbolTable())
                        },
                    )
                )
            }
            if ("readAdc" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "readAdc",
                        returnType = "Int",
                        parameterTypes = emptyList(),
                        executable = { interpreter, _, _, _ ->
                            IntValue(readAdcChannel(0), interpreter.symbolTable())
                        },
                    )
                )
            }
            if ("writeLed" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "writeLed",
                        returnType = "Unit",
                        parameterTypes = listOf(CustomFunctionParameter("on", "Boolean")),
                        executable = { _, _, args, _ ->
                            val on = (args[0] as BooleanValue).value
                            gpioVal[25] = on
                            eventsOut += BoardEvent.GpioWrite(25, on)
                            ledWriteCount++
                            if (inputs.maxLedWrites > 0 && ledWriteCount >= inputs.maxLedWrites) {
                                throw SimulationStopSignal()
                            }
                            UnitValue
                        },
                    )
                )
            }
            if ("writeLog" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "writeLog",
                        returnType = "Unit",
                        parameterTypes = listOf(CustomFunctionParameter("msg", "String")),
                        executable = { _, _, args, _ ->
                            val msg = (args[0] as StringValue).value
                            eventsOut += BoardEvent.LogOutput(msg)
                            UnitValue
                        },
                    )
                )
            }
            if ("dmaSendString" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "dmaSendString",
                        returnType = "Unit",
                        parameterTypes = listOf(CustomFunctionParameter("msg", "String")),
                        executable = { _, _, args, _ ->
                            val msg = (args[0] as StringValue).value
                            eventsOut += BoardEvent.LogOutput(msg)
                            UnitValue
                        },
                    )
                )
            }
            // Phase 7 Tier 3 bounded callback runtime helpers + Sequence/List toIntArray bridges
            registerFunction(
                CustomFunctionDefinition(
                    position = BIND_POS,
                    receiverType = null,
                    functionName = "registerHandler",
                    returnType = "Unit",
                    parameterTypes = listOf(CustomFunctionParameter("action", "() -> Unit")),
                    executable = { _, _, args, _ ->
                        registeredHandler = args[0] as LambdaValue
                        UnitValue
                    },
                )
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
                )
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
                )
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
                )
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
                )
            )
            if ("sleepMs" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "sleepMs",
                        returnType = "Unit",
                        parameterTypes = listOf(CustomFunctionParameter("ms", "Int")),
                        executable = { _, _, args, _ ->
                            val ms = (args[0] as IntValue).value
                            if (ms > 0) ticksMs += ms
                            eventsOut += BoardEvent.SleepMs(ms, ticksMs)
                            if (wdtEnabled && (ticksMs.toUInt() - wdtLastFeedMs.toUInt()) >= wdtTimeoutMs.toUInt()) {
                                throw WatchdogTimeoutSignal()
                            }
                            sleepCount++
                            if (inputs.maxSleeps > 0 && sleepCount >= inputs.maxSleeps) {
                                throw SimulationStopSignal()
                            }
                            UnitValue
                        },
                    )
                )
            }
            if ("ticksMs" in allowedNames) {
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
                    )
                )
            }
            if ("watchdogEnable" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "watchdogEnable",
                        returnType = "Unit",
                        parameterTypes = listOf(CustomFunctionParameter("timeoutMs", "Int")),
                        executable = { _, _, args, _ ->
                            val timeoutMs = (args[0] as IntValue).value
                            if (timeoutMs <= 0 || timeoutMs > StandardBoardIntrinsics.WATCHDOG_MAX_TIMEOUT_MS) {
                                throw IllegalArgumentException(
                                    "watchdog timeout must be in 1..${StandardBoardIntrinsics.WATCHDOG_MAX_TIMEOUT_MS} ms"
                                )
                            }
                            wdtEnabled = true
                            wdtTimeoutMs = timeoutMs
                            wdtLastFeedMs = ticksMs
                            eventsOut += BoardEvent.WatchdogEnable(timeoutMs)
                            UnitValue
                        },
                    )
                )
            }
            if ("watchdogFeed" in allowedNames) {
                registerFunction(
                    CustomFunctionDefinition(
                        position = BIND_POS,
                        receiverType = null,
                        functionName = "watchdogFeed",
                        returnType = "Unit",
                        parameterTypes = emptyList(),
                        executable = { _, _, _, _ ->
                            wdtLastFeedMs = ticksMs
                            eventsOut += BoardEvent.WatchdogFeed(ticksMs)
                            UnitValue
                        },
                    )
                )
            }
            if ("traceEvent" in allowedNames) {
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
                            eventsOut += BoardEvent.Trace(tag, value)
                            UnitValue
                        },
                    )
                )
            }
        }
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
            if ("out of bounds" in msg) {
                return FaultCategory.INDEX_OUT_OF_BOUNDS
            }
            if ("is null" in msg || "null pointer" in msg || "nullpointer" in msg) {
                return FaultCategory.NULL_POINTER
            }
            if ("must be non-negative" in msg || "must be positive" in msg || "watchdog timeout must be in" in msg || "requested element count" in msg || "less than zero" in msg || "random range is empty" in msg) {
                return FaultCategory.ILLEGAL_ARGUMENT
            }
            if ("sequence is empty" in msg || "list is empty" in msg || "no element" in msg || "collection contains no element" in msg) {
                return FaultCategory.NO_SUCH_ELEMENT
            }
            cur = cur.cause
        }
        return null
    }

    private fun assertOutcomesMatch(label: String, expected: ExecutionOutcome, actual: ExecutionOutcome) {
        when {
            expected is ExecutionOutcome.Returned && actual is ExecutionOutcome.Returned -> {
                if (expected.value != actual.value || expected.events != actual.events) {
                    throw AssertionError(
                        "$label diverged from interpreter!\n" +
                            "  expected: value=${expected.value}, events=${expected.events}\n" +
                            "  actual:   value=${actual.value}, events=${actual.events}"
                    )
                }
            }
            expected is ExecutionOutcome.StoppedByLimit && actual is ExecutionOutcome.StoppedByLimit -> {
                if (expected.events != actual.events) {
                    throw AssertionError(
                        "$label event trace diverged on stop limit!\n" +
                            "  expected: ${expected.events}\n" +
                            "  actual:   ${actual.events}"
                    )
                }
            }
            expected is ExecutionOutcome.Faulted && actual is ExecutionOutcome.Faulted -> {
                if (expected.category != actual.category || expected.events != actual.events) {
                    throw AssertionError(
                        "$label fault diverged from interpreter!\n" +
                            "  expected: ${expected.category}, events=${expected.events}\n" +
                            "  actual:   ${actual.category} (${actual.file}:${actual.line}), events=${actual.events}"
                    )
                }
            }
            else -> {
                throw AssertionError("$label outcome kind diverged!\n  expected: $expected\n  actual:   $actual")
            }
        }
    }
}
