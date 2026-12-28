import com.isycat.kotl.KotlInterpreter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.ExecutionLimits

fun main() {
    val env = ExecutionEnvironment(
        limits = ExecutionLimits(steps = 10_000, callDepth = 32),
    )
    val program = KotlInterpreter(
        filename = "area.kts",
        code = "fun area(width: Int, height: Int) = width * height\narea(6, 7)",
        executionEnvironment = env,
    )
    val result = program.eval() as Int
    check(result == 42) { "expected 42, got $result" }
    println("minimal-host-ok=$result")
}
