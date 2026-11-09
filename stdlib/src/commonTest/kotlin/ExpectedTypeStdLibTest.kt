import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals

/** Comparators and builders typed by where they go, as Kotlin writes them: `sortedWith(compareBy { it.size })`. */
class ExpectedTypeStdLibTest {
    private fun texts(code: String, vararg names: String): List<String> {
        val table = KotliteInterpreter(
            filename = "<Test>",
            code = code.trimIndent(),
            executionEnvironment = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) },
        ).also { it.eval() }.symbolTable()
        return names.map { (table.findPropertyByDeclaredName(it) as StringValue).value }
    }

    @Test
    fun comparatorsTakeTheirTypeFromWhereTheyGo() {
        val code = """
            class P(val name: String, val size: Int)
            val ps = listOf(P("b", 2), P("a", 2), P("c", 1))
            val a = ps.sortedWith(compareBy { it.size }).joinToString(",") { it.name }
            val b = ps.sortedWith(compareByDescending { it.name }).joinToString(",") { it.name }
            val c = listOf(3, 1, 2).sortedWith(naturalOrder()).joinToString(",") + " " + listOf(3, 1, 2).sortedWith(reverseOrder()).joinToString(",")
            val byName: Comparator<P> = compareBy { it.name }
            fun bySize(): Comparator<P> = compareBy { it.size }
            val d = ps.maxWith(byName).name + ps.minWith(bySize()).name
            val e = ps.sortedWith(Comparator { x, y -> y.size - x.size }).joinToString(",") { it.name }
        """
        assertEquals(listOf("c,b,a", "c,b,a", "1,2,3 3,2,1", "cc", "b,a,c"), texts(code, "a", "b", "c", "d", "e"))
    }

    @Test
    fun aBuilderInfersItsTypeFromWhatItsLambdaAdds() {
        val code = """
            val a = buildList { add(1); add(2) }.sum()
            val b = buildList { for (i in 1..3) add(i * 2) }.sum()
            val c = buildSet { add("x"); addAll(listOf("y", "x")) }.joinToString(",")
            val d = buildMap { put("one", 1); put("two", 2) }.map { (k, v) -> k + v }.joinToString(",")
            val e = buildList { add(buildList { add(3) }.sum()) }.sum()
            val all = "${'$'}a ${'$'}b ${'$'}c ${'$'}d ${'$'}e"
        """
        assertEquals(listOf("3 12 x,y one1,two2 3"), texts(code, "all"))
    }

    @Test
    fun aBuilderTakesItsTypeFromWhereItGoes() {
        val code = """
            val xs: List<Int> = buildList { add(1); add(2) }
            fun names(): Set<String> = buildSet { add("x"); add("x"); add("y") }
            val a = xs.joinToString(",") + " " + names().joinToString(",")
        """
        assertEquals(listOf("1,2 x,y"), texts(code, "a"))
    }
}
