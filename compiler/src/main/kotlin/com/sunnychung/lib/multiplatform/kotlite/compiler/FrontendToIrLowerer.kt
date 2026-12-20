package com.sunnychung.lib.multiplatform.kotlite.compiler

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

/**
 * Strict fail-closed allowlist lowerer from `:interpreter`'s public versioned
 * [CheckedProgramGraphV1] into typed, CFG-based [IrModule] with explicit evaluation order.
 *
 * Consumes ONLY `com.sunnychung.lib.multiplatform.kotlite.tooling.v1.*` records.
 */
object FrontendToIrLowerer {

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
    )

    private data class DefaultEvalScope(
        val baseScopeDepth: Int,
        val calleeParamsByRef: Map<String, IrAtom>,
    )

    private enum class RangeKind { INCLUSIVE, EXCLUSIVE, DOWN_TO }

    fun lower(
        graph: CheckedProgramGraphV1,
        config: LoweringConfig = LoweringConfig(),
    ): IrModule = LowererSession(graph, config).run()

    private class LowererSession(
        private val graph: CheckedProgramGraphV1,
        private val config: LoweringConfig,
    ) {
        private val errors = mutableListOf<IrAllowlistError>()
        private val intrinsicsByName: Map<String, List<IntrinsicContract>> =
            config.intrinsics.groupBy { it.kotlinName }

        // M2: Key declarations by unique `transformedRefName` so same-package private declarations
        // across multiple files never collide, and disambiguate canonical IR IDs when needed.
        private val allFunctionsByRef: Map<String, CheckedFunctionV1> =
            graph.functions.associateBy { it.transformedRefName }
        private val uniqueFunctionsById: Map<String, CheckedFunctionV1>
        private val irIdByFnRef: Map<String, String>

        private val allPropertiesByRef: Map<String, CheckedPropertyV1> =
            graph.properties.associateBy { it.transformedRefName }
        private val uniquePropertiesById: Map<String, CheckedPropertyV1>
        private val irIdByPropRef: Map<String, String>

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
        }

        private val scalarConstantGlobals = HashMap<String, Int>()
        private val irGlobalsByRef = LinkedHashMap<String, IrGlobal>()
        private val loweredFunctions = mutableListOf<IrFunction>()
        private val prePruned = mutableListOf<IrSymbolDecision>()

        private val fallbackSpan: SourceSpan = graph.functions.firstOrNull()?.span
            ?: graph.properties.firstOrNull()?.span
            ?: graph.scriptStatements.firstOrNull()?.span
            ?: SourceSpan(file = "<module>", line = 1, col = 1, startOffset = 0, endOffset = 0)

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

            if (config.pruneUnreachableBeforeLowering) {
                val discovery = discoverGraphReachability(explicitEntry, synthesizeScriptEntry)
                activeFunctionRefs = discovery.reachableFunctionRefs
                activeGlobalRefs = discovery.reachableGlobalRefs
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
                    prePruned += IrSymbolDecision(
                        kind = IrSymbolKind.CLASS,
                        id = cls.id,
                        kotlinName = cls.name,
                        moduleId = cls.moduleId,
                        retained = false,
                        reason = "unreachable class excluded before lowering",
                    )
                }
            } else {
                for (cls in graph.classes) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-CLASS-UNSUPPORTED",
                        span = cls.span,
                        reason = "Classes and objects ('${cls.fqn}') are rejected in Phase 5",
                    )
                }
                activeFunctionRefs = graph.functions.mapTo(LinkedHashSet()) { it.transformedRefName }
                activeGlobalRefs = graph.properties.mapTo(LinkedHashSet()) { it.transformedRefName }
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

            // Pre-register active top-level globals.
            val globalPropsToLower = graph.properties.filter { it.transformedRefName in activeGlobalRefs }
            for (prop in globalPropsToLower) {
                if (prop.receiverType != null || prop.hasCustomAccessor || prop.hasDelegate) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-GLOBAL-UNSUPPORTED",
                        span = prop.span,
                        reason = "Top-level property '${prop.name}' with receiver, custom accessor, or delegate is rejected in Phase 5",
                    )
                    continue
                }
                val irType = lowerType(prop.type, prop.span, allowUnit = false, allowArray = synthesizeScriptEntry) ?: continue
                if (irType is IrType.IntArray) {
                    // Top-level IntArray in synthetic script mode stays a local inside synthesized main().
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

            // Validate and build function signatures first so forward calls resolve cleanly.
            val activeFunctions = graph.functions.filter { it.transformedRefName in activeFunctionRefs }
            val fnSignaturesByRef = LinkedHashMap<String, FunctionSig>()
            for (fn in activeFunctions) {
                val sig = lowerFunctionSignature(fn)
                if (sig != null) {
                    fnSignaturesByRef[fn.transformedRefName] = sig
                }
            }

            // Lower global initializers (constant literal -> constantInit; non-constant -> synthetic init function).
            val finalizedGlobals = mutableListOf<IrGlobal>()
            for (prop in globalPropsToLower) {
                val baseGlobal = irGlobalsByRef[prop.transformedRefName] ?: continue
                if (synthesizeScriptEntry) {
                    // In synthetic script entry mode, scriptStatements execute the initialization in source order.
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
                        fnSignaturesByRef = fnSignaturesByRef,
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

            // Lower all active user functions.
            for (fn in activeFunctions) {
                val sig = fnSignaturesByRef[fn.transformedRefName] ?: continue
                val body = fn.body
                if (body == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ABSTRACT-FN",
                        span = fn.span,
                        reason = "Function '${fn.name}' has no body",
                    )
                    continue
                }
                val builder = FunctionLowerer(
                    fnId = sig.irId,
                    kotlinName = fn.name,
                    moduleId = fn.moduleId,
                    packageName = fn.packageName,
                    params = sig.params,
                    returnType = sig.returnType,
                    isEntry = sig.irId == entryId,
                    isSyntheticInitializer = false,
                    fnSpan = fn.span,
                    fnSignaturesByRef = fnSignaturesByRef,
                )
                builder.lowerFunctionBody(body, fn.isExpressionBody)
                loweredFunctions += builder.build()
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
                    fnSignaturesByRef = fnSignaturesByRef,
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

            // Detect direct or mutual recursion right in the allowlist lowerer (fail closed).
            detectRecursion(loweredFunctions)

            if (errors.isNotEmpty()) {
                throw IrLoweringException(errors)
            }

            return IrModule(
                entryFunctionId = entryId,
                functions = loweredFunctions.toList(),
                globals = finalizedGlobals.toList(),
                intrinsics = config.intrinsics.toList(),
                noFloat = !config.allowFloatingPoint,
                prePrunedSymbols = prePruned.toList(),
            )
        }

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
            // H3: Fail closed if an entry function with the configured name exists but takes parameters.
            val parameterized = graph.functions.firstOrNull {
                it.name == config.entryFunctionName && it.receiverType == null
            }
            if (parameterized != null) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-ENTRY-PARAMS",
                    span = parameterized.span,
                    reason = "Entry function '${parameterized.name}' must take 0 parameters in Phase 5, got ${parameterized.parameters.size}",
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
        )

        private fun discoverGraphReachability(
            explicitEntry: CheckedFunctionV1?,
            synthesizeScriptEntry: Boolean,
        ): GraphReachability {
            val reachedFnRefs = LinkedHashSet<String>()
            val reachedGlobalRefs = LinkedHashSet<String>()
            val activeModules = LinkedHashSet<String>()
            val fnQueue = ArrayDeque<CheckedFunctionV1>()
            val propQueue = ArrayDeque<CheckedPropertyV1>()

            val scanner = object {
                fun enqueueFn(fn: CheckedFunctionV1) {
                    if (reachedFnRefs.add(fn.transformedRefName)) {
                        activeModules += fn.moduleId
                        fnQueue.addLast(fn)
                    }
                }

                fun enqueueFnByTarget(targetId: String?, refName: String?) {
                    val fn = refName?.let { allFunctionsByRef[it] }
                        ?: targetId?.let { uniqueFunctionsById[it] }
                        ?: return
                    enqueueFn(fn)
                }

                fun enqueueGlobal(prop: CheckedPropertyV1) {
                    if (reachedGlobalRefs.add(prop.transformedRefName)) {
                        activeModules += prop.moduleId
                        propQueue.addLast(prop)
                    }
                }

                fun enqueueGlobalByRef(refName: String) {
                    val prop = allPropertiesByRef[refName] ?: uniquePropertiesById[refName] ?: return
                    enqueueGlobal(prop)
                }

                fun enqueueImpureGlobalsInActiveModules() {
                    // H5: Never drop an unreferenced global in an active module whose initializer
                    // is not proven pure & fault-free.
                    for (prop in graph.properties) {
                        if (prop.moduleId in activeModules &&
                            prop.transformedRefName !in reachedGlobalRefs &&
                            !isProvenPureGlobalInit(prop)
                        ) {
                            enqueueGlobal(prop)
                        }
                    }
                }

                fun visitBlock(block: CheckedBlockV1?) {
                    block?.statements?.forEach(::visitStmt)
                }

                fun visitStmt(stmt: CheckedStmtV1) {
                    when (stmt) {
                        is CheckedVarDeclV1 -> visitExpr(stmt.initialValue)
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
                            enqueueFnByTarget(expr.targetId, expr.transformedRefName)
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
                            expr.parameters.forEach { visitExpr(it.defaultValue) }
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
                activeModules += "<script>"
                graph.scriptStatements.forEach { scanner.visitStmt(it) }
            }
            graph.entryExpression?.let { scanner.visitExpr(it) }
            scanner.enqueueImpureGlobalsInActiveModules()

            while (fnQueue.isNotEmpty() || propQueue.isNotEmpty()) {
                while (fnQueue.isNotEmpty()) {
                    val fn = fnQueue.removeFirst()
                    fn.parameters.forEach { scanner.visitExpr(it.defaultValue) }
                    scanner.visitBlock(fn.body)
                }
                while (propQueue.isNotEmpty()) {
                    val prop = propQueue.removeFirst()
                    scanner.visitExpr(prop.initialValue)
                }
                scanner.enqueueImpureGlobalsInActiveModules()
            }
            return GraphReachability(reachedFnRefs, reachedGlobalRefs)
        }

        private data class FunctionSig(
            val irId: String,
            val checked: CheckedFunctionV1,
            val params: List<IrParam>,
            val returnType: IrType,
        )

        private fun lowerFunctionSignature(fn: CheckedFunctionV1): FunctionSig? {
            if (fn.receiverType != null) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-EXT-FN",
                    span = fn.span,
                    reason = "Extension function '${fn.name}' is rejected in Phase 5",
                )
                return null
            }
            if (fn.typeParameters.isNotEmpty()) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-GENERIC-FN",
                    span = fn.span,
                    reason = "Generic function '${fn.name}' is rejected in Phase 5",
                )
                return null
            }
            val irParams = mutableListOf<IrParam>()
            for ((idx, p) in fn.parameters.withIndex()) {
                if (p.isVararg) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-VARARG",
                        span = p.span,
                        reason = "Vararg parameter '${p.name}' is rejected in Phase 5",
                    )
                    return null
                }
                val pType = lowerType(p.type, p.span, allowUnit = false, allowArray = true) ?: return null
                irParams += IrParam(
                    index = idx,
                    name = p.name,
                    refName = p.transformedRefName,
                    type = pType,
                    span = p.span,
                )
            }
            val retType = lowerType(fn.returnType, fn.span, allowUnit = true, allowArray = false) ?: return null
            val irId = irIdByFnRef.getValue(fn.transformedRefName)
            return FunctionSig(irId, fn, irParams, retType)
        }

        private fun lowerType(
            type: CheckedTypeV1,
            span: SourceSpan,
            allowUnit: Boolean,
            allowArray: Boolean,
        ): IrType? {
            if (type.isNullable) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-NULLABLE",
                    span = span,
                    reason = "Nullable type '${type.descriptiveName()}' is rejected in Phase 5",
                )
                return null
            }
            if (type.isFunctionType) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-FUNCTION-TYPE",
                    span = span,
                    reason = "Function/lambda type '${type.descriptiveName()}' is rejected in Phase 5",
                )
                return null
            }
            if (type.arguments.isNotEmpty()) {
                errors += IrAllowlistError(
                    code = "KOTL-IR-GENERIC-TYPE",
                    span = span,
                    reason = "Generic type '${type.descriptiveName()}' is rejected in Phase 5",
                )
                return null
            }
            return when (type.name) {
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
                        reason = "Type 'Unit' is not allowed as a value/parameter/variable type in Phase 5",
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
                "Float", "Double" -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NO-FLOAT",
                        span = span,
                        reason = "Floating-point type '${type.name}' is rejected under no-float profile",
                    )
                    null
                }
                else -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-DISALLOWED-TYPE",
                        span = span,
                        reason = "Type '${type.descriptiveName()}' is outside the Phase 5 allowlist",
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
                            reason = "Direct or mutual recursion is rejected in Phase 5: $cycle",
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
            private val fnSignaturesByRef: Map<String, FunctionSig>,
        ) {
            private val locals = mutableListOf<IrLocal>()
            private val temps = mutableListOf<IrTempDecl>()
            private val arraySlots = mutableListOf<IrArraySlot>()
            private val finishedBlocks = mutableListOf<IrBlock>()

            private var nextBlockId = 0
            private var currentBlockId = -1
            private var currentBlockLabel = "entry"
            private var currentStmts = mutableListOf<IrStmt>()
            private var blockOpen = false

            // Lexical scope stack for local variables (keyed strictly by transformedRefName!).
            private val scopeStack = ArrayDeque<LinkedHashMap<String, IrLocal>>()
            private val paramsByRef: Map<String, IrParam> = params.associateBy { it.refName }
            // C1: Isolated scope stack active while lowering callee default parameter expressions.
            private val defaultEvalStack = ArrayDeque<DefaultEvalScope>()

            private val loopStack = ArrayDeque<LoopTarget>()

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
                return local
            }

            // C1 & C2: Resolve local strictly by `transformedRefName` within the active lexical
            // boundary (never crossing into caller locals while evaluating a callee default!).
            private fun resolveLocalByRef(refName: String): IrLocal? {
                val minDepth = defaultEvalStack.lastOrNull()?.baseScopeDepth ?: 0
                for (i in scopeStack.size - 1 downTo minDepth) {
                    scopeStack[i][refName]?.let { return it }
                }
                return null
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
                // Prune unreachable CFG blocks within the function (e.g. dead fallthroughs after return/break).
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
                        // H6: Unconditionally lower statement-position `if`/`when` as statements
                        // even when branches have mixed types (e.g. `Int` and `Unit` -> `Any`).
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
                val irType = if (decl.type.name == "<Unknown>" && initExpr != null) {
                    lowerType(initExpr.type, decl.span, allowUnit = false, allowArray = true)
                } else {
                    lowerType(decl.type, decl.span, allowUnit = false, allowArray = true)
                } ?: return

                // C3: Fail closed on mutable `var` IntArray locals in Phase 5 to prevent loop-slot aliasing.
                if (irType is IrType.IntArray && decl.isMutable) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ARRAY-REASSIGN",
                        span = decl.span,
                        reason = "Mutable 'var' local of type IntArray ('${decl.name}') is rejected in Phase 5 to prevent loop-slot aliasing across iterations",
                    )
                    return
                }

                // In synthetic script entry mode, top-level scalar declarations map directly to globals.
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
                val effectiveType = if (irType is IrType.IntArray && initVal.type is IrType.IntArray) {
                    initVal.type
                } else {
                    irType
                }
                val local = declareLocal(decl.name, decl.transformedRefName, effectiveType, decl.isMutable, decl.span)
                emitStmt(IrStmt.StoreLocal(local.id, initVal, decl.span))
            }

            private fun lowerAssign(assign: CheckedAssignV1) {
                if (assign.wholeCall != null || assign.preAssignCall != null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-OVERLOADED-ASSIGN",
                        span = assign.span,
                        reason = "Operator-overloaded assignment '${assign.operator}' is rejected in Phase 5",
                    )
                    return
                }
                val op = assign.operator
                when (val target = assign.target) {
                    is CheckedVarRefV1 -> {
                        if (target.isPropertyOfThis) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-THIS-PROP",
                                span = target.span,
                                reason = "Member property assignment '${target.name}' is rejected in Phase 5",
                            )
                            return
                        }
                        // C2: Resolve strictly by transformedRefName (locals -> globals).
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
                        // C3: Never allow reassigning an IntArray reference.
                        if (targetType is IrType.IntArray) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-ARRAY-REASSIGN",
                                span = assign.span,
                                reason = "Reassigning IntArray variable '${target.name}' is rejected in Phase 5",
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
                    is CheckedIndexOpV1 -> {
                        if (target.indices.size != 1) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-MULTI-INDEX",
                                span = target.span,
                                reason = "Multi-dimensional indexing is rejected in Phase 5",
                            )
                            return
                        }
                        val arrAtom = lowerExpr(target.subject) ?: return
                        if (arrAtom.type !is IrType.IntArray) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-INDEX-TARGET",
                                span = target.span,
                                reason = "Indexed assignment is only supported on IntArray in Phase 5, got ${arrAtom.type.displayName}",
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
                            reason = "Unsupported assignment target in Phase 5",
                        )
                    }
                }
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
                if (ret.label.isNotEmpty() && ret.label != kotlinName) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-LABELED-RETURN",
                        span = ret.span,
                        reason = "Labeled non-local return '@${ret.label}' is rejected in Phase 5",
                    )
                    return
                }
                if (returnType === IrType.UNIT || returnType === IrType.VOID) {
                    val retVal = ret.value
                    if (retVal != null) {
                        lowerExpr(retVal)
                    }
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
                    terminate(IrTerminator.Return(atom, ret.span))
                }
            }

            private fun resolveLoop(label: String, span: SourceSpan, kind: String): LoopTarget? {
                if (loopStack.isEmpty()) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-LOOP-CONTROL",
                        span = span,
                        reason = "'$kind' outside of loop",
                    )
                    return null
                }
                if (label.isEmpty()) return loopStack.last()
                for (i in loopStack.size - 1 downTo 0) {
                    if (loopStack[i].label == label) return loopStack[i]
                }
                errors += IrAllowlistError(
                    code = "KOTL-IR-LOOP-LABEL",
                    span = span,
                    reason = "Unknown loop label '@$label' for '$kind'",
                )
                return null
            }

            private fun lowerBreak(brk: CheckedBreakV1) {
                val loop = resolveLoop(brk.label, brk.span, "break") ?: return
                terminate(IrTerminator.Goto(loop.breakBlockId, brk.span))
            }

            private fun lowerContinue(cont: CheckedContinueV1) {
                val loop = resolveLoop(cont.label, cont.span, "continue") ?: return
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
                loopStack.addLast(LoopTarget(stmt.label, continueBlockId = headerId, breakBlockId = exitId))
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
                loopStack.addLast(LoopTarget(stmt.label, continueBlockId = condId, breakBlockId = exitId))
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
                    errors += IrAllowlistError(
                        code = "KOTL-IR-FOR-DESTRUCTURE",
                        span = stmt.span,
                        reason = "Destructuring for-loop variables are rejected in Phase 5",
                    )
                    return
                }
                val loopVar = stmt.variables.single()
                val subject = stmt.subject

                // 1. Check `arr.indices` -> `0 until arr.size`
                if (subject is CheckedNavigationV1 && subject.operator == "." && subject.memberName == "indices") {
                    val arrAtom = lowerExpr(subject.subject) ?: return
                    if (arrAtom.type !is IrType.IntArray) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-FOR-SUBJECT",
                            span = subject.span,
                            reason = "'.indices' for-loop is only supported on IntArray in Phase 5",
                        )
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

                // 2. Check range forms: `a..b`, `a..<b`, `a until b`, `a downTo b`, `a.rangeTo(b)`, `a.until(b)`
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

                // 3. Direct element iteration over `IntArray`: `for (x in arr)`
                if (subject.type.name == "IntArray" && !subject.type.isNullable) {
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
                    loopStack.addLast(LoopTarget(stmt.label, continueBlockId = stepId, breakBlockId = exitId))
                    try {
                        val elem = evalTemp(IrExpr.ArrayGet(arrAtom, idxVal, loopVar.span))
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
                    reason = "For-loop subject of type '${subject.type.descriptiveName()}' is rejected in Phase 5 (allowed: a..b, a until b, a..<b, a downTo b, arr.indices, IntArray)",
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
                            loopStack.addLast(LoopTarget(label, continueBlockId = stepId, breakBlockId = exitId))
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
                            loopStack.addLast(LoopTarget(label, continueBlockId = stepId, breakBlockId = exitId))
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
                    ?: lowerType(expr.type, expr.span, allowUnit = true, allowArray = true)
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
                    ?: lowerType(expr.type, expr.span, allowUnit = true, allowArray = true)
                    ?: return null
                if (resType === IrType.UNIT || resType === IrType.VOID) {
                    lowerWhenImpl(expr, resultType = null)
                    return IrAtom.ConstUnit
                }
                return lowerWhenImpl(expr, resultType = resType)
            }

            private fun lowerWhenImpl(expr: CheckedWhenV1, resultType: IrType?): IrAtom? {
                scopeStack.addLast(LinkedHashMap())
                try {
                    val subjectAtom = expr.subjectExpr?.let { subExpr ->
                        val atom = lowerExpr(subExpr) ?: return null
                        if (!atom.type.isScalarValue()) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-WHEN-SUBJECT",
                                span = subExpr.span,
                                reason = "'when' subject must be a scalar value in Phase 5, got ${atom.type.displayName}",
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
                            // M3: Strictly require Regular scalar conditions with zero hidden convention calls.
                            if (cond.testKind != "Regular" || cond.call != null) {
                                errors += IrAllowlistError(
                                    code = "KOTL-IR-WHEN-COND",
                                    span = cond.span,
                                    reason = "'when' condition kind '${cond.testKind}' (call=${cond.call?.targetId}) is rejected in Phase 5 (only Regular scalar comparisons and else allowed)",
                                )
                                return null
                            }
                            val condExpr = cond.expression ?: continue
                            val matchAtom: IrAtom = if (subjectAtom != null) {
                                // H4: Coerce only integer literals (never arbitrary Int expressions) to Long.
                                val rhs = lowerExprWithCoercion(condExpr, subjectAtom.type) ?: return null
                                if (subjectAtom.type != rhs.type) {
                                    errors += IrAllowlistError(
                                        code = "KOTL-IR-WHEN-TYPE",
                                        span = cond.span,
                                        reason = "'when' condition type ${rhs.type.displayName} does not match subject type ${subjectAtom.type.displayName}",
                                    )
                                    return null
                                }
                                val cmp = evalTemp(IrExpr.Binary(IrBinaryOp.EQ, subjectAtom, rhs, IrType.BOOL, cond.span))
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
                // H4: Strictly coerce ONLY compile-time integer literals (not arbitrary expressions).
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
                val atom = when (expr) {
                    is CheckedIfV1 -> lowerIfExpr(expr, expectedType)
                    is CheckedWhenV1 -> lowerWhenExpr(expr, expectedType)
                    else -> lowerExpr(expr)
                } ?: return null
                return ensureExactOrAssignable(atom, expectedType, expr.span)
            }

            private fun ensureExactOrAssignable(atom: IrAtom, expectedType: IrType, span: SourceSpan): IrAtom {
                if (atom.type.isAssignableTo(expectedType)) return atom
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
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NO-FLOAT",
                        span = expr.span,
                        reason = "Float literal '${expr.value}f' is rejected under no-float profile",
                    )
                    null
                }
                is CheckedDoubleLiteralV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NO-FLOAT",
                        span = expr.span,
                        reason = "Double literal '${expr.value}' is rejected under no-float profile",
                    )
                    null
                }
                is CheckedCharLiteralV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-CHAR-UNSUPPORTED",
                        span = expr.span,
                        reason = "Char literals are outside the Phase 5 allowlist",
                    )
                    null
                }
                is CheckedStringLiteralV1, is CheckedStringTemplateV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-STRING-UNSUPPORTED",
                        span = expr.span,
                        reason = "Strings and string templates are rejected in Phase 5",
                    )
                    null
                }
                is CheckedNullLiteralV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NULL-UNSUPPORTED",
                        span = expr.span,
                        reason = "Null literals and nullable references are rejected in Phase 5",
                    )
                    null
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
                is CheckedLambdaV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-LAMBDA-UNSUPPORTED",
                        span = expr.span,
                        reason = "Lambdas and closures are rejected in Phase 5",
                    )
                    null
                }
                is CheckedThrowV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-THROW-UNSUPPORTED",
                        span = expr.span,
                        reason = "'throw' is rejected in Phase 5",
                    )
                    null
                }
                is CheckedTryV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-TRY-UNSUPPORTED",
                        span = expr.span,
                        reason = "'try'/'catch'/'finally' is rejected in Phase 5",
                    )
                    null
                }
                is CheckedElvisV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ELVIS-UNSUPPORTED",
                        span = expr.span,
                        reason = "Elvis operator '?:' (nullable) is rejected in Phase 5",
                    )
                    null
                }
                is CheckedAsOpV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-CAST-UNSUPPORTED",
                        span = expr.span,
                        reason = "Dynamic cast '${if (expr.isSafe) "as?" else "as"}' is rejected in Phase 5",
                    )
                    null
                }
                is CheckedUnsupportedExprV1 -> {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-UNSUPPORTED-EXPR",
                        span = expr.span,
                        reason = "Unsupported expression '${expr.nodeKind}': ${expr.detail}",
                    )
                    null
                }
            }

            // C1 & C2: Strict `transformedRefName` resolution across tiers with isolated default-arg scope.
            private fun lowerVarRef(ref: CheckedVarRefV1): IrAtom? {
                if (ref.isPropertyOfThis) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-THIS-PROP",
                        span = ref.span,
                        reason = "Member property reference '${ref.name}' is rejected in Phase 5",
                    )
                    return null
                }
                resolveLocalByRef(ref.transformedRefName)?.let { local ->
                    val atom = IrAtom.LocalRef(local.id, local.name, local.type)
                    return if (local.isMutable) evalTemp(IrExpr.Atom(atom, ref.span)) else atom
                }
                val activeDefault = defaultEvalStack.lastOrNull()
                if (activeDefault != null) {
                    activeDefault.calleeParamsByRef[ref.transformedRefName]?.let { return it }
                } else {
                    paramsByRef[ref.transformedRefName]?.let { p ->
                        return IrAtom.ParamRef(p.index, p.name, p.type)
                    }
                }
                irGlobalsByRef[ref.transformedRefName]?.let { g ->
                    val atom = IrAtom.GlobalRef(g.id, g.type)
                    return if (g.isMutable) evalTemp(IrExpr.Atom(atom, ref.span)) else atom
                }
                errors += IrAllowlistError(
                    code = "KOTL-IR-UNRESOLVED-VAR",
                    span = ref.span,
                    reason = "Unresolved variable reference '${ref.name}' (ref='${ref.transformedRefName}')",
                )
                return null
            }

            private fun lowerUnary(expr: CheckedUnaryOpV1): IrAtom? {
                if (expr.operatorCall != null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-UNARY-OVERLOAD",
                        span = expr.span,
                        reason = "Operator-overloaded unary '${expr.operator}' is rejected in Phase 5",
                    )
                    return null
                }
                when (expr.operator) {
                    "!!" -> {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-NULL-ASSERT",
                            span = expr.span,
                            reason = "Non-null assertion '!!' is rejected in Phase 5",
                        )
                        return null
                    }
                    "+" -> {
                        val operand = lowerExpr(expr.operand) ?: return null
                        if (!operand.type.isSignedInt()) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-UNARY-TYPE",
                                span = expr.span,
                                reason = "Unary '+' requires signed integer, got ${operand.type.displayName}",
                            )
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
                            errors += IrAllowlistError(
                                code = "KOTL-IR-UNARY-TYPE",
                                span = expr.span,
                                reason = "Unary '-' requires signed integer, got ${operand.type.displayName}",
                            )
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
                        errors += IrAllowlistError(
                            code = "KOTL-IR-UNARY-OP",
                            span = expr.span,
                            reason = "Unsupported unary operator '${expr.operator}'",
                        )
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
                        errors += IrAllowlistError(
                            code = "KOTL-IR-INCDEC-TYPE",
                            span = span,
                            reason = "Increment/decrement requires integer type, got ${t.displayName}",
                        )
                        null
                    }
                }

                return when (operand) {
                    is CheckedVarRefV1 -> {
                        // C2: Strictly resolve by transformedRefName (locals -> globals).
                        val local = resolveLocalByRef(operand.transformedRefName)
                        val global = if (local == null) irGlobalsByRef[operand.transformedRefName] else null
                        if (local == null && global == null) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-INCDEC-TARGET",
                                span = span,
                                reason = "Unresolved inc/dec target '${operand.name}' (ref='${operand.transformedRefName}')",
                            )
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
                    is CheckedIndexOpV1 -> {
                        if (operand.indices.size != 1) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-MULTI-INDEX",
                                span = span,
                                reason = "Multi-dimensional indexed inc/dec is rejected in Phase 5",
                            )
                            return null
                        }
                        val arrAtom = lowerExpr(operand.subject) ?: return null
                        if (arrAtom.type !is IrType.IntArray) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-INCDEC-TARGET",
                                span = span,
                                reason = "Indexed inc/dec is only supported on IntArray",
                            )
                            return null
                        }
                        val idxAtom = lowerExprWithCoercion(operand.indices[0], IrType.I32) ?: return null
                        val oldAtom = evalTemp(IrExpr.ArrayGet(arrAtom, idxAtom, span))
                        val newAtom = evalTemp(IrExpr.Binary(op, oldAtom, IrAtom.ConstI32(1), IrType.I32, span))
                        emitStmt(IrStmt.ArraySet(arrAtom, idxAtom, newAtom, span))
                        if (isPre) newAtom else oldAtom
                    }
                    else -> {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-INCDEC-TARGET",
                            span = span,
                            reason = "Unsupported inc/dec target",
                        )
                        null
                    }
                }
            }

            private fun lowerBinary(expr: CheckedBinaryOpV1): IrAtom? {
                if (expr.operator == "&&") return lowerShortCircuitAnd(expr)
                if (expr.operator == "||") return lowerShortCircuitOr(expr)

                if (expr.operator == "===" || expr.operator == "!==") {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-REF-EQ",
                        span = expr.span,
                        reason = "Referential equality '${expr.operator}' is rejected in Phase 5",
                    )
                    return null
                }

                if (expr.operatorCall != null) {
                    val call = expr.operatorCall!!
                    val isPrimitiveBuiltinCompare =
                        expr.operator in setOf("<", "<=", ">", ">=") &&
                            call.functionName == "compareTo" &&
                            call.transformedRefName !in allFunctionsByRef &&
                            call.ownerTypeName in setOf("Int", "Long", "UInt", "ULong")
                    if (!isPrimitiveBuiltinCompare) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-BINARY-OVERLOAD",
                            span = expr.span,
                            reason = "Operator-overloaded binary '${expr.operator}' (${call.targetId}) is rejected in Phase 5",
                        )
                        return null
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
                    "==", "!=" -> {
                        // H4: Require identical scalar types for `==`/`!=` (prevents silent Int==Long divergence).
                        val binOp = if (expr.operator == "==") IrBinaryOp.EQ else IrBinaryOp.NE
                        if (left.type == right.type && left.type.isScalarValue()) {
                            evalTemp(IrExpr.Binary(binOp, left, right, IrType.BOOL, expr.span))
                        } else {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-BINARY-TYPES",
                                span = expr.span,
                                reason = "Equality '${expr.operator}' requires identical scalar types in Phase 5, got (${left.type.displayName}, ${right.type.displayName})",
                            )
                            null
                        }
                    }
                    else -> {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-BINARY-OP",
                            span = expr.span,
                            reason = "Binary operator '${expr.operator}' is rejected in Phase 5",
                        )
                        null
                    }
                }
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
                errors += IrAllowlistError(
                    code = "KOTL-IR-BINARY-TYPES",
                    span = span,
                    reason = "Incompatible binary operand types (${lt.displayName}, ${rt.displayName}) in Phase 5",
                )
                return null
            }

            private fun lowerInfix(expr: CheckedInfixOpV1): IrAtom? {
                val rightExpr = expr.right
                if (rightExpr == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-INFIX-UNSUPPORTED",
                        span = expr.span,
                        reason = "Infix type test '${expr.name}' is rejected in Phase 5",
                    )
                    return null
                }
                // M3: Strictly allow built-in primitive bitwise/shift ops ONLY (reject user infix overloads!).
                val resolvedCall = expr.call
                if (resolvedCall != null) {
                    val isAllowlistedBuiltin =
                        resolvedCall.transformedRefName !in allFunctionsByRef &&
                            resolvedCall.targetId in ALLOWED_BUILTIN_BITWISE_API_IDS
                    if (!isAllowlistedBuiltin) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-INFIX-OVERLOAD",
                            span = expr.span,
                            reason = "Overloaded infix call '${expr.name}' (target=${resolvedCall.targetId}) is rejected in Phase 5",
                        )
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
                        errors += IrAllowlistError(
                            code = "KOTL-IR-INFIX-UNSUPPORTED",
                            span = span,
                            reason = "Infix operation '$opName' is outside the Phase 5 allowlist",
                        )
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
                            errors += IrAllowlistError(
                                code = "KOTL-IR-SHIFT-TYPE",
                                span = span,
                                reason = "Shift '$opName' requires (integer, Int), got (${left.type.displayName}, ${right.type.displayName})",
                            )
                            return null
                        }
                    }
                    IrBinaryOp.USHR -> {
                        if (!left.type.isSignedInt() || right.type !== IrType.I32) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-SHIFT-TYPE",
                                span = span,
                                reason = "'ushr' requires (Int|Long, Int), got (${left.type.displayName}, ${right.type.displayName})",
                            )
                            return null
                        }
                    }
                    IrBinaryOp.BIT_AND, IrBinaryOp.BIT_OR, IrBinaryOp.BIT_XOR -> {
                        if ((!left.type.isInteger() && left.type !== IrType.BOOL) || left.type != right.type) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-BITWISE-TYPE",
                                span = span,
                                reason = "Bitwise '$opName' requires matching integer/Boolean types, got (${left.type.displayName}, ${right.type.displayName})",
                            )
                            return null
                        }
                    }
                    else -> return null
                }
                return evalTemp(IrExpr.Binary(binOp, left, right, left.type, span))
            }

            private fun lowerIndexGet(expr: CheckedIndexOpV1): IrAtom? {
                if (expr.indices.size != 1) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-MULTI-INDEX",
                        span = expr.span,
                        reason = "Multi-dimensional indexing is rejected in Phase 5",
                    )
                    return null
                }
                val arrAtom = lowerExpr(expr.subject) ?: return null
                if (arrAtom.type !is IrType.IntArray) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-INDEX-SUBJECT",
                        span = expr.span,
                        reason = "Indexed read is only supported on IntArray in Phase 5, got ${arrAtom.type.displayName}",
                    )
                    return null
                }
                val idxAtom = lowerExprWithCoercion(expr.indices[0], IrType.I32) ?: return null
                return evalTemp(IrExpr.ArrayGet(arrAtom, idxAtom, expr.span))
            }

            private fun lowerNavigation(nav: CheckedNavigationV1): IrAtom? {
                if (nav.operator != ".") {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-SAFE-NAV",
                        span = nav.span,
                        reason = "Safe navigation '${nav.operator}' is rejected in Phase 5",
                    )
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
                if (subjAtom.type is IrType.IntArray) {
                    return when (nav.memberName) {
                        "size" -> evalTemp(IrExpr.ArrayLen(subjAtom, nav.span))
                        "lastIndex" -> {
                            val len = evalTemp(IrExpr.ArrayLen(subjAtom, nav.span))
                            evalTemp(IrExpr.Binary(IrBinaryOp.SUB, len, IrAtom.ConstI32(1), IrType.I32, nav.span))
                        }
                        else -> {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-DISALLOWED-PROP",
                                span = nav.span,
                                reason = "IntArray property '.${nav.memberName}' is outside the Phase 5 allowlist",
                            )
                            null
                        }
                    }
                }
                errors += IrAllowlistError(
                    code = "KOTL-IR-DISALLOWED-NAV",
                    span = nav.span,
                    reason = "Member access '.${nav.memberName}' on ${subjAtom.type.displayName} is rejected in Phase 5",
                )
                return null
            }

            private fun lowerCall(call: CheckedCallV1): IrAtom? {
                if (call.safeCall) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-SAFE-CALL",
                        span = call.span,
                        reason = "Safe call '?.${call.functionName}' is rejected in Phase 5",
                    )
                    return null
                }
                if (call.typeArguments.isNotEmpty()) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-GENERIC-CALL",
                        span = call.span,
                        reason = "Generic call '${call.functionName}<...>' is rejected in Phase 5",
                    )
                    return null
                }

                // 1. Fixed-capacity `IntArray(constSize)` allocation
                if (call.receiver == null && call.functionName == "IntArray" && call.type.name == "IntArray" && !call.type.isNullable) {
                    return lowerIntArrayAlloc(call)
                }

                // 2. Primitive / IntArray allowlisted receiver methods
                val recv = call.receiver
                if (recv != null) {
                    return lowerReceiverBuiltinCall(call, recv)
                }

                // 3. Direct static call to user function in the checked program graph (M2: refName first!)
                val userSig = call.transformedRefName?.let { fnSignaturesByRef[it] }
                    ?: call.targetId?.let { uniqueFunctionsById[it]?.transformedRefName }?.let { fnSignaturesByRef[it] }
                if (userSig != null) {
                    return lowerUserFunctionCall(call, userSig)
                }

                // 4. Direct static call to an allowlisted board/host intrinsic
                val matchingIntrinsics = intrinsicsByName[call.functionName].orEmpty()
                if (matchingIntrinsics.isNotEmpty()) {
                    return lowerIntrinsicCall(call, matchingIntrinsics)
                }

                // 5. Fail closed for everything else
                errors += IrAllowlistError(
                    code = "KOTL-IR-DISALLOWED-CALL",
                    span = call.span,
                    reason = "Call '${call.functionName}' (target=${call.targetId}, kind=${call.calleeKind}) is unresolved or outside the Phase 5 allowlist",
                )
                return null
            }

            private fun lowerIntArrayAlloc(call: CheckedCallV1): IrAtom? {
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
                    errors += IrAllowlistError(
                        code = "KOTL-IR-CALL-ARG",
                        span = arg.span,
                        reason = "Unknown named argument '${arg.name}' for IntArray(size)",
                    )
                    return null
                }
                val sizeArg = arg.value
                val constLen = evalConstIntOrNull(sizeArg)
                if (constLen == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-DYNAMIC-ARRAY-SIZE",
                        span = sizeArg.span,
                        reason = "Dynamic/non-constant IntArray size is rejected in Phase 5; capacity must be a compile-time constant",
                    )
                    return null
                }
                if (constLen < 0) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-NEGATIVE-ARRAY-SIZE",
                        span = sizeArg.span,
                        reason = "IntArray size cannot be negative: $constLen",
                    )
                    return null
                }
                if (constLen > config.maxStaticArrayLength) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-ARRAY-TOO-LARGE",
                        span = sizeArg.span,
                        reason = "IntArray size $constLen exceeds Phase 5 static capacity limit ${config.maxStaticArrayLength}",
                    )
                    return null
                }
                val slotId = arraySlots.size
                arraySlots += IrArraySlot(slotId, constLen, call.span)
                val arrType = IrType.IntArray(fixedLength = constLen)
                val destTempId = newTemp(arrType)
                emitStmt(IrStmt.AllocIntArray(slotId, constLen, destTempId, call.span))
                return IrAtom.TempRef(destTempId, arrType)
            }

            private fun lowerReceiverBuiltinCall(call: CheckedCallV1, recv: CheckedExprV1): IrAtom? {
                // M3: Never silently treat a user-declared extension function as a primitive builtin.
                if (call.transformedRefName != null && call.transformedRefName in allFunctionsByRef) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-DISALLOWED-MEMBER-CALL",
                        span = call.span,
                        reason = "User extension call '${call.functionName}' is rejected in Phase 5",
                    )
                    return null
                }

                // Bitwise/shift dot-calls: `a.shl(b)`, `a.shr(b)`, `a.ushr(b)`, `a.and(b)`, `a.or(b)`, `a.xor(b)`
                if (call.functionName in setOf("shl", "shr", "ushr", "and", "or", "xor") && call.arguments.size == 1) {
                    if (call.targetId != null && call.targetId !in ALLOWED_BUILTIN_BITWISE_API_IDS) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-DISALLOWED-MEMBER-CALL",
                            span = call.span,
                            reason = "Call '${call.functionName}' (target=${call.targetId}) is outside the Phase 5 allowlist",
                        )
                        return null
                    }
                    val expectedParamName = if (call.functionName in setOf("shl", "shr", "ushr")) "bitCount" else "other"
                    val arg = call.arguments[0]
                    if (arg.name != null && arg.name != expectedParamName) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-CALL-ARG",
                            span = arg.span,
                            reason = "Unknown named argument '${arg.name}' for '${call.functionName}' (expected '$expectedParamName')",
                        )
                        return null
                    }
                    return lowerBitwiseOrShift(call.functionName, recv, arg.value, call.span)
                }

                // `a.inv()`
                if (call.functionName == "inv" && call.arguments.isEmpty()) {
                    val operand = lowerExpr(recv) ?: return null
                    if (!operand.type.isInteger()) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-INV-TYPE",
                            span = call.span,
                            reason = "'inv()' requires integer receiver, got ${operand.type.displayName}",
                        )
                        return null
                    }
                    return evalTemp(IrExpr.Unary(IrUnaryOp.BIT_INV, operand, operand.type, call.span))
                }

                // Numeric conversions between allowed integer types: toInt, toLong, toUInt, toULong
                if (call.arguments.isEmpty()) {
                    val targetType = when (call.functionName) {
                        "toInt" -> IrType.I32
                        "toLong" -> IrType.I64
                        "toUInt" -> IrType.U32
                        "toULong" -> IrType.U64
                        "toFloat", "toDouble" -> {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-NO-FLOAT",
                                span = call.span,
                                reason = "Floating-point conversion '${call.functionName}()' is rejected under no-float profile",
                            )
                            return null
                        }
                        else -> null
                    }
                    if (targetType != null) {
                        val operand = lowerExpr(recv) ?: return null
                        if (!operand.type.isInteger()) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-CONV-TYPE",
                                span = call.span,
                                reason = "Conversion '${call.functionName}()' requires integer receiver, got ${operand.type.displayName}",
                            )
                            return null
                        }
                        return if (operand.type == targetType) operand else evalTemp(IrExpr.Cast(operand, targetType, call.span))
                    }
                }

                // C5: IntArray.get(index) and IntArray.set(index, value) with full named-arg support & left-to-right eval!
                if (recv.type.name == "IntArray" && !recv.type.isNullable) {
                    if (call.functionName == "get" && call.arguments.size == 1) {
                        val arrAtom = lowerExpr(recv) ?: return null
                        val ordered = lowerNamedOrPositionalArgs(
                            args = call.arguments,
                            paramNames = listOf("index"),
                            paramTypes = listOf(IrType.I32),
                            callName = "IntArray.get",
                            span = call.span,
                        ) ?: return null
                        return evalTemp(IrExpr.ArrayGet(arrAtom, ordered[0]!!, call.span))
                    }
                    if (call.functionName == "set" && call.arguments.size == 2) {
                        val arrAtom = lowerExpr(recv) ?: return null
                        val ordered = lowerNamedOrPositionalArgs(
                            args = call.arguments,
                            paramNames = listOf("index", "value"),
                            paramTypes = listOf(IrType.I32, IrType.I32),
                            callName = "IntArray.set",
                            span = call.span,
                        ) ?: return null
                        emitStmt(IrStmt.ArraySet(arrAtom, ordered[0]!!, ordered[1]!!, call.span))
                        return IrAtom.ConstUnit
                    }
                }

                errors += IrAllowlistError(
                    code = "KOTL-IR-DISALLOWED-MEMBER-CALL",
                    span = call.span,
                    reason = "Member/extension call '${call.functionName}' on '${recv.type.descriptiveName()}' is rejected in Phase 5",
                )
                return null
            }

            /**
             * C5: Evaluates arguments strictly in source left-to-right order, mapping named arguments
             * by [paramNames] and rejecting unknown/duplicate/missing arguments fail-closed.
             */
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
                        errors += IrAllowlistError(
                            code = "KOTL-IR-CALL-ARG",
                            span = arg.span,
                            reason = "Invalid or unknown argument '${arg.name ?: "#${arg.index}"}' for '$callName'",
                        )
                        return null
                    }
                    if (evaluated[paramIdx] != null) {
                        errors += IrAllowlistError(
                            code = "KOTL-IR-CALL-ARG",
                            span = arg.span,
                            reason = "Duplicate argument for parameter '${paramNames[paramIdx]}' in call to '$callName'",
                        )
                        return null
                    }
                    val loweredArg = lowerExprWithCoercion(arg.value, paramTypes[paramIdx]) ?: return null
                    evaluated[paramIdx] = loweredArg
                }
                if (!allowMissing) {
                    for (i in evaluated.indices) {
                        if (evaluated[i] == null) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-MISSING-ARG",
                                span = span,
                                reason = "Missing argument '${paramNames[i]}' in call to '$callName'",
                            )
                            return null
                        }
                    }
                }
                return evaluated
            }

            private fun lowerUserFunctionCall(call: CheckedCallV1, sig: FunctionSig): IrAtom? {
                val expectedParams = sig.params
                val checkedParams = sig.checked.parameters
                val evaluatedByParamIdx = lowerNamedOrPositionalArgs(
                    args = call.arguments,
                    paramNames = expectedParams.map { it.name },
                    paramTypes = expectedParams.map { it.type },
                    callName = sig.checked.name,
                    span = call.span,
                    allowMissing = true,
                ) ?: return null

                // C1: Evaluate any omitted default parameter expressions in an ISOLATED scope
                // containing ONLY the callee's earlier parameters `0 until i` (by transformedRefName)
                // and top-level globals — NEVER exposing caller locals or caller parameters!
                val finalArgs = ArrayList<IrAtom>(expectedParams.size)
                for (i in expectedParams.indices) {
                    val provided = evaluatedByParamIdx[i]
                    if (provided != null) {
                        finalArgs += provided
                    } else {
                        val defaultExpr = checkedParams[i].defaultValue
                        if (defaultExpr == null) {
                            errors += IrAllowlistError(
                                code = "KOTL-IR-MISSING-ARG",
                                span = call.span,
                                reason = "Missing argument '${expectedParams[i].name}' in call to '${sig.checked.name}'",
                            )
                            return null
                        }
                        val earlierCalleeParams = LinkedHashMap<String, IrAtom>(i)
                        for (j in 0 until i) {
                            earlierCalleeParams[checkedParams[j].transformedRefName] = finalArgs[j]
                        }
                        defaultEvalStack.addLast(
                            DefaultEvalScope(
                                baseScopeDepth = scopeStack.size,
                                calleeParamsByRef = earlierCalleeParams,
                            )
                        )
                        val defAtom = try {
                            lowerExprWithCoercion(defaultExpr, expectedParams[i].type)
                        } finally {
                            defaultEvalStack.removeLast()
                        } ?: return null
                        finalArgs += defAtom
                    }
                }

                val destTempId = if (sig.returnType === IrType.UNIT || sig.returnType === IrType.VOID) {
                    null
                } else {
                    newTemp(sig.returnType)
                }
                emitStmt(
                    IrStmt.Call(
                        targetFunctionId = sig.irId,
                        args = finalArgs,
                        destTempId = destTempId,
                        returnType = sig.returnType,
                        span = call.span,
                    )
                )
                return if (destTempId != null) IrAtom.TempRef(destTempId, sig.returnType) else IrAtom.ConstUnit
            }

            private fun lowerIntrinsicCall(call: CheckedCallV1, candidates: List<IntrinsicContract>): IrAtom? {
                val contract = candidates.firstOrNull { it.paramTypes.size == call.arguments.size }
                if (contract == null) {
                    errors += IrAllowlistError(
                        code = "KOTL-IR-INTRINSIC-ARITY",
                        span = call.span,
                        reason = "Intrinsic '${call.functionName}' called with ${call.arguments.size} argument(s); no matching contract",
                    )
                    return null
                }
                // C5: Map named/positional arguments strictly by contract.paramNames in source left-to-right eval order.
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
}
