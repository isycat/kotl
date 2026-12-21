package com.sunnychung.lib.multiplatform.kotlite.tooling.v1

/**
 * Version of the narrow public tooling data model exported by `:interpreter`.
 *
 * All types in this file are immutable value records built strictly from Kotlin standard library
 * types and `tooling.v1` types, with zero exposure of mutable interpreter or AST internals.
 */
const val TOOLING_API_VERSION: Int = 1

/** Compilation mode used to produce a [CheckedProgramView]. */
enum class CheckMode {
    SCRIPT,
    MODULE_GRAPH,
}

/** Source-level visibility of a checked declaration. */
enum class SymbolVisibility {
    PUBLIC,
    INTERNAL,
    PRIVATE,
    PROTECTED,
}

/** Syntactic and semantic kind of a checked declaration. */
enum class DeclarationKind {
    CLASS,
    INTERFACE,
    OBJECT,
    ENUM_CLASS,
    FUNCTION,
    PROPERTY,
    TYPEALIAS,
    CONSTRUCTOR,
}

/** Implicit operation synthesized or invoked by language conventions. */
enum class ImplicitOpKind {
    EQUALS,
    HASH_CODE,
    TO_STRING,
    COMPARE_TO,
    OPERATOR_CALL,
    ITERATOR,
    DESTRUCTURING_COMPONENT,
    DELEGATE_GET,
    DELEGATE_SET,
    PROPERTY_GET,
    PROPERTY_SET,
    STRING_CONVERSION,
}

/** Reason a semantic or downstream decision depended on a source literal value. */
enum class LiteralDependencyKind {
    RANGE_CHECK,
    TYPE_COERCION,
    CONSTANT_FOLD,
    OVERLOAD_SELECTION,
    STORAGE_BOUND,
}

/** Category of a recorded symbol lookup whose candidate set affects cache invalidation. */
enum class LookupKind {
    FUNCTION,
    EXTENSION_FUNCTION,
    CLASS,
    PROPERTY,
    EXTENSION_PROPERTY,
    TYPEALIAS,
}

/** Severity level of a frontend diagnostic. */
enum class DiagnosticSeverity {
    ERROR,
    WARNING,
}

/** Inferred or contracted memory-access kind for a function parameter. */
enum class MemoryAccessKind(val wireValue: String) {
    NONE("none"),
    READ("read"),
    WRITE("write"),
}

/**
 * Inferred memory-effect summary for a single function parameter (XMM Addendum §10).
 *
 * Retained references and ownership consumption are tracked separately: a retained reference
 * does not automatically imply ownership transfer.
 */
data class ParameterMemoryEffectV1(
    val name: String,
    val access: MemoryAccessKind = MemoryAccessKind.READ,
    val retained: Boolean = false,
    val consumed: Boolean = false,
)

/** Inferred memory-effect summary for a checked function exported across dependency boundaries. */
data class FunctionMemoryEffectV1(
    val functionId: String,
    val parameters: Map<String, ParameterMemoryEffectV1> = emptyMap(),
    val returnAliases: List<String> = emptyList(),
)

/** Zero-based half-open source span with human-readable line and column coordinates. */
data class SourceSpan(
    val file: String,
    val line: Int,
    val col: Int,
    val startOffset: Int,
    val endOffset: Int,
)

/** Single source file input to the frontend. */
data class SourceUnit(
    val path: String,
    val code: String,
    val sha256: String? = null,
)

/** Logical module input consisting of source files and declared module dependencies. */
data class ModuleUnit(
    val moduleId: String,
    val sources: List<SourceUnit>,
    val dependencies: List<String> = emptyList(),
)

/** Immutable summary of a checked declaration and its direct semantic obligations. */
data class DeclarationRecord(
    val id: String,
    val moduleId: String,
    val packageName: String,
    val file: String,
    val name: String,
    val kind: DeclarationKind,
    val visibility: SymbolVisibility,
    val signature: String,
    val returnType: String?,
    val span: SourceSpan,
    val directReferences: List<String>,
    val directFeatures: List<String>,
    val directApiIds: List<String>,
    val directCapabilities: List<String>,
    val unknownFacts: List<String>,
)

/** Resolved call site recorded for downstream lowering, reachability, and specialization. */
data class CallSiteRecord(
    val id: String,
    val callerDeclarationId: String,
    val targetId: String,
    val targetKind: String,
    val typeSubstitutions: Map<String, String>,
    val span: SourceSpan,
)

/** Implicit convention call (e.g. `equals`, `iterator`, operator, or delegate accessor). */
data class ImplicitOpRecord(
    val callerDeclarationId: String,
    val kind: ImplicitOpKind,
    val targetId: String,
    val span: SourceSpan,
)

/** Variable capture recorded for a lambda expression. */
data class CaptureRecord(
    val ownerDeclarationId: String,
    val lambdaSpan: SourceSpan,
    val capturedSymbolId: String,
    val isMutable: Boolean,
)

/** Semantic dependency on a literal at [offset] in [file], used to validate fast literal reruns. */
data class LiteralDependencyRecord(
    val file: String,
    val offset: Int,
    val kind: LiteralDependencyKind,
    val targetType: String,
)

/**
 * Lookup observation tracking candidate resolution so newly introduced declarations or overloads
 * invalidate cached resolution results.
 */
data class NegativeLookupRecord(
    val file: String,
    val scopeId: String,
    val kind: LookupKind,
    val receiverType: String?,
    val name: String,
    val winningTargetId: String?,
)

/** Aggregated wire requirements for a declaration, module, or program. */
data class RequirementsRecord(
    val registryId: String,
    val features: List<String>,
    val apiIds: List<String>,
    val capabilities: List<String>,
    val unknown: List<String>,
) {
    companion object {
        fun empty(registryId: String = CORE_REGISTRY_ID): RequirementsRecord = RequirementsRecord(
            registryId = registryId,
            features = emptyList(),
            apiIds = emptyList(),
            capabilities = emptyList(),
            unknown = emptyList(),
        )
    }
}

/** Structured diagnostic produced during parsing or semantic checking. */
data class DiagnosticRecord(
    val code: String,
    val severity: DiagnosticSeverity,
    val message: String,
    val span: SourceSpan?,
)

/** Checked summary for a single module within a [CheckedProgramView]. */
data class CheckedModuleRecord(
    val moduleId: String,
    val files: List<String>,
    val packages: List<String>,
    val dependencies: List<String>,
    val topLevelInitOrder: List<String>,
    val requirements: RequirementsRecord,
)

/**
 * Immutable, versioned frontend output consumed by tooling, manifest generation, and native
 * compilers without exposing mutable interpreter state.
 */
data class CheckedProgramView(
    val apiVersion: Int = TOOLING_API_VERSION,
    val mode: CheckMode,
    val registryId: String = CORE_REGISTRY_ID,
    val environmentFingerprint: String,
    val surfaceFingerprint: String,
    val modules: List<CheckedModuleRecord>,
    val declarations: List<DeclarationRecord>,
    val callSites: List<CallSiteRecord>,
    val implicitOperations: List<ImplicitOpRecord>,
    val captures: List<CaptureRecord>,
    val literalPositions: Set<Int>,
    val literalsRead: Set<Int>,
    val literalPositionsByFile: Map<String, Set<Int>> = emptyMap(),
    val literalsReadByFile: Map<String, Set<Int>> = emptyMap(),
    val literalDependencies: List<LiteralDependencyRecord>,
    val negativeLookups: List<NegativeLookupRecord>,
    val requirements: RequirementsRecord,
    val diagnostics: List<DiagnosticRecord>,
    val memoryEffects: Map<String, FunctionMemoryEffectV1> = emptyMap(),
)
