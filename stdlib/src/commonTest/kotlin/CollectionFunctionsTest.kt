import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Sums, reductions, neighbours, comparators and builders, as Kotlin's standard library has them. */
class CollectionFunctionsTest {
    private fun texts(code: String, vararg names: String): List<String> {
        val table = KotliteInterpreter(
            filename = "<Test>",
            code = code.trimIndent(),
            executionEnvironment = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) },
        ).also { it.eval() }.symbolTable()
        return names.map { (table.findPropertyByDeclaredName(it) as StringValue).value }
    }

    @Test
    fun sumsAndAveragesAreTypedByTheElements() {
        val code = """
            val ints = listOf(1, 2, 3)
            val a = "${'$'}{ints.sum() + 1}"
            val b = "${'$'}{listOf(1.5, 2.25).sum()}"
            val c = "${'$'}{(1..4).sum()} ${'$'}{(1..4).average()} ${'$'}{listOf(3000000000L, 1L).sum()}"
            val d = "${'$'}{ints.sumOf { it * 2 }} ${'$'}{ints.sumOf { it * 0.5 }} ${'$'}{ints.sumOf { it.toLong() * 3000000000L }}"
            val e = "${'$'}{(1..3).sumOf { it * it }} ${'$'}{listOf<Int>().sum()} ${'$'}{listOf<Double>().average()}"
        """
        assertEquals(listOf("7", "3.75", "10 2.5 3000000001", "12 3.0 18000000000", "14 0 NaN"), texts(code, "a", "b", "c", "d", "e"))
    }

    @Test
    fun reductionsAndNeighbours() {
        val code = """
            val xs = listOf(1, 2, 3, 4)
            val a = "${'$'}{xs.reduce { acc, x -> acc * x }} ${'$'}{listOf<Int>().reduceOrNull { acc, x -> acc + x }}"
            val b = xs.runningFold(0) { acc, x -> acc + x }.joinToString(",")
            val c = xs.runningReduce { acc, x -> acc + x }.joinToString(",")
            val d = xs.zipWithNext().joinToString(",") { "${'$'}{it.first}-${'$'}{it.second}" }
            val e = xs.zipWithNext { a, b -> b - a }.joinToString(",") + " " + (1..4).zipWithNext { a, b -> a * b }.joinToString(",")
            val f = "${'$'}{xs.reduceIndexed { i, acc, x -> acc + i * x }}"
        """
        assertEquals(listOf("24 null", "0,1,3,6,10", "1,3,6,10", "1-2,2-3,3-4", "1,1,1 2,6,12", "21"), texts(code, "a", "b", "c", "d", "e", "f"))
    }

    @Test
    fun comparatorsSortAndPick() {
        val code = """
            class P(val name: String, val size: Int)
            val ps = listOf(P("b", 2), P("a", 2), P("c", 1))
            val a = ps.sortedWith(compareBy<P> { it.size }.thenBy { it.name }).joinToString(",") { it.name }
            val b = ps.sortedWith(compareByDescending<P> { it.size }.thenByDescending { it.name }).joinToString(",") { it.name }
            val c = ps.maxWith(compareBy<P> { it.size }.thenBy { it.name }).name + ps.minWith(Comparator<P> { x, y -> x.name.compareTo(y.name) }).name
            val d = listOf(3, 1, 2).sortedWith(naturalOrder<Int>()).joinToString(",") + " " + listOf(3, 1, 2).sortedWith(reverseOrder<Int>()).joinToString(",")
            val e = ps.sortedWith(compareBy(P::name).reversed()).joinToString(",") { it.name } + " " + compareBy<P> { it.size }.compare(ps[0], ps[2])
            val sorted = mutableListOf(3, 1, 2)
            val f = sorted.let { it.sortWith(reverseOrder<Int>()); it.joinToString(",") } + " " + listOf<Int>().maxWithOrNull(naturalOrder<Int>())
        """
        assertEquals(listOf("c,a,b", "b,a,c", "ba", "1,2,3 3,2,1", "c,b,a 1", "3,2,1 null"), texts(code, "a", "b", "c", "d", "e", "f"))
    }

    @Test
    fun buildersFillACollectionAndHandItOverReadOnly() {
        val code = """
            val a = buildList<Int> {
                add(1)
                addAll(listOf(2, 3))
            }.joinToString(",")
            val b = buildSet<String> { add("x"); add("x"); add("y") }.joinToString(",")
            val c = buildMap<String, Int> { put("one", 1); put("two", 2) }.map { "${'$'}{it.key}=${'$'}{it.value}" }.joinToString(",")
        """
        assertEquals(listOf("1,2,3", "x,y", "one=1,two=2"), texts(code, "a", "b", "c"))
    }

    @Test
    fun aSumOfWhatIsNotANumberIsRefused() {
        assertFailsWith<SemanticException> { texts("val a = listOf(\"x\").sumOf { it }", "a") }
        assertFailsWith<SemanticException> { texts("val a = listOf(\"x\").sum()", "a") }
    }
}
