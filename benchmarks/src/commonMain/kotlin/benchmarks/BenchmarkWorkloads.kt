package benchmarks

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Shared Phase 0 benchmark workloads runnable on JVM, Wasm/d8, and Native.
 *
 * Each benchmark isolates a distinct pipeline stage (cold init, builtin preparation, parsing,
 * semantic analysis, checked-tree reset, warm evaluation, prepared-library reuse, collections,
 * host calls, and storage/aliasing/closures) and lazily prepares its own state immediately before
 * running so earlier benchmarks do not distort later cold-start numbers.
 */
object BenchmarkWorkloads {

    /** Identical CAD-like parametric plate source as `BehaviorCorpus.cadParametricPlateSource`. */
    val cadSource: String = """
        data class Vec2(val x: Double, val y: Double) {
            operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)
            operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)
            operator fun times(scale: Double): Vec2 = Vec2(x * scale, y * scale)
        }

        val width = 80.0
        val height = 40.0
        val thickness = 6.0
        val holeCount = 3
        val margin = 10.0
        val diagUnit = exactSqrt(2.0)

        val origin = Vec2(0.0, 0.0)
        val corners = listOf(
            origin,
            origin + Vec2(width, 0.0),
            origin + Vec2(width, height),
            origin + Vec2(0.0, height),
        )
        for (i in 0 until corners.size) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            emitSegment(a.x, a.y, b.x, b.y)
        }

        val span = width - margin * 2.0
        val holeDiameter = 4.5
        val spacing = if (holeCount > 1) span / (holeCount - 1) else 0.0
        var idx = 0
        while (idx < holeCount) {
            val cx = margin + spacing * idx
            emitHole(cx, height * 0.5, holeDiameter)
            idx++
        }
        emitExtrude(thickness)

        val area = width * height
        val volume = area * thickness
        val diagRef = diagUnit
        val diagComputed = diagUnit * 1.0
        val widthProvenance = width.written
        volume
    """.trimIndent()

    val numericLoopSource: String = """
        class Vec2(val x: Double, val y: Double) {
            operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)
            operator fun times(s: Double): Vec2 = Vec2(x * s, y * s)
        }
        var acc = 0
        var i = 1
        while (i <= 200) {
            acc += (i * 3 - i / 2) % 97
            i++
        }
        var v = Vec2(1.0, 2.0)
        var j = 0
        while (j < 60) {
            v = v + Vec2(0.25, -0.125) * 2.0
            j++
        }
        acc + v.x.toInt() + v.y.toInt()
    """.trimIndent()

    val collectionsPipelineSource: String = """
        val nums = List(120) { it + 1 }
        val eager = nums.filter { it % 3 != 0 }.map { it * 2 + 1 }.sum()
        val lazySum = nums.asSequence().filter { it % 2 == 0 }.map { it * it }.take(25).sum()
        val grouped = nums.asSequence().filter { it % 5 == 0 }.map { it / 5 }.distinct().count()
        eager + lazySum + grouped
    """.trimIndent()

    val hostCallsSource: String = """
        var total = 0
        var i = 0
        while (i < 250) {
            total += hostAdd(i, 3) + i.hostDouble
            i++
        }
        total
    """.trimIndent()

    val preparedProgramA: String = """
        class Box(val n: Int) { fun score(): Int = n * 2 + seed }
        var total = 0
        var i = 0
        while (i < 20) { total += Box(i).score(); i++ }
        total
    """.trimIndent()

    val preparedProgramB: String = """
        fun Int.step(): Int = this * 3 + seed
        var total = 0
        var i = 0
        while (i < 20) { total += i.step(); i++ }
        total
    """.trimIndent()

    val storageAliasingClosuresSource: String = """
        class SharedClosures(val first: () -> Int, val second: () -> Int)
        fun makeSharedClosures(): SharedClosures {
            var cell = 0
            val a: () -> Int = { cell += 1; cell }
            val b: () -> Int = { cell += 2; cell }
            return SharedClosures(a, b)
        }
        var total = 0
        var i = 0
        while (i < 60) {
            val buf = MutableList(8) { i + it }
            val alias = buf
            alias[0] = alias[0] + 5
            alias[7] = alias[7] - 2
            var s = 0
            buf.forEach { s += it }
            total += s
            i++
        }
        val pair = makeSharedClosures()
        val f1 = pair.first
        val f2 = pair.second
        var k = 0
        while (k < 40) {
            f1()
            total += f2()
            k++
        }
        total
    """.trimIndent()

    /** Canonical combined source text hashed for suite identity across JVM and Wasm reports. */
    val canonicalSuiteText: String = listOf(
        cadSource,
        numericLoopSource,
        collectionsPipelineSource,
        hostCallsSource,
        preparedProgramA,
        preparedProgramB,
        storageAliasingClosuresSource,
    ).joinToString("\n---\n")

    fun fnv1a64Hex(text: String): String {
        var hash = -0x340d631b7bdddcdbL
        val prime = 0x100000001b3L
        for (byte in text.encodeToByteArray()) {
            hash = hash xor (byte.toLong() and 0xffL)
            hash *= prime
        }
        val hexChars = "0123456789abcdef"
        val chars = CharArray(16)
        for (i in 15 downTo 0) {
            chars[i] = hexChars[(hash and 0xfL).toInt()]
            hash = hash ushr 4
        }
        return chars.concatToString()
    }

    /** Captures geometry callback count and checksum so host calls cannot be dead-code eliminated. */
    class CadEventSink {
        var count: Int = 0
        var checksum: Long = 0L

        fun reset() {
            count = 0
            checksum = 0L
        }

        fun record(tag: Long) {
            count++
            checksum = checksum * 31L + tag
        }
    }

    fun cadEnv(limits: ExecutionLimits = ExecutionLimits.NONE, sink: CadEventSink = CadEventSink()): ExecutionEnvironment =
        ExecutionEnvironment(limits = limits).apply {
            install(AllStdLibModules(outputToConsoleFunction = {}))
            listOf("Int", "Double").forEach { type ->
                registerExtensionProperty(
                    ExtensionProperty(
                        declaredName = "written",
                        receiver = type,
                        type = "String",
                        getter = { interpreter, subject, _ ->
                            val literal = when (subject) {
                                is IntValue -> subject.literal
                                is DoubleValue -> subject.literal
                                else -> null
                            }
                            StringValue(literal?.let { "at ${it.index}" } ?: "computed", interpreter.symbolTable())
                        },
                    ),
                )
            }
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "exactSqrt",
                    returnType = "Double",
                    parameterTypes = listOf(CustomFunctionParameter("x", "Double")),
                    executable = { interpreter, _, args, _ ->
                        val v = (args[0] as DoubleValue).value
                        DoubleValue(sqrt(v), interpreter.symbolTable(), definition = "sqrt($v)")
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "emitSegment",
                    returnType = "Unit",
                    parameterTypes = listOf(
                        CustomFunctionParameter("x1", "Double"),
                        CustomFunctionParameter("y1", "Double"),
                        CustomFunctionParameter("x2", "Double"),
                        CustomFunctionParameter("y2", "Double"),
                    ),
                    executable = { _, _, args, _ ->
                        val v = ((args[0] as DoubleValue).value + (args[2] as DoubleValue).value).roundToInt().toLong()
                        sink.record(v + 1L)
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "emitHole",
                    returnType = "Unit",
                    parameterTypes = listOf(
                        CustomFunctionParameter("cx", "Double"),
                        CustomFunctionParameter("cy", "Double"),
                        CustomFunctionParameter("d", "Double"),
                    ),
                    executable = { _, _, args, _ ->
                        val v = ((args[0] as DoubleValue).value + (args[2] as DoubleValue).value).roundToInt().toLong()
                        sink.record(v + 2L)
                        UnitValue
                    },
                ),
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "emitExtrude",
                    returnType = "Unit",
                    parameterTypes = listOf(CustomFunctionParameter("depth", "Double")),
                    executable = { _, _, args, _ ->
                        val v = (args[0] as DoubleValue).value.roundToInt().toLong()
                        sink.record(v + 3L)
                        UnitValue
                    },
                ),
            )
        }

    fun hostCallsEnv(): ExecutionEnvironment = ExecutionEnvironment().apply {
        registerFunction(
            CustomFunctionDefinition(
                position = SourcePosition.NONE,
                receiverType = null,
                functionName = "hostAdd",
                returnType = "Int",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "Int"),
                    CustomFunctionParameter("b", "Int"),
                ),
                executable = { interpreter, _, args, _ ->
                    IntValue((args[0] as IntValue).value + (args[1] as IntValue).value, interpreter.symbolTable())
                },
            ),
        )
        registerExtensionProperty(
            ExtensionProperty(
                declaredName = "hostDouble",
                receiver = "Int",
                type = "Int",
                getter = { interpreter, subject, _ ->
                    IntValue((subject as IntValue).value * 2, interpreter.symbolTable())
                },
            ),
        )
    }

    /**
     * One isolated benchmark case.
     * - [prepareIteration] runs outside the timed region before every single iteration (e.g., constructing a fresh
     *   un-analyzed AST so `analyze-cad-prepared` measures ONLY `SemanticAnalyzer.analyze()`).
     * - [run] is the timed operation returning a verified checksum.
     */
    class BenchCase(
        val name: String,
        val kind: String,
        val sourceChecksum: String,
        val prepareIteration: () -> Unit = {},
        val run: () -> Long,
    )

    /** Lazy factories so each benchmark initializes only when executed (no upfront cross-case contamination). */
    class BenchCaseSpec(
        val name: String,
        val kind: String,
        val sourceChecksum: String,
        val instantiate: () -> BenchCase,
    )

    fun specs(): List<BenchCaseSpec> {
        val cadChecksum = fnv1a64Hex(cadSource)
        return listOf(
            BenchCaseSpec("init-env-base", "init", fnv1a64Hex("base-env")) {
                BenchCase("init-env-base", "init", fnv1a64Hex("base-env")) {
                    ExecutionEnvironment().limits.steps
                }
            },
            BenchCaseSpec("init-env-allstdlib", "init", fnv1a64Hex("allstdlib-env")) {
                BenchCase("init-env-allstdlib", "init", fnv1a64Hex("allstdlib-env")) {
                    val env = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }
                    env.limits.steps
                }
            },
            BenchCaseSpec("prepare-builtins-allstdlib", "init", fnv1a64Hex("allstdlib-prepare")) {
                var freshEnv: ExecutionEnvironment? = null
                BenchCase(
                    name = "prepare-builtins-allstdlib",
                    kind = "init",
                    sourceChecksum = fnv1a64Hex("allstdlib-prepare"),
                    prepareIteration = {
                        freshEnv = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }
                    },
                    run = { freshEnv!!.forProgram().limits.steps },
                )
            },
            BenchCaseSpec("parse-cad", "parse", cadChecksum) {
                BenchCase("parse-cad", "parse", cadChecksum) {
                    Parser(Lexer("cad.kts", cadSource)).script().nodes.size.toLong()
                }
            },
            BenchCaseSpec("analyze-cad-prepared", "analyze", cadChecksum) {
                val library = cadEnv().also { it.forProgram() }
                var nextAst: ScriptNode? = null
                var nextEnv: ExecutionEnvironment? = null
                BenchCase(
                    name = "analyze-cad-prepared",
                    kind = "analyze",
                    sourceChecksum = cadChecksum,
                    prepareIteration = {
                        nextAst = Parser(Lexer("cad.kts", cadSource)).script()
                        nextEnv = library.forProgram()
                    },
                    run = {
                        val analyzer = SemanticAnalyzer(nextAst!!, nextEnv!!)
                        analyzer.analyze()
                        analyzer.literalsRead.size.toLong() + nextAst.nodes.size.toLong()
                    },
                )
            },
            BenchCaseSpec("reset-cad-only", "reset", cadChecksum) {
                val cadWidthPos = cadSource.indexOf("80.0")
                val cadThicknessPos = cadSource.indexOf("6.0")
                val sink = CadEventSink()
                val env = cadEnv(sink = sink).forProgram()
                val ast = Parser(Lexer("cad.kts", cadSource)).script()
                SemanticAnalyzer(ast, env).analyze()
                val interpreter = Interpreter(ast, env)
                interpreter.eval()
                var step = 0
                BenchCase("reset-cad-only", "reset", cadChecksum) {
                    val delta = (step++ % 5) * 10.0
                    interpreter.reset(mapOf(cadWidthPos to (80.0 + delta), cadThicknessPos to 6.0))
                    interpreter.symbolTable().scopeLevel.toLong()
                }
            },
            BenchCaseSpec("reset-eval-cad", "eval-warm", cadChecksum) {
                val cadWidthPos = cadSource.indexOf("80.0")
                val cadThicknessPos = cadSource.indexOf("6.0")
                val sink = CadEventSink()
                val env = cadEnv(sink = sink).forProgram()
                val ast = Parser(Lexer("cad.kts", cadSource)).script()
                SemanticAnalyzer(ast, env).analyze()
                val interpreter = Interpreter(ast, env)
                var step = 0
                BenchCase("reset-eval-cad", "eval-warm", cadChecksum) {
                    val delta = (step++ % 5) * 10.0
                    sink.reset()
                    interpreter.reset(mapOf(cadWidthPos to (80.0 + delta), cadThicknessPos to 6.0))
                    val volume = (interpreter.eval() as DoubleValue).value.roundToInt()
                    val expected = ((80.0 + delta) * 40.0 * 6.0).roundToInt()
                    check(volume == expected) { "reset-eval-cad expected $expected, got $volume" }
                    check(sink.count == 8) { "reset-eval-cad expected 8 geometry callbacks, got ${sink.count}" }
                    volume.toLong() xor sink.checksum
                }
            },
            BenchCaseSpec("eval-numeric-loop", "eval-warm", fnv1a64Hex(numericLoopSource)) {
                val env = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }
                val ast = Parser(Lexer("num.kts", numericLoopSource)).script()
                SemanticAnalyzer(ast, env).analyze()
                val interpreter = Interpreter(ast, env)
                BenchCase("eval-numeric-loop", "eval-warm", fnv1a64Hex(numericLoopSource)) {
                    interpreter.reset()
                    val res = (interpreter.eval() as IntValue).value
                    check(res == 9384) { "eval-numeric-loop expected 9384, got $res" }
                    res.toLong()
                }
            },
            BenchCaseSpec("prepared-library-reuse", "eval-warm", fnv1a64Hex(preparedProgramA + preparedProgramB)) {
                val sharedLib = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }
                val envA = sharedLib.forProgram(
                    listOf(GlobalProperty(SourcePosition.NONE, "seed", "Int", false, getter = { IntValue(5, it.symbolTable()) })),
                )
                val astA = Parser(Lexer("a.kts", preparedProgramA)).script()
                SemanticAnalyzer(astA, envA).analyze()
                val envB = sharedLib.forProgram(
                    listOf(GlobalProperty(SourcePosition.NONE, "seed", "Int", false, getter = { IntValue(7, it.symbolTable()) })),
                )
                val astB = Parser(Lexer("b.kts", preparedProgramB)).script()
                SemanticAnalyzer(astB, envB).analyze()
                val sharedRunner = Interpreter(astA, envA)
                BenchCase("prepared-library-reuse", "eval-warm", fnv1a64Hex(preparedProgramA + preparedProgramB)) {
                    sharedRunner.reset(astA, envA)
                    val a = (sharedRunner.eval() as IntValue).value
                    sharedRunner.reset(astB, envB)
                    val b = (sharedRunner.eval() as IntValue).value
                    check(a == 480 && b == 710) { "prepared-library-reuse expected 480/710, got $a/$b" }
                    (a + b).toLong()
                }
            },
            BenchCaseSpec("collections-pipeline", "eval-warm", fnv1a64Hex(collectionsPipelineSource)) {
                val env = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }
                val ast = Parser(Lexer("col.kts", collectionsPipelineSource)).script()
                SemanticAnalyzer(ast, env).analyze()
                val interpreter = Interpreter(ast, env)
                BenchCase("collections-pipeline", "eval-warm", fnv1a64Hex(collectionsPipelineSource)) {
                    interpreter.reset()
                    val res = (interpreter.eval() as IntValue).value
                    check(res == 31804) { "collections-pipeline expected 31804, got $res" }
                    res.toLong()
                }
            },
            BenchCaseSpec("host-calls", "eval-warm", fnv1a64Hex(hostCallsSource)) {
                val env = hostCallsEnv()
                val ast = Parser(Lexer("hc.kts", hostCallsSource)).script()
                SemanticAnalyzer(ast, env).analyze()
                val interpreter = Interpreter(ast, env)
                BenchCase("host-calls", "eval-warm", fnv1a64Hex(hostCallsSource)) {
                    interpreter.reset()
                    val res = (interpreter.eval() as IntValue).value
                    check(res == 94125) { "host-calls expected 94125, got $res" }
                    res.toLong()
                }
            },
            BenchCaseSpec("storage-aliasing-closures", "eval-warm", fnv1a64Hex(storageAliasingClosuresSource)) {
                val env = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }
                val ast = Parser(Lexer("storage.kts", storageAliasingClosuresSource)).script()
                SemanticAnalyzer(ast, env).analyze()
                val interpreter = Interpreter(ast, env)
                BenchCase("storage-aliasing-closures", "eval-warm", fnv1a64Hex(storageAliasingClosuresSource)) {
                    interpreter.reset()
                    val res = (interpreter.eval() as IntValue).value
                    check(res == 18480) { "storage-aliasing-closures expected 18480, got $res" }
                    res.toLong()
                }
            },
        )
    }

    fun buildCases(): List<BenchCase> = specs().map { it.instantiate() }
}
