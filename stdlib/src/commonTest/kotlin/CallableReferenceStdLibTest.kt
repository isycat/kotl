import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals

/** References passed to the standard library's generic collection functions. */
class CallableReferenceStdLibTest {
    @Test
    fun referencesAsTransformsAndPredicates() {
        val table = KotliteInterpreter(
            filename = "<Test>",
            code = """
                fun twice(x: Int): Int = x * 2
                fun isEven(x: Int): Boolean = x % 2 == 0
                val doubled = listOf(1, 2, 3).map(::twice).joinToString(",")
                val evens = (1..6).filter(::isEven).joinToString(",")
                val lengths = listOf("a", "bcd", "ef").map(String::length).joinToString(",")
            """.trimIndent(),
            executionEnvironment = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) },
        ).also { it.eval() }.symbolTable()
        fun text(name: String) = (table.findPropertyByDeclaredName(name) as StringValue).value
        assertEquals("2,4,6", text("doubled"))
        assertEquals("2,4,6", text("evens"))
        assertEquals("1,3,2", text("lengths"))
    }
}
