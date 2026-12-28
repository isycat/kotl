import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.stdlib.CollectionsLibModule
import com.isycat.kotl.stdlib.TextLibModule
import kotlin.test.Test
import kotlin.test.assertEquals

class StringLibTest {
    @Test
    fun someTextFunctions() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = "abaBabc"
            val b = a.replace("ba", "s", true)
            val c = b.substring(1, 3).uppercase()
            val d = '1'.isDigit()
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("assbc", (symbolTable.findPropertyByDeclaredName("b") as String))
        assertEquals("SS", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("d") as Boolean))
    }

    @Test
    fun someTextFunctionsWithDefaultValue() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = "abaBabc"
            val b = a.replace("ba", "s")
            val c = b.substring(2).uppercase()
            val d = '1'.isDigit()
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("asBabc", (symbolTable.findPropertyByDeclaredName("b") as String))
        assertEquals("BABC", (symbolTable.findPropertyByDeclaredName("c") as String))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("d") as Boolean))
    }

    @Test
    fun someTextFunctionsWithParameterNameSameAsExtensionProperty() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = "abaBabc"
            val b = a.replace("ba", "s")
            val c = b.substring(2).uppercase().padStart(length = 5)
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(" BABC", (symbolTable.findPropertyByDeclaredName("c") as String))
    }

    @Test
    fun someTextExtensionProperty() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = "abaBabc"
            val b = a.length
            val c = a.lastIndex
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(7, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(6, (symbolTable.findPropertyByDeclaredName("c") as Int))
    }

    @Test
    fun toInt() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = "1234"
            val b = a.toInt() + 123
            val c = "567".toInt() + 12
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(1357, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(579, (symbolTable.findPropertyByDeclaredName("c") as Int))
    }

    @Test
    fun toBoolean() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a: String? = null
            val b = a.toBoolean()
            val c = "true".toBoolean()
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("b") as Boolean))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("c") as Boolean))
    }

    @Test
    fun length() {
        val env = ExecutionEnvironment().apply {
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = "abcdef"
            val b = a.length
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(6, (symbolTable.findPropertyByDeclaredName("b") as Int))
    }

    @Test
    fun joinToString() {
        val env = ExecutionEnvironment().apply {
            install(CollectionsLibModule())
            install(TextLibModule())
        }
        val interpreter = interpreter("""
            val a = listOf("aBc", "de", "Fghi")
            val s = a
                .joinToString("|") { it }
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("aBc|de|Fghi", (symbolTable.findPropertyByDeclaredName("s") as String))
    }
}
