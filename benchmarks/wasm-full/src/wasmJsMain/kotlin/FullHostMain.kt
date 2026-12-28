import com.isycat.kotl.KotlInterpreter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.ExecutionLimits
import com.isycat.kotl.model.IntValue
import com.isycat.kotl.stdlib.AllStdLibModules

fun main() {
    val env = ExecutionEnvironment(
        limits = ExecutionLimits(steps = 10_000, callDepth = 32),
    ).apply {
        install(AllStdLibModules(outputToConsoleFunction = {}))
    }
    val program = KotlInterpreter(
        filename = "area.kts",
        code = "fun area(width: Int, height: Int) = width * height\narea(6, 7)",
        executionEnvironment = env,
    )
    val result = (program.eval() as IntValue).value
    check(result == 42) { "expected 42, got $result" }
    println("full-host-ok=$result")
}
