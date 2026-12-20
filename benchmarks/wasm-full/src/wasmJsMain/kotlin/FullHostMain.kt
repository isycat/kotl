import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules

fun main() {
    val env = ExecutionEnvironment(
        limits = ExecutionLimits(steps = 10_000, callDepth = 32),
    ).apply {
        install(AllStdLibModules(outputToConsoleFunction = {}))
    }
    val program = KotliteInterpreter(
        filename = "area.kts",
        code = "fun area(width: Int, height: Int) = width * height\narea(6, 7)",
        executionEnvironment = env,
    )
    val result = (program.eval() as IntValue).value
    check(result == 42) { "expected 42, got $result" }
    println("full-host-ok=$result")
}
