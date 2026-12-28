package com.isycat.kotl.test.interpreter

import com.isycat.kotl.CodeGenerator
import com.isycat.kotl.Interpreter
import com.isycat.kotl.Parser
import com.isycat.kotl.SemanticAnalyzer
import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.IntValue
import kotlin.test.Test
import kotlin.test.assertEquals

fun interpreter(
    code: String,
    isDebug: Boolean = true,
    executionEnvironment: ExecutionEnvironment = ExecutionEnvironment()
) = Parser(Lexer(filename = "<Test>", code = code)).let { parser ->
    val it = parser.script()
    if (isDebug) {
//        println("Tokens: ${parser.allTokens}")
        println("AST:\n---\nflowchart TD\n${it.toMermaid()}\n---")
    }
    SemanticAnalyzer(it, executionEnvironment).analyze()
    if (isDebug) {
        println(CodeGenerator(it, isPrintDebugInfo = true).generateCode())
    }
    Interpreter(it, executionEnvironment)
}
