import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals

/** Kotlin's sequences: lazy steps, run only as far as a terminal operation reads, endless ones taken from. */
class SequenceTest {
    private fun texts(code: String, vararg names: String): List<String> {
        val table = KotliteInterpreter(
            filename = "<Test>",
            code = code.trimIndent(),
            executionEnvironment = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) },
        ).also { it.eval() }.symbolTable()
        return names.map { (table.findPropertyByDeclaredName(it) as StringValue).value }
    }

    @Test
    fun stepsRunOnlyAsFarAsTheyAreRead() {
        val code = """
            var mapped = 0
            val firstBig = (1..1000).asSequence().map { mapped += 1; it * it }.first { it > 50 }
            val naturals = generateSequence(1) { it + 1 }
            val evens = naturals.filter { it % 2 == 0 }.take(4).toList()
            val powers = generateSequence(1) { if (it < 100) it * 3 else null }.toList()
            val a = "${'$'}firstBig ${'$'}mapped"
            val b = evens.joinToString(",") + " " + powers.joinToString(",")
        """
        assertEquals(listOf("64 8", "2,4,6,8 1,3,9,27,81,243"), texts(code, "a", "b"))
    }

    @Test
    fun stepsAndEndsAsOnLists() {
        val code = """
            val xs = sequenceOf(3, 1, 4, 1, 5, 9, 2, 6)
            val a = xs.distinct().sorted().joinToString(",")
            val b = "${'$'}{xs.sum()} ${'$'}{xs.count { it > 2 }} ${'$'}{xs.maxOrNull()} ${'$'}{xs.sumOf { it * 0.5 }}"
            val c = xs.zipWithNext { p, q -> q - p }.take(3).joinToString(",") + " " + xs.chunked(3).map { it.sum() }.joinToString(",")
            val d = listOf(listOf(1, 2), listOf(3)).asSequence().flatMap { it }.joinToString("") + " " + xs.mapIndexed { i, x -> i * x }.last()
            var total = 0
            for (x in xs.filter { it % 2 == 1 }) total += x
            val e = "${'$'}total ${'$'}{xs.fold(0) { acc, x -> acc + x }} ${'$'}{xs.runningFold(0) { acc, x -> acc + x }.last()}"
        """
        assertEquals(listOf("1,2,3,4,5,6,9", "31 5 9 15.5", "-2,3,-3 8,15,8", "123 42", "19 31 31"), texts(code, "a", "b", "c", "d", "e"))
    }
}
