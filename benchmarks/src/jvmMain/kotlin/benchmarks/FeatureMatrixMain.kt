package benchmarks

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrLoweringException
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrVerificationException
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11EmitOptions
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11Emitter
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.Yaml12Writer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.YamlVal
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CORE_REGISTRY_ID
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FeatureRegistry
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.io.File

/**
 * Executable conformance fixture driving one `core-1` row of the generated feature matrix.
 * Every fixture must produce [expectedInt] when executed in `:interpreter`, and is compiled
 * through `:compiler` + Phase 6 storage verifier + `:compiler-embedded` C11 emitter to determine
 * truthful firmware status (or exact unsupported-target diagnostic code).
 */
data class FeatureConformanceFixture(
    val featureId: String,
    val title: String,
    val modules: List<ModuleUnit>,
    val entryExpression: String = "main()",
    val expectedInt: Int,
    val expectEmittedFeature: Boolean = true,
) {
    val fixtureId: String get() = "$CORE_REGISTRY_ID/$featureId"
}

data class FeatureMatrixRow(
    val featureId: String,
    val fixtureId: String,
    val baseline: Boolean,
    val semanticRevision: Int,
    val implies: List<String>,
    val title: String,
    val interpreterStatus: String,
    val interpreterResult: Int,
    val emittedInRequirements: Boolean,
    val firmwareStatus: String,
    val firmwareDiagnostic: String?,
)

object FeatureMatrixGenerator {

    private fun singleModule(code: String): List<ModuleUnit> = listOf(
        ModuleUnit(
            moduleId = "fixture",
            sources = listOf(SourceUnit("Fixture.kt", code.trimIndent() + "\n")),
        ),
    )

    val fixtures: List<FeatureConformanceFixture> = listOf(
        // --- Baseline (6) ---
        FeatureConformanceFixture(
            featureId = "baseline.int",
            title = "32-bit signed Int arithmetic and comparisons",
            modules = singleModule("fun main(): Int = (20 + 25) - 3"),
            expectedInt = 42,
            expectEmittedFeature = false,
        ),
        FeatureConformanceFixture(
            featureId = "baseline.boolean",
            title = "Boolean literals, comparisons, and short-circuit logic",
            modules = singleModule("fun main(): Int = if ((true && !false) || false) 42 else 0"),
            expectedInt = 42,
            expectEmittedFeature = false,
        ),
        FeatureConformanceFixture(
            featureId = "baseline.control-flow",
            title = "If/else expressions and statements",
            modules = singleModule("fun main(): Int { val x = 7; return if (x > 5) x * 6 else 0 }"),
            expectedInt = 42,
            expectEmittedFeature = false,
        ),
        FeatureConformanceFixture(
            featureId = "baseline.functions",
            title = "Direct top-level functions and calls",
            modules = singleModule("fun mul(a: Int, b: Int): Int = a * b\nfun main(): Int = mul(6, 7)"),
            expectedInt = 42,
            expectEmittedFeature = false,
        ),
        FeatureConformanceFixture(
            featureId = "baseline.locals",
            title = "Immutable val and mutable var local bindings",
            modules = singleModule("fun main(): Int { val a = 40; var b = 1; b += 1; return a + b }"),
            expectedInt = 42,
            expectEmittedFeature = false,
        ),
        FeatureConformanceFixture(
            featureId = "baseline.loops",
            title = "While, do-while, and bounded for loops",
            modules = singleModule("fun main(): Int { var s = 0; var i = 1; while (i <= 9) { s += i; i++ }; return s - 3 }"),
            expectedInt = 42,
            expectEmittedFeature = false,
        ),

        // --- Types (19) ---
        FeatureConformanceFixture(
            featureId = "types.byte",
            title = "Signed 8-bit Byte type and conversions",
            modules = singleModule("fun main(): Int { val b: Byte = 42; return b.toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.short",
            title = "Signed 16-bit Short type and conversions",
            modules = singleModule("fun main(): Int { val s: Short = 42; return s.toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.long",
            title = "Signed 64-bit Long literals and arithmetic",
            modules = singleModule("fun main(): Int { val x: Long = 100L - 58L; return if (x == 42L) 42 else 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.float",
            title = "32-bit IEEE 754 Float literals and arithmetic",
            modules = singleModule("fun main(): Int { val f: Float = 21.0f * 2.0f; return f.toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.double",
            title = "64-bit IEEE 754 Double literals and arithmetic",
            modules = singleModule("fun main(): Int { val d: Double = 21.0 * 2.0; return d.toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.char",
            title = "16-bit Char literals and code points",
            modules = singleModule("fun main(): Int { val c: Char = '*'; return c.code }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.string",
            title = "String literals, UTF-16 length, and equality",
            modules = singleModule("fun main(): Int { val s: String = \"kotl\"; return if (s == \"kotl\") s.length * 10 + 2 else 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.ubyte",
            title = "Unsigned 8-bit UByte type",
            modules = singleModule("fun main(): Int { val b: UByte = 42u; return b.toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.ushort",
            title = "Unsigned 16-bit UShort type",
            modules = singleModule("fun main(): Int { val s: UShort = 42u; return s.toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.uint",
            title = "Unsigned 32-bit UInt literals and arithmetic",
            modules = singleModule("fun main(): Int { val x: UInt = 40u + 2u; return if (x == 42u) 42 else 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.ulong",
            title = "Unsigned 64-bit ULong literals and arithmetic",
            modules = singleModule("fun main(): Int { val x: ULong = 40uL + 2uL; return if (x == 42uL) 42 else 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.nullable",
            title = "Nullable types, safe calls, and Elvis operator",
            modules = singleModule("fun maybe(flag: Boolean): Int? = if (flag) 42 else null\nfun main(): Int = (maybe(false) ?: maybe(true)) ?: 0"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.generics",
            title = "Generic functions and specialized instantiations",
            modules = singleModule("fun <T> pick(cond: Boolean, a: T, b: T): T = if (cond) a else b\nfun main(): Int = pick<Int>(true, 42, 0)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.function-types",
            title = "Function types and higher-order parameters",
            modules = singleModule("fun apply(x: Int, f: (Int) -> Int): Int = f(x)\nfun main(): Int = apply(21) { it * 2 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.array",
            title = "Generic boxed Array<T> storage",
            modules = singleModule("fun main(): Int { val a: Array<Int> = arrayOf(20, 22); return a[0] + a[1] }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.primitive-array",
            title = "Primitive array families (e.g. LongArray/ShortArray)",
            modules = singleModule("fun main(): Int { val a: LongArray = longArrayOf(20L, 22L); return (a[0] + a[1]).toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.int-array",
            title = "Native IntArray allocation, indexing, and size",
            modules = singleModule("fun main(): Int { val a = IntArray(2); a[0] = 20; a[1] = 22; return a[0] + a[1] }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.byte-array",
            title = "ByteArray storage and indexed access",
            modules = singleModule("fun main(): Int { val b = ByteArray(2); b[0] = 20.toByte(); b[1] = 22.toByte(); return b[0].toInt() + b[1].toInt() }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "types.unsigned-array",
            title = "Unsigned array families (UByteArray..ULongArray)",
            modules = singleModule("fun main(): Int { val a: UIntArray = uintArrayOf(20u, 22u); return (a[0] + a[1]).toInt() }"),
            expectedInt = 42,
        ),

        // --- Syntax (28) ---
        FeatureConformanceFixture(
            featureId = "syntax.hex-literal",
            title = "Hexadecimal integer literals (0x...)",
            modules = singleModule("fun main(): Int = 0x2A"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.binary-literal",
            title = "Binary integer literals (0b...)",
            modules = singleModule("fun main(): Int = 0b101010"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.destructuring",
            title = "Destructuring declarations via componentN()",
            modules = singleModule("data class Pt(val x: Int, val y: Int)\nfun main(): Int { val (a, b) = Pt(20, 22); return a + b }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.when",
            title = "When expressions and exhaustive branch checking",
            modules = singleModule("fun main(): Int { val x = 2; return when (x) { 1 -> 10; 2 -> 42; else -> 0 } }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.try-catch",
            title = "Try/catch/finally exception handling",
            modules = singleModule("fun main(): Int = try { throw Exception(\"e\") } catch (e: Exception) { 42 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.string-template",
            title = "String templates and bounded formatting",
            modules = singleModule("fun main(): Int { val n = 42; val s = \"v=${'$'}n\"; return if (s == \"v=42\") 42 else 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.labels",
            title = "Labelled loops (break@label / continue@label)",
            modules = singleModule("fun main(): Int { var s = 0; outer@ for (i in 1..10) { for (j in 1..10) { s += 1; if (s == 42) break@outer } }; return s }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.const-val",
            title = "Compile-time constant properties (const val)",
            modules = singleModule("const val ANSWER: Int = 40 + 2\nfun main(): Int = ANSWER"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.typealias",
            title = "Top-level and generic type aliases",
            modules = singleModule("typealias Score = Int\nfun main(): Int { val s: Score = 42; return s }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.delegation",
            title = "Delegated properties (by lazy / custom delegates)",
            modules = singleModule("fun main(): Int { val x: Int by lazy { 42 }; return x }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.class",
            title = "User-defined classes, properties, and methods",
            modules = singleModule("class Counter(var n: Int) { fun add(d: Int) { n += d } }\nfun main(): Int { val c = Counter(40); c.add(2); return c.n }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.data-class",
            title = "Data classes with copy, componentN, and structural equality",
            modules = singleModule("data class Vec(val x: Int, val y: Int)\nfun main(): Int { val a = Vec(20, 22); val b = Vec(20, 22); return if (a == b) a.x + a.y else 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.sealed-class",
            title = "Sealed class hierarchies and exhaustive when",
            modules = singleModule("sealed class Expr\nclass Num(val v: Int) : Expr()\nclass Zero : Expr()\nfun eval(e: Expr): Int = when (e) { is Num -> e.v; is Zero -> 0 }\nfun main(): Int = eval(Num(42))"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.enum-class",
            title = "Enum classes with entries and exhaustive when",
            modules = singleModule("enum class Mode { A, B }\nfun score(m: Mode): Int = when (m) { Mode.A -> 10; Mode.B -> 42 }\nfun main(): Int = score(Mode.B)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.value-class",
            title = "Single-property value classes with structural equality",
            modules = singleModule("value class Meter(val m: Int)\nfun main(): Int { val a = Meter(42); return a.m }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.secondary-constructor",
            title = "Secondary constructors with this()/super() delegation",
            modules = singleModule("class Box(val v: Int) { constructor(a: Int, b: Int) : this(a + b) }\nfun main(): Int = Box(20, 22).v"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.object",
            title = "Singleton object declarations",
            modules = singleModule("object Cfg { val k: Int = 42 }\nfun main(): Int = Cfg.k"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.companion-object",
            title = "Companion objects inside classes",
            modules = singleModule("class Holder { companion object { val v: Int = 42 } }\nfun main(): Int = Holder.v"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.interface",
            title = "Interfaces with abstract and default members",
            modules = singleModule("interface Source { fun read(): Int = 42 }\nclass Impl : Source\nfun main(): Int = Impl().read()"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.fun-interface",
            title = "Functional interfaces (SAM conversion)",
            modules = singleModule("fun interface Op { fun apply(x: Int): Int }\nfun main(): Int { val dbl = Op { it * 2 }; return dbl.apply(21) }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.extension-function",
            title = "Direct top-level extension functions",
            modules = singleModule("fun Int.twice(): Int = this * 2\nfun main(): Int = 21.twice()"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.extension-property",
            title = "Top-level extension properties",
            modules = singleModule("val Int.twice: Int get() = this * 2\nfun main(): Int = 21.twice"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.default-arguments",
            title = "Default parameter values",
            modules = singleModule("fun add(a: Int, b: Int = 2): Int = a + b\nfun main(): Int = add(40)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.named-arguments",
            title = "Named call arguments in arbitrary order",
            modules = singleModule("fun sub(a: Int, b: Int): Int = a - b\nfun main(): Int = sub(b = 8, a = 50)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.vararg",
            title = "Variable-length vararg parameters",
            modules = singleModule("fun sumAll(vararg xs: Int): Int { var s = 0; for (x in xs) s += x; return s }\nfun main(): Int = sumAll(10, 12, 20)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.spread",
            title = "Spread operator (*) unpacking arrays into vararg",
            modules = singleModule("fun sumAll(vararg xs: Int): Int { var s = 0; for (x in xs) s += x; return s }\nfun main(): Int { val a = intArrayOf(10, 20); return sumAll(12, *a) }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.packages-imports",
            title = "Multi-file packages, imports, and import aliases",
            modules = listOf(
                ModuleUnit(
                    moduleId = "lib",
                    sources = listOf(SourceUnit("math/Ops.kt", "package math\nfun base(): Int = 40\n")),
                ),
                ModuleUnit(
                    moduleId = "app",
                    dependencies = listOf("lib"),
                    sources = listOf(SourceUnit("app/Main.kt", "package app\nimport math.base as b\nfun main(): Int = b() + 2\n")),
                ),
            ),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "syntax.visibility",
            title = "Public, internal, private, and protected visibility enforcement",
            modules = singleModule("private fun secret(): Int = 42\nfun main(): Int = secret()"),
            expectedInt = 42,
        ),

        // --- Calls (11) ---
        FeatureConformanceFixture(
            featureId = "calls.lambda",
            title = "Non-capturing lambda expressions",
            modules = singleModule("fun runOp(x: Int, f: (Int) -> Int): Int = f(x)\nfun main(): Int = runOp(21) { it * 2 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.capturing-lambda",
            title = "Capturing lambdas sharing mutable locals",
            modules = singleModule("fun runOnce(f: () -> Unit) { f() }\nfun main(): Int { var acc = 40; runOnce { acc += 2 }; return acc }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.callable-reference",
            title = "Unbound, bound, constructor, and overloaded callable references",
            modules = singleModule("fun dbl(x: Int): Int = x * 2\nfun runOp(x: Int, f: (Int) -> Int): Int = f(x)\nfun main(): Int = runOp(21, ::dbl)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.operator-overloading",
            title = "User-defined operator functions (+, -, *, compareTo, get/set)",
            modules = singleModule("data class Vec(val x: Int) { operator fun plus(o: Vec): Vec = Vec(x + o.x) }\nfun main(): Int = (Vec(20) + Vec(22)).x"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.operator-invoke",
            title = "Callable instances via operator fun invoke",
            modules = singleModule("class Adder(val k: Int) { operator fun invoke(x: Int): Int = x + k }\nfun main(): Int { val a = Adder(2); return a(40) }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.infix",
            title = "Infix function calls",
            modules = singleModule("infix fun Int.plusTwice(x: Int): Int = this + x * 2\nfun main(): Int = 2 plusTwice 20"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.bitwise",
            title = "Bitwise operations (and, or, xor, inv)",
            modules = singleModule("fun main(): Int = (0x3F and 0x2A) xor 0"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.shifts",
            title = "Bit shift operations (shl, shr, ushr)",
            modules = singleModule("fun main(): Int = (21 shl 1) ushr 0"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.recursion",
            title = "Direct and mutual recursion",
            modules = singleModule("fun sum(n: Int): Int = if (n <= 0) 0 else n + sum(n - 1)\nfun main(): Int = sum(9) - 3"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.tailrec",
            title = "Tail-recursive functions transformed to constant-stack loops",
            modules = singleModule("tailrec fun sum(n: Int, acc: Int): Int = if (n <= 0) acc else sum(n - 1, acc + n)\nfun main(): Int = sum(9, -3)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "calls.inline",
            title = "Inline functions with non-local return, crossinline, noinline, reified",
            modules = singleModule("inline fun runIt(block: () -> Int): Int = block()\nfun main(): Int = runIt { return 42 }"),
            expectedInt = 42,
        ),

        // --- Checks (4) ---
        FeatureConformanceFixture(
            featureId = "checks.smart-cast",
            title = "Flow-sensitive null and type smart casts",
            modules = singleModule("fun f(x: Int?): Int = if (x != null) x + 2 else 0\nfun main(): Int = f(40)"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "checks.type-cast",
            title = "Checked (as) and safe (as?) type casts",
            modules = singleModule("fun main(): Int { val x: Any = 42; return (x as? Int) ?: 0 }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "checks.null-assertion",
            title = "Not-null assertion operator (!!)",
            modules = singleModule("fun maybe(): Int? = 42\nfun main(): Int = maybe()!!"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "checks.identity-equality",
            title = "Referential identity equality (=== / !==)",
            modules = singleModule("class Box(val v: Int)\nfun main(): Int { val a = Box(42); val b = a; return if (a === b) a.v else 0 }"),
            expectedInt = 42,
        ),

        // --- Extreme Memory Management / XMM (3) ---
        FeatureConformanceFixture(
            featureId = "memory.reclaim",
            title = "Explicit scoped allocation lifetime boundary (reclaim { })",
            modules = singleModule("fun main(): Int = reclaim { val a = IntArray(2); a[0] = 20; a[1] = 22; a[0] + a[1] }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "memory.borrow",
            title = "Temporary non-escaping borrow access (borrow(v) { })",
            modules = singleModule("fun main(): Int { val a = IntArray(2); a[0] = 20; a[1] = 22; return borrow(a) { it[0] + it[1] } }"),
            expectedInt = 42,
        ),
        FeatureConformanceFixture(
            featureId = "memory.surrender",
            title = "Explicit ownership transfer (surrender(v) and surrender(v) { })",
            modules = singleModule("fun sumPair(a: IntArray): Int = a[0] + a[1]\nfun main(): Int { val a = IntArray(2); a[0] = 20; a[1] = 22; val moved = surrender(a); return surrender(moved) { sumPair(it) } }"),
            expectedInt = 42,
        ),
    )

    fun evaluateAll(): List<FeatureMatrixRow> {
        val registry = FeatureRegistry.CORE_1
        val registryIds = registry.descriptors.map { it.id }.toSet()
        val fixtureIds = fixtures.map { it.featureId }.toSet()
        require(registryIds == fixtureIds) {
            "Feature matrix fixtures must match core-1 registry 1:1. " +
                "Missing=${registryIds - fixtureIds}, Extra=${fixtureIds - registryIds}"
        }

        val fixtureById = fixtures.associateBy { it.featureId }
        val rows = ArrayList<FeatureMatrixRow>(registry.descriptors.size)

        for (desc in registry.descriptors) {
            val fix = fixtureById.getValue(desc.id)
            val env = ExecutionEnvironment.sandboxed {
                install(AllStdLibModules())
            }
            val view = KotlFrontendV1.checkModules(fix.modules, env, entryExpression = fix.entryExpression)
            val interp = KotlFrontendV1.createModuleInterpreter(fix.modules, env, entryExpression = fix.entryExpression)
            val actual = (interp.eval() as IntValue).value
            check(actual == fix.expectedInt) {
                "Interpreter conformance fixture '${fix.fixtureId}' returned $actual, expected ${fix.expectedInt}"
            }

            val emitted = desc.id in view.requirements.features
            if (fix.expectEmittedFeature) {
                check(emitted) {
                    "Feature '${desc.id}' was not emitted in CheckedProgramView.requirements.features " +
                        "(got ${view.requirements.features}) for fixture '${fix.fixtureId}'"
                }
            }

            // Evaluate Firmware (RP2040 strict no-float C11 + Phase 6 StorageAnalyzer + StoragePlanValidator)
            val (fwStatus, fwDiag) = evaluateFirmware(fix)

            rows += FeatureMatrixRow(
                featureId = desc.id,
                fixtureId = fix.fixtureId,
                baseline = desc.baseline,
                semanticRevision = desc.semanticRevision,
                implies = desc.implies.sorted(),
                title = fix.title,
                interpreterStatus = "supported",
                interpreterResult = actual,
                emittedInRequirements = emitted,
                firmwareStatus = fwStatus,
                firmwareDiagnostic = fwDiag,
            )
        }
        return rows
    }

    private fun evaluateFirmware(fix: FeatureConformanceFixture): Pair<String, String?> {
        val env = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules())
        }
        val config = LoweringConfig(
            entryFunctionName = "main",
            allowFloatingPoint = false,
            pruneUnreachableBeforeLowering = true,
            profile = LoweringProfile.PHASE7_IDIOMATIC,
        )
        val budgets = StorageBudgetConfig(
            targetProfileId = "rp2040-tier1-strict",
            compilerFlags = listOf("-std=c11", "-Os", "-mcpu=cortex-m0plus"),
        )
        return try {
            val graph = KotlFrontendV1.exportModuleGraph(fix.modules, env, entryExpression = fix.entryExpression)
            val compiled = KotlCompilerPipeline.compile(graph, config)
            val ir = compiled.module
            val analysis = StorageAnalyzer.analyze(
                module = ir,
                budgets = budgets,
            )
            if (!analysis.passed || analysis.plan == null) {
                val first = analysis.diagnostics.firstOrNull()
                return "unsupported" to (first?.let { "${it.code}: ${it.summary}" } ?: "KOTL-XMM: storage verification failed")
            }
            val validation = StoragePlanValidator.validate(
                module = ir,
                plan = analysis.plan!!,
                budgets = budgets,
            )
            if (!validation.passed) {
                val first = validation.diagnostics.firstOrNull()
                return "unsupported" to (first?.let { "${it.code}: ${it.summary}" } ?: "KOTL-XMM: plan validation failed")
            }
            C11Emitter.emit(compiled, C11EmitOptions(unitName = "fixture_unit"))
            "supported" to null
        } catch (e: IrLoweringException) {
            val first = e.errors.firstOrNull()
            "unsupported" to (first?.let { "${it.code}: ${it.reason}" } ?: "KOTL-IR: ${e.message}")
        } catch (e: IrVerificationException) {
            val first = e.errors.firstOrNull()
            "unsupported" to (first?.let { "${it.code}: ${it.message}" } ?: "KOTL-IRV: ${e.message}")
        } catch (e: Throwable) {
            "unsupported" to "KOTL-FW-ERROR: ${e::class.simpleName}: ${e.message}"
        }
    }

    fun renderYaml(rows: List<FeatureMatrixRow>): String {
        val interpreterSupported = rows.count { it.interpreterStatus == "supported" }
        val firmwareSupported = rows.count { it.firmwareStatus == "supported" }
        val firmwareUnsupported = rows.size - firmwareSupported

        val root = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "registry" to YamlVal.Str(CORE_REGISTRY_ID),
            "generator" to YamlVal.Str("benchmarks.FeatureMatrixGenerator"),
            "firmwareProfile" to YamlVal.Str("rp2040-tier1-strict-no-float"),
            "summary" to YamlVal.Map.of(
                "totalFeatures" to YamlVal.Num(rows.size.toLong()),
                "interpreterSupported" to YamlVal.Num(interpreterSupported.toLong()),
                "firmwareSupported" to YamlVal.Num(firmwareSupported.toLong()),
                "firmwareUnsupportedWithDiagnostic" to YamlVal.Num(firmwareUnsupported.toLong()),
            ),
            "features" to YamlVal.Seq(
                rows.map { r ->
                    YamlVal.Map.of(
                        "id" to YamlVal.Str(r.featureId),
                        "fixtureId" to YamlVal.Str(r.fixtureId),
                        "baseline" to YamlVal.Bool(r.baseline),
                        "semanticRevision" to YamlVal.Num(r.semanticRevision.toLong()),
                        "implies" to YamlVal.Seq(r.implies.map { YamlVal.Str(it) }),
                        "title" to YamlVal.Str(r.title),
                        "interpreter" to YamlVal.Map.of(
                            "status" to YamlVal.Str(r.interpreterStatus),
                            "verifiedResult" to YamlVal.Num(r.interpreterResult.toLong()),
                            "emittedInRequirements" to YamlVal.Bool(r.emittedInRequirements),
                        ),
                        "firmware" to YamlVal.Map.of(
                            "status" to YamlVal.Str(r.firmwareStatus),
                            "diagnostic" to YamlVal.Str(r.firmwareDiagnostic ?: "none"),
                        ),
                    )
                },
            ),
        )
        return Yaml12Writer.emit(root)
    }

    fun renderMarkdown(rows: List<FeatureMatrixRow>): String = buildString {
        val interpCount = rows.count { it.interpreterStatus == "supported" }
        val fwCount = rows.count { it.firmwareStatus == "supported" }
        val fwUnsup = rows.size - fwCount

        append("# Kotl Generated Language Feature Matrix (`$CORE_REGISTRY_ID`)\n\n")
        append("Generated automatically from **${rows.size}** executable conformance fixtures (`./gradlew :benchmarks:generateFeatureMatrix`) and verified against drift by `:benchmarks:jvmTest` (`FeatureMatrixTest`).\n\n")
        append("- **Interpreter (`:interpreter` + `:stdlib`)**: **$interpCount / ${rows.size}** supported (every fixture parsed, type-checked, requirement-verified, and executed).\n")
        append("- **Firmware (`:compiler` + Phase 6 `KOTL-XMM` verifier + `:compiler-embedded` C11, strict no-float profile shared across RP2040, RP2350 Arm, and ESP32-C3; per-board intrinsics and evidence scopes defined in `:board-pico` / `:board-esp32`)**: **$fwCount / ${rows.size}** supported; **$fwUnsup / ${rows.size}** rejected with explicit target diagnostics.\n")
        append("- **Invariant**: Every firmware-supported feature is also supported by the interpreter (zero compiler-exclusive features).\n\n")
        append("| Feature ID | Baseline | Fixture | Interpreter | Firmware (No-Float C11) | Firmware Diagnostic / Note |\n")
        append("|---|---|---|---|---|---|\n")
        for (r in rows) {
            val base = if (r.baseline) "yes" else "no"
            val fwBadge = if (r.firmwareStatus == "supported") "supported" else "unsupported"
            val note = (r.firmwareDiagnostic ?: "Verified IR + storage plan + freestanding C11")
                .replace("|", "\\|")
                .replace("\n", " ")
            append("| `${r.featureId}` | $base | `${r.fixtureId}` | ${r.interpreterStatus} | $fwBadge | $note |\n")
        }
    }
}

fun main(args: Array<String>) {
    require(args.size == 2) { "Usage: FeatureMatrixMain <yamlOutPath> <mdOutPath>" }
    val rows = FeatureMatrixGenerator.evaluateAll()
    val yaml = FeatureMatrixGenerator.renderYaml(rows)
    val md = FeatureMatrixGenerator.renderMarkdown(rows)

    val yamlFile = File(args[0])
    yamlFile.parentFile?.mkdirs()
    yamlFile.writeBytes(yaml.toByteArray(Charsets.UTF_8))

    val mdFile = File(args[1])
    mdFile.parentFile?.mkdirs()
    mdFile.writeBytes(md.toByteArray(Charsets.UTF_8))

    val interpCount = rows.count { it.interpreterStatus == "supported" }
    val fwCount = rows.count { it.firmwareStatus == "supported" }
    println("Generated feature matrix: total=${rows.size}, interpreter=$interpCount, firmware=$fwCount -> ${yamlFile.path}, ${mdFile.path}")
}
