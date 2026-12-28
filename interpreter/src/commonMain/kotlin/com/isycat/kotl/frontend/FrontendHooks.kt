package com.isycat.kotl.frontend

import com.isycat.kotl.Interpreter
import com.isycat.kotl.Parser
import com.isycat.kotl.SemanticAnalyzer
import com.isycat.kotl.lexer.Lexer
import com.isycat.kotl.model.ASTNode
import com.isycat.kotl.model.ClassDefinition
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.model.FindCallableResult
import com.isycat.kotl.model.FunctionCallArgumentInfo
import com.isycat.kotl.model.SearchFunctionModifier
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeNode
import com.isycat.kotl.tooling.v1.CheckMode
import com.isycat.kotl.tooling.v1.LiteralDependencyRecord
import com.isycat.kotl.tooling.v1.NegativeLookupRecord

internal data class ResolvedPackageProperty(
    val transformedName: String,
    val typeNode: TypeNode,
    val dataType: DataType,
    val isMutable: Boolean,
)

/**
 * Optional module-mode callback for resolving package-qualified references (`pkg.a.foo()`,
 * `pkg.a.Box`, `pkg.a.VALUE`). Always `null` on the live script path.
 */
internal interface PackageMemberResolver {
    fun isPackagePrefix(segments: List<String>): Boolean

    fun resolveQualifiedProperty(
        packageName: String,
        name: String,
        position: SourcePosition,
    ): ResolvedPackageProperty?

    fun resolveQualifiedClass(
        packageName: String,
        name: String,
        position: SourcePosition,
    ): ClassDefinition?

    fun resolveQualifiedCallables(
        packageName: String,
        name: String,
        currentSymbolTable: SymbolTable,
        arguments: List<FunctionCallArgumentInfo>,
        modifierFilter: SearchFunctionModifier,
        position: SourcePosition,
    ): List<FindCallableResult>
}

internal data class CheckedModuleInfo(
    val moduleId: String,
    val files: List<String>,
    val packages: List<String>,
    val dependencies: List<String>,
    val topLevelInitOrder: List<String>,
)

/**
 * Internal handoff produced by the shared frontend for both immediate interpretation
 * ([KotlInterpreter]) and build-time / tooling inspection ([KotlFrontendV1]).
 *
 * Expensive side tables (call-site records, captures, implicit ops, feature requirements)
 * are never computed during live script evaluation; tooling computes them on demand.
 */
internal class CheckedProgram(
    val mode: CheckMode,
    val rootNode: ASTNode,
    val executionEnvironment: ExecutionEnvironment,
    val literalPositions: Set<Int>,
    val literalsRead: Set<Int>,
    val literalPositionsByFile: Map<String, Set<Int>> = emptyMap(),
    val literalsReadByFile: Map<String, Set<Int>> = emptyMap(),
    val literalDependencies: List<LiteralDependencyRecord>,
    val negativeLookups: List<NegativeLookupRecord>,
    val modules: List<CheckedModuleInfo>,
    val sourceTextsByFile: Map<String, String>,
) {
    fun createInterpreter(literals: Map<Int, Number> = emptyMap()): Interpreter =
        Interpreter(
            rootNode = rootNode,
            executionEnvironment = executionEnvironment,
            literals = literals,
        )
}

/**
 * Shared parse/check handoff used by `KotlInterpreter`, `evalKotlExpression`, and tooling.
 * Keeps zero references to module compilation or side-table collectors so minimal script hosts
 * pay no code-size or runtime overhead.
 */
internal object FrontendCompiler {
    fun checkScript(
        filename: String,
        code: String,
        executionEnvironment: ExecutionEnvironment,
        recordSideTableInputs: Boolean = false,
    ): CheckedProgram {
        val programEnv = executionEnvironment.isolateForScript?.invoke() ?: executionEnvironment
        val frontendLimits = programEnv.policy.frontendLimits
        val parser = Parser(
            lexer = Lexer(filename = filename, code = code, frontendLimits = frontendLimits),
            frontendLimits = frontendLimits,
        )
        val ast = parser.script()
        val literalDeps = if (recordSideTableInputs) mutableListOf<LiteralDependencyRecord>() else null
        val negLookups = if (recordSideTableInputs) mutableListOf<NegativeLookupRecord>() else null
        val analyzer = SemanticAnalyzer(rootNode = ast, executionEnvironment = programEnv)
        if (recordSideTableInputs) {
            analyzer.activeFilePath = filename
            analyzer.literalDependencyRecorder = { literalDeps!!.add(it) }
            analyzer.negativeLookupRecorder = { negLookups!!.add(it) }
        }
        analyzer.analyze()
        if (analyzer.hasXmmIntrinsicCalls || programEnv.policy.memoryExplicitness.anyRequired) {
            XmmSemanticVerifier.verify(ast, programEnv)
        }
        return CheckedProgram(
            mode = CheckMode.SCRIPT,
            rootNode = ast,
            executionEnvironment = programEnv,
            literalPositions = parser.literalPositions,
            literalsRead = analyzer.literalsRead,
            literalPositionsByFile = if (recordSideTableInputs) mapOf(filename to parser.literalPositions.toSet()) else emptyMap(),
            literalsReadByFile = if (recordSideTableInputs) mapOf(filename to analyzer.literalsRead.toSet()) else emptyMap(),
            literalDependencies = literalDeps ?: emptyList(),
            negativeLookups = negLookups ?: emptyList(),
            modules = emptyList(),
            sourceTextsByFile = if (recordSideTableInputs) mapOf(filename to code) else emptyMap(),
        )
    }

    fun checkExpression(
        filename: String,
        code: String,
        executionEnvironment: ExecutionEnvironment,
        recordSideTableInputs: Boolean = false,
    ): CheckedProgram {
        val programEnv = executionEnvironment.isolateForScript?.invoke() ?: executionEnvironment
        val frontendLimits = programEnv.policy.frontendLimits
        val parser = Parser(
            lexer = Lexer(filename = filename, code = code, frontendLimits = frontendLimits),
            frontendLimits = frontendLimits,
        )
        val ast = parser.expression()
        val literalDeps = if (recordSideTableInputs) mutableListOf<LiteralDependencyRecord>() else null
        val negLookups = if (recordSideTableInputs) mutableListOf<NegativeLookupRecord>() else null
        val analyzer = SemanticAnalyzer(rootNode = ast, executionEnvironment = programEnv)
        if (recordSideTableInputs) {
            analyzer.activeFilePath = filename
            analyzer.literalDependencyRecorder = { literalDeps!!.add(it) }
            analyzer.negativeLookupRecorder = { negLookups!!.add(it) }
        }
        analyzer.analyze()
        if (analyzer.hasXmmIntrinsicCalls || programEnv.policy.memoryExplicitness.anyRequired) {
            XmmSemanticVerifier.verify(ast, programEnv)
        }
        return CheckedProgram(
            mode = CheckMode.SCRIPT,
            rootNode = ast,
            executionEnvironment = programEnv,
            literalPositions = parser.literalPositions,
            literalsRead = analyzer.literalsRead,
            literalPositionsByFile = if (recordSideTableInputs) mapOf(filename to parser.literalPositions.toSet()) else emptyMap(),
            literalsReadByFile = if (recordSideTableInputs) mapOf(filename to analyzer.literalsRead.toSet()) else emptyMap(),
            literalDependencies = literalDeps ?: emptyList(),
            negativeLookups = negLookups ?: emptyList(),
            modules = emptyList(),
            sourceTextsByFile = if (recordSideTableInputs) mapOf(filename to code) else emptyMap(),
        )
    }
}
