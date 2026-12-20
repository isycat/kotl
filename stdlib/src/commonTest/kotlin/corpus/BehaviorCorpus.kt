package corpus

import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Baseline behavior corpus seeded from the fork's core test suites (`EmbeddingTest`, `DataObjectSealedTest`,
 * `SmartCastTest`, `SequenceTest`, `OperatorFunctionTest`, `LazyAndMemberDelegationTest`), the README host
 * example, a redistributable CAD-like parametric workload with literal updates and custom numeric bindings,
 * and storage/aliasing/closure baseline fixtures.
 */
object BehaviorCorpus {

    private fun literalTrackingEnv(limits: ExecutionLimits): ExecutionEnvironment =
        ExecutionEnvironment(limits = limits).apply {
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
                    functionName = "here",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ ->
                        IntValue(interpreter.providedCallPosition.index, interpreter.symbolTable())
                    },
                ),
            )
        }

    private fun cadHostEnv(limits: ExecutionLimits, events: MutableList<String>): ExecutionEnvironment =
        literalTrackingEnv(limits).apply {
            install(AllStdLibModules(outputToConsoleFunction = { events += "io:$it" }))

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
                        val coords = args.map { (((it as DoubleValue).value) * 100.0).roundToInt() }
                        events += "seg(${coords[0]},${coords[1]}->${coords[2]},${coords[3]})"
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
                        CustomFunctionParameter("diameter", "Double"),
                    ),
                    executable = { interpreter, _, args, _ ->
                        val cx = ((args[0] as DoubleValue).value * 100.0).roundToInt()
                        val cy = ((args[1] as DoubleValue).value * 100.0).roundToInt()
                        val d = ((args[2] as DoubleValue).value * 100.0).roundToInt()
                        val tag = (args[2] as DoubleValue).definition ?: (args[2] as DoubleValue).literal?.let { "lit@${it.index}" } ?: "calc"
                        events += "hole($cx,$cy,d=$d,$tag,call@${interpreter.providedCallPosition.lineNum})"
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
                        val d = ((args[0] as DoubleValue).value * 100.0).roundToInt()
                        events += "extrude($d)"
                        UnitValue
                    },
                ),
            )
        }

    /** Small redistributable CAD-like parametric plate workload (matching `BenchmarkWorkloads.cadSource`). */
    val cadParametricPlateSource: String = """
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

    val readmeExample: BehaviorFixture = BehaviorFixture(
        id = "readme-area",
        category = "readme",
        filename = "area.kts",
        source = """
            fun area(width: Int, height: Int) = width * height
            area(6, 7)
        """.trimIndent(),
        environment = FixtureEnvironment.BaseOnly,
        limits = ExecutionLimits(steps = 10_000, callDepth = 32),
        runs = listOf(
            FixtureRun(
                expected = ExpectedOutcome.Success(scriptResult = ExpectedValue.IntVal(42)),
            ),
        ),
    )

    val embeddingLiteralAndReset: BehaviorFixture = run {
        val code = "var total = 0\nvar i = 0\nwhile (i < 4) {\n    total += i * 10\n    i++\n}\nval scaled = total * 1.5\nval written = 2.5.written"
        val untilPos = code.indexOf("4")
        val factorPos = code.indexOf("1.5")
        val writtenPos = code.indexOf("2.5")
        val editedCode = "var total = 0\nvar i = 0\nwhile (i < 6) {\n    total += i * 10\n    i++\n}\nval scaled = total * 2.0\nval written = 2.5.written"
        BehaviorFixture(
            id = "embedding-literal-reset",
            category = "embedding",
            source = code,
            environment = FixtureEnvironment.Custom("literalTracking") { limits, _ -> literalTrackingEnv(limits) },
            limits = ExecutionLimits(steps = 50_000, callDepth = 32),
            runs = listOf(
                FixtureRun(
                    label = "initial",
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "total" to ExpectedValue.IntVal(60),
                            "scaled" to ExpectedValue.DoubleVal(90.0),
                            "written" to ExpectedValue.StringVal("at $writtenPos"),
                        ),
                        literalsRead = emptySet(),
                    ),
                ),
                FixtureRun(
                    label = "literal-override-reset",
                    literalOverrides = mapOf(untilPos to 6, factorPos to 2.0),
                    useReset = true,
                    coldEquivalentSource = editedCode,
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "total" to ExpectedValue.IntVal(150),
                            "scaled" to ExpectedValue.DoubleVal(300.0),
                            "written" to ExpectedValue.StringVal("at $writtenPos"),
                        ),
                    ),
                ),
                FixtureRun(
                    label = "restored-defaults",
                    useReset = true,
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "total" to ExpectedValue.IntVal(60),
                            "scaled" to ExpectedValue.DoubleVal(90.0),
                        ),
                    ),
                ),
            ),
        )
    }

    val embeddingProgramGlobalsAndSwitching: BehaviorFixture = BehaviorFixture(
        id = "embedding-program-globals-and-isolation",
        category = "embedding",
        source = """
            class V(val n: Int) : Comparable<V> { override fun compareTo(other: V): Int = n - other.n }
            val x = size + (if (V(1) < V(2)) 100 else 0)
            x
        """.trimIndent(),
        environment = FixtureEnvironment.BaseOnly,
        runs = listOf(
            FixtureRun(
                label = "program-a",
                programGlobals = listOf(
                    GlobalProperty(SourcePosition.NONE, "size", "Int", isMutable = false, getter = { IntValue(1, it.symbolTable()) }),
                ),
                expected = ExpectedOutcome.Success(
                    scriptResult = ExpectedValue.IntVal(101),
                    properties = mapOf("x" to ExpectedValue.IntVal(101)),
                ),
            ),
            FixtureRun(
                label = "program-b-switched-on-same-interpreter",
                switchSource = """
                    class V(val n: Int) : Comparable<V> { override fun compareTo(other: V): Int = other.n - n }
                    fun Int.more(): Int = this + 1000
                    val x = size.more() + (if (V(1) < V(2)) 100 else 0)
                    x
                """.trimIndent(),
                useReset = true,
                programGlobals = listOf(
                    GlobalProperty(SourcePosition.NONE, "size", "Int", isMutable = false, getter = { IntValue(2, it.symbolTable()) }),
                ),
                expected = ExpectedOutcome.Success(
                    scriptResult = ExpectedValue.IntVal(1002),
                    properties = mapOf("x" to ExpectedValue.IntVal(1002)),
                ),
            ),
            FixtureRun(
                label = "program-c-missing-foreign-global-rejected",
                switchSource = "val y = size",
                programGlobals = listOf(
                    GlobalProperty(SourcePosition.NONE, "depth", "Int", isMutable = false, getter = { IntValue(5, it.symbolTable()) }),
                ),
                expected = ExpectedOutcome.Failure(kind = FailureKind.Semantic),
            ),
        ),
    )

    val embeddingResetRecoveryAndSignedLiteral: BehaviorFixture = run {
        val code = """
            fun depth(n: Int): Int = if (n == 0) 0 else 1 + depth(n - 1)
            val levels = depth(5)
            val neg = -2.5
            val negWritten = neg.written
            val callAt = here()
            levels
        """.trimIndent()
        val depthArgPos = code.indexOf("5)")
        val negPos = code.indexOf("2.5")
        val callAtPos = code.indexOf("here()") + 4
        val overflowingCode = code.replace("depth(5)", "depth(500)")
        BehaviorFixture(
            id = "embedding-reset-recovery-and-signed-literal",
            category = "embedding",
            source = code,
            environment = FixtureEnvironment.Custom("literalTracking") { limits, _ -> literalTrackingEnv(limits) },
            limits = ExecutionLimits(steps = 5_000, callDepth = 20),
            runs = listOf(
                FixtureRun(
                    label = "hits-call-depth-limit",
                    literalOverrides = mapOf(depthArgPos to 500),
                    coldEquivalentSource = overflowingCode,
                    expected = ExpectedOutcome.Failure(
                        kind = FailureKind.ExecutionLimit,
                        messageContains = "deeper than 20",
                    ),
                ),
                FixtureRun(
                    label = "recovers-cleanly-after-reset",
                    useReset = true,
                    expected = ExpectedOutcome.Success(
                        scriptResult = ExpectedValue.IntVal(5),
                        properties = mapOf(
                            "levels" to ExpectedValue.IntVal(5),
                            "negWritten" to ExpectedValue.StringVal("at $negPos"),
                            "callAt" to ExpectedValue.IntVal(callAtPos),
                        ),
                    ),
                ),
            ),
        )
    }

    val embeddingLimitsAndPositions: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "embedding-step-limit-uncatchable",
            category = "embedding",
            source = """
                var caught = 0
                while (true) {
                    try {
                        while (true) { caught += 0 }
                    } catch (e: Throwable) {
                        caught += 1
                    }
                }
            """.trimIndent(),
            limits = ExecutionLimits(steps = 5_000),
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Failure(
                        kind = FailureKind.ExecutionLimit,
                        messageContains = "more than 5000 steps",
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "embedding-call-depth-limit",
            category = "embedding",
            source = "fun f(n: Int): Int = f(n + 1)\nval x = f(0)",
            limits = ExecutionLimits(callDepth = 40),
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Failure(
                        kind = FailureKind.ExecutionLimit,
                        messageContains = "deeper than 40",
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "embedding-semantic-error-position",
            category = "embedding",
            source = "val a = 1\nval b: String = a",
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Failure(
                        kind = FailureKind.Semantic,
                        positionIndex = 26,
                        positionLine = 2,
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "embedding-parse-error-position",
            category = "embedding",
            source = "val c = '\\q'",
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Failure(
                        kind = FailureKind.Parse,
                        positionIndex = 10,
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "embedding-runtime-failure-and-io-events",
            category = "embedding",
            source = """
                println("before-div")
                val x = 10 / 0
                println("unreachable")
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Failure(
                        kind = FailureKind.Runtime,
                        messageContains = "Division by zero",
                        requireNonEmptyStacktrace = true,
                        eventsBeforeFailure = listOf("io:before-div\n"),
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "embedding-literals-read-byte",
            category = "embedding",
            source = "val b: Byte = 12\nval i: Int = 300\nval ch = 'Z'",
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        literalsRead = setOf(14),
                        literalPositions = setOf(14, 30),
                        properties = mapOf(
                            "b" to ExpectedValue.ByteVal(12),
                            "i" to ExpectedValue.IntVal(300, literalIndex = 30),
                            "ch" to ExpectedValue.CharVal('Z'),
                        ),
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "embedding-filtered-class-denied",
            category = "embedding",
            source = "val xs = mutableListOf(1, 2, 3)",
            environment = FixtureEnvironment.Filtered(
                installAllStdlib = true,
                deniedClasses = setOf("MutableList"),
                deniedFunctionTypeSubstrings = setOf("MutableList"),
            ),
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Failure(kind = FailureKind.Semantic),
                ),
            ),
        ),
    )

    val dataObjectSealedFixtures: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "data-object-sealed-core",
            category = "data-object-sealed",
            source = """
                data class Hole(val x: Int, val depth: Int)
                interface Named { fun label(): Int }
                object Config : Named {
                    val size = 3
                    var count = 0
                    override fun label(): Int = 7
                }
                data object Empty
                sealed class Shape
                class Square(val side: Int) : Shape()
                class Circle(val r: Int) : Shape()
                fun area(s: Shape): Int = when (s) {
                    is Square -> s.side * s.side
                    is Circle -> 3 * s.r * s.r
                    else -> 0
                }
                val h = Hole(3, 10)
                val (hx, hdepth) = h.copy(depth = 12)
                Config.count += 5
                val sum = hx + hdepth + Config.size + Config.count + Config.label() + area(Square(3)) + area(Circle(1))
                val text = "${'$'}h ${'$'}Empty"
            """.trimIndent(),
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "sum" to ExpectedValue.IntVal(15 + 3 + 5 + 7 + 9 + 3),
                            "text" to ExpectedValue.StringVal("Hole(x=3, depth=10) Empty"),
                        ),
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "data-object-sealed-abstract-rejected",
            category = "data-object-sealed",
            source = "sealed class Shape\nval s = Shape()",
            runs = listOf(
                FixtureRun(expected = ExpectedOutcome.Failure(kind = FailureKind.Semantic)),
            ),
        ),
    )

    val smartCastFixtures: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "smart-cast-core",
            category = "smart-cast",
            source = """
                class Box(val n: Int)
                fun f(x: Any): Int = if (x is Box) x.n else 0
                fun g(x: Int?): Int {
                    if (x == null) return 0
                    return x + 1
                }
                fun h(x: Int?, y: Int?): Int = if (x != null && y != null) x + y else -1
                fun w(x: Any): Int = when (x) {
                    is Int -> x * 2
                    is Box -> x.n
                    else -> 0
                }
                fun loopSum(xs: List<Int?>): Int {
                    var t = 0
                    for (x in xs) {
                        if (x == null) continue
                        t += x
                    }
                    return t
                }
                fun guardOr(x: Int?): Int = if (x == null || x < 0) 0 else x
                val a = f(Box(4)) + f(1) + g(4) + g(null) + h(2, 3) + h(2, null)
                val b = w(3) + w(Box(5)) + w("s") + loopSum(listOf(1, null, 2)) + guardOr(-2) + guardOr(7)
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "a" to ExpectedValue.IntVal(4 + 0 + 5 + 0 + 5 - 1),
                            "b" to ExpectedValue.IntVal(6 + 5 + 0 + 3 + 0 + 7),
                        ),
                    ),
                ),
            ),
        ),
    )

    val sequenceFixtures: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "sequence-lazy-and-terminals",
            category = "sequence",
            source = """
                var mapped = 0
                val firstBig = (1..1000).asSequence().map { mapped += 1; it * it }.first { it > 50 }
                val evens = generateSequence(1) { it + 1 }.filter { it % 2 == 0 }.take(4).toList()
                val xs = sequenceOf(3, 1, 4, 1, 5, 9, 2, 6)
                val sorted = xs.distinct().sorted().joinToString(",")
                val total = xs.sum()
                val evensText = evens.joinToString(",")
                val flat = listOf(listOf(1, 2), listOf(3)).asSequence().flatMap { it }.joinToString("")
                val chunks = xs.chunked(3).map { it.sum() }.joinToString(",")
                val running = xs.runningFold(0) { acc, x -> acc + x }.last()
                var oddSum = 0
                for (x in xs.filter { it % 2 == 1 }) {
                    oddSum += x
                }
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "firstBig" to ExpectedValue.IntVal(64),
                            "mapped" to ExpectedValue.IntVal(8),
                            "evensText" to ExpectedValue.StringVal("2,4,6,8"),
                            "sorted" to ExpectedValue.StringVal("1,2,3,4,5,6,9"),
                            "total" to ExpectedValue.IntVal(31),
                            "flat" to ExpectedValue.StringVal("123"),
                            "chunks" to ExpectedValue.StringVal("8,15,8"),
                            "running" to ExpectedValue.IntVal(31),
                            "oddSum" to ExpectedValue.IntVal(19),
                        ),
                    ),
                ),
            ),
        ),
    )

    val operatorFixtures: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "operator-functions-core",
            category = "operators",
            source = """
                class Vec(var x: Int, var y: Int) {
                    operator fun unaryMinus(): Vec = Vec(-x, -y)
                    operator fun plus(other: Vec): Vec = Vec(x + other.x, y + other.y)
                    operator fun get(i: Int): Int = if (i == 0) x else y
                    operator fun set(i: Int, v: Int) { if (i == 0) x = v else y = v }
                    operator fun contains(v: Int): Boolean = v == x || v == y
                }
                class Power(val exp: Int)
                operator fun Int.times(p: Power): Int {
                    var i = 0
                    var r = 1
                    while (++i <= p.exp) { r *= this }
                    return r
                }
                open class Box(var v: Int) {
                    open operator fun divAssign(other: Int) { v -= other }
                }
                class DoubleBox(v: Int) : Box(v) {
                    override operator fun divAssign(other: Int) { v -= other * 2 }
                }
                val a = Vec(3, 4)
                val b = -a + Vec(10, 20)
                b[0] += 5
                val rx = b[0]
                val ry = b[1]
                val has12 = 12 in b
                val no99 = 99 !in b
                val pow = 5 * Power(4)
                val box: Box = DoubleBox(29)
                box /= 4
                val boxVal = box.v
            """.trimIndent(),
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "rx" to ExpectedValue.IntVal(12),
                            "ry" to ExpectedValue.IntVal(16),
                            "has12" to ExpectedValue.BoolVal(true),
                            "no99" to ExpectedValue.BoolVal(true),
                            "pow" to ExpectedValue.IntVal(625),
                            "boxVal" to ExpectedValue.IntVal(21),
                        ),
                    ),
                ),
            ),
        ),
    )

    val delegationFixtures: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "lazy-and-member-delegation",
            category = "delegation",
            source = """
                var runs = 0
                val answer by lazy { runs += 1; 42 }
                class Counter(var n: Int) {
                    operator fun getValue(thisRef: Any?, property: KProperty<*>): Int = n
                    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) { n = value * 10 }
                }
                class Plate(val w: Int, val h: Int) {
                    val area by lazy { w * h }
                    val perimeter get() = 2 * (w + h)
                    var scale: Int by Counter(1)
                }
                val before = runs
                val doubled = answer + answer
                val after = runs
                val p1 = Plate(3, 4)
                val p2 = Plate(5, 6)
                p1.scale = 2
                val total = p1.area + p1.perimeter + p1.scale + p2.scale
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "before" to ExpectedValue.IntVal(0),
                            "doubled" to ExpectedValue.IntVal(84),
                            "after" to ExpectedValue.IntVal(1),
                            "total" to ExpectedValue.IntVal(12 + 14 + 20 + 1),
                        ),
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "lazy-var-delegation-rejected",
            category = "delegation",
            source = "class C {\n    var x by lazy { 3 }\n}",
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(expected = ExpectedOutcome.Failure(kind = FailureKind.Parse)),
            ),
        ),
    )

    val cadParametricPlate: BehaviorFixture = run {
        val src = cadParametricPlateSource
        val widthPos = src.indexOf("80.0")
        val heightPos = src.indexOf("40.0")
        val thicknessPos = src.indexOf("6.0")
        val holeCountPos = src.indexOf("3\n")
        val holeDiaPos = src.indexOf("4.5")
        val holeCallLine = src.substring(0, src.indexOf("emitHole(")).count { it == '\n' } + 1
        val heightEditedSrc = src.replace("val height = 40.0", "val height = 50.0")

        BehaviorFixture(
            id = "cad-parametric-plate",
            category = "cad-workload",
            filename = "bracket.kts",
            source = src,
            environment = FixtureEnvironment.Custom("cadHost", ::cadHostEnv),
            limits = ExecutionLimits(steps = 100_000, callDepth = 32),
            runs = listOf(
                FixtureRun(
                    label = "initial-design",
                    expected = ExpectedOutcome.Success(
                        scriptResult = ExpectedValue.DoubleVal(19200.0),
                        properties = mapOf(
                            "area" to ExpectedValue.DoubleVal(3200.0),
                            "volume" to ExpectedValue.DoubleVal(19200.0),
                            "diagRef" to ExpectedValue.DoubleVal(sqrt(2.0), definition = "sqrt(2.0)"),
                            "diagComputed" to ExpectedValue.DoubleVal(sqrt(2.0), definition = null),
                            "widthProvenance" to ExpectedValue.StringVal("at $widthPos"),
                        ),
                        events = listOf(
                            "seg(0,0->8000,0)",
                            "seg(8000,0->8000,4000)",
                            "seg(8000,4000->0,4000)",
                            "seg(0,4000->0,0)",
                            "hole(1000,2000,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "hole(4000,2000,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "hole(7000,2000,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "extrude(600)",
                        ),
                    ),
                ),
                FixtureRun(
                    label = "interactive-literal-edit",
                    literalOverrides = mapOf(widthPos to 100.0, thicknessPos to 8.0, holeCountPos to 2),
                    useReset = true,
                    expected = ExpectedOutcome.Success(
                        scriptResult = ExpectedValue.DoubleVal(32000.0),
                        properties = mapOf(
                            "area" to ExpectedValue.DoubleVal(4000.0),
                            "volume" to ExpectedValue.DoubleVal(32000.0),
                            "diagRef" to ExpectedValue.DoubleVal(sqrt(2.0), definition = "sqrt(2.0)"),
                            "widthProvenance" to ExpectedValue.StringVal("at $widthPos"),
                        ),
                        events = listOf(
                            "seg(0,0->10000,0)",
                            "seg(10000,0->10000,4000)",
                            "seg(10000,4000->0,4000)",
                            "seg(0,4000->0,0)",
                            "hole(1000,2000,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "hole(9000,2000,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "extrude(800)",
                        ),
                    ),
                ),
                FixtureRun(
                    label = "same-length-height-edit-cold-equivalent",
                    literalOverrides = mapOf(heightPos to 50.0),
                    useReset = true,
                    coldEquivalentSource = heightEditedSrc,
                    expected = ExpectedOutcome.Success(
                        scriptResult = ExpectedValue.DoubleVal(24000.0),
                        properties = mapOf(
                            "area" to ExpectedValue.DoubleVal(4000.0),
                            "volume" to ExpectedValue.DoubleVal(24000.0),
                            "widthProvenance" to ExpectedValue.StringVal("at $widthPos"),
                        ),
                        events = listOf(
                            "seg(0,0->8000,0)",
                            "seg(8000,0->8000,5000)",
                            "seg(8000,5000->0,5000)",
                            "seg(0,5000->0,0)",
                            "hole(1000,2500,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "hole(4000,2500,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "hole(7000,2500,d=450,lit@$holeDiaPos,call@$holeCallLine)",
                            "extrude(600)",
                        ),
                    ),
                ),
            ),
        )
    }

    val cadParametricPlateColdEdit: BehaviorFixture = run {
        val editedSrc = cadParametricPlateSource
            .replace("val width = 80.0", "val width = 100.0")
            .replace("val thickness = 6.0", "val thickness = 8.0")
            .replace("val holeCount = 3", "val holeCount = 2")
        val editedWidthPos = editedSrc.indexOf("100.0")
        val editedHoleDiaPos = editedSrc.indexOf("4.5")
        val holeCallLine = editedSrc.substring(0, editedSrc.indexOf("emitHole(")).count { it == '\n' } + 1

        BehaviorFixture(
            id = "cad-parametric-plate-cold-edit",
            category = "cad-workload",
            filename = "bracket.kts",
            source = editedSrc,
            environment = FixtureEnvironment.Custom("cadHost", ::cadHostEnv),
            limits = ExecutionLimits(steps = 100_000, callDepth = 32),
            runs = listOf(
                FixtureRun(
                    label = "cold-edited",
                    expected = ExpectedOutcome.Success(
                        scriptResult = ExpectedValue.DoubleVal(32000.0),
                        properties = mapOf(
                            "area" to ExpectedValue.DoubleVal(4000.0),
                            "volume" to ExpectedValue.DoubleVal(32000.0),
                            "diagRef" to ExpectedValue.DoubleVal(sqrt(2.0), definition = "sqrt(2.0)"),
                            "widthProvenance" to ExpectedValue.StringVal("at $editedWidthPos"),
                        ),
                        events = listOf(
                            "seg(0,0->10000,0)",
                            "seg(10000,0->10000,4000)",
                            "seg(10000,4000->0,4000)",
                            "seg(0,4000->0,0)",
                            "hole(1000,2000,d=450,lit@$editedHoleDiaPos,call@$holeCallLine)",
                            "hole(9000,2000,d=450,lit@$editedHoleDiaPos,call@$holeCallLine)",
                            "extrude(800)",
                        ),
                    ),
                ),
            ),
        )
    }

    val storageBaselineFixtures: List<BehaviorFixture> = listOf(
        BehaviorFixture(
            id = "storage-aliasing-mutable-refs",
            category = "storage-baseline",
            source = """
                class Cell(var value: Int)
                data class Wrapper(val tag: Int, val cell: Cell)
                val buf = mutableListOf(1, 2, 3)
                val alias = buf
                alias[0] = 42
                val bytes = byteArrayOf(10.toByte(), 20.toByte())
                val bytesAlias = bytes
                bytesAlias[1] = 99.toByte()
                val w1 = Wrapper(1, Cell(5))
                val w2 = w1.copy(tag = 2)
                w2.cell.value = 77
                val bufSeen = buf[0]
                val byteSeen = bytes[1].toInt()
                val shallowCopySeen = w1.cell.value
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "bufSeen" to ExpectedValue.IntVal(42),
                            "byteSeen" to ExpectedValue.IntVal(99),
                            "shallowCopySeen" to ExpectedValue.IntVal(77),
                        ),
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "storage-escaping-closures",
            category = "storage-baseline",
            source = """
                class CounterPair(val first: () -> Int, val second: () -> Int)
                fun makeCounterPair(start: Int): CounterPair {
                    var count = start
                    val inc: () -> Int = {
                        count += 1
                        count
                    }
                    val addTen: () -> Int = {
                        count += 10
                        count
                    }
                    return CounterPair(inc, addTen)
                }
                val pair = makeCounterPair(5)
                val inc = pair.first
                val addTen = pair.second
                val r1 = inc()
                val r2 = addTen()
                val r3 = inc()
                var syncSum = 0
                listOf(10, 20, 30).forEach { syncSum += it }
                val total = r1 + r2 + r3 + syncSum
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "r1" to ExpectedValue.IntVal(6),
                            "r2" to ExpectedValue.IntVal(16),
                            "r3" to ExpectedValue.IntVal(17),
                            "syncSum" to ExpectedValue.IntVal(60),
                            "total" to ExpectedValue.IntVal(99),
                        ),
                    ),
                ),
            ),
        ),
        BehaviorFixture(
            id = "storage-lifetime-sensitive-ops",
            category = "storage-baseline",
            source = """
                class Packet(val id: Int, val payload: MutableList<Int>)
                fun checksum(items: MutableList<Int>): Int {
                    var acc = 0
                    for (x in items) {
                        acc += x
                    }
                    return acc
                }
                var loopChecksumTotal = 0
                var i = 0
                while (i < 5) {
                    val temp = mutableListOf(i, i + 1, i + 2)
                    loopChecksumTotal += checksum(temp)
                    i++
                }
                val retained = mutableListOf<Packet>()
                val p = Packet(7, mutableListOf(3, 4, 5))
                val pPayload = p.payload
                val pChecksum = checksum(pPayload)
                retained.add(p)
                val retainedId = retained[0].id
                val retainedSum = checksum(retained[0].payload)
            """.trimIndent(),
            environment = FixtureEnvironment.AllStdlib,
            runs = listOf(
                FixtureRun(
                    expected = ExpectedOutcome.Success(
                        properties = mapOf(
                            "loopChecksumTotal" to ExpectedValue.IntVal(45),
                            "pChecksum" to ExpectedValue.IntVal(12),
                            "retainedId" to ExpectedValue.IntVal(7),
                            "retainedSum" to ExpectedValue.IntVal(12),
                        ),
                    ),
                ),
            ),
        ),
    )

    val all: List<BehaviorFixture> = buildList {
        add(readmeExample)
        add(embeddingLiteralAndReset)
        add(embeddingProgramGlobalsAndSwitching)
        add(embeddingResetRecoveryAndSignedLiteral)
        addAll(embeddingLimitsAndPositions)
        addAll(dataObjectSealedFixtures)
        addAll(smartCastFixtures)
        addAll(sequenceFixtures)
        addAll(operatorFixtures)
        addAll(delegationFixtures)
        add(cadParametricPlate)
        add(cadParametricPlateColdEdit)
        addAll(storageBaselineFixtures)
    }
}
