package com.isycat.kotl

import com.isycat.kotl.frontend.FrontendCompiler
import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.RuntimeValue

fun KotlInterpreter(filename: String, code: String, executionEnvironment: ExecutionEnvironment): Interpreter {
    return FrontendCompiler.checkScript(filename, code, executionEnvironment).createInterpreter()
}

fun evalKotlExpression(filename: String, code: String, executionEnvironment: ExecutionEnvironment): RuntimeValue {
    return FrontendCompiler.checkExpression(filename, code, executionEnvironment).createInterpreter().eval()
}

fun kotlAstNodeMermaidDiagram(code: String, direction: MermaidFlowchartDirection): String {
    val ast = Parser(Lexer(filename = "ToMermaid", code = code)).script()
    return buildString {
        append("flowchart ")
        append(when(direction) {
            MermaidFlowchartDirection.TopDown -> "TD"
            MermaidFlowchartDirection.LeftToRight -> "LR"
        })
        append("\n")
        append(ast.toMermaid())
        append("\n")
    }.replace("\n+".toRegex(), "\n")
}

enum class MermaidFlowchartDirection {
    TopDown, LeftToRight
}
