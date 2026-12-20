package corpus

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Executes a [BehaviorFixture] against the Kotl interpreter and asserts all expected outcomes. */
object BehaviorFixtureRunner {

    private class PreparedProgram(
        val parser: Parser,
        val ast: ScriptNode,
        val analyzer: SemanticAnalyzer,
        val env: ExecutionEnvironment,
    )

    fun run(fixture: BehaviorFixture) {
        require(fixture.runs.isNotEmpty()) { "${fixture.id}: fixture must declare at least one run" }

        val events = mutableListOf<String>()
        val baseEnv = buildEnvironment(fixture, events)
        val useForProgram = fixture.runs.any { it.programGlobals.isNotEmpty() || it.switchSource != null }

        var primaryPrepared: PreparedProgram? = null
        var reusableInterpreter: Interpreter? = null

        fixture.runs.forEachIndexed { index, run ->
            events.clear()
            val ctx = "${fixture.id}[${run.label}#$index]"
            val activeSource = run.switchSource ?: fixture.source

            // Front-end failures (Parse / Semantic) are checked per-run so multi-run fixtures are never silently truncated.
            if (run.expected is ExpectedOutcome.Failure &&
                (run.expected.kind == FailureKind.Parse || run.expected.kind == FailureKind.Semantic)
            ) {
                assertFrontEndFailure(ctx, fixture.filename, activeSource, run, baseEnv, useForProgram, events)
                return@forEachIndexed
            }

            val needsFreshAnalysis = run.switchSource != null ||
                primaryPrepared == null ||
                (run.programGlobals.isNotEmpty() && !(run.useReset && index > 0))

            val prepared: PreparedProgram = if (!needsFreshAnalysis) {
                primaryPrepared
            } else {
                val envForAnalysis = if (useForProgram) baseEnv.forProgram(run.programGlobals) else baseEnv
                val parser = Parser(Lexer(fixture.filename, activeSource))
                val ast = parser.script()
                val analyzer = SemanticAnalyzer(ast, envForAnalysis)
                analyzer.analyze()
                PreparedProgram(parser, ast, analyzer, envForAnalysis).also {
                    if (run.switchSource == null && primaryPrepared == null) {
                        primaryPrepared = it
                    }
                }
            }

            val existing = reusableInterpreter
            val interpreter = if (run.useReset && existing != null) {
                if (prepared.env !== existing.executionEnvironment) {
                    existing.reset(prepared.ast, prepared.env, run.literalOverrides)
                } else {
                    existing.reset(run.literalOverrides)
                }
                existing
            } else {
                Interpreter(prepared.ast, prepared.env, run.literalOverrides).also {
                    reusableInterpreter = it
                }
            }

            when (val expected = run.expected) {
                is ExpectedOutcome.Success -> {
                    expected.literalPositions?.let {
                        assertEquals(it, prepared.parser.literalPositions, "$ctx: literalPositions mismatch")
                    }
                    expected.literalsRead?.let {
                        assertEquals(it, prepared.analyzer.literalsRead, "$ctx: literalsRead mismatch")
                    }
                    val result = interpreter.eval()
                    assertSuccess(ctx, result, interpreter, events, expected)

                    // Cold-parse equivalence check: directly compare values, properties, and events against fresh parse+analyze+eval.
                    if (run.coldEquivalentSource != null) {
                        val coldEvents = mutableListOf<String>()
                        val coldBaseEnv = buildEnvironment(fixture, coldEvents)
                        val coldEnv = if (useForProgram) coldBaseEnv.forProgram(run.programGlobals) else coldBaseEnv
                        val coldParser = Parser(Lexer(fixture.filename, run.coldEquivalentSource))
                        val coldAst = coldParser.script()
                        val coldAnalyzer = SemanticAnalyzer(coldAst, coldEnv)
                        coldAnalyzer.analyze()
                        val coldInterpreter = Interpreter(coldAst, coldEnv)
                        val coldResult = coldInterpreter.eval()

                        assertSuccess("$ctx(cold-equivalence)", coldResult, coldInterpreter, coldEvents, expected)
                        assertEquals(result, coldResult, "$ctx(cold-equivalence): script result diverged from cold eval")
                        assertEquals(events, coldEvents, "$ctx(cold-equivalence): observable events diverged from cold eval")
                        expected.literalPositions?.let {
                            assertEquals(it, coldParser.literalPositions, "$ctx(cold-equivalence): literalPositions mismatch")
                        }
                        expected.literalsRead?.let {
                            assertEquals(it, coldAnalyzer.literalsRead, "$ctx(cold-equivalence): literalsRead mismatch")
                        }
                    }
                }
                is ExpectedOutcome.Failure -> {
                    var caught: Throwable? = null
                    try {
                        interpreter.eval()
                    } catch (t: Throwable) {
                        caught = t
                    }
                    assertNotNull(caught, "$ctx: expected ${expected.kind} failure, but evaluation succeeded")
                    assertFailure(ctx, caught, expected, events)

                    if (run.coldEquivalentSource != null) {
                        val coldEvents = mutableListOf<String>()
                        val coldBaseEnv = buildEnvironment(fixture, coldEvents)
                        val coldEnv = if (useForProgram) coldBaseEnv.forProgram(run.programGlobals) else coldBaseEnv
                        val coldAst = Parser(Lexer(fixture.filename, run.coldEquivalentSource)).script()
                        SemanticAnalyzer(coldAst, coldEnv).analyze()
                        val coldInterpreter = Interpreter(coldAst, coldEnv)
                        var coldCaught: Throwable? = null
                        try {
                            coldInterpreter.eval()
                        } catch (t: Throwable) {
                            coldCaught = t
                        }
                        assertNotNull(coldCaught, "$ctx(cold-equivalence): expected ${expected.kind} failure, but cold eval succeeded")
                        assertFailure("$ctx(cold-equivalence)", coldCaught, expected, coldEvents)
                        assertEquals(events, coldEvents, "$ctx(cold-equivalence): events before failure diverged")
                    }
                }
            }
        }
    }

    private fun buildEnvironment(fixture: BehaviorFixture, events: MutableList<String>): ExecutionEnvironment =
        when (val spec = fixture.environment) {
            FixtureEnvironment.BaseOnly -> ExecutionEnvironment(limits = fixture.limits)
            FixtureEnvironment.AllStdlib -> ExecutionEnvironment(limits = fixture.limits).apply {
                install(AllStdLibModules(outputToConsoleFunction = { events += "io:$it" }))
            }
            is FixtureEnvironment.Filtered -> ExecutionEnvironment(
                classRegistrationFilter = { it !in spec.deniedClasses },
                functionRegistrationFilter = { fn ->
                    fn.functionName !in spec.deniedFunctionNames &&
                        spec.deniedFunctionTypeSubstrings.none { sub ->
                            (fn.receiverType ?: "").contains(sub) ||
                                fn.returnType.contains(sub) ||
                                fn.parameterTypes.any { p -> p.type.contains(sub) }
                        }
                },
                limits = fixture.limits,
            ).apply {
                if (spec.installAllStdlib) {
                    install(AllStdLibModules(outputToConsoleFunction = { events += "io:$it" }))
                }
            }
            is FixtureEnvironment.Custom -> spec.build(fixture.limits, events)
        }

    private fun assertFrontEndFailure(
        ctx: String,
        filename: String,
        source: String,
        run: FixtureRun,
        baseEnv: ExecutionEnvironment,
        useForProgram: Boolean,
        events: MutableList<String>,
    ) {
        val expected = run.expected as ExpectedOutcome.Failure
        var caught: Throwable? = null
        try {
            val env = if (useForProgram) baseEnv.forProgram(run.programGlobals) else baseEnv
            val ast = Parser(Lexer(filename, source)).script()
            SemanticAnalyzer(ast, env).analyze()
        } catch (t: Throwable) {
            caught = t
        }
        assertNotNull(caught, "$ctx: expected ${expected.kind} failure, but parsing and analysis succeeded")
        assertFailure(ctx, caught, expected, events)
    }

    private fun assertSuccess(
        ctx: String,
        result: RuntimeValue,
        interpreter: Interpreter,
        events: List<String>,
        expected: ExpectedOutcome.Success,
    ) {
        expected.scriptResult?.let { assertValue("$ctx.result", it, result) }
        val symbols = interpreter.symbolTable()
        expected.properties.forEach { (name, expectedVal) ->
            val actual = symbols.findPropertyByDeclaredName(name)
                ?: fail("$ctx: property `$name` was not declared")
            assertValue("$ctx.$name", expectedVal, actual)
        }
        expected.events?.let {
            assertEquals(it, events, "$ctx: observable events mismatch")
        }
    }

    private fun assertFailure(
        ctx: String,
        failure: Throwable,
        expected: ExpectedOutcome.Failure,
        events: List<String>,
    ) {
        val position: SourcePosition? = when (expected.kind) {
            FailureKind.Parse -> {
                assertIs<ParseException>(failure, "$ctx: expected ParseException, got $failure")
                failure.position
            }
            FailureKind.Semantic -> {
                assertIs<SemanticException>(failure, "$ctx: expected SemanticException, got $failure")
                failure.position
            }
            FailureKind.ExecutionLimit -> {
                assertIs<ExecutionLimitException>(failure, "$ctx: expected ExecutionLimitException, got $failure")
                failure.position
            }
            FailureKind.Runtime -> {
                assertIs<EvaluateRuntimeException>(failure, "$ctx: expected EvaluateRuntimeException, got $failure")
                expected.runtimeErrorName?.let { expectedName ->
                    val actualName = failure.error.externalExceptionClassName ?: failure.error.type().name
                    assertEquals(expectedName, actualName, "$ctx: runtime error name mismatch")
                }
                if (expected.requireNonEmptyStacktrace) {
                    assertTrue(failure.stacktrace.isNotEmpty(), "$ctx: expected non-empty stacktrace")
                }
                null
            }
        }
        expected.messageContains?.let { needle ->
            val msg = when (failure) {
                is EvaluateRuntimeException -> failure.error.message ?: failure.message.orEmpty()
                else -> failure.message.orEmpty()
            }
            assertTrue(msg.contains(needle), "$ctx: expected message containing `$needle`, got `$msg`")
        }
        expected.positionIndex?.let { idx ->
            assertNotNull(position, "$ctx: expected source position index $idx, but position was null")
            assertEquals(idx, position.index, "$ctx: source position index mismatch")
        }
        expected.positionLine?.let { line ->
            assertNotNull(position, "$ctx: expected source position line $line, but position was null")
            assertEquals(line, position.lineNum, "$ctx: source position line mismatch")
        }
        expected.positionCol?.let { col ->
            assertNotNull(position, "$ctx: expected source position col $col, but position was null")
            assertEquals(col, position.col, "$ctx: source position col mismatch")
        }
        expected.eventsBeforeFailure?.let {
            assertEquals(it, events, "$ctx: observable events before failure mismatch")
        }
    }

    private fun assertValue(ctx: String, expected: ExpectedValue, actual: RuntimeValue) {
        when (expected) {
            is ExpectedValue.ByteVal -> {
                assertIs<ByteValue>(actual, "$ctx: expected ByteValue, got $actual")
                assertEquals(expected.value, actual.value, "$ctx: Byte value mismatch")
            }
            is ExpectedValue.CharVal -> {
                assertIs<CharValue>(actual, "$ctx: expected CharValue, got $actual")
                assertEquals(expected.value, actual.value, "$ctx: Char value mismatch")
            }
            is ExpectedValue.IntVal -> {
                assertIs<IntValue>(actual, "$ctx: expected IntValue, got $actual")
                assertEquals(expected.value, actual.value, "$ctx: Int value mismatch")
                expected.literalIndex?.let {
                    assertEquals(it, actual.literal?.index, "$ctx: Int literal index mismatch")
                }
            }
            is ExpectedValue.LongVal -> {
                assertIs<LongValue>(actual, "$ctx: expected LongValue, got $actual")
                assertEquals(expected.value, actual.value, "$ctx: Long value mismatch")
                expected.literalIndex?.let {
                    assertEquals(it, actual.literal?.index, "$ctx: Long literal index mismatch")
                }
            }
            is ExpectedValue.DoubleVal -> {
                assertIs<DoubleValue>(actual, "$ctx: expected DoubleValue, got $actual")
                val matches = when {
                    expected.value.isNaN() -> actual.value.isNaN()
                    expected.value.isInfinite() -> actual.value == expected.value
                    expected.exactNegativeZero -> expected.value.toBits() == actual.value.toBits()
                    else -> abs(expected.value - actual.value) <= expected.tolerance
                }
                assertTrue(matches, "$ctx: expected Double ${expected.value} ± ${expected.tolerance}, got ${actual.value}")
                expected.literalIndex?.let {
                    assertEquals(it, actual.literal?.index, "$ctx: Double literal index mismatch")
                }
                if (expected.definition !== ExpectedValue.UncheckedDefinition) {
                    assertEquals(expected.definition, actual.definition, "$ctx: DoubleValue.definition mismatch")
                }
            }
            is ExpectedValue.BoolVal -> {
                assertIs<BooleanValue>(actual, "$ctx: expected BooleanValue, got $actual")
                assertEquals(expected.value, actual.value, "$ctx: Boolean value mismatch")
            }
            is ExpectedValue.StringVal -> {
                assertIs<StringValue>(actual, "$ctx: expected StringValue, got $actual")
                assertEquals(expected.value, actual.value, "$ctx: String value mismatch")
            }
            ExpectedValue.UnitVal -> assertIs<UnitValue>(actual, "$ctx: expected UnitValue, got $actual")
            ExpectedValue.NullVal -> assertIs<NullValue>(actual, "$ctx: expected NullValue, got $actual")
            is ExpectedValue.Custom -> expected.check(actual)
        }
    }
}
