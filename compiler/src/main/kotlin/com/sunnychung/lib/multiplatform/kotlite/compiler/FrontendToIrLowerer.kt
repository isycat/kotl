package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.OperationLoweringKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.registry.OperationRegistryEntry
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckMode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedArgV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedAsOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedAssignV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBinaryOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBlockV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBooleanLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedBreakV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedCallV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedCharLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedClassV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedContinueV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedDoWhileV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedDoubleLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedElvisV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedExprStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedFloatLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedForV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedFunctionV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedIfV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedIndexOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedInfixOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedIntLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedLambdaV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedLongLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedNavigationV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedNullLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedProgramGraphV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedPropertyV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedReturnV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedStringLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedStringTemplateV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedThrowV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedTryV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedTypeV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUIntLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedULongLiteralV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUnaryOpV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUnsupportedExprV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedUnsupportedStmtV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedVarDeclV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedVarRefV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhileV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import java.nio.charset.StandardCharsets

/**
 * Strict fail-closed allowlist lowerer from `:interpreter`'s public versioned
 * [CheckedProgramGraphV1] into typed, CFG-based [IrModule] with explicit evaluation order.
 *
 * Supports:
 * - [LoweringProfile.PHASE5_MINIMAL]: Phase 5 scalar + `IntArray` allowlist.
 * - [LoweringProfile.PHASE7_IDIOMATIC]: Phase 7 idiomatic Kotl slice (versioned stdlib operation
 *   registry with zero reflection fallback, direct extension functions, simple classes/structs &
 *   user-defined operators, tagged nullables + Elvis + safe-call + `!!` + smart casts, specialized
 *   generics monomorphization, caller-owned `CALLER_SLOT` returns, 3-tier closures including
 *   shared captured cells & bounded registered callbacks, fused + reference-unfused `Sequence`
 *   pipelines, eager bounded `IntArray` ops, and bounded strings + direct output).
 *
 * Consumes ONLY `com.sunnychung.lib.multiplatform.kotlite.tooling.v1.*` records.
 */
object FrontendToIrLowerer {

    private val SPEC_KEY_SANITIZE_REGEX: Regex = Regex("[^A-Za-z0-9_]")

    private val ALLOWED_BUILTIN_BITWISE_API_IDS: Set<String> = setOf(
        "Int.shl(Int)", "Int.shr(Int)", "Int.ushr(Int)", "Int.and(Int)", "Int.or(Int)", "Int.xor(Int)",
        "Long.shl(Int)", "Long.shr(Int)", "Long.ushr(Int)", "Long.and(Long)", "Long.or(Long)", "Long.xor(Long)",
        "UInt.shl(Int)", "UInt.shr(Int)", "UInt.and(UInt)", "UInt.or(UInt)", "UInt.xor(UInt)",
        "ULong.shl(Int)", "ULong.shr(Int)", "ULong.and(ULong)", "ULong.or(ULong)", "ULong.xor(ULong)",
        "Boolean.and(Boolean)", "Boolean.or(Boolean)", "Boolean.xor(Boolean)",
    )

    private data class LoopTarget(
        val label: String?,
        val continueBlockId: Int,
        val breakBlockId: Int,
        val xmmScopeDepth: Int = 0,
    )

    private data class DefaultEvalScope(
        val baseScopeDepth: Int,
        val calleeParamsByRef: Map<String, IrAtom>,
    )

    private data class InlineReturnTarget(
        val label: String?,
        val resultTempId: Int?,
        val exitBlockId: Int,
        val allowNonLocal: Boolean,
        val xmmScopeDepth: Int = 0,
    )

    private sealed interface ActiveXmmScope {
        data class Reclaim(val scopeId: Int, val span: SourceSpan) : ActiveXmmScope
        data class Borrow(val borrowId: Int, val span: SourceSpan) : ActiveXmmScope
    }

    private enum class RangeKind { INCLUSIVE, EXCLUSIVE, DOWN_TO }

    fun lower(
        graph: CheckedProgramGraphV1,
        config: LoweringConfig = LoweringConfig(),
    ): IrModule = LowererSession(graph, config).run()

    private class LowererSession(
        private val graph: CheckedProgramGraphV1,
        private val config: LoweringConfig,
    ) {
        private val isPhase7: Boolean = config.profile == LoweringProfile.PHASE7_IDIOMATIC
        private val registry = config.operationRegistry
        private val errors = mutableListOf<IrAllowlistError>()
        private val intrinsicsByName: Map<String, List<IntrinsicContract>> =
            config.intrinsics.groupBy { it.kotlinName }

        // Key declarations by unique `transformedRefName` so same-package private declarations
        // across multiple files never collide, and disambiguate canonical IR IDs when needed.
        private val allFunctionsByRef: Map<String, CheckedFunctionV1> =
            graph.functions.associateBy { it.transformedRefName }
        private val uniqueFunctionsById: Map<String, CheckedFunctionV1>
        private val irIdByFnRef: Map<String, String>

        private val allPropertiesByRef: Map<String, CheckedPropertyV1> =
            graph.properties.associateBy { it.transformedRefName }
        private val uniquePropertiesById: Map<String, CheckedPropertyV1>
        private val irIdByPropRef: Map<String, String>

        private val classesByFqn: Map<String, CheckedClassV1> =
            graph.classes.associateBy { it.fqn }
        private val classesByName: Map<String, List<CheckedClassV1>> =
            graph.classes.groupBy { it.name }
        private val memberMethodById: Map<String, Pair<CheckedClassV1, CheckedFunctionV1>>
        private val memberMethodByOwnerAndRef: Map<Pair<String, String>, Pair<CheckedClassV1, CheckedFunctionV1>>

        init {
            val fnIdCounts = graph.functions.groupingBy { it.id }.eachCount()
            uniqueFunctionsById = graph.functions
                .filter { fnIdCounts[it.id] == 1 }
                .associateBy { it.id }
            irIdByFnRef = graph.functions.associate { fn ->
                val irId = if ((fnIdCounts[fn.id] ?: 0) > 1) "${fn.id}#${fn.transformedRefName}" else fn.id
                fn.transformedRefName to irId
            }

            val propIdCounts = graph.properties.groupingBy { it.id }.eachCount()
            uniquePropertiesById = graph.properties
                .filter { propIdCounts[it.id] == 1 }
                .associateBy { it.id }
            irIdByPropRef = graph.properties.associate { prop ->
                val irId = if ((propIdCounts[prop.id] ?: 0) > 1) "${prop.id}#${prop.transformedRefName}" else prop.id
                prop.transformedRefName to irId
            }

            val mById = LinkedHashMap<String, Pair<CheckedClassV1, CheckedFunctionV1>>()
            val mByOwnerRef = LinkedHashMap<Pair<String, String>, Pair<CheckedClassV1, CheckedFunctionV1>>()
            for (cls in graph.classes) {
                for (m in cls.methods) {
                    mById[m.id] = cls to m
                    mByOwnerRef[cls.fqn to m.transformedRefName] = cls to m
                    mByOwnerRef[cls.name to m.transformedRefName] = cls to m
                }
            }
            memberMethodById = mById
            memberMethodByOwnerAndRef = mByOwnerRef
        }

        private val scalarConstantGlobals = HashMap<String, Int>()
        private val irGlobalsByRef = LinkedHashMap<String, IrGlobal>()
        private val loweredFunctions = mutableListOf<IrFunction>()
        private val prePruned = mutableListOf<IrSymbolDecision>()

        // Phase 7 structs, string literals, caller-slot registry, callback slots, specializations
        private val structsById = LinkedHashMap<String, IrStructDef>()
        private val structIdByFqn = LinkedHashMap<String, String>()
        private val structIdsBySimpleName = LinkedHashMap<String, MutableList<String>>()
        private val checkedClassByStructId = LinkedHashMap<String, CheckedClassV1>()
        private val isValueStructById = LinkedHashMap<String, Boolean>()
        private val memberSigByMethodId = LinkedHashMap<String, FunctionSig>()

        private val stringLiterals = mutableListOf<IrStringLiteral>()
        private val literalIdByText = LinkedHashMap<String, Int>()

        private val callerSlotFunctionIds = LinkedHashSet<String>()
        private val callerSlotReturnByFnId = LinkedHashMap<String, IrCallerSlotReturn>()

        private val callbackHandlersBySlot = LinkedHashMap<String, MutableList<IrCallbackHandlerEntry>>()
        private val callbackSlotSpanBySlot = LinkedHashMap<String, SourceSpan>()
        private var nextCallbackTag = 1
        private var nextSpecOrdinal = 0

        // Cache of monomorphized / higher-order specialized functions: specKey -> FunctionSig
        private val specializedSigs = LinkedHashMap<String, FunctionSig>()
        private val instantiatedTemplateRefs = LinkedHashSet<String>()

        private val fnSignaturesByRef = LinkedHashMap<String, FunctionSig>()
        private val randomHelpersUsed = LinkedHashSet<String>()

        private fun ensureRandomStructRegistered() {
            if (XorWowRandomIr.RANDOM_STRUCT_ID !in structsById) {
                structsById[XorWowRandomIr.RANDOM_STRUCT_ID] = XorWowRandomIr.RANDOM_STRUCT_DEF
                isValueStructById[XorWowRandomIr.RANDOM_STRUCT_ID] = false
            }
        }

        private val fallbackSpan: SourceSpan = graph.functions.firstOrNull()?.span
            ?: graph.properties.firstOrNull()?.span
            ?: graph.classes.firstOrNull()?.span
            ?: graph.scriptStatements.firstOrNull()?.span
            ?: SourceSpan(file = "<module>", line = 1, col = 1, startOffset = 0, endOffset = 0)

        private data class FunctionSig(
            val irId: String,
            val checked: CheckedFunctionV1,
            val params: List<IrParam>,
            val returnType: IrType,
            val hasReceiverParam: Boolean = false,
            val ownerStructId: String? = null,
            val typeSubst: Map<String, CheckedTypeV1> = emptyMap(),
            val lambdaBindings: Map<String, BoundLambdaParam> = emptyMap(),
            val captureParamRefToIndex: Map<String, Pair<Int, IrType>> = emptyMap(),
            val fixedArrayReturnLen: Int? = null,
        )

        private data class BoundLambdaParam(
            val lambda: CheckedLambdaV1,
            val captureBindings: Map<String, CaptureSource>,
            val callLabel: String? = null,
        )

        private sealed interface CaptureSource {
            /** Captured variable is passed as an extra parameter into the specialized function. */
            data class ViaParam(val paramIndex: Int, val paramType: IrType, val isMutCell: Boolean) : CaptureSource
        }

        private fun internStringLiteral(text: String): IrAtom.ConstStr {
            val id = literalIdByText.getOrPut(text) {
                val newId = stringLiterals.size
                val bytes = text.toByteArray(StandardCharsets.UTF_8).toList()
                stringLiterals += IrStringLiteral(newId, bytes, text)
                newId
            }
            val byteLen = stringLiterals[id].utf8Bytes.size
            return IrAtom.ConstStr(id, byteLen)
        }

        private fun isTemplateOrHigherOrder(fn: CheckedFunctionV1): Boolean =
            fn.typeParameters.isNotEmpty() || fn.parameters.any { it.type.isFunctionType }

        /**
         * M5: Structurally distinguishes Kotl Parser-synthesized `data class` `equals`/`hashCode`/`toString`
         * from user-declared overrides! Any user-declared override on a `data class` returns `false` so it
         * fails closed rather than silently diverging from structural lowering.
         */
        private fun isSyntheticDataClassObjectMethod(cls: CheckedClassV1, m: CheckedFunctionV1): Boolean {
            if (!cls.isData) return false
            val stmts = m.body?.statements ?: return false
            val retExpr = when (val single = stmts.singleOrNull()) {
                is CheckedReturnV1 -> single.value
                is CheckedExprStmtV1 -> single.expr
                else -> null
            } ?: return false
            val propNames = cls.primaryConstructorParams.filter { it.isProperty }.map { it.name }
            return when {
                m.name == "equals" && m.parameters.size == 1 && m.parameters[0].type.name == "Any" -> {
                    // Synthetic: `other is Cls && p1 == other.p1 && ...`
                    val otherRef = m.parameters[0].transformedRefName
                    val terms = mutableListOf<CheckedExprV1>()
                    fun flattenAnd(e: CheckedExprV1) {
                        if (e is CheckedBinaryOpV1 && e.operator == "&&") {
                            flattenAnd(e.left)
                            flattenAnd(e.right)
                        } else {
                            terms += e
                        }
                    }
                    flattenAnd(retExpr)
                    if (terms.size != propNames.size + 1) return false
                    val isCheck = terms[0] as? CheckedInfixOpV1 ?: return false
                    val lhsIs = isCheck.left as? CheckedVarRefV1 ?: return false
                    if (isCheck.name != "is" || lhsIs.transformedRefName != otherRef) return false
                    val targetName = isCheck.targetType?.name ?: return false
                    if (targetName != cls.name && targetName != cls.fqn) return false
                    for (i in propNames.indices) {
                        val eq = terms[i + 1] as? CheckedBinaryOpV1 ?: return false
                        if (eq.operator != "==") return false
                        val lv = eq.left as? CheckedVarRefV1 ?: return false
                        val rv = eq.right as? CheckedNavigationV1 ?: return false
                        val rvSubj = rv.subject as? CheckedVarRefV1 ?: return false
                        if (!lv.isPropertyOfThis || lv.name != propNames[i]) return false
                        if (rvSubj.transformedRefName != otherRef || rv.memberName != propNames[i]) return false
                    }
                    true
                }
                m.name == "hashCode" && m.parameters.isEmpty() -> {
                    // Synthetic: `toString().hashCode()`
                    val hc = retExpr as? CheckedCallV1 ?: return false
                    val ts = hc.receiver as? CheckedCallV1 ?: return false
                    hc.functionName == "hashCode" && hc.arguments.isEmpty() &&
                        ts.functionName == "toString" && ts.arguments.isEmpty()
                }
                m.name == "toString" && m.parameters.isEmpty() -> {
                    // Synthetic: `"Cls(p1=${p1}, p2=${p2})"`
                    val tpl = retExpr as? CheckedStringTemplateV1 ?: return false
                    val firstLit = tpl.parts.firstOrNull() as? CheckedStringLiteralV1 ?: return false
                    val lastLit = tpl.parts.lastOrNull() as? CheckedStringLiteralV1 ?: return false
                    if (!firstLit.value.startsWith("${cls.name}(") || lastLit.value != ")") return false
                    val refProps = tpl.parts.filterIsInstance<CheckedVarRefV1>().map { it.name }
                    refProps == propNames
                }
                else -> false
            }
        }

        private fun isDataClassObjectMethodName(m: CheckedFunctionV1): Boolean =
            (m.name == "equals" && m.parameters.size == 1 && m.parameters[0].type.name == "Any") ||
                (m.name == "hashCode" && m.parameters.isEmpty()) ||
                (m.name == "toString" && m.parameters.isEmpty())

        fun run(): IrModule {
            val explicitEntry = selectEntryFunction()
            if (errors.isNotEmpty()) {
                throw IrLoweringException(errors)
            }
            val synthesizeScriptEntry = explicitEntry == null &&
                graph.programView.mode == CheckMode.SCRIPT &&
                graph.scriptStatements.isNotEmpty()

            if (explicitEntry == null && !synthesizeScriptEntry) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-NO-ENTRY",
                    span = fallbackSpan,
                    reason = "No entry function named '${config.entryFunctionName}' found",
                )
                throw IrLoweringException(errors)
            }

            val entryId = explicitEntry?.let { irIdByFnRef.getValue(it.transformedRefName) }
                ?: "<script>#${config.entryFunctionName}()"

            val activeFunctionRefs: Set<String>
            val activeGlobalRefs: Set<String>
            val activeClassFqns: Set<String>
            val activeMethodIds: Set<String>?

            if (config.pruneUnreachableBeforeLowering) {
                val discovery = discoverGraphReachability(explicitEntry, synthesizeScriptEntry)
                activeFunctionRefs = discovery.reachableFunctionRefs
                activeGlobalRefs = discovery.reachableGlobalRefs
                activeClassFqns = if (isPhase7) discovery.reachableClassFqns else emptySet()
                activeMethodIds = if (isPhase7) discovery.reachableMethodIds else emptySet()
                for (fn in graph.functions) {
                    if (fn.transformedRefName !in activeFunctionRefs) {
                        prePruned += IrSymbolDecision(
                            kind = IrSymbolKind.FUNCTION,
                            id = irIdByFnRef.getValue(fn.transformedRefName),
                            kotlinName = fn.name,
                            moduleId = fn.moduleId,
                            retained = false,
                            reason = "unreachable from entry [$entryId]",
                        )
                    }
                }
                for (prop in graph.properties) {
                    if (prop.transformedRefName !in activeGlobalRefs) {
                        prePruned += IrSymbolDecision(
                            kind = IrSymbolKind.GLOBAL,
                            id = irIdByPropRef.getValue(prop.transformedRefName),
                            kotlinName = prop.name,
                            moduleId = prop.moduleId,
                            retained = false,
                            reason = "unreachable from entry [$entryId]",
                        )
                    }
                }
                for (cls in graph.classes) {
                    if (cls.fqn !in activeClassFqns) {
                        prePruned += IrSymbolDecision(
                            kind = IrSymbolKind.CLASS,
                            id = cls.id,
                            kotlinName = cls.name,
                            moduleId = cls.moduleId,
                            retained = false,
                            reason = "unreachable class excluded before lowering",
                        )
                    }
                }
            } else {
                if (!isPhase7) {
                    for (cls in graph.classes) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-CLASS-UNSUPPORTED",
                            span = cls.span,
                            reason = "Classes and objects ('${cls.fqn}') are rejected in Phase 5",
                        )
                    }
                    activeClassFqns = emptySet()
                } else {
                    activeClassFqns = graph.classes.mapTo(LinkedHashSet()) { it.fqn }
                }
                activeFunctionRefs = graph.functions.mapTo(LinkedHashSet()) { it.transformedRefName }
                activeGlobalRefs = graph.properties.mapTo(LinkedHashSet()) { it.transformedRefName }
                activeMethodIds = null
            }

            // Pre-index constant Int top-level vals so IntArray(CONST_SIZE) can resolve constant sizes.
            for (prop in graph.properties) {
                val initVal = prop.initialValue
                if (!prop.isMutable && initVal != null) {
                    evalConstIntOrNull(initVal)?.let { constVal ->
                        scalarConstantGlobals[prop.transformedRefName] = constVal
                    }
                }
            }

            // Phase 7: Register active classes as IrStructDef (pre-register -> fixed-point value classification -> finalize fields).
            if (isPhase7) {
                val activeClasses = graph.classes.filter { it.fqn in activeClassFqns }
                for (cls in activeClasses) {
                    preRegisterStruct(cls)
                }
                computeValueStructsFixedPoint(activeClasses)
                for (cls in activeClasses) {
                    finalizeStructFields(cls)
                }
            }

            // Pre-register active top-level globals.
            val globalPropsToLower = graph.properties.filter { it.transformedRefName in activeGlobalRefs }
            for (prop in globalPropsToLower) {
                if (prop.receiverType != null || prop.hasCustomAccessor || prop.hasDelegate) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-GLOBAL-UNSUPPORTED",
                        span = prop.span,
                        reason = "Top-level property '${prop.name}' with receiver, custom accessor, or delegate is rejected",
                    )
                    continue
                }
                val irType = lowerType(prop.type, prop.span, allowUnit = false, allowArray = synthesizeScriptEntry, allowStructVal = isPhase7) ?: continue
                if (irType is IrType.IntArray) {
                    // Top-level IntArray in synthetic script mode stays a local inside synthesized main().
                    continue
                }
                if (irType is IrType.StructRef) {
                    errors += IrAllowlistError(
                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                        span = prop.span,
                        reason = "Top-level mutable class reference '${prop.name}' is not permitted; use scalar/immutable value globals",
                    )
                    continue
                }
                val irGlobalId = irIdByPropRef.getValue(prop.transformedRefName)
                val g = IrGlobal(
                    id = irGlobalId,
                    kotlinName = prop.name,
                    moduleId = prop.moduleId,
                    packageName = prop.packageName,
                    type = irType,
                    isMutable = prop.isMutable,
                    constantInit = null,
                    initFunctionId = null,
                    span = prop.span,
                )
                irGlobalsByRef[prop.transformedRefName] = g
            }

            // Register member method signatures on active structs (M5: always reject user-declared data-class overrides;
            // prune uncalled synthetic/member methods when pre-pruning is enabled so e.g. unused `component2(): IntArray` doesn't block!).
            if (isPhase7) {
                for ((structId, cls) in checkedClassByStructId) {
                    for (m in cls.methods) {
                        if (isTemplateOrHigherOrder(m)) continue
                        if (cls.isData && isDataClassObjectMethodName(m)) {
                            if (isSyntheticDataClassObjectMethod(cls, m)) {
                                continue
                            } else {
                                errors += IrAllowlistError(
                                    code = "KOTL-IR-DATACLASS-OVERRIDE",
                                    span = m.span,
                                    reason = "User-declared override '${cls.name}.${m.name}' on data class is rejected (would diverge from structural equality/toString lowering)",
                                )
                                continue
                            }
                        }
                        if (activeMethodIds != null && m.id !in activeMethodIds) {
                            prePruned += IrSymbolDecision(
                                kind = IrSymbolKind.FUNCTION,
                                id = m.id,
                                kotlinName = "${cls.name}.${m.name}",
                                moduleId = cls.moduleId,
                                retained = false,
                                reason = "unreachable member method from entry [$entryId]",
                            )
                            continue
                        }
                        val sig = lowerMemberMethodSignature(structId, cls, m)
                        if (sig != null) {
                            memberSigByMethodId[m.id] = sig
                        }
                    }
                }
            }

            // Validate and build non-template function signatures first so forward calls resolve cleanly.
            val activeFunctions = graph.functions.filter { it.transformedRefName in activeFunctionRefs }
            val nonTemplateActiveFns = mutableListOf<CheckedFunctionV1>()
            val templateFns = mutableListOf<CheckedFunctionV1>()
            for (fn in activeFunctions) {
                if (isPhase7 && isTemplateOrHigherOrder(fn)) {
                    templateFns += fn
                    continue
                }
                val sig = lowerFunctionSignature(fn)
                if (sig != null) {
                    fnSignaturesByRef[fn.transformedRefName] = sig
                    nonTemplateActiveFns += fn
                }
            }

            // Lower global initializers (constant literal -> constantInit; non-constant -> synthetic init function).
            val finalizedGlobals = mutableListOf<IrGlobal>()
            for (prop in globalPropsToLower) {
                val baseGlobal = irGlobalsByRef[prop.transformedRefName] ?: continue
                if (synthesizeScriptEntry) {
                    finalizedGlobals += baseGlobal
                    continue
                }
                val initExpr = prop.initialValue
                if (initExpr == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-GLOBAL-NO-INIT",
                        span = prop.span,
                        reason = "Top-level property '${prop.name}' must have an initializer",
                    )
                    continue
                }
                val constAtom = tryLowerConstantAtom(initExpr, baseGlobal.type)
                if (constAtom != null) {
                    val updated = baseGlobal.copy(constantInit = constAtom, initFunctionId = null)
                    irGlobalsByRef[prop.transformedRefName] = updated
                    finalizedGlobals += updated
                } else {
                    val initFnId = "__init_global__${baseGlobal.id}"
                    val builder = FunctionLowerer(
                        fnId = initFnId,
                        kotlinName = "__init_${prop.name}",
                        moduleId = prop.moduleId,
                        packageName = prop.packageName,
                        params = emptyList(),
                        returnType = IrType.UNIT,
                        isEntry = false,
                        isSyntheticInitializer = true,
                        fnSpan = prop.span,
                    )
                    val initVal = builder.lowerExprWithCoercion(initExpr, baseGlobal.type)
                    if (initVal != null) {
                        builder.emitStmt(IrStmt.StoreGlobal(baseGlobal.id, initVal, prop.span))
                    }
                    builder.finishUnitBody(prop.span)
                    loweredFunctions += builder.build()
                    val updated = baseGlobal.copy(constantInit = null, initFunctionId = initFnId)
                    irGlobalsByRef[prop.transformedRefName] = updated
                    finalizedGlobals += updated
                }
            }

            // M6: Lower all concrete member methods & non-entry functions in call-graph post-order
            // (callees before callers) so refined CALLER_SLOT fixed lengths propagate regardless of file order!
            val postOrderUnits = computeConcreteLoweringPostOrder(nonTemplateActiveFns, entryId)
            for (unit in postOrderUnits) {
                val body = unit.checked.body
                if (body == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ABSTRACT-FN",
                        span = unit.checked.span,
                        reason = "Function '${unit.checked.name}' has no body",
                    )
                    continue
                }
                lowerConcreteFunction(
                    sig = unit.sig,
                    body = body,
                    isExpressionBody = unit.checked.isExpressionBody,
                    isEntry = unit.isEntry,
                    ownerStructId = unit.ownerStructId,
                )
            }

            // Synthesize script entry function if running a script without explicit `fun main`.
            if (synthesizeScriptEntry) {
                val lastStmt = graph.scriptStatements.lastOrNull()
                val inferredRetType = if (lastStmt is CheckedExprStmtV1) {
                    val t = lastStmt.expr.type
                    if (t.name == "Unit" || t.name == "<Unknown>") IrType.UNIT
                    else lowerType(t, lastStmt.span, allowUnit = true, allowArray = false) ?: IrType.UNIT
                } else {
                    IrType.UNIT
                }
                val builder = FunctionLowerer(
                    fnId = entryId,
                    kotlinName = config.entryFunctionName,
                    moduleId = "<script>",
                    packageName = "",
                    params = emptyList(),
                    returnType = inferredRetType,
                    isEntry = true,
                    isSyntheticInitializer = false,
                    fnSpan = fallbackSpan,
                )
                val syntheticBlock = CheckedBlockV1(
                    statements = graph.scriptStatements,
                    returnType = if (lastStmt is CheckedExprStmtV1) lastStmt.expr.type else CheckedTypeV1.UNIT,
                    isExpressionBody = false,
                    span = fallbackSpan,
                )
                builder.lowerFunctionBody(syntheticBlock, isExpressionBody = inferredRetType !== IrType.UNIT)
                loweredFunctions += builder.build()
            }

            // Record any uninstantiated generic / higher-order templates as cleanly pruned.
            for (tpl in templateFns) {
                if (tpl.transformedRefName !in instantiatedTemplateRefs) {
                    prePruned += IrSymbolDecision(
                        kind = IrSymbolKind.FUNCTION,
                        id = irIdByFnRef.getValue(tpl.transformedRefName),
                        kotlinName = tpl.name,
                        moduleId = tpl.moduleId,
                        retained = false,
                        reason = "uninstantiated generic/higher-order template pruned",
                    )
                }
            }

            if (randomHelpersUsed.isNotEmpty()) {
                ensureRandomStructRegistered()
                loweredFunctions += XorWowRandomIr.buildReachableHelpers(randomHelpersUsed)
            }

            // Detect direct or mutual recursion right in the allowlist lowerer (fail closed).
            detectRecursion(loweredFunctions)

            if (errors.isNotEmpty()) {
                throw IrLoweringException(errors)
            }

            val callbackSlots = callbackHandlersBySlot.map { (slotId, handlers) ->
                IrCallbackSlot(
                    slotId = slotId,
                    maxRegistrations = 1,
                    handlers = handlers.toList(),
                    span = callbackSlotSpanBySlot[slotId] ?: fallbackSpan,
                )
            }

            return IrModule(
                entryFunctionId = entryId,
                functions = loweredFunctions.toList(),
                globals = finalizedGlobals.toList(),
                intrinsics = config.intrinsics.toList(),
                noFloat = !config.allowFloatingPoint,
                prePrunedSymbols = prePruned.toList(),
                structs = structsById.values.toList(),
                stringLiterals = stringLiterals.toList(),
                callbackSlots = callbackSlots,
                callerSlotFunctionIds = callerSlotFunctionIds.toSet(),
            )
        }

        private fun lowerConcreteFunction(
            sig: FunctionSig,
            body: CheckedBlockV1,
            isExpressionBody: Boolean,
            isEntry: Boolean,
            ownerStructId: String? = sig.ownerStructId,
        ): IrFunction {
            val builder = FunctionLowerer(
                fnId = sig.irId,
                kotlinName = sig.checked.name,
                moduleId = sig.checked.moduleId,
                packageName = sig.checked.packageName,
                params = sig.params,
                returnType = sig.returnType,
                isEntry = isEntry,
                isSyntheticInitializer = false,
                fnSpan = sig.checked.span,
                ownerStructId = ownerStructId,
                typeSubst = sig.typeSubst,
                lambdaBindings = sig.lambdaBindings,
                captureParamRefToIndex = sig.captureParamRefToIndex,
            )
            builder.lowerFunctionBody(body, isExpressionBody)
            var irFn = builder.build()

            // P6-1: Lower provable self-tail-recursion on `tailrec fun` into a zero-stack CFG loop!
            if ("tailrec" in sig.checked.modifiers) {
                irFn = lowerTailrecFunction(irFn)
            }

            // Phase 7: Detect and verify CALLER_SLOT returns for functions returning IntArray or StructRef!
            if (isPhase7 && (irFn.returnType is IrType.IntArray || irFn.returnType is IrType.StructRef)) {
                val detected = detectCallerSlotReturn(irFn)
                if (detected != null) {
                    val refinedReturnType = when (detected) {
                        is IrCallerSlotReturn.IntArraySlot -> IrType.IntArray(fixedLength = detected.length)
                        is IrCallerSlotReturn.StructSlot -> IrType.StructRef(detected.structId)
                    }
                    irFn = irFn.copy(returnType = refinedReturnType, callerSlotReturn = detected)
                    callerSlotFunctionIds += irFn.id
                    callerSlotReturnByFnId[irFn.id] = detected
                    if (detected is IrCallerSlotReturn.IntArraySlot) {
                        val refinedSig = sig.copy(returnType = refinedReturnType, fixedArrayReturnLen = detected.length)
                        if (sig.checked.transformedRefName in fnSignaturesByRef) {
                            fnSignaturesByRef[sig.checked.transformedRefName] = refinedSig
                        }
                        if (sig.checked.id in memberSigByMethodId) {
                            memberSigByMethodId[sig.checked.id] = refinedSig
                        }
                    }
                } else {
                    errors += IrAllowlistError(
                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                        span = irFn.span,
                        reason = "Function '${irFn.kotlinName}' returns ${irFn.returnType.displayName} without a single non-loop newly constructed CALLER_SLOT allocation (local storage would escape)",
                    )
                }
            }
            loweredFunctions += irFn
            return irFn
        }

        /**
         * Inspects a lowered function returning `IntArray` or `StructRef` to determine whether
         * every return path strictly returns ONE single non-loop newly allocated slot
         * (`AllocIntArray` or `AllocStruct`) suitable for verified `CALLER_SLOT` lowering.
         */
        private fun detectCallerSlotReturn(fn: IrFunction): IrCallerSlotReturn? {
            // Simple points-to over temps/locals inside fn (detecting loops via Tarjan SCC).
            val succs = LinkedHashMap<Int, List<Int>>()
            for (b in fn.blocks) {
                succs[b.id] = when (val t = b.terminator) {
                    is IrTerminator.Goto -> listOf(t.targetBlockId)
                    is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                    is IrTerminator.Switch -> (t.cases.map { it.second } + t.defaultBlockId).distinct()
                    else -> emptyList()
                }
            }
            val loopBlocks = com.sunnychung.lib.multiplatform.kotlite.compiler.storage.CfgLoopDetector
                .analyze(fn.blocks.first().id, fn.blocks.map { it.id }, succs).loopBlocks

            val tempOrigins = HashMap<Int, MutableSet<String>>()
            val localOrigins = HashMap<Int, MutableSet<String>>()
            val slotMeta = HashMap<String, Pair<IrCallerSlotReturn, Boolean>>() // originKey -> (retSpec, inLoop)

            fun atomOrigins(a: IrAtom): Set<String> = when (a) {
                is IrAtom.TempRef -> tempOrigins[a.tempId].orEmpty()
                is IrAtom.LocalRef -> localOrigins[a.localId].orEmpty()
                is IrAtom.ParamRef -> setOf("param:${a.paramIndex}")
                is IrAtom.GlobalRef -> setOf("global:${a.globalId}")
                else -> emptySet()
            }

            // Fixed-point propagation across blocks with early exit on convergence
            val maxPasses = fn.blocks.size + 4
            var changed = true
            var pass = 0
            while (changed && pass < maxPasses) {
                changed = false
                pass++
                for (blk in fn.blocks) {
                    val inLoop = blk.id in loopBlocks
                    for (stmt in blk.statements) {
                        when (stmt) {
                            is IrStmt.AllocIntArray -> {
                                val key = "arr:${stmt.slotId}"
                                slotMeta[key] = IrCallerSlotReturn.IntArraySlot(stmt.slotId, stmt.length) to inLoop
                                if (tempOrigins.getOrPut(stmt.destTempId) { LinkedHashSet() }.add(key)) changed = true
                            }
                            is IrStmt.AllocStruct -> {
                                val key = "struct:${stmt.slotId}"
                                slotMeta[key] = IrCallerSlotReturn.StructSlot(stmt.slotId, stmt.structId) to inLoop
                                if (tempOrigins.getOrPut(stmt.destTempId) { LinkedHashSet() }.add(key)) changed = true
                            }
                            is IrStmt.AssignTemp -> {
                                val src = atomOrigins(stmt.value)
                                if (src.isNotEmpty() && tempOrigins.getOrPut(stmt.tempId) { LinkedHashSet() }.addAll(src)) changed = true
                            }
                            is IrStmt.EvalTemp -> {
                                val src = when (val e = stmt.expr) {
                                    is IrExpr.Atom -> atomOrigins(e.atom)
                                    is IrExpr.SliceView -> atomOrigins(e.array)
                                    else -> emptySet()
                                }
                                if (src.isNotEmpty() && tempOrigins.getOrPut(stmt.tempId) { LinkedHashSet() }.addAll(src)) changed = true
                            }
                            is IrStmt.StoreLocal -> {
                                val src = atomOrigins(stmt.value)
                                if (src.isNotEmpty() && localOrigins.getOrPut(stmt.localId) { LinkedHashSet() }.addAll(src)) changed = true
                            }
                            is IrStmt.Call -> {
                                stmt.destTempId?.let { tid ->
                                    if (tempOrigins.getOrPut(tid) { LinkedHashSet() }.add("call:${stmt.targetFunctionId}")) changed = true
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }

            val returnedOrigins = LinkedHashSet<String>()
            for (blk in fn.blocks) {
                val t = blk.terminator
                if (t is IrTerminator.Return && t.value != null) {
                    returnedOrigins.addAll(atomOrigins(t.value))
                }
            }
            if (returnedOrigins.size != 1) return null
            val single = returnedOrigins.single()
            val (spec, inLoop) = slotMeta[single] ?: return null
            if (inLoop) return null
            return spec
        }

        private data class ConcreteLoweringUnit(
            val key: String,
            val sig: FunctionSig,
            val checked: CheckedFunctionV1,
            val isEntry: Boolean,
            val ownerStructId: String?,
        )

        /**
         * M6: Computes deterministic call-graph post-order across all non-entry concrete functions
         * and member methods so callees are ALWAYS lowered before callers (propagating CALLER_SLOT
         * fixed array lengths regardless of declaration order), followed by the entry function last.
         */
        private fun computeConcreteLoweringPostOrder(
            nonTemplateActiveFns: List<CheckedFunctionV1>,
            entryId: String,
        ): List<ConcreteLoweringUnit> {
            val unitsByKey = LinkedHashMap<String, ConcreteLoweringUnit>()
            val keyByFnRef = HashMap<String, String>()
            val keyByMethodId = HashMap<String, String>()
            var entryUnit: ConcreteLoweringUnit? = null

            if (isPhase7) {
                for ((structId, cls) in checkedClassByStructId) {
                    for (m in cls.methods) {
                        val sig = memberSigByMethodId[m.id] ?: continue
                        if (m.body == null) continue
                        val key = "m:${m.id}"
                        unitsByKey[key] = ConcreteLoweringUnit(key, sig, m, isEntry = false, ownerStructId = structId)
                        keyByMethodId[m.id] = key
                    }
                }
            }
            for (fn in nonTemplateActiveFns) {
                val sig = fnSignaturesByRef[fn.transformedRefName] ?: continue
                val isEntryFn = sig.irId == entryId
                val key = "f:${fn.transformedRefName}"
                val unit = ConcreteLoweringUnit(key, sig, fn, isEntry = isEntryFn, ownerStructId = null)
                if (isEntryFn) {
                    entryUnit = unit
                } else {
                    unitsByKey[key] = unit
                    keyByFnRef[fn.transformedRefName] = key
                }
            }

            fun collectCalleeKeys(block: CheckedBlockV1?): Set<String> {
                val out = LinkedHashSet<String>()
                val walker = object {
                    fun visitExpr(e: CheckedExprV1?) {
                        if (e == null) return
                        when (e) {
                            is CheckedCallV1 -> {
                                e.targetId?.let { keyByMethodId[it]?.let { k -> out += k } }
                                e.transformedRefName?.let { keyByFnRef[it]?.let { k -> out += k } }
                                e.targetId?.let { uniqueFunctionsById[it]?.transformedRefName?.let { ref -> keyByFnRef[ref]?.let { k -> out += k } } }
                                visitExpr(e.receiver)
                                e.arguments.forEach { visitExpr(it.value) }
                            }
                            is CheckedUnaryOpV1 -> { visitExpr(e.operand); visitExpr(e.operatorCall) }
                            is CheckedBinaryOpV1 -> { visitExpr(e.left); visitExpr(e.right); visitExpr(e.operatorCall) }
                            is CheckedInfixOpV1 -> { visitExpr(e.left); visitExpr(e.right); visitExpr(e.call) }
                            is CheckedElvisV1 -> { visitExpr(e.primary); visitExpr(e.fallback) }
                            is CheckedAsOpV1 -> visitExpr(e.expression)
                            is CheckedIndexOpV1 -> { visitExpr(e.subject); e.indices.forEach { visitExpr(it) }; visitExpr(e.getCall) }
                            is CheckedNavigationV1 -> visitExpr(e.subject)
                            is CheckedStringTemplateV1 -> e.parts.forEach { visitExpr(it) }
                            is CheckedIfV1 -> { visitExpr(e.condition); visitBlock(e.trueBlock); visitBlock(e.falseBlock) }
                            is CheckedWhenV1 -> {
                                visitExpr(e.subjectExpr)
                                e.entries.forEach { entry ->
                                    entry.conditions.forEach { c -> visitExpr(c.expression); visitExpr(c.call) }
                                    visitBlock(entry.body)
                                }
                            }
                            is CheckedLambdaV1 -> visitBlock(e.body)
                            is CheckedThrowV1 -> visitExpr(e.value)
                            is CheckedTryV1 -> { visitBlock(e.mainBlock); e.catches.forEach { visitBlock(it.body) }; visitBlock(e.finallyBlock) }
                            is CheckedBlockExprV1 -> visitBlock(e.block)
                            else -> Unit
                        }
                    }

                    fun visitBlock(b: CheckedBlockV1?) {
                        if (b == null) return
                        for (s in b.statements) {
                            when (s) {
                                is CheckedVarDeclV1 -> visitExpr(s.initialValue)
                                is CheckedAssignV1 -> {
                                    visitExpr(s.target); visitExpr(s.value)
                                    visitExpr(s.wholeCall); visitExpr(s.preAssignCall); visitExpr(s.assignCall)
                                }
                                is CheckedReturnV1 -> visitExpr(s.value)
                                is CheckedWhileV1 -> { visitExpr(s.condition); visitBlock(s.body) }
                                is CheckedDoWhileV1 -> { visitExpr(s.condition); visitBlock(s.body) }
                                is CheckedForV1 -> { visitExpr(s.subject); visitBlock(s.body) }
                                is CheckedExprStmtV1 -> visitExpr(s.expr)
                                is CheckedBlockStmtV1 -> visitBlock(s.block)
                                else -> Unit
                            }
                        }
                    }
                }
                walker.visitBlock(block)
                return out
            }

            val edges = unitsByKey.mapValues { (_, u) -> collectCalleeKeys(u.checked.body) }
            val state = HashMap<String, Int>()
            val ordered = mutableListOf<ConcreteLoweringUnit>()
            fun dfs(k: String) {
                if ((state[k] ?: 0) != 0) return
                state[k] = 1
                for (callee in edges[k].orEmpty()) {
                    if (callee in unitsByKey) dfs(callee)
                }
                state[k] = 2
                ordered += unitsByKey.getValue(k)
            }
            for (k in unitsByKey.keys) dfs(k)
            entryUnit?.let { ordered += it }
            return ordered
        }

        private fun preRegisterStruct(cls: CheckedClassV1) {
            if (cls.isInterface || cls.isSealed || cls.isEnum || cls.isAbstract || cls.isOpen || cls.isObject ||
                cls.superClassFqn != null || cls.superInterfaceFqns.isNotEmpty() || cls.typeParameters.isNotEmpty()
            ) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-CLASS-UNSUPPORTED",
                    span = cls.span,
                    reason = "Only simple final/data classes without inheritance or class type parameters are supported in Phase 7 ('${cls.fqn}')",
                )
                return
            }
            for (p in cls.properties) {
                if (p.hasCustomAccessor || p.hasDelegate || p.receiverType != null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-CLASS-PROP-UNSUPPORTED",
                        span = p.span,
                        reason = "Member property '${cls.name}.${p.name}' with custom accessor, delegate, or receiver is rejected",
                    )
                    return
                }
            }
            val structId = cls.id
            structIdByFqn[cls.fqn] = structId
            structIdsBySimpleName.getOrPut(cls.name) { mutableListOf() }.add(structId)
            checkedClassByStructId[structId] = cls
            val hasMut = cls.primaryConstructorParams.any { it.isProperty && it.isMutable } ||
                cls.properties.any { it.isMutable }
            // Preliminarily mark immutable data classes as value structs; converged in computeValueStructsFixedPoint!
            isValueStructById[structId] = cls.isData && !hasMut
        }

        /**
         * H2 + C1: Fixed-point classification of `StructVal` vs `StructRef` over raw field types BEFORE
         * lowering any struct fields (so forward declaration order `data class A(val b: B); data class B(val arr: IntArray)`
         * classifies BOTH as `StructRef`, and `StrView`-bearing structs are NEVER `StructVal`!).
         */
        private fun computeValueStructsFixedPoint(activeClasses: List<CheckedClassV1>) {
            val scalarRawNames = setOf("Int", "Long", "UInt", "ULong", "Boolean")
            val rawFieldTypesByStruct = LinkedHashMap<String, List<CheckedTypeV1>>()
            for (cls in activeClasses) {
                val sid = structIdByFqn[cls.fqn] ?: continue
                val rawTypes = mutableListOf<CheckedTypeV1>()
                val seen = HashSet<String>()
                for (cp in cls.primaryConstructorParams) {
                    if (!cp.isProperty) continue
                    seen += cp.name
                    rawTypes += cp.type
                }
                for (mp in cls.properties) {
                    if (mp.name in seen) continue
                    rawTypes += mp.type
                }
                rawFieldTypesByStruct[sid] = rawTypes
            }

            var changed = true
            while (changed) {
                changed = false
                for (cls in activeClasses) {
                    val sid = structIdByFqn[cls.fqn] ?: continue
                    if (isValueStructById[sid] != true) continue
                    val rawTypes = rawFieldTypesByStruct[sid].orEmpty()
                    val allEmbeddable = rawTypes.all { ft ->
                        if (ft.isFunctionType || ft.arguments.isNotEmpty()) false
                        else if (ft.name in scalarRawNames) true
                        else {
                            val depSid = resolveStructId(ft.name, cls.packageName)
                            depSid != null && depSid != sid && isValueStructById[depSid] == true
                        }
                    }
                    if (!allEmbeddable) {
                        isValueStructById[sid] = false
                        changed = true
                    }
                }
            }

            // Demote any cyclic value-struct dependencies to StructRef so C struct layouts stay finite!
            val state = HashMap<String, Int>()
            fun hasCycle(sid: String): Boolean {
                when (state[sid] ?: 0) {
                    1 -> return true
                    2 -> return false
                }
                state[sid] = 1
                val cls = checkedClassByStructId[sid]
                val pkg = cls?.packageName
                var cyclic = false
                for (ft in rawFieldTypesByStruct[sid].orEmpty()) {
                    val dep = resolveStructId(ft.name, pkg) ?: continue
                    if (isValueStructById[dep] == true && hasCycle(dep)) {
                        cyclic = true
                    }
                }
                state[sid] = 2
                if (cyclic) isValueStructById[sid] = false
                return cyclic
            }
            for (sid in rawFieldTypesByStruct.keys) {
                if (isValueStructById[sid] == true) hasCycle(sid)
            }
        }

        private fun finalizeStructFields(cls: CheckedClassV1) {
            val structId = structIdByFqn[cls.fqn] ?: return
            val fields = mutableListOf<IrStructField>()
            val seenNames = HashSet<String>()
            for (cp in cls.primaryConstructorParams) {
                if (!cp.isProperty) continue
                val fType = lowerType(cp.type, cp.span, allowUnit = false, allowArray = true, allowStructVal = true, packageHint = cls.packageName) ?: return
                seenNames += cp.name
                fields += IrStructField(
                    index = fields.size,
                    name = cp.name,
                    refName = cp.transformedRefName,
                    type = fType,
                    isMutable = cp.isMutable,
                    span = cp.span,
                )
            }
            for (mp in cls.properties) {
                if (mp.name in seenNames) continue
                val fType = lowerType(mp.type, mp.span, allowUnit = false, allowArray = true, allowStructVal = true, packageHint = cls.packageName) ?: return
                fields += IrStructField(
                    index = fields.size,
                    name = mp.name,
                    refName = mp.transformedRefName,
                    type = fType,
                    isMutable = mp.isMutable,
                    span = mp.span,
                )
            }
            val hasMut = fields.any { it.isMutable }
            val allValueEmbeddable = fields.all { isValueEmbeddableType(it.type) }
            val isVal = cls.isData && !hasMut && allValueEmbeddable && isValueStructById[structId] == true
            isValueStructById[structId] = isVal
            structsById[structId] = IrStructDef(
                id = structId,
                kotlinName = cls.name,
                fqn = cls.fqn,
                moduleId = cls.moduleId,
                isData = cls.isData,
                hasMutableFields = hasMut,
                fields = fields,
                span = cls.span,
            )
        }

        // C1: StrView is EXCLUDED from value-embeddable types so String-bearing data classes are StructRef
        // and never launder stack-backed string buffer origins via ConstructStructVal!
        private fun isValueEmbeddableType(t: IrType): Boolean = when (t) {
            IrType.I32, IrType.I64, IrType.U32, IrType.U64, IrType.BOOL -> true
            is IrType.StructVal -> true
            is IrType.Nullable -> isValueEmbeddableType(t.inner)
            else -> false
        }

        private fun isStructTypeName(name: String, packageHint: String? = null): Boolean =
            resolveStructId(name, packageHint) != null

        // L5: Key struct resolution by FQN first (then current package FQN) to avoid cross-package simple-name collisions!
        private fun resolveStructId(typeName: String, packageHint: String? = null): String? {
            structIdByFqn[typeName]?.let { return it }
            if (!packageHint.isNullOrEmpty()) {
                structIdByFqn["$packageHint.$typeName"]?.let { return it }
            }
            val candidates = structIdsBySimpleName[typeName] ?: return null
            return candidates.singleOrNull() ?: candidates.firstOrNull()
        }

        private fun irTypeForStruct(structId: String): IrType =
            if (isValueStructById[structId] == true) IrType.StructVal(structId) else IrType.StructRef(structId)

        private fun selectEntryFunction(): CheckedFunctionV1? {
            val zeroArgMatches = graph.functions.filter {
                it.name == config.entryFunctionName &&
                    it.receiverType == null &&
                    it.parameters.isEmpty()
            }
            if (zeroArgMatches.size == 1) return zeroArgMatches.single()
            if (zeroArgMatches.size > 1) {
                return zeroArgMatches.firstOrNull { it.moduleId == "app" } ?: zeroArgMatches.last()
            }
            val parameterized = graph.functions.firstOrNull {
                it.name == config.entryFunctionName && it.receiverType == null
            }
            if (parameterized != null) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-ENTRY-PARAMS",
                    span = parameterized.span,
                    reason = "Entry function '${parameterized.name}' must take 0 parameters, got ${parameterized.parameters.size}",
                )
            }
            return null
        }

        private fun isProvenPureGlobalInit(prop: CheckedPropertyV1): Boolean {
            val initExpr = prop.initialValue ?: return false
            val targetType = when (prop.type.name) {
                "Int" -> IrType.I32
                "Long" -> IrType.I64
                "UInt" -> IrType.U32
                "ULong" -> IrType.U64
                "Boolean" -> IrType.BOOL
                else -> return false
            }
            if (prop.type.isNullable || prop.type.arguments.isNotEmpty() || prop.type.isFunctionType) return false
            return tryLowerConstantAtom(initExpr, targetType) != null
        }

        private data class GraphReachability(
            val reachableFunctionRefs: Set<String>,
            val reachableGlobalRefs: Set<String>,
            val reachableClassFqns: Set<String>,
            val reachableMethodIds: Set<String>,
        )

        private fun discoverGraphReachability(
            explicitEntry: CheckedFunctionV1?,
            synthesizeScriptEntry: Boolean,
        ): GraphReachability {
            val reachedFnRefs = LinkedHashSet<String>()
            val reachedGlobalRefs = LinkedHashSet<String>()
            val reachedClassFqns = LinkedHashSet<String>()
            val reachedMethodIds = LinkedHashSet<String>()
            val activeModules = LinkedHashSet<String>()
            val impureGlobalsByModule = LinkedHashMap<String, MutableList<CheckedPropertyV1>>()
            for (prop in graph.properties) {
                if (!isProvenPureGlobalInit(prop)) {
                    impureGlobalsByModule.getOrPut(prop.moduleId) { mutableListOf() }.add(prop)
                }
            }
            val fnQueue = ArrayDeque<CheckedFunctionV1>()
            val propQueue = ArrayDeque<CheckedPropertyV1>()
            val classQueue = ArrayDeque<CheckedClassV1>()
            val methodQueue = ArrayDeque<Pair<CheckedClassV1, CheckedFunctionV1>>()

            val scanner = object {
                var currentClass: CheckedClassV1? = null

                fun activateModule(modId: String) {
                    if (activeModules.add(modId)) {
                        val impure = impureGlobalsByModule[modId]
                        if (impure != null) {
                            for (prop in impure) {
                                enqueueGlobal(prop)
                            }
                        }
                    }
                }

                fun enqueueType(t: CheckedTypeV1?) {
                    if (t == null) return
                    val cls = classesByFqn[t.name] ?: classesByName[t.name]?.singleOrNull()
                    if (cls != null) enqueueClass(cls)
                    t.arguments.forEach(::enqueueType)
                    enqueueType(t.receiverType)
                    t.parameterTypes.forEach(::enqueueType)
                    enqueueType(t.returnType)
                }

                fun enqueueClass(cls: CheckedClassV1) {
                    if (reachedClassFqns.add(cls.fqn)) {
                        activateModule(cls.moduleId)
                        classQueue.addLast(cls)
                    }
                }

                fun enqueueMethod(cls: CheckedClassV1, m: CheckedFunctionV1) {
                    enqueueClass(cls)
                    if (reachedMethodIds.add(m.id)) {
                        methodQueue.addLast(cls to m)
                    }
                }

                fun enqueueFn(fn: CheckedFunctionV1) {
                    if (reachedFnRefs.add(fn.transformedRefName)) {
                        activateModule(fn.moduleId)
                        fnQueue.addLast(fn)
                    }
                }

                fun enqueueFnByTarget(
                    targetId: String?,
                    refName: String?,
                    ownerTypeName: String?,
                    fnName: String?,
                    recvTypeName: String? = null,
                ) {
                    val fn = refName?.let { allFunctionsByRef[it] }
                        ?: targetId?.let { uniqueFunctionsById[it] }
                    if (fn != null) {
                        enqueueFn(fn)
                        return
                    }
                    // Check member methods & constructors on classes!
                    val memberPair = targetId?.let { memberMethodById[it] }
                        ?: (if (ownerTypeName != null && refName != null) memberMethodByOwnerAndRef[ownerTypeName to refName] else null)
                        ?: (if (recvTypeName != null && refName != null) memberMethodByOwnerAndRef[recvTypeName to refName] else null)
                    if (memberPair != null) {
                        enqueueMethod(memberPair.first, memberPair.second)
                        return
                    }
                    // Implicit `this` member call or name-resolved member method on owner/receiver class
                    val ownerCls = (ownerTypeName?.let { classesByFqn[it] ?: classesByName[it]?.singleOrNull() })
                        ?: (recvTypeName?.let { classesByFqn[it] ?: classesByName[it]?.singleOrNull() })
                        ?: currentClass
                    if (ownerCls != null && fnName != null) {
                        val matched = ownerCls.methods.filter { it.name == fnName }
                        if (matched.isNotEmpty()) {
                            matched.forEach { enqueueMethod(ownerCls, it) }
                            return
                        }
                    }
                    if (fnName != null) {
                        val cls = classesByFqn[fnName] ?: classesByName[fnName]?.singleOrNull()
                        if (cls != null) enqueueClass(cls)
                    }
                }

                fun enqueueGlobal(prop: CheckedPropertyV1) {
                    if (reachedGlobalRefs.add(prop.transformedRefName)) {
                        activateModule(prop.moduleId)
                        propQueue.addLast(prop)
                    }
                }

                fun enqueueGlobalByRef(refName: String) {
                    val prop = allPropertiesByRef[refName] ?: uniquePropertiesById[refName] ?: return
                    enqueueGlobal(prop)
                }

                fun visitBlock(block: CheckedBlockV1?) {
                    block?.statements?.forEach(::visitStmt)
                }

                fun visitStmt(stmt: CheckedStmtV1) {
                    when (stmt) {
                        is CheckedVarDeclV1 -> {
                            enqueueType(stmt.type)
                            visitExpr(stmt.initialValue)
                        }
                        is CheckedAssignV1 -> {
                            visitExpr(stmt.target)
                            visitExpr(stmt.value)
                            stmt.wholeCall?.let(::visitExpr)
                            stmt.preAssignCall?.let(::visitExpr)
                            stmt.assignCall?.let(::visitExpr)
                        }
                        is CheckedReturnV1 -> visitExpr(stmt.value)
                        is CheckedWhileV1 -> {
                            visitExpr(stmt.condition)
                            visitBlock(stmt.body)
                        }
                        is CheckedDoWhileV1 -> {
                            visitBlock(stmt.body)
                            visitExpr(stmt.condition)
                        }
                        is CheckedForV1 -> {
                            visitExpr(stmt.subject)
                            visitBlock(stmt.body)
                        }
                        is CheckedExprStmtV1 -> visitExpr(stmt.expr)
                        is CheckedBlockStmtV1 -> visitBlock(stmt.block)
                        is CheckedBreakV1, is CheckedContinueV1, is CheckedUnsupportedStmtV1 -> Unit
                    }
                }

                fun visitExpr(expr: CheckedExprV1?) {
                    if (expr == null) return
                    enqueueType(expr.type)
                    when (expr) {
                        is CheckedVarRefV1 -> enqueueGlobalByRef(expr.transformedRefName)
                        is CheckedUnaryOpV1 -> {
                            visitExpr(expr.operand)
                            expr.operatorCall?.let(::visitExpr)
                        }
                        is CheckedBinaryOpV1 -> {
                            visitExpr(expr.left)
                            visitExpr(expr.right)
                            expr.operatorCall?.let(::visitExpr)
                        }
                        is CheckedInfixOpV1 -> {
                            visitExpr(expr.left)
                            visitExpr(expr.right)
                            expr.call?.let(::visitExpr)
                        }
                        is CheckedElvisV1 -> {
                            visitExpr(expr.primary)
                            visitExpr(expr.fallback)
                        }
                        is CheckedAsOpV1 -> visitExpr(expr.expression)
                        is CheckedIndexOpV1 -> {
                            visitExpr(expr.subject)
                            expr.indices.forEach(::visitExpr)
                            expr.getCall?.let(::visitExpr)
                        }
                        is CheckedNavigationV1 -> visitExpr(expr.subject)
                        is CheckedCallV1 -> {
                            if (!(expr.receiver == null && expr.targetId in XmmIntrinsics.ALL_IDS)) {
                                enqueueFnByTarget(expr.targetId, expr.transformedRefName, expr.ownerTypeName, expr.functionName, expr.receiver?.type?.name)
                            }
                            expr.typeArguments.forEach(::enqueueType)
                            visitExpr(expr.receiver)
                            expr.arguments.forEach { visitExpr(it.value) }
                        }
                        is CheckedIfV1 -> {
                            visitExpr(expr.condition)
                            visitBlock(expr.trueBlock)
                            visitBlock(expr.falseBlock)
                        }
                        is CheckedWhenV1 -> {
                            visitExpr(expr.subjectExpr)
                            for (e in expr.entries) {
                                for (c in e.conditions) {
                                    visitExpr(c.expression)
                                    c.call?.let(::visitExpr)
                                }
                                visitBlock(e.body)
                            }
                        }
                        is CheckedLambdaV1 -> {
                            expr.parameters.forEach {
                                enqueueType(it.type)
                                visitExpr(it.defaultValue)
                            }
                            visitBlock(expr.body)
                        }
                        is CheckedThrowV1 -> visitExpr(expr.value)
                        is CheckedTryV1 -> {
                            visitBlock(expr.mainBlock)
                            expr.catches.forEach { visitBlock(it.body) }
                            visitBlock(expr.finallyBlock)
                        }
                        is CheckedBlockExprV1 -> visitBlock(expr.block)
                        is CheckedStringTemplateV1 -> expr.parts.forEach(::visitExpr)
                        is CheckedIntLiteralV1,
                        is CheckedLongLiteralV1,
                        is CheckedFloatLiteralV1,
                        is CheckedDoubleLiteralV1,
                        is CheckedUIntLiteralV1,
                        is CheckedULongLiteralV1,
                        is CheckedBooleanLiteralV1,
                        is CheckedCharLiteralV1,
                        is CheckedStringLiteralV1,
                        is CheckedNullLiteralV1,
                        is CheckedUnsupportedExprV1,
                        -> Unit
                    }
                }
            }

            if (explicitEntry != null) {
                scanner.enqueueFn(explicitEntry)
            }
            if (synthesizeScriptEntry) {
                scanner.activateModule("<script>")
                graph.scriptStatements.forEach { scanner.visitStmt(it) }
            }
            graph.entryExpression?.let { scanner.visitExpr(it) }

            while (fnQueue.isNotEmpty() || propQueue.isNotEmpty() || classQueue.isNotEmpty() || methodQueue.isNotEmpty()) {
                while (fnQueue.isNotEmpty()) {
                    val fn = fnQueue.removeFirst()
                    scanner.currentClass = null
                    scanner.enqueueType(fn.receiverType)
                    scanner.enqueueType(fn.returnType)
                    fn.parameters.forEach {
                        scanner.enqueueType(it.type)
                        scanner.visitExpr(it.defaultValue)
                    }
                    scanner.visitBlock(fn.body)
                }
                while (propQueue.isNotEmpty()) {
                    val prop = propQueue.removeFirst()
                    scanner.currentClass = null
                    scanner.enqueueType(prop.type)
                    scanner.visitExpr(prop.initialValue)
                }
                while (classQueue.isNotEmpty()) {
                    val cls = classQueue.removeFirst()
                    scanner.currentClass = cls
                    cls.primaryConstructorParams.forEach {
                        scanner.enqueueType(it.type)
                        scanner.visitExpr(it.defaultValue)
                    }
                    cls.properties.forEach {
                        scanner.enqueueType(it.type)
                        scanner.visitExpr(it.initialValue)
                    }
                }
                while (methodQueue.isNotEmpty()) {
                    val (cls, m) = methodQueue.removeFirst()
                    if (isSyntheticDataClassObjectMethod(cls, m)) continue
                    scanner.currentClass = cls
                    scanner.enqueueType(m.returnType)
                    m.parameters.forEach {
                        scanner.enqueueType(it.type)
                        scanner.visitExpr(it.defaultValue)
                    }
                    scanner.visitBlock(m.body)
                }
                scanner.currentClass = null
            }
            return GraphReachability(reachedFnRefs, reachedGlobalRefs, reachedClassFqns, reachedMethodIds)
        }

        private fun lowerMemberMethodSignature(
            structId: String,
            cls: CheckedClassV1,
            m: CheckedFunctionV1,
        ): FunctionSig? {
            if (m.receiverType != null || m.typeParameters.isNotEmpty()) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-MEMBER-UNSUPPORTED",
                    span = m.span,
                    reason = "Generic or extension member method '${cls.name}.${m.name}' is rejected",
                )
                return null
            }
            val thisType = irTypeForStruct(structId)
            val irParams = mutableListOf(
                IrParam(index = 0, name = "__this", refName = "this", type = thisType, span = m.span)
            )
            for (p in m.parameters) {
                if (p.isVararg) {
                    errors += IrAllowlistError("KOTL-IR-VARARG", p.span, "Vararg parameter '${p.name}' is rejected")
                    return null
                }
                val pType = lowerType(p.type, p.span, allowUnit = false, allowArray = true) ?: return null
                irParams += IrParam(irParams.size, p.name, p.transformedRefName, pType, p.span)
            }
            val retType = lowerType(m.returnType, m.span, allowUnit = true, allowArray = isPhase7) ?: return null
            return FunctionSig(
                irId = m.id,
                checked = m,
                params = irParams,
                returnType = retType,
                hasReceiverParam = true,
                ownerStructId = structId,
            )
        }

        private fun lowerFunctionSignature(
            fn: CheckedFunctionV1,
            typeSubst: Map<String, CheckedTypeV1> = emptyMap(),
            customIrId: String? = null,
            lambdaParamNames: Set<String> = emptySet(),
            extraCaptureParams: List<Triple<String, String, IrType>> = emptyList(),
        ): FunctionSig? {
            if (!isPhase7 && fn.receiverType != null) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-EXT-FN",
                    span = fn.span,
                    reason = "Extension function '${fn.name}' is rejected in Phase 5",
                )
                return null
            }
            if (!isPhase7 && fn.typeParameters.isNotEmpty()) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-GENERIC-FN",
                    span = fn.span,
                    reason = "Generic function '${fn.name}' is rejected in Phase 5",
                )
                return null
            }
            val irParams = mutableListOf<IrParam>()
            val hasReceiver = fn.receiverType != null
            if (fn.receiverType != null) {
                val recvType = lowerType(
                    substituteType(fn.receiverType!!, typeSubst),
                    fn.span,
                    allowUnit = false,
                    allowArray = true,
                ) ?: return null
                irParams += IrParam(
                    index = 0,
                    name = "__this",
                    refName = "this",
                    type = recvType,
                    span = fn.span,
                )
            }
            for (p in fn.parameters) {
                if (p.isVararg) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-VARARG",
                        span = p.span,
                        reason = "Vararg parameter '${p.name}' is rejected",
                    )
                    return null
                }
                if (p.transformedRefName in lambdaParamNames) continue
                val substPType = substituteType(p.type, typeSubst)
                val pType = lowerType(substPType, p.span, allowUnit = false, allowArray = true) ?: return null
                irParams += IrParam(
                    index = irParams.size,
                    name = p.name,
                    refName = p.transformedRefName,
                    type = pType,
                    span = p.span,
                )
            }
            val captureMap = LinkedHashMap<String, Pair<Int, IrType>>()
            for ((capRef, capName, capType) in extraCaptureParams) {
                val idx = irParams.size
                irParams += IrParam(idx, "__cap_$capName", "__cap_$idx", capType, fn.span)
                captureMap[capRef] = idx to capType
            }
            val substRet = substituteType(fn.returnType, typeSubst)
            // Phase 7: Returning a lazy Sequence fails closed with KOTL-XMM-004 (escaping local reference)!
            if (isPhase7 && substRet.name == "Sequence") {
                errors += IrAllowlistError(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = fn.span,
                    reason = "Function '${fn.name}' cannot return lazy Sequence '${substRet.descriptiveName()}' without a proven bounded outer owner (backing storage would escape)",
                )
                return null
            }
            val retType = lowerType(substRet, fn.span, allowUnit = true, allowArray = isPhase7) ?: return null
            val irId = customIrId ?: irIdByFnRef.getValue(fn.transformedRefName)
            return FunctionSig(
                irId = irId,
                checked = fn,
                params = irParams,
                returnType = retType,
                hasReceiverParam = hasReceiver,
                typeSubst = typeSubst,
                captureParamRefToIndex = captureMap,
            )
        }

        private fun substituteType(type: CheckedTypeV1, subst: Map<String, CheckedTypeV1>): CheckedTypeV1 {
            if (subst.isEmpty()) return type
            if (!type.isFunctionType && type.arguments.isEmpty() && type.name in subst) {
                val mapped = subst.getValue(type.name)
                return if (type.isNullable) mapped.copy(isNullable = true) else mapped
            }
            return type.copy(
                arguments = type.arguments.map { substituteType(it, subst) },
                receiverType = type.receiverType?.let { substituteType(it, subst) },
                parameterTypes = type.parameterTypes.map { substituteType(it, subst) },
                returnType = type.returnType?.let { substituteType(it, subst) },
            )
        }

        private fun lowerType(
            type: CheckedTypeV1,
            span: SourceSpan,
            allowUnit: Boolean,
            allowArray: Boolean,
            allowStructVal: Boolean = true,
            typeSubst: Map<String, CheckedTypeV1> = emptyMap(),
            packageHint: String? = null,
        ): IrType? {
            val resolved = substituteType(type, typeSubst)
            if (resolved.isNullable) {
                if (!isPhase7) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NULLABLE",
                        span = span,
                        reason = "Nullable type '${resolved.descriptiveName()}' is rejected in Phase 5",
                    )
                    return null
                }
                if (resolved.name == "Nothing") {
                    // Bare `Nothing?` (e.g. `null` literal without expected type)
                    return IrType.Nullable(IrType.I32)
                }
                val inner = lowerType(
                    resolved.copy(isNullable = false),
                    span,
                    allowUnit = false,
                    allowArray = false,
                    allowStructVal = allowStructVal,
                    packageHint = packageHint,
                ) ?: return null
                return IrType.Nullable(inner)
            }
            if (resolved.isFunctionType) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-FUNCTION-TYPE",
                    span = span,
                    reason = "First-class escaping function type '${resolved.descriptiveName()}' is rejected (use inline/specialized higher-order call or bounded callback)",
                )
                return null
            }
            if (resolved.arguments.isNotEmpty()) {
                if (isPhase7 && resolved.name == "Sequence") {
                    errors += IrAllowlistError(
                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                        span = span,
                        reason = "Lazy Sequence type '${resolved.descriptiveName()}' cannot escape function or storage boundary",
                    )
                    return null
                }
                if (isPhase7 && resolved.name == "List" && resolved.arguments.singleOrNull()?.name == "Int") {
                    // Bounded eager List<Int> backed by static IntArray slot
                    return if (allowArray) IrType.IntArray(fixedLength = null) else {
                        errors += IrAllowlistError(
                            code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                            span = span,
                            reason = "Dynamic List<Int> cannot escape in this position without proven static bound",
                        )
                        null
                    }
                }
                errors += IrAllowlistError(
                    code = "KOTL-IR-GENERIC-TYPE",
                    span = span,
                    reason = "Generic type '${resolved.descriptiveName()}' is rejected",
                )
                return null
            }
            return when (resolved.name) {
                "Int" -> IrType.I32
                "Long" -> IrType.I64
                "UInt" -> IrType.U32
                "ULong" -> IrType.U64
                "Boolean" -> IrType.BOOL
                "Unit" -> if (allowUnit) {
                    IrType.UNIT
                } else {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-UNIT-VALUE",
                        span = span,
                        reason = "Type 'Unit' is not allowed as a value/parameter/variable type",
                    )
                    null
                }
                "Nothing" -> IrType.VOID
                "IntArray" -> if (allowArray) {
                    IrType.IntArray(fixedLength = null)
                } else {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ARRAY-ESCAPE",
                        span = span,
                        reason = "IntArray is not permitted in this position (global or function return) in Phase 5",
                    )
                    null
                }
                "String" -> if (isPhase7) {
                    IrType.StrView()
                } else {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-DISALLOWED-TYPE",
                        span = span,
                        reason = "Type 'String' is outside the Phase 5 allowlist",
                    )
                    null
                }
                "Random" -> if (isPhase7) {
                    ensureRandomStructRegistered()
                    XorWowRandomIr.RANDOM_REF_TYPE
                } else {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-DISALLOWED-TYPE",
                        span = span,
                        reason = "Type 'Random' is outside the Phase 5 allowlist",
                    )
                    null
                }
                "Float", "Double" -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NO-FLOAT",
                        span = span,
                        reason = "Floating-point type '${resolved.name}' is rejected under no-float profile",
                    )
                    null
                }
                else -> {
                    if (isPhase7) {
                        val sid = resolveStructId(resolved.name, packageHint)
                        if (sid != null) {
                            return if (allowStructVal || isValueStructById[sid] != true) {
                                irTypeForStruct(sid)
                            } else {
                                irTypeForStruct(sid)
                            }
                        }
                    }
                    errors += IrAllowlistError(
                        code = "KOTL-IR-DISALLOWED-TYPE",
                        span = span,
                        reason = "Type '${resolved.descriptiveName()}' is outside the allowlist",
                    )
                    null
                }
            }
        }

        private fun tryLowerConstantAtom(expr: CheckedExprV1, targetType: IrType): IrAtom? = when (expr) {
            is CheckedIntLiteralV1 -> when (targetType) {
                IrType.I32 -> IrAtom.ConstI32(expr.value)
                IrType.I64 -> IrAtom.ConstI64(expr.value.toLong())
                else -> null
            }
            is CheckedLongLiteralV1 -> if (targetType === IrType.I64) IrAtom.ConstI64(expr.value) else null
            is CheckedUIntLiteralV1 -> if (targetType === IrType.U32) IrAtom.ConstU32(expr.value) else null
            is CheckedULongLiteralV1 -> if (targetType === IrType.U64) IrAtom.ConstU64(expr.value) else null
            is CheckedBooleanLiteralV1 -> if (targetType === IrType.BOOL) IrAtom.ConstBool(expr.value) else null
            is CheckedNullLiteralV1 -> if (targetType is IrType.Nullable) IrAtom.ConstNull(targetType.inner) else null
            is CheckedStringLiteralV1 -> if (isPhase7 && targetType is IrType.StrView) internStringLiteral(expr.value) else null
            is CheckedUnaryOpV1 -> if (expr.operator == "-") {
                when (val inner = expr.operand) {
                    is CheckedIntLiteralV1 -> when (targetType) {
                        IrType.I32 -> IrAtom.ConstI32(-inner.value)
                        IrType.I64 -> IrAtom.ConstI64(-inner.value.toLong())
                        else -> null
                    }
                    is CheckedLongLiteralV1 -> when {
                        targetType === IrType.I32 && inner.value == 2147483648L -> IrAtom.ConstI32(Int.MIN_VALUE)
                        targetType === IrType.I64 -> IrAtom.ConstI64(-inner.value)
                        else -> null
                    }
                    else -> null
                }
            } else {
                null
            }
            else -> null
        }

        private fun evalConstIntOrNull(expr: CheckedExprV1): Int? = when (expr) {
            is CheckedIntLiteralV1 -> expr.value
            is CheckedVarRefV1 -> scalarConstantGlobals[expr.transformedRefName]
            is CheckedUnaryOpV1 -> when (expr.operator) {
                "+" -> evalConstIntOrNull(expr.operand)
                "-" -> {
                    val inner = expr.operand
                    if (inner is CheckedLongLiteralV1 && inner.value == 2147483648L) Int.MIN_VALUE
                    else evalConstIntOrNull(inner)?.let { -it }
                }
                else -> null
            }
            is CheckedBinaryOpV1 -> {
                val l = evalConstIntOrNull(expr.left) ?: return null
                val r = evalConstIntOrNull(expr.right) ?: return null
                when (expr.operator) {
                    "+" -> l + r
                    "-" -> l - r
                    "*" -> l * r
                    "/" -> if (r != 0) l / r else null
                    "%" -> if (r != 0) l % r else null
                    else -> null
                }
            }
            else -> null
        }

        private fun detectRecursion(functions: List<IrFunction>) {
            val fnById = functions.associateBy { it.id }
            val edges = LinkedHashMap<String, MutableSet<String>>()
            for (fn in functions) {
                val callees = LinkedHashSet<String>()
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        if (stmt is IrStmt.Call && stmt.targetFunctionId in fnById) {
                            callees += stmt.targetFunctionId
                        } else if (stmt is IrStmt.DispatchCallback) {
                            for (h in callbackHandlersBySlot[stmt.slotId].orEmpty()) {
                                if (h.handlerFunctionId in fnById) callees += h.handlerFunctionId
                            }
                        }
                    }
                }
                edges[fn.id] = callees
            }

            val state = HashMap<String, Int>()
            val stack = ArrayList<String>()
            fun dfs(id: String) {
                when (state[id] ?: 0) {
                    2 -> return
                    1 -> {
                        val start = stack.indexOf(id)
                        val cycle = (stack.subList(start, stack.size) + id).joinToString(" -> ")
                        errors += IrAllowlistError(
                            code = "KOTL-IR-RECURSION",
                            span = fnById[id]?.span ?: fallbackSpan,
                            reason = "Direct or mutual recursion is rejected: $cycle",
                        )
                        return
                    }
                }
                state[id] = 1
                stack.add(id)
                for (callee in edges[id].orEmpty()) {
                    dfs(callee)
                }
                stack.removeAt(stack.lastIndex)
                state[id] = 2
            }
            for (fn in functions) {
                if ((state[fn.id] ?: 0) == 0) dfs(fn.id)
            }
        }

        // =========================================================================
        // Sequence pipeline compile-time plan (reusable local val & fused/unfused lowering)
        // =========================================================================
        private sealed interface SeqStage {
            val span: SourceSpan
            data class Filter(val lambda: CheckedLambdaV1, val negate: Boolean, override val span: SourceSpan) : SeqStage
            data class MapStage(val lambda: CheckedLambdaV1, val outElemType: IrType, override val span: SourceSpan) : SeqStage
            data class Take(val limitAtom: IrAtom, val constLimit: Int?, override val span: SourceSpan) : SeqStage
            data class Drop(val countAtom: IrAtom, override val span: SourceSpan) : SeqStage
        }

        private data class SeqPipelinePlan(
            val sourceArrayAtom: IrAtom,
            val sourceFixedBound: Int?,
            val elemType: IrType,
            val stages: List<SeqStage>,
            val singleUse: Boolean = false,
            val span: SourceSpan,
        ) {
            fun provenUpperBound(): Int? {
                var bound: Int? = sourceFixedBound
                for (st in stages) {
                    if (st is SeqStage.Take && st.constLimit != null) {
                        val k = st.constLimit.coerceAtLeast(0)
                        bound = if (bound == null) k else minOf(bound, k)
                    }
                }
                return bound
            }
        }

        private inner class FunctionLowerer(
            private val fnId: String,
            private val kotlinName: String,
            private val moduleId: String,
            private val packageName: String,
            private val params: List<IrParam>,
            private val returnType: IrType,
            private val isEntry: Boolean,
            private val isSyntheticInitializer: Boolean,
            private val fnSpan: SourceSpan,
            private val ownerStructId: String? = null,
            private val typeSubst: Map<String, CheckedTypeV1> = emptyMap(),
            private val lambdaBindings: Map<String, BoundLambdaParam> = emptyMap(),
            private val captureParamRefToIndex: Map<String, Pair<Int, IrType>> = emptyMap(),
        ) {
            private val locals = mutableListOf<IrLocal>()
            private val temps = mutableListOf<IrTempDecl>()
            private val arraySlots = mutableListOf<IrArraySlot>()
            private val structSlots = mutableListOf<IrStructSlot>()
            private val byteBufSlots = mutableListOf<IrByteBufSlot>()
            private val finishedBlocks = mutableListOf<IrBlock>()

            private var nextBlockId = 0
            private var currentBlockId = -1
            private var currentBlockLabel = "entry"
            private var currentStmts = mutableListOf<IrStmt>()
            private var blockOpen = false

            // Lexical scope stack for local variables (keyed strictly by transformedRefName!).
            private val scopeStack = ArrayDeque<LinkedHashMap<String, IrLocal>>()
            private val paramsByRef: Map<String, IrParam> = params.associateBy { it.refName }
            private val defaultEvalStack = ArrayDeque<DefaultEvalScope>()
            private val loopStack = ArrayDeque<LoopTarget>()

            // Phase 7 compile-time bindings inside this function
            private val localSeqPlans = LinkedHashMap<String, SeqPipelinePlan>()
            private val localLambdaVals = LinkedHashMap<String, CheckedLambdaV1>()
            private val inlineParamBindings = ArrayDeque<LinkedHashMap<String, IrAtom>>()
            private val fixedLenByLocalId = HashMap<Int, Int>()
            private val fixedLenByTempId = HashMap<Int, Int>()
            private val maxStrBytesByLocalId = HashMap<Int, Int>()
            private val maxStrBytesByTempId = HashMap<Int, Int>()
            private val localConstInts = HashMap<String, Int>()
            private val inlineReturnTargetStack = ArrayDeque<InlineReturnTarget>()
            private var nextXmmScopeId = 0
            private var nextXmmBorrowId = 0
            private val activeXmmScopes = ArrayDeque<ActiveXmmScope>()

            private fun emitXmmScopeExitsDownTo(targetDepth: Int, span: SourceSpan) {
                for (i in activeXmmScopes.size - 1 downTo targetDepth) {
                    when (val scope = activeXmmScopes[i]) {
                        is ActiveXmmScope.Reclaim -> emitStmt(IrStmt.ExitReclaimScope(scope.scopeId, span))
                        is ActiveXmmScope.Borrow -> emitStmt(IrStmt.EndBorrow(scope.borrowId, span))
                    }
                }
            }

            init {
                scopeStack.addLast(LinkedHashMap())
                val entryBlk = allocBlockId()
                startBlock(entryBlk, "entry")
            }

            private fun allocBlockId(): Int = nextBlockId++

            private fun startBlock(blockId: Int, label: String) {
                currentBlockId = blockId
                currentBlockLabel = label
                currentStmts = mutableListOf()
                blockOpen = true
            }

            fun emitStmt(stmt: IrStmt) {
                if (blockOpen) {
                    currentStmts += stmt
                }
            }

            private fun terminate(term: IrTerminator) {
                if (!blockOpen) return
                finishedBlocks += IrBlock(
                    id = currentBlockId,
                    label = currentBlockLabel,
                    statements = currentStmts.toList(),
                    terminator = term,
                )
                blockOpen = false
            }

            private fun newTemp(type: IrType): Int {
                val id = temps.size
                temps += IrTempDecl(id, type)
                if (type is IrType.IntArray && type.fixedLength != null) fixedLenByTempId[id] = type.fixedLength
                if (type is IrType.StrView && type.maxByteLength != null) maxStrBytesByTempId[id] = type.maxByteLength
                return id
            }

            private fun evalTemp(expr: IrExpr): IrAtom.TempRef {
                val tid = newTemp(expr.type)
                emitStmt(IrStmt.EvalTemp(tid, expr.type, expr, expr.span))
                return IrAtom.TempRef(tid, expr.type)
            }

            private fun declareLocal(
                name: String,
                refName: String,
                type: IrType,
                isMutable: Boolean,
                span: SourceSpan,
            ): IrLocal {
                val id = locals.size
                val local = IrLocal(id, name, refName, type, isMutable, span)
                locals += local
                scopeStack.last()[refName] = local
                if (type is IrType.IntArray && type.fixedLength != null) fixedLenByLocalId[id] = type.fixedLength
                if (type is IrType.StrView && type.maxByteLength != null) maxStrBytesByLocalId[id] = type.maxByteLength
                return local
            }

            private fun markLocalCapturedCell(localId: Int) {
                val cur = locals[localId]
                if (!cur.isCapturedCell) {
                    locals[localId] = cur.copy(isCapturedCell = true)
                }
            }

            private fun resolveLocalByRef(refName: String): IrLocal? {
                val minDepth = defaultEvalStack.lastOrNull()?.baseScopeDepth ?: 0
                for (i in scopeStack.size - 1 downTo minDepth) {
                    scopeStack[i][refName]?.let { return it }
                }
                return null
            }

            private fun resolveInlineParam(refName: String): IrAtom? {
                for (i in inlineParamBindings.size - 1 downTo 0) {
                    inlineParamBindings[i][refName]?.let { return it }
                }
                return null
            }

            private fun fixedArrayLengthOf(atom: IrAtom): Int? {
                val t = atom.type
                if (t is IrType.IntArray && t.fixedLength != null) return t.fixedLength
                return when (atom) {
                    is IrAtom.LocalRef -> fixedLenByLocalId[atom.localId]
                    is IrAtom.TempRef -> fixedLenByTempId[atom.tempId]
                    else -> null
                }
            }

            private fun maxStrBytesOf(atom: IrAtom): Int? {
                val t = atom.type
                if (t is IrType.StrView && t.maxByteLength != null) return t.maxByteLength
                return when (atom) {
                    is IrAtom.ConstStr -> atom.byteLen
                    is IrAtom.LocalRef -> maxStrBytesByLocalId[atom.localId]
                    is IrAtom.TempRef -> maxStrBytesByTempId[atom.tempId]
                    else -> null
                }
            }

            fun finishUnitBody(span: SourceSpan) {
                if (blockOpen) {
                    terminate(IrTerminator.Return(null, span))
                }
            }

            fun lowerFunctionBody(block: CheckedBlockV1, isExpressionBody: Boolean) {
                if (returnType === IrType.UNIT || returnType === IrType.VOID) {
                    lowerBlockStatements(block.statements, expectValue = false)
                    if (blockOpen) {
                        terminate(IrTerminator.Return(null, block.span))
                    }
                } else {
                    val resultAtom = lowerBlockValue(block, expectedType = returnType)
                    if (blockOpen) {
                        if (resultAtom != null) {
                            val coerced = ensureExactOrAssignable(resultAtom, returnType, block.span)
                            terminate(IrTerminator.Return(coerced, block.span))
                        } else if (!isExpressionBody) {
                            terminate(
                                IrTerminator.Fault(
                                    kind = IrFaultKind.UNREACHABLE,
                                    detail = "Fell through end of non-Unit function '$kotlinName'",
                                    span = block.span,
                                )
                            )
                        } else {
                            terminate(
                                IrTerminator.Fault(
                                    kind = IrFaultKind.UNREACHABLE,
                                    detail = "Missing value in expression body of '$kotlinName'",
                                    span = block.span,
                                )
                            )
                        }
                    }
                }
            }

            fun build(): IrFunction {
                if (blockOpen) {
                    if (returnType === IrType.UNIT || returnType === IrType.VOID) {
                        terminate(IrTerminator.Return(null, fnSpan))
                    } else {
                        terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Unclosed block", fnSpan))
                    }
                }
                val byId = finishedBlocks.associateBy { it.id }
                val reachable = LinkedHashSet<Int>()
                val q = ArrayDeque<Int>()
                if (finishedBlocks.isNotEmpty()) {
                    val firstId = finishedBlocks.first().id
                    reachable += firstId
                    q.addLast(firstId)
                }
                while (q.isNotEmpty()) {
                    val bid = q.removeFirst()
                    val blk = byId[bid] ?: continue
                    when (val term = blk.terminator) {
                        is IrTerminator.Goto -> if (reachable.add(term.targetBlockId)) q.addLast(term.targetBlockId)
                        is IrTerminator.Branch -> {
                            if (reachable.add(term.trueBlockId)) q.addLast(term.trueBlockId)
                            if (reachable.add(term.falseBlockId)) q.addLast(term.falseBlockId)
                        }
                        is IrTerminator.Switch -> {
                            for ((_, target) in term.cases) {
                                if (reachable.add(target)) q.addLast(target)
                            }
                            if (reachable.add(term.defaultBlockId)) q.addLast(term.defaultBlockId)
                        }
                        is IrTerminator.Return, is IrTerminator.Fault -> Unit
                    }
                }
                val liveBlocks = finishedBlocks.filter { it.id in reachable }
                return IrFunction(
                    id = fnId,
                    kotlinName = kotlinName,
                    moduleId = moduleId,
                    packageName = packageName,
                    params = params,
                    returnType = returnType,
                    locals = locals.toList(),
                    temps = temps.toList(),
                    arraySlots = arraySlots.toList(),
                    blocks = liveBlocks,
                    isEntry = isEntry,
                    isSyntheticInitializer = isSyntheticInitializer,
                    span = fnSpan,
                    structSlots = structSlots.toList(),
                    byteBufSlots = byteBufSlots.toList(),
                )
            }

            private fun lowerBlockStatements(statements: List<CheckedStmtV1>, expectValue: Boolean): IrAtom? {
                scopeStack.addLast(LinkedHashMap())
                try {
                    var lastValue: IrAtom? = null
                    for ((idx, stmt) in statements.withIndex()) {
                        if (!blockOpen) break
                        val isLast = idx == statements.lastIndex
                        if (expectValue && isLast) {
                            lastValue = when (stmt) {
                                is CheckedExprStmtV1 -> lowerExpr(stmt.expr)
                                is CheckedBlockStmtV1 -> lowerBlockValue(stmt.block, expectedType = null)
                                else -> {
                                    lowerStmt(stmt)
                                    null
                                }
                            }
                        } else {
                            lowerStmt(stmt)
                        }
                    }
                    return lastValue
                } finally {
                    scopeStack.removeLast()
                }
            }

            private fun lowerBlockValue(block: CheckedBlockV1, expectedType: IrType?): IrAtom? {
                scopeStack.addLast(LinkedHashMap())
                try {
                    for (i in 0 until block.statements.size - 1) {
                        if (!blockOpen) return null
                        lowerStmt(block.statements[i])
                    }
                    if (!blockOpen || block.statements.isEmpty()) return null
                    return when (val last = block.statements.last()) {
                        is CheckedExprStmtV1 ->
                            if (expectedType != null) lowerExprWithCoercion(last.expr, expectedType)
                            else lowerExpr(last.expr)
                        is CheckedBlockStmtV1 -> lowerBlockValue(last.block, expectedType)
                        else -> {
                            lowerStmt(last)
                            null
                        }
                    }
                } finally {
                    scopeStack.removeLast()
                }
            }

            private fun lowerStmt(stmt: CheckedStmtV1) {
                when (stmt) {
                    is CheckedVarDeclV1 -> lowerVarDecl(stmt)
                    is CheckedAssignV1 -> lowerAssign(stmt)
                    is CheckedReturnV1 -> lowerReturn(stmt)
                    is CheckedBreakV1 -> lowerBreak(stmt)
                    is CheckedContinueV1 -> lowerContinue(stmt)
                    is CheckedWhileV1 -> lowerWhile(stmt)
                    is CheckedDoWhileV1 -> lowerDoWhile(stmt)
                    is CheckedForV1 -> lowerFor(stmt)
                    is CheckedExprStmtV1 -> {
                        when (val expr = stmt.expr) {
                            is CheckedIfV1 -> lowerIfStmt(expr)
                            is CheckedWhenV1 -> lowerWhenStmt(expr)
                            else -> lowerExpr(expr)
                        }
                    }
                    is CheckedBlockStmtV1 -> {
                        lowerBlockStatements(stmt.block.statements, expectValue = false)
                    }
                    is CheckedUnsupportedStmtV1 -> {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-UNSUPPORTED-STMT",
                            span = stmt.span,
                            reason = "Unsupported statement '${stmt.nodeKind}': ${stmt.detail}",
                        )
                    }
                }
            }

            private fun lowerVarDecl(decl: CheckedVarDeclV1) {
                val initExpr = decl.initialValue

                // Phase 7: Local reusable lazy Sequence variable: `val seq = samples.asSequence().filter { ... }`
                if (isPhase7 && initExpr != null && (decl.type.name == "Sequence" || initExpr.type.name == "Sequence")) {
                    if (decl.isMutable) {
                        errors += IrAllowlistError(
                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                            span = decl.span,
                            reason = "Mutable 'var' Sequence local '${decl.name}' is rejected; use immutable 'val' sequence pipeline",
                        )
                        return
                    }
                    val plan = tryLowerSequenceExpr(initExpr) ?: return
                    localSeqPlans[decl.transformedRefName] = plan
                    return
                }

                // Phase 7: Local synchronous lambda binding: `val f = { acc += 1 }`
                if (isPhase7 && initExpr is CheckedLambdaV1) {
                    if (decl.isMutable) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-FUNCTION-TYPE",
                            span = decl.span,
                            reason = "Mutable 'var' lambda variable '${decl.name}' is rejected; use immutable 'val' or bounded callback",
                        )
                        return
                    }
                    localLambdaVals[decl.transformedRefName] = initExpr
                    return
                }

                val declCheckedType = if (decl.type.name == "<Unknown>" && initExpr != null) initExpr.type else decl.type
                val irType = lowerType(
                    declCheckedType,
                    decl.span,
                    allowUnit = false,
                    allowArray = true,
                    typeSubst = typeSubst,
                ) ?: return

                if (irType is IrType.IntArray && decl.isMutable) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ARRAY-REASSIGN",
                        span = decl.span,
                        reason = "Mutable 'var' local of type IntArray ('${decl.name}') is rejected to prevent loop-slot aliasing across iterations",
                    )
                    return
                }

                // Track compile-time const local Int val for IntArray(n) / take(n)
                if (!decl.isMutable && initExpr != null && irType === IrType.I32) {
                    evalConstIntWithLocals(initExpr)?.let { localConstInts[decl.transformedRefName] = it }
                }

                val matchingGlobal = if (isEntry && defaultEvalStack.isEmpty() && scopeStack.size <= 2) {
                    irGlobalsByRef[decl.transformedRefName]
                } else null
                if (matchingGlobal != null) {
                    if (initExpr != null) {
                        val initVal = lowerExprWithCoercion(initExpr, matchingGlobal.type) ?: return
                        emitStmt(IrStmt.StoreGlobal(matchingGlobal.id, initVal, decl.span))
                    }
                    return
                }

                if (initExpr == null) {
                    declareLocal(decl.name, decl.transformedRefName, irType, decl.isMutable, decl.span)
                    return
                }
                val initVal = lowerExprWithCoercion(initExpr, irType) ?: return
                val effectiveType = when {
                    irType is IrType.IntArray && initVal.type is IrType.IntArray -> initVal.type
                    irType is IrType.StrView && initVal.type is IrType.StrView -> {
                        if (decl.isMutable) IrType.StrView(maxByteLength = null) else initVal.type
                    }
                    else -> irType
                }
                val local = declareLocal(decl.name, decl.transformedRefName, effectiveType, decl.isMutable, decl.span)
                fixedArrayLengthOf(initVal)?.let { fixedLenByLocalId[local.id] = it }
                if (!decl.isMutable) {
                    maxStrBytesOf(initVal)?.let { maxStrBytesByLocalId[local.id] = it }
                }
                emitStmt(IrStmt.StoreLocal(local.id, initVal, decl.span))
            }

            private fun evalConstIntWithLocals(expr: CheckedExprV1): Int? = when (expr) {
                is CheckedVarRefV1 -> localConstInts[expr.transformedRefName] ?: scalarConstantGlobals[expr.transformedRefName]
                else -> evalConstIntOrNull(expr)
            }

            private fun lowerAssign(assign: CheckedAssignV1) {
                // Phase 7: Support operator-overloaded assignments (`a[i] = v` via user `set`, `a += b` via `plusAssign` / `plus`)!
                if (assign.wholeCall != null) {
                    if (!isPhase7) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-OVERLOADED-ASSIGN",
                            span = assign.span,
                            reason = "Operator-overloaded assignment '${assign.operator}' is rejected in Phase 5",
                        )
                        return
                    }
                    lowerCall(assign.wholeCall!!)
                    return
                }
                if (assign.preAssignCall != null) {
                    if (!isPhase7) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-OVERLOADED-ASSIGN",
                            span = assign.span,
                            reason = "Operator-overloaded assignment '${assign.operator}' is rejected in Phase 5",
                        )
                        return
                    }
                    // M3: Evaluate compound-assignment target subject (and index) ONCE into temps so
                    // side-effecting targets like `getBox().v += Vec2(1, 2)` never double-evaluate!
                    val preCall = assign.preAssignCall!!
                    when (val target = assign.target) {
                        is CheckedNavigationV1 -> {
                            if (target.operator != ".") {
                                errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", assign.span, "Unsupported compound assignment target '.${target.memberName}'")
                                return
                            }
                            val subj = lowerExpr(target.subject) ?: return
                            val sType = subj.type as? IrType.StructRef ?: run {
                                errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", target.span, "Cannot mutate property '.${target.memberName}' on ${subj.type.displayName}")
                                return
                            }
                            if (sType.structId == XorWowRandomIr.RANDOM_STRUCT_ID) {
                                errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", target.span, "Direct field mutation on internal 'Random' state is not allowed")
                                return
                            }
                            val sdef = structsById[sType.structId] ?: return
                            val field = sdef.fields.firstOrNull { it.name == target.memberName } ?: return
                            if (!field.isMutable) {
                                errors += IrAllowlistError("KOTL-IR-IMMUT-FIELD", assign.span, "Cannot reassign val field '${sdef.kotlinName}.${field.name}'")
                                return
                            }
                            val curVal = evalTemp(IrExpr.FieldGet(subj, sType.structId, field.index, field.type, target.span))
                            val argAtoms = preCall.arguments.map { lowerExpr(it.value) ?: return }
                            val computed = lowerResolvedOperatorCall(preCall, curVal, argAtoms) ?: return
                            emitStmt(IrStmt.FieldSet(subj, sType.structId, field.index, ensureExactOrAssignable(computed, field.type, assign.span), assign.span))
                            return
                        }
                        is CheckedIndexOpV1 -> {
                            if (target.indices.size != 1) {
                                errors += IrAllowlistError("KOTL-IR-MULTI-INDEX", target.span, "Multi-dimensional indexing is rejected")
                                return
                            }
                            val subj = lowerExpr(target.subject) ?: return
                            val idx = lowerExpr(target.indices[0]) ?: return
                            val curVal = if (subj.type is IrType.IntArray) {
                                evalTemp(IrExpr.ArrayGet(subj, ensureExactOrAssignable(idx, IrType.I32, target.span), target.span))
                            } else if (target.getCall != null) {
                                lowerResolvedOperatorCall(target.getCall!!, subj, listOf(idx)) ?: return
                            } else {
                                errors += IrAllowlistError("KOTL-IR-INDEX-TARGET", target.span, "Unsupported indexed compound assignment on ${subj.type.displayName}")
                                return
                            }
                            val argAtoms = preCall.arguments.map { lowerExpr(it.value) ?: return }
                            val computed = lowerResolvedOperatorCall(preCall, curVal, argAtoms) ?: return
                            if (subj.type is IrType.IntArray) {
                                emitStmt(IrStmt.ArraySet(subj, ensureExactOrAssignable(idx, IrType.I32, assign.span), ensureExactOrAssignable(computed, IrType.I32, assign.span), assign.span))
                            } else if (assign.assignCall != null) {
                                lowerResolvedOperatorCall(assign.assignCall!!, subj, listOf(idx, computed))
                            } else {
                                errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", assign.span, "Missing set operator for indexed compound assignment")
                            }
                            return
                        }
                        else -> {
                            val computed = lowerCall(preCall) ?: return
                            lowerDirectAssignValue(target, computed, assign.span)
                            return
                        }
                    }
                }

                val op = assign.operator
                when (val target = assign.target) {
                    is CheckedVarRefV1 -> {
                        // Phase 7: Member property write on `this` inside class method (`count = 3`, `count += 1`)!
                        if (target.isPropertyOfThis) {
                            if (!isPhase7 || ownerStructId == null) {
                                errors += IrAllowlistError(
                                    code = "KOTL-IR-THIS-PROP",
                                    span = target.span,
                                    reason = "Member property assignment '${target.name}' is rejected in Phase 5",
                                )
                                return
                            }
                            val thisAtom = paramsByRef["this"]?.let { IrAtom.ParamRef(it.index, it.name, it.type) } ?: return
                            lowerStructFieldAssign(thisAtom, ownerStructId, target.name, op, assign.value, assign.span)
                            return
                        }

                        // Phase 7: Write to a captured mutable cell parameter (`*cap_acc = ...`)!
                        val capEntry = captureParamRefToIndex[target.transformedRefName]
                        if (capEntry != null && capEntry.second is IrType.MutCell) {
                            val cellAtom = IrAtom.ParamRef(capEntry.first, "__cap_${capEntry.first}", capEntry.second)
                            val innerType = (capEntry.second as IrType.MutCell).inner
                            val finalVal = if (op == "=") {
                                lowerExprWithCoercion(assign.value, innerType) ?: return
                            } else {
                                val curTemp = evalTemp(IrExpr.LoadCell(cellAtom, target.span))
                                val rhsAtom = lowerExprWithCoercion(assign.value, innerType) ?: return
                                lowerCompoundArith(op, curTemp, rhsAtom, innerType, assign.span) ?: return
                            }
                            emitStmt(IrStmt.StoreCell(cellAtom, finalVal, assign.span))
                            return
                        }

                        val local = resolveLocalByRef(target.transformedRefName)
                        val global = if (local == null) irGlobalsByRef[target.transformedRefName] else null
                        if (local == null && global == null) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-UNRESOLVED-ASSIGN",
                                span = target.span,
                                reason = "Unresolved assignment target '${target.name}' (ref='${target.transformedRefName}')",
                            )
                            return
                        }
                        val targetType = local?.type ?: global!!.type
                        if (targetType is IrType.IntArray) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-ARRAY-REASSIGN",
                                span = assign.span,
                                reason = "Reassigning IntArray variable '${target.name}' is rejected",
                            )
                            return
                        }
                        val finalVal = if (op == "=") {
                            lowerExprWithCoercion(assign.value, targetType) ?: return
                        } else {
                            val currentAtom: IrAtom = local?.let { IrAtom.LocalRef(it.id, it.name, it.type) }
                                ?: IrAtom.GlobalRef(global!!.id, global.type)
                            val curTemp = evalTemp(IrExpr.Atom(currentAtom, target.span))
                            val rhsAtom = lowerExprWithCoercion(assign.value, targetType) ?: return
                            lowerCompoundArith(op, curTemp, rhsAtom, targetType, assign.span) ?: return
                        }
                        if (local != null) {
                            emitStmt(IrStmt.StoreLocal(local.id, finalVal, assign.span))
                        } else {
                            emitStmt(IrStmt.StoreGlobal(global!!.id, finalVal, assign.span))
                        }
                    }
                    is CheckedNavigationV1 -> {
                        if (!isPhase7 || target.operator != ".") {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-ASSIGN-TARGET",
                                span = assign.span,
                                reason = "Property assignment '.${target.memberName}' is rejected",
                            )
                            return
                        }
                        val subjAtom = lowerExpr(target.subject) ?: return
                        val sType = subjAtom.type
                        if (sType !is IrType.StructRef) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-ASSIGN-TARGET",
                                span = target.span,
                                reason = "Cannot mutate property '.${target.memberName}' on non-mutable-ref type ${sType.displayName}",
                            )
                            return
                        }
                        lowerStructFieldAssign(subjAtom, sType.structId, target.memberName, op, assign.value, assign.span)
                    }
                    is CheckedIndexOpV1 -> {
                        if (target.indices.size != 1) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-MULTI-INDEX",
                                span = target.span,
                                reason = "Multi-dimensional indexing is rejected",
                            )
                            return
                        }
                        // Phase 7: User-defined `operator fun set` on custom class!
                        val assignCall = assign.assignCall
                        if (isPhase7 && assignCall != null && target.subject.type.name != "IntArray") {
                            if (op == "=") {
                                lowerCall(assignCall)
                                return
                            } else if (target.getCall != null) {
                                val recvAtom = lowerExpr(target.subject) ?: return
                                val idxAtom = lowerExpr(target.indices[0]) ?: return
                                val curVal = lowerResolvedOperatorCall(target.getCall!!, recvAtom, listOf(idxAtom)) ?: return
                                val rhsAtom = lowerExprWithCoercion(assign.value, curVal.type) ?: return
                                val newVal = lowerCompoundArith(op, curVal, rhsAtom, curVal.type, assign.span) ?: return
                                lowerResolvedOperatorCall(assignCall, recvAtom, listOf(idxAtom, newVal))
                                return
                            }
                        }

                        val arrAtom = lowerExpr(target.subject) ?: return
                        if (arrAtom.type !is IrType.IntArray) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-INDEX-TARGET",
                                span = target.span,
                                reason = "Indexed assignment is only supported on IntArray or classes with operator fun set, got ${arrAtom.type.displayName}",
                            )
                            return
                        }
                        val idxAtom = lowerExprWithCoercion(target.indices[0], IrType.I32) ?: return
                        val finalVal = if (op == "=") {
                            lowerExprWithCoercion(assign.value, IrType.I32) ?: return
                        } else {
                            val curVal = evalTemp(IrExpr.ArrayGet(arrAtom, idxAtom, target.span))
                            val rhsVal = lowerExprWithCoercion(assign.value, IrType.I32) ?: return
                            lowerCompoundArith(op, curVal, rhsVal, IrType.I32, assign.span) ?: return
                        }
                        emitStmt(IrStmt.ArraySet(arrAtom, idxAtom, finalVal, assign.span))
                    }
                    else -> {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-ASSIGN-TARGET",
                            span = assign.span,
                            reason = "Unsupported assignment target",
                        )
                    }
                }
            }

            private fun lowerDirectAssignValue(target: CheckedExprV1, valueAtom: IrAtom, span: SourceSpan) {
                when (target) {
                    is CheckedVarRefV1 -> {
                        if (target.isPropertyOfThis && ownerStructId != null) {
                            val thisAtom = paramsByRef["this"]?.let { IrAtom.ParamRef(it.index, it.name, it.type) } ?: return
                            val sdef = structsById[ownerStructId] ?: return
                            val field = sdef.fields.firstOrNull { it.name == target.name } ?: return
                            emitStmt(IrStmt.FieldSet(thisAtom, ownerStructId, field.index, ensureExactOrAssignable(valueAtom, field.type, span), span))
                            return
                        }
                        val cap = captureParamRefToIndex[target.transformedRefName]
                        if (cap != null && cap.second is IrType.MutCell) {
                            val cellAtom = IrAtom.ParamRef(cap.first, "__cap_${cap.first}", cap.second)
                            emitStmt(IrStmt.StoreCell(cellAtom, ensureExactOrAssignable(valueAtom, (cap.second as IrType.MutCell).inner, span), span))
                            return
                        }
                        val local = resolveLocalByRef(target.transformedRefName)
                        if (local != null) {
                            emitStmt(IrStmt.StoreLocal(local.id, ensureExactOrAssignable(valueAtom, local.type, span), span))
                            return
                        }
                        val global = irGlobalsByRef[target.transformedRefName]
                        if (global != null) {
                            emitStmt(IrStmt.StoreGlobal(global.id, ensureExactOrAssignable(valueAtom, global.type, span), span))
                            return
                        }
                    }
                    is CheckedNavigationV1 -> {
                        val subj = lowerExpr(target.subject) ?: return
                        val sType = subj.type as? IrType.StructRef ?: return
                        if (sType.structId == XorWowRandomIr.RANDOM_STRUCT_ID) {
                            errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", span, "Direct field mutation on internal 'Random' state is not allowed")
                            return
                        }
                        val sdef = structsById[sType.structId] ?: return
                        val field = sdef.fields.firstOrNull { it.name == target.memberName } ?: return
                        emitStmt(IrStmt.FieldSet(subj, sType.structId, field.index, ensureExactOrAssignable(valueAtom, field.type, span), span))
                    }
                    else -> errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", span, "Unsupported direct assignment target")
                }
            }

            private fun lowerStructFieldAssign(
                targetAtom: IrAtom,
                structId: String,
                fieldName: String,
                op: String,
                rhsExpr: CheckedExprV1,
                span: SourceSpan,
            ) {
                if (structId == XorWowRandomIr.RANDOM_STRUCT_ID) {
                    errors += IrAllowlistError("KOTL-IR-ASSIGN-TARGET", span, "Direct field mutation on internal 'Random' state is not allowed")
                    return
                }
                val sdef = structsById[structId]
                val field = sdef?.fields?.firstOrNull { it.name == fieldName }
                if (sdef == null || field == null) {
                    errors += IrAllowlistError("KOTL-IR-UNKNOWN-FIELD", span, "Unknown field '$fieldName' on struct '$structId'")
                    return
                }
                if (!field.isMutable) {
                    errors += IrAllowlistError("KOTL-IR-IMMUT-FIELD", span, "Cannot reassign val field '${sdef.kotlinName}.$fieldName'")
                    return
                }
                val finalVal = if (op == "=") {
                    lowerExprWithCoercion(rhsExpr, field.type) ?: return
                } else {
                    val curVal = evalTemp(IrExpr.FieldGet(targetAtom, structId, field.index, field.type, span))
                    val rhsAtom = lowerExprWithCoercion(rhsExpr, field.type) ?: return
                    lowerCompoundArith(op, curVal, rhsAtom, field.type, span) ?: return
                }
                emitStmt(IrStmt.FieldSet(targetAtom, structId, field.index, finalVal, span))
            }

            private fun lowerCompoundArith(
                op: String,
                lhs: IrAtom,
                rhs: IrAtom,
                targetType: IrType,
                span: SourceSpan,
            ): IrAtom? {
                val binOp = when (op) {
                    "+=" -> IrBinaryOp.ADD
                    "-=" -> IrBinaryOp.SUB
                    "*=" -> IrBinaryOp.MUL
                    "/=" -> IrBinaryOp.DIV
                    "%=" -> IrBinaryOp.REM
                    else -> {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-ASSIGN-OP",
                            span = span,
                            reason = "Unsupported compound assignment operator '$op'",
                        )
                        return null
                    }
                }
                val (promotedL, promotedR, opType) = alignBinaryIntegers(lhs, rhs, span) ?: return null
                val res = evalTemp(IrExpr.Binary(binOp, promotedL, promotedR, opType, span))
                return ensureExactOrAssignable(res, targetType, span)
            }

            private fun lowerReturn(ret: CheckedReturnV1) {
                // M4: Match labeled return accurately against inlineReturnTargetStack from top down!
                if (ret.label.isNotEmpty()) {
                    var matched: InlineReturnTarget? = null
                    for (i in inlineReturnTargetStack.size - 1 downTo 0) {
                        if (inlineReturnTargetStack[i].label == ret.label) {
                            matched = inlineReturnTargetStack[i]
                            break
                        }
                    }
                    if (matched != null) {
                        val resTid = matched.resultTempId
                        if (resTid != null && ret.value != null) {
                            val expectedT = temps[resTid].type
                            val atom = lowerExprWithCoercion(ret.value!!, expectedT) ?: return
                            emitStmt(IrStmt.AssignTemp(resTid, expectedT, atom, ret.span))
                        } else if (ret.value != null) {
                            lowerExpr(ret.value!!)
                        }
                        emitXmmScopeExitsDownTo(matched.xmmScopeDepth, ret.span)
                        terminate(IrTerminator.Goto(matched.exitBlockId, ret.span))
                        return
                    }
                    if (ret.label != kotlinName || inlineReturnTargetStack.any { !it.allowNonLocal }) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-LABELED-RETURN",
                            span = ret.span,
                            reason = "Unmatched or unsupported labeled return '@${ret.label}'",
                        )
                        return
                    }
                } else if (inlineReturnTargetStack.any { !it.allowNonLocal }) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NONLOCAL-RETURN",
                        span = ret.span,
                        reason = "Non-local bare 'return' inside non-inline lambda is rejected; use labeled 'return@<label>'",
                    )
                    return
                }
                if (returnType === IrType.UNIT || returnType === IrType.VOID) {
                    val retVal = ret.value
                    if (retVal != null) {
                        lowerExpr(retVal)
                    }
                    emitXmmScopeExitsDownTo(0, ret.span)
                    terminate(IrTerminator.Return(null, ret.span))
                } else {
                    val expr = ret.value
                    if (expr == null) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-EMPTY-RETURN",
                            span = ret.span,
                            reason = "Missing return value in function '$kotlinName' returning ${returnType.displayName}",
                        )
                        return
                    }
                    val atom = lowerExprWithCoercion(expr, returnType) ?: return
                    emitXmmScopeExitsDownTo(0, ret.span)
                    terminate(IrTerminator.Return(atom, ret.span))
                }
            }

            private fun resolveLoop(label: String, span: SourceSpan, kind: String): LoopTarget? {
                if (loopStack.isEmpty()) {
                    errors += IrAllowlistError("KOTL-IR-LOOP-CONTROL", span, "'$kind' outside of loop")
                    return null
                }
                if (label.isEmpty()) return loopStack.last()
                for (i in loopStack.size - 1 downTo 0) {
                    if (loopStack[i].label == label) return loopStack[i]
                }
                errors += IrAllowlistError("KOTL-IR-LOOP-LABEL", span, "Unknown loop label '@$label' for '$kind'")
                return null
            }

            private fun lowerBreak(brk: CheckedBreakV1) {
                val loop = resolveLoop(brk.label, brk.span, "break") ?: return
                emitXmmScopeExitsDownTo(loop.xmmScopeDepth, brk.span)
                terminate(IrTerminator.Goto(loop.breakBlockId, brk.span))
            }

            private fun lowerContinue(cont: CheckedContinueV1) {
                val loop = resolveLoop(cont.label, cont.span, "continue") ?: return
                emitXmmScopeExitsDownTo(loop.xmmScopeDepth, cont.span)
                terminate(IrTerminator.Goto(loop.continueBlockId, cont.span))
            }

            private fun lowerWhile(stmt: CheckedWhileV1) {
                val headerId = allocBlockId()
                val bodyId = allocBlockId()
                val exitId = allocBlockId()

                terminate(IrTerminator.Goto(headerId, stmt.span))

                val condExpr = stmt.condition
                val isInfiniteTrue = condExpr is CheckedBooleanLiteralV1 && condExpr.value
                startBlock(headerId, "while_hdr")
                if (isInfiniteTrue) {
                    terminate(IrTerminator.Goto(bodyId, condExpr.span))
                } else {
                    val condAtom = lowerExprWithCoercion(condExpr, IrType.BOOL)
                    if (condAtom != null) {
                        terminate(IrTerminator.Branch(condAtom, bodyId, exitId, condExpr.span))
                    } else {
                        terminate(IrTerminator.Goto(exitId, stmt.span))
                    }
                }

                startBlock(bodyId, "while_body")
                loopStack.addLast(LoopTarget(stmt.label, continueBlockId = headerId, breakBlockId = exitId, xmmScopeDepth = activeXmmScopes.size))
                try {
                    stmt.body?.let { lowerBlockStatements(it.statements, expectValue = false) }
                } finally {
                    loopStack.removeLast()
                }
                if (blockOpen) {
                    terminate(IrTerminator.Goto(headerId, stmt.span))
                }

                startBlock(exitId, "while_exit")
            }

            private fun lowerDoWhile(stmt: CheckedDoWhileV1) {
                val bodyId = allocBlockId()
                val condId = allocBlockId()
                val exitId = allocBlockId()

                terminate(IrTerminator.Goto(bodyId, stmt.span))

                startBlock(bodyId, "dowhile_body")
                loopStack.addLast(LoopTarget(stmt.label, continueBlockId = condId, breakBlockId = exitId, xmmScopeDepth = activeXmmScopes.size))
                try {
                    stmt.body?.let { lowerBlockStatements(it.statements, expectValue = false) }
                } finally {
                    loopStack.removeLast()
                }
                if (blockOpen) {
                    terminate(IrTerminator.Goto(condId, stmt.span))
                }

                startBlock(condId, "dowhile_cond")
                val condAtom = lowerExprWithCoercion(stmt.condition, IrType.BOOL)
                if (condAtom != null) {
                    terminate(IrTerminator.Branch(condAtom, bodyId, exitId, stmt.condition.span))
                } else {
                    terminate(IrTerminator.Goto(exitId, stmt.span))
                }

                startBlock(exitId, "dowhile_exit")
            }

            private fun lowerFor(stmt: CheckedForV1) {
                if (stmt.variables.size != 1) {
                    errors += IrAllowlistError("KOTL-IR-FOR-DESTRUCTURE", stmt.span, "Destructuring for-loop variables are rejected")
                    return
                }
                val loopVar = stmt.variables.single()
                val subject = stmt.subject

                // 1. `arr.indices` -> `0 until arr.size`
                if (subject is CheckedNavigationV1 && subject.operator == "." && subject.memberName == "indices") {
                    val arrAtom = lowerExpr(subject.subject) ?: return
                    if (arrAtom.type !is IrType.IntArray) {
                        errors += IrAllowlistError("KOTL-IR-FOR-SUBJECT", subject.span, "'.indices' for-loop is only supported on IntArray")
                        return
                    }
                    val endAtom = evalTemp(IrExpr.ArrayLen(arrAtom, subject.span))
                    emitRangeForLoop(
                        loopVarName = loopVar.name,
                        loopVarRef = loopVar.transformedRefName,
                        loopVarSpan = loopVar.span,
                        varType = IrType.I32,
                        startAtom = IrAtom.ConstI32(0),
                        endAtom = endAtom,
                        kind = RangeKind.EXCLUSIVE,
                        body = stmt.body,
                        label = stmt.label,
                        span = stmt.span,
                    )
                    return
                }

                // 2. Range forms: `a..b`, `a..<b`, `a until b`, `a downTo b`
                val rangeParts = extractRange(subject)
                if (rangeParts != null) {
                    val (startExpr, endExpr, kind) = rangeParts
                    val varType = if (loopVar.type.name == "Long" ||
                        startExpr.type.name == "Long" ||
                        endExpr.type.name == "Long"
                    ) IrType.I64 else IrType.I32
                    val startAtom = lowerExprWithCoercion(startExpr, varType) ?: return
                    val endAtom = lowerExprWithCoercion(endExpr, varType) ?: return
                    emitRangeForLoop(
                        loopVarName = loopVar.name,
                        loopVarRef = loopVar.transformedRefName,
                        loopVarSpan = loopVar.span,
                        varType = varType,
                        startAtom = startAtom,
                        endAtom = endAtom,
                        kind = kind,
                        body = stmt.body,
                        label = stmt.label,
                        span = stmt.span,
                    )
                    return
                }

                // 3. Direct element iteration over `IntArray` (or bounded eager `List<Int>`): `for (x in arr)`
                if ((subject.type.name == "IntArray" || (isPhase7 && subject.type.name == "List" && subject.type.arguments.singleOrNull()?.name == "Int")) && !subject.type.isNullable) {
                    val arrAtom = lowerExpr(subject) ?: return
                    if (arrAtom.type !is IrType.IntArray) return
                    val lenAtom = evalTemp(IrExpr.ArrayLen(arrAtom, subject.span))
                    val idxLocal = declareLocal("__for_idx_${locals.size}", "__for_idx_${locals.size}", IrType.I32, true, stmt.span)
                    emitStmt(IrStmt.StoreLocal(idxLocal.id, IrAtom.ConstI32(0), stmt.span))
                    val headerId = allocBlockId()
                    val bodyId = allocBlockId()
                    val stepId = allocBlockId()
                    val exitId = allocBlockId()
                    terminate(IrTerminator.Goto(headerId, stmt.span))

                    startBlock(headerId, "for_arr_hdr")
                    val idxVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), stmt.span))
                    val cmp = evalTemp(IrExpr.Binary(IrBinaryOp.LT, idxVal, lenAtom, IrType.BOOL, stmt.span))
                    terminate(IrTerminator.Branch(cmp, bodyId, exitId, stmt.span))

                    startBlock(bodyId, "for_arr_body")
                    scopeStack.addLast(LinkedHashMap())
                    loopStack.addLast(LoopTarget(stmt.label, continueBlockId = stepId, breakBlockId = exitId, xmmScopeDepth = activeXmmScopes.size))
                    try {
                        val bodyIdxAtom = IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32)
                        val elem = evalTemp(IrExpr.ArrayGet(arrAtom, bodyIdxAtom, loopVar.span))
                        val elemLocal = declareLocal(loopVar.name, loopVar.transformedRefName, IrType.I32, false, loopVar.span)
                        emitStmt(IrStmt.StoreLocal(elemLocal.id, elem, loopVar.span))
                        lowerBlockStatements(stmt.body.statements, expectValue = false)
                    } finally {
                        loopStack.removeLast()
                        scopeStack.removeLast()
                    }
                    if (blockOpen) terminate(IrTerminator.Goto(stepId, stmt.span))

                    startBlock(stepId, "for_arr_step")
                    val nextIdx = evalTemp(
                        IrExpr.Binary(
                            IrBinaryOp.ADD,
                            IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32),
                            IrAtom.ConstI32(1),
                            IrType.I32,
                            stmt.span,
                        )
                    )
                    emitStmt(IrStmt.StoreLocal(idxLocal.id, nextIdx, stmt.span))
                    terminate(IrTerminator.Goto(headerId, stmt.span))

                    startBlock(exitId, "for_arr_exit")
                    return
                }

                errors += IrAllowlistError(
                    code = "KOTL-IR-FOR-SUBJECT",
                    span = subject.span,
                    reason = "For-loop subject of type '${subject.type.descriptiveName()}' is rejected (allowed: a..b, a until b, a..<b, a downTo b, arr.indices, IntArray)",
                )
            }

            private fun extractRange(expr: CheckedExprV1): Triple<CheckedExprV1, CheckedExprV1, RangeKind>? = when (expr) {
                is CheckedBinaryOpV1 -> when (expr.operator) {
                    ".." -> Triple(expr.left, expr.right, RangeKind.INCLUSIVE)
                    "..<" -> Triple(expr.left, expr.right, RangeKind.EXCLUSIVE)
                    else -> null
                }
                is CheckedInfixOpV1 -> when {
                    expr.name == "until" && expr.right != null -> Triple(expr.left, expr.right!!, RangeKind.EXCLUSIVE)
                    expr.name == "downTo" && expr.right != null -> Triple(expr.left, expr.right!!, RangeKind.DOWN_TO)
                    else -> null
                }
                is CheckedCallV1 -> if (expr.receiver != null && expr.arguments.size == 1 && expr.transformedRefName !in allFunctionsByRef) {
                    when (expr.functionName) {
                        "rangeTo" -> Triple(expr.receiver!!, expr.arguments[0].value, RangeKind.INCLUSIVE)
                        "until", "rangeUntil" -> Triple(expr.receiver!!, expr.arguments[0].value, RangeKind.EXCLUSIVE)
                        "downTo" -> Triple(expr.receiver!!, expr.arguments[0].value, RangeKind.DOWN_TO)
                        else -> null
                    }
                } else null
                else -> null
            }

            private fun emitRangeForLoop(
                loopVarName: String,
                loopVarRef: String,
                loopVarSpan: SourceSpan,
                varType: IrType,
                startAtom: IrAtom,
                endAtom: IrAtom,
                kind: RangeKind,
                body: CheckedBlockV1,
                label: String?,
                span: SourceSpan,
            ) {
                val oneAtom: IrAtom = if (varType === IrType.I64) IrAtom.ConstI64(1L) else IrAtom.ConstI32(1)
                val bodyId = allocBlockId()
                val stepId = allocBlockId()
                val exitId = allocBlockId()

                scopeStack.addLast(LinkedHashMap())
                try {
                    val iterLocal = declareLocal(loopVarName, loopVarRef, varType, isMutable = true, span = loopVarSpan)
                    emitStmt(IrStmt.StoreLocal(iterLocal.id, startAtom, span))

                    when (kind) {
                        RangeKind.EXCLUSIVE -> {
                            val headerId = allocBlockId()
                            terminate(IrTerminator.Goto(headerId, span))

                            startBlock(headerId, "for_hdr")
                            val cur = evalTemp(IrExpr.Atom(IrAtom.LocalRef(iterLocal.id, iterLocal.name, varType), span))
                            val cond = evalTemp(IrExpr.Binary(IrBinaryOp.LT, cur, endAtom, IrType.BOOL, span))
                            terminate(IrTerminator.Branch(cond, bodyId, exitId, span))

                            startBlock(bodyId, "for_body")
                            loopStack.addLast(LoopTarget(label, continueBlockId = stepId, breakBlockId = exitId, xmmScopeDepth = activeXmmScopes.size))
                            try {
                                lowerBlockStatements(body.statements, expectValue = false)
                            } finally {
                                loopStack.removeLast()
                            }
                            if (blockOpen) terminate(IrTerminator.Goto(stepId, span))

                            startBlock(stepId, "for_step")
                            val curStep = evalTemp(IrExpr.Atom(IrAtom.LocalRef(iterLocal.id, iterLocal.name, varType), span))
                            val nextVal = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, curStep, oneAtom, varType, span))
                            emitStmt(IrStmt.StoreLocal(iterLocal.id, nextVal, span))
                            terminate(IrTerminator.Goto(headerId, span))
                        }
                        RangeKind.INCLUSIVE, RangeKind.DOWN_TO -> {
                            val initCmpOp = if (kind == RangeKind.INCLUSIVE) IrBinaryOp.LE else IrBinaryOp.GE
                            val stepOp = if (kind == RangeKind.INCLUSIVE) IrBinaryOp.ADD else IrBinaryOp.SUB
                            val enterCond = evalTemp(IrExpr.Binary(initCmpOp, startAtom, endAtom, IrType.BOOL, span))
                            terminate(IrTerminator.Branch(enterCond, bodyId, exitId, span))

                            startBlock(bodyId, "for_body")
                            loopStack.addLast(LoopTarget(label, continueBlockId = stepId, breakBlockId = exitId, xmmScopeDepth = activeXmmScopes.size))
                            try {
                                lowerBlockStatements(body.statements, expectValue = false)
                            } finally {
                                loopStack.removeLast()
                            }
                            if (blockOpen) terminate(IrTerminator.Goto(stepId, span))

                            startBlock(stepId, "for_step")
                            val curStep = evalTemp(IrExpr.Atom(IrAtom.LocalRef(iterLocal.id, iterLocal.name, varType), span))
                            val doneCond = evalTemp(IrExpr.Binary(IrBinaryOp.EQ, curStep, endAtom, IrType.BOOL, span))
                            val incId = allocBlockId()
                            terminate(IrTerminator.Branch(doneCond, exitId, incId, span))

                            startBlock(incId, "for_inc")
                            val nextVal = evalTemp(IrExpr.Binary(stepOp, curStep, oneAtom, varType, span))
                            emitStmt(IrStmt.StoreLocal(iterLocal.id, nextVal, span))
                            terminate(IrTerminator.Goto(bodyId, span))
                        }
                    }
                    startBlock(exitId, "for_exit")
                } finally {
                    scopeStack.removeLast()
                }
            }

            private fun lowerIfStmt(expr: CheckedIfV1) {
                val cond = lowerExprWithCoercion(expr.condition, IrType.BOOL) ?: return
                val thenId = allocBlockId()
                val elseId = if (expr.falseBlock != null) allocBlockId() else -1
                val mergeId = allocBlockId()

                terminate(IrTerminator.Branch(cond, thenId, if (elseId >= 0) elseId else mergeId, expr.span))

                startBlock(thenId, "if_then")
                expr.trueBlock?.let { lowerBlockStatements(it.statements, expectValue = false) }
                if (blockOpen) terminate(IrTerminator.Goto(mergeId, expr.span))

                if (elseId >= 0) {
                    startBlock(elseId, "if_else")
                    expr.falseBlock?.let { lowerBlockStatements(it.statements, expectValue = false) }
                    if (blockOpen) terminate(IrTerminator.Goto(mergeId, expr.span))
                }

                startBlock(mergeId, "if_merge")
            }

            private fun lowerIfExpr(expr: CheckedIfV1, expectedType: IrType?): IrAtom? {
                val resType = expectedType
                    ?: lowerType(expr.type, expr.span, allowUnit = true, allowArray = true, typeSubst = typeSubst)
                    ?: return null
                if (resType === IrType.UNIT || resType === IrType.VOID) {
                    lowerIfStmt(expr)
                    return IrAtom.ConstUnit
                }
                val cond = lowerExprWithCoercion(expr.condition, IrType.BOOL) ?: return null
                val resultTempId = newTemp(resType)
                val thenId = allocBlockId()
                val elseId = allocBlockId()
                val mergeId = allocBlockId()

                terminate(IrTerminator.Branch(cond, thenId, elseId, expr.span))

                startBlock(thenId, "if_then")
                val tVal = expr.trueBlock?.let { lowerBlockValue(it, resType) }
                if (blockOpen && tVal != null) {
                    val coerced = ensureExactOrAssignable(tVal, resType, expr.span)
                    emitStmt(IrStmt.AssignTemp(resultTempId, resType, coerced, expr.span))
                    terminate(IrTerminator.Goto(mergeId, expr.span))
                } else if (blockOpen) {
                    terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing value in if-then branch", expr.span))
                }

                startBlock(elseId, "if_else")
                val fVal = expr.falseBlock?.let { lowerBlockValue(it, resType) }
                if (blockOpen && fVal != null) {
                    val coerced = ensureExactOrAssignable(fVal, resType, expr.span)
                    emitStmt(IrStmt.AssignTemp(resultTempId, resType, coerced, expr.span))
                    terminate(IrTerminator.Goto(mergeId, expr.span))
                } else if (blockOpen) {
                    terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing value in if-else branch", expr.span))
                }

                startBlock(mergeId, "if_merge")
                return IrAtom.TempRef(resultTempId, resType)
            }

            private fun lowerWhenStmt(expr: CheckedWhenV1) {
                lowerWhenImpl(expr, resultType = null)
            }

            private fun lowerWhenExpr(expr: CheckedWhenV1, expectedType: IrType?): IrAtom? {
                val resType = expectedType
                    ?: lowerType(expr.type, expr.span, allowUnit = true, allowArray = true, typeSubst = typeSubst)
                    ?: return null
                if (resType === IrType.UNIT || resType === IrType.VOID) {
                    lowerWhenImpl(expr, resultType = null)
                    return IrAtom.ConstUnit
                }
                return lowerWhenImpl(expr, resultType = resType)
            }

            private fun evalConstSwitchKey(expr: CheckedExprV1, subjectType: IrType): Long? = when (subjectType) {
                IrType.I32 -> evalConstIntWithLocals(expr)?.toLong()
                IrType.I64 -> when (expr) {
                    is CheckedLongLiteralV1 -> expr.value
                    is CheckedIntLiteralV1 -> expr.value.toLong()
                    is CheckedUnaryOpV1 -> when (expr.operator) {
                        "+" -> evalConstSwitchKey(expr.operand, IrType.I64)
                        "-" -> {
                            val inner = expr.operand
                            if (inner is CheckedLongLiteralV1 && inner.value == Long.MIN_VALUE) Long.MIN_VALUE
                            else evalConstSwitchKey(inner, IrType.I64)?.let { -it }
                        }
                        else -> null
                    }
                    else -> null
                }
                IrType.U32 -> when (expr) {
                    is CheckedUIntLiteralV1 -> expr.value.toLong()
                    else -> null
                }
                IrType.U64 -> when (expr) {
                    is CheckedULongLiteralV1 -> expr.value.toLong()
                    else -> null
                }
                else -> null
            }

            private fun lowerWhenImpl(expr: CheckedWhenV1, resultType: IrType?): IrAtom? {
                scopeStack.addLast(LinkedHashMap())
                try {
                    val subjectAtom = expr.subjectExpr?.let { subExpr ->
                        val atom = lowerExpr(subExpr) ?: return null
                        val allowedSubj = atom.type.isScalarValue() || (isPhase7 && (atom.type is IrType.StrView || atom.type is IrType.Nullable))
                        if (!allowedSubj) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-WHEN-SUBJECT",
                                span = subExpr.span,
                                reason = "'when' subject type ${atom.type.displayName} is not supported",
                            )
                            return null
                        }
                        if (expr.subjectVarName != null && expr.subjectTransformedRefName != null) {
                            val local = declareLocal(
                                expr.subjectVarName!!,
                                expr.subjectTransformedRefName!!,
                                atom.type,
                                isMutable = false,
                                span = subExpr.span,
                            )
                            emitStmt(IrStmt.StoreLocal(local.id, atom, subExpr.span))
                            IrAtom.LocalRef(local.id, local.name, local.type)
                        } else {
                            atom
                        }
                    }

                    val resultTempId = resultType?.let { newTemp(it) }
                    val mergeId = allocBlockId()

                    // Fast path: emit native IrTerminator.Switch for integer `when` with >= 2 distinct constant cases!
                    if (subjectAtom != null && subjectAtom.type.isInteger()) {
                        var canSwitch = true
                        var elseEntry: com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenEntryV1? = null
                        val switchEntries = mutableListOf<Pair<List<Long>, com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenEntryV1>>()
                        val seenKeys = HashSet<Long>()
                        for (entry in expr.entries) {
                            if (entry.isElse || entry.conditions.isEmpty()) {
                                elseEntry = entry
                                break
                            }
                            val entryKeys = mutableListOf<Long>()
                            for (cond in entry.conditions) {
                                if (cond.testKind != "Regular" || cond.call != null || cond.isNegated || cond.expression == null) {
                                    canSwitch = false
                                    break
                                }
                                val k = evalConstSwitchKey(cond.expression!!, subjectAtom.type)
                                if (k == null) {
                                    canSwitch = false
                                    break
                                }
                                // Preserve Kotlin first-match-wins semantics on duplicate case constants.
                                if (seenKeys.add(k)) {
                                    entryKeys += k
                                }
                            }
                            if (!canSwitch) break
                            if (entryKeys.isNotEmpty()) {
                                switchEntries += entryKeys to entry
                            }
                        }
                        if (canSwitch && seenKeys.size >= 2 && blockOpen) {
                            val cases = ArrayList<Pair<Long, Int>>(seenKeys.size)
                            val entryBodies = ArrayList<Pair<Int, com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckedWhenEntryV1>>(switchEntries.size)
                            for ((keys, entry) in switchEntries) {
                                val bid = allocBlockId()
                                for (k in keys) cases += k to bid
                                entryBodies += bid to entry
                            }
                            val defaultId = if (elseEntry != null || resultType != null) allocBlockId() else mergeId
                            terminate(IrTerminator.Switch(subjectAtom, cases, defaultId, expr.span))

                            for ((idx, pair) in entryBodies.withIndex()) {
                                val (bid, entry) = pair
                                startBlock(bid, "when_case_$idx")
                                if (resultType != null && resultTempId != null) {
                                    val v = lowerBlockValue(entry.body, resultType)
                                    if (blockOpen && v != null) {
                                        emitStmt(IrStmt.AssignTemp(resultTempId, resultType, ensureExactOrAssignable(v, resultType, entry.span), entry.span))
                                        terminate(IrTerminator.Goto(mergeId, entry.span))
                                    } else if (blockOpen) {
                                        terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing value in when branch", entry.span))
                                    }
                                } else {
                                    lowerBlockStatements(entry.body.statements, expectValue = false)
                                    if (blockOpen) terminate(IrTerminator.Goto(mergeId, entry.span))
                                }
                            }

                            if (elseEntry != null) {
                                startBlock(defaultId, "when_else")
                                if (resultType != null && resultTempId != null) {
                                    val v = lowerBlockValue(elseEntry.body, resultType)
                                    if (blockOpen && v != null) {
                                        emitStmt(IrStmt.AssignTemp(resultTempId, resultType, ensureExactOrAssignable(v, resultType, elseEntry.span), elseEntry.span))
                                        terminate(IrTerminator.Goto(mergeId, elseEntry.span))
                                    } else if (blockOpen) {
                                        terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing value in when else branch", elseEntry.span))
                                    }
                                } else {
                                    lowerBlockStatements(elseEntry.body.statements, expectValue = false)
                                    if (blockOpen) terminate(IrTerminator.Goto(mergeId, elseEntry.span))
                                }
                            } else if (resultType != null) {
                                startBlock(defaultId, "when_unmatched")
                                terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Non-exhaustive when expression", expr.span))
                            }

                            startBlock(mergeId, "when_merge")
                            return if (resultType != null && resultTempId != null) {
                                IrAtom.TempRef(resultTempId, resultType)
                            } else {
                                IrAtom.ConstUnit
                            }
                        }
                    }

                    var hasElse = false

                    for ((entryIdx, entry) in expr.entries.withIndex()) {
                        if (!blockOpen) break
                        if (entry.isElse || entry.conditions.isEmpty()) {
                            hasElse = true
                            if (resultType != null && resultTempId != null) {
                                val v = lowerBlockValue(entry.body, resultType)
                                if (blockOpen && v != null) {
                                    emitStmt(IrStmt.AssignTemp(resultTempId, resultType, ensureExactOrAssignable(v, resultType, entry.span), entry.span))
                                    terminate(IrTerminator.Goto(mergeId, entry.span))
                                } else if (blockOpen) {
                                    terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing value in when else branch", entry.span))
                                }
                            } else {
                                lowerBlockStatements(entry.body.statements, expectValue = false)
                                if (blockOpen) terminate(IrTerminator.Goto(mergeId, entry.span))
                            }
                            break
                        }

                        val bodyId = allocBlockId()
                        val nextEntryId = allocBlockId()

                        for ((cIdx, cond) in entry.conditions.withIndex()) {
                            if (cond.testKind != "Regular" || cond.call != null) {
                                errors += IrAllowlistError(
                                    code = "KOTL-IR-WHEN-COND",
                                    span = cond.span,
                                    reason = "'when' condition kind '${cond.testKind}' (call=${cond.call?.targetId}) is rejected",
                                )
                                return null
                            }
                            val condExpr = cond.expression ?: continue
                            val matchAtom: IrAtom = if (subjectAtom != null) {
                                val rhs = lowerExprWithCoercion(condExpr, subjectAtom.type) ?: return null
                                val cmp = lowerEqualityAtoms(subjectAtom, rhs, negate = false, span = cond.span) ?: return null
                                if (cond.isNegated) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, cmp, IrType.BOOL, cond.span)) else cmp
                            } else {
                                val b = lowerExprWithCoercion(condExpr, IrType.BOOL) ?: return null
                                if (cond.isNegated) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, b, IrType.BOOL, cond.span)) else b
                            }
                            val isLastCond = cIdx == entry.conditions.lastIndex
                            val falseTarget = if (isLastCond) nextEntryId else allocBlockId()
                            terminate(IrTerminator.Branch(matchAtom, bodyId, falseTarget, cond.span))
                            if (!isLastCond) {
                                startBlock(falseTarget, "when_c_${entryIdx}_${cIdx + 1}")
                            }
                        }

                        startBlock(bodyId, "when_body_$entryIdx")
                        if (resultType != null && resultTempId != null) {
                            val v = lowerBlockValue(entry.body, resultType)
                            if (blockOpen && v != null) {
                                emitStmt(IrStmt.AssignTemp(resultTempId, resultType, ensureExactOrAssignable(v, resultType, entry.span), entry.span))
                                terminate(IrTerminator.Goto(mergeId, entry.span))
                            } else if (blockOpen) {
                                terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing value in when branch", entry.span))
                            }
                        } else {
                            lowerBlockStatements(entry.body.statements, expectValue = false)
                            if (blockOpen) terminate(IrTerminator.Goto(mergeId, entry.span))
                        }

                        startBlock(nextEntryId, "when_next_$entryIdx")
                    }

                    if (blockOpen) {
                        if (resultType != null && !hasElse) {
                            terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Non-exhaustive when expression", expr.span))
                        } else {
                            terminate(IrTerminator.Goto(mergeId, expr.span))
                        }
                    }

                    startBlock(mergeId, "when_merge")
                    return if (resultType != null && resultTempId != null) {
                        IrAtom.TempRef(resultTempId, resultType)
                    } else {
                        IrAtom.ConstUnit
                    }
                } finally {
                    scopeStack.removeLast()
                }
            }

            fun lowerExprWithCoercion(expr: CheckedExprV1, expectedType: IrType): IrAtom? {
                // Phase 7: `null` literal coerced to expected `Nullable(T)`!
                if (isPhase7 && expr is CheckedNullLiteralV1 && expectedType is IrType.Nullable) {
                    return IrAtom.ConstNull(expectedType.inner)
                }
                if (expectedType === IrType.I64 && expr is CheckedIntLiteralV1) {
                    return IrAtom.ConstI64(expr.value.toLong())
                }
                if (expectedType === IrType.I32 && expr is CheckedUnaryOpV1 && expr.operator == "-") {
                    val inner = expr.operand
                    if (inner is CheckedLongLiteralV1 && inner.value == 2147483648L) {
                        return IrAtom.ConstI32(Int.MIN_VALUE)
                    }
                }
                if (expectedType === IrType.I64 && expr is CheckedUnaryOpV1 && expr.operator == "-") {
                    val inner = expr.operand
                    if (inner is CheckedIntLiteralV1) {
                        return IrAtom.ConstI64(-inner.value.toLong())
                    }
                }
                // Phase 7: Non-null expression coerced to expected `Nullable(T)`!
                if (isPhase7 && expectedType is IrType.Nullable && expr !is CheckedIfV1 && expr !is CheckedWhenV1 && expr !is CheckedElvisV1) {
                    if (expr is CheckedIntLiteralV1 && expectedType.inner === IrType.I64) {
                        return evalTemp(IrExpr.WrapNullable(IrAtom.ConstI64(expr.value.toLong()), IrType.I64, expr.span))
                    }
                    val atom = lowerExpr(expr) ?: return null
                    if (atom.type.isAssignableTo(expectedType)) return atom
                    if (atom.type.isAssignableTo(expectedType.inner)) {
                        return evalTemp(IrExpr.WrapNullable(atom, expectedType.inner, expr.span))
                    }
                    return ensureExactOrAssignable(atom, expectedType, expr.span)
                }
                val atom = when (expr) {
                    is CheckedIfV1 -> lowerIfExpr(expr, expectedType)
                    is CheckedWhenV1 -> lowerWhenExpr(expr, expectedType)
                    is CheckedElvisV1 -> lowerElvis(expr, expectedType)
                    else -> lowerExpr(expr)
                } ?: return null
                return ensureExactOrAssignable(atom, expectedType, expr.span)
            }

            private fun ensureExactOrAssignable(atom: IrAtom, expectedType: IrType, span: SourceSpan): IrAtom {
                if (atom.type.isAssignableTo(expectedType)) return atom
                if (isPhase7 && expectedType is IrType.Nullable && atom.type.isAssignableTo(expectedType.inner)) {
                    return evalTemp(IrExpr.WrapNullable(atom, expectedType.inner, span))
                }
                errors += IrAllowlistError(
                    code = "KOTL-IR-TYPE-MISMATCH",
                    span = span,
                    reason = "Expected ${expectedType.displayName}, got ${atom.type.displayName}",
                )
                return atom
            }

            private fun lowerExpr(expr: CheckedExprV1): IrAtom? = when (expr) {
                is CheckedIntLiteralV1 -> IrAtom.ConstI32(expr.value)
                is CheckedLongLiteralV1 -> IrAtom.ConstI64(expr.value)
                is CheckedUIntLiteralV1 -> IrAtom.ConstU32(expr.value)
                is CheckedULongLiteralV1 -> IrAtom.ConstU64(expr.value)
                is CheckedBooleanLiteralV1 -> IrAtom.ConstBool(expr.value)
                is CheckedFloatLiteralV1 -> {
                    errors += IrAllowlistError("KOTL-IR-NO-FLOAT", expr.span, "Float literal '${expr.value}f' is rejected under no-float profile")
                    null
                }
                is CheckedDoubleLiteralV1 -> {
                    errors += IrAllowlistError("KOTL-IR-NO-FLOAT", expr.span, "Double literal '${expr.value}' is rejected under no-float profile")
                    null
                }
                is CheckedCharLiteralV1 -> {
                    errors += IrAllowlistError("KOTL-IR-CHAR-UNSUPPORTED", expr.span, "Char literals are outside the allowlist")
                    null
                }
                is CheckedStringLiteralV1 -> {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-STRING-UNSUPPORTED", expr.span, "Strings and string templates are rejected in Phase 5")
                        null
                    } else {
                        internStringLiteral(expr.value)
                    }
                }
                is CheckedStringTemplateV1 -> {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-STRING-UNSUPPORTED", expr.span, "Strings and string templates are rejected in Phase 5")
                        null
                    } else {
                        lowerStringTemplate(expr)
                    }
                }
                is CheckedNullLiteralV1 -> {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-NULL-UNSUPPORTED", expr.span, "Null literals and nullable references are rejected in Phase 5")
                        null
                    } else {
                        IrAtom.ConstNull(IrType.I32)
                    }
                }
                is CheckedVarRefV1 -> lowerVarRef(expr)
                is CheckedUnaryOpV1 -> lowerUnary(expr)
                is CheckedBinaryOpV1 -> lowerBinary(expr)
                is CheckedInfixOpV1 -> lowerInfix(expr)
                is CheckedIndexOpV1 -> lowerIndexGet(expr)
                is CheckedNavigationV1 -> lowerNavigation(expr)
                is CheckedCallV1 -> lowerCall(expr)
                is CheckedIfV1 -> lowerIfExpr(expr, expectedType = null)
                is CheckedWhenV1 -> lowerWhenExpr(expr, expectedType = null)
                is CheckedBlockExprV1 -> lowerBlockValue(expr.block, expectedType = null)
                is CheckedElvisV1 -> {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-ELVIS-UNSUPPORTED", expr.span, "Elvis operator '?:' (nullable) is rejected in Phase 5")
                        null
                    } else {
                        lowerElvis(expr, expectedType = null)
                    }
                }
                is CheckedLambdaV1 -> {
                    errors += IrAllowlistError("KOTL-IR-LAMBDA-UNSUPPORTED", expr.span, "Escaping standalone lambda expression is rejected")
                    null
                }
                is CheckedThrowV1 -> {
                    errors += IrAllowlistError("KOTL-IR-THROW-UNSUPPORTED", expr.span, "'throw' is rejected")
                    null
                }
                is CheckedTryV1 -> {
                    errors += IrAllowlistError("KOTL-IR-TRY-UNSUPPORTED", expr.span, "'try'/'catch'/'finally' is rejected")
                    null
                }
                is CheckedAsOpV1 -> {
                    errors += IrAllowlistError("KOTL-IR-CAST-UNSUPPORTED", expr.span, "Dynamic cast '${if (expr.isSafe) "as?" else "as"}' is rejected")
                    null
                }
                is CheckedUnsupportedExprV1 -> {
                    errors += IrAllowlistError("KOTL-IR-UNSUPPORTED-EXPR", expr.span, "Unsupported expression '${expr.nodeKind}': ${expr.detail}")
                    null
                }
            }

            // =====================================================================
            // Phase 7: Bounded String Templates (`"hits=$n"`, `"µV=$v"`)
            // =====================================================================
            private fun lowerStringTemplate(tpl: CheckedStringTemplateV1): IrAtom? {
                if (tpl.parts.isEmpty()) return internStringLiteral("")
                if (tpl.parts.all { it is CheckedStringLiteralV1 }) {
                    val joined = tpl.parts.joinToString("") { (it as CheckedStringLiteralV1).value }
                    return internStringLiteral(joined)
                }
                val partAtoms = mutableListOf<IrAtom>()
                var worstCaseBytes = 0L
                for (part in tpl.parts) {
                    val atom = lowerExpr(part) ?: return null
                    val maxB = worstCaseFormattedBytes(atom, part.span) ?: return null
                    worstCaseBytes += maxB
                    partAtoms += atom
                }
                if (worstCaseBytes > config.maxFormattedStringBytes.toLong()) {
                    errors += IrAllowlistError(
                        code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                        span = tpl.span,
                        reason = "Bounded string template worst-case length ($worstCaseBytes B) exceeds maxFormattedStringBytes (${config.maxFormattedStringBytes} B); implicit truncation is forbidden",
                    )
                    return null
                }
                val cap = worstCaseBytes.toInt().coerceAtLeast(1)
                val slotId = byteBufSlots.size
                byteBufSlots += IrByteBufSlot(slotId, cap, tpl.span)
                val strType = IrType.StrView(maxByteLength = cap)
                val destTid = newTemp(strType)
                emitStmt(IrStmt.FormatString(slotId, cap, partAtoms, destTid, tpl.span))
                maxStrBytesByTempId[destTid] = cap
                return IrAtom.TempRef(destTid, strType)
            }

            private fun worstCaseFormattedBytes(atom: IrAtom, span: SourceSpan): Long? = when (val t = atom.type) {
                IrType.I32 -> 11L // "-2147483648"
                IrType.I64 -> 20L // "-9223372036854775808"
                IrType.U32 -> 10L // "4294967295"
                IrType.U64 -> 20L // "18446744073709551615"
                IrType.BOOL -> 5L // "false"
                is IrType.StrView -> {
                    val known = maxStrBytesOf(atom)
                    if (known == null) {
                        errors += IrAllowlistError(
                            code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                            span = span,
                            reason = "Cannot format unbounded String operand into fixed stack buffer (no compile-time max byte length)",
                        )
                        null
                    } else {
                        known.toLong()
                    }
                }
                is IrType.Nullable -> {
                    val innerMax = when (t.inner) {
                        IrType.I32 -> 11L
                        IrType.I64 -> 20L
                        IrType.U32 -> 10L
                        IrType.U64 -> 20L
                        IrType.BOOL -> 5L
                        is IrType.StrView -> t.inner.maxByteLength?.toLong()
                        else -> null
                    }
                    if (innerMax == null) {
                        errors += IrAllowlistError(
                            code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                            span = span,
                            reason = "Cannot format nullable type '${t.displayName}' into bounded stack buffer",
                        )
                        null
                    } else {
                        maxOf(4L, innerMax) // "null" is 4 bytes
                    }
                }
                else -> {
                    errors += IrAllowlistError(
                        code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                        span = span,
                        reason = "String template part of type '${t.displayName}' has no bounded formatting contract",
                    )
                    null
                }
            }

            // =====================================================================
            // Phase 7: Elvis `primary ?: fallback` (short-circuiting, M1 Unit + bare null)
            // =====================================================================
            private fun lowerElvis(expr: CheckedElvisV1, expectedType: IrType?): IrAtom? {
                // M1: Bare `null ?: rhs` evaluates fallback directly without forcing Nothing? -> Nullable(I32)!
                if (expr.primary is CheckedNullLiteralV1) {
                    return if (expectedType != null) lowerExprWithCoercion(expr.fallback, expectedType) else lowerExpr(expr.fallback)
                }
                val pAtom = lowerExpr(expr.primary) ?: return null
                val pType = pAtom.type
                if (pType !is IrType.Nullable) {
                    // Primary is already statically non-null; fallback is never evaluated.
                    return if (expectedType != null) ensureExactOrAssignable(pAtom, expectedType, expr.span) else pAtom
                }
                val resChecked = substituteType(expr.type, typeSubst)
                val resType = expectedType
                    ?: if (resChecked.name == "Unit" || pType.inner === IrType.UNIT) IrType.UNIT
                    else lowerType(resChecked, expr.span, allowUnit = true, allowArray = false, typeSubst = typeSubst, packageHint = packageName)
                    ?: pType.inner
                val isUnitRes = resType === IrType.UNIT || resType === IrType.VOID
                val isNullAtom = evalTemp(IrExpr.IsNull(pAtom, expr.span))
                val nullBlk = allocBlockId()
                val nonNullBlk = allocBlockId()
                val mergeBlk = allocBlockId()
                terminate(IrTerminator.Branch(isNullAtom, nullBlk, nonNullBlk, expr.span))

                if (isUnitRes) {
                    startBlock(nonNullBlk, "elvis_nonnull")
                    terminate(IrTerminator.Goto(mergeBlk, expr.span))

                    startBlock(nullBlk, "elvis_fallback")
                    lowerExpr(expr.fallback)
                    if (blockOpen) terminate(IrTerminator.Goto(mergeBlk, expr.span))

                    startBlock(mergeBlk, "elvis_merge")
                    return IrAtom.ConstUnit
                }

                val resTemp = newTemp(resType)
                startBlock(nonNullBlk, "elvis_nonnull")
                val unwrapped = evalTemp(IrExpr.UnwrapNullable(pAtom, checked = false, expr.span))
                val nonNullVal = ensureExactOrAssignable(unwrapped, resType, expr.span)
                emitStmt(IrStmt.AssignTemp(resTemp, resType, nonNullVal, expr.span))
                terminate(IrTerminator.Goto(mergeBlk, expr.span))

                startBlock(nullBlk, "elvis_fallback")
                val fbAtom = lowerExprWithCoercion(expr.fallback, resType)
                if (blockOpen && fbAtom != null) {
                    emitStmt(IrStmt.AssignTemp(resTemp, resType, fbAtom, expr.fallback.span))
                    terminate(IrTerminator.Goto(mergeBlk, expr.span))
                } else if (blockOpen) {
                    terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing Elvis fallback", expr.span))
                }

                startBlock(mergeBlk, "elvis_merge")
                return IrAtom.TempRef(resTemp, resType)
            }

            // =====================================================================
            // Variable References (including `this`, member props, captured cells, smart casts)
            // =====================================================================
            private fun lowerVarRef(ref: CheckedVarRefV1): IrAtom? {
                // Phase 7 + M2: Implicit member property read (`x` inside class method OR member default arg!)
                if (ref.isPropertyOfThis) {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-THIS-PROP", ref.span, "Member property reference '${ref.name}' is rejected in Phase 5")
                        return null
                    }
                    val activeDefault = defaultEvalStack.lastOrNull()
                    val thisAtom = activeDefault?.calleeParamsByRef?.get("this")
                        ?: paramsByRef["this"]?.let { IrAtom.ParamRef(it.index, it.name, it.type) }
                    val targetStructId = when (val tt = thisAtom?.type) {
                        is IrType.StructVal -> tt.structId
                        is IrType.StructRef -> tt.structId
                        else -> ownerStructId
                    }
                    if (thisAtom == null || targetStructId == null) {
                        errors += IrAllowlistError("KOTL-IR-THIS-PROP", ref.span, "Member property reference '${ref.name}' has no receiver 'this'")
                        return null
                    }
                    val sdef = structsById[targetStructId] ?: return null
                    val field = sdef.fields.firstOrNull { it.name == ref.name }
                    if (field == null) {
                        errors += IrAllowlistError("KOTL-IR-UNKNOWN-FIELD", ref.span, "Unknown member property '${sdef.kotlinName}.${ref.name}'")
                        return null
                    }
                    val raw = evalTemp(IrExpr.FieldGet(thisAtom, targetStructId, field.index, field.type, ref.span))
                    return maybeSmartCastUnwrap(raw, ref.type, ref.span)
                }

                // Inline lambda parameter binding (e.g. `it` inside fused sequence / forEach / inlined lambda)
                resolveInlineParam(ref.transformedRefName)?.let { atom ->
                    return maybeSmartCastUnwrap(atom, ref.type, ref.span)
                }

                // Phase 7: Captured variable passed into specialized callee
                val capEntry = captureParamRefToIndex[ref.transformedRefName]
                if (capEntry != null) {
                    val paramAtom = IrAtom.ParamRef(capEntry.first, "__cap_${capEntry.first}", capEntry.second)
                    val loaded = if (capEntry.second is IrType.MutCell) {
                        evalTemp(IrExpr.LoadCell(paramAtom, ref.span))
                    } else {
                        paramAtom
                    }
                    return maybeSmartCastUnwrap(loaded, ref.type, ref.span)
                }

                // Local variable
                resolveLocalByRef(ref.transformedRefName)?.let { local ->
                    val atom = IrAtom.LocalRef(local.id, local.name, local.type)
                    val loaded = if (local.isMutable) evalTemp(IrExpr.Atom(atom, ref.span)) else atom
                    return maybeSmartCastUnwrap(loaded, ref.type, ref.span)
                }

                val activeDefault = defaultEvalStack.lastOrNull()
                if (activeDefault != null) {
                    activeDefault.calleeParamsByRef[ref.transformedRefName]?.let { atom ->
                        return maybeSmartCastUnwrap(atom, ref.type, ref.span)
                    }
                } else {
                    paramsByRef[ref.transformedRefName]?.let { p ->
                        val atom = IrAtom.ParamRef(p.index, p.name, p.type)
                        return maybeSmartCastUnwrap(atom, ref.type, ref.span)
                    }
                    // Also handle `this` by name when receiver param exists
                    if (ref.name == "this") {
                        paramsByRef["this"]?.let { p ->
                            return IrAtom.ParamRef(p.index, p.name, p.type)
                        }
                    }
                }

                irGlobalsByRef[ref.transformedRefName]?.let { g ->
                    val atom = IrAtom.GlobalRef(g.id, g.type)
                    val loaded = if (g.isMutable) evalTemp(IrExpr.Atom(atom, ref.span)) else atom
                    return maybeSmartCastUnwrap(loaded, ref.type, ref.span)
                }

                errors += IrAllowlistError(
                    code = "KOTL-IR-UNRESOLVED-VAR",
                    span = ref.span,
                    reason = "Unresolved variable reference '${ref.name}' (ref='${ref.transformedRefName}')",
                )
                return null
            }

            /**
             * Kotlin smart-cast unwrap: when the declared variable/param has IR type `Nullable(T)`
             * and `SemanticAnalyzer` narrowed this reference to non-nullable `T` (`!refType.isNullable`).
             */
            private fun maybeSmartCastUnwrap(atom: IrAtom, refType: CheckedTypeV1, span: SourceSpan): IrAtom {
                if (!isPhase7) return atom
                val resolvedRef = substituteType(refType, typeSubst)
                if (atom.type is IrType.Nullable && !resolvedRef.isNullable && resolvedRef.name != "<Unknown>") {
                    return evalTemp(IrExpr.UnwrapNullable(atom, checked = false, span))
                }
                return atom
            }

            private fun lowerUnary(expr: CheckedUnaryOpV1): IrAtom? {
                if (expr.operatorCall != null) {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-UNARY-OVERLOAD", expr.span, "Operator-overloaded unary '${expr.operator}' is rejected in Phase 5")
                        return null
                    }
                    return lowerCall(expr.operatorCall!!)
                }
                when (expr.operator) {
                    "!!" -> {
                        if (!isPhase7) {
                            errors += IrAllowlistError("KOTL-IR-NULL-ASSERT", expr.span, "Non-null assertion '!!' is rejected in Phase 5")
                            return null
                        }
                        val operand = lowerExpr(expr.operand) ?: return null
                        return if (operand.type is IrType.Nullable) {
                            evalTemp(IrExpr.UnwrapNullable(operand, checked = true, expr.span))
                        } else {
                            operand
                        }
                    }
                    "+" -> {
                        val operand = lowerExpr(expr.operand) ?: return null
                        if (!operand.type.isSignedInt()) {
                            errors += IrAllowlistError("KOTL-IR-UNARY-TYPE", expr.span, "Unary '+' requires signed integer, got ${operand.type.displayName}")
                            return null
                        }
                        return operand
                    }
                    "-" -> {
                        val opd = expr.operand
                        if (expr.type.name == "Int" && opd is CheckedLongLiteralV1 && opd.value == 2147483648L) {
                            return IrAtom.ConstI32(Int.MIN_VALUE)
                        }
                        val operand = lowerExpr(opd) ?: return null
                        if (!operand.type.isSignedInt()) {
                            errors += IrAllowlistError("KOTL-IR-UNARY-TYPE", expr.span, "Unary '-' requires signed integer, got ${operand.type.displayName}")
                            return null
                        }
                        return evalTemp(IrExpr.Unary(IrUnaryOp.NEG, operand, operand.type, expr.span))
                    }
                    "!" -> {
                        val operand = lowerExprWithCoercion(expr.operand, IrType.BOOL) ?: return null
                        return evalTemp(IrExpr.Unary(IrUnaryOp.NOT, operand, IrType.BOOL, expr.span))
                    }
                    "pre++", "pre--", "post++", "post--" -> {
                        val isPre = expr.operator.startsWith("pre")
                        val binOp = if (expr.operator.endsWith("++")) IrBinaryOp.ADD else IrBinaryOp.SUB
                        return lowerIncDec(expr.operand, binOp, isPre, expr.span)
                    }
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-UNARY-OP", expr.span, "Unsupported unary operator '${expr.operator}'")
                        return null
                    }
                }
            }

            private fun lowerIncDec(
                operand: CheckedExprV1,
                op: IrBinaryOp,
                isPre: Boolean,
                span: SourceSpan,
            ): IrAtom? {
                fun oneOf(t: IrType): IrAtom? = when (t) {
                    IrType.I32 -> IrAtom.ConstI32(1)
                    IrType.I64 -> IrAtom.ConstI64(1L)
                    IrType.U32 -> IrAtom.ConstU32(1u)
                    IrType.U64 -> IrAtom.ConstU64(1uL)
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-INCDEC-TYPE", span, "Increment/decrement requires integer type, got ${t.displayName}")
                        null
                    }
                }

                return when (operand) {
                    is CheckedVarRefV1 -> {
                        if (isPhase7 && operand.isPropertyOfThis && ownerStructId != null) {
                            val thisAtom = paramsByRef["this"]?.let { IrAtom.ParamRef(it.index, it.name, it.type) } ?: return null
                            val sdef = structsById[ownerStructId] ?: return null
                            val field = sdef.fields.firstOrNull { it.name == operand.name } ?: return null
                            val one = oneOf(field.type) ?: return null
                            val oldAtom = evalTemp(IrExpr.FieldGet(thisAtom, ownerStructId, field.index, field.type, span))
                            val newAtom = evalTemp(IrExpr.Binary(op, oldAtom, one, field.type, span))
                            emitStmt(IrStmt.FieldSet(thisAtom, ownerStructId, field.index, newAtom, span))
                            return if (isPre) newAtom else oldAtom
                        }
                        val cap = captureParamRefToIndex[operand.transformedRefName]
                        if (cap != null && cap.second is IrType.MutCell) {
                            val cellAtom = IrAtom.ParamRef(cap.first, "__cap_${cap.first}", cap.second)
                            val t = (cap.second as IrType.MutCell).inner
                            val one = oneOf(t) ?: return null
                            val oldAtom = evalTemp(IrExpr.LoadCell(cellAtom, span))
                            val newAtom = evalTemp(IrExpr.Binary(op, oldAtom, one, t, span))
                            emitStmt(IrStmt.StoreCell(cellAtom, newAtom, span))
                            return if (isPre) newAtom else oldAtom
                        }
                        val local = resolveLocalByRef(operand.transformedRefName)
                        val global = if (local == null) irGlobalsByRef[operand.transformedRefName] else null
                        if (local == null && global == null) {
                            errors += IrAllowlistError("KOTL-IR-INCDEC-TARGET", span, "Unresolved inc/dec target '${operand.name}'")
                            return null
                        }
                        val t = local?.type ?: global!!.type
                        val one = oneOf(t) ?: return null
                        val oldAtom = evalTemp(
                            IrExpr.Atom(
                                local?.let { IrAtom.LocalRef(it.id, it.name, t) } ?: IrAtom.GlobalRef(global!!.id, t),
                                span,
                            )
                        )
                        val newAtom = evalTemp(IrExpr.Binary(op, oldAtom, one, t, span))
                        if (local != null) {
                            emitStmt(IrStmt.StoreLocal(local.id, newAtom, span))
                        } else {
                            emitStmt(IrStmt.StoreGlobal(global!!.id, newAtom, span))
                        }
                        if (isPre) newAtom else oldAtom
                    }
                    is CheckedNavigationV1 -> {
                        if (!isPhase7 || operand.operator != ".") {
                            errors += IrAllowlistError("KOTL-IR-INCDEC-TARGET", span, "Unsupported inc/dec target")
                            return null
                        }
                        val subj = lowerExpr(operand.subject) ?: return null
                        val sType = subj.type as? IrType.StructRef ?: return null
                        if (sType.structId == XorWowRandomIr.RANDOM_STRUCT_ID) {
                            errors += IrAllowlistError("KOTL-IR-INCDEC-TARGET", span, "Direct field mutation on internal 'Random' state is not allowed")
                            return null
                        }
                        val sdef = structsById[sType.structId] ?: return null
                        val field = sdef.fields.firstOrNull { it.name == operand.memberName } ?: return null
                        val one = oneOf(field.type) ?: return null
                        val oldAtom = evalTemp(IrExpr.FieldGet(subj, sType.structId, field.index, field.type, span))
                        val newAtom = evalTemp(IrExpr.Binary(op, oldAtom, one, field.type, span))
                        emitStmt(IrStmt.FieldSet(subj, sType.structId, field.index, newAtom, span))
                        if (isPre) newAtom else oldAtom
                    }
                    is CheckedIndexOpV1 -> {
                        if (operand.indices.size != 1) {
                            errors += IrAllowlistError("KOTL-IR-MULTI-INDEX", span, "Multi-dimensional indexed inc/dec is rejected")
                            return null
                        }
                        val arrAtom = lowerExpr(operand.subject) ?: return null
                        if (arrAtom.type !is IrType.IntArray) {
                            errors += IrAllowlistError("KOTL-IR-INCDEC-TARGET", span, "Indexed inc/dec is only supported on IntArray")
                            return null
                        }
                        val idxAtom = lowerExprWithCoercion(operand.indices[0], IrType.I32) ?: return null
                        val oldAtom = evalTemp(IrExpr.ArrayGet(arrAtom, idxAtom, span))
                        val newAtom = evalTemp(IrExpr.Binary(op, oldAtom, IrAtom.ConstI32(1), IrType.I32, span))
                        emitStmt(IrStmt.ArraySet(arrAtom, idxAtom, newAtom, span))
                        if (isPre) newAtom else oldAtom
                    }
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-INCDEC-TARGET", span, "Unsupported inc/dec target")
                        null
                    }
                }
            }

            private fun lowerBinary(expr: CheckedBinaryOpV1): IrAtom? {
                if (expr.operator == "&&") return lowerShortCircuitAnd(expr)
                if (expr.operator == "||") return lowerShortCircuitOr(expr)

                if (expr.operator == "===" || expr.operator == "!==") {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-REF-EQ", expr.span, "Referential equality '${expr.operator}' is rejected in Phase 5")
                        return null
                    }
                    val left = lowerExpr(expr.left) ?: return null
                    val right = lowerExpr(expr.right) ?: return null
                    if (left.type is IrType.StructRef && left.type == right.type) {
                        val op = if (expr.operator == "===") IrBinaryOp.EQ else IrBinaryOp.NE
                        return evalTemp(IrExpr.Binary(op, left, right, IrType.BOOL, expr.span))
                    }
                    errors += IrAllowlistError("KOTL-IR-REF-EQ", expr.span, "Referential equality '${expr.operator}' unsupported on (${left.type.displayName}, ${right.type.displayName})")
                    return null
                }

                // Handle user-defined operator functions (`+`, `-`, `*`, `/`, `%`, `compareTo`)!
                if (expr.operatorCall != null) {
                    val call = expr.operatorCall!!
                    val isPrimitiveBuiltinCompare =
                        expr.operator in setOf("<", "<=", ">", ">=") &&
                            call.functionName == "compareTo" &&
                            call.transformedRefName !in allFunctionsByRef &&
                            call.targetId !in memberMethodById &&
                            call.ownerTypeName in setOf("Int", "Long", "UInt", "ULong")
                    if (!isPrimitiveBuiltinCompare) {
                        if (!isPhase7) {
                            errors += IrAllowlistError("KOTL-IR-BINARY-OVERLOAD", expr.span, "Operator-overloaded binary '${expr.operator}' (${call.targetId}) is rejected in Phase 5")
                            return null
                        }
                        if (expr.operator in setOf("<", "<=", ">", ">=") && call.functionName == "compareTo") {
                            val cmpVal = lowerCall(call) ?: return null
                            val cmpOp = when (expr.operator) {
                                "<" -> IrBinaryOp.LT
                                "<=" -> IrBinaryOp.LE
                                ">" -> IrBinaryOp.GT
                                else -> IrBinaryOp.GE
                            }
                            return evalTemp(IrExpr.Binary(cmpOp, cmpVal, IrAtom.ConstI32(0), IrType.BOOL, expr.span))
                        }
                        return lowerCall(call)
                    }
                }

                // Phase 7: Special null comparison `x == null` / `null == x` / `x != null` / `null != x`
                if (isPhase7 && (expr.operator == "==" || expr.operator == "!=")) {
                    val negate = expr.operator == "!="
                    if (expr.left is CheckedNullLiteralV1 && expr.right is CheckedNullLiteralV1) {
                        return IrAtom.ConstBool(!negate)
                    }
                    if (expr.right is CheckedNullLiteralV1) {
                        val l = lowerExpr(expr.left) ?: return null
                        return if (l.type is IrType.Nullable) {
                            val isN = evalTemp(IrExpr.IsNull(l, expr.span))
                            if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, isN, IrType.BOOL, expr.span)) else isN
                        } else {
                            IrAtom.ConstBool(negate)
                        }
                    }
                    if (expr.left is CheckedNullLiteralV1) {
                        val r = lowerExpr(expr.right) ?: return null
                        return if (r.type is IrType.Nullable) {
                            val isN = evalTemp(IrExpr.IsNull(r, expr.span))
                            if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, isN, IrType.BOOL, expr.span)) else isN
                        } else {
                            IrAtom.ConstBool(negate)
                        }
                    }
                }

                // Evaluate LEFT first, then RIGHT (strict Kotlin left-to-right order!).
                val left = lowerExpr(expr.left) ?: return null
                val right = lowerExpr(expr.right) ?: return null

                return when (expr.operator) {
                    "+", "-", "*", "/", "%" -> {
                        val (l, r, opType) = alignBinaryIntegers(left, right, expr.span) ?: return null
                        val binOp = when (expr.operator) {
                            "+" -> IrBinaryOp.ADD
                            "-" -> IrBinaryOp.SUB
                            "*" -> IrBinaryOp.MUL
                            "/" -> IrBinaryOp.DIV
                            else -> IrBinaryOp.REM
                        }
                        evalTemp(IrExpr.Binary(binOp, l, r, opType, expr.span))
                    }
                    "<", "<=", ">", ">=" -> {
                        val (l, r, _) = alignBinaryIntegers(left, right, expr.span) ?: return null
                        val binOp = when (expr.operator) {
                            "<" -> IrBinaryOp.LT
                            "<=" -> IrBinaryOp.LE
                            ">" -> IrBinaryOp.GT
                            else -> IrBinaryOp.GE
                        }
                        evalTemp(IrExpr.Binary(binOp, l, r, IrType.BOOL, expr.span))
                    }
                    "==", "!=" -> lowerEqualityAtoms(left, right, negate = expr.operator == "!=", span = expr.span)
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-BINARY-OP", expr.span, "Binary operator '${expr.operator}' is rejected")
                        null
                    }
                }
            }

            private fun supportsDirectIrEquality(type: IrType, visiting: Set<String> = emptySet()): Boolean = when (type) {
                IrType.I32, IrType.I64, IrType.U32, IrType.U64, IrType.BOOL -> true
                is IrType.IntArray, is IrType.StrView -> true
                is IrType.StructVal -> {
                    if (type.structId in visiting) false
                    else structsById[type.structId]?.fields?.all {
                        supportsDirectIrEquality(it.type, visiting + type.structId)
                    } == true
                }
                is IrType.StructRef -> {
                    val sdef = structsById[type.structId]
                    sdef != null && !sdef.isData
                }
                is IrType.Nullable -> supportsDirectIrEquality(type.inner, visiting)
                else -> false
            }

            private fun directEqTypesCompatible(lt: IrType, rt: IrType): Boolean = when {
                lt.isScalarValue() && lt == rt -> true
                lt is IrType.StructVal && lt == rt -> true
                lt is IrType.StructRef && lt == rt -> true
                lt is IrType.IntArray && rt is IrType.IntArray -> true
                lt is IrType.StrView && rt is IrType.StrView -> true
                lt is IrType.Nullable && rt is IrType.Nullable -> directEqTypesCompatible(lt.inner, rt.inner)
                else -> false
            }

            private fun lowerEqualityAtoms(left: IrAtom, right: IrAtom, negate: Boolean, span: SourceSpan): IrAtom? {
                val lt = left.type
                val rt = right.type
                if (lt == rt && lt.isScalarValue()) {
                    val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                    return evalTemp(IrExpr.Binary(binOp, left, right, IrType.BOOL, span))
                }
                if (!isPhase7) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-BINARY-TYPES",
                        span = span,
                        reason = "Equality '${if (negate) "!=" else "=="}' requires identical scalar types in Phase 5, got (${lt.displayName}, ${rt.displayName})",
                    )
                    return null
                }
                // String structural equality
                if (lt is IrType.StrView && rt is IrType.StrView) {
                    return evalTemp(IrExpr.StrEq(left, right, negate, span))
                }
                // StructVal structural equality (route directly to IrExpr.Binary when all fields support direct IR equality!)
                if (lt is IrType.StructVal && lt == rt) {
                    if (supportsDirectIrEquality(lt)) {
                        val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                        return evalTemp(IrExpr.Binary(binOp, left, right, IrType.BOOL, span))
                    }
                    val eq = emitStructStructuralEq(left, right, lt.structId, span) ?: return null
                    return if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, eq, IrType.BOOL, span)) else eq
                }
                // StructRef equality: data class -> structural field comparison; plain class -> pointer identity
                if (lt is IrType.StructRef && lt == rt) {
                    val sdef = structsById[lt.structId]
                    if (sdef != null && sdef.isData) {
                        val eq = emitStructStructuralEq(left, right, lt.structId, span) ?: return null
                        return if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, eq, IrType.BOOL, span)) else eq
                    }
                    val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                    return evalTemp(IrExpr.Binary(binOp, left, right, IrType.BOOL, span))
                }
                // M5: IntArray reference-identity equality (`left.data == right.data && left.len == right.len`, matching Kotlin `IntArray.equals`)
                if (lt is IrType.IntArray && rt is IrType.IntArray) {
                    val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                    return evalTemp(IrExpr.Binary(binOp, left, right, IrType.BOOL, span))
                }
                // Nullable equality: Nullable(T) vs Nullable(T) or Nullable(T) vs T
                if (lt is IrType.Nullable || rt is IrType.Nullable) {
                    if (left is IrAtom.ConstNull && rt is IrType.Nullable) {
                        val isN = evalTemp(IrExpr.IsNull(right, span))
                        return if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, isN, IrType.BOOL, span)) else isN
                    }
                    if (right is IrAtom.ConstNull && lt is IrType.Nullable) {
                        val isN = evalTemp(IrExpr.IsNull(left, span))
                        return if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, isN, IrType.BOOL, span)) else isN
                    }
                    if (lt is IrType.Nullable && rt is IrType.Nullable && directEqTypesCompatible(lt, rt) && supportsDirectIrEquality(lt)) {
                        val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                        return evalTemp(IrExpr.Binary(binOp, left, right, IrType.BOOL, span))
                    }
                    if (lt is IrType.Nullable && rt.isAssignableTo(lt.inner) && supportsDirectIrEquality(lt)) {
                        val wrapped = evalTemp(IrExpr.WrapNullable(right, lt.inner, span))
                        val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                        return evalTemp(IrExpr.Binary(binOp, left, wrapped, IrType.BOOL, span))
                    }
                    if (rt is IrType.Nullable && lt.isAssignableTo(rt.inner) && supportsDirectIrEquality(rt)) {
                        val wrapped = evalTemp(IrExpr.WrapNullable(left, rt.inner, span))
                        val binOp = if (negate) IrBinaryOp.NE else IrBinaryOp.EQ
                        return evalTemp(IrExpr.Binary(binOp, wrapped, right, IrType.BOOL, span))
                    }
                    return emitNullableEq(left, right, negate, span)
                }
                errors += IrAllowlistError(
                    code = "KOTL-IR-BINARY-TYPES",
                    span = span,
                    reason = "Equality '${if (negate) "!=" else "=="}' unsupported for (${lt.displayName}, ${rt.displayName})",
                )
                return null
            }

            private fun emitStructStructuralEq(left: IrAtom, right: IrAtom, structId: String, span: SourceSpan): IrAtom? {
                val sdef = structsById[structId] ?: return null
                if (sdef.fields.isEmpty()) return IrAtom.ConstBool(true)
                val resTemp = newTemp(IrType.BOOL)
                val failBlk = allocBlockId()
                val mergeBlk = allocBlockId()
                for (f in sdef.fields) {
                    val lf = evalTemp(IrExpr.FieldGet(left, structId, f.index, f.type, span))
                    val rf = evalTemp(IrExpr.FieldGet(right, structId, f.index, f.type, span))
                    val eq = lowerEqualityAtoms(lf, rf, negate = false, span = span) ?: return null
                    val nextBlk = allocBlockId()
                    terminate(IrTerminator.Branch(eq, nextBlk, failBlk, span))
                    startBlock(nextBlk, "struct_eq_f${f.index}")
                }
                emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, IrAtom.ConstBool(true), span))
                terminate(IrTerminator.Goto(mergeBlk, span))

                startBlock(failBlk, "struct_eq_false")
                emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, IrAtom.ConstBool(false), span))
                terminate(IrTerminator.Goto(mergeBlk, span))

                startBlock(mergeBlk, "struct_eq_merge")
                return IrAtom.TempRef(resTemp, IrType.BOOL)
            }

            private fun emitNullableEq(left: IrAtom, right: IrAtom, negate: Boolean, span: SourceSpan): IrAtom? {
                val lt = left.type
                val rt = right.type
                val resTemp = newTemp(IrType.BOOL)
                val mergeBlk = allocBlockId()
                when {
                    lt is IrType.Nullable && rt is IrType.Nullable -> {
                        val lNull = evalTemp(IrExpr.IsNull(left, span))
                        val rNull = evalTemp(IrExpr.IsNull(right, span))
                        val lNullBlk = allocBlockId()
                        val lValBlk = allocBlockId()
                        val bothValBlk = allocBlockId()
                        val diffBlk = allocBlockId()
                        terminate(IrTerminator.Branch(lNull, lNullBlk, lValBlk, span))

                        startBlock(lNullBlk, "neq_lnull")
                        // Left is null => equal iff right is also null
                        val resWhenLNull = if (negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, rNull, IrType.BOOL, span)) else rNull
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, resWhenLNull, span))
                        terminate(IrTerminator.Goto(mergeBlk, span))

                        startBlock(lValBlk, "neq_lval")
                        terminate(IrTerminator.Branch(rNull, diffBlk, bothValBlk, span))

                        startBlock(diffBlk, "neq_diff")
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, IrAtom.ConstBool(negate), span))
                        terminate(IrTerminator.Goto(mergeBlk, span))

                        startBlock(bothValBlk, "neq_bothval")
                        val lu = evalTemp(IrExpr.UnwrapNullable(left, checked = false, span))
                        val ru = evalTemp(IrExpr.UnwrapNullable(right, checked = false, span))
                        val cmp = lowerEqualityAtoms(lu, ru, negate, span) ?: return null
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, cmp, span))
                        terminate(IrTerminator.Goto(mergeBlk, span))
                    }
                    lt is IrType.Nullable -> {
                        val lNull = evalTemp(IrExpr.IsNull(left, span))
                        val nullBlk = allocBlockId()
                        val valBlk = allocBlockId()
                        terminate(IrTerminator.Branch(lNull, nullBlk, valBlk, span))

                        startBlock(nullBlk, "neq_lnull")
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, IrAtom.ConstBool(negate), span))
                        terminate(IrTerminator.Goto(mergeBlk, span))

                        startBlock(valBlk, "neq_lval")
                        val lu = evalTemp(IrExpr.UnwrapNullable(left, checked = false, span))
                        val cmp = lowerEqualityAtoms(lu, right, negate, span) ?: return null
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, cmp, span))
                        terminate(IrTerminator.Goto(mergeBlk, span))
                    }
                    else -> {
                        val rNull = evalTemp(IrExpr.IsNull(right, span))
                        val nullBlk = allocBlockId()
                        val valBlk = allocBlockId()
                        terminate(IrTerminator.Branch(rNull, nullBlk, valBlk, span))

                        startBlock(nullBlk, "neq_rnull")
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, IrAtom.ConstBool(negate), span))
                        terminate(IrTerminator.Goto(mergeBlk, span))

                        startBlock(valBlk, "neq_rval")
                        val ru = evalTemp(IrExpr.UnwrapNullable(right, checked = false, span))
                        val cmp = lowerEqualityAtoms(left, ru, negate, span) ?: return null
                        emitStmt(IrStmt.AssignTemp(resTemp, IrType.BOOL, cmp, span))
                        terminate(IrTerminator.Goto(mergeBlk, span))
                    }
                }
                startBlock(mergeBlk, "neq_merge")
                return IrAtom.TempRef(resTemp, IrType.BOOL)
            }

            private fun lowerShortCircuitAnd(expr: CheckedBinaryOpV1): IrAtom? {
                val resTempId = newTemp(IrType.BOOL)
                val lhs = lowerExprWithCoercion(expr.left, IrType.BOOL) ?: return null
                val rhsBlock = allocBlockId()
                val falseBlock = allocBlockId()
                val mergeBlock = allocBlockId()

                terminate(IrTerminator.Branch(lhs, rhsBlock, falseBlock, expr.span))

                startBlock(rhsBlock, "and_rhs")
                val rhs = lowerExprWithCoercion(expr.right, IrType.BOOL)
                if (blockOpen && rhs != null) {
                    emitStmt(IrStmt.AssignTemp(resTempId, IrType.BOOL, rhs, expr.right.span))
                    terminate(IrTerminator.Goto(mergeBlock, expr.span))
                } else if (blockOpen) {
                    emitStmt(IrStmt.AssignTemp(resTempId, IrType.BOOL, IrAtom.ConstBool(false), expr.span))
                    terminate(IrTerminator.Goto(mergeBlock, expr.span))
                }

                startBlock(falseBlock, "and_short")
                emitStmt(IrStmt.AssignTemp(resTempId, IrType.BOOL, IrAtom.ConstBool(false), expr.span))
                terminate(IrTerminator.Goto(mergeBlock, expr.span))

                startBlock(mergeBlock, "and_merge")
                return IrAtom.TempRef(resTempId, IrType.BOOL)
            }

            private fun lowerShortCircuitOr(expr: CheckedBinaryOpV1): IrAtom? {
                val resTempId = newTemp(IrType.BOOL)
                val lhs = lowerExprWithCoercion(expr.left, IrType.BOOL) ?: return null
                val trueBlock = allocBlockId()
                val rhsBlock = allocBlockId()
                val mergeBlock = allocBlockId()

                terminate(IrTerminator.Branch(lhs, trueBlock, rhsBlock, expr.span))

                startBlock(trueBlock, "or_short")
                emitStmt(IrStmt.AssignTemp(resTempId, IrType.BOOL, IrAtom.ConstBool(true), expr.span))
                terminate(IrTerminator.Goto(mergeBlock, expr.span))

                startBlock(rhsBlock, "or_rhs")
                val rhs = lowerExprWithCoercion(expr.right, IrType.BOOL)
                if (blockOpen && rhs != null) {
                    emitStmt(IrStmt.AssignTemp(resTempId, IrType.BOOL, rhs, expr.right.span))
                    terminate(IrTerminator.Goto(mergeBlock, expr.span))
                } else if (blockOpen) {
                    emitStmt(IrStmt.AssignTemp(resTempId, IrType.BOOL, IrAtom.ConstBool(false), expr.span))
                    terminate(IrTerminator.Goto(mergeBlock, expr.span))
                }

                startBlock(mergeBlock, "or_merge")
                return IrAtom.TempRef(resTempId, IrType.BOOL)
            }

            private fun alignBinaryIntegers(
                left: IrAtom,
                right: IrAtom,
                span: SourceSpan,
            ): Triple<IrAtom, IrAtom, IrType>? {
                val lt = left.type
                val rt = right.type
                if (lt == rt && lt.isInteger()) {
                    return Triple(left, right, lt)
                }
                if (lt === IrType.I32 && rt === IrType.I64) {
                    val wl = evalTemp(IrExpr.Cast(left, IrType.I64, span))
                    return Triple(wl, right, IrType.I64)
                }
                if (lt === IrType.I64 && rt === IrType.I32) {
                    val wr = evalTemp(IrExpr.Cast(right, IrType.I64, span))
                    return Triple(left, wr, IrType.I64)
                }
                errors += IrAllowlistError("KOTL-IR-BINARY-TYPES", span, "Incompatible binary operand types (${lt.displayName}, ${rt.displayName})")
                return null
            }

            private fun lowerInfix(expr: CheckedInfixOpV1): IrAtom? {
                val rightExpr = expr.right
                if (rightExpr == null) {
                    errors += IrAllowlistError("KOTL-IR-INFIX-UNSUPPORTED", expr.span, "Infix type test '${expr.name}' is rejected")
                    return null
                }
                val resolvedCall = expr.call
                if (resolvedCall != null) {
                    val isUserFn = resolvedCall.transformedRefName in allFunctionsByRef || resolvedCall.targetId in memberMethodById
                    if (isUserFn) {
                        if (!isPhase7) {
                            errors += IrAllowlistError("KOTL-IR-INFIX-OVERLOAD", expr.span, "Overloaded infix call '${expr.name}' (target=${resolvedCall.targetId}) is rejected in Phase 5")
                            return null
                        }
                        return lowerCall(resolvedCall)
                    }
                    val isAllowlistedBuiltin = resolvedCall.targetId in ALLOWED_BUILTIN_BITWISE_API_IDS
                    if (!isAllowlistedBuiltin) {
                        errors += IrAllowlistError("KOTL-IR-INFIX-OVERLOAD", expr.span, "Overloaded infix call '${expr.name}' (target=${resolvedCall.targetId}) is rejected")
                        return null
                    }
                }
                return lowerBitwiseOrShift(expr.name, expr.left, rightExpr, expr.span)
            }

            private fun lowerBitwiseOrShift(
                opName: String,
                leftExpr: CheckedExprV1,
                rightExpr: CheckedExprV1,
                span: SourceSpan,
            ): IrAtom? {
                val binOp = when (opName) {
                    "shl" -> IrBinaryOp.SHL
                    "shr" -> IrBinaryOp.SHR
                    "ushr" -> IrBinaryOp.USHR
                    "and" -> IrBinaryOp.BIT_AND
                    "or" -> IrBinaryOp.BIT_OR
                    "xor" -> IrBinaryOp.BIT_XOR
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-INFIX-UNSUPPORTED", span, "Infix operation '$opName' is outside the allowlist")
                        return null
                    }
                }
                val left = lowerExpr(leftExpr) ?: return null
                val right = if (binOp == IrBinaryOp.SHL || binOp == IrBinaryOp.SHR || binOp == IrBinaryOp.USHR) {
                    lowerExprWithCoercion(rightExpr, IrType.I32) ?: return null
                } else {
                    lowerExprWithCoercion(rightExpr, left.type) ?: return null
                }

                when (binOp) {
                    IrBinaryOp.SHL, IrBinaryOp.SHR -> {
                        if (!left.type.isInteger() || right.type !== IrType.I32) {
                            errors += IrAllowlistError("KOTL-IR-SHIFT-TYPE", span, "Shift '$opName' requires (integer, Int), got (${left.type.displayName}, ${right.type.displayName})")
                            return null
                        }
                    }
                    IrBinaryOp.USHR -> {
                        if (!left.type.isSignedInt() || right.type !== IrType.I32) {
                            errors += IrAllowlistError("KOTL-IR-SHIFT-TYPE", span, "'ushr' requires (Int|Long, Int), got (${left.type.displayName}, ${right.type.displayName})")
                            return null
                        }
                    }
                    IrBinaryOp.BIT_AND, IrBinaryOp.BIT_OR, IrBinaryOp.BIT_XOR -> {
                        if ((!left.type.isInteger() && left.type !== IrType.BOOL) || left.type != right.type) {
                            errors += IrAllowlistError("KOTL-IR-BITWISE-TYPE", span, "Bitwise '$opName' requires matching integer/Boolean types, got (${left.type.displayName}, ${right.type.displayName})")
                            return null
                        }
                    }
                    else -> return null
                }
                return evalTemp(IrExpr.Binary(binOp, left, right, left.type, span))
            }

            private fun lowerIndexGet(expr: CheckedIndexOpV1): IrAtom? {
                if (expr.indices.size != 1) {
                    errors += IrAllowlistError("KOTL-IR-MULTI-INDEX", expr.span, "Multi-dimensional indexing is rejected")
                    return null
                }
                if (isPhase7 && expr.getCall != null && expr.subject.type.name !in setOf("IntArray", "List")) {
                    return lowerCall(expr.getCall!!)
                }
                val arrAtom = lowerExpr(expr.subject) ?: return null
                if (arrAtom.type !is IrType.IntArray) {
                    errors += IrAllowlistError("KOTL-IR-INDEX-SUBJECT", expr.span, "Indexed read is only supported on IntArray/bounded List<Int> or operator fun get, got ${arrAtom.type.displayName}")
                    return null
                }
                val idxAtom = lowerExprWithCoercion(expr.indices[0], IrType.I32) ?: return null
                return evalTemp(IrExpr.ArrayGet(arrAtom, idxAtom, expr.span))
            }

            private fun lowerNavigation(nav: CheckedNavigationV1): IrAtom? {
                if (nav.operator == "?.") {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-SAFE-NAV", nav.span, "Safe navigation '?.' is rejected in Phase 5")
                        return null
                    }
                    return lowerSafeNavigation(nav)
                }
                if (nav.operator != ".") {
                    errors += IrAllowlistError("KOTL-IR-SAFE-NAV", nav.span, "Navigation operator '${nav.operator}' is rejected")
                    return null
                }
                val subj = nav.subject
                if (subj is CheckedVarRefV1 && subj.name in setOf("Int", "Long", "UInt", "ULong")) {
                    val companionVal: IrAtom? = when (subj.name to nav.memberName) {
                        "Int" to "MIN_VALUE" -> IrAtom.ConstI32(Int.MIN_VALUE)
                        "Int" to "MAX_VALUE" -> IrAtom.ConstI32(Int.MAX_VALUE)
                        "Int" to "SIZE_BYTES" -> IrAtom.ConstI32(Int.SIZE_BYTES)
                        "Int" to "SIZE_BITS" -> IrAtom.ConstI32(Int.SIZE_BITS)
                        "Long" to "MIN_VALUE" -> IrAtom.ConstI64(Long.MIN_VALUE)
                        "Long" to "MAX_VALUE" -> IrAtom.ConstI64(Long.MAX_VALUE)
                        "Long" to "SIZE_BYTES" -> IrAtom.ConstI32(Long.SIZE_BYTES)
                        "Long" to "SIZE_BITS" -> IrAtom.ConstI32(Long.SIZE_BITS)
                        "UInt" to "MIN_VALUE" -> IrAtom.ConstU32(UInt.MIN_VALUE)
                        "UInt" to "MAX_VALUE" -> IrAtom.ConstU32(UInt.MAX_VALUE)
                        "UInt" to "SIZE_BYTES" -> IrAtom.ConstI32(UInt.SIZE_BYTES)
                        "UInt" to "SIZE_BITS" -> IrAtom.ConstI32(UInt.SIZE_BITS)
                        "ULong" to "MIN_VALUE" -> IrAtom.ConstU64(ULong.MIN_VALUE)
                        "ULong" to "MAX_VALUE" -> IrAtom.ConstU64(ULong.MAX_VALUE)
                        "ULong" to "SIZE_BYTES" -> IrAtom.ConstI32(ULong.SIZE_BYTES)
                        "ULong" to "SIZE_BITS" -> IrAtom.ConstI32(ULong.SIZE_BITS)
                        else -> null
                    }
                    if (companionVal != null) return companionVal
                }

                val subjAtom = lowerExpr(subj) ?: return null
                return lowerNonNullNavigation(subjAtom, nav.memberName, nav.span)
            }

            private fun lowerSafeNavigation(nav: CheckedNavigationV1): IrAtom? {
                val subjAtom = lowerExpr(nav.subject) ?: return null
                val sType = subjAtom.type
                if (sType !is IrType.Nullable) {
                    val v = lowerNonNullNavigation(subjAtom, nav.memberName, nav.span) ?: return null
                    return if (v.type is IrType.Nullable) v else evalTemp(IrExpr.WrapNullable(v, v.type, nav.span))
                }
                val isNull = evalTemp(IrExpr.IsNull(subjAtom, nav.span))
                val navSubst = substituteType(nav.type, typeSubst)
                val innerResType = lowerType(
                    navSubst.copy(isNullable = false),
                    nav.span,
                    allowUnit = false,
                    allowArray = false,
                    typeSubst = typeSubst,
                    packageHint = packageName,
                ) ?: return null
                val outType = IrType.Nullable(innerResType)
                val resTemp = newTemp(outType)
                val nullBlk = allocBlockId()
                val nonNullBlk = allocBlockId()
                val mergeBlk = allocBlockId()
                terminate(IrTerminator.Branch(isNull, nullBlk, nonNullBlk, nav.span))

                startBlock(nullBlk, "safenav_null")
                emitStmt(IrStmt.AssignTemp(resTemp, outType, IrAtom.ConstNull(innerResType), nav.span))
                terminate(IrTerminator.Goto(mergeBlk, nav.span))

                startBlock(nonNullBlk, "safenav_ok")
                val unwrapped = evalTemp(IrExpr.UnwrapNullable(subjAtom, checked = false, nav.span))
                val v = lowerNonNullNavigation(unwrapped, nav.memberName, nav.span)
                if (blockOpen && v != null) {
                    val wrapped = if (v.type is IrType.Nullable) v else evalTemp(IrExpr.WrapNullable(v, innerResType, nav.span))
                    emitStmt(IrStmt.AssignTemp(resTemp, outType, ensureExactOrAssignable(wrapped, outType, nav.span), nav.span))
                    terminate(IrTerminator.Goto(mergeBlk, nav.span))
                } else if (blockOpen) {
                    terminate(IrTerminator.Goto(mergeBlk, nav.span))
                }

                startBlock(mergeBlk, "safenav_merge")
                return IrAtom.TempRef(resTemp, outType)
            }

            private fun lowerNonNullNavigation(subjAtom: IrAtom, memberName: String, span: SourceSpan): IrAtom? {
                when (val t = subjAtom.type) {
                    is IrType.IntArray -> {
                        return when (memberName) {
                            "size" -> evalTemp(IrExpr.ArrayLen(subjAtom, span))
                            "lastIndex" -> {
                                val len = evalTemp(IrExpr.ArrayLen(subjAtom, span))
                                evalTemp(IrExpr.Binary(IrBinaryOp.SUB, len, IrAtom.ConstI32(1), IrType.I32, span))
                            }
                            else -> {
                                errors += IrAllowlistError("KOTL-IR-DISALLOWED-PROP", span, "IntArray property '.$memberName' is outside the allowlist")
                                null
                            }
                        }
                    }
                    is IrType.StrView -> {
                        if (isPhase7 && memberName == "length") {
                            return evalTemp(IrExpr.StrUtf16Len(subjAtom, span))
                        }
                        if (isPhase7 && memberName == "lastIndex") {
                            val len = evalTemp(IrExpr.StrUtf16Len(subjAtom, span))
                            return evalTemp(IrExpr.Binary(IrBinaryOp.SUB, len, IrAtom.ConstI32(1), IrType.I32, span))
                        }
                        errors += IrAllowlistError("KOTL-IR-UNREGISTERED-OP", span, "String property '.$memberName' is not supported")
                        return null
                    }
                    is IrType.StructVal -> {
                        val sdef = structsById[t.structId]
                        val field = sdef?.fields?.firstOrNull { it.name == memberName }
                        if (field != null) {
                            return evalTemp(IrExpr.FieldGet(subjAtom, t.structId, field.index, field.type, span))
                        }
                    }
                    is IrType.StructRef -> {
                        if (t.structId != XorWowRandomIr.RANDOM_STRUCT_ID) {
                            val sdef = structsById[t.structId]
                            val field = sdef?.fields?.firstOrNull { it.name == memberName }
                            if (field != null) {
                                return evalTemp(IrExpr.FieldGet(subjAtom, t.structId, field.index, field.type, span))
                            }
                        }
                    }
                    else -> Unit
                }
                errors += IrAllowlistError("KOTL-IR-DISALLOWED-NAV", span, "Member access '.$memberName' on ${subjAtom.type.displayName} is rejected")
                return null
            }

            // =====================================================================
            // Calls: Safe calls, Constructors, Lambdas, Sequences, Eager Arrays,
            //        User Extensions/Methods/Generics, Registry Builtins, Intrinsics
            // =====================================================================
            private fun lowerCall(call: CheckedCallV1): IrAtom? {
                if (call.safeCall) {
                    if (!isPhase7) {
                        errors += IrAllowlistError("KOTL-IR-SAFE-CALL", call.span, "Safe call '?.${call.functionName}' is rejected in Phase 5")
                        return null
                    }
                    return lowerSafeCall(call)
                }

                // XMM Layer 2: Recognize kotl.xmm.* intrinsics strictly via resolved targetId (never by simple name!),
                // supported in BOTH PHASE5_MINIMAL and PHASE7_IDIOMATIC profiles.
                if (isXmmIntrinsicCall(call)) {
                    return lowerXmmIntrinsicCall(call)
                }

                if (!isPhase7 && call.typeArguments.isNotEmpty()) {
                    errors += IrAllowlistError("KOTL-IR-GENERIC-CALL", call.span, "Generic call '${call.functionName}<...>' is rejected in Phase 5")
                    return null
                }

                // 0. Phase 7: Invoking a bound lambda parameter or local lambda val (`f(x)`, `a()`)!
                if (isPhase7 && call.receiver == null && call.calleeKind == "Property") {
                    val refKey = call.transformedRefName ?: call.functionName
                    lambdaBindings[refKey]?.let { bound ->
                        return invokeBoundLambdaParam(bound, call)
                    }
                    localLambdaVals[refKey]?.let { localLam ->
                        val argAtoms = call.arguments.map { lowerExpr(it.value) ?: return null }
                        val retT = lowerType(call.type, call.span, allowUnit = true, allowArray = true, typeSubst = typeSubst, packageHint = packageName) ?: return null
                        return inlineLambdaBody(localLam, argAtoms, retT, call.span, callSiteLabel = call.functionName, allowNonLocal = false)
                    }
                }

                // 1. Phase 7: Bounded registered callbacks (`registerHandler`, `dispatchHandler`, `clearHandler`)!
                if (isPhase7 && call.receiver == null) {
                    when (call.functionName) {
                        "registerHandler" -> return lowerRegisterHandlerCall(call)
                        "dispatchHandler" -> {
                            callbackSlotSpanBySlot.putIfAbsent("default", call.span)
                            callbackHandlersBySlot.getOrPut("default") { mutableListOf() }
                            emitStmt(IrStmt.DispatchCallback("default", call.span))
                            return IrAtom.ConstUnit
                        }
                        "clearHandler" -> {
                            callbackSlotSpanBySlot.putIfAbsent("default", call.span)
                            callbackHandlersBySlot.getOrPut("default") { mutableListOf() }
                            emitStmt(IrStmt.ClearCallback("default", call.span))
                            return IrAtom.ConstUnit
                        }
                    }
                }

                // 2. Fixed-capacity `IntArray(constSize)` (and Phase 7 `IntArray(constSize) { i -> ... }`)
                if (call.receiver == null && call.functionName == "IntArray" && call.type.name == "IntArray" && !call.type.isNullable) {
                    return lowerIntArrayAlloc(call)
                }

                // 3. Phase 7: Class primary constructor call `Vec2(x, y)` / `Counter(0)`!
                if (isPhase7 && call.receiver == null && (call.calleeKind == "Constructor" || isStructTypeName(call.functionName, packageName))) {
                    val sid = resolveStructId(call.ownerTypeName ?: call.functionName, packageName)
                        ?: resolveStructId(call.type.name, packageName)
                    if (sid != null) {
                        return lowerStructConstructor(sid, call)
                    }
                }

                // 4. Phase 7: Sequence terminal call (`seq.count()`, `samples.asSequence().filter{...}.take(8).count()`, etc.)!
                val recv = call.receiver
                if (isPhase7 && recv != null) {
                    val recvTypeSubst = substituteType(recv.type, typeSubst)
                    if (recvTypeSubst.name == "Sequence" && !recvTypeSubst.isNullable) {
                        return lowerSequenceTerminalCall(call, recv)
                    }
                }

                // 5. Phase 7: Implicit `this` member method call inside a class body!
                if (isPhase7 && recv == null && ownerStructId != null && call.calleeKind == "ClassMemberFunction") {
                    val mSig = resolveMemberMethodSig(ownerStructId, call)
                    if (mSig != null) {
                        val thisAtom = paramsByRef["this"]?.let { IrAtom.ParamRef(it.index, it.name, it.type) } ?: return null
                        return lowerUserFunctionCall(call, mSig, explicitReceiverAtom = thisAtom)
                    }
                }

                // 6. Receiver calls: member methods, user extension functions, eager array/list ops, registry builtins!
                if (recv != null) {
                    return lowerReceiverCall(call, recv)
                }

                // 7. Direct static call to user function (including Phase 7 generic / higher-order specialization!)
                val userChecked = call.transformedRefName?.let { allFunctionsByRef[it] }
                    ?: call.targetId?.let { uniqueFunctionsById[it] }
                if (userChecked != null) {
                    if (isPhase7 && isTemplateOrHigherOrder(userChecked)) {
                        return lowerSpecializedUserCall(call, userChecked, explicitReceiverAtom = null, receiverCheckedType = null)
                    }
                    val userSig = fnSignaturesByRef[userChecked.transformedRefName]
                    if (userSig != null) {
                        return lowerUserFunctionCall(call, userSig)
                    }
                }

                // 8. Direct static call to an allowlisted board/host intrinsic
                val matchingIntrinsics = intrinsicsByName[call.functionName].orEmpty()
                if (matchingIntrinsics.isNotEmpty()) {
                    return lowerIntrinsicCall(call, matchingIntrinsics)
                }

                // 9. Phase 7: Top-level stdlib calls validated strictly via versioned StdlibOperationRegistry (ZERO reflection!)
                if (isPhase7) {
                    return lowerTopLevelStdlibCall(call)
                }

                // 10. Fail closed for everything else (Phase 5 diagnostic preserved)
                errors += IrAllowlistError(
                    code = "KOTL-IR-DISALLOWED-CALL",
                    span = call.span,
                    reason = "Call '${call.functionName}' (target=${call.targetId}, kind=${call.calleeKind}) is unresolved or outside the Phase 5 allowlist",
                )
                return null
            }

            private fun isXmmIntrinsicCall(call: CheckedCallV1): Boolean {
                val tid = call.targetId ?: return false
                if (call.receiver != null || tid !in XmmIntrinsics.ALL_IDS) return false
                if (call.calleeKind != "Function" && call.calleeKind != "builtin") return false
                if (call.transformedRefName != null && call.transformedRefName in allFunctionsByRef) return false
                if (tid in uniqueFunctionsById) return false
                return true
            }

            private fun findXmmArg(call: CheckedCallV1, name: String, posIndex: Int): CheckedArgV1? =
                call.arguments.firstOrNull { it.name == name } ?: call.arguments.getOrNull(posIndex)

            private fun extractXmmLambda(call: CheckedCallV1, name: String, posIndex: Int): CheckedLambdaV1? {
                val arg = findXmmArg(call, name, posIndex)?.value
                val lam = when (arg) {
                    is CheckedLambdaV1 -> arg
                    is CheckedVarRefV1 -> localLambdaVals[arg.transformedRefName]
                    else -> null
                }
                if (lam == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-LAMBDA-REQUIRED",
                        span = call.span,
                        reason = "XMM intrinsic '${call.functionName}' (${call.targetId}) requires a statically known inline lambda block",
                    )
                }
                return lam
            }

            private fun lowerXmmReturnType(type: CheckedTypeV1, span: SourceSpan): IrType? {
                val resolved = substituteType(type, typeSubst)
                if (!resolved.isNullable && resolved.name == "Unit") return IrType.UNIT
                if (!resolved.isNullable && resolved.name == "Nothing") return IrType.VOID
                return lowerType(
                    type = resolved,
                    span = span,
                    allowUnit = true,
                    allowArray = true,
                    typeSubst = typeSubst,
                    packageHint = packageName,
                )
            }

            private fun isNonScalarXmmType(type: IrType): Boolean = when (type) {
                IrType.I32, IrType.I64, IrType.U32, IrType.U64, IrType.BOOL, IrType.UNIT, IrType.VOID -> false
                is IrType.Nullable -> isNonScalarXmmType(type.inner)
                is IrType.IntArray, is IrType.StructRef, is IrType.StructVal, is IrType.StrView, is IrType.MutCell -> true
            }

            private fun lowerXmmIntrinsicCall(call: CheckedCallV1): IrAtom? {
                return when (call.targetId) {
                    XmmIntrinsics.RECLAIM_ID -> {
                        if (call.arguments.size != 1) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "reclaim expects 1 block argument, got ${call.arguments.size}")
                            return null
                        }
                        val blockLam = extractXmmLambda(call, "block", 0) ?: return null
                        val retT = lowerXmmReturnType(call.type, call.span) ?: return null
                        val scopeId = nextXmmScopeId++
                        // C10: When `reclaim { ... }` directly returns a fresh independent allocation
                        // (e.g. `val c = reclaim { IntArray(4) }` or `val c = reclaim { val t = IntArray(4); Box(t[0]) }`),
                        // close the reclaim scope BEFORE allocating the returned outer storage so reclaim-local
                        // temporaries are reclaimed while the independent returned value belongs to the outer scope!
                        val bodyStmts = blockLam.body.statements
                        val lastExpr = if (!blockContainsReturn(blockLam.body) && isNonScalarXmmType(retT) && bodyStmts.isNotEmpty()) {
                            (bodyStmts.last() as? CheckedExprStmtV1)?.expr
                        } else {
                            null
                        }
                        val isDirectIntArrayReturn = lastExpr is CheckedCallV1 &&
                            lastExpr.receiver == null &&
                            lastExpr.functionName == "IntArray" &&
                            lastExpr.type.name == "IntArray" &&
                            !lastExpr.type.isNullable &&
                            (lastExpr.arguments.size == 1 || bodyStmts.size == 1)
                        val directStructId: String? = if (!isDirectIntArrayReturn &&
                            isPhase7 &&
                            lastExpr is CheckedCallV1 &&
                            lastExpr.receiver == null &&
                            (lastExpr.calleeKind == "Constructor" || isStructTypeName(lastExpr.functionName, packageName))
                        ) {
                            resolveStructId(lastExpr.ownerTypeName ?: lastExpr.functionName, packageName)
                                ?: resolveStructId(lastExpr.type.name, packageName)
                        } else {
                            null
                        }

                        if (isDirectIntArrayReturn) {
                            val arrCall = lastExpr as CheckedCallV1
                            emitStmt(IrStmt.EnterReclaimScope(scopeId, call.span))
                            activeXmmScopes.addLast(ActiveXmmScope.Reclaim(scopeId, call.span))
                            scopeStack.addLast(LinkedHashMap())
                            try {
                                for (i in 0 until bodyStmts.size - 1) {
                                    if (!blockOpen) break
                                    lowerStmt(bodyStmts[i])
                                }
                            } finally {
                                scopeStack.removeLast()
                                activeXmmScopes.removeLast()
                            }
                            if (blockOpen) {
                                emitStmt(IrStmt.ExitReclaimScope(scopeId, call.span))
                                val arrAtom = lowerIntArrayAlloc(arrCall) ?: return null
                                return ensureExactOrAssignable(arrAtom, retT, call.span)
                            }
                            return null
                        }

                        if (directStructId != null) {
                            val ctorCall = lastExpr as CheckedCallV1
                            emitStmt(IrStmt.EnterReclaimScope(scopeId, call.span))
                            activeXmmScopes.addLast(ActiveXmmScope.Reclaim(scopeId, call.span))
                            scopeStack.addLast(LinkedHashMap())
                            var scopeExited = false
                            val result = try {
                                for (i in 0 until bodyStmts.size - 1) {
                                    if (!blockOpen) break
                                    lowerStmt(bodyStmts[i])
                                }
                                if (blockOpen) {
                                    val structAtom = lowerStructConstructor(
                                        structId = directStructId,
                                        call = ctorCall,
                                        beforeAlloc = {
                                            activeXmmScopes.removeLast()
                                            scopeExited = true
                                            if (blockOpen) {
                                                emitStmt(IrStmt.ExitReclaimScope(scopeId, call.span))
                                            }
                                        },
                                    )
                                    if (blockOpen && structAtom != null) {
                                        ensureExactOrAssignable(structAtom, retT, call.span)
                                    } else {
                                        null
                                    }
                                } else {
                                    null
                                }
                            } finally {
                                scopeStack.removeLast()
                                if (!scopeExited) {
                                    activeXmmScopes.removeLast()
                                    if (blockOpen) {
                                        emitStmt(IrStmt.ExitReclaimScope(scopeId, call.span))
                                    }
                                }
                            }
                            return result
                        }

                        emitStmt(IrStmt.EnterReclaimScope(scopeId, call.span))
                        activeXmmScopes.addLast(ActiveXmmScope.Reclaim(scopeId, call.span))
                        val result = try {
                            inlineLambdaBody(
                                lambda = blockLam,
                                argAtoms = emptyList(),
                                expectedRetType = retT,
                                span = call.span,
                                callSiteLabel = "reclaim",
                                allowNonLocal = true,
                            )
                        } finally {
                            activeXmmScopes.removeLast()
                        }
                        if (blockOpen) {
                            emitStmt(IrStmt.ExitReclaimScope(scopeId, call.span))
                        }
                        result
                    }
                    XmmIntrinsics.BORROW_ID -> {
                        if (call.arguments.size != 2) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "borrow expects 2 arguments (value, block), got ${call.arguments.size}")
                            return null
                        }
                        val valueArg = findXmmArg(call, "value", 0)
                        if (valueArg == null) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "borrow missing value argument")
                            return null
                        }
                        val blockLam = extractXmmLambda(call, "block", 1) ?: return null
                        val valAtom = lowerExpr(valueArg.value) ?: return null
                        val retT = lowerXmmReturnType(call.type, call.span) ?: return null
                        val borrowId = nextXmmBorrowId++
                        emitStmt(IrStmt.BeginBorrow(borrowId, valAtom, call.span))
                        activeXmmScopes.addLast(ActiveXmmScope.Borrow(borrowId, call.span))
                        val result = try {
                            inlineLambdaBody(
                                lambda = blockLam,
                                argAtoms = listOf(valAtom),
                                expectedRetType = retT,
                                span = call.span,
                                callSiteLabel = "borrow",
                                allowNonLocal = true,
                            )
                        } finally {
                            activeXmmScopes.removeLast()
                        }
                        val finalizedResult = if (blockOpen && result != null && isNonScalarXmmType(retT)) {
                            val resTid = newTemp(result.type)
                            emitStmt(IrStmt.AssignTemp(resTid, result.type, result, call.span))
                            IrAtom.TempRef(resTid, result.type)
                        } else {
                            result
                        }
                        if (blockOpen) {
                            emitStmt(IrStmt.EndBorrow(borrowId, call.span))
                        }
                        finalizedResult
                    }
                    XmmIntrinsics.SURRENDER_ID -> {
                        if (call.arguments.size != 1) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "surrender expects 1 value argument, got ${call.arguments.size}")
                            return null
                        }
                        val valueArg = findXmmArg(call, "value", 0)
                        if (valueArg == null) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "surrender missing value argument")
                            return null
                        }
                        val valAtom = lowerExpr(valueArg.value) ?: return null
                        emitStmt(IrStmt.SurrenderValue(valAtom, call.span))
                        if (isNonScalarXmmType(valAtom.type)) {
                            val movedTid = newTemp(valAtom.type)
                            emitStmt(IrStmt.AssignTemp(movedTid, valAtom.type, valAtom, call.span))
                            IrAtom.TempRef(movedTid, valAtom.type)
                        } else {
                            valAtom
                        }
                    }
                    XmmIntrinsics.SURRENDER_SCOPED_ID -> {
                        if (call.arguments.size != 2) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "surrender(value, block) expects 2 arguments, got ${call.arguments.size}")
                            return null
                        }
                        val valueArg = findXmmArg(call, "value", 0)
                        if (valueArg == null) {
                            errors += IrAllowlistError("KOTL-IR-XMM-ARITY", call.span, "surrender missing value argument")
                            return null
                        }
                        val blockLam = extractXmmLambda(call, "block", 1) ?: return null
                        val valAtom = lowerExpr(valueArg.value) ?: return null
                        val retT = lowerXmmReturnType(call.type, call.span) ?: return null
                        emitStmt(IrStmt.SurrenderValue(valAtom, call.span))
                        val transferredAtom = if (isNonScalarXmmType(valAtom.type)) {
                            val movedTid = newTemp(valAtom.type)
                            emitStmt(IrStmt.AssignTemp(movedTid, valAtom.type, valAtom, call.span))
                            IrAtom.TempRef(movedTid, valAtom.type)
                        } else {
                            valAtom
                        }
                        inlineLambdaBody(
                            lambda = blockLam,
                            argAtoms = listOf(transferredAtom),
                            expectedRetType = retT,
                            span = call.span,
                            callSiteLabel = "surrender",
                            allowNonLocal = true,
                        )
                    }
                    else -> null
                }
            }

            private fun lowerSafeCall(call: CheckedCallV1): IrAtom? {
                val recvExpr = call.receiver ?: return null
                val recvAtom = lowerExpr(recvExpr) ?: return null
                val rType = recvAtom.type
                val recvCheckedSubst = substituteType(recvExpr.type, typeSubst)
                val callRetChecked = substituteType(call.type, typeSubst)
                val isUnitCall = callRetChecked.name == "Unit"

                if (rType !is IrType.Nullable) {
                    val v = lowerReceiverCallWithAtom(call, recvAtom, recvCheckedSubst.copy(isNullable = false)) ?: return null
                    if (isUnitCall) return evalTemp(IrExpr.WrapNullable(IrAtom.ConstUnit, IrType.UNIT, call.span))
                    return if (v.type is IrType.Nullable) v else evalTemp(IrExpr.WrapNullable(v, v.type, call.span))
                }

                val isNull = evalTemp(IrExpr.IsNull(recvAtom, call.span))
                val nullBlk = allocBlockId()
                val nonNullBlk = allocBlockId()
                val mergeBlk = allocBlockId()

                // M1: Emit Nullable(UNIT) for Unit-returning safe calls so `c?.bump(1) ?: fallback()`
                // invokes fallback() iff c == null!
                if (isUnitCall) {
                    val outType = IrType.Nullable(IrType.UNIT)
                    val resTemp = newTemp(outType)
                    terminate(IrTerminator.Branch(isNull, nullBlk, nonNullBlk, call.span))
                    startBlock(nullBlk, "safecall_skip")
                    emitStmt(IrStmt.AssignTemp(resTemp, outType, IrAtom.ConstNull(IrType.UNIT), call.span))
                    terminate(IrTerminator.Goto(mergeBlk, call.span))

                    startBlock(nonNullBlk, "safecall_invoke")
                    val unwrapped = evalTemp(IrExpr.UnwrapNullable(recvAtom, checked = false, call.span))
                    lowerReceiverCallWithAtom(call, unwrapped, recvCheckedSubst.copy(isNullable = false))
                    if (blockOpen) {
                        val wrapped = evalTemp(IrExpr.WrapNullable(IrAtom.ConstUnit, IrType.UNIT, call.span))
                        emitStmt(IrStmt.AssignTemp(resTemp, outType, wrapped, call.span))
                        terminate(IrTerminator.Goto(mergeBlk, call.span))
                    }

                    startBlock(mergeBlk, "safecall_merge")
                    return IrAtom.TempRef(resTemp, outType)
                }

                val innerRetType = lowerType(
                    callRetChecked.copy(isNullable = false),
                    call.span,
                    allowUnit = false,
                    allowArray = false,
                    typeSubst = typeSubst,
                    packageHint = packageName,
                ) ?: return null
                val outType = IrType.Nullable(innerRetType)
                val resTemp = newTemp(outType)

                terminate(IrTerminator.Branch(isNull, nullBlk, nonNullBlk, call.span))

                startBlock(nullBlk, "safecall_null")
                emitStmt(IrStmt.AssignTemp(resTemp, outType, IrAtom.ConstNull(innerRetType), call.span))
                terminate(IrTerminator.Goto(mergeBlk, call.span))

                startBlock(nonNullBlk, "safecall_invoke")
                val unwrapped = evalTemp(IrExpr.UnwrapNullable(recvAtom, checked = false, call.span))
                val v = lowerReceiverCallWithAtom(call, unwrapped, recvCheckedSubst.copy(isNullable = false))
                if (blockOpen && v != null) {
                    val wrapped = if (v.type is IrType.Nullable) v else evalTemp(IrExpr.WrapNullable(v, innerRetType, call.span))
                    emitStmt(IrStmt.AssignTemp(resTemp, outType, ensureExactOrAssignable(wrapped, outType, call.span), call.span))
                    terminate(IrTerminator.Goto(mergeBlk, call.span))
                } else if (blockOpen) {
                    terminate(IrTerminator.Goto(mergeBlk, call.span))
                }

                startBlock(mergeBlk, "safenav_merge")
                return IrAtom.TempRef(resTemp, outType)
            }

            private fun lowerReceiverCall(call: CheckedCallV1, recv: CheckedExprV1): IrAtom? {
                // Phase 7: User extension function or member method check FIRST (never shadow user extensions with builtins!)
                if (isPhase7) {
                    val userExt = call.transformedRefName?.let { allFunctionsByRef[it] }
                        ?: call.targetId?.let { uniqueFunctionsById[it] }
                    if (userExt != null) {
                        val recvAtom = lowerExpr(recv) ?: return null
                        if (isTemplateOrHigherOrder(userExt)) {
                            return lowerSpecializedUserCall(call, userExt, recvAtom, substituteType(recv.type, typeSubst))
                        }
                        val sig = fnSignaturesByRef[userExt.transformedRefName]
                        if (sig != null) {
                            return lowerUserFunctionCall(call, sig, explicitReceiverAtom = recvAtom)
                        }
                    }
                }

                // Evaluate receiver once and dispatch
                val recvAtom = lowerExpr(recv) ?: return null
                return lowerReceiverCallWithAtom(call, recvAtom, substituteType(recv.type, typeSubst))
            }

            private fun lowerReceiverCallWithAtom(
                call: CheckedCallV1,
                recvAtom: IrAtom,
                recvCheckedType: CheckedTypeV1,
            ): IrAtom? {
                // Phase 7: User extension function (if coming via safe call)
                if (isPhase7) {
                    val userExt = call.transformedRefName?.let { allFunctionsByRef[it] }
                        ?: call.targetId?.let { uniqueFunctionsById[it] }
                    if (userExt != null) {
                        if (isTemplateOrHigherOrder(userExt)) {
                            return lowerSpecializedUserCall(call, userExt, recvAtom, recvCheckedType)
                        }
                        val sig = fnSignaturesByRef[userExt.transformedRefName]
                        if (sig != null) {
                            return lowerUserFunctionCall(call, sig, explicitReceiverAtom = recvAtom)
                        }
                    }

                    // Member method on a user struct (StructVal or StructRef)
                    val structId = when (val rt = recvAtom.type) {
                        is IrType.StructVal -> rt.structId
                        is IrType.StructRef -> rt.structId
                        else -> null
                    }
                    if (structId != null) {
                        val mSig = resolveMemberMethodSig(structId, call)
                        if (mSig != null) {
                            return lowerUserFunctionCall(call, mSig, explicitReceiverAtom = recvAtom)
                        }
                    }
                }

                return lowerReceiverBuiltinCall(call, recvAtom, recvCheckedType)
            }

            private fun resolveMemberMethodSig(structId: String, call: CheckedCallV1): FunctionSig? {
                call.targetId?.let { memberSigByMethodId[it]?.let { sig -> return sig } }
                val cls = checkedClassByStructId[structId] ?: return null
                val ref = call.transformedRefName
                if (ref != null) {
                    cls.methods.firstOrNull { it.transformedRefName == ref }?.let { m ->
                        memberSigByMethodId[m.id]?.let { return it }
                    }
                }
                return cls.methods.firstOrNull { it.name == call.functionName && it.parameters.size == call.arguments.size }
                    ?.let { memberSigByMethodId[it.id] }
            }

            private fun lowerResolvedOperatorCall(call: CheckedCallV1, recvAtom: IrAtom, argAtoms: List<IrAtom>): IrAtom? {
                val structId = when (val rt = recvAtom.type) {
                    is IrType.StructVal -> rt.structId
                    is IrType.StructRef -> rt.structId
                    else -> null
                }
                val sig = structId?.let { resolveMemberMethodSig(it, call) }
                    ?: call.transformedRefName?.let { fnSignaturesByRef[it] }
                    ?: call.targetId?.let { uniqueFunctionsById[it]?.transformedRefName }?.let { fnSignaturesByRef[it] }
                if (sig == null) {
                    errors += IrAllowlistError("KOTL-IR-DISALLOWED-CALL", call.span, "Unresolved operator call '${call.functionName}'")
                    return null
                }
                val allArgs = listOf(recvAtom) + argAtoms.mapIndexed { i, a ->
                    ensureExactOrAssignable(a, sig.params[i + 1].type, call.span)
                }
                val destTid = if (sig.returnType === IrType.UNIT || sig.returnType === IrType.VOID) null else newTemp(sig.returnType)
                emitStmt(IrStmt.Call(sig.irId, allArgs, destTid, sig.returnType, call.span))
                return if (destTid != null) IrAtom.TempRef(destTid, sig.returnType) else IrAtom.ConstUnit
            }

            // =====================================================================
            // Phase 7: Struct Constructor Lowering (`Vec2(x, y)`, `Counter(n)`)
            // =====================================================================
            private fun lowerStructConstructor(
                structId: String,
                call: CheckedCallV1,
                beforeAlloc: (() -> Unit)? = null,
            ): IrAtom? {
                val cls = checkedClassByStructId[structId] ?: return null
                val sdef = structsById[structId] ?: return null
                val ctorParams = cls.primaryConstructorParams
                val ctorParamTypes = ctorParams.map { cp ->
                    lowerType(cp.type, cp.span, allowUnit = false, allowArray = true) ?: return null
                }
                val evaluated = lowerNamedOrPositionalArgs(
                    args = call.arguments,
                    paramNames = ctorParams.map { it.name },
                    paramTypes = ctorParamTypes,
                    callName = cls.name,
                    span = call.span,
                    allowMissing = true,
                ) ?: return null

                val ctorArgByRef = LinkedHashMap<String, IrAtom>()
                val ctorArgByName = LinkedHashMap<String, IrAtom>()
                for (i in ctorParams.indices) {
                    val cp = ctorParams[i]
                    val atom = evaluated[i] ?: run {
                        val defExpr = cp.defaultValue
                        if (defExpr == null) {
                            errors += IrAllowlistError("KOTL-IR-MISSING-ARG", call.span, "Missing constructor argument '${cp.name}' for '${cls.name}'")
                            return null
                        }
                        defaultEvalStack.addLast(DefaultEvalScope(scopeStack.size, ctorArgByRef.toMap()))
                        try {
                            lowerExprWithCoercion(defExpr, ctorParamTypes[i])
                        } finally {
                            defaultEvalStack.removeLast()
                        } ?: return null
                    }
                    ctorArgByRef[cp.transformedRefName] = atom
                    ctorArgByName[cp.name] = atom
                }

                // Evaluate fields in exact struct field order (primary constructor properties + body properties)
                val fieldAtoms = mutableListOf<IrAtom>()
                for (f in sdef.fields) {
                    val fromCtor = ctorArgByName[f.name]
                    if (fromCtor != null) {
                        fieldAtoms += ensureExactOrAssignable(fromCtor, f.type, call.span)
                    } else {
                        val bodyProp = cls.properties.firstOrNull { it.name == f.name }
                        val initExpr = bodyProp?.initialValue
                        if (initExpr == null) {
                            errors += IrAllowlistError("KOTL-IR-FIELD-NO-INIT", f.span, "Member property '${cls.name}.${f.name}' lacks initializer")
                            return null
                        }
                        inlineParamBindings.addLast(LinkedHashMap(ctorArgByRef))
                        val v = try {
                            lowerExprWithCoercion(initExpr, f.type)
                        } finally {
                            inlineParamBindings.removeLast()
                        } ?: return null
                        fieldAtoms += v
                    }
                }

                beforeAlloc?.invoke()
                return if (isValueStructById[structId] == true) {
                    evalTemp(IrExpr.ConstructStructVal(structId, fieldAtoms, call.span))
                } else {
                    val slotId = structSlots.size
                    structSlots += IrStructSlot(slotId, structId, call.span)
                    val refType = IrType.StructRef(structId)
                    val destTid = newTemp(refType)
                    emitStmt(IrStmt.AllocStruct(slotId, structId, fieldAtoms, destTid, call.span))
                    IrAtom.TempRef(destTid, refType)
                }
            }

            // =====================================================================
            // Phase 7: Generic Monomorphization & Higher-Order Specialization (Tiers 1 & 2, hardened for H6)
            // =====================================================================
            private fun lowerSpecializedUserCall(
                call: CheckedCallV1,
                template: CheckedFunctionV1,
                explicitReceiverAtom: IrAtom?,
                receiverCheckedType: CheckedTypeV1?,
            ): IrAtom? {
                // 1. Resolve concrete type substitution map for template.typeParameters (merging outer typeSubst!)
                val subst = LinkedHashMap<String, CheckedTypeV1>(typeSubst)
                val templateTypeParamNames = template.typeParameters.mapTo(HashSet()) { it.name }
                if (template.typeParameters.isNotEmpty()) {
                    if (call.typeArguments.size == template.typeParameters.size) {
                        for (i in template.typeParameters.indices) {
                            subst[template.typeParameters[i].name] = substituteType(call.typeArguments[i], typeSubst)
                        }
                    } else {
                        // Infer type arguments strictly against exact `templateTypeParamNames` (no length<=2 heuristic!)
                        if (template.receiverType != null && receiverCheckedType != null) {
                            unifyTypeParams(template.receiverType!!, receiverCheckedType, templateTypeParamNames, subst)
                        }
                        for (arg in call.arguments) {
                            val pIdx = if (arg.name != null) template.parameters.indexOfFirst { it.name == arg.name } else arg.index
                            val param = template.parameters.getOrNull(pIdx) ?: continue
                            unifyTypeParams(param.type, substituteType(arg.value.type, typeSubst), templateTypeParamNames, subst)
                        }
                    }
                    for (tp in template.typeParameters) {
                        if (tp.name !in subst) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-GENERIC-INFER",
                                span = call.span,
                                reason = "Could not determine concrete type argument for '${tp.name}' in call to '${template.name}'",
                            )
                            return null
                        }
                    }
                }

                // 2. Partition call arguments into value arguments vs lambda arguments (evaluating value args left-to-right!)
                val valueArgsByParamIdx = arrayOfNulls<IrAtom>(template.parameters.size)
                val lambdaArgsByParamRef = LinkedHashMap<String, CheckedLambdaV1>()
                for (arg in call.arguments) {
                    val pIdx = if (arg.name != null) template.parameters.indexOfFirst { it.name == arg.name } else arg.index
                    val param = template.parameters.getOrNull(pIdx)
                    if (param == null) {
                        errors += IrAllowlistError("KOTL-IR-CALL-ARG", arg.span, "Unknown argument '${arg.name ?: "#${arg.index}"}' for '${template.name}'")
                        return null
                    }
                    if (param.type.isFunctionType) {
                        val lam = when (val v = arg.value) {
                            is CheckedLambdaV1 -> v
                            is CheckedVarRefV1 -> localLambdaVals[v.transformedRefName]
                            else -> null
                        }
                        if (lam == null) {
                            errors += IrAllowlistError("KOTL-IR-FUNCTION-TYPE", arg.span, "Higher-order parameter '${param.name}' requires a statically known lambda literal")
                            return null
                        }
                        lambdaArgsByParamRef[param.transformedRefName] = lam
                    } else {
                        val expectedIr = lowerType(substituteType(param.type, subst), arg.span, allowUnit = false, allowArray = true, packageHint = packageName) ?: return null
                        valueArgsByParamIdx[pIdx] = lowerExprWithCoercion(arg.value, expectedIr) ?: return null
                    }
                }

                // 3. Collect union of captured local/param/inline-param variables across all lambda arguments (deduplicated -> shared MutCell!)
                val captureRefsOrdered = LinkedHashSet<String>()
                for (lam in lambdaArgsByParamRef.values) {
                    for (cRef in lam.capturedRefs) {
                        // Globals don't need capture parameters; caller locals/params/inline-params/cells do!
                        if (resolveInlineParam(cRef) != null || resolveLocalByRef(cRef) != null || paramsByRef[cRef] != null || cRef in captureParamRefToIndex) {
                            captureRefsOrdered += cRef
                        }
                    }
                }
                val captureAtoms = mutableListOf<IrAtom>()
                val extraCaptureParams = mutableListOf<Triple<String, String, IrType>>()
                val captureTypeSummary = mutableListOf<String>()
                for (cRef in captureRefsOrdered) {
                    val inlineVal = resolveInlineParam(cRef)
                    if (inlineVal != null) {
                        captureAtoms += inlineVal
                        extraCaptureParams += Triple(cRef, "inl_${extraCaptureParams.size}", inlineVal.type)
                        captureTypeSummary += "${cRef}:inl:${inlineVal.type.displayName}"
                        continue
                    }
                    val existingCap = captureParamRefToIndex[cRef]
                    if (existingCap != null) {
                        val pAtom = IrAtom.ParamRef(existingCap.first, "__cap_${existingCap.first}", existingCap.second)
                        captureAtoms += pAtom
                        extraCaptureParams += Triple(cRef, "c${existingCap.first}", existingCap.second)
                        captureTypeSummary += "${cRef}:${existingCap.second.displayName}"
                        continue
                    }
                    val local = resolveLocalByRef(cRef)
                    if (local != null) {
                        // Do not promote a captured `var` to MutCell (&lv) if no lambda in this higher-order call assigns to it!
                        val mutatedByAnyLambda = local.isMutable &&
                            lambdaArgsByParamRef.values.any { lam -> isVarMutatedInBlock(cRef, lam.body, HashSet()) }
                        if (mutatedByAnyLambda) {
                            markLocalCapturedCell(local.id)
                            val cellAtom = evalTemp(IrExpr.AddrOfLocal(local.id, local.type, call.span))
                            captureAtoms += cellAtom
                            extraCaptureParams += Triple(cRef, local.name, cellAtom.type)
                            captureTypeSummary += "${cRef}:mut:${local.type.displayName}"
                        } else {
                            val valAtom = IrAtom.LocalRef(local.id, local.name, local.type)
                            captureAtoms += valAtom
                            extraCaptureParams += Triple(cRef, local.name, local.type)
                            captureTypeSummary += "${cRef}:val:${local.type.displayName}"
                        }
                        continue
                    }
                    val param = paramsByRef[cRef]
                    if (param != null) {
                        val valAtom = IrAtom.ParamRef(param.index, param.name, param.type)
                        captureAtoms += valAtom
                        extraCaptureParams += Triple(cRef, param.name, param.type)
                        captureTypeSummary += "${cRef}:param:${param.type.displayName}"
                    }
                }

                // 4. Compute exact deduplication key (H6: includes outer typeSubst when present!)
                val typeArgKey = template.typeParameters.joinToString(",") { tp ->
                    subst.getValue(tp.name).descriptiveName()
                }
                val outerSubstKey = if (typeSubst.isEmpty()) "" else {
                    "@outer[" + typeSubst.entries.sortedBy { it.key }.joinToString(",") { (k, v) -> "$k=${v.descriptiveName()}" } + "]"
                }
                val lamKey = if (lambdaArgsByParamRef.isEmpty()) {
                    ""
                } else {
                    "#" + lambdaArgsByParamRef.entries.joinToString("|") { (k, lam) ->
                        "$k@${lam.span.file}:${lam.span.line}:${lam.span.col}:${lam.span.startOffset}"
                    } + "#caps:" + captureTypeSummary.joinToString(",")
                }
                val specKey = "${template.transformedRefName}<$typeArgKey>$outerSubstKey$lamKey"
                instantiatedTemplateRefs += template.transformedRefName

                val specSig = specializedSigs.getOrPut(specKey) {
                    val ord = nextSpecOrdinal++
                    val specIrId = "${irIdByFnRef.getValue(template.transformedRefName)}__spec_${ord}_${typeArgKey.replace(SPEC_KEY_SANITIZE_REGEX, "_")}"
                    val baseSig = lowerFunctionSignature(
                        fn = template,
                        typeSubst = subst,
                        customIrId = specIrId,
                        lambdaParamNames = lambdaArgsByParamRef.keys,
                        extraCaptureParams = extraCaptureParams,
                    ) ?: return null

                    val boundLambdas = LinkedHashMap<String, BoundLambdaParam>()
                    for ((pRef, lam) in lambdaArgsByParamRef) {
                        val capSrcMap = LinkedHashMap<String, CaptureSource>()
                        for ((cRef, pair) in baseSig.captureParamRefToIndex) {
                            capSrcMap[cRef] = CaptureSource.ViaParam(pair.first, pair.second, pair.second is IrType.MutCell)
                        }
                        boundLambdas[pRef] = BoundLambdaParam(lam, capSrcMap, callLabel = template.name)
                    }
                    val fullSig = baseSig.copy(lambdaBindings = boundLambdas)
                    // Register before lowering body so recursion detector sees any cycle cleanly.
                    specializedSigs[specKey] = fullSig
                    val body = template.body
                    if (body == null) {
                        errors += IrAllowlistError("KOTL-IR-ABSTRACT-FN", template.span, "Template function '${template.name}' has no body")
                        return null
                    }
                    val irFn = lowerConcreteFunction(fullSig, body, template.isExpressionBody, isEntry = false)
                    val refinedLen = (irFn.callerSlotReturn as? IrCallerSlotReturn.IntArraySlot)?.length
                    val refinedSig = fullSig.copy(returnType = irFn.returnType, fixedArrayReturnLen = refinedLen)
                    specializedSigs[specKey] = refinedSig
                    refinedSig
                }

                // 5. Build final call arguments: [receiver?] + non-lambda value args + capture atoms (H6: DefaultEvalScope!)
                val finalArgs = mutableListOf<IrAtom>()
                val evaluatedByRef = LinkedHashMap<String, IrAtom>()
                if (explicitReceiverAtom != null) {
                    finalArgs += explicitReceiverAtom
                    evaluatedByRef["this"] = explicitReceiverAtom
                }
                for (i in template.parameters.indices) {
                    val p = template.parameters[i]
                    if (p.transformedRefName in lambdaArgsByParamRef) continue
                    val provided = valueArgsByParamIdx[i]
                    if (provided != null) {
                        finalArgs += provided
                        evaluatedByRef[p.transformedRefName] = provided
                    } else {
                        val defExpr = p.defaultValue
                        if (defExpr == null) {
                            errors += IrAllowlistError("KOTL-IR-MISSING-ARG", call.span, "Missing argument '${p.name}' in call to '${template.name}'")
                            return null
                        }
                        val expectedT = lowerType(substituteType(p.type, subst), p.span, allowUnit = false, allowArray = true, packageHint = packageName) ?: return null
                        defaultEvalStack.addLast(DefaultEvalScope(scopeStack.size, evaluatedByRef.toMap()))
                        val defAtom = try {
                            lowerExprWithCoercion(defExpr, expectedT)
                        } finally {
                            defaultEvalStack.removeLast()
                        } ?: return null
                        finalArgs += defAtom
                        evaluatedByRef[p.transformedRefName] = defAtom
                    }
                }
                finalArgs.addAll(captureAtoms)

                val latestSpecSig = specializedSigs[specKey] ?: specSig
                val destTid = if (latestSpecSig.returnType === IrType.UNIT || latestSpecSig.returnType === IrType.VOID) null else newTemp(latestSpecSig.returnType)
                emitStmt(IrStmt.Call(latestSpecSig.irId, finalArgs, destTid, latestSpecSig.returnType, call.span))
                if (destTid != null && latestSpecSig.fixedArrayReturnLen != null) {
                    fixedLenByTempId[destTid] = latestSpecSig.fixedArrayReturnLen
                }
                return if (destTid != null) IrAtom.TempRef(destTid, latestSpecSig.returnType) else IrAtom.ConstUnit
            }

            /**
             * H6: Exact type-parameter unification strictly against [typeParamNames] (no length heuristic!)
             * with Nothing? -> T? refinement when `null` precedes/follows a concrete argument.
             */
            private fun unifyTypeParams(
                pattern: CheckedTypeV1,
                actual: CheckedTypeV1,
                typeParamNames: Set<String>,
                out: MutableMap<String, CheckedTypeV1>,
            ) {
                if (pattern.isFunctionType && actual.isFunctionType) {
                    for (i in pattern.parameterTypes.indices) {
                        actual.parameterTypes.getOrNull(i)?.let { unifyTypeParams(pattern.parameterTypes[i], it, typeParamNames, out) }
                    }
                    if (pattern.returnType != null && actual.returnType != null) {
                        unifyTypeParams(pattern.returnType!!, actual.returnType!!, typeParamNames, out)
                    }
                    return
                }
                if (!pattern.isFunctionType && pattern.arguments.isEmpty() && pattern.name in typeParamNames) {
                    val candidate = actual.copy(isNullable = if (pattern.isNullable) false else actual.isNullable)
                    val prev = out[pattern.name]
                    if (prev == null) {
                        out[pattern.name] = candidate
                    } else if (prev.name == "Nothing" && candidate.name != "Nothing") {
                        out[pattern.name] = candidate.copy(isNullable = true)
                    } else if (candidate.name == "Nothing" && prev.name != "Nothing") {
                        out[pattern.name] = prev.copy(isNullable = true)
                    } else if (candidate.isNullable && !prev.isNullable) {
                        out[pattern.name] = prev.copy(isNullable = true)
                    }
                    return
                }
                for (i in pattern.arguments.indices) {
                    actual.arguments.getOrNull(i)?.let { unifyTypeParams(pattern.arguments[i], it, typeParamNames, out) }
                }
            }

            private fun invokeBoundLambdaParam(bound: BoundLambdaParam, call: CheckedCallV1): IrAtom? {
                val argAtoms = call.arguments.map { lowerExpr(it.value) ?: return null }
                val retType = lowerType(call.type, call.span, allowUnit = true, allowArray = true, typeSubst = typeSubst, packageHint = packageName) ?: return null
                return inlineLambdaBody(
                    lambda = bound.lambda,
                    argAtoms = argAtoms,
                    expectedRetType = retType,
                    span = call.span,
                    callSiteLabel = bound.callLabel,
                    allowNonLocal = false,
                )
            }

            private fun isVarMutatedInBlock(refName: String, block: CheckedBlockV1?, visitedLambdas: MutableSet<String>): Boolean {
                if (block == null) return false
                for (stmt in block.statements) {
                    if (isVarMutatedInStmt(refName, stmt, visitedLambdas)) return true
                }
                return false
            }

            private fun isVarMutatedInStmt(refName: String, stmt: CheckedStmtV1, visitedLambdas: MutableSet<String>): Boolean = when (stmt) {
                is CheckedVarDeclV1 -> isVarMutatedInExpr(refName, stmt.initialValue, visitedLambdas)
                is CheckedAssignV1 -> {
                    val t = stmt.target
                    val directTarget = t is CheckedVarRefV1 && t.transformedRefName == refName
                    directTarget ||
                        isVarMutatedInExpr(refName, t, visitedLambdas) ||
                        isVarMutatedInExpr(refName, stmt.value, visitedLambdas) ||
                        isVarMutatedInExpr(refName, stmt.wholeCall, visitedLambdas) ||
                        isVarMutatedInExpr(refName, stmt.preAssignCall, visitedLambdas) ||
                        isVarMutatedInExpr(refName, stmt.assignCall, visitedLambdas)
                }
                is CheckedReturnV1 -> isVarMutatedInExpr(refName, stmt.value, visitedLambdas)
                is CheckedWhileV1 -> isVarMutatedInExpr(refName, stmt.condition, visitedLambdas) || isVarMutatedInBlock(refName, stmt.body, visitedLambdas)
                is CheckedDoWhileV1 -> isVarMutatedInBlock(refName, stmt.body, visitedLambdas) || isVarMutatedInExpr(refName, stmt.condition, visitedLambdas)
                is CheckedForV1 -> isVarMutatedInExpr(refName, stmt.subject, visitedLambdas) || isVarMutatedInBlock(refName, stmt.body, visitedLambdas)
                is CheckedExprStmtV1 -> isVarMutatedInExpr(refName, stmt.expr, visitedLambdas)
                is CheckedBlockStmtV1 -> isVarMutatedInBlock(refName, stmt.block, visitedLambdas)
                else -> false
            }

            private fun isVarMutatedInExpr(refName: String, expr: CheckedExprV1?, visitedLambdas: MutableSet<String>): Boolean {
                if (expr == null) return false
                return when (expr) {
                    is CheckedUnaryOpV1 -> {
                        val opd = expr.operand
                        val isIncDec = (expr.operator == "pre++" || expr.operator == "pre--" || expr.operator == "post++" || expr.operator == "post--") &&
                            opd is CheckedVarRefV1 && opd.transformedRefName == refName
                        isIncDec || isVarMutatedInExpr(refName, opd, visitedLambdas) || isVarMutatedInExpr(refName, expr.operatorCall, visitedLambdas)
                    }
                    is CheckedBinaryOpV1 -> isVarMutatedInExpr(refName, expr.left, visitedLambdas) ||
                        isVarMutatedInExpr(refName, expr.right, visitedLambdas) ||
                        isVarMutatedInExpr(refName, expr.operatorCall, visitedLambdas)
                    is CheckedInfixOpV1 -> isVarMutatedInExpr(refName, expr.left, visitedLambdas) ||
                        isVarMutatedInExpr(refName, expr.right, visitedLambdas) ||
                        isVarMutatedInExpr(refName, expr.call, visitedLambdas)
                    is CheckedElvisV1 -> isVarMutatedInExpr(refName, expr.primary, visitedLambdas) || isVarMutatedInExpr(refName, expr.fallback, visitedLambdas)
                    is CheckedAsOpV1 -> isVarMutatedInExpr(refName, expr.expression, visitedLambdas)
                    is CheckedIndexOpV1 -> isVarMutatedInExpr(refName, expr.subject, visitedLambdas) ||
                        expr.indices.any { isVarMutatedInExpr(refName, it, visitedLambdas) } ||
                        isVarMutatedInExpr(refName, expr.getCall, visitedLambdas)
                    is CheckedNavigationV1 -> isVarMutatedInExpr(refName, expr.subject, visitedLambdas)
                    is CheckedCallV1 -> {
                        val localLam = expr.transformedRefName?.let { localLambdaVals[it] }
                        val localLamMut = localLam != null && visitedLambdas.add(expr.transformedRefName!!) &&
                            isVarMutatedInBlock(refName, localLam.body, visitedLambdas)
                        localLamMut ||
                            isVarMutatedInExpr(refName, expr.receiver, visitedLambdas) ||
                            expr.arguments.any { isVarMutatedInExpr(refName, it.value, visitedLambdas) }
                    }
                    is CheckedIfV1 -> isVarMutatedInExpr(refName, expr.condition, visitedLambdas) ||
                        isVarMutatedInBlock(refName, expr.trueBlock, visitedLambdas) ||
                        isVarMutatedInBlock(refName, expr.falseBlock, visitedLambdas)
                    is CheckedWhenV1 -> isVarMutatedInExpr(refName, expr.subjectExpr, visitedLambdas) ||
                        expr.entries.any { e ->
                            e.conditions.any { isVarMutatedInExpr(refName, it.expression, visitedLambdas) || isVarMutatedInExpr(refName, it.call, visitedLambdas) } ||
                                isVarMutatedInBlock(refName, e.body, visitedLambdas)
                        }
                    is CheckedLambdaV1 -> isVarMutatedInBlock(refName, expr.body, visitedLambdas)
                    is CheckedThrowV1 -> isVarMutatedInExpr(refName, expr.value, visitedLambdas)
                    is CheckedTryV1 -> isVarMutatedInBlock(refName, expr.mainBlock, visitedLambdas) ||
                        expr.catches.any { isVarMutatedInBlock(refName, it.body, visitedLambdas) } ||
                        isVarMutatedInBlock(refName, expr.finallyBlock, visitedLambdas)
                    is CheckedBlockExprV1 -> isVarMutatedInBlock(refName, expr.block, visitedLambdas)
                    is CheckedStringTemplateV1 -> expr.parts.any { isVarMutatedInExpr(refName, it, visitedLambdas) }
                    else -> false
                }
            }

            private fun blockContainsReturn(block: CheckedBlockV1?): Boolean {
                if (block == null) return false
                for (stmt in block.statements) {
                    if (stmtContainsReturn(stmt)) return true
                }
                return false
            }

            private fun stmtContainsReturn(stmt: CheckedStmtV1): Boolean = when (stmt) {
                is CheckedReturnV1 -> true
                is CheckedVarDeclV1 -> exprContainsReturn(stmt.initialValue)
                is CheckedAssignV1 -> exprContainsReturn(stmt.target) || exprContainsReturn(stmt.value) ||
                    exprContainsReturn(stmt.wholeCall) || exprContainsReturn(stmt.preAssignCall) || exprContainsReturn(stmt.assignCall)
                is CheckedWhileV1 -> exprContainsReturn(stmt.condition) || blockContainsReturn(stmt.body)
                is CheckedDoWhileV1 -> blockContainsReturn(stmt.body) || exprContainsReturn(stmt.condition)
                is CheckedForV1 -> exprContainsReturn(stmt.subject) || blockContainsReturn(stmt.body)
                is CheckedExprStmtV1 -> exprContainsReturn(stmt.expr)
                is CheckedBlockStmtV1 -> blockContainsReturn(stmt.block)
                else -> false
            }

            private fun exprContainsReturn(expr: CheckedExprV1?): Boolean {
                if (expr == null) return false
                return when (expr) {
                    is CheckedUnaryOpV1 -> exprContainsReturn(expr.operand) || exprContainsReturn(expr.operatorCall)
                    is CheckedBinaryOpV1 -> exprContainsReturn(expr.left) || exprContainsReturn(expr.right) || exprContainsReturn(expr.operatorCall)
                    is CheckedInfixOpV1 -> exprContainsReturn(expr.left) || exprContainsReturn(expr.right) || exprContainsReturn(expr.call)
                    is CheckedElvisV1 -> exprContainsReturn(expr.primary) || exprContainsReturn(expr.fallback)
                    is CheckedAsOpV1 -> exprContainsReturn(expr.expression)
                    is CheckedIndexOpV1 -> exprContainsReturn(expr.subject) || expr.indices.any(::exprContainsReturn) || exprContainsReturn(expr.getCall)
                    is CheckedNavigationV1 -> exprContainsReturn(expr.subject)
                    is CheckedCallV1 -> exprContainsReturn(expr.receiver) || expr.arguments.any { exprContainsReturn(it.value) }
                    is CheckedIfV1 -> exprContainsReturn(expr.condition) || blockContainsReturn(expr.trueBlock) || blockContainsReturn(expr.falseBlock)
                    is CheckedWhenV1 -> exprContainsReturn(expr.subjectExpr) ||
                        expr.entries.any { e ->
                            e.conditions.any { exprContainsReturn(it.expression) || exprContainsReturn(it.call) } || blockContainsReturn(e.body)
                        }
                    is CheckedLambdaV1 -> blockContainsReturn(expr.body)
                    is CheckedThrowV1 -> exprContainsReturn(expr.value)
                    is CheckedTryV1 -> blockContainsReturn(expr.mainBlock) || expr.catches.any { blockContainsReturn(it.body) } || blockContainsReturn(expr.finallyBlock)
                    is CheckedBlockExprV1 -> blockContainsReturn(expr.block)
                    is CheckedStringTemplateV1 -> expr.parts.any(::exprContainsReturn)
                    else -> false
                }
            }

            /**
             * Inlines a [CheckedLambdaV1] body directly into the active CFG, binding its parameters
             * to [argAtoms] and capturing enclosing locals/captured cells directly (M4: label-aware!).
             * Skips creating a redundant `lam_exit` block when the lambda body contains no `return`.
             */
            private fun inlineLambdaBody(
                lambda: CheckedLambdaV1,
                argAtoms: List<IrAtom>,
                expectedRetType: IrType,
                span: SourceSpan,
                callSiteLabel: String? = null,
                allowNonLocal: Boolean = true,
            ): IrAtom? {
                val bindingMap = LinkedHashMap<String, IrAtom>()
                for (i in lambda.parameters.indices) {
                    val p = lambda.parameters[i]
                    val argVal = argAtoms.getOrNull(i) ?: continue
                    if (p.name != "_") {
                        bindingMap[p.transformedRefName] = argVal
                    }
                }
                if (lambda.parameters.isEmpty() && argAtoms.size == 1) {
                    bindingMap["it"] = argAtoms[0]
                }
                val isUnit = expectedRetType === IrType.UNIT || expectedRetType === IrType.VOID
                if (!blockContainsReturn(lambda.body)) {
                    inlineParamBindings.addLast(bindingMap)
                    return try {
                        if (isUnit) {
                            lowerBlockStatements(lambda.body.statements, expectValue = false)
                            IrAtom.ConstUnit
                        } else {
                            val v = lowerBlockValue(lambda.body, expectedRetType)
                            if (blockOpen && v != null) {
                                ensureExactOrAssignable(v, expectedRetType, span)
                            } else if (blockOpen) {
                                terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing lambda value", span))
                                IrAtom.TempRef(newTemp(expectedRetType), expectedRetType)
                            } else {
                                IrAtom.TempRef(newTemp(expectedRetType), expectedRetType)
                            }
                        }
                    } finally {
                        inlineParamBindings.removeLast()
                    }
                }
                val resultTid = if (isUnit) null else newTemp(expectedRetType)
                val exitBlk = allocBlockId()
                val effectiveLabel = lambda.label?.takeIf { it.isNotEmpty() } ?: callSiteLabel

                inlineParamBindings.addLast(bindingMap)
                inlineReturnTargetStack.addLast(InlineReturnTarget(effectiveLabel, resultTid, exitBlk, allowNonLocal, xmmScopeDepth = activeXmmScopes.size))
                try {
                    if (isUnit) {
                        lowerBlockStatements(lambda.body.statements, expectValue = false)
                        if (blockOpen) terminate(IrTerminator.Goto(exitBlk, span))
                    } else {
                        val v = lowerBlockValue(lambda.body, expectedRetType)
                        if (blockOpen && v != null) {
                            emitStmt(IrStmt.AssignTemp(resultTid!!, expectedRetType, ensureExactOrAssignable(v, expectedRetType, span), span))
                            terminate(IrTerminator.Goto(exitBlk, span))
                        } else if (blockOpen) {
                            terminate(IrTerminator.Fault(IrFaultKind.UNREACHABLE, "Missing lambda value", span))
                        }
                    }
                } finally {
                    inlineReturnTargetStack.removeLast()
                    inlineParamBindings.removeLast()
                }
                startBlock(exitBlk, "lam_exit")
                return if (resultTid != null) IrAtom.TempRef(resultTid, expectedRetType) else IrAtom.ConstUnit
            }

            // =====================================================================
            // Phase 7 Tier 3: Bounded Registered Callback (`registerHandler { ... }`)
            // =====================================================================
            private fun lowerRegisterHandlerCall(call: CheckedCallV1): IrAtom? {
                if (call.arguments.size != 1) {
                    errors += IrAllowlistError("KOTL-IR-CALLBACK-ARITY", call.span, "registerHandler expects 1 lambda argument")
                    return null
                }
                val lam = when (val v = call.arguments[0].value) {
                    is CheckedLambdaV1 -> v
                    is CheckedVarRefV1 -> localLambdaVals[v.transformedRefName]
                    else -> null
                }
                if (lam == null) {
                    errors += IrAllowlistError("KOTL-IR-CALLBACK-ARG", call.span, "registerHandler requires a statically known lambda literal")
                    return null
                }

                // Collect any captured local/param/inline-param variables (H6 + C4/C5 verified by StorageAnalyzer!)
                val capturedAtoms = mutableListOf<IrAtom>()
                val capturedLocalIds = mutableListOf<Int>()
                val extraParams = mutableListOf<Triple<String, String, IrType>>()
                val capParamMap = LinkedHashMap<String, Pair<Int, IrType>>()
                for (cRef in lam.capturedRefs) {
                    val inlineVal = resolveInlineParam(cRef)
                    if (inlineVal != null) {
                        capturedAtoms += inlineVal
                        val idx = extraParams.size
                        extraParams += Triple(cRef, "inl_$idx", inlineVal.type)
                        capParamMap[cRef] = idx to inlineVal.type
                        continue
                    }
                    val existingCap = captureParamRefToIndex[cRef]
                    if (existingCap != null) {
                        val pAtom = IrAtom.ParamRef(existingCap.first, "__cap_${existingCap.first}", existingCap.second)
                        capturedAtoms += pAtom
                        val idx = extraParams.size
                        extraParams += Triple(cRef, "c${existingCap.first}", existingCap.second)
                        capParamMap[cRef] = idx to existingCap.second
                        continue
                    }
                    val local = resolveLocalByRef(cRef)
                    if (local != null) {
                        capturedLocalIds += local.id
                        if (local.isMutable) {
                            markLocalCapturedCell(local.id)
                            val cellAtom = evalTemp(IrExpr.AddrOfLocal(local.id, local.type, call.span))
                            capturedAtoms += cellAtom
                            val idx = extraParams.size
                            extraParams += Triple(cRef, local.name, cellAtom.type)
                            capParamMap[cRef] = idx to cellAtom.type
                        } else {
                            val atom = IrAtom.LocalRef(local.id, local.name, local.type)
                            capturedAtoms += atom
                            val idx = extraParams.size
                            extraParams += Triple(cRef, local.name, local.type)
                            capParamMap[cRef] = idx to local.type
                        }
                    } else {
                        val param = paramsByRef[cRef]
                        if (param != null) {
                            capturedLocalIds += -(param.index + 1) // negative sentinel marking captured frame param
                            val atom = IrAtom.ParamRef(param.index, param.name, param.type)
                            capturedAtoms += atom
                            val idx = extraParams.size
                            extraParams += Triple(cRef, param.name, param.type)
                            capParamMap[cRef] = idx to param.type
                        }
                    }
                }

                val tag = nextCallbackTag++
                val handlerId = "__cb_default_$tag"
                val handlerParams = extraParams.mapIndexed { idx, (_, nm, t) ->
                    IrParam(idx, "__cap_$nm", "__cap_$idx", t, lam.span)
                }
                val handlerBuilder = FunctionLowerer(
                    fnId = handlerId,
                    kotlinName = "cb_handler_$tag",
                    moduleId = moduleId,
                    packageName = packageName,
                    params = handlerParams,
                    returnType = IrType.UNIT,
                    isEntry = false,
                    isSyntheticInitializer = false,
                    fnSpan = lam.span,
                    captureParamRefToIndex = capParamMap,
                )
                handlerBuilder.lowerFunctionBody(lam.body, isExpressionBody = false)
                loweredFunctions += handlerBuilder.build()

                val slotId = "default"
                callbackSlotSpanBySlot.putIfAbsent(slotId, call.span)
                callbackHandlersBySlot.getOrPut(slotId) { mutableListOf() }.add(
                    IrCallbackHandlerEntry(
                        tag = tag,
                        handlerFunctionId = handlerId,
                        capturedParamTypes = handlerParams.map { it.type },
                        span = call.span,
                    )
                )
                emitStmt(
                    IrStmt.RegisterCallback(
                        slotId = slotId,
                        handlerTag = tag,
                        handlerFunctionId = handlerId,
                        capturedAtoms = capturedAtoms,
                        capturedLocalIds = capturedLocalIds,
                        span = call.span,
                    )
                )
                return IrAtom.ConstUnit
            }

            // =====================================================================
            // Phase 7: Collection & Sequence Pipeline Lowering (FUSED + REFERENCE_UNFUSED)
            // =====================================================================
            private fun tryLowerSequenceExpr(expr: CheckedExprV1): SeqPipelinePlan? {
                if (expr is CheckedVarRefV1) {
                    localSeqPlans[expr.transformedRefName]?.let { return it }
                    errors += IrAllowlistError(
                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                        span = expr.span,
                        reason = "Sequence variable '${expr.name}' has no proven local bounded backing source",
                    )
                    return null
                }
                if (expr !is CheckedCallV1) {
                    errors += IrAllowlistError("KOTL-IR-UNREGISTERED-OP", expr.span, "Unsupported Sequence expression")
                    return null
                }
                val recv = expr.receiver
                if (recv == null) {
                    val regEntry = registry.resolveOrNull(expr.targetId, null, expr.functionName, expr.arguments.map { it.value.type.descriptiveName() })
                    reportUnregisteredOrRejectedOp(expr.functionName, null, regEntry, expr.span)
                    return null
                }

                val recvType = substituteType(recv.type, typeSubst)
                // Sequence source: `samples.asSequence()`
                if (recvType.name == "IntArray" && !recvType.isNullable && expr.functionName == "asSequence" && expr.arguments.isEmpty()) {
                    val entry = registry.resolveOrNull(expr.targetId, "IntArray", "asSequence", emptyList())
                    if (entry == null || entry.loweringKind != OperationLoweringKind.FUSED_SEQUENCE_SOURCE) {
                        reportUnregisteredOrRejectedOp("asSequence", "IntArray", entry, expr.span)
                        return null
                    }
                    val arrAtom = lowerExpr(recv) ?: return null
                    return SeqPipelinePlan(
                        sourceArrayAtom = arrAtom,
                        sourceFixedBound = fixedArrayLengthOf(arrAtom),
                        elemType = IrType.I32,
                        stages = emptyList(),
                        singleUse = entry.singleUseOnly,
                        span = expr.span,
                    )
                }

                // Chained intermediate sequence stage on `Sequence<T>`
                if (recvType.name == "Sequence" && !recvType.isNullable) {
                    val upstream = tryLowerSequenceExpr(recv) ?: return null
                    val argTypeNames = expr.arguments.map { it.value.type.descriptiveName() }
                    val regEntry = registry.resolveOrNull(expr.targetId, "Sequence", expr.functionName, argTypeNames)
                    if (regEntry == null || regEntry.loweringKind != OperationLoweringKind.FUSED_SEQUENCE_STAGE) {
                        reportUnregisteredOrRejectedOp(expr.functionName, "Sequence", regEntry, expr.span)
                        return null
                    }
                    return when (expr.functionName) {
                        "filter", "filterNot" -> {
                            val lam = extractLambdaArg(expr, 0) ?: return null
                            upstream.copy(
                                stages = upstream.stages + SeqStage.Filter(lam, negate = expr.functionName == "filterNot", span = expr.span),
                            )
                        }
                        "map" -> {
                            val lam = extractLambdaArg(expr, 0) ?: return null
                            val outElemChecked = expr.type.arguments.firstOrNull() ?: lam.body.returnType
                            val outElemIr = lowerType(outElemChecked, expr.span, allowUnit = false, allowArray = false, typeSubst = typeSubst) ?: return null
                            upstream.copy(
                                elemType = outElemIr,
                                stages = upstream.stages + SeqStage.MapStage(lam, outElemIr, expr.span),
                            )
                        }
                        "take" -> {
                            val nExpr = expr.arguments.firstOrNull()?.value ?: return null
                            val nAtom = lowerExprWithCoercion(nExpr, IrType.I32) ?: return null
                            // Eagerly check `require(n >= 0)` matching Kotlin's `Sequence.take(n)`!
                            emitRequireNonNegative(nAtom, "Requested element count is less than zero in Sequence.take(n)", expr.span)
                            val constK = evalConstIntWithLocals(nExpr)
                            upstream.copy(
                                stages = upstream.stages + SeqStage.Take(nAtom, constK, expr.span),
                            )
                        }
                        "drop" -> {
                            val nExpr = expr.arguments.firstOrNull()?.value ?: return null
                            val nAtom = lowerExprWithCoercion(nExpr, IrType.I32) ?: return null
                            emitRequireNonNegative(nAtom, "Requested element count is less than zero in Sequence.drop(n)", expr.span)
                            upstream.copy(
                                stages = upstream.stages + SeqStage.Drop(nAtom, expr.span),
                            )
                        }
                        else -> {
                            reportUnregisteredOrRejectedOp(expr.functionName, "Sequence", regEntry, expr.span)
                            null
                        }
                    }
                }

                val regEntry = registry.resolveOrNull(expr.targetId, recvType.name, expr.functionName, expr.arguments.map { it.value.type.descriptiveName() })
                reportUnregisteredOrRejectedOp(expr.functionName, recvType.name, regEntry, expr.span)
                return null
            }

            private fun emitRequireNonNegative(nAtom: IrAtom, detail: String, span: SourceSpan) {
                val isNeg = evalTemp(IrExpr.Binary(IrBinaryOp.LT, nAtom, IrAtom.ConstI32(0), IrType.BOOL, span))
                val faultBlk = allocBlockId()
                val okBlk = allocBlockId()
                terminate(IrTerminator.Branch(isNeg, faultBlk, okBlk, span))
                startBlock(faultBlk, "neg_arg_fault")
                terminate(IrTerminator.Fault(IrFaultKind.ILLEGAL_ARGUMENT, detail, span))
                startBlock(okBlk, "neg_arg_ok")
            }

            private fun extractLambdaArg(call: CheckedCallV1, index: Int): CheckedLambdaV1? {
                val arg = call.arguments.getOrNull(index)?.value
                val lam = when (arg) {
                    is CheckedLambdaV1 -> arg
                    is CheckedVarRefV1 -> localLambdaVals[arg.transformedRefName]
                    else -> null
                }
                if (lam == null) {
                    errors += IrAllowlistError("KOTL-IR-LAMBDA-REQUIRED", call.span, "'${call.functionName}' requires a statically known lambda literal")
                }
                return lam
            }

            private fun lowerSequenceTerminalCall(call: CheckedCallV1, recv: CheckedExprV1): IrAtom? {
                val plan = tryLowerSequenceExpr(recv) ?: return null
                val argTypeNames = call.arguments.map { it.value.type.descriptiveName() }
                val regEntry = registry.resolveOrNull(call.targetId, "Sequence", call.functionName, argTypeNames)
                if (regEntry == null || regEntry.loweringKind != OperationLoweringKind.FUSED_SEQUENCE_TERMINAL) {
                    reportUnregisteredOrRejectedOp(call.functionName, "Sequence", regEntry, call.span)
                    return null
                }
                val termPred: CheckedLambdaV1? = if (call.arguments.size == 1 && call.functionName in setOf("count", "first", "firstOrNull", "any", "all", "none", "forEach")) {
                    extractLambdaArg(call, 0) ?: return null
                } else null

                return when (config.sequenceLoweringMode) {
                    SequenceLoweringMode.FUSED -> lowerSequencePipelineFused(plan, call.functionName, termPred, call.span)
                    SequenceLoweringMode.REFERENCE_UNFUSED -> lowerSequencePipelineReferenceUnfused(plan, call.functionName, termPred, call.span)
                }
            }

            /**
             * **FUSED MODE (Default)**: Compiles an arbitrary chain of `asSequence().filter/map/take/drop...terminal`
             * into ONE zero-heap flat loop with immediate `take(n)` short-circuiting at loop top (zero malloc,
             * zero closure struct allocation, zero iterator struct machinery!).
             */
            private fun lowerSequencePipelineFused(
                plan: SeqPipelinePlan,
                terminalName: String,
                terminalLambda: CheckedLambdaV1?,
                span: SourceSpan,
            ): IrAtom? {
                val elemType = plan.elemType

                // Prepare terminal accumulator / output slot BEFORE entering the fused loop
                val accLocal: IrLocal?
                val foundLocal: IrLocal?
                val outArrAtom: IrAtom?
                val outArrMaxBound: Int?
                val outRetType: IrType

                when (terminalName) {
                    "count" -> {
                        accLocal = declareLocal("__seq_cnt_${locals.size}", "__seq_cnt_${locals.size}", IrType.I32, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstI32(0), span))
                        foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = IrType.I32
                    }
                    "sum" -> {
                        val zeroAtom: IrAtom = when (elemType) {
                            IrType.I32 -> IrAtom.ConstI32(0)
                            IrType.I64 -> IrAtom.ConstI64(0L)
                            IrType.U32 -> IrAtom.ConstU32(0u)
                            IrType.U64 -> IrAtom.ConstU64(0uL)
                            else -> {
                                errors += IrAllowlistError("KOTL-IR-SUM-TYPE", span, "Sequence.sum() requires integer element type, got ${elemType.displayName}")
                                return null
                            }
                        }
                        accLocal = declareLocal("__seq_sum_${locals.size}", "__seq_sum_${locals.size}", elemType, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, zeroAtom, span))
                        foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = elemType
                    }
                    "first", "firstOrNull" -> {
                        // H5: Store match in Nullable(elemType) initialized to ConstNull(elemType) so StructVal/StructRef work cleanly without a separate foundLocal!
                        val optType = IrType.Nullable(elemType)
                        foundLocal = null
                        accLocal = declareLocal("__seq_first_${locals.size}", "__seq_first_${locals.size}", optType, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstNull(elemType), span))
                        outArrAtom = null; outArrMaxBound = null
                        outRetType = if (terminalName == "first") elemType else optType
                    }
                    "any", "all", "none" -> {
                        val initBool = (terminalName == "all" || terminalName == "none")
                        accLocal = declareLocal("__seq_bool_${locals.size}", "__seq_bool_${locals.size}", IrType.BOOL, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstBool(initBool), span))
                        foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = IrType.BOOL
                    }
                    "forEach" -> {
                        accLocal = null; foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = IrType.UNIT
                    }
                    "toIntArray" -> {
                        val bound = plan.provenUpperBound()
                        if (bound == null) {
                            errors += IrAllowlistError(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = span,
                                reason = "Sequence.toIntArray() requires a statically proven upper bound (source IntArray(constN) or .take(constK))",
                            )
                            return null
                        }
                        if (bound > config.maxStaticArrayLength) {
                            errors += IrAllowlistError(
                                code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                                span = span,
                                reason = "Sequence.toIntArray() upper bound $bound exceeds maxStaticArrayLength ${config.maxStaticArrayLength}",
                            )
                            return null
                        }
                        val slotId = arraySlots.size
                        arraySlots += IrArraySlot(slotId, bound, span)
                        val arrT = IrType.IntArray(fixedLength = bound)
                        val tmpId = newTemp(arrT)
                        emitStmt(IrStmt.AllocIntArray(slotId, bound, tmpId, span))
                        outArrAtom = IrAtom.TempRef(tmpId, arrT)
                        outArrMaxBound = bound
                        accLocal = declareLocal("__seq_outlen_${locals.size}", "__seq_outlen_${locals.size}", IrType.I32, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstI32(0), span))
                        foundLocal = null
                        outRetType = IrType.IntArray(fixedLength = bound)
                    }
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-UNREGISTERED-OP", span, "Unsupported sequence terminal '$terminalName'")
                        return null
                    }
                }

                // Fuse trailing `take(K).count()` (no predicate) into 1 counter with pre-loop `K > 0` check + post-increment exit!
                val fusedTrailingTakeIdx: Int = if (terminalName == "count" && terminalLambda == null && plan.stages.isNotEmpty() && plan.stages.last() is SeqStage.Take) {
                    plan.stages.lastIndex
                } else {
                    -1
                }
                val fusedTrailingTakeLimit: IrAtom? = if (fusedTrailingTakeIdx >= 0) {
                    (plan.stages[fusedTrailingTakeIdx] as SeqStage.Take).limitAtom
                } else {
                    null
                }

                // Allocate take/drop counters for stages (skipping the fused trailing take!)
                val takeCounters = HashMap<Int, IrLocal>()
                val dropCounters = HashMap<Int, IrLocal>()
                for ((sIdx, st) in plan.stages.withIndex()) {
                    when (st) {
                        is SeqStage.Take -> if (sIdx != fusedTrailingTakeIdx) {
                            val c = declareLocal("__seq_tk_${locals.size}", "__seq_tk_${locals.size}", IrType.I32, true, st.span)
                            emitStmt(IrStmt.StoreLocal(c.id, IrAtom.ConstI32(0), st.span))
                            takeCounters[sIdx] = c
                        }
                        is SeqStage.Drop -> {
                            val c = declareLocal("__seq_dr_${locals.size}", "__seq_dr_${locals.size}", IrType.I32, true, st.span)
                            emitStmt(IrStmt.StoreLocal(c.id, IrAtom.ConstI32(0), st.span))
                            dropCounters[sIdx] = c
                        }
                        else -> Unit
                    }
                }

                val lenAtom = evalTemp(IrExpr.ArrayLen(plan.sourceArrayAtom, span))
                val idxLocal = declareLocal("__seq_i_${locals.size}", "__seq_i_${locals.size}", IrType.I32, true, span)
                emitStmt(IrStmt.StoreLocal(idxLocal.id, IrAtom.ConstI32(0), span))

                val hdrBlk = allocBlockId()
                val stepBlk = allocBlockId()
                val exitBlk = allocBlockId()
                if (fusedTrailingTakeLimit != null) {
                    val needAny = evalTemp(IrExpr.Binary(IrBinaryOp.GT, fusedTrailingTakeLimit, IrAtom.ConstI32(0), IrType.BOOL, span))
                    terminate(IrTerminator.Branch(needAny, hdrBlk, exitBlk, span))
                } else {
                    terminate(IrTerminator.Goto(hdrBlk, span))
                }

                // Loop header: check remaining non-fused take(limit) bounds BEFORE pulling next element
                startBlock(hdrBlk, "seq_fused_hdr")
                for ((sIdx, st) in plan.stages.withIndex()) {
                    if (st is SeqStage.Take && sIdx != fusedTrailingTakeIdx) {
                        val tkLocal = takeCounters.getValue(sIdx)
                        val tkVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(tkLocal.id, tkLocal.name, IrType.I32), st.span))
                        val stillNeed = evalTemp(IrExpr.Binary(IrBinaryOp.LT, tkVal, st.limitAtom, IrType.BOOL, st.span))
                        val nextCheck = allocBlockId()
                        terminate(IrTerminator.Branch(stillNeed, nextCheck, exitBlk, st.span))
                        startBlock(nextCheck, "seq_tk_chk_$sIdx")
                    }
                }
                val idxVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), span))
                val hasMore = evalTemp(IrExpr.Binary(IrBinaryOp.LT, idxVal, lenAtom, IrType.BOOL, span))
                val bodyBlk = allocBlockId()
                terminate(IrTerminator.Branch(hasMore, bodyBlk, exitBlk, span))

                // Body: read source element, run stages sequentially, apply terminal!
                startBlock(bodyBlk, "seq_fused_body")
                val bodyIdxAtom = IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32)
                var curElem: IrAtom = evalTemp(IrExpr.ArrayGet(plan.sourceArrayAtom, bodyIdxAtom, span))
                for ((sIdx, st) in plan.stages.withIndex()) {
                    if (!blockOpen) break
                    when (st) {
                        is SeqStage.Filter -> {
                            val passRaw = inlineLambdaBody(st.lambda, listOf(curElem), IrType.BOOL, st.span, callSiteLabel = if (st.negate) "filterNot" else "filter") ?: return null
                            val pass = if (st.negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, passRaw, IrType.BOOL, st.span)) else passRaw
                            val contBlk = allocBlockId()
                            terminate(IrTerminator.Branch(pass, contBlk, stepBlk, st.span))
                            startBlock(contBlk, "seq_flt_pass_$sIdx")
                        }
                        is SeqStage.MapStage -> {
                            curElem = inlineLambdaBody(st.lambda, listOf(curElem), st.outElemType, st.span, callSiteLabel = "map") ?: return null
                        }
                        is SeqStage.Take -> if (sIdx != fusedTrailingTakeIdx) {
                            val tkLocal = takeCounters.getValue(sIdx)
                            val curTk = evalTemp(IrExpr.Atom(IrAtom.LocalRef(tkLocal.id, tkLocal.name, IrType.I32), st.span))
                            val nextTk = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, curTk, IrAtom.ConstI32(1), IrType.I32, st.span))
                            emitStmt(IrStmt.StoreLocal(tkLocal.id, nextTk, st.span))
                        }
                        is SeqStage.Drop -> {
                            val drLocal = dropCounters.getValue(sIdx)
                            val curDr = evalTemp(IrExpr.Atom(IrAtom.LocalRef(drLocal.id, drLocal.name, IrType.I32), st.span))
                            val shouldDrop = evalTemp(IrExpr.Binary(IrBinaryOp.LT, curDr, st.countAtom, IrType.BOOL, st.span))
                            val doDropBlk = allocBlockId()
                            val passBlk = allocBlockId()
                            terminate(IrTerminator.Branch(shouldDrop, doDropBlk, passBlk, st.span))
                            startBlock(doDropBlk, "seq_drop_inc_$sIdx")
                            val nextDr = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, curDr, IrAtom.ConstI32(1), IrType.I32, st.span))
                            emitStmt(IrStmt.StoreLocal(drLocal.id, nextDr, st.span))
                            terminate(IrTerminator.Goto(stepBlk, st.span))
                            startBlock(passBlk, "seq_drop_pass_$sIdx")
                        }
                    }
                }

                // Terminal action on yielded element `curElem`
                emitSequenceTerminalStep(
                    terminalName = terminalName,
                    terminalLambda = terminalLambda,
                    curElem = curElem,
                    accLocal = accLocal,
                    foundLocal = foundLocal,
                    outArrAtom = outArrAtom,
                    stepBlk = stepBlk,
                    exitBlk = exitBlk,
                    span = span,
                    fusedTakeLimit = fusedTrailingTakeLimit,
                )

                // Step block: idx++ -> goto hdrBlk
                startBlock(stepBlk, "seq_fused_step")
                val nextI = evalTemp(
                    IrExpr.Binary(
                        IrBinaryOp.ADD,
                        IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32),
                        IrAtom.ConstI32(1),
                        IrType.I32,
                        span,
                    )
                )
                emitStmt(IrStmt.StoreLocal(idxLocal.id, nextI, span))
                terminate(IrTerminator.Goto(hdrBlk, span))

                // Exit block: finalize terminal result
                startBlock(exitBlk, "seq_fused_exit")
                return finalizeSequenceTerminalResult(terminalName, elemType, outRetType, accLocal, foundLocal, outArrAtom, outArrMaxBound, span)
            }

            /**
             * **REFERENCE_UNFUSED MODE (Test-only)**: Explicit zero-heap per-stage pull state variables
             * (`st_k_has`, `st_k_val`, per-stage pull blocks) matching Kotlin's lazy pull iterator protocol
             * step-for-step so tests can differentially verify `FUSED` == `REFERENCE_UNFUSED` == `:interpreter`!
             */
            private fun lowerSequencePipelineReferenceUnfused(
                plan: SeqPipelinePlan,
                terminalName: String,
                terminalLambda: CheckedLambdaV1?,
                span: SourceSpan,
            ): IrAtom? {
                val elemType = plan.elemType
                val accLocal: IrLocal?
                val foundLocal: IrLocal?
                val outArrAtom: IrAtom?
                val outArrMaxBound: Int?
                val outRetType: IrType

                when (terminalName) {
                    "count" -> {
                        accLocal = declareLocal("__refseq_cnt_${locals.size}", "__refseq_cnt_${locals.size}", IrType.I32, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstI32(0), span))
                        foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = IrType.I32
                    }
                    "sum" -> {
                        val zeroAtom: IrAtom = when (elemType) {
                            IrType.I32 -> IrAtom.ConstI32(0)
                            IrType.I64 -> IrAtom.ConstI64(0L)
                            IrType.U32 -> IrAtom.ConstU32(0u)
                            IrType.U64 -> IrAtom.ConstU64(0uL)
                            else -> {
                                errors += IrAllowlistError("KOTL-IR-SUM-TYPE", span, "Sequence.sum() requires integer element type, got ${elemType.displayName}")
                                return null
                            }
                        }
                        accLocal = declareLocal("__refseq_sum_${locals.size}", "__refseq_sum_${locals.size}", elemType, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, zeroAtom, span))
                        foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = elemType
                    }
                    "first", "firstOrNull" -> {
                        val optType = IrType.Nullable(elemType)
                        foundLocal = null
                        accLocal = declareLocal("__refseq_first_${locals.size}", "__refseq_first_${locals.size}", optType, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstNull(elemType), span))
                        outArrAtom = null; outArrMaxBound = null
                        outRetType = if (terminalName == "first") elemType else optType
                    }
                    "any", "all", "none" -> {
                        val initBool = (terminalName == "all" || terminalName == "none")
                        accLocal = declareLocal("__refseq_bool_${locals.size}", "__refseq_bool_${locals.size}", IrType.BOOL, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstBool(initBool), span))
                        foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = IrType.BOOL
                    }
                    "forEach" -> {
                        accLocal = null; foundLocal = null; outArrAtom = null; outArrMaxBound = null; outRetType = IrType.UNIT
                    }
                    "toIntArray" -> {
                        val bound = plan.provenUpperBound()
                        if (bound == null) {
                            errors += IrAllowlistError(StorageDiagnosticCodes.UNBOUNDED_ALLOCATION, span, "Sequence.toIntArray() requires proven static upper bound")
                            return null
                        }
                        // L3: Enforce maxStaticArrayLength (KOTL-XMM-012) matching FUSED!
                        if (bound > config.maxStaticArrayLength) {
                            errors += IrAllowlistError(
                                code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                                span = span,
                                reason = "Sequence.toIntArray() upper bound $bound exceeds maxStaticArrayLength ${config.maxStaticArrayLength}",
                            )
                            return null
                        }
                        val slotId = arraySlots.size
                        arraySlots += IrArraySlot(slotId, bound, span)
                        val arrT = IrType.IntArray(fixedLength = bound)
                        val tmpId = newTemp(arrT)
                        emitStmt(IrStmt.AllocIntArray(slotId, bound, tmpId, span))
                        outArrAtom = IrAtom.TempRef(tmpId, arrT)
                        outArrMaxBound = bound
                        accLocal = declareLocal("__refseq_outlen_${locals.size}", "__refseq_outlen_${locals.size}", IrType.I32, true, span)
                        emitStmt(IrStmt.StoreLocal(accLocal.id, IrAtom.ConstI32(0), span))
                        foundLocal = null
                        outRetType = IrType.IntArray(fixedLength = bound)
                    }
                    else -> {
                        errors += IrAllowlistError("KOTL-IR-UNREGISTERED-OP", span, "Unsupported sequence terminal '$terminalName'")
                        return null
                    }
                }

                // Allocate explicit per-stage handoff buffers (H5: Nullable(stageElemType) initialized to ConstNull -> works for StructVal/StructRef!)
                val lenAtom = evalTemp(IrExpr.ArrayLen(plan.sourceArrayAtom, span))
                val srcIdxLocal = declareLocal("__refseq_src_idx_${locals.size}", "__refseq_src_idx_${locals.size}", IrType.I32, true, span)
                emitStmt(IrStmt.StoreLocal(srcIdxLocal.id, IrAtom.ConstI32(0), span))

                val stageHasLocals = mutableListOf<IrLocal>()
                val stageValLocals = mutableListOf<IrLocal>()
                val stageElemTypes = mutableListOf<IrType>()
                val stageCounters = HashMap<Int, IrLocal>()
                var stageElemType: IrType = IrType.I32

                // Stage 0 = source handoff slot
                run {
                    val h = declareLocal("__refseq_st0_has_${locals.size}", "__refseq_st0_has_${locals.size}", IrType.BOOL, true, span)
                    val v = declareLocal("__refseq_st0_val_${locals.size}", "__refseq_st0_val_${locals.size}", IrType.Nullable(IrType.I32), true, span)
                    emitStmt(IrStmt.StoreLocal(h.id, IrAtom.ConstBool(false), span))
                    emitStmt(IrStmt.StoreLocal(v.id, IrAtom.ConstNull(IrType.I32), span))
                    stageHasLocals += h
                    stageValLocals += v
                    stageElemTypes += IrType.I32
                }
                for ((sIdx, st) in plan.stages.withIndex()) {
                    if (st is SeqStage.MapStage) stageElemType = st.outElemType
                    val h = declareLocal("__refseq_st${sIdx + 1}_has_${locals.size}", "__refseq_st${sIdx + 1}_has_${locals.size}", IrType.BOOL, true, st.span)
                    val v = declareLocal("__refseq_st${sIdx + 1}_val_${locals.size}", "__refseq_st${sIdx + 1}_val_${locals.size}", IrType.Nullable(stageElemType), true, st.span)
                    emitStmt(IrStmt.StoreLocal(h.id, IrAtom.ConstBool(false), st.span))
                    emitStmt(IrStmt.StoreLocal(v.id, IrAtom.ConstNull(stageElemType), st.span))
                    stageHasLocals += h
                    stageValLocals += v
                    stageElemTypes += stageElemType
                    if (st is SeqStage.Take || st is SeqStage.Drop) {
                        val c = declareLocal("__refseq_st${sIdx + 1}_cnt_${locals.size}", "__refseq_st${sIdx + 1}_cnt_${locals.size}", IrType.I32, true, st.span)
                        emitStmt(IrStmt.StoreLocal(c.id, IrAtom.ConstI32(0), st.span))
                        stageCounters[sIdx] = c
                    }
                }

                // Pull-loop: each iteration advances the stage chain one step explicitly via stage handoff slots
                val pullTopBlk = allocBlockId()
                val exitBlk = allocBlockId()
                terminate(IrTerminator.Goto(pullTopBlk, span))

                startBlock(pullTopBlk, "refseq_pull_top")
                // Stage-level exhaustion checks for all Take stages before pulling source
                for ((sIdx, st) in plan.stages.withIndex()) {
                    if (st is SeqStage.Take) {
                        val cLoc = stageCounters.getValue(sIdx)
                        val cVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(cLoc.id, cLoc.name, IrType.I32), st.span))
                        val ok = evalTemp(IrExpr.Binary(IrBinaryOp.LT, cVal, st.limitAtom, IrType.BOOL, st.span))
                        val nextB = allocBlockId()
                        terminate(IrTerminator.Branch(ok, nextB, exitBlk, st.span))
                        startBlock(nextB, "refseq_tk_ok_$sIdx")
                    }
                }
                // Stage 0 pull: fetch 1 element from IntArray into stage 0 handoff slot
                val curIdx = evalTemp(IrExpr.Atom(IrAtom.LocalRef(srcIdxLocal.id, srcIdxLocal.name, IrType.I32), span))
                val srcHas = evalTemp(IrExpr.Binary(IrBinaryOp.LT, curIdx, lenAtom, IrType.BOOL, span))
                val srcReadBlk = allocBlockId()
                terminate(IrTerminator.Branch(srcHas, srcReadBlk, exitBlk, span))

                startBlock(srcReadBlk, "refseq_st0_pull")
                val rawElem = evalTemp(IrExpr.ArrayGet(plan.sourceArrayAtom, curIdx, span))
                val nextIdx = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, curIdx, IrAtom.ConstI32(1), IrType.I32, span))
                emitStmt(IrStmt.StoreLocal(srcIdxLocal.id, nextIdx, span))
                emitStmt(IrStmt.StoreLocal(stageHasLocals[0].id, IrAtom.ConstBool(true), span))
                val wrappedRaw = evalTemp(IrExpr.WrapNullable(rawElem, IrType.I32, span))
                emitStmt(IrStmt.StoreLocal(stageValLocals[0].id, wrappedRaw, span))

                // Propagate explicitly through stage handoff slots 0 -> 1 -> ... -> K
                for ((sIdx, st) in plan.stages.withIndex()) {
                    val inValLocal = stageValLocals[sIdx]
                    val outHasLocal = stageHasLocals[sIdx + 1]
                    val outValLocal = stageValLocals[sIdx + 1]
                    val outElemT = stageElemTypes[sIdx + 1]
                    val inOpt = evalTemp(IrExpr.Atom(IrAtom.LocalRef(inValLocal.id, inValLocal.name, inValLocal.type), st.span))
                    val inItem = evalTemp(IrExpr.UnwrapNullable(inOpt, checked = false, st.span))
                    emitStmt(IrStmt.StoreLocal(stageHasLocals[sIdx].id, IrAtom.ConstBool(false), st.span))

                    when (st) {
                        is SeqStage.Filter -> {
                            val predRaw = inlineLambdaBody(st.lambda, listOf(inItem), IrType.BOOL, st.span, callSiteLabel = if (st.negate) "filterNot" else "filter") ?: return null
                            val pred = if (st.negate) evalTemp(IrExpr.Unary(IrUnaryOp.NOT, predRaw, IrType.BOOL, st.span)) else predRaw
                            val keepBlk = allocBlockId()
                            terminate(IrTerminator.Branch(pred, keepBlk, pullTopBlk, st.span))
                            startBlock(keepBlk, "refseq_st${sIdx + 1}_keep")
                            emitStmt(IrStmt.StoreLocal(outHasLocal.id, IrAtom.ConstBool(true), st.span))
                            val wrappedKeep = evalTemp(IrExpr.WrapNullable(inItem, outElemT, st.span))
                            emitStmt(IrStmt.StoreLocal(outValLocal.id, wrappedKeep, st.span))
                        }
                        is SeqStage.MapStage -> {
                            val mapped = inlineLambdaBody(st.lambda, listOf(inItem), st.outElemType, st.span, callSiteLabel = "map") ?: return null
                            emitStmt(IrStmt.StoreLocal(outHasLocal.id, IrAtom.ConstBool(true), st.span))
                            val wrappedMapped = evalTemp(IrExpr.WrapNullable(mapped, outElemT, st.span))
                            emitStmt(IrStmt.StoreLocal(outValLocal.id, wrappedMapped, st.span))
                        }
                        is SeqStage.Take -> {
                            val cLoc = stageCounters.getValue(sIdx)
                            val cVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(cLoc.id, cLoc.name, IrType.I32), st.span))
                            val nextC = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, cVal, IrAtom.ConstI32(1), IrType.I32, st.span))
                            emitStmt(IrStmt.StoreLocal(cLoc.id, nextC, st.span))
                            emitStmt(IrStmt.StoreLocal(outHasLocal.id, IrAtom.ConstBool(true), st.span))
                            val wrappedTake = evalTemp(IrExpr.WrapNullable(inItem, outElemT, st.span))
                            emitStmt(IrStmt.StoreLocal(outValLocal.id, wrappedTake, st.span))
                        }
                        is SeqStage.Drop -> {
                            val cLoc = stageCounters.getValue(sIdx)
                            val cVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(cLoc.id, cLoc.name, IrType.I32), st.span))
                            val shouldDrop = evalTemp(IrExpr.Binary(IrBinaryOp.LT, cVal, st.countAtom, IrType.BOOL, st.span))
                            val dropBlk = allocBlockId()
                            val emitBlk = allocBlockId()
                            terminate(IrTerminator.Branch(shouldDrop, dropBlk, emitBlk, st.span))
                            startBlock(dropBlk, "refseq_st${sIdx + 1}_drop")
                            val nextC = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, cVal, IrAtom.ConstI32(1), IrType.I32, st.span))
                            emitStmt(IrStmt.StoreLocal(cLoc.id, nextC, st.span))
                            terminate(IrTerminator.Goto(pullTopBlk, st.span))
                            startBlock(emitBlk, "refseq_st${sIdx + 1}_emit")
                            emitStmt(IrStmt.StoreLocal(outHasLocal.id, IrAtom.ConstBool(true), st.span))
                            val wrappedEmit = evalTemp(IrExpr.WrapNullable(inItem, outElemT, st.span))
                            emitStmt(IrStmt.StoreLocal(outValLocal.id, wrappedEmit, st.span))
                        }
                    }
                }

                // Terminal consumes the final stage's handoff slot
                val finalValLocal = stageValLocals.last()
                val finalHasLocal = stageHasLocals.last()
                val yieldedOpt = evalTemp(IrExpr.Atom(IrAtom.LocalRef(finalValLocal.id, finalValLocal.name, finalValLocal.type), span))
                val yielded = evalTemp(IrExpr.UnwrapNullable(yieldedOpt, checked = false, span))
                emitStmt(IrStmt.StoreLocal(finalHasLocal.id, IrAtom.ConstBool(false), span))

                emitSequenceTerminalStep(
                    terminalName = terminalName,
                    terminalLambda = terminalLambda,
                    curElem = yielded,
                    accLocal = accLocal,
                    foundLocal = foundLocal,
                    outArrAtom = outArrAtom,
                    stepBlk = pullTopBlk,
                    exitBlk = exitBlk,
                    span = span,
                )

                startBlock(exitBlk, "refseq_exit")
                return finalizeSequenceTerminalResult(terminalName, elemType, outRetType, accLocal, foundLocal, outArrAtom, outArrMaxBound, span)
            }

            private fun emitSequenceTerminalStep(
                terminalName: String,
                terminalLambda: CheckedLambdaV1?,
                curElem: IrAtom,
                accLocal: IrLocal?,
                foundLocal: IrLocal?,
                outArrAtom: IrAtom?,
                stepBlk: Int,
                exitBlk: Int,
                span: SourceSpan,
                fusedTakeLimit: IrAtom? = null,
            ) {
                when (terminalName) {
                    "count" -> {
                        if (terminalLambda != null) {
                            val match = inlineLambdaBody(terminalLambda, listOf(curElem), IrType.BOOL, span, callSiteLabel = "count") ?: return
                            val incBlk = allocBlockId()
                            terminate(IrTerminator.Branch(match, incBlk, stepBlk, span))
                            startBlock(incBlk, "seq_cnt_inc")
                        }
                        val cur = evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, IrType.I32), span))
                        val next = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, cur, IrAtom.ConstI32(1), IrType.I32, span))
                        emitStmt(IrStmt.StoreLocal(accLocal.id, next, span))
                        if (blockOpen) {
                            if (fusedTakeLimit != null) {
                                val reached = evalTemp(IrExpr.Binary(IrBinaryOp.GE, next, fusedTakeLimit, IrType.BOOL, span))
                                terminate(IrTerminator.Branch(reached, exitBlk, stepBlk, span))
                            } else {
                                terminate(IrTerminator.Goto(stepBlk, span))
                            }
                        }
                    }
                    "sum" -> {
                        val cur = evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, accLocal.type), span))
                        val next = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, cur, curElem, accLocal.type, span))
                        emitStmt(IrStmt.StoreLocal(accLocal.id, next, span))
                        if (blockOpen) terminate(IrTerminator.Goto(stepBlk, span))
                    }
                    "first", "firstOrNull" -> {
                        if (terminalLambda != null) {
                            val match = inlineLambdaBody(terminalLambda, listOf(curElem), IrType.BOOL, span, callSiteLabel = terminalName) ?: return
                            val hitBlk = allocBlockId()
                            terminate(IrTerminator.Branch(match, hitBlk, stepBlk, span))
                            startBlock(hitBlk, "seq_first_hit")
                        }
                        if (foundLocal != null) {
                            emitStmt(IrStmt.StoreLocal(foundLocal.id, IrAtom.ConstBool(true), span))
                        }
                        val optType = accLocal!!.type as IrType.Nullable
                        val wrapped = evalTemp(IrExpr.WrapNullable(curElem, optType.inner, span))
                        emitStmt(IrStmt.StoreLocal(accLocal.id, wrapped, span))
                        if (blockOpen) terminate(IrTerminator.Goto(exitBlk, span))
                    }
                    "any" -> {
                        if (terminalLambda != null) {
                            val match = inlineLambdaBody(terminalLambda, listOf(curElem), IrType.BOOL, span, callSiteLabel = "any") ?: return
                            val hitBlk = allocBlockId()
                            terminate(IrTerminator.Branch(match, hitBlk, stepBlk, span))
                            startBlock(hitBlk, "seq_any_hit")
                        }
                        emitStmt(IrStmt.StoreLocal(accLocal!!.id, IrAtom.ConstBool(true), span))
                        if (blockOpen) terminate(IrTerminator.Goto(exitBlk, span))
                    }
                    "all" -> {
                        val match = inlineLambdaBody(terminalLambda!!, listOf(curElem), IrType.BOOL, span, callSiteLabel = "all") ?: return
                        val failBlk = allocBlockId()
                        terminate(IrTerminator.Branch(match, stepBlk, failBlk, span))
                        startBlock(failBlk, "seq_all_fail")
                        emitStmt(IrStmt.StoreLocal(accLocal!!.id, IrAtom.ConstBool(false), span))
                        terminate(IrTerminator.Goto(exitBlk, span))
                    }
                    "none" -> {
                        val match = inlineLambdaBody(terminalLambda!!, listOf(curElem), IrType.BOOL, span, callSiteLabel = "none") ?: return
                        val failBlk = allocBlockId()
                        terminate(IrTerminator.Branch(match, failBlk, stepBlk, span))
                        startBlock(failBlk, "seq_none_fail")
                        emitStmt(IrStmt.StoreLocal(accLocal!!.id, IrAtom.ConstBool(false), span))
                        terminate(IrTerminator.Goto(exitBlk, span))
                    }
                    "forEach" -> {
                        inlineLambdaBody(terminalLambda!!, listOf(curElem), IrType.UNIT, span, callSiteLabel = "forEach")
                        if (blockOpen) terminate(IrTerminator.Goto(stepBlk, span))
                    }
                    "toIntArray" -> {
                        val curPos = evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, IrType.I32), span))
                        emitStmt(IrStmt.ArraySet(outArrAtom!!, curPos, curElem, span))
                        val nextPos = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, curPos, IrAtom.ConstI32(1), IrType.I32, span))
                        emitStmt(IrStmt.StoreLocal(accLocal.id, nextPos, span))
                        if (blockOpen) terminate(IrTerminator.Goto(stepBlk, span))
                    }
                }
            }

            private fun finalizeSequenceTerminalResult(
                terminalName: String,
                elemType: IrType,
                outRetType: IrType,
                accLocal: IrLocal?,
                foundLocal: IrLocal?,
                outArrAtom: IrAtom?,
                outArrMaxBound: Int?,
                span: SourceSpan,
            ): IrAtom = when (terminalName) {
                "count", "sum", "any", "all", "none" ->
                    evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, accLocal.type), span))
                "forEach" -> IrAtom.ConstUnit
                "first" -> {
                    val optVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, accLocal.type), span))
                    val missing = evalTemp(IrExpr.IsNull(optVal, span))
                    val okBlk = allocBlockId()
                    val faultBlk = allocBlockId()
                    terminate(IrTerminator.Branch(missing, faultBlk, okBlk, span))
                    startBlock(faultBlk, "seq_first_empty")
                    terminate(IrTerminator.Fault(IrFaultKind.NO_SUCH_ELEMENT, "Sequence contains no element matching predicate", span))
                    startBlock(okBlk, "seq_first_ok")
                    evalTemp(IrExpr.UnwrapNullable(optVal, checked = false, span))
                }
                "firstOrNull" -> {
                    // accLocal already has exact type IrType.Nullable(elemType), initialized to ConstNull(elemType)!
                    evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, outRetType), span))
                }
                "toIntArray" -> {
                    val actualLen = evalTemp(IrExpr.Atom(IrAtom.LocalRef(accLocal!!.id, accLocal.name, IrType.I32), span))
                    val view = evalTemp(IrExpr.SliceView(outArrAtom!!, actualLen, outArrMaxBound, span))
                    if (outArrMaxBound != null) fixedLenByTempId[view.tempId] = outArrMaxBound
                    view
                }
                else -> IrAtom.ConstUnit
            }

            private fun defaultAtomFor(type: IrType): IrAtom = when (type) {
                IrType.I32 -> IrAtom.ConstI32(0)
                IrType.I64 -> IrAtom.ConstI64(0L)
                IrType.U32 -> IrAtom.ConstU32(0u)
                IrType.U64 -> IrAtom.ConstU64(0uL)
                IrType.BOOL -> IrAtom.ConstBool(false)
                is IrType.Nullable -> IrAtom.ConstNull(type.inner)
                is IrType.StrView -> internStringLiteral("")
                else -> IrAtom.ConstUnit
            }

            // =====================================================================
            // Phase 7: Eager IntArray / Bounded List<Int> Operations
            // =====================================================================
            private fun lowerEagerIntArrayOp(
                call: CheckedCallV1,
                arrAtom: IrAtom,
                ownerName: String,
                regEntry: OperationRegistryEntry,
            ): IrAtom? {
                val span = call.span
                val fnName = call.functionName
                val lenAtom = evalTemp(IrExpr.ArrayLen(arrAtom, span))

                when (fnName) {
                    "count" -> {
                        if (call.arguments.isEmpty()) return lenAtom
                        val pred = extractLambdaArg(call, 0) ?: return null
                        return emitEagerLoopScan(arrAtom, lenAtom, "count", pred, span)
                    }
                    "sum" -> return emitEagerLoopScan(arrAtom, lenAtom, "sum", null, span)
                    "first" -> return emitEagerLoopScan(arrAtom, lenAtom, "first", null, span)
                    "firstOrNull" -> return emitEagerLoopScan(arrAtom, lenAtom, "firstOrNull", null, span)
                    "any" -> {
                        val pred = extractLambdaArg(call, 0) ?: return null
                        return emitEagerLoopScan(arrAtom, lenAtom, "any", pred, span)
                    }
                    "all" -> {
                        val pred = extractLambdaArg(call, 0) ?: return null
                        return emitEagerLoopScan(arrAtom, lenAtom, "all", pred, span)
                    }
                    "forEach" -> {
                        val action = extractLambdaArg(call, 0) ?: return null
                        return emitEagerLoopScan(arrAtom, lenAtom, "forEach", action, span)
                    }
                    "map", "filter" -> {
                        val lam = extractLambdaArg(call, 0) ?: return null
                        // H5: Validate eager IntArray.map lambda return type is Int (I32), fail closed otherwise!
                        if (fnName == "map") {
                            val mappedElemChecked = substituteType(
                                call.type.arguments.firstOrNull() ?: lam.body.returnType,
                                typeSubst,
                            )
                            if (mappedElemChecked.name != "Int" || mappedElemChecked.isNullable) {
                                errors += IrAllowlistError(
                                    code = "KOTL-IR-MAP-ELEM-TYPE",
                                    span = span,
                                    reason = "Eager $ownerName.map requires Int-returning transform in embedded slice, got '${mappedElemChecked.descriptiveName()}' (use .asSequence().map { ... } for non-Int elements)",
                                )
                                return null
                            }
                        }
                        val bound = fixedArrayLengthOf(arrAtom)
                        if (bound == null) {
                            errors += IrAllowlistError(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = span,
                                reason = "Eager $ownerName.$fnName requires a statically bounded source (IntArray(constN)) to allocate backing buffer without heap",
                            )
                            return null
                        }
                        if (bound > config.maxStaticArrayLength) {
                            errors += IrAllowlistError(
                                code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                                span = span,
                                reason = "Eager $ownerName.$fnName bound $bound exceeds maxStaticArrayLength ${config.maxStaticArrayLength}",
                            )
                            return null
                        }
                        val slotId = arraySlots.size
                        arraySlots += IrArraySlot(slotId, bound, span)
                        val arrT = IrType.IntArray(fixedLength = bound)
                        val outTmpId = newTemp(arrT)
                        emitStmt(IrStmt.AllocIntArray(slotId, bound, outTmpId, span))
                        val outArr = IrAtom.TempRef(outTmpId, arrT)
                        val outLenLocal = if (fnName == "filter") {
                            declareLocal("__eager_len_${locals.size}", "__eager_len_${locals.size}", IrType.I32, true, span).also {
                                emitStmt(IrStmt.StoreLocal(it.id, IrAtom.ConstI32(0), span))
                            }
                        } else {
                            null
                        }

                        val idxLocal = declareLocal("__eager_i_${locals.size}", "__eager_i_${locals.size}", IrType.I32, true, span)
                        emitStmt(IrStmt.StoreLocal(idxLocal.id, IrAtom.ConstI32(0), span))
                        val hdrBlk = allocBlockId()
                        val bodyBlk = allocBlockId()
                        val stepBlk = allocBlockId()
                        val exitBlk = allocBlockId()
                        terminate(IrTerminator.Goto(hdrBlk, span))

                        startBlock(hdrBlk, "eager_${fnName}_hdr")
                        val iVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), span))
                        val cond = evalTemp(IrExpr.Binary(IrBinaryOp.LT, iVal, lenAtom, IrType.BOOL, span))
                        terminate(IrTerminator.Branch(cond, bodyBlk, exitBlk, span))

                        startBlock(bodyBlk, "eager_${fnName}_body")
                        val bodyIdxAtom = IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32)
                        val elem = evalTemp(IrExpr.ArrayGet(arrAtom, bodyIdxAtom, span))
                        if (fnName == "map") {
                            val mapped = inlineLambdaBody(lam, listOf(elem), IrType.I32, span, callSiteLabel = "map") ?: return null
                            emitStmt(IrStmt.ArraySet(outArr, bodyIdxAtom, mapped, span))
                            if (blockOpen) terminate(IrTerminator.Goto(stepBlk, span))
                        } else {
                            val keep = inlineLambdaBody(lam, listOf(elem), IrType.BOOL, span, callSiteLabel = "filter") ?: return null
                            val keepBlk = allocBlockId()
                            terminate(IrTerminator.Branch(keep, keepBlk, stepBlk, span))
                            startBlock(keepBlk, "eager_filter_keep")
                            val pos = evalTemp(IrExpr.Atom(IrAtom.LocalRef(outLenLocal!!.id, outLenLocal.name, IrType.I32), span))
                            emitStmt(IrStmt.ArraySet(outArr, pos, elem, span))
                            val nextPos = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, pos, IrAtom.ConstI32(1), IrType.I32, span))
                            emitStmt(IrStmt.StoreLocal(outLenLocal.id, nextPos, span))
                            terminate(IrTerminator.Goto(stepBlk, span))
                        }

                        startBlock(stepBlk, "eager_${fnName}_step")
                        val nextI = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), IrAtom.ConstI32(1), IrType.I32, span))
                        emitStmt(IrStmt.StoreLocal(idxLocal.id, nextI, span))
                        terminate(IrTerminator.Goto(hdrBlk, span))

                        startBlock(exitBlk, "eager_${fnName}_exit")
                        val finalLen = if (outLenLocal != null) {
                            evalTemp(IrExpr.Atom(IrAtom.LocalRef(outLenLocal.id, outLenLocal.name, IrType.I32), span))
                        } else {
                            lenAtom
                        }
                        val slice = evalTemp(IrExpr.SliceView(outArr, finalLen, bound, span))
                        fixedLenByTempId[slice.tempId] = bound
                        return slice
                    }
                    "toIntArray" -> {
                        val bound = fixedArrayLengthOf(arrAtom)
                        if (bound == null) {
                            errors += IrAllowlistError(StorageDiagnosticCodes.UNBOUNDED_ALLOCATION, span, "List.toIntArray() requires statically bounded source")
                            return null
                        }
                        val slotId = arraySlots.size
                        arraySlots += IrArraySlot(slotId, bound, span)
                        val arrT = IrType.IntArray(fixedLength = bound)
                        val outTmpId = newTemp(arrT)
                        emitStmt(IrStmt.AllocIntArray(slotId, bound, outTmpId, span))
                        val outArr = IrAtom.TempRef(outTmpId, arrT)
                        val idxLocal = declareLocal("__copy_i_${locals.size}", "__copy_i_${locals.size}", IrType.I32, true, span)
                        emitStmt(IrStmt.StoreLocal(idxLocal.id, IrAtom.ConstI32(0), span))
                        val hdrBlk = allocBlockId()
                        val bodyBlk = allocBlockId()
                        val exitBlk = allocBlockId()
                        terminate(IrTerminator.Goto(hdrBlk, span))
                        startBlock(hdrBlk, "copy_hdr")
                        val iVal = evalTemp(IrExpr.Atom(IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), span))
                        val cond = evalTemp(IrExpr.Binary(IrBinaryOp.LT, iVal, lenAtom, IrType.BOOL, span))
                        terminate(IrTerminator.Branch(cond, bodyBlk, exitBlk, span))
                        startBlock(bodyBlk, "copy_body")
                        val copyIdxAtom = IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32)
                        val elem = evalTemp(IrExpr.ArrayGet(arrAtom, copyIdxAtom, span))
                        emitStmt(IrStmt.ArraySet(outArr, copyIdxAtom, elem, span))
                        val nextI = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, copyIdxAtom, IrAtom.ConstI32(1), IrType.I32, span))
                        emitStmt(IrStmt.StoreLocal(idxLocal.id, nextI, span))
                        terminate(IrTerminator.Goto(hdrBlk, span))
                        startBlock(exitBlk, "copy_exit")
                        val slice = evalTemp(IrExpr.SliceView(outArr, lenAtom, bound, span))
                        fixedLenByTempId[slice.tempId] = bound
                        return slice
                    }
                    else -> {
                        reportUnregisteredOrRejectedOp(fnName, ownerName, regEntry, span)
                        return null
                    }
                }
            }

            private fun emitEagerLoopScan(
                arrAtom: IrAtom,
                lenAtom: IrAtom,
                op: String,
                lam: CheckedLambdaV1?,
                span: SourceSpan,
            ): IrAtom? {
                if (op == "first") {
                    val empty = evalTemp(IrExpr.Binary(IrBinaryOp.LE, lenAtom, IrAtom.ConstI32(0), IrType.BOOL, span))
                    val faultBlk = allocBlockId()
                    val okBlk = allocBlockId()
                    terminate(IrTerminator.Branch(empty, faultBlk, okBlk, span))
                    startBlock(faultBlk, "arr_first_empty")
                    terminate(IrTerminator.Fault(IrFaultKind.NO_SUCH_ELEMENT, "Array is empty", span))
                    startBlock(okBlk, "arr_first_ok")
                    return evalTemp(IrExpr.ArrayGet(arrAtom, IrAtom.ConstI32(0), span))
                }
                if (op == "firstOrNull") {
                    val outT = IrType.Nullable(IrType.I32)
                    val resTid = newTemp(outT)
                    val empty = evalTemp(IrExpr.Binary(IrBinaryOp.LE, lenAtom, IrAtom.ConstI32(0), IrType.BOOL, span))
                    val nullBlk = allocBlockId()
                    val okBlk = allocBlockId()
                    val mergeBlk = allocBlockId()
                    terminate(IrTerminator.Branch(empty, nullBlk, okBlk, span))
                    startBlock(nullBlk, "arr_forn_null")
                    emitStmt(IrStmt.AssignTemp(resTid, outT, IrAtom.ConstNull(IrType.I32), span))
                    terminate(IrTerminator.Goto(mergeBlk, span))
                    startBlock(okBlk, "arr_forn_ok")
                    val v = evalTemp(IrExpr.ArrayGet(arrAtom, IrAtom.ConstI32(0), span))
                    val w = evalTemp(IrExpr.WrapNullable(v, IrType.I32, span))
                    emitStmt(IrStmt.AssignTemp(resTid, outT, w, span))
                    terminate(IrTerminator.Goto(mergeBlk, span))
                    startBlock(mergeBlk, "arr_forn_merge")
                    return IrAtom.TempRef(resTid, outT)
                }

                // Reuse sequence fused terminal logic directly over empty stage list (exact same eager index loop!)
                val plan = SeqPipelinePlan(arrAtom, fixedArrayLengthOf(arrAtom), IrType.I32, emptyList(), false, span)
                return lowerSequencePipelineFused(plan, op, lam, span)
            }

            // =====================================================================
            // Phase 7: Top-level Stdlib Calls (strictly via versioned StdlibOperationRegistry!)
            // =====================================================================
            private fun lowerTopLevelStdlibCall(call: CheckedCallV1): IrAtom? {
                val argTypes = call.arguments.map { it.value.type.descriptiveName() }
                val entry = registry.resolveOrNull(call.targetId, null, call.functionName, argTypes)
                if (entry == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-UNREGISTERED-OP",
                        span = call.span,
                        reason = "Unregistered stdlib/host operation '${call.functionName}' (target=${call.targetId}) not in StdlibOperationRegistry v${registry.version} (zero reflection fallback)",
                    )
                    return null
                }
                if (entry.loweringKind == OperationLoweringKind.INTERPRETER_ONLY_REJECT) {
                    reportUnregisteredOrRejectedOp(call.functionName, null, entry, call.span)
                    return null
                }
                return when (entry.name) {
                    "abs" -> {
                        val x = lowerExprWithCoercion(call.arguments[0].value, IrType.I32) ?: return null
                        val isNeg = evalTemp(IrExpr.Binary(IrBinaryOp.LT, x, IrAtom.ConstI32(0), IrType.BOOL, call.span))
                        val resTid = newTemp(IrType.I32)
                        val negBlk = allocBlockId()
                        val posBlk = allocBlockId()
                        val mergeBlk = allocBlockId()
                        terminate(IrTerminator.Branch(isNeg, negBlk, posBlk, call.span))
                        startBlock(negBlk, "abs_neg")
                        val nx = evalTemp(IrExpr.Unary(IrUnaryOp.NEG, x, IrType.I32, call.span))
                        emitStmt(IrStmt.AssignTemp(resTid, IrType.I32, nx, call.span))
                        terminate(IrTerminator.Goto(mergeBlk, call.span))
                        startBlock(posBlk, "abs_pos")
                        emitStmt(IrStmt.AssignTemp(resTid, IrType.I32, x, call.span))
                        terminate(IrTerminator.Goto(mergeBlk, call.span))
                        startBlock(mergeBlk, "abs_merge")
                        IrAtom.TempRef(resTid, IrType.I32)
                    }
                    "min", "max" -> {
                        val a = lowerExprWithCoercion(call.arguments[0].value, IrType.I32) ?: return null
                        val b = lowerExprWithCoercion(call.arguments[1].value, IrType.I32) ?: return null
                        val cmpOp = if (entry.name == "min") IrBinaryOp.LE else IrBinaryOp.GE
                        val takeA = evalTemp(IrExpr.Binary(cmpOp, a, b, IrType.BOOL, call.span))
                        val resTid = newTemp(IrType.I32)
                        val aBlk = allocBlockId()
                        val bBlk = allocBlockId()
                        val mergeBlk = allocBlockId()
                        terminate(IrTerminator.Branch(takeA, aBlk, bBlk, call.span))
                        startBlock(aBlk, "minmax_a")
                        emitStmt(IrStmt.AssignTemp(resTid, IrType.I32, a, call.span))
                        terminate(IrTerminator.Goto(mergeBlk, call.span))
                        startBlock(bBlk, "minmax_b")
                        emitStmt(IrStmt.AssignTemp(resTid, IrType.I32, b, call.span))
                        terminate(IrTerminator.Goto(mergeBlk, call.span))
                        startBlock(mergeBlk, "minmax_merge")
                        IrAtom.TempRef(resTid, IrType.I32)
                    }
                    "Random" -> {
                        ensureRandomStructRegistered()
                        val isLongSeed = entry.paramTypes.firstOrNull() == "Long"
                        val seedType = if (isLongSeed) IrType.I64 else IrType.I32
                        val evalArgs = lowerNamedOrPositionalArgs(
                            args = call.arguments,
                            paramNames = listOf("seed"),
                            paramTypes = listOf(seedType),
                            callName = "Random",
                            span = call.span,
                        ) ?: return null
                        val seedVal = evalArgs[0]!!
                        val seed1: IrAtom
                        val seed2: IrAtom
                        if (isLongSeed) {
                            seed1 = evalTemp(IrExpr.Cast(seedVal, IrType.I32, call.span))
                            val hi64 = evalTemp(IrExpr.Binary(IrBinaryOp.SHR, seedVal, IrAtom.ConstI32(32), IrType.I64, call.span))
                            seed2 = evalTemp(IrExpr.Cast(hi64, IrType.I32, call.span))
                        } else {
                            seed1 = seedVal
                            seed2 = evalTemp(IrExpr.Binary(IrBinaryOp.SHR, seed1, IrAtom.ConstI32(31), IrType.I32, call.span))
                        }
                        val vInit = evalTemp(IrExpr.Unary(IrUnaryOp.BIT_INV, seed1, IrType.I32, call.span))
                        val s1Shl10 = evalTemp(IrExpr.Binary(IrBinaryOp.SHL, seed1, IrAtom.ConstI32(10), IrType.I32, call.span))
                        val s2Ushr4 = evalTemp(IrExpr.Binary(IrBinaryOp.USHR, seed2, IrAtom.ConstI32(4), IrType.I32, call.span))
                        val addendInit = evalTemp(IrExpr.Binary(IrBinaryOp.BIT_XOR, s1Shl10, s2Ushr4, IrType.I32, call.span))
                        val slotId = structSlots.size
                        structSlots += IrStructSlot(slotId, XorWowRandomIr.RANDOM_STRUCT_ID, call.span)
                        val destTid = newTemp(XorWowRandomIr.RANDOM_REF_TYPE)
                        emitStmt(
                            IrStmt.AllocStruct(
                                slotId = slotId,
                                structId = XorWowRandomIr.RANDOM_STRUCT_ID,
                                fieldValues = listOf(
                                    seed1,
                                    seed2,
                                    IrAtom.ConstI32(0),
                                    IrAtom.ConstI32(0),
                                    vInit,
                                    addendInit,
                                ),
                                destTempId = destTid,
                                span = call.span,
                            ),
                        )
                        val rngAtom = IrAtom.TempRef(destTid, XorWowRandomIr.RANDOM_REF_TYPE)
                        randomHelpersUsed += XorWowRandomIr.FN_WARMUP
                        emitStmt(
                            IrStmt.Call(
                                targetFunctionId = XorWowRandomIr.FN_WARMUP,
                                args = listOf(rngAtom),
                                destTempId = null,
                                returnType = IrType.UNIT,
                                span = call.span,
                            ),
                        )
                        rngAtom
                    }
                    "require" -> {
                        val cond = lowerExprWithCoercion(call.arguments[0].value, IrType.BOOL) ?: return null
                        val okBlk = allocBlockId()
                        val faultBlk = allocBlockId()
                        terminate(IrTerminator.Branch(cond, okBlk, faultBlk, call.span))
                        startBlock(faultBlk, "req_fail")
                        terminate(IrTerminator.Fault(IrFaultKind.ILLEGAL_ARGUMENT, "Failed requirement", call.span))
                        startBlock(okBlk, "req_ok")
                        IrAtom.ConstUnit
                    }
                    "repeat" -> {
                        val times = lowerExprWithCoercion(call.arguments[0].value, IrType.I32) ?: return null
                        val action = extractLambdaArg(call, 1) ?: return null
                        val idxLocal = declareLocal("__rep_i_${locals.size}", "__rep_i_${locals.size}", IrType.I32, true, call.span)
                        emitStmt(IrStmt.StoreLocal(idxLocal.id, IrAtom.ConstI32(0), call.span))
                        val hdrBlk = allocBlockId()
                        val bodyBlk = allocBlockId()
                        val exitBlk = allocBlockId()
                        terminate(IrTerminator.Goto(hdrBlk, call.span))
                        startBlock(hdrBlk, "rep_hdr")
                        val cur = evalTemp(IrExpr.Atom(IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), call.span))
                        val cmp = evalTemp(IrExpr.Binary(IrBinaryOp.LT, cur, times, IrType.BOOL, call.span))
                        terminate(IrTerminator.Branch(cmp, bodyBlk, exitBlk, call.span))
                        startBlock(bodyBlk, "rep_body")
                        inlineLambdaBody(action, listOf(cur), IrType.UNIT, call.span, callSiteLabel = "repeat")
                        if (blockOpen) {
                            val next = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, cur, IrAtom.ConstI32(1), IrType.I32, call.span))
                            emitStmt(IrStmt.StoreLocal(idxLocal.id, next, call.span))
                            terminate(IrTerminator.Goto(hdrBlk, call.span))
                        }
                        startBlock(exitBlk, "rep_exit")
                        IrAtom.ConstUnit
                    }
                    else -> {
                        reportUnregisteredOrRejectedOp(call.functionName, null, entry, call.span)
                        null
                    }
                }
            }

            private fun reportUnregisteredOrRejectedOp(
                name: String,
                ownerType: String?,
                entry: OperationRegistryEntry?,
                span: SourceSpan,
            ) {
                val qual = ownerType?.let { "$it.$name" } ?: name
                if (entry == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-UNREGISTERED-OP",
                        span = span,
                        reason = "Unregistered stdlib operation '$qual' is absent from StdlibOperationRegistry v${registry.version} (zero reflection fallback)",
                    )
                } else {
                    val code = if (entry.returnType in setOf("Float", "Double") || ownerType in setOf("Float", "Double")) {
                        "KOTL-IR-NO-FLOAT"
                    } else {
                        "KOTL-IR-INTERPRETER-ONLY-OP"
                    }
                    errors += IrAllowlistError(
                        code = code,
                        span = span,
                        reason = "Stdlib operation '${entry.apiId}' (module=${entry.moduleName}, registry v${registry.version}) is interpreter-only and rejected in embedded builds: ${entry.interpreterSemantics}",
                    )
                }
            }

            private fun lowerIntArrayAlloc(call: CheckedCallV1): IrAtom? {
                if (call.arguments.size == 2 && isPhase7) {
                    // Phase 7: IntArray(constSize) { i -> ... }
                    val sizeArg = call.arguments[0].value
                    val constLen = evalConstIntWithLocals(sizeArg)
                    if (constLen == null) {
                        errors += IrAllowlistError("KOTL-IR-DYNAMIC-ARRAY-SIZE", sizeArg.span, "Dynamic IntArray size is rejected; capacity must be a compile-time constant")
                        return null
                    }
                    if (constLen < 0) {
                        errors += IrAllowlistError("KOTL-IR-NEGATIVE-ARRAY-SIZE", sizeArg.span, "IntArray size cannot be negative: $constLen")
                        return null
                    }
                    if (constLen > config.maxStaticArrayLength) {
                        errors += IrAllowlistError("KOTL-IR-ARRAY-TOO-LARGE", sizeArg.span, "IntArray size $constLen exceeds static capacity limit ${config.maxStaticArrayLength}")
                        return null
                    }
                    val initLam = extractLambdaArg(call, 1) ?: return null
                    val slotId = arraySlots.size
                    arraySlots += IrArraySlot(slotId, constLen, call.span)
                    val arrType = IrType.IntArray(fixedLength = constLen)
                    val destTempId = newTemp(arrType)
                    emitStmt(IrStmt.AllocIntArray(slotId, constLen, destTempId, call.span))
                    val arrRef = IrAtom.TempRef(destTempId, arrType)

                    val idxLocal = declareLocal("__arrinit_i_${locals.size}", "__arrinit_i_${locals.size}", IrType.I32, true, call.span)
                    emitStmt(IrStmt.StoreLocal(idxLocal.id, IrAtom.ConstI32(0), call.span))
                    val hdrBlk = allocBlockId()
                    val bodyBlk = allocBlockId()
                    val exitBlk = allocBlockId()
                    terminate(IrTerminator.Goto(hdrBlk, call.span))
                    startBlock(hdrBlk, "arrinit_hdr")
                    val cur = evalTemp(IrExpr.Atom(IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32), call.span))
                    val cmp = evalTemp(IrExpr.Binary(IrBinaryOp.LT, cur, IrAtom.ConstI32(constLen), IrType.BOOL, call.span))
                    terminate(IrTerminator.Branch(cmp, bodyBlk, exitBlk, call.span))
                    startBlock(bodyBlk, "arrinit_body")
                    val bodyIdxAtom = IrAtom.LocalRef(idxLocal.id, idxLocal.name, IrType.I32)
                    val elemVal = inlineLambdaBody(initLam, listOf(bodyIdxAtom), IrType.I32, call.span, callSiteLabel = "IntArray") ?: return null
                    emitStmt(IrStmt.ArraySet(arrRef, bodyIdxAtom, elemVal, call.span))
                    val next = evalTemp(IrExpr.Binary(IrBinaryOp.ADD, bodyIdxAtom, IrAtom.ConstI32(1), IrType.I32, call.span))
                    emitStmt(IrStmt.StoreLocal(idxLocal.id, next, call.span))
                    terminate(IrTerminator.Goto(hdrBlk, call.span))
                    startBlock(exitBlk, "arrinit_exit")
                    fixedLenByTempId[destTempId] = constLen
                    return arrRef
                }

                if (call.arguments.size != 1) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ARRAY-CTOR",
                        span = call.span,
                        reason = "Only single-argument IntArray(constSize) is allowed in Phase 5 (initializer lambdas are rejected)",
                    )
                    return null
                }
                val arg = call.arguments[0]
                if (arg.name != null && arg.name != "size") {
                    errors += IrAllowlistError("KOTL-IR-CALL-ARG", arg.span, "Unknown named argument '${arg.name}' for IntArray(size)")
                    return null
                }
                val sizeArg = arg.value
                val constLen = evalConstIntWithLocals(sizeArg)
                if (constLen == null) {
                    errors += IrAllowlistError("KOTL-IR-DYNAMIC-ARRAY-SIZE", sizeArg.span, "Dynamic/non-constant IntArray size is rejected; capacity must be a compile-time constant")
                    return null
                }
                if (constLen < 0) {
                    errors += IrAllowlistError("KOTL-IR-NEGATIVE-ARRAY-SIZE", sizeArg.span, "IntArray size cannot be negative: $constLen")
                    return null
                }
                if (constLen > config.maxStaticArrayLength) {
                    errors += IrAllowlistError("KOTL-IR-ARRAY-TOO-LARGE", sizeArg.span, "IntArray size $constLen exceeds static capacity limit ${config.maxStaticArrayLength}")
                    return null
                }
                val slotId = arraySlots.size
                arraySlots += IrArraySlot(slotId, constLen, call.span)
                val arrType = IrType.IntArray(fixedLength = constLen)
                val destTempId = newTemp(arrType)
                emitStmt(IrStmt.AllocIntArray(slotId, constLen, destTempId, call.span))
                fixedLenByTempId[destTempId] = constLen
                return IrAtom.TempRef(destTempId, arrType)
            }

            private fun lowerReceiverBuiltinCall(
                call: CheckedCallV1,
                recvAtom: IrAtom,
                recvCheckedType: CheckedTypeV1,
            ): IrAtom? {
                if (!isPhase7 && call.transformedRefName != null && call.transformedRefName in allFunctionsByRef) {
                    errors += IrAllowlistError("KOTL-IR-DISALLOWED-MEMBER-CALL", call.span, "User extension call '${call.functionName}' is rejected in Phase 5")
                    return null
                }

                // Bitwise/shift dot-calls
                if (call.functionName in setOf("shl", "shr", "ushr", "and", "or", "xor") && call.arguments.size == 1) {
                    if (call.targetId != null && call.targetId !in ALLOWED_BUILTIN_BITWISE_API_IDS) {
                        errors += IrAllowlistError("KOTL-IR-DISALLOWED-MEMBER-CALL", call.span, "Call '${call.functionName}' (target=${call.targetId}) is outside the allowlist")
                        return null
                    }
                    val expectedParamName = if (call.functionName in setOf("shl", "shr", "ushr")) "bitCount" else "other"
                    val arg = call.arguments[0]
                    if (arg.name != null && arg.name != expectedParamName) {
                        errors += IrAllowlistError("KOTL-IR-CALL-ARG", arg.span, "Unknown named argument '${arg.name}' for '${call.functionName}' (expected '$expectedParamName')")
                        return null
                    }
                    val binOp = when (call.functionName) {
                        "shl" -> IrBinaryOp.SHL
                        "shr" -> IrBinaryOp.SHR
                        "ushr" -> IrBinaryOp.USHR
                        "and" -> IrBinaryOp.BIT_AND
                        "or" -> IrBinaryOp.BIT_OR
                        else -> IrBinaryOp.BIT_XOR
                    }
                    val rhs = if (binOp == IrBinaryOp.SHL || binOp == IrBinaryOp.SHR || binOp == IrBinaryOp.USHR) {
                        lowerExprWithCoercion(arg.value, IrType.I32) ?: return null
                    } else {
                        lowerExprWithCoercion(arg.value, recvAtom.type) ?: return null
                    }
                    return evalTemp(IrExpr.Binary(binOp, recvAtom, rhs, recvAtom.type, call.span))
                }

                // `a.inv()`
                if (call.functionName == "inv" && call.arguments.isEmpty()) {
                    if (!recvAtom.type.isInteger()) {
                        errors += IrAllowlistError("KOTL-IR-INV-TYPE", call.span, "'inv()' requires integer receiver, got ${recvAtom.type.displayName}")
                        return null
                    }
                    return evalTemp(IrExpr.Unary(IrUnaryOp.BIT_INV, recvAtom, recvAtom.type, call.span))
                }

                // Numeric conversions: toInt, toLong, toUInt, toULong
                if (call.arguments.isEmpty()) {
                    val targetType = when (call.functionName) {
                        "toInt" -> IrType.I32
                        "toLong" -> IrType.I64
                        "toUInt" -> IrType.U32
                        "toULong" -> IrType.U64
                        "toFloat", "toDouble" -> {
                            errors += IrAllowlistError("KOTL-IR-NO-FLOAT", call.span, "Floating-point conversion '${call.functionName}()' is rejected under no-float profile")
                            return null
                        }
                        else -> null
                    }
                    if (targetType != null) {
                        if (!recvAtom.type.isInteger()) {
                            errors += IrAllowlistError("KOTL-IR-CONV-TYPE", call.span, "Conversion '${call.functionName}()' requires integer receiver, got ${recvAtom.type.displayName}")
                            return null
                        }
                        return if (recvAtom.type == targetType) recvAtom else evalTemp(IrExpr.Cast(recvAtom, targetType, call.span))
                    }
                }

                // IntArray.get(index) and IntArray.set(index, value) and isEmpty/isNotEmpty
                if (recvAtom.type is IrType.IntArray) {
                    if (call.functionName == "get" && call.arguments.size == 1) {
                        val ordered = lowerNamedOrPositionalArgs(
                            args = call.arguments,
                            paramNames = listOf("index"),
                            paramTypes = listOf(IrType.I32),
                            callName = "IntArray.get",
                            span = call.span,
                        ) ?: return null
                        return evalTemp(IrExpr.ArrayGet(recvAtom, ordered[0]!!, call.span))
                    }
                    if (call.functionName == "set" && call.arguments.size == 2) {
                        val ordered = lowerNamedOrPositionalArgs(
                            args = call.arguments,
                            paramNames = listOf("index", "value"),
                            paramTypes = listOf(IrType.I32, IrType.I32),
                            callName = "IntArray.set",
                            span = call.span,
                        ) ?: return null
                        emitStmt(IrStmt.ArraySet(recvAtom, ordered[0]!!, ordered[1]!!, call.span))
                        return IrAtom.ConstUnit
                    }
                    if (isPhase7 && call.functionName == "isEmpty" && call.arguments.isEmpty()) {
                        val len = evalTemp(IrExpr.ArrayLen(recvAtom, call.span))
                        return evalTemp(IrExpr.Binary(IrBinaryOp.EQ, len, IrAtom.ConstI32(0), IrType.BOOL, call.span))
                    }
                    if (isPhase7 && call.functionName == "isNotEmpty" && call.arguments.isEmpty()) {
                        val len = evalTemp(IrExpr.ArrayLen(recvAtom, call.span))
                        return evalTemp(IrExpr.Binary(IrBinaryOp.GT, len, IrAtom.ConstI32(0), IrType.BOOL, call.span))
                    }
                }

                // Phase 7: Registry-governed String ops & Eager IntArray/List<Int> ops!
                if (isPhase7) {
                    val ownerName = recvCheckedType.name
                    val argTypes = call.arguments.map { it.value.type.descriptiveName() }
                    val regEntry = registry.resolveOrNull(call.targetId, ownerName, call.functionName, argTypes)

                    if (recvAtom.type is IrType.StrView && regEntry?.loweringKind == OperationLoweringKind.BOUNDED_STRING_OP) {
                        return when (call.functionName) {
                            // L1: O(1) byte_len == 0 / != 0 (UTF-8 is empty iff UTF-16 is empty!)
                            "isEmpty" -> {
                                val len = evalTemp(IrExpr.StrByteLen(recvAtom, call.span))
                                evalTemp(IrExpr.Binary(IrBinaryOp.EQ, len, IrAtom.ConstI32(0), IrType.BOOL, call.span))
                            }
                            "isNotEmpty" -> {
                                val len = evalTemp(IrExpr.StrByteLen(recvAtom, call.span))
                                evalTemp(IrExpr.Binary(IrBinaryOp.NE, len, IrAtom.ConstI32(0), IrType.BOOL, call.span))
                            }
                            "equals" -> {
                                val rhs = lowerExpr(call.arguments[0].value) ?: return null
                                lowerEqualityAtoms(recvAtom, rhs, negate = false, span = call.span)
                            }
                            else -> {
                                reportUnregisteredOrRejectedOp(call.functionName, ownerName, regEntry, call.span)
                                null
                            }
                        }
                    }

                    if (recvAtom.type is IrType.IntArray && regEntry?.loweringKind == OperationLoweringKind.EAGER_ARRAY_OP) {
                        return lowerEagerIntArrayOp(call, recvAtom, ownerName, regEntry)
                    }

                    if (recvAtom.type == XorWowRandomIr.RANDOM_REF_TYPE &&
                        regEntry?.loweringKind == OperationLoweringKind.DIRECT_INTRINSIC
                    ) {
                        return lowerRandomMemberCall(call, recvAtom, regEntry)
                    }

                    reportUnregisteredOrRejectedOp(call.functionName, ownerName, regEntry, call.span)
                    return null
                }

                errors += IrAllowlistError(
                    code = "KOTL-IR-DISALLOWED-MEMBER-CALL",
                    span = call.span,
                    reason = "Member/extension call '${call.functionName}' on '${recvCheckedType.descriptiveName()}' is rejected in Phase 5",
                )
                return null
            }

            private fun lowerRandomMemberCall(
                call: CheckedCallV1,
                rngAtom: IrAtom,
                regEntry: OperationRegistryEntry,
            ): IrAtom? {
                fun callHelper(fnId: String, args: List<IrAtom>, retType: IrType): IrAtom {
                    randomHelpersUsed += fnId
                    val tid = newTemp(retType)
                    emitStmt(IrStmt.Call(fnId, args, tid, retType, call.span))
                    return IrAtom.TempRef(tid, retType)
                }
                fun argsFor(names: List<String>, types: List<IrType>): Array<IrAtom?>? =
                    lowerNamedOrPositionalArgs(call.arguments, names, types, call.functionName, call.span)
                return when (regEntry.apiId) {
                    "Random.nextBits(Int)" -> {
                        val a = argsFor(listOf("bitCount"), listOf(IrType.I32)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_BITS, listOf(rngAtom, a[0]!!), IrType.I32)
                    }
                    "Random.nextInt()" -> callHelper(XorWowRandomIr.FN_NEXT_INT, listOf(rngAtom), IrType.I32)
                    "Random.nextInt(Int)" -> {
                        val a = argsFor(listOf("until"), listOf(IrType.I32)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_INT_RANGE, listOf(rngAtom, IrAtom.ConstI32(0), a[0]!!), IrType.I32)
                    }
                    "Random.nextInt(Int,Int)" -> {
                        val a = argsFor(listOf("from", "until"), listOf(IrType.I32, IrType.I32)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_INT_RANGE, listOf(rngAtom, a[0]!!, a[1]!!), IrType.I32)
                    }
                    "Random.nextLong()" -> callHelper(XorWowRandomIr.FN_NEXT_LONG, listOf(rngAtom), IrType.I64)
                    "Random.nextLong(Long)" -> {
                        val a = argsFor(listOf("until"), listOf(IrType.I64)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_LONG_RANGE, listOf(rngAtom, IrAtom.ConstI64(0L), a[0]!!), IrType.I64)
                    }
                    "Random.nextLong(Long,Long)" -> {
                        val a = argsFor(listOf("from", "until"), listOf(IrType.I64, IrType.I64)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_LONG_RANGE, listOf(rngAtom, a[0]!!, a[1]!!), IrType.I64)
                    }
                    "Random.nextBoolean()" -> {
                        val bit = callHelper(XorWowRandomIr.FN_NEXT_BITS, listOf(rngAtom, IrAtom.ConstI32(1)), IrType.I32)
                        evalTemp(IrExpr.Binary(IrBinaryOp.NE, bit, IrAtom.ConstI32(0), IrType.BOOL, call.span))
                    }
                    "Random.nextUInt()" -> {
                        val raw = callHelper(XorWowRandomIr.FN_NEXT_INT, listOf(rngAtom), IrType.I32)
                        evalTemp(IrExpr.Cast(raw, IrType.U32, call.span))
                    }
                    "Random.nextUInt(UInt)" -> {
                        val a = argsFor(listOf("until"), listOf(IrType.U32)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_UINT_RANGE, listOf(rngAtom, IrAtom.ConstU32(0u), a[0]!!), IrType.U32)
                    }
                    "Random.nextUInt(UInt,UInt)" -> {
                        val a = argsFor(listOf("from", "until"), listOf(IrType.U32, IrType.U32)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_UINT_RANGE, listOf(rngAtom, a[0]!!, a[1]!!), IrType.U32)
                    }
                    "Random.nextULong()" -> {
                        val raw = callHelper(XorWowRandomIr.FN_NEXT_LONG, listOf(rngAtom), IrType.I64)
                        evalTemp(IrExpr.Cast(raw, IrType.U64, call.span))
                    }
                    "Random.nextULong(ULong)" -> {
                        val a = argsFor(listOf("until"), listOf(IrType.U64)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_ULONG_RANGE, listOf(rngAtom, IrAtom.ConstU64(0uL), a[0]!!), IrType.U64)
                    }
                    "Random.nextULong(ULong,ULong)" -> {
                        val a = argsFor(listOf("from", "until"), listOf(IrType.U64, IrType.U64)) ?: return null
                        callHelper(XorWowRandomIr.FN_NEXT_ULONG_RANGE, listOf(rngAtom, a[0]!!, a[1]!!), IrType.U64)
                    }
                    else -> {
                        reportUnregisteredOrRejectedOp(call.functionName, "Random", regEntry, call.span)
                        null
                    }
                }
            }

            private fun lowerNamedOrPositionalArgs(
                args: List<CheckedArgV1>,
                paramNames: List<String>,
                paramTypes: List<IrType>,
                callName: String,
                span: SourceSpan,
                allowMissing: Boolean = false,
            ): Array<IrAtom?>? {
                val evaluated = arrayOfNulls<IrAtom>(paramTypes.size)
                for (arg in args) {
                    val paramIdx = if (arg.name != null) {
                        paramNames.indexOf(arg.name)
                    } else {
                        arg.index
                    }
                    if (paramIdx !in paramTypes.indices) {
                        errors += IrAllowlistError("KOTL-IR-CALL-ARG", arg.span, "Invalid or unknown argument '${arg.name ?: "#${arg.index}"}' for '$callName'")
                        return null
                    }
                    if (evaluated[paramIdx] != null) {
                        errors += IrAllowlistError("KOTL-IR-CALL-ARG", arg.span, "Duplicate argument for parameter '${paramNames[paramIdx]}' in call to '$callName'")
                        return null
                    }
                    val loweredArg = lowerExprWithCoercion(arg.value, paramTypes[paramIdx]) ?: return null
                    evaluated[paramIdx] = loweredArg
                }
                if (!allowMissing) {
                    for (i in evaluated.indices) {
                        if (evaluated[i] == null) {
                            errors += IrAllowlistError("KOTL-IR-MISSING-ARG", span, "Missing argument '${paramNames[i]}' in call to '$callName'")
                            return null
                        }
                    }
                }
                return evaluated
            }

            private fun lowerUserFunctionCall(
                call: CheckedCallV1,
                sig: FunctionSig,
                explicitReceiverAtom: IrAtom? = null,
            ): IrAtom? {
                val valueParams = if (sig.hasReceiverParam) sig.params.drop(1) else sig.params
                val checkedParams = sig.checked.parameters
                val evaluatedByParamIdx = lowerNamedOrPositionalArgs(
                    args = call.arguments,
                    paramNames = valueParams.map { it.name },
                    paramTypes = valueParams.map { it.type },
                    callName = sig.checked.name,
                    span = call.span,
                    allowMissing = true,
                ) ?: return null

                val finalArgs = ArrayList<IrAtom>(sig.params.size)
                if (sig.hasReceiverParam) {
                    val rAtom = explicitReceiverAtom ?: run {
                        errors += IrAllowlistError("KOTL-IR-MISSING-RECV", call.span, "Missing receiver for '${sig.checked.name}'")
                        return null
                    }
                    finalArgs += ensureExactOrAssignable(rAtom, sig.params[0].type, call.span)
                }

                val argOffset = if (sig.hasReceiverParam) 1 else 0
                for (i in valueParams.indices) {
                    val provided = evaluatedByParamIdx[i]
                    if (provided != null) {
                        finalArgs += provided
                    } else {
                        val defaultExpr = checkedParams[i].defaultValue
                        if (defaultExpr == null) {
                            errors += IrAllowlistError("KOTL-IR-MISSING-ARG", call.span, "Missing argument '${valueParams[i].name}' in call to '${sig.checked.name}'")
                            return null
                        }
                        val earlierCalleeParams = LinkedHashMap<String, IrAtom>(i + argOffset)
                        if (sig.hasReceiverParam) earlierCalleeParams["this"] = finalArgs[0]
                        for (j in 0 until i) {
                            earlierCalleeParams[checkedParams[j].transformedRefName] = finalArgs[j + argOffset]
                        }
                        defaultEvalStack.addLast(
                            DefaultEvalScope(
                                baseScopeDepth = scopeStack.size,
                                calleeParamsByRef = earlierCalleeParams,
                            )
                        )
                        val defAtom = try {
                            lowerExprWithCoercion(defaultExpr, valueParams[i].type)
                        } finally {
                            defaultEvalStack.removeLast()
                        } ?: return null
                        finalArgs += defAtom
                    }
                }

                // M6: Use refined return type if callee (top-level or member method) was resolved as CALLER_SLOT with known IntArray fixedLength!
                val latestSig = memberSigByMethodId[sig.checked.id] ?: fnSignaturesByRef[sig.checked.transformedRefName] ?: sig
                val effectiveRetType = latestSig.returnType

                val destTempId = if (effectiveRetType === IrType.UNIT || effectiveRetType === IrType.VOID) {
                    null
                } else {
                    newTemp(effectiveRetType)
                }
                emitStmt(
                    IrStmt.Call(
                        targetFunctionId = sig.irId,
                        args = finalArgs,
                        destTempId = destTempId,
                        returnType = effectiveRetType,
                        span = call.span,
                    )
                )
                if (destTempId != null && latestSig.fixedArrayReturnLen != null) {
                    fixedLenByTempId[destTempId] = latestSig.fixedArrayReturnLen
                }
                return if (destTempId != null) IrAtom.TempRef(destTempId, effectiveRetType) else IrAtom.ConstUnit
            }

            private fun lowerIntrinsicCall(call: CheckedCallV1, candidates: List<IntrinsicContract>): IrAtom? {
                val contract = candidates.firstOrNull { it.paramTypes.size == call.arguments.size }
                if (contract == null) {
                    errors += IrAllowlistError("KOTL-IR-INTRINSIC-ARITY", call.span, "Intrinsic '${call.functionName}' called with ${call.arguments.size} argument(s); no matching contract")
                    return null
                }
                val ordered = lowerNamedOrPositionalArgs(
                    args = call.arguments,
                    paramNames = contract.paramNames,
                    paramTypes = contract.paramTypes,
                    callName = contract.kotlinName,
                    span = call.span,
                    allowMissing = false,
                ) ?: return null
                val args = ordered.map { it!! }

                val destTempId = if (contract.returnType === IrType.UNIT || contract.returnType === IrType.VOID) {
                    null
                } else {
                    newTemp(contract.returnType)
                }
                emitStmt(
                    IrStmt.IntrinsicCall(
                        intrinsicId = contract.id,
                        args = args,
                        destTempId = destTempId,
                        returnType = contract.returnType,
                        span = call.span,
                    )
                )
                return if (destTempId != null) IrAtom.TempRef(destTempId, contract.returnType) else IrAtom.ConstUnit
            }
        }
    }

    /**
     * P6-1: Lowers provable self-tail-calls in a `tailrec fun` into parameter local updates +
     * unconditional jump to the loop header block, eliminating recursion completely.
     * Non-tail self-calls are left untouched so `detectRecursion` fails closed with `KOTL-IR-RECURSION`.
     */
    internal fun lowerTailrecFunction(fn: IrFunction): IrFunction {
        if (fn.blocks.isEmpty()) return fn
        val hasSelfCall = fn.blocks.any { blk ->
            blk.statements.any { it is IrStmt.Call && it.targetFunctionId == fn.id }
        }
        if (!hasSelfCall) return fn

        val blockById = fn.blocks.associateBy { it.id }
        val isUnitReturn = fn.returnType === IrType.UNIT || fn.returnType === IrType.VOID

        // Build single-def temp lookup to trace unchanged IntArray parameter pass-throughs.
        val singleDefTempValue = HashMap<Int, IrAtom>()
        val tempDefCount = HashMap<Int, Int>()
        for (blk in fn.blocks) {
            for (stmt in blk.statements) {
                val tid = when (stmt) {
                    is IrStmt.EvalTemp -> stmt.tempId
                    is IrStmt.AssignTemp -> stmt.tempId
                    is IrStmt.AllocIntArray -> stmt.destTempId
                    is IrStmt.AllocStruct -> stmt.destTempId
                    is IrStmt.FormatString -> stmt.destTempId
                    is IrStmt.Call -> stmt.destTempId
                    is IrStmt.IntrinsicCall -> stmt.destTempId
                    else -> null
                }
                if (tid != null) {
                    tempDefCount[tid] = (tempDefCount[tid] ?: 0) + 1
                    when (stmt) {
                        is IrStmt.AssignTemp -> singleDefTempValue[tid] = stmt.value
                        is IrStmt.EvalTemp -> if (stmt.expr is IrExpr.Atom) singleDefTempValue[tid] = stmt.expr.atom
                        else -> singleDefTempValue.remove(tid)
                    }
                }
            }
        }

        fun isInvariantArrayParam(atom: IrAtom, paramIdx: Int): Boolean {
            var cur: IrAtom = atom
            val seen = HashSet<Int>()
            while (true) {
                when (cur) {
                    is IrAtom.ParamRef -> return cur.paramIndex == paramIdx
                    is IrAtom.TempRef -> {
                        if (tempDefCount[cur.tempId] != 1 || !seen.add(cur.tempId)) return false
                        cur = singleDefTempValue[cur.tempId] ?: return false
                    }
                    else -> return false
                }
            }
        }

        fun tailCallExitsAt(startBlockId: Int, callStmtIdx: Int, call: IrStmt.Call): List<IrStmt>? {
            if (call.args.size != fn.params.size) return null
            for (p in fn.params) {
                if (p.type is IrType.IntArray && !isInvariantArrayParam(call.args[p.index], p.index)) {
                    return null
                }
            }
            var curBlockId = startBlockId
            var stmtIdx = callStmtIdx + 1
            var trackedTempId: Int? = call.destTempId
            val visitedBlocks = HashSet<Int>()
            val scopeExits = mutableListOf<IrStmt>()
            while (true) {
                val blk = blockById[curBlockId] ?: return null
                while (stmtIdx < blk.statements.size) {
                    val s = blk.statements[stmtIdx++]
                    if (s is IrStmt.ExitReclaimScope || s is IrStmt.EndBorrow) {
                        scopeExits += s
                        continue
                    }
                    if (s is IrStmt.SurrenderValue) {
                        continue
                    }
                    if (isUnitReturn) {
                        val isUnitNoOp = (s is IrStmt.AssignTemp && s.value === IrAtom.ConstUnit) ||
                            (s is IrStmt.EvalTemp && s.expr is IrExpr.Atom && s.expr.atom === IrAtom.ConstUnit)
                        if (!isUnitNoOp) return null
                    } else {
                        val tid = trackedTempId ?: return null
                        when {
                            s is IrStmt.AssignTemp && s.value is IrAtom.TempRef && s.value.tempId == tid -> {
                                trackedTempId = s.tempId
                            }
                            s is IrStmt.EvalTemp && s.expr is IrExpr.Atom && s.expr.atom is IrAtom.TempRef && s.expr.atom.tempId == tid -> {
                                trackedTempId = s.tempId
                            }
                            else -> return null
                        }
                    }
                }
                when (val term = blk.terminator) {
                    is IrTerminator.Return -> {
                        val ok = if (isUnitReturn) {
                            term.value == null || term.value === IrAtom.ConstUnit
                        } else {
                            val tid = trackedTempId
                            tid != null && term.value is IrAtom.TempRef && term.value.tempId == tid
                        }
                        return if (ok) scopeExits else null
                    }
                    is IrTerminator.Goto -> {
                        if (!visitedBlocks.add(term.targetBlockId)) return null
                        curBlockId = term.targetBlockId
                        stmtIdx = 0
                    }
                    else -> return null
                }
            }
        }

        // Collect all provable tail self-calls along with all ExitReclaimScope / EndBorrow statements on their Goto chains.
        val tailCallByBlock = HashMap<Int, Pair<Int, List<IrStmt>>>()
        for (blk in fn.blocks) {
            for ((idx, stmt) in blk.statements.withIndex()) {
                if (stmt is IrStmt.Call && stmt.targetFunctionId == fn.id) {
                    val exits = tailCallExitsAt(blk.id, idx, stmt)
                    if (exits != null) {
                        tailCallByBlock[blk.id] = idx to exits
                        break
                    }
                }
            }
        }
        if (tailCallByBlock.isEmpty()) return fn

        val newLocals = fn.locals.toMutableList()
        val newTemps = fn.temps.toMutableList()
        val paramLocalByIdx = LinkedHashMap<Int, IrLocal>()
        for (p in fn.params) {
            if (p.type is IrType.IntArray) continue
            val id = newLocals.size
            val loc = IrLocal(
                id = id,
                name = "__tr_${p.name}",
                refName = "__tr_${p.refName}_$id",
                type = p.type,
                isMutable = true,
                span = p.span,
            )
            newLocals += loc
            paramLocalByIdx[p.index] = loc
        }

        fun rAtom(a: IrAtom): IrAtom = when (a) {
            is IrAtom.ParamRef -> paramLocalByIdx[a.paramIndex]?.let { IrAtom.LocalRef(it.id, it.name, it.type) } ?: a
            else -> a
        }

        fun rExpr(e: IrExpr): IrExpr = when (e) {
            is IrExpr.Atom -> e.copy(atom = rAtom(e.atom))
            is IrExpr.Unary -> e.copy(operand = rAtom(e.operand))
            is IrExpr.Binary -> e.copy(left = rAtom(e.left), right = rAtom(e.right))
            is IrExpr.Cast -> e.copy(operand = rAtom(e.operand))
            is IrExpr.ArrayLen -> e.copy(array = rAtom(e.array))
            is IrExpr.ArrayGet -> e.copy(array = rAtom(e.array), index = rAtom(e.index))
            is IrExpr.WrapNullable -> e.copy(value = rAtom(e.value))
            is IrExpr.IsNull -> e.copy(operand = rAtom(e.operand))
            is IrExpr.UnwrapNullable -> e.copy(operand = rAtom(e.operand))
            is IrExpr.FieldGet -> e.copy(target = rAtom(e.target))
            is IrExpr.ConstructStructVal -> e.copy(fieldValues = e.fieldValues.map(::rAtom))
            is IrExpr.AddrOfLocal -> e
            is IrExpr.LoadCell -> e.copy(cell = rAtom(e.cell))
            is IrExpr.StrUtf16Len -> e.copy(str = rAtom(e.str))
            is IrExpr.StrByteLen -> e.copy(str = rAtom(e.str))
            is IrExpr.StrEq -> e.copy(left = rAtom(e.left), right = rAtom(e.right))
            is IrExpr.SliceView -> e.copy(array = rAtom(e.array), length = rAtom(e.length))
        }

        fun rStmt(s: IrStmt): IrStmt = when (s) {
            is IrStmt.EvalTemp -> s.copy(expr = rExpr(s.expr))
            is IrStmt.AssignTemp -> s.copy(value = rAtom(s.value))
            is IrStmt.StoreLocal -> s.copy(value = rAtom(s.value))
            is IrStmt.StoreGlobal -> s.copy(value = rAtom(s.value))
            is IrStmt.AllocIntArray -> s
            is IrStmt.ArraySet -> s.copy(array = rAtom(s.array), index = rAtom(s.index), value = rAtom(s.value))
            is IrStmt.AllocStruct -> s.copy(fieldValues = s.fieldValues.map(::rAtom))
            is IrStmt.FieldSet -> s.copy(target = rAtom(s.target), value = rAtom(s.value))
            is IrStmt.StoreCell -> s.copy(cell = rAtom(s.cell), value = rAtom(s.value))
            is IrStmt.FormatString -> s.copy(parts = s.parts.map(::rAtom))
            is IrStmt.RegisterCallback -> s.copy(capturedAtoms = s.capturedAtoms.map(::rAtom))
            is IrStmt.DispatchCallback -> s
            is IrStmt.ClearCallback -> s
            is IrStmt.Call -> s.copy(args = s.args.map(::rAtom))
            is IrStmt.IntrinsicCall -> s.copy(args = s.args.map(::rAtom))
            is IrStmt.EnterReclaimScope -> s
            is IrStmt.ExitReclaimScope -> s
            is IrStmt.BeginBorrow -> s.copy(target = rAtom(s.target))
            is IrStmt.EndBorrow -> s
            is IrStmt.SurrenderValue -> s.copy(target = rAtom(s.target))
        }

        fun rTerm(t: IrTerminator): IrTerminator = when (t) {
            is IrTerminator.Goto -> t
            is IrTerminator.Branch -> t.copy(condition = rAtom(t.condition))
            is IrTerminator.Return -> t.copy(value = t.value?.let(::rAtom))
            is IrTerminator.Fault -> t
            is IrTerminator.Switch -> t.copy(subject = rAtom(t.subject))
        }

        val oldEntryId = fn.blocks.first().id
        val newEntryId = (fn.blocks.maxOf { it.id }) + 1
        val entryStmts = mutableListOf<IrStmt>()
        for ((pIdx, loc) in paramLocalByIdx) {
            val p = fn.params[pIdx]
            entryStmts += IrStmt.StoreLocal(loc.id, IrAtom.ParamRef(p.index, p.name, p.type), fn.span)
        }
        val newEntryBlock = IrBlock(
            id = newEntryId,
            label = "tailrec_entry",
            statements = entryStmts,
            terminator = IrTerminator.Goto(oldEntryId, fn.span),
        )

        val rewrittenBlocks = ArrayList<IrBlock>(fn.blocks.size + 1)
        rewrittenBlocks += newEntryBlock
        for (blk in fn.blocks) {
            val tailInfo = tailCallByBlock[blk.id]
            if (tailInfo != null) {
                val (tailIdx, postExits) = tailInfo
                val call = blk.statements[tailIdx] as IrStmt.Call
                val stmts = ArrayList<IrStmt>(tailIdx + paramLocalByIdx.size * 2 + postExits.size)
                for (i in 0 until tailIdx) {
                    stmts += rStmt(blk.statements[i])
                }
                // Evaluate/snapshot all next-iteration args into fresh temps BEFORE mutating any param local!
                val argTemps = ArrayList<Pair<IrLocal, IrAtom.TempRef>>(paramLocalByIdx.size)
                for ((pIdx, loc) in paramLocalByIdx) {
                    val rewrittenArg = rAtom(call.args[pIdx])
                    val tid = newTemps.size
                    newTemps += IrTempDecl(tid, loc.type)
                    stmts += IrStmt.AssignTemp(tid, loc.type, rewrittenArg, call.span)
                    argTemps += loc to IrAtom.TempRef(tid, loc.type)
                }
                for ((loc, tmpRef) in argTemps) {
                    stmts += IrStmt.StoreLocal(loc.id, tmpRef, call.span)
                }
                stmts += postExits
                rewrittenBlocks += IrBlock(
                    id = blk.id,
                    label = blk.label,
                    statements = stmts,
                    terminator = IrTerminator.Goto(oldEntryId, call.span),
                )
            } else {
                rewrittenBlocks += IrBlock(
                    id = blk.id,
                    label = blk.label,
                    statements = blk.statements.map(::rStmt),
                    terminator = rTerm(blk.terminator),
                )
            }
        }

        // Prune any blocks that became unreachable after tail-call rewriting.
        val rewById = rewrittenBlocks.associateBy { it.id }
        val reachable = LinkedHashSet<Int>()
        val q = ArrayDeque<Int>()
        reachable += newEntryId
        q.addLast(newEntryId)
        while (q.isNotEmpty()) {
            val bid = q.removeFirst()
            val blk = rewById[bid] ?: continue
            when (val t = blk.terminator) {
                is IrTerminator.Goto -> if (reachable.add(t.targetBlockId)) q.addLast(t.targetBlockId)
                is IrTerminator.Branch -> {
                    if (reachable.add(t.trueBlockId)) q.addLast(t.trueBlockId)
                    if (reachable.add(t.falseBlockId)) q.addLast(t.falseBlockId)
                }
                is IrTerminator.Switch -> {
                    for ((_, target) in t.cases) {
                        if (reachable.add(target)) q.addLast(target)
                    }
                    if (reachable.add(t.defaultBlockId)) q.addLast(t.defaultBlockId)
                }
                is IrTerminator.Return, is IrTerminator.Fault -> Unit
            }
        }
        val liveBlocks = rewrittenBlocks.filter { it.id in reachable }

        return fn.copy(
            locals = newLocals,
            temps = newTemps,
            blocks = liveBlocks,
        )
    }
}
