import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.error.TypeMismatchException
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/** What a script that cannot run is told, and where: the place it points at, and what to write instead. */
class ErrorMessagesTest {
    private fun environment() = ExecutionEnvironment().apply { install(AllStdLibModules(outputToConsoleFunction = {})) }

    private fun failure(code: String): Throwable = try {
        KotliteInterpreter(filename = "<Test>", code = code, executionEnvironment = environment()).eval()
        fail("`$code` ran")
    } catch (failure: ParseException) {
        failure
    } catch (failure: SemanticException) {
        failure
    } catch (failure: EvaluateRuntimeException) {
        failure
    }

    /** What [code] is told, and the word (or the one character) of the source at the place it is told of. */
    private fun told(code: String): Pair<String, String> {
        val (detail, index) = when (val failure = failure(code)) {
            is ParseException -> failure.detail to failure.position!!.index
            is SemanticException -> failure.detail to failure.position.index
            is EvaluateRuntimeException -> {
                val (line, column) = Regex("""<Test>:(\d+):(\d+)""").find(failure.stacktrace.first())!!.destructured
                failure.error.message.orEmpty() to code.lines().take(line.toInt() - 1).sumOf { it.length + 1 } + column.toInt() - 1
            }
            else -> fail("unexpected $failure")
        }
        val rest = code.substring(index)
        return detail to rest.takeWhile { it.isLetterOrDigit() || it == '_' }.ifEmpty { rest.take(1) }
    }

    @Test
    fun anUnknownNameIsToldTheNameItIsCloseTo() {
        assertEquals("`widht` is not declared; did you mean `width`?" to "widht", told("val width = 1\nval a = widht + 1"))
        assertEquals("`boxx` is not declared; did you mean `box`?" to "boxx", told("fun box(a: Int) = a\nval b = boxx(1)"))
        assertEquals("`zzz` is not declared" to "zzz", told("val a = zzz"))
        assertEquals("`List<Int>` has no member `mapp`; did you mean `map`?" to "mapp", told("val xs = listOf(1).mapp { it }"))
    }

    @Test
    fun aCallThatDoesNotFitIsToldWhatTheFunctionTakes() {
        val mismatch = failure("fun box(width: Int, depth: Int) = width\nval b = box(1, \"2\")")
        assertIs<TypeMismatchException>(mismatch)
        assertEquals("Int" to "String", mismatch.expected to mismatch.actual)
        assertEquals("`box` takes `Int` as `depth`, not `String`" to "\"", told("fun box(width: Int, depth: Int) = width\nval b = box(1, \"2\")"))
        assertEquals(
            "`box` takes (width: Int, depth: Int), not (Int)" to "box",
            told("fun box(width: Int, depth: Int) = width\nval b = box(1)"),
        )
        assertEquals("`f` has no parameter `b`: it takes (a: Int)" to "b", told("fun f(a: Int) = a\nval x = f(b = 1)"))
        assertEquals("`w` is a value of type `Int`, not a function" to "w", told("val w = 3\nval v = w()"))
    }

    @Test
    fun aNullableValueIsToldHowToReadIt() {
        assertEquals(
            "`s` may be null: write `s?.length`, or check that `s` is not null first" to "length",
            told("val s: String? = null\nval n = s.length"),
        )
    }

    @Test
    fun aMismatchPointsAtTheValue() {
        assertEquals("Expected `Int`, but this is `String`" to "\"", told("val w: Int = \"3\""))
        assertEquals("Expected `Int`, but this is `String`" to "\"", told("fun f(): Int = \"a\""))
        assertEquals("Expected `Int`, but this is `String`" to "a", told("val a = \"x\"\nfun f(): Int {\n    return a + \"y\"\n}"))
        assertEquals("An `if` that gives a value needs an `else` branch" to "if", told("val x = if (true) 1"))
        assertEquals("`Boolean` and `Int` cannot be combined with `+`" to "+", told("val a = true + 1"))
    }

    @Test
    fun aRuleBrokenIsToldWhatToWriteInstead() {
        assertEquals("A `when` needs an `else` branch: add `else -> ...`" to "when", told("val n = 2\nval h = when (n) { 1 -> 2 }"))
        assertEquals("`a` is a `val`, which cannot be reassigned: declare it with `var`" to "a", told("val a = 1\na = 2"))
        assertEquals("`a` is already declared" to "val", told("val a = 1\nval a = 2"))
        assertEquals("`Strin` is not a type; did you mean `String`?" to "Strin", told("val w: Strin = \"a\""))
        assertEquals("This lambda takes 2 parameters, but is given 1" to "{", told("val xs = listOf(1).map { a, b -> a }"))
    }

    @Test
    fun sourceThatCannotBeReadIsToldWhereItGoesWrong() {
        assertEquals("Expected `,` or `)`" to "", told("val a = listOf(1, 2"))
        assertEquals("Expected `,` or `)`" to "2", told("val a = listOf(1 2)"))
        assertEquals("This string is not closed: end it with `\"`" to "\"", told("val s = \"abc\nval t = 1"))
        assertEquals("Unexpected `)`" to ")", told("val a = listOf(1))"))
        assertEquals("Unexpected `)`" to ")", told("val a = 1\nprintln(a))"))
        assertEquals("Unexpected `val`" to "val", told("val a = 1 val b = 2"))
        assertEquals("Expected a name" to "=", told("val = 3"))
        assertEquals("`class` is a keyword: choose another name" to "class", told("val class = 3"))
    }

    @Test
    fun aFailureAsTheScriptRunsIsTheScriptsOwnWhereItHappens() {
        assertEquals("Division by zero" to "/", told("val a = 1\nval b = a / 0"))
        assertEquals("Division by zero" to "%", told("val a = 1L\nval b = a % 0L"))
        assertEquals("w is too small" to "require", told("val w = 3\nrequire(w > 5) { \"w is too small\" }"))
        assertEquals("too wide" to "error", told("error(\"too wide\")"))
        assertEquals("`w` has no value yet: give it one before reading it" to "w", told("var w: Int\nval x = w + 1"))
        assertEquals("[", told("val a = listOf(1)[3]").second, "the index is where the list is read")
        val caught = KotliteInterpreter(
            filename = "<Test>",
            code = "val r = try { 1 / 0 } catch (e: Throwable) { -1 }",
            executionEnvironment = environment(),
        ).also { it.eval() }
        assertEquals(-1, (caught.symbolTable().findPropertyByDeclaredName("r") as IntValue).value, "the script catches it")
    }
}
