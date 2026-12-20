package corpus

import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue

/**
 * A reusable behavior fixture describing a Kotl program, its host environment, inputs, execution limits,
 * and expected outcomes (values, errors with source positions, and observable host events).
 *
 * Shared across JVM, Wasm/d8, and Native interpreter test runs, and structured for reuse by future
 * compiler differential test suites.
 */
data class BehaviorFixture(
    val id: String,
    val category: String,
    val filename: String = "$id.kts",
    val source: String,
    val environment: FixtureEnvironment = FixtureEnvironment.BaseOnly,
    val limits: ExecutionLimits = ExecutionLimits.NONE,
    val runs: List<FixtureRun>,
) {
    /** Deterministic 64-bit FNV-1a hex checksum of [source] UTF-8 bytes for portable fixture identity. */
    val sourceChecksum: String
        get() = fnv1a64Hex(source)
}

/** How the host environment and allowed symbol surface are prepared for a fixture. */
sealed interface FixtureEnvironment {
    data object BaseOnly : FixtureEnvironment
    data object AllStdlib : FixtureEnvironment

    /** Declarative filtered environment inspectable by both interpreter and compiler test harnesses. */
    data class Filtered(
        val installAllStdlib: Boolean = true,
        val deniedClasses: Set<String> = emptySet(),
        val deniedFunctionTypeSubstrings: Set<String> = emptySet(),
        val deniedFunctionNames: Set<String> = emptySet(),
    ) : FixtureEnvironment

    /**
     * Custom host environment builder receiving the configured [ExecutionLimits] and an [eventSink]
     * where host bindings record observable events in execution order.
     */
    class Custom(
        val description: String,
        val build: (limits: ExecutionLimits, eventSink: MutableList<String>) -> ExecutionEnvironment,
    ) : FixtureEnvironment
}

/** One execution of a [BehaviorFixture], optionally reusing the analyzed AST with literal overrides or switching programs on a shared library. */
data class FixtureRun(
    val label: String = "default",
    /** Optional alternate source to analyze via `baseEnv.forProgram(...)` and run on the shared `Interpreter` via `reset(ast, env)`. */
    val switchSource: String? = null,
    val literalOverrides: Map<Int, Number> = emptyMap(),
    val useReset: Boolean = false,
    val programGlobals: List<GlobalProperty> = emptyList(),
    /** Optional source text representing the same edit for cold parse+analyze+eval equivalence checking. */
    val coldEquivalentSource: String? = null,
    val expected: ExpectedOutcome,
)

/** Expected value(s), observable events, or failure for a single [FixtureRun]. */
sealed interface ExpectedOutcome {
    data class Success(
        val scriptResult: ExpectedValue? = null,
        val properties: Map<String, ExpectedValue> = emptyMap(),
        val events: List<String>? = null,
        val literalsRead: Set<Int>? = null,
        val literalPositions: Set<Int>? = null,
    ) : ExpectedOutcome

    data class Failure(
        val kind: FailureKind,
        val messageContains: String? = null,
        val positionIndex: Int? = null,
        val positionLine: Int? = null,
        val positionCol: Int? = null,
        val runtimeErrorName: String? = null,
        val requireNonEmptyStacktrace: Boolean = false,
        val eventsBeforeFailure: List<String>? = null,
    ) : ExpectedOutcome
}

enum class FailureKind {
    Parse,
    Semantic,
    ExecutionLimit,
    Runtime,
}

/** Portable representation of expected Kotl runtime values, including literal provenance and exact definitions. */
sealed interface ExpectedValue {
    data class ByteVal(val value: Byte) : ExpectedValue
    data class CharVal(val value: Char) : ExpectedValue
    data class IntVal(val value: Int, val literalIndex: Int? = null) : ExpectedValue
    data class LongVal(val value: Long, val literalIndex: Int? = null) : ExpectedValue
    data class DoubleVal(
        val value: Double,
        val tolerance: Double = 1e-9,
        val literalIndex: Int? = null,
        val definition: Any? = UncheckedDefinition,
        val exactNegativeZero: Boolean = false,
    ) : ExpectedValue
    data class BoolVal(val value: Boolean) : ExpectedValue
    data class StringVal(val value: String) : ExpectedValue
    data object UnitVal : ExpectedValue
    data object NullVal : ExpectedValue

    /** Custom predicate for structured/host-specific assertions. */
    class Custom(val description: String, val check: (RuntimeValue) -> Unit) : ExpectedValue

    data object UncheckedDefinition
}

internal fun fnv1a64Hex(text: String): String {
    var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325UL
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
