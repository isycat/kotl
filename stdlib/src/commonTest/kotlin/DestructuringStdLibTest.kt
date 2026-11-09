import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals

/** Destructuring the standard library's values: lists, map entries and indexed values, and a list's indices. */
class DestructuringStdLibTest {
    private fun run(code: String) = KotliteInterpreter(
        filename = "<Test>",
        code = code,
        executionEnvironment = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) },
    ).also { it.eval() }.symbolTable()

    @Test
    fun listsMapEntriesAndIndexedValues() {
        val table = run(
            """
            val (a, b, _, d) = listOf(1, 2, 3, 4, 5)
            var keys = ""
            var sum = 0
            for ((k, v) in mapOf("x" to 1, "y" to 2)) {
                keys += k
                sum += v
            }
            val weighted = listOf(10, 20, 30).withIndex().map { (i, x) -> i * x }.fold(0) { acc, it -> acc + it }
            var lastIndex = 0
            for (i in listOf(7, 8, 9).indices) { lastIndex = i }
            val pairs = listOf(1 to "one", 2 to "two").map { (n, word) -> word + n }.joinToString(",")
            """.trimIndent(),
        )
        fun int(name: String) = (table.findPropertyByDeclaredName(name) as IntValue).value
        assertEquals(listOf(1, 2, 4), listOf(int("a"), int("b"), int("d")))
        assertEquals("xy", (table.findPropertyByDeclaredName("keys") as StringValue).value)
        assertEquals(3, int("sum"))
        assertEquals(20 + 60, int("weighted"))
        assertEquals(2, int("lastIndex"))
        assertEquals("one1,two2", (table.findPropertyByDeclaredName("pairs") as StringValue).value)
    }
}
