import com.isycat.kotl.KotlInterpreter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.IntValue
import com.isycat.kotl.stdlib.CollectionsLibModule
import com.isycat.kotl.stdlib.TextLibModule
import com.isycat.kotl.stdlib.RangeLibModule
import kotlin.test.Test
import kotlin.test.assertEquals

class MultipleUsageTest {

    @Test
    fun reuseLibrary() {
        run {
            val interpreter = KotlInterpreter(
                filename = "<Test>",
                code = """
                    var i = 0
                    var sum = 0
                    while (++i <= 10) {
                        sum += i
                    }
                """.trimIndent(),
                executionEnvironment = ExecutionEnvironment().apply {
                    install(CollectionsLibModule())
                }
            )
            interpreter.eval()
            val symbolTable = interpreter.symbolTable()
            assertEquals(55, (symbolTable.findPropertyByDeclaredName("sum") as IntValue).value)
        }

        // continue to eval with a different env

        run {
            val interpreter = KotlInterpreter(
                filename = "<Test>",
                code = """
                    var i = 0
                    var sum = 0
                    while (++i <= 10) {
                        sum += i
                    }
                """.trimIndent(),
                executionEnvironment = ExecutionEnvironment().apply {
                    install(TextLibModule())
                    install(CollectionsLibModule())
                }
            )
            interpreter.eval()
            val symbolTable = interpreter.symbolTable()
            assertEquals(55, (symbolTable.findPropertyByDeclaredName("sum") as IntValue).value)
        }

        // continue to eval with a different env

        run {
            val interpreter = KotlInterpreter(
                filename = "<Test>",
                code = """
                    var sum = 0
                    for (i in (1..10)) {
                        sum += i
                    }
                """.trimIndent(),
                executionEnvironment = ExecutionEnvironment().apply {
                    install(CollectionsLibModule())
                    install(RangeLibModule())
                }
            )
            interpreter.eval()
            val symbolTable = interpreter.symbolTable()
            assertEquals(55, (symbolTable.findPropertyByDeclaredName("sum") as IntValue).value)
        }
    }
}
