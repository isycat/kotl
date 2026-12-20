package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicDeclarations
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit

data class DifferentialResult(
    val emittedUnit: EmittedC11Unit,
    val interpreterOutcome: ExecutionOutcome,
    val gccRun: DesktopRunResult?,
    val ubsanRun: DesktopRunResult?,
)

private class SimulationStopSignal : RuntimeException()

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
    ): DifferentialResult {
        // 1. Run in :interpreter with deterministic fake board bindings
        val interpOutcome = runInInterpreter(modules, entryCallExpr, inputs)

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
        } catch (t: Throwable) {
            val fault = classifyInterpreterFault(t)
                ?: throw AssertionError("Unexpected interpreter exception: ${t::class.qualifiedName}: ${t.message}", t)
            ExecutionOutcome.Faulted(fault, file = null, line = null, events = events.toList())
        }
    }

    fun createCheckEnvironment(
        intrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.ALL,
    ): ExecutionEnvironment = ExecutionEnvironment.trusted {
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
        val allowedNames = intrinsics.map { it.kotlinName }.toSet()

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
                            val samples = inputs.adcSamplesByChannel[ch].orEmpty()
                            val v = if (ch in 0..4 && samples.isNotEmpty()) {
                                val idx = adcCursors[ch].coerceAtMost(samples.lastIndex)
                                adcCursors[ch] = idx + 1
                                samples[idx]
                            } else {
                                0
                            }
                            eventsOut += BoardEvent.AdcRead(ch, v)
                            IntValue(v, interpreter.symbolTable())
                        },
                    )
                )
            }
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
        is UnitValue -> Unit
        else -> rv.toString()
    }

    private fun classifyInterpreterFault(t: Throwable): FaultCategory? {
        var cur: Throwable? = t
        while (cur != null) {
            if (cur is ArithmeticException) return FaultCategory.DIV_BY_ZERO
            if (cur is IndexOutOfBoundsException) return FaultCategory.INDEX_OUT_OF_BOUNDS
            val msg = cur.message.orEmpty().lowercase()
            if ("/ by zero" in msg || "division by zero" in msg || "divide by zero" in msg) {
                return FaultCategory.DIV_BY_ZERO
            }
            if ("out of bounds" in msg) {
                return FaultCategory.INDEX_OUT_OF_BOUNDS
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
