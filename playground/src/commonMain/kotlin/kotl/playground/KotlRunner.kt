package kotl.playground

import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.time.TimeSource

/** Result of executing a kotl script in the browser playground. */
data class KotlRunResult(
    val output: String,
    val error: String? = null,
    val elapsedMillis: Long = 0L,
)

object KotlRunner {
    const val DEFAULT_CODE = """// Live kotl — runs right in your browser (Kotlin/Wasm)
fun greet(name: String, count: Int = 1): String =
    "Hello, ${'$'}name!" + if (count > 1) " (x${'$'}count)" else ""

val names = listOf("kotl", "dittoCODE", "WebAssembly")
for (i in 0..<names.size) {
    println(greet(names[i], i + 1))
}
val squares = (1..5).map { it * it }
println("Squares: ${'$'}{squares.joinToString(", ")}")
"""

    private const val MAX_OUTPUT_CHARS = 65_536
    private val LIMITS = ExecutionLimits(steps = 200_000L, callDepth = 64)

    // Pre-register the standard library once and fork per-program environments with forProgram() so repeat runs are fast.
    private var sink: (String) -> Unit = {}
    private val baseEnvironment: ExecutionEnvironment by lazy {
        ExecutionEnvironment(limits = LIMITS).apply {
            install(AllStdLibModules { chunk -> sink(chunk) })
        }
    }

    /**
     * Builds the standard library and runs the sample once, unseen, so the first run a visitor starts is as fast as the
     * later ones: neither the library nor the browser's first compilation of the interpreter is left for it.
     */
    fun prepare() {
        run(DEFAULT_CODE)
    }

    fun run(code: String, filename: String = "hello.kotl"): KotlRunResult {
        val out = StringBuilder()
        var truncated = false
        val started = TimeSource.Monotonic.markNow()
        sink = { chunk ->
            if (!truncated) {
                if (out.length + chunk.length > MAX_OUTPUT_CHARS) {
                    out.append(chunk.substring(0, (MAX_OUTPUT_CHARS - out.length).coerceAtLeast(0)))
                    out.append("\n… (output truncated at 64 KB)")
                    truncated = true
                } else {
                    out.append(chunk)
                }
            }
        }
        return try {
            val env = baseEnvironment.forProgram()
            KotliteInterpreter(filename = filename, code = code, executionEnvironment = env).eval()
            KotlRunResult(
                output = out.toString(),
                error = null,
                elapsedMillis = started.elapsedNow().inWholeMilliseconds,
            )
        } catch (failure: Throwable) {
            KotlRunResult(
                output = out.toString(),
                error = failure.message?.takeIf { it.isNotBlank() } ?: (failure::class.simpleName ?: "Error"),
                elapsedMillis = started.elapsedNow().inWholeMilliseconds,
            )
        } finally {
            sink = {}
        }
    }
}
