package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What an application embedding the interpreter relies on: literals it can trace to the source, and limits. */
class EmbeddingTest {
    /** `n.written` names where the source writes the literal `n` is, or says it is computed. */
    private fun environment(limits: ExecutionLimits = ExecutionLimits.NONE) = ExecutionEnvironment(limits = limits).apply {
        listOf("Int", "Double").forEach { type ->
            registerExtensionProperty(
                ExtensionProperty(declaredName = "written", receiver = type, type = "String", getter = { interpreter, subject, _ ->
                    val literal = when (subject) {
                        is IntValue -> subject.literal
                        is DoubleValue -> subject.literal
                        else -> null
                    }
                    StringValue(literal?.let { "at ${it.index}" } ?: "computed", interpreter.symbolTable())
                }),
            )
        }
    }

    private fun stringOf(code: String, property: String, env: ExecutionEnvironment = environment()): String {
        val interpreter = interpreter(code, isDebug = false, executionEnvironment = env)
        interpreter.eval()
        return (interpreter.symbolTable().findPropertyByDeclaredName(property) as StringValue).value
    }

    @Test
    fun numbersKeepTheLiteralTheyWereWrittenAs() {
        val code = "val a = 20.written\nval x = 2.5\nval b = x.written\nval c = (10 + 10).written"
        assertEquals("at 8", stringOf(code, "a"))
        assertEquals("at 27", stringOf(code, "b"), "a value keeps its literal through a variable")
        assertEquals("computed", stringOf(code, "c"))
    }

    @Test
    fun aSignedLiteralIsStillTheLiteral() {
        val code = "val n = -2.5\nval d = n.written\nval m = -(2.5 + 1.0)\nval e = m.written"
        assertEquals("at 9", stringOf(code, "d"))
        assertEquals("computed", stringOf(code, "e"))
    }

    @Test
    fun anEndlessLoopStopsAtTheStepLimit() {
        val failure = assertFailsWith<ExecutionLimitException> {
            interpreter("var i = 0\nwhile (true) { i++ }", isDebug = false, executionEnvironment = environment(ExecutionLimits(steps = 10_000))).eval()
        }
        assertEquals("the script ran for more than 10000 steps", failure.message)
    }

    @Test
    fun scriptsCannotCatchALimit() {
        val code = """
            var caught = 0
            while (true) {
                try {
                    while (true) { caught += 0 }
                } catch (e: Throwable) {
                    caught += 1
                }
            }
        """.trimIndent()
        assertFailsWith<ExecutionLimitException> {
            interpreter(code, isDebug = false, executionEnvironment = environment(ExecutionLimits(steps = 10_000))).eval()
        }
    }

    @Test
    fun endlessRecursionStopsAtTheCallDepthLimit() {
        val failure = assertFailsWith<ExecutionLimitException> {
            interpreter(
                "fun f(n: Int): Int = f(n + 1)\nval x = f(0)",
                isDebug = false,
                executionEnvironment = environment(ExecutionLimits(callDepth = 50)),
            ).eval()
        }
        assertEquals("calls nest deeper than 50", failure.message)
    }

    @Test
    fun unaryOperatorsCallTheOperatorFunctionsAClassDeclares() {
        val code = """
            class V(val x: Int) {
                operator fun unaryMinus(): V = V(-x)
                operator fun unaryPlus(): V = V(x + 100)
            }
            val minus = (-V(3)).x
            val plus = (+V(3)).x
        """.trimIndent()
        val interpreter = interpreter(code, isDebug = false)
        interpreter.eval()
        assertEquals(-3, (interpreter.symbolTable().findPropertyByDeclaredName("minus") as IntValue).value)
        assertEquals(103, (interpreter.symbolTable().findPropertyByDeclaredName("plus") as IntValue).value)
    }

    @Test
    fun errorsSayWhereTheSourceIsWrong() {
        val semantic = assertFailsWith<SemanticException> {
            KotliteInterpreter("s", "val a = 1\nval b: String = a", ExecutionEnvironment())
        }
        assertEquals(10, semantic.position.index, "a mismatch in a declaration is reported where the declaration starts")
        val lexical = assertFailsWith<ParseException> { KotliteInterpreter("s", "val c = '\\q'", ExecutionEnvironment()) }
        assertEquals(10, lexical.position?.index)
    }

    @Test
    fun providedFunctionsKnowWhereTheirCallIsWritten() {
        val env = ExecutionEnvironment().apply {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "here",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ -> IntValue(interpreter.providedCallPosition.index, interpreter.symbolTable()) },
                ),
            )
        }
        val interpreter = interpreter("val x = 1\nval at = here()", isDebug = false, executionEnvironment = env)
        interpreter.eval()
        assertEquals(23, (interpreter.symbolTable().findPropertyByDeclaredName("at") as IntValue).value, "a call is where its arguments open")
    }

    @Test
    fun aNumberAProvidedFunctionDefinesKeepsItsDefinitionUntilComputedWith() {
        val env = environment().apply {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "root2",
                    returnType = "Double",
                    parameterTypes = emptyList(),
                    executable = { interpreter, _, _, _ -> DoubleValue(kotlin.math.sqrt(2.0), interpreter.symbolTable(), definition = "sqrt(2)") },
                ),
            )
        }
        val interpreter = interpreter(
            "fun <T> same(x: T): T = x\nval a = root2()\nval b = a\nval c = same(b)\nval d = a * 1.0",
            isDebug = false,
            executionEnvironment = env,
        )
        interpreter.eval()
        fun definition(name: String) = (interpreter.symbolTable().findPropertyByDeclaredName(name) as DoubleValue).definition
        assertEquals(listOf<Any?>("sqrt(2)", "sqrt(2)", "sqrt(2)", null), listOf("a", "b", "c", "d").map(::definition))
    }

    @Test
    fun oneAnalysisRunsAgainWithOtherLiteralValues() {
        val code = "var total = 0\nvar i = 0\nwhile (i < 4) {\n    total += i * 10\n    i++\n}\nval scaled = total * 1.5\nval written = 2.5.written"
        val env = environment()
        val tree = Parser(Lexer("<Test>", code)).script()
        SemanticAnalyzer(tree, env).analyze()
        fun run(literals: Map<Int, Number>): Pair<Int, Double> {
            val interpreter = Interpreter(tree, env, literals)
            interpreter.eval()
            val symbols = interpreter.symbolTable()
            return (symbols.findPropertyByDeclaredName("total") as IntValue).value to
                (symbols.findPropertyByDeclaredName("scaled") as DoubleValue).value
        }
        assertEquals(60 to 90.0, run(emptyMap()))
        val until = code.indexOf("4")
        val factor = code.indexOf("1.5")
        assertEquals(150 to 300.0, run(mapOf(until to 6, factor to 2.0)), "the literals as the next edit writes them")
        assertEquals(60 to 90.0, run(emptyMap()), "a run leaves the tree as the analysis left it")
        val written = Interpreter(tree, env, mapOf(code.indexOf("2.5") to 7.25)).also { it.eval() }
        assertEquals("at ${code.indexOf("2.5")}", (written.symbolTable().findPropertyByDeclaredName("written") as StringValue).value)
    }

    @Test
    fun oneInterpreterRunsItsTreeAgainAsANewRun() {
        val code = """
            class Counter(val start: Int) { fun next(): Int = start + 1 }
            fun Int.twice(): Int = this * 2
            fun depth(n: Int): Int = if (n == 0) 0 else 1 + depth(n - 1)
            var total = 0
            var i = 0
            while (i < 3) { total += Counter(i).next().twice(); i++ }
            val levels = depth(5)
            val written = 2.5.written
        """.trimIndent()
        val env = environment(ExecutionLimits(steps = 5_000, callDepth = 20))
        val tree = Parser(Lexer("<Test>", code)).script()
        SemanticAnalyzer(tree, env).analyze()
        val interpreter = Interpreter(tree, env)
        fun total() = (interpreter.symbolTable().findPropertyByDeclaredName("total") as IntValue).value
        interpreter.eval()
        assertEquals(12, total())
        interpreter.reset(mapOf(code.indexOf("3)") to 5))
        interpreter.eval()
        assertEquals(30, total(), "a new run with the loop's bound as the next edit writes it, its declarations made again")
        interpreter.reset(mapOf(code.indexOf("5)") to 500))
        assertFailsWith<ExecutionLimitException> { interpreter.eval() }
        interpreter.reset()
        interpreter.eval()
        assertEquals(12, total(), "a run stopped deep in calls leaves nothing behind")
        assertEquals(5, (interpreter.symbolTable().findPropertyByDeclaredName("levels") as IntValue).value)
        assertEquals("at ${code.indexOf("2.5")}", (interpreter.symbolTable().findPropertyByDeclaredName("written") as StringValue).value)
    }

    @Test
    fun programsFromOneLibraryNeverSeeEachOthersDeclarations() {
        val library = environment()
        var reads = 0
        fun global(name: String, value: Int) = GlobalProperty(SourcePosition.NONE, name, "Int", isMutable = false, getter = { interpreter ->
            reads++
            IntValue(value, interpreter.symbolTable())
        })
        fun program(code: String, vararg globals: GlobalProperty): Interpreter {
            val env = library.forProgram(globals.toList())
            val tree = Parser(Lexer("<Test>", code)).script()
            SemanticAnalyzer(tree, env).analyze()
            return Interpreter(tree, env)
        }
        val first = program(
            "enum class Foo { A, B }\nclass Box(val v: Int) { fun twice(): Int = v * 2 }\n" +
                "class V(val n: Int) : Comparable<V> { override fun compareTo(other: V): Int = n - other.n }\n" +
                "val x = Box(size).twice() + (if (Foo.valueOf(\"B\") == Foo.B) 2 else 0) + (if (V(1) < V(2)) 100 else 0)",
            global("size", 10),
        )
        val second = program(
            "enum class Foo { C, D, E }\nclass Box(val w: Int) { fun twice(): Int = w + 1000 }\n" +
                "class V(val n: Int) : Comparable<V> { override fun compareTo(other: V): Int = other.n - n }\n" +
                "val x = Box(depth).twice() + (if (Foo.valueOf(\"E\") == Foo.E) 3 else 0) + (if (V(1) < V(2)) 100 else 0)",
            global("depth", 5),
        )
        fun x(interpreter: Interpreter) = interpreter.also { it.reset(); it.eval() }
            .let { (it.symbolTable().findPropertyByDeclaredName("x") as IntValue).value }
        repeat(2) {
            assertEquals(122, x(first), "the first program's Box, Foo, V and size")
            assertEquals(1008, x(second), "the second program's Box, Foo, V and depth")
        }
        assertEquals(4, reads)
        assertFailsWith<SemanticException>("a program's globals are its own") { program("val y = size", global("depth", 1)) }
        assertEquals("at 8", stringOf("val a = 20.written", "a", library.forProgram()), "the library's extension properties stay as registered")
    }

    @Test
    fun oneInterpreterRunsEveryProgramOfItsLibrary() {
        val library = environment()
        fun program(code: String, size: Int): Pair<ScriptNode, ExecutionEnvironment> {
            val env = library.forProgram(
                listOf(GlobalProperty(SourcePosition.NONE, "size", "Int", isMutable = false, getter = { IntValue(size, it.symbolTable()) })),
            )
            val tree = Parser(Lexer("<Test>", code)).script()
            SemanticAnalyzer(tree, env).analyze()
            return tree to env
        }
        val ascending = program(
            "class V(val n: Int) : Comparable<V> { override fun compareTo(other: V): Int = n - other.n }\n" +
                "val x = size + (if (V(1) < V(2)) 100 else 0)",
            size = 1,
        )
        val descending = program(
            "class V(val n: Int) : Comparable<V> { override fun compareTo(other: V): Int = other.n - n }\n" +
                "fun Int.more(): Int = this + 1000\nval x = size.more() + (if (V(1) < V(2)) 100 else 0)",
            size = 2,
        )
        val runner = Interpreter(ascending.first, ascending.second)
        fun x(program: Pair<ScriptNode, ExecutionEnvironment>): Int {
            runner.reset(program.first, program.second)
            runner.eval()
            return (runner.symbolTable().findPropertyByDeclaredName("x") as IntValue).value
        }
        repeat(3) {
            assertEquals(101, x(ascending), "the first program's V and size")
            assertEquals(1002, x(descending), "the second program's V, extension and size")
        }
        val stranger = ExecutionEnvironment()
        assertFailsWith<IllegalArgumentException>("a program of another library") {
            runner.reset(Parser(Lexer("<Test>", "val y = 1")).script(), stranger)
        }
    }

    @Test
    fun theAnalysisSaysWhichLiteralsItReadTheValueOf() {
        val code = "val b: Byte = 12\nval i: Int = 300"
        val analyzer = SemanticAnalyzer(Parser(Lexer("<Test>", code)).script(), environment())
        analyzer.analyze()
        assertEquals(setOf(code.indexOf("12")), analyzer.literalsRead, "whether 12 fits a Byte depends on its value")
    }

    @Test
    fun theParserSaysWhereItReadNumberLiterals() {
        val code = "val a = 1 // 2\nval s = \"3 \${4L}\"\nval d = 5.5"
        val parser = Parser(Lexer("<Test>", code))
        parser.script()
        assertEquals(setOf("1", "4L", "5.5").map(code::indexOf).toSet(), parser.literalPositions, "code only: not comments or string text")
    }
}
