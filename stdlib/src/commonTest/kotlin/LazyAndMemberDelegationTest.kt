import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** `lazy { ... }`, at the top level and in a class, and a class's own delegated properties. */
class LazyAndMemberDelegationTest {
    private fun ints(code: String, vararg names: String): List<Int> {
        val table = KotliteInterpreter(
            filename = "<Test>",
            code = code.trimIndent(),
            executionEnvironment = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) },
        ).also { it.eval() }.symbolTable()
        return names.map { (table.findPropertyByDeclaredName(it) as IntValue).value }
    }

    @Test
    fun lazyComputesOnceAtTheFirstRead() {
        val code = """
            var runs = 0
            val answer by lazy {
                runs += 1
                42
            }
            val before = runs
            val a = answer + answer
            val after = runs
            class Plate(val w: Int, val h: Int) {
                val area: Int by lazy { w * h }
            }
            val plate = Plate(3, 4)
            val b = plate.area + plate.area
        """
        assertEquals(listOf(0, 84, 1, 24), ints(code, "before", "a", "after", "b"))
    }

    @Test
    fun aClassDelegatesItsPropertyPerInstance() {
        val code = """
            class Counter(var n: Int) {
                operator fun getValue(thisRef: Any?, property: KProperty<*>): Int = n
                operator fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) { n = value * 10 }
            }
            class Part {
                var size: Int by Counter(1)
            }
            val first = Part()
            val second = Part()
            first.size = 2
            val a = first.size
            val b = second.size
        """
        assertEquals(listOf(20, 1), ints(code, "a", "b"))
    }

    @Test
    fun aClassPropertyTakesItsTypeFromItsGetterOrDelegate() {
        val code = """
            class Plate(val w: Int, val h: Int) {
                val area by lazy { w * h }
                val perimeter get() = 2 * (w + h)
            }
            val plate = Plate(3, 4)
            val a = plate.area + plate.perimeter
        """
        assertEquals(listOf(26), ints(code, "a"))
        assertFailsWith<ParseException> { ints("class C {\n    var x by lazy { 3 }\n}") }
    }
}
