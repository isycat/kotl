import com.isycat.kotl.error.EvaluateRuntimeException
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.stdlib.CoreLibModule
import com.isycat.kotl.stdlib.IOLibModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CoreTest {
    /** A run that the script's own exception, a Kotlin [className] where the script runs, ends. */
    private fun assertScriptThrows(className: String, message: String?, run: () -> Unit) {
        val thrown = assertFailsWith<EvaluateRuntimeException> { run() }
        assertEquals(className, thrown.error.externalExceptionClassName)
        assertEquals(message, thrown.error.message)
    }

    @Test
    fun error() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            var a = 0
            ++a
            error("too wide")
            ++a
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        assertScriptThrows("IllegalStateException", "too wide") { interpreter.eval() }
        assertEquals(1, (interpreter.symbolTable().findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun pairToList() {
        val console = StringBuilder()
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
            install(object : IOLibModule() {
                override fun outputToConsole(output: String) {
                    console.append(output)
                }
            })
        }
        val interpreter = interpreter("""
            var counter = 0
            val p: Pair<Int, Int> = Pair(3, 6)
            fun pairToList(p: Pair<Int, Int>): List<Int> {
                ++counter
                return p.toList()
            }
            for (e in pairToList(p)) {
                println(e)
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals("3\n6\n", console.toString())
        assertEquals(1, (symbolTable.findPropertyByDeclaredName("counter") as Int))
    }

    @Test
    fun repeat() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            var a = 0
            repeat(10) { a += it }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(45, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun doubleFiniteInfinite() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            val a = 3.14.isFinite()
            val b = 3.14.isInfinite()
            val c = 3.14.isNaN()
            val d = (1.0 / 0.0).isFinite()
            val e = (1.0 / 0.0).isInfinite()
            val f = (1.0 / 0.0).isNaN()
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("a") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("b") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("c") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("d") as Boolean))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("e") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("f") as Boolean))
    }

    @Test
    fun numberTypeConversions() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            val a = 3.14.toInt()
            val b = a.toLong()
            val c = b.toDouble()
            val d = a is Int
            val e = b is Long
            val f = c is Double
            val g = a is Double
            val h = b is Int
            val i = c is Long
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(3, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(3L, (symbolTable.findPropertyByDeclaredName("b") as Long))
        compareNumber(3.0, symbolTable.findPropertyByDeclaredName("c") as Double)
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("d") as Boolean))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("e") as Boolean))
        assertEquals(true, (symbolTable.findPropertyByDeclaredName("f") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("g") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("h") as Boolean))
        assertEquals(false, (symbolTable.findPropertyByDeclaredName("i") as Boolean))
    }

    @Test
    fun repeatTakeIf() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            var a = 0
            repeat(10) {
                a += it.takeIf { it % 2 == 1 } ?: 0
            }
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        interpreter.eval()
        val symbolTable = interpreter.symbolTable()
        assertEquals(1 + 3 + 5 + 7 + 9, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun check() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            var a = 0
            check(true)
            ++a
            check(true) { "error message" }
            ++a
            check(false)
            ++a
            check(false) { "error message" }
            ++a
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        assertScriptThrows("IllegalStateException", "Check failed.") { interpreter.eval() }
        val symbolTable = interpreter.symbolTable()
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun require() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            var a = 0
            require(true) { "error message" }
            ++a
            require(true)
            ++a
            require(false) { "error message" }
            ++a
            require(false)
            ++a
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        assertScriptThrows("IllegalArgumentException", "error message") { interpreter.eval() }
        val symbolTable = interpreter.symbolTable()
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }

    @Test
    fun checkNotNull() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            fun f(x: Int) = if (x > 0) x else null
            var a = 0
            val b = checkNotNull(f(123))
            ++a
            val c = checkNotNull(f(234)) { "error message" }
            ++a
            val d = checkNotNull(f(-999))
            ++a
            val e = checkNotNull(f(-9990)) { "error message" }
            ++a
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        assertScriptThrows("IllegalStateException", "Required value was null.") { interpreter.eval() }
        val symbolTable = interpreter.symbolTable()
        assertEquals(2, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(123, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(234, (symbolTable.findPropertyByDeclaredName("c") as Int))
    }

    @Test
    fun TODO() {
        val env = ExecutionEnvironment().apply {
            install(CoreLibModule())
        }
        val interpreter = interpreter("""
            var a = 0
            TODO()
            ++a
        """.trimIndent(), executionEnvironment = env, isDebug = true)
        assertScriptThrows("NotImplementedError", "An operation is not implemented.") { interpreter.eval() }
        val symbolTable = interpreter.symbolTable()
        assertEquals(0, (symbolTable.findPropertyByDeclaredName("a") as Int))
    }
}
