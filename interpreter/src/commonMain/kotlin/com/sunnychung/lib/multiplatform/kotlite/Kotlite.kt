package com.sunnychung.lib.multiplatform.kotlite

import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue

fun KotliteInterpreter(filename: String, code: String, executionEnvironment: ExecutionEnvironment): Interpreter {
    val programEnv = executionEnvironment.isolateForScript?.invoke() ?: executionEnvironment
    val frontendLimits = programEnv.policy.frontendLimits
    val ast = Parser(Lexer(filename = filename, code = code, frontendLimits = frontendLimits), frontendLimits).script()
    SemanticAnalyzer(rootNode = ast, executionEnvironment = programEnv).analyze()
    return Interpreter(rootNode = ast, executionEnvironment = programEnv)
}

fun evalKotliteExpression(filename: String, code: String, executionEnvironment: ExecutionEnvironment): RuntimeValue {
    val programEnv = executionEnvironment.isolateForScript?.invoke() ?: executionEnvironment
    val frontendLimits = programEnv.policy.frontendLimits
    val ast = Parser(Lexer(filename = filename, code = code, frontendLimits = frontendLimits), frontendLimits).expression()
    SemanticAnalyzer(rootNode = ast, executionEnvironment = programEnv).analyze()
    return Interpreter(rootNode = ast, executionEnvironment = programEnv).eval()
}

fun kotliteAstNodeMermaidDiagram(code: String, direction: MermaidFlowchartDirection): String {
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
