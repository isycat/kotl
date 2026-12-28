package com.isycat.kotl.test.interpreter

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.test.semanticanalysis.assertSemanticFail
import kotlin.test.Test
import kotlin.test.assertEquals

class CustomBuiltinFunctionTest {

    @Test
    fun customGlobalFunction() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = null,
                functionName = "myGlobalFunc",
                returnType = "String",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "String"),
                    CustomFunctionParameter("b", "Int"),
                    CustomFunctionParameter("c", "String"),
                ),
                executable = { interpreter, _, args, typeArgs ->
                    val s = "${(args[0] as String)}|${(args[1] as Int) + 100}|${(args[2] as String)}"
                    println(s)
                    s
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        val interpreter = interpreter("""
            val a = myGlobalFunc(c = "end", a = "start", b = 20)
            val b = myGlobalFunc("aaaaa", 123, "b")
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(2, symbolTable.propertyValues.size)
        assertEquals("start|120|end", (symbolTable.findPropertyByDeclaredName("a") as String))
        assertEquals("aaaaa|223|b", (symbolTable.findPropertyByDeclaredName("b") as String))
    }

    @Test
    fun customExtensionFunction() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "size",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("factor", "Int")),
                executable = { interpreter, receiver, args, typeArgs ->
                    (receiver as String).length * (args[0] as Int)
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        val interpreter = interpreter("""
            val a = "abcdefghijk"
            val b = a.size(2)
            val c = "abcd".size(3)
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(3, symbolTable.propertyValues.size)
        assertEquals(22, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(12, (symbolTable.findPropertyByDeclaredName("c") as Int))
    }

    @Test
    fun optionalParameter() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "size",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("factor", "Int", defaultValueExpression = "1")),
                executable = { interpreter, receiver, args, typeArgs ->
                    (receiver as String).length * (args[0] as Int)
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        val interpreter = interpreter("""
            val a = "abcdefghijk"
            val b = a.size(2)
            val c = "abcd".size()
            val d = a.size()
            val e = "abcd".size(3)
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(5, symbolTable.propertyValues.size)
        assertEquals(22, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(4, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(11, (symbolTable.findPropertyByDeclaredName("d") as Int))
        assertEquals(12, (symbolTable.findPropertyByDeclaredName("e") as Int))
    }

    @Test
    fun optionalParameterExpression() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = "Int",
                functionName = "myfunc",
                returnType = "Int",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "Int"),
                    CustomFunctionParameter("b", "Int"),
                    CustomFunctionParameter("c", "Int", defaultValueExpression = "a + b + this")
                ),
                executable = { interpreter, receiver, args, typeArgs ->
                    ((args[0] as Int) + (args[1] as Int)) * (args[2] as Int)
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        val interpreter = interpreter("""
            val a = 0.myfunc(3, 4)
            val b = 0.myfunc(3, 4, 3)
            val c = 0.myfunc(5, -1)
            val d = 2.myfunc(5, -1)
            val e = 5.myfunc(5, 3)
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(5, symbolTable.propertyValues.size)
        assertEquals(49, (symbolTable.findPropertyByDeclaredName("a") as Int))
        assertEquals(21, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(16, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(24, (symbolTable.findPropertyByDeclaredName("d") as Int))
        assertEquals(104, (symbolTable.findPropertyByDeclaredName("e") as Int))
    }

    @Test
    fun customGlobalFunctionOverload() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = null,
                functionName = "myGlobalFunc",
                returnType = "String",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "String"),
                    CustomFunctionParameter("b", "Int"),
                    CustomFunctionParameter("c", "String"),
                ),
                executable = { interpreter, _, args, typeArgs ->
                    val s = "A|${(args[0] as String)}|${(args[1] as Int) + 100}|${(args[2] as String)}"
                    s
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
            registerFunction(CustomFunctionDefinition(
                receiverType = null,
                functionName = "myGlobalFunc",
                returnType = "String",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "String"),
                    CustomFunctionParameter("b", "String"),
                    CustomFunctionParameter("c", "String"),
                ),
                executable = { interpreter, _, args, typeArgs ->
                    val s = "B|${(args[0] as String)}|${(args[1] as String)}|${(args[2] as String)}"
                    s
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        val interpreter = interpreter("""
            val a = myGlobalFunc(c = "end", a = "start", b = "20")
            val b = myGlobalFunc("aaaaa", 123, "b")
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(2, symbolTable.propertyValues.size)
        assertEquals("B|start|20|end", (symbolTable.findPropertyByDeclaredName("a") as String))
        assertEquals("A|aaaaa|223|b", (symbolTable.findPropertyByDeclaredName("b") as String))
    }

    @Test
    fun customExtensionFunctionOverload() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "size",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("factor", "Int")),
                executable = { interpreter, receiver, args, typeArgs ->
                    (receiver as String).length * (args[0] as Int)
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "size",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("factor", "Int"), CustomFunctionParameter("factor2", "Int")),
                executable = { interpreter, receiver, args, typeArgs ->
                    (receiver as String).length * ((args[0] as Int) + (args[1] as Int))
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        val interpreter = interpreter("""
            val a = "abcdefghijk"
            val b = a.size(2, 1)
            val c = "abcd".size(3, 1)
            val d = a.size(2)
            val e = "abcd".size(3)
        """.trimIndent(), executionEnvironment = env)
        interpreter.eval()
        val symbolTable = interpreter.callStack.currentSymbolTable()
        println(symbolTable.propertyValues)
        assertEquals(5, symbolTable.propertyValues.size)
        assertEquals(33, (symbolTable.findPropertyByDeclaredName("b") as Int))
        assertEquals(16, (symbolTable.findPropertyByDeclaredName("c") as Int))
        assertEquals(22, (symbolTable.findPropertyByDeclaredName("d") as Int))
        assertEquals(12, (symbolTable.findPropertyByDeclaredName("e") as Int))
    }
    @Test
    fun accessMemberOfNullableValueReturnedByGlobalFunctionWithDot() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = null,
                functionName = "myGlobalFunc",
                returnType = "Pair<String, Int>?",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "String"),
                    CustomFunctionParameter("b", "Int"),
                ),
                executable = { interpreter, _, args, typeArgs ->
                    null
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        assertSemanticFail("""
            val b = myGlobalFunc("aaaaa", 123).second
        """.trimIndent(), environment = env)
    }
    @Test
    fun accessMemberOfNullableValueReturnedByExtensionFunctionWithDot() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "myExtFunc",
                returnType = "Pair<String, Int>?",
                parameterTypes = listOf(
                    CustomFunctionParameter("a", "String"),
                    CustomFunctionParameter("b", "Int"),
                ),
                executable = { interpreter, _, args, typeArgs ->
                    null
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        assertSemanticFail("""
            val b = "abc".myExtFunc("aaaaa", 123).second
        """.trimIndent(), environment = env)
    }
}
