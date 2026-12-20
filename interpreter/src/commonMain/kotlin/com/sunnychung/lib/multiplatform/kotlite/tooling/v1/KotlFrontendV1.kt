package com.sunnychung.lib.multiplatform.kotlite.tooling.v1

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.frontend.CheckedBodyExporter
import com.sunnychung.lib.multiplatform.kotlite.frontend.FrontendCompiler
import com.sunnychung.lib.multiplatform.kotlite.frontend.ModuleCompiler
import com.sunnychung.lib.multiplatform.kotlite.frontend.SideTableCollector
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment

/**
 * Narrow, explicitly versioned public tooling API exported by `:interpreter`.
 *
 * Separate Gradle modules (`:source-index`, `:compiler`, `:kotl-gradle-plugin`, etc.) consume
 * checked program facts exclusively through this entry point and immutable `tooling.v1` value
 * records, without accessing mutable AST nodes, symbol tables, or interpreter internals.
 */
object KotlFrontendV1 {
    /** Current version of the exported tooling contract. */
    val apiVersion: Int = TOOLING_API_VERSION

    /** Stable `core-1` language feature registry. */
    val coreFeatureRegistry: FeatureRegistry
        get() = FeatureRegistry.CORE_1

    /**
     * Parses and semantically checks a single Kotl script [source] against [environment],
     * returning an immutable [CheckedProgramView] without filesystem access or execution.
     */
    fun checkScript(
        source: SourceUnit,
        environment: ExecutionEnvironment,
    ): CheckedProgramView {
        val checked = FrontendCompiler.checkScript(
            filename = source.path,
            code = source.code,
            executionEnvironment = environment,
            recordSideTableInputs = true,
        )
        return SideTableCollector.collect(checked)
    }

    /**
     * Parses and semantically checks a multi-file, multi-module Kotlin source graph [modules]
     * against [environment], returning an immutable [CheckedProgramView] without executing code,
     * requiring a classloader, or invoking Gradle.
     */
    fun checkModules(
        modules: List<ModuleUnit>,
        environment: ExecutionEnvironment,
        entryExpression: String? = null,
    ): CheckedProgramView {
        val checked = ModuleCompiler.compile(
            modules = modules,
            executionEnvironment = environment,
            entryExpression = entryExpression,
            recordSideTableInputs = true,
        )
        return SideTableCollector.collect(checked)
    }

    /**
     * Checks a single script [source] against [environment] and exports its immutable checked-body
     * graph ([CheckedProgramGraphV1]) for downstream native compilers and storage verification.
     * Never called during live script interpretation.
     */
    fun exportScriptGraph(
        source: SourceUnit,
        environment: ExecutionEnvironment,
    ): CheckedProgramGraphV1 {
        val checked = FrontendCompiler.checkScript(
            filename = source.path,
            code = source.code,
            executionEnvironment = environment,
            recordSideTableInputs = true,
        )
        return CheckedBodyExporter.export(checked)
    }

    /**
     * Checks a multi-file, multi-module source graph [modules] against [environment] and exports
     * its immutable checked-body graph ([CheckedProgramGraphV1]) for downstream native compilers
     * and storage verification. Never called during live script interpretation.
     */
    fun exportModuleGraph(
        modules: List<ModuleUnit>,
        environment: ExecutionEnvironment,
        entryExpression: String? = null,
    ): CheckedProgramGraphV1 {
        val checked = ModuleCompiler.compile(
            modules = modules,
            executionEnvironment = environment,
            entryExpression = entryExpression,
            recordSideTableInputs = true,
        )
        return CheckedBodyExporter.export(checked)
    }

    /**
     * Compiles a multi-file, multi-module source graph directly into an in-memory [Interpreter]
     * with zero classloader or Gradle dependencies at runtime.
     *
     * Calling [Interpreter.eval] registers all module classes and functions, initializes top-level
     * properties and objects in verified topological order, and evaluates [entryExpression] if
     * provided.
     */
    fun createModuleInterpreter(
        modules: List<ModuleUnit>,
        environment: ExecutionEnvironment,
        entryExpression: String? = null,
        literals: Map<Int, Number> = emptyMap(),
    ): Interpreter {
        val checked = ModuleCompiler.compile(
            modules = modules,
            executionEnvironment = environment,
            entryExpression = entryExpression,
            recordSideTableInputs = false,
        )
        return checked.createInterpreter(literals = literals)
    }
}
