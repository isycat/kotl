package com.isycat.kotl.test.semanticanalysis

import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.SourcePosition
import kotlin.test.Test

class CustomBuiltinFunctionErrorTest {
    fun env() = ExecutionEnvironment().apply {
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
        registerFunction(CustomFunctionDefinition(
            receiverType = "String",
            functionName = "size",
            returnType = "Int",
            parameterTypes = listOf(CustomFunctionParameter("factor", "Int")),
            executable = { interpreter, receiver, args, typeArgs ->
                (receiver as String).length
            },
            position = SourcePosition("<Test>", 1, 1),
        ))
    }

    @Test
    fun customGlobalFunctionWrongArgumentType() {
        assertSemanticFail("""
            val a = myGlobalFunc("aaaaa", "I AM WRONG", "b")
        """.trimIndent(), env())
    }

    @Test
    fun customGlobalFunctionExtraArgument1() {
        assertSemanticFail("""
            val a = myGlobalFunc("aaaaa", d = "wrong", "b")
        """.trimIndent(), env())
    }

    @Test
    fun customGlobalFunctionExtraArgument2() {
        assertSemanticFail("""
            val a = myGlobalFunc("aaaaa", 123, "b", "wrong")
        """.trimIndent(), env())
    }

    @Test
    fun customGlobalFunctionMissingArgument() {
        assertSemanticFail("""
            val a = myGlobalFunc("aaaaa", 123)
        """.trimIndent(), env())
    }

    @Test
    fun customGlobalFunctionDuplicateArgument() {
        assertSemanticFail("""
            val a = myGlobalFunc("aaaaa", 123, b = 456)
        """.trimIndent(), env())
    }

    @Test
    fun customExtensionFunctionWrongArgumentType() {
        assertSemanticFail("""
            val a = "string".size(1.23)
        """.trimIndent(), env())
    }

    @Test
    fun customExtensionFunctionMissingArgument() {
        assertSemanticFail("""
            val a = "string".size()
        """.trimIndent(), env())
    }

    @Test
    fun customExtensionFunctionExtraArgument() {
        assertSemanticFail("""
            val a = "string".size(1, 2)
        """.trimIndent(), env())
    }

    @Test
    fun customExtensionFunctionDuplicateArgument() {
        assertSemanticFail("""
            val a = "string".size(1, factor = 2)
        """.trimIndent(), env())
    }

    @Test
    fun duplicatedCustomGlobalFunctions() {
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
        assertSemanticFail("""
            val a = myGlobalFunc("aaaaa", 123, "b")
        """.trimIndent(), env)
    }

    @Test
    fun duplicatedCustomExtensionFunctions() {
        val env = ExecutionEnvironment().apply {
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "size",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("factor", "Int")),
                executable = { interpreter, receiver, args, typeArgs ->
                    (receiver as String).length
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
            registerFunction(CustomFunctionDefinition(
                receiverType = "String",
                functionName = "size",
                returnType = "Int",
                parameterTypes = listOf(CustomFunctionParameter("factor", "Int")),
                executable = { interpreter, receiver, args, typeArgs ->
                    (receiver as String).length
                },
                position = SourcePosition("<Test>", 1, 1),
            ))
        }
        assertSemanticFail("""
            val a = "string".size(1)
        """.trimIndent(), env)
    }
}
