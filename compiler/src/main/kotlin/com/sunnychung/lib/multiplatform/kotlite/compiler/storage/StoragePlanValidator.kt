package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrCallbackSlot
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStructDef
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import java.util.BitSet

data class StorageValidationResult(
    val passed: Boolean,
    val diagnostics: List<StorageDiagnostic>,
) {
    fun requireValid() {
        if (!passed || diagnostics.isNotEmpty()) {
            throw StorageVerificationException(diagnostics)
        }
    }
}

/**
 * Phase 6C Completely Independent Storage Plan Validator (hardened for C1, C4, C5, H3, M3).
 *
 * Shares ZERO mutable state with [StorageAnalyzer] and NEVER trusts self-declared plan peaks,
 * region capacity limits, call-graph edges, or function summaries — even when an attacker
 * recomputes and re-signs `planFingerprintSha256`!
 */
object StoragePlanValidator {

    private data class ExpectedSite(
        val siteId: String,
        val ownerFunctionId: String,
        val expectedScope: StorageScopeKind,
        val requiredBytes: Long,
        val requiredAlignment: Long,
        val expectedZeroInitOnReuse: Boolean,
        val expectedInFunctionFrame: Boolean,
        val span: SourceSpan,
    )

    private data class EdgeKey(
        val callerId: String,
        val calleeId: String,
        val isIntrinsic: Boolean,
        val inLoop: Boolean,
    )

    private data class ValFunctionSummary(
        val returnAliases: Set<String>,
        val retainedParams: Set<Int>,
    )

    private data class CallerSlotSpec(
        val isStruct: Boolean,
        val returnedSlotId: Int,
        val length: Int,
        val byteSize: Long,
        val alignmentBytes: Long,
    )

    private fun isRefBearing(
        type: IrType,
        structById: Map<String, IrStructDef> = emptyMap(),
        visiting: Set<String> = emptySet(),
    ): Boolean = when (type) {
        is IrType.IntArray, is IrType.StructRef, is IrType.StrView, is IrType.MutCell -> true
        is IrType.Nullable -> isRefBearing(type.inner, structById, visiting)
        is IrType.StructVal -> {
            if (type.structId in visiting) false
            else {
                val def = structById[type.structId]
                val nextVisit = visiting + type.structId
                def?.fields?.any { isRefBearing(it.type, structById, nextVisit) } == true
            }
        }
        else -> false
    }

    private fun isStrOrNullableStr(type: IrType): Boolean = when (type) {
        is IrType.StrView -> true
        is IrType.Nullable -> isStrOrNullableStr(type.inner)
        else -> false
    }

    private fun declaredStrBound(type: IrType): Long? = when (type) {
        is IrType.StrView -> type.maxByteLength?.toLong()
        is IrType.Nullable -> declaredStrBound(type.inner)
        else -> null
    }

    private fun computeCallbackSlotAbi(
        cb: IrCallbackSlot,
        budgets: StorageBudgetConfig,
        structById: Map<String, IrStructDef>,
    ): AbiTypeLayout {
        var maxCapBytes = 0L
        var maxAlign = 4L
        for (h in cb.handlers) {
            var cur = 0L
            for (pt in h.capturedParamTypes) {
                val lay = StorageAbi.layoutOf(pt, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes, structById)
                if (lay.sizeBytes > 0L) {
                    cur = StorageMath.checkedAlignUp(cur, lay.alignmentBytes, h.span, "validator callback slot capture")
                    cur = StorageMath.checkedAdd(cur, lay.sizeBytes, h.span, "validator callback slot capture")
                    maxAlign = maxOf(maxAlign, lay.alignmentBytes)
                }
            }
            if (cur > maxCapBytes) maxCapBytes = cur
        }
        val tagAndCap = StorageMath.checkedAdd(4L, maxCapBytes, cb.span, "validator callback slot")
        return AbiTypeLayout(
            sizeBytes = StorageMath.checkedAlignUp(tagAndCap, maxAlign, cb.span, "validator callback slot align"),
            alignmentBytes = maxAlign,
        )
    }

    fun validate(
        module: IrModule,
        plan: StoragePlan,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
        contracts: Map<String, StorageBindingContract> = StandardStorageContracts.ALL,
        compilerFlags: List<String> = budgets.compilerFlags,
        callerSlotFunctions: Set<String> = emptySet(),
    ): StorageValidationResult {
        val diagnostics = mutableListOf<StorageDiagnostic>()

        // 1. Version & cryptographic fingerprint checks (never short-circuit!)
        verifyCommonFingerprints(
            plan = plan,
            expectedIrFingerprint = StorageFingerprints.irFingerprintSha256(module),
            budgets = budgets,
            contracts = contracts,
            compilerFlags = compilerFlags,
            diagnostics = diagnostics,
        )

        val fnById = module.functions.associateBy { it.id }
        val structById = module.structs.associateBy { it.id }
        val callbackSlotById = module.callbackSlots.associateBy { it.slotId }
        val effectiveCallerSlotFunctions = callerSlotFunctions + module.callerSlotFunctionIds
        val entryFn = fnById[module.entryFunctionId]
        if (entryFn == null) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "Independent validator: entry function '${module.entryFunctionId}' missing from IrModule",
            )
            return StorageValidationResult(false, diagnostics)
        }

        // 2. Independently compute reachable blocks & Tarjan SCC loops per function
        val loopInfoByFn = LinkedHashMap<String, CfgLoopAnalysis>()
        val reachableBlocksByFn = LinkedHashMap<String, List<IrBlock>>()
        val succsByFn = LinkedHashMap<String, Map<Int, List<Int>>>()
        for (fn in module.functions) {
            val allIds = fn.blocks.map { it.id }
            val allSet = allIds.toSet()
            val succs = LinkedHashMap<Int, List<Int>>()
            for (b in fn.blocks) {
                succs[b.id] = when (val t = b.terminator) {
                    is IrTerminator.Goto -> listOf(t.targetBlockId).filter { it in allSet }
                    is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId).filter { it in allSet }
                    is IrTerminator.Switch -> (t.cases.map { it.second } + t.defaultBlockId).filter { it in allSet }.distinct()
                    else -> emptyList()
                }
            }
            succsByFn[fn.id] = succs
            val li = if (allIds.isNotEmpty()) CfgLoopDetector.analyze(allIds.first(), allIds, succs)
            else CfgLoopAnalysis(emptySet(), emptySet(), emptySet(), emptyMap())
            loopInfoByFn[fn.id] = li
            reachableBlocksByFn[fn.id] = fn.blocks.filter { it.id in li.reachableIds }
        }

        // 3. Independently discover reachable functions & exact call-graph edges (C1)
        val reachableFns = LinkedHashSet<String>()
        val directCallees = LinkedHashMap<String, MutableSet<String>>()
        val intrinsicCallees = LinkedHashMap<String, MutableSet<String>>()
        val expectedEdgeCounts = LinkedHashMap<EdgeKey, Int>()
        val initRootIds = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()

        fun addRoot(fid: String) {
            if (fid in fnById && reachableFns.add(fid)) queue.addLast(fid)
        }
        addRoot(entryFn.id)
        for (g in module.globals) {
            val initId = g.initFunctionId ?: continue
            if (initId !in fnById) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = g.span,
                    summary = "Independent validator: global '${g.kotlinName}' references missing initializer '$initId'",
                )
            } else {
                initRootIds += initId
                addRoot(initId)
            }
        }

        while (queue.isNotEmpty()) {
            val fid = queue.removeFirst()
            val li = loopInfoByFn.getValue(fid)
            val callees = directCallees.getOrPut(fid) { LinkedHashSet() }
            val intrs = intrinsicCallees.getOrPut(fid) { LinkedHashSet() }
            for (blk in reachableBlocksByFn.getValue(fid)) {
                val inLoop = blk.id in li.loopBlocks
                for (stmt in blk.statements) {
                    when (stmt) {
                        is IrStmt.Call -> {
                            if (stmt.targetFunctionId !in fnById) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = stmt.span,
                                    summary = "Independent validator: unresolved call target '${stmt.targetFunctionId}'",
                                )
                            } else {
                                callees += stmt.targetFunctionId
                                val ek = EdgeKey(fid, stmt.targetFunctionId, isIntrinsic = false, inLoop = inLoop)
                                expectedEdgeCounts[ek] = (expectedEdgeCounts[ek] ?: 0) + 1
                                if (reachableFns.add(stmt.targetFunctionId)) {
                                    queue.addLast(stmt.targetFunctionId)
                                }
                            }
                        }
                        is IrStmt.DispatchCallback -> {
                            val cbSlot = callbackSlotById[stmt.slotId]
                            if (cbSlot == null) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = stmt.span,
                                    summary = "Independent validator: dispatch to unknown callback slot '${stmt.slotId}'",
                                )
                            } else {
                                for (h in cbSlot.handlers) {
                                    if (h.handlerFunctionId !in fnById) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                            span = stmt.span,
                                            summary = "Independent validator: callback slot '${stmt.slotId}' references missing handler '${h.handlerFunctionId}'",
                                        )
                                    } else {
                                        callees += h.handlerFunctionId
                                        val ek = EdgeKey(fid, h.handlerFunctionId, isIntrinsic = false, inLoop = inLoop)
                                        expectedEdgeCounts[ek] = (expectedEdgeCounts[ek] ?: 0) + 1
                                        if (reachableFns.add(h.handlerFunctionId)) {
                                            queue.addLast(h.handlerFunctionId)
                                        }
                                    }
                                }
                            }
                        }
                        is IrStmt.IntrinsicCall -> {
                            intrs += stmt.intrinsicId
                            val c = contracts[stmt.intrinsicId]
                            if (c == null || !c.modeled || c.allocatesNativeHeap) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = stmt.span,
                                    summary = "Independent validator: unmodeled or heap-allocating native binding '${stmt.intrinsicId}'",
                                )
                            } else {
                                val ek = EdgeKey(fid, stmt.intrinsicId, isIntrinsic = true, inLoop = inLoop)
                                expectedEdgeCounts[ek] = (expectedEdgeCounts[ek] ?: 0) + 1
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // C1: Verify plan.callGraphEdges matches exact extracted call edges (reject missing or forged edges!)
        val planEdgeCounts = LinkedHashMap<EdgeKey, Int>()
        for (e in plan.callGraphEdges) {
            val ek = EdgeKey(e.callerId, e.calleeId, e.isIntrinsic, e.inLoop)
            planEdgeCounts[ek] = (planEdgeCounts[ek] ?: 0) + 1
        }
        if (planEdgeCounts != expectedEdgeCounts) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "Independent validator: StoragePlan.callGraphEdges does not match IrModule call graph (expected ${expectedEdgeCounts.values.sum()} edge(s), plan has ${planEdgeCounts.values.sum()})",
                remediationHint = "Regenerate StoragePlan from the exact IrModule without modifying callGraphEdges.",
            )
        }

        checkAcyclicCallGraph(reachableFns, directCallees, fnById, diagnostics)

        // 4. C4: Independently compute monotone interprocedural summaries (NEVER trust plan.functionSummaries!)
        val independentSummaries = computeIndependentSummaries(
            reachableFns = reachableFns,
            directCallees = directCallees,
            fnById = fnById,
            structById = structById,
            reachableBlocksByFn = reachableBlocksByFn,
            contracts = contracts,
            budgets = budgets,
            diagnostics = diagnostics,
        )

        // 4b. XMM Layer 2: Independently cross-check IR-level reclaim/borrow/surrender & explicitness obligations!
        val effectiveExplicitness = budgets.memoryExplicitness
            .narrowFrom(MemoryExplicitnessPolicy.fromCompilerFlags(budgets.compilerFlags))
            .narrowFrom(MemoryExplicitnessPolicy.fromCompilerFlags(compilerFlags))
        IrXmmVerifier.verify(
            module = module,
            reachableFns = reachableFns,
            reachableBlocksByFn = reachableBlocksByFn,
            succsByFn = succsByFn,
            loopBlocksByFn = loopInfoByFn.mapValues { it.value.loopBlocks },
            retainedParamsByFn = independentSummaries.mapValues { it.value.retainedParams },
            returnAliasesByFn = independentSummaries.mapValues { it.value.returnAliases },
            contracts = contracts,
            policy = effectiveExplicitness,
            callPathByFn = reachableFns.associateWith { listOf(fnById[it]?.kotlinName ?: it) },
            maxFixpointIterations = budgets.maxFixpointIterations,
            diagnostics = diagnostics,
        )

        // 5. C5: Independently validate CALLER_SLOT callees (single non-loop directly returned slot, no mixed returns!)
        val callerSlotSpecs = LinkedHashMap<String, CallerSlotSpec>()
        for (fid in reachableFns) {
            if (fid !in effectiveCallerSlotFunctions) continue
            val fn = fnById.getValue(fid)
            val li = loopInfoByFn.getValue(fid)
            val retOrigins = independentSummaries[fid]?.returnAliases.orEmpty()
            val arrPrefix = "alloc:${fn.id}:slot_"
            val structPrefix = "structalloc:${fn.id}:slot_"
            val sbufPrefix = "sbuf:${fn.id}:slot_"
            val cellPrefix = "localcell:${fn.id}:"
            val retLocals = retOrigins.filter {
                it.startsWith(arrPrefix) || it.startsWith(structPrefix) || it.startsWith(sbufPrefix) || it.startsWith(cellPrefix)
            }
            val retNonLocals = retOrigins.filter { it !in retLocals }

            if (retLocals.isNotEmpty() && retNonLocals.isNotEmpty()) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = fn.span,
                    summary = "Independent validator: CALLER_SLOT function '${fn.kotlinName}' mixes newly allocated slot with non-local alias(es)",
                )
            } else if (retLocals.size > 1) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = fn.span,
                    summary = "Independent validator: CALLER_SLOT function '${fn.kotlinName}' returns multiple local allocations",
                )
            } else if (retLocals.size == 1) {
                val retSite = retLocals.single()
                if (retSite.startsWith(arrPrefix)) {
                    val slotId = retSite.removePrefix(arrPrefix).toIntOrNull()
                    if (slotId != null) {
                        val found = reachableBlocksByFn.getValue(fid).firstNotNullOfOrNull { blk ->
                            blk.statements.firstOrNull { it is IrStmt.AllocIntArray && it.slotId == slotId }?.let { blk to (it as IrStmt.AllocIntArray) }
                        }
                        if (found != null) {
                            val (blk, allocStmt) = found
                            if (blk.id in li.loopBlocks) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = allocStmt.span,
                                    summary = "Independent validator: CALLER_SLOT allocation inside loop is invalid in '${fn.kotlinName}'",
                                )
                            } else if (allocStmt.length in 0..budgets.maxStaticArrayLength) {
                                try {
                                    val bytes = StorageMath.checkedMul(allocStmt.length.toLong(), 4L, allocStmt.span, "validator caller_slot")
                                    callerSlotSpecs[fid] = CallerSlotSpec(false, slotId, allocStmt.length, bytes, 4L)
                                } catch (ex: StorageOverflowException) {
                                    diagnostics += ex.diagnostic
                                }
                            }
                        }
                    }
                } else if (retSite.startsWith(structPrefix)) {
                    val slotId = retSite.removePrefix(structPrefix).toIntOrNull()
                    if (slotId != null) {
                        val found = reachableBlocksByFn.getValue(fid).firstNotNullOfOrNull { blk ->
                            blk.statements.firstOrNull { it is IrStmt.AllocStruct && it.slotId == slotId }?.let { blk to (it as IrStmt.AllocStruct) }
                        }
                        if (found != null) {
                            val (blk, allocStmt) = found
                            if (blk.id in li.loopBlocks) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = allocStmt.span,
                                    summary = "Independent validator: CALLER_SLOT struct allocation inside loop is invalid in '${fn.kotlinName}'",
                                )
                            } else {
                                try {
                                    val abi = StorageAbi.layoutOf(
                                        IrType.StructVal(allocStmt.structId),
                                        budgets.pointerSizeBytes,
                                        budgets.pointerAlignmentBytes,
                                        structById,
                                    )
                                    callerSlotSpecs[fid] = CallerSlotSpec(true, slotId, 1, abi.sizeBytes, abi.alignmentBytes)
                                } catch (ex: StorageOverflowException) {
                                    diagnostics += ex.diagnostic
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5b. Independent interprocedural string parameter & return bounds for KOTL-XMM-014 (M7)
        val (independentParamStrBounds, independentReturnStrBounds) = computeIndependentParamStrBounds(
            reachableFns = reachableFns,
            fnById = fnById,
            reachableBlocksByFn = reachableBlocksByFn,
            budgets = budgets,
        )

        // 6. Independently collect ALL expected allocation sites & validate fn.arraySlots/structSlots/byteBufSlots consistency
        val expectedSites = LinkedHashMap<String, ExpectedSite>()
        for (g in module.globals) {
            try {
                val abi = StorageAbi.layoutOf(g.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes, structById)
                val reqBytes = if (abi.sizeBytes == 0L) 0L else StorageMath.checkedAlignUp(abi.sizeBytes, abi.alignmentBytes, g.span, "validator global '${g.id}'")
                expectedSites["global:${g.id}"] = ExpectedSite(
                    siteId = "global:${g.id}",
                    ownerFunctionId = "<static>",
                    expectedScope = StorageScopeKind.STATIC_STARTUP,
                    requiredBytes = reqBytes,
                    requiredAlignment = abi.alignmentBytes,
                    expectedZeroInitOnReuse = false,
                    expectedInFunctionFrame = false,
                    span = g.span,
                )
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic
            }
        }
        for (cb in module.callbackSlots) {
            try {
                val abi = computeCallbackSlotAbi(cb, budgets, structById)
                expectedSites["cbslot:${cb.slotId}"] = ExpectedSite(
                    siteId = "cbslot:${cb.slotId}",
                    ownerFunctionId = "<static>",
                    expectedScope = StorageScopeKind.STATIC_STARTUP,
                    requiredBytes = abi.sizeBytes,
                    requiredAlignment = abi.alignmentBytes,
                    expectedZeroInitOnReuse = false,
                    expectedInFunctionFrame = false,
                    span = cb.span,
                )
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic
            }
        }

        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            val li = loopInfoByFn.getValue(fid)
            val ownSpec = callerSlotSpecs[fid]

            // M3: Check fn.arraySlots, fn.structSlots, fn.byteBufSlots uniqueness & exact match
            val declaredSlots = LinkedHashMap<Int, Int>()
            for (slot in fn.arraySlots) {
                if (slot.slotId in declaredSlots) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = slot.span,
                        summary = "Independent validator: duplicate IrArraySlot id ${slot.slotId} in '${fn.kotlinName}'",
                    )
                } else {
                    declaredSlots[slot.slotId] = slot.length
                }
            }
            val declaredStructSlots = LinkedHashMap<Int, String>()
            for (slot in fn.structSlots) {
                if (slot.slotId in declaredStructSlots) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = slot.span,
                        summary = "Independent validator: duplicate IrStructSlot id ${slot.slotId} in '${fn.kotlinName}'",
                    )
                } else {
                    declaredStructSlots[slot.slotId] = slot.structId
                }
            }
            val declaredBufSlots = LinkedHashMap<Int, Int>()
            for (slot in fn.byteBufSlots) {
                if (slot.slotId in declaredBufSlots) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = slot.span,
                        summary = "Independent validator: duplicate IrByteBufSlot id ${slot.slotId} in '${fn.kotlinName}'",
                    )
                } else {
                    declaredBufSlots[slot.slotId] = slot.capacityBytes
                }
            }
            val seenAllocSlots = HashSet<Int>()
            val seenStructSlots = HashSet<Int>()
            val seenBufSlots = HashSet<Int>()

            for (blk in reachableBlocksByFn.getValue(fid)) {
                val inLoop = blk.id in li.loopBlocks
                for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.AllocIntArray -> {
                            val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
                            if (!seenAllocSlots.add(stmt.slotId)) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                    span = stmt.span,
                                    summary = "Independent validator: duplicate AllocIntArray for slotId ${stmt.slotId} in '${fn.kotlinName}'",
                                )
                            }
                            if (declaredSlots[stmt.slotId] != stmt.length) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                    span = stmt.span,
                                    summary = "Independent validator: AllocIntArray slotId=${stmt.slotId} length=${stmt.length} mismatches fn.arraySlots (${declaredSlots[stmt.slotId] ?: "missing"})",
                                )
                            }
                            if (stmt.length < 0 || stmt.length > budgets.maxStaticArrayLength) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = stmt.span,
                                    summary = "Independent validator: IntArray(${stmt.length}) out of static bounds 0..${budgets.maxStaticArrayLength}",
                                )
                            } else {
                                try {
                                    val bytes = StorageMath.checkedMul(stmt.length.toLong(), 4L, stmt.span, "validator IntArray(${stmt.length})")
                                    val isDelegated = ownSpec != null && !ownSpec.isStruct && ownSpec.returnedSlotId == stmt.slotId && !inLoop
                                    val expScope = when {
                                        isDelegated -> StorageScopeKind.CALLER_SLOT
                                        inLoop -> StorageScopeKind.ITERATION_SCRATCH
                                        else -> StorageScopeKind.LOCAL_FRAME
                                    }
                                    expectedSites[siteId] = ExpectedSite(
                                        siteId = siteId,
                                        ownerFunctionId = fn.id,
                                        expectedScope = expScope,
                                        requiredBytes = bytes,
                                        requiredAlignment = 4L,
                                        expectedZeroInitOnReuse = expScope == StorageScopeKind.ITERATION_SCRATCH,
                                        expectedInFunctionFrame = !isDelegated,
                                        span = stmt.span,
                                    )
                                } catch (ex: StorageOverflowException) {
                                    diagnostics += ex.diagnostic
                                }
                            }
                        }
                        is IrStmt.AllocStruct -> {
                            val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                            if (!seenStructSlots.add(stmt.slotId)) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                    span = stmt.span,
                                    summary = "Independent validator: duplicate AllocStruct for slotId ${stmt.slotId} in '${fn.kotlinName}'",
                                )
                            }
                            if (declaredStructSlots[stmt.slotId] != stmt.structId || stmt.structId !in structById) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                    span = stmt.span,
                                    summary = "Independent validator: AllocStruct slotId=${stmt.slotId} mismatches fn.structSlots",
                                )
                            } else {
                                try {
                                    val abi = StorageAbi.layoutOf(
                                        IrType.StructVal(stmt.structId),
                                        budgets.pointerSizeBytes,
                                        budgets.pointerAlignmentBytes,
                                        structById,
                                    )
                                    val isDelegated = ownSpec != null && ownSpec.isStruct && ownSpec.returnedSlotId == stmt.slotId && !inLoop
                                    val expScope = when {
                                        isDelegated -> StorageScopeKind.CALLER_SLOT
                                        inLoop -> StorageScopeKind.ITERATION_SCRATCH
                                        else -> StorageScopeKind.LOCAL_FRAME
                                    }
                                    expectedSites[siteId] = ExpectedSite(
                                        siteId = siteId,
                                        ownerFunctionId = fn.id,
                                        expectedScope = expScope,
                                        requiredBytes = abi.sizeBytes,
                                        requiredAlignment = abi.alignmentBytes,
                                        expectedZeroInitOnReuse = expScope == StorageScopeKind.ITERATION_SCRATCH,
                                        expectedInFunctionFrame = !isDelegated,
                                        span = stmt.span,
                                    )
                                } catch (ex: StorageOverflowException) {
                                    diagnostics += ex.diagnostic
                                }
                            }
                        }
                        is IrStmt.FormatString -> {
                            val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                            if (!seenBufSlots.add(stmt.slotId)) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                    span = stmt.span,
                                    summary = "Independent validator: duplicate FormatString for slotId ${stmt.slotId} in '${fn.kotlinName}'",
                                )
                            }
                            if (declaredBufSlots[stmt.slotId] != stmt.capacityBytes || stmt.capacityBytes < 0) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                    span = stmt.span,
                                    summary = "Independent validator: FormatString slotId=${stmt.slotId} capacity=${stmt.capacityBytes} mismatches fn.byteBufSlots",
                                )
                            } else {
                                val expScope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.LOCAL_FRAME
                                expectedSites[siteId] = ExpectedSite(
                                    siteId = siteId,
                                    ownerFunctionId = fn.id,
                                    expectedScope = expScope,
                                    requiredBytes = stmt.capacityBytes.toLong(),
                                    requiredAlignment = 1L,
                                    expectedZeroInitOnReuse = expScope == StorageScopeKind.ITERATION_SCRATCH,
                                    expectedInFunctionFrame = true,
                                    span = stmt.span,
                                )
                            }
                        }
                        is IrStmt.Call -> {
                            val calleeSpec = callerSlotSpecs[stmt.targetFunctionId]
                            if (calleeSpec != null) {
                                val callSiteId = "callslot:${fn.id}:b${blk.id}_s${stmtIdx}"
                                val expScope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.CALLER_SLOT
                                expectedSites[callSiteId] = ExpectedSite(
                                    siteId = callSiteId,
                                    ownerFunctionId = fn.id,
                                    expectedScope = expScope,
                                    requiredBytes = calleeSpec.byteSize,
                                    requiredAlignment = calleeSpec.alignmentBytes,
                                    expectedZeroInitOnReuse = expScope == StorageScopeKind.ITERATION_SCRATCH,
                                    expectedInFunctionFrame = true,
                                    span = stmt.span,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // 7. C1: Strictly verify regions & allocations (reject fabricated regions/sites, forged capacityLimitBytes, mismatched owner/scope/regionKind/zeroInit!)
        val regionByName = LinkedHashMap<String, PlannedRegion>()
        val usedRegionNames = HashSet<String>()
        for (r in plan.regions) {
            if (r.name in regionByName) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Duplicate region '${r.name}' in StoragePlan",
                )
            } else {
                regionByName[r.name] = r
            }
            val budgetCap = budgetLimitForRegion(r.kind, budgets)
            if (r.capacityLimitBytes < 0L || r.capacityLimitBytes > budgetCap) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Region '${r.name}' capacityLimitBytes (${r.capacityLimitBytes}B) exceeds active budget limit (${budgetCap}B)",
                )
            }
            if (r.sizeBytes < 0L || r.sizeBytes > r.capacityLimitBytes || r.sizeBytes > budgetCap) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Region '${r.name}' size (${r.sizeBytes}B) exceeds capacity limit (${minOf(r.capacityLimitBytes, budgetCap)}B)",
                )
            }
            if (!StorageMath.isPowerOfTwo(r.alignmentBytes)) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Region '${r.name}' has non-power-of-two alignment ${r.alignmentBytes}",
                )
            }
            if (r.ownerFunctionId != null && r.ownerFunctionId !in reachableFns) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Region '${r.name}' references unreachable/unknown ownerFunctionId '${r.ownerFunctionId}'",
                )
            }
        }

        val allocBySiteId = LinkedHashMap<String, PlannedAllocation>()
        for (alloc in plan.allocations) {
            if (alloc.siteId in allocBySiteId) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Duplicate allocation site '${alloc.siteId}' in StoragePlan",
                )
            } else {
                allocBySiteId[alloc.siteId] = alloc
            }
            usedRegionNames += alloc.region

            if (!StorageMath.isPowerOfTwo(alloc.alignmentBytes)) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Allocation '${alloc.siteId}' has invalid non-power-of-two alignment ${alloc.alignmentBytes}",
                )
            } else if (alloc.offsetBytes < 0L || (alloc.offsetBytes % alloc.alignmentBytes) != 0L) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Allocation '${alloc.siteId}' offset ${alloc.offsetBytes} is not aligned to ${alloc.alignmentBytes} bytes",
                    remediationHint = "Ensure every planned offset satisfies offset >= 0 and offset % alignment == 0.",
                )
            }

            if (alloc.sizeBytes < 0L) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Allocation '${alloc.siteId}' has negative size ${alloc.sizeBytes}",
                )
            }
            if (alloc.liveStartPoint > alloc.liveEndPoint) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Allocation '${alloc.siteId}' has inverted live interval [${alloc.liveStartPoint}..${alloc.liveEndPoint}]",
                )
            }

            val region = regionByName[alloc.region]
            if (region == null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Allocation '${alloc.siteId}' references unknown region '${alloc.region}'",
                )
            } else {
                if (alloc.regionKind != region.kind) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' regionKind (${alloc.regionKind}) does not match region '${region.name}' kind (${region.kind})",
                    )
                }
                if (region.ownerFunctionId != null && region.ownerFunctionId != alloc.ownerFunctionId) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' owner '${alloc.ownerFunctionId}' mismatches region '${region.name}' owner '${region.ownerFunctionId}'",
                    )
                }
                if (alloc.offsetBytes >= 0L && alloc.sizeBytes >= 0L) {
                    try {
                        val end = StorageMath.checkedAdd(alloc.offsetBytes, alloc.sizeBytes, alloc.span, "allocation end '${alloc.siteId}'")
                        val budgetCap = budgetLimitForRegion(region.kind, budgets)
                        if (end > region.sizeBytes) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                span = alloc.span,
                                summary = "Allocation '${alloc.siteId}' [${alloc.offsetBytes}..$end) exceeds region '${region.name}' size (${region.sizeBytes}B)",
                            )
                        }
                        if (end > region.capacityLimitBytes || end > budgetCap) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                span = alloc.span,
                                summary = "Allocation '${alloc.siteId}' [${alloc.offsetBytes}..$end) exceeds region '${region.name}' budget (${minOf(region.capacityLimitBytes, budgetCap)}B)",
                            )
                        }
                    } catch (ex: StorageOverflowException) {
                        diagnostics += ex.diagnostic
                    }
                }
            }

            val expected = expectedSites[alloc.siteId]
            if (expected == null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Fabricated/unexpected allocation site '${alloc.siteId}' in StoragePlan not present in IrModule",
                )
            } else {
                if (alloc.ownerFunctionId != expected.ownerFunctionId) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' forged ownerFunctionId '${alloc.ownerFunctionId}' (expected '${expected.ownerFunctionId}')",
                    )
                }
                if (alloc.scope != expected.expectedScope) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' forged scope ${alloc.scope} (expected ${expected.expectedScope})",
                    )
                }
                if (alloc.zeroInitializedOnReuse != expected.expectedZeroInitOnReuse) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' zeroInitializedOnReuse=${alloc.zeroInitializedOnReuse} mismatches required ${expected.expectedZeroInitOnReuse}",
                    )
                }
                if (alloc.inFunctionFrame != expected.expectedInFunctionFrame) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' inFunctionFrame=${alloc.inFunctionFrame} mismatches expected ${expected.expectedInFunctionFrame}",
                    )
                }
                if (alloc.sizeBytes < expected.requiredBytes) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' planned size (${alloc.sizeBytes}B) is smaller than required ${expected.requiredBytes}B",
                    )
                }
                if (alloc.alignmentBytes < expected.requiredAlignment ||
                    (StorageMath.isPowerOfTwo(alloc.alignmentBytes) && alloc.offsetBytes >= 0L && alloc.offsetBytes % expected.requiredAlignment != 0L)
                ) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' alignment (${alloc.alignmentBytes}B at offset ${alloc.offsetBytes}) violates required ABI alignment ${expected.requiredAlignment}B",
                    )
                }
            }
        }

        // Reject missing/truncated allocation sites
        for ((siteId, expected) in expectedSites) {
            if (siteId !in allocBySiteId) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = expected.span,
                    summary = "Missing allocation site '$siteId' in StoragePlan (plan truncated or incomplete)",
                    remediationHint = "Every static global, AllocIntArray, and caller-slot call site must be accounted for in StoragePlan.",
                )
            }
        }

        // Reject fabricated unmapped regions (except valid scalar-only frame regions for reachable functions!)
        val scalarFrameBytesByFn = LinkedHashMap<String, Long>()
        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            var sc = 0L
            try {
                for (l in fn.locals) {
                    val lay = StorageAbi.layoutOf(l.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes, structById)
                    if (lay.sizeBytes > 0L) {
                        sc = StorageMath.checkedAlignUp(sc, lay.alignmentBytes, l.span, "validator scalar local")
                        sc = StorageMath.checkedAdd(sc, lay.sizeBytes, l.span, "validator scalar local")
                    }
                }
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic
            }
            scalarFrameBytesByFn[fid] = sc
        }
        for (r in plan.regions) {
            val isScalarFrameRegion = r.kind == StorageRegionKind.LOCAL_FRAME &&
                r.ownerFunctionId != null &&
                r.name == "frame:${r.ownerFunctionId}" &&
                (scalarFrameBytesByFn[r.ownerFunctionId] ?: 0L) > 0L
            if (r.name !in usedRegionNames && !isScalarFrameRegion) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Fabricated/unmapped region '${r.name}' in StoragePlan with no backing allocations",
                )
            }
        }

        // 8. Independent interprocedural points-to, backward liveness, borrow/escape & completion-proof check per function!
        val independentLivePts = LinkedHashMap<String, Set<Int>>()
        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            independentlyVerifyFunction(
                fn = fn,
                structById = structById,
                reachableBlocks = reachableBlocksByFn.getValue(fid),
                loopBlocks = loopInfoByFn.getValue(fid).loopBlocks,
                allocBySiteId = allocBySiteId,
                independentSummaries = independentSummaries,
                ownCallerSlotSpec = callerSlotSpecs[fid],
                callerSlotSpecs = callerSlotSpecs,
                paramMaxStrBytes = independentParamStrBounds[fid].orEmpty(),
                returnMaxStrBytesByFn = independentReturnStrBounds,
                contracts = contracts,
                budgets = budgets,
                independentLivePtsOut = independentLivePts,
                diagnostics = diagnostics,
            )
        }

        // 8b. Independently validate bounded callbacks via AliasAndEffectEngine
        if (module.callbackSlots.isNotEmpty()) {
            independentlyVerifyCallbacks(
                module = module,
                structById = structById,
                reachableFns = reachableFns,
                reachableBlocksByFn = reachableBlocksByFn,
                loopInfoByFn = loopInfoByFn,
                budgets = budgets,
                contracts = contracts,
                diagnostics = diagnostics,
            )
        }

        // 9. C4: Verify ZERO overlapping live intervals (intra-function AND cross-function via call-graph reachability!)
        val reaches = computeTransitiveReachability(reachableFns, directCallees)
        verifyZeroLiveOverlaps(plan.allocations, independentLivePts, reaches, diagnostics)

        // 10. C1 + H3: Independently recompute static, transitive scratch, transitive frame & total RAM;
        //     reject forged/under-reported plan.peak* AND verify against budgets!
        verifyIndependentPeaksAndBudgets(
            entryId = entryFn.id,
            initRootIds = initRootIds,
            reachableFns = reachableFns,
            directCallees = directCallees,
            intrinsicCallees = intrinsicCallees,
            scalarFrameBytesByFn = scalarFrameBytesByFn,
            plan = plan,
            contracts = contracts,
            budgets = budgets,
            diagnostics = diagnostics,
        )

        return StorageValidationResult(
            passed = diagnostics.isEmpty(),
            diagnostics = diagnostics,
        )
    }

    /**
     * C1: Full independent validation for Phase 6B [EffectModule] storage plans.
     * Independently re-verifies [EffectModule], rejects empty/fabricated/under-sized/overlapping/
     * forged-peak plans even if re-signed!
     */
    fun validateEffectPlan(
        module: EffectModule,
        plan: StoragePlan,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
        contracts: Map<String, StorageBindingContract> = StandardStorageContracts.ALL,
        compilerFlags: List<String> = budgets.compilerFlags,
    ): StorageValidationResult {
        val diagnostics = mutableListOf<StorageDiagnostic>()
        verifyCommonFingerprints(
            plan = plan,
            expectedIrFingerprint = AliasAndEffectEngine.effectModuleFingerprint(module),
            budgets = budgets,
            contracts = contracts,
            compilerFlags = compilerFlags,
            diagnostics = diagnostics,
        )

        // Independently analyze the EffectModule to establish ground-truth expected sites, obligations, edges & peaks!
        val refResult = AliasAndEffectEngine.analyze(
            module = module,
            budgets = budgets,
            contracts = contracts,
            compilerFlags = compilerFlags,
        )
        if (!refResult.analysis.passed || refResult.analysis.plan == null) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "Independent EffectModule validator: underlying EffectModule fails storage verification (${refResult.analysis.diagnostics.size} error(s))",
            )
            diagnostics.addAll(refResult.analysis.diagnostics)
            return StorageValidationResult(false, diagnostics)
        }
        val refPlan = refResult.analysis.plan

        // Verify callGraphEdges match exactly
        val expectedEdges = refPlan.callGraphEdges.groupingBy { EdgeKey(it.callerId, it.calleeId, it.isIntrinsic, it.inLoop) }.eachCount()
        val planEdges = plan.callGraphEdges.groupingBy { EdgeKey(it.callerId, it.calleeId, it.isIntrinsic, it.inLoop) }.eachCount()
        if (planEdges != expectedEdges) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "Independent EffectModule validator: callGraphEdges mismatch",
            )
        }

        // Verify regions & budget limits
        val regionByName = LinkedHashMap<String, PlannedRegion>()
        for (r in plan.regions) {
            if (r.name in regionByName) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Duplicate region '${r.name}' in EffectModule StoragePlan",
                )
            } else {
                regionByName[r.name] = r
            }
            val budgetCap = budgetLimitForRegion(r.kind, budgets)
            if (r.capacityLimitBytes < 0L || r.capacityLimitBytes > budgetCap || r.sizeBytes < 0L || r.sizeBytes > r.capacityLimitBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Region '${r.name}' size/capacityLimit violates budget ($budgetCap B)",
                )
            }
            if (!StorageMath.isPowerOfTwo(r.alignmentBytes)) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Region '${r.name}' has invalid non-power-of-two alignment ${r.alignmentBytes}",
                )
            }
        }

        // Verify all expected sites exist with exact owner/scope/size/alignment/live intervals
        val expectedAllocBySite = refPlan.allocations.associateBy { it.siteId }
        val seenSites = HashSet<String>()
        val usedRegions = HashSet<String>()
        for (alloc in plan.allocations) {
            if (!seenSites.add(alloc.siteId)) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Duplicate allocation site '${alloc.siteId}' in EffectModule StoragePlan",
                )
            }
            usedRegions += alloc.region
            if (alloc.sizeBytes < 0L || alloc.liveStartPoint > alloc.liveEndPoint ||
                !StorageMath.isPowerOfTwo(alloc.alignmentBytes) ||
                alloc.offsetBytes < 0L || alloc.offsetBytes % alloc.alignmentBytes != 0L
            ) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Invalid/misaligned allocation '${alloc.siteId}' (offset=${alloc.offsetBytes}, size=${alloc.sizeBytes}, align=${alloc.alignmentBytes}, live=[${alloc.liveStartPoint}..${alloc.liveEndPoint}])",
                )
            }
            val region = regionByName[alloc.region]
            if (region == null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Allocation '${alloc.siteId}' references unknown region '${alloc.region}'",
                )
            } else {
                if (alloc.regionKind != region.kind) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' regionKind ${alloc.regionKind} mismatches region '${region.name}' (${region.kind})",
                    )
                }
                if (alloc.offsetBytes >= 0L && alloc.sizeBytes >= 0L) {
                    try {
                        val end = StorageMath.checkedAdd(alloc.offsetBytes, alloc.sizeBytes, alloc.span, "effect alloc end")
                        if (end > region.sizeBytes) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                span = alloc.span,
                                summary = "Allocation '${alloc.siteId}' [${alloc.offsetBytes}..$end) exceeds region '${region.name}' (${region.sizeBytes}B)",
                            )
                        }
                    } catch (ex: StorageOverflowException) {
                        diagnostics += ex.diagnostic
                    }
                }
            }
            val exp = expectedAllocBySite[alloc.siteId]
            if (exp == null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = alloc.span,
                    summary = "Fabricated allocation site '${alloc.siteId}' not present in EffectModule",
                )
            } else {
                if (alloc.ownerFunctionId != exp.ownerFunctionId ||
                    alloc.scope != exp.scope ||
                    alloc.sizeBytes < exp.sizeBytes ||
                    alloc.alignmentBytes < exp.alignmentBytes ||
                    alloc.liveStartPoint > exp.liveStartPoint ||
                    alloc.liveEndPoint < exp.liveEndPoint
                ) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                        span = alloc.span,
                        summary = "Allocation '${alloc.siteId}' violates required owner/scope/size/alignment/live-range in EffectModule",
                    )
                }
            }
        }
        for ((siteId, exp) in expectedAllocBySite) {
            if (siteId !in seenSites) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = exp.span,
                    summary = "Missing allocation site '$siteId' in EffectModule StoragePlan",
                )
            }
        }
        for (r in plan.regions) {
            if (r.name !in usedRegions) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                    span = null,
                    summary = "Fabricated/unmapped region '${r.name}' in EffectModule StoragePlan",
                )
            }
        }

        // Non-overlap check using call-graph reachability + expected live ranges
        val fnIds = module.functions.map { it.id }.toSet()
        val adj = LinkedHashMap<String, MutableSet<String>>()
        for (e in refPlan.callGraphEdges) {
            if (!e.isIntrinsic) adj.getOrPut(e.callerId) { LinkedHashSet() }.add(e.calleeId)
        }
        val reaches = computeTransitiveReachability(fnIds, adj)
        val livePtMap = expectedAllocBySite.mapValues { (_, exp) ->
            if (exp.liveEndPoint == Int.MAX_VALUE) emptySet() else (exp.liveStartPoint..exp.liveEndPoint).toSet()
        }
        verifyZeroLiveOverlaps(plan.allocations, livePtMap, reaches, diagnostics)

        // Verify peaks are not under-reported and satisfy budgets!
        if (plan.peakStaticBytes < refPlan.peakStaticBytes ||
            plan.peakScratchBytes < refPlan.peakScratchBytes ||
            plan.maxEstimatedIrFrameBytes < refPlan.maxEstimatedIrFrameBytes
        ) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "EffectModule StoragePlan under-reports peak storage metrics (forged peak values)",
            )
        }
        if (refPlan.peakStaticBytes > budgets.maxStaticRamBytes ||
            refPlan.peakScratchBytes > budgets.maxScratchBytes ||
            refPlan.maxEstimatedIrFrameBytes > budgets.maxStackBytes
        ) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "EffectModule StoragePlan exceeds budget limits",
            )
        }

        return StorageValidationResult(
            passed = diagnostics.isEmpty(),
            diagnostics = diagnostics,
        )
    }

    private fun budgetLimitForRegion(kind: StorageRegionKind, budgets: StorageBudgetConfig): Long = when (kind) {
        StorageRegionKind.STATIC_DATA -> budgets.maxStaticRamBytes
        StorageRegionKind.ITERATION_SCRATCH -> budgets.maxScratchBytes
        StorageRegionKind.LOCAL_FRAME,
        StorageRegionKind.CALLER_SLOT,
        StorageRegionKind.ENCLOSED_STORAGE,
        -> budgets.maxStackBytes
    }

    private fun verifyCommonFingerprints(
        plan: StoragePlan,
        expectedIrFingerprint: String,
        budgets: StorageBudgetConfig,
        contracts: Map<String, StorageBindingContract>,
        compilerFlags: List<String>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        if (plan.planVersion != 1) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.PLAN_FINGERPRINT_MISMATCH,
                span = null,
                summary = "Unsupported StoragePlan version ${plan.planVersion} (expected 1)",
            )
        }
        val recomputedPlanFp = StorageFingerprints.computePlanFingerprint(plan)
        if (recomputedPlanFp != plan.planFingerprintSha256) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.PLAN_FINGERPRINT_MISMATCH,
                span = null,
                summary = "StoragePlan fingerprint mismatch: plan contents have been modified or corrupted",
                originDetail = "declared=${plan.planFingerprintSha256}, recomputed=$recomputedPlanFp",
                remediationHint = "Re-run StorageAnalyzer to regenerate a verified StoragePlan.",
            )
        }
        if (expectedIrFingerprint != plan.irFingerprintSha256) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.IR_FINGERPRINT_MISMATCH,
                span = null,
                summary = "IR fingerprint mismatch: StoragePlan does not match the current IrModule",
                originDetail = "plan.ir=${plan.irFingerprintSha256}, actual.ir=$expectedIrFingerprint",
                remediationHint = "Re-analyze the updated IR before emitting or linking firmware.",
            )
        }
        val expectedProfileFp = StorageFingerprints.targetProfileSha256(budgets)
        if (expectedProfileFp != plan.targetProfileSha256) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.PROFILE_OR_CONTRACTS_MISMATCH,
                span = null,
                summary = "Target profile / budget fingerprint mismatch",
                originDetail = "plan.profile=${plan.targetProfileSha256}, actual.profile=$expectedProfileFp",
                remediationHint = "Revalidate StoragePlan against the active target profile and RAM/stack budgets.",
            )
        }
        val expectedContractsFp = StorageFingerprints.contractsFingerprint(contracts)
        if (expectedContractsFp != plan.contractsFingerprint) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.PROFILE_OR_CONTRACTS_MISMATCH,
                span = null,
                summary = "Native binding contracts fingerprint mismatch",
                originDetail = "plan.contracts=${plan.contractsFingerprint}, actual.contracts=$expectedContractsFp",
                remediationHint = "Revalidate StoragePlan against the active versioned StorageBindingContracts.",
            )
        }
        val expectedFlagsFp = StorageFingerprints.compilerFlagsFingerprint(compilerFlags)
        if (expectedFlagsFp != plan.compilerFlagsFingerprint) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.COMPILER_FLAGS_MISMATCH,
                span = null,
                summary = "Compiler flags fingerprint mismatch: StoragePlan was verified for different compiler/optimization flags",
                originDetail = "plan.flags=${plan.compilerFlagsFingerprint}, actual.flags=$expectedFlagsFp",
                remediationHint = "Re-run storage verification and post-link evidence check for the exact active compiler flags.",
            )
        }
        if (!plan.obligationsVerified) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "StoragePlan marks obligationsVerified=false",
            )
        }
    }

    /**
     * C4: Independent monotone CFG fixed-point interprocedural summary engine inside validator
     * (hardened with field/cell points-to & transitive origin propagation for C1, C3, C4).
     */
    private fun computeIndependentSummaries(
        reachableFns: Set<String>,
        directCallees: Map<String, Set<String>>,
        fnById: Map<String, IrFunction>,
        structById: Map<String, IrStructDef>,
        reachableBlocksByFn: Map<String, List<IrBlock>>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        diagnostics: MutableList<StorageDiagnostic>,
    ): Map<String, ValFunctionSummary> {
        val summaries = LinkedHashMap<String, ValFunctionSummary>()
        for (fid in reachableFns) summaries[fid] = ValFunctionSummary(emptySet(), emptySet())

        // Independent reverse topological order (callees before callers) so acyclic call graphs converge in 1 pass.
        val summaryOrder = ArrayList<String>(reachableFns.size)
        val topoVisited = HashSet<String>(reachableFns.size * 2)
        fun topoDfs(fid: String) {
            if (!topoVisited.add(fid)) return
            for (c in directCallees[fid].orEmpty()) {
                if (c in reachableFns) topoDfs(c)
            }
            summaryOrder.add(fid)
        }
        for (fid in reachableFns) topoDfs(fid)

        fun setEnv(env: LinkedHashMap<String, Set<String>>, key: String, orig: Set<String>) {
            if (orig.isEmpty()) env.remove(key) else env[key] = orig
        }

        fun atomOrigins(atom: IrAtom, env: Map<String, Set<String>>): Set<String> = when (atom) {
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.GlobalRef -> if (isRefBearing(atom.type, structById)) setOf("global:${atom.globalId}") else emptySet()
            else -> emptySet()
        }

        fun joinMapInto(
            target: LinkedHashMap<String, LinkedHashSet<String>>,
            src: Map<String, Set<String>>,
        ): Boolean {
            var modified = false
            for ((k, v) in src) {
                if (v.isEmpty()) continue
                val existing = target[k]
                if (existing == null) {
                    target[k] = LinkedHashSet(v)
                    modified = true
                } else if (existing.addAll(v)) {
                    modified = true
                }
            }
            return modified
        }

        var globalChanged = true
        var globalIter = 0
        while (globalChanged && globalIter < budgets.maxFixpointIterations) {
            globalChanged = false
            globalIter++
            for (fid in summaryOrder) {
                val fn = fnById.getValue(fid)
                val blocks = reachableBlocksByFn.getValue(fid)
                if (blocks.isEmpty()) continue
                val blockIds = blocks.mapTo(HashSet(blocks.size * 2)) { it.id }
                val inPts = LinkedHashMap<Int, LinkedHashMap<String, LinkedHashSet<String>>>()
                val fieldPts = LinkedHashMap<Pair<String, Int>, MutableSet<String>>()
                val fieldPtsByOwner = LinkedHashMap<String, MutableSet<String>>()
                val initPts = LinkedHashMap<String, LinkedHashSet<String>>()
                for (p in fn.params) {
                    if (isRefBearing(p.type, structById)) {
                        initPts["p:${p.index}"] = linkedSetOf("param:${p.index}")
                    }
                }
                inPts[blocks.first().id] = initPts

                fun addFieldPts(owner: String, fieldIdx: Int, vals: Set<String>): Boolean {
                    if (vals.isEmpty()) return false
                    val added = fieldPts.getOrPut(owner to fieldIdx) { LinkedHashSet() }.addAll(vals)
                    if (added) {
                        fieldPtsByOwner.getOrPut(owner) { LinkedHashSet() }.addAll(vals)
                    }
                    return added
                }

                fun expandTransitive(seeds: Set<String>): Set<String> {
                    if (seeds.isEmpty() || fieldPtsByOwner.isEmpty()) return seeds
                    var anyOut = false
                    for (s in seeds) {
                        if (s in fieldPtsByOwner) { anyOut = true; break }
                    }
                    if (!anyOut) return seeds
                    val visited = LinkedHashSet<String>(seeds)
                    val q = ArrayDeque<String>()
                    seeds.forEach { q.addLast(it) }
                    while (q.isNotEmpty()) {
                        val cur = q.removeFirst()
                        val vals = fieldPtsByOwner[cur] ?: continue
                        for (v in vals) {
                            if (visited.add(v)) q.addLast(v)
                        }
                    }
                    return visited
                }

                fun exprOrigins(expr: IrExpr, env: Map<String, Set<String>>): Set<String> = when (expr) {
                    is IrExpr.Atom -> atomOrigins(expr.atom, env)
                    is IrExpr.WrapNullable -> atomOrigins(expr.value, env)
                    is IrExpr.UnwrapNullable -> atomOrigins(expr.operand, env)
                    is IrExpr.SliceView -> atomOrigins(expr.array, env)
                    is IrExpr.AddrOfLocal -> setOf("localcell:${fn.id}:l${expr.localId}")
                    is IrExpr.ConstructStructVal -> {
                        val out = LinkedHashSet<String>()
                        for (fv in expr.fieldValues) out.addAll(atomOrigins(fv, env))
                        out
                    }
                    is IrExpr.FieldGet -> {
                        val out = LinkedHashSet<String>()
                        for (ow in atomOrigins(expr.target, env)) {
                            fieldPts[ow to expr.fieldIndex]?.let { out.addAll(it) }
                            fieldPts[ow to -1]?.let { out.addAll(it) }
                            if (isRefBearing(expr.type, structById) &&
                                (ow.startsWith("param:") || ow.startsWith("global:") || expr.target.type is IrType.StructVal)
                            ) {
                                out += ow
                            }
                        }
                        out
                    }
                    is IrExpr.LoadCell -> {
                        val out = LinkedHashSet<String>()
                        val localCellPrefix = "localcell:${fn.id}:l"
                        for (co in atomOrigins(expr.cell, env)) {
                            if (co.startsWith(localCellPrefix)) {
                                val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                if (lid != null) out.addAll(env["l:$lid"].orEmpty())
                            }
                            fieldPts[co to 0]?.let { out.addAll(it) }
                            if (isRefBearing(expr.type, structById) &&
                                (co.startsWith("param:") || co.startsWith("global:"))
                            ) {
                                out += co
                            }
                        }
                        out
                    }
                    else -> emptySet()
                }

                var innerChanged = true
                var innerIter = 0
                while (innerChanged && innerIter < budgets.maxFixpointIterations) {
                    innerChanged = false
                    innerIter++
                    for (blk in blocks) {
                        val start = inPts[blk.id] ?: continue
                        val env = LinkedHashMap<String, Set<String>>(start.size * 2)
                        for ((k, v) in start) {
                            if (v.isNotEmpty()) env[k] = v
                        }
                        for (stmt in blk.statements) {
                            when (stmt) {
                                is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                                is IrStmt.AllocStruct -> {
                                    val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                                    env["t:${stmt.destTempId}"] = setOf(siteId)
                                    stmt.fieldValues.forEachIndexed { fIdx, fv ->
                                        val fvOrig = atomOrigins(fv, env)
                                        if (addFieldPts(siteId, fIdx, fvOrig)) {
                                            innerChanged = true
                                        }
                                    }
                                }
                                is IrStmt.FormatString -> env["t:${stmt.destTempId}"] = setOf("sbuf:${fn.id}:slot_${stmt.slotId}")
                                is IrStmt.EvalTemp -> setEnv(env, "t:${stmt.tempId}", exprOrigins(stmt.expr, env))
                                is IrStmt.AssignTemp -> setEnv(env, "t:${stmt.tempId}", atomOrigins(stmt.value, env))
                                is IrStmt.StoreLocal -> setEnv(env, "l:${stmt.localId}", atomOrigins(stmt.value, env))
                                is IrStmt.FieldSet -> {
                                    val valOrig = atomOrigins(stmt.value, env)
                                    if (valOrig.isNotEmpty()) {
                                        for (ow in atomOrigins(stmt.target, env)) {
                                            if (addFieldPts(ow, stmt.fieldIndex, valOrig)) {
                                                innerChanged = true
                                            }
                                        }
                                    }
                                }
                                is IrStmt.StoreCell -> {
                                    val valOrig = atomOrigins(stmt.value, env)
                                    if (valOrig.isNotEmpty()) {
                                        val localCellPrefix = "localcell:${fn.id}:l"
                                        for (co in atomOrigins(stmt.cell, env)) {
                                            if (co.startsWith(localCellPrefix)) {
                                                val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                                if (lid != null) env["l:$lid"] = env["l:$lid"].orEmpty() + valOrig
                                            }
                                            if (addFieldPts(co, 0, valOrig)) {
                                                innerChanged = true
                                            }
                                        }
                                    }
                                }
                                is IrStmt.Call -> if (stmt.destTempId != null) {
                                    val cs = summaries[stmt.targetFunctionId]
                                    val out = LinkedHashSet<String>()
                                    if (cs != null) {
                                        for (ra in cs.returnAliases) {
                                            if (ra.startsWith("param:")) {
                                                val idx = ra.removePrefix("param:").toInt()
                                                stmt.args.getOrNull(idx)?.let { out.addAll(atomOrigins(it, env)) }
                                            } else {
                                                out += ra
                                            }
                                        }
                                    }
                                    setEnv(env, "t:${stmt.destTempId}", out)
                                }
                                is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env.remove("t:${stmt.destTempId}")
                                else -> Unit
                            }
                        }
                        val succs = when (val t = blk.terminator) {
                            is IrTerminator.Goto -> listOf(t.targetBlockId)
                            is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                            is IrTerminator.Switch -> (t.cases.map { it.second } + t.defaultBlockId).distinct()
                            else -> emptyList()
                        }
                        for (s in succs) {
                            if (s !in blockIds) continue
                            val target = inPts[s]
                            if (target == null) {
                                val m = LinkedHashMap<String, LinkedHashSet<String>>(env.size * 2)
                                for ((k, v) in env) {
                                    if (v.isNotEmpty()) m[k] = LinkedHashSet(v)
                                }
                                inPts[s] = m
                                innerChanged = true
                            } else if (joinMapInto(target, env)) {
                                innerChanged = true
                            }
                        }
                    }
                }
                if (innerChanged) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                        span = fn.span,
                        summary = "Independent validator: intraprocedural summary fixed-point in '${fn.kotlinName}' failed to converge",
                    )
                    return summaries
                }

                val retAliases = LinkedHashSet<String>()
                val retParams = LinkedHashSet<Int>()
                for (blk in blocks) {
                    val env = LinkedHashMap<String, Set<String>>()
                    inPts[blk.id]?.forEach { (k, v) -> if (v.isNotEmpty()) env[k] = v }
                    for (stmt in blk.statements) {
                        when (stmt) {
                            is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                            is IrStmt.AllocStruct -> env["t:${stmt.destTempId}"] = setOf("structalloc:${fn.id}:slot_${stmt.slotId}")
                            is IrStmt.FormatString -> env["t:${stmt.destTempId}"] = setOf("sbuf:${fn.id}:slot_${stmt.slotId}")
                            is IrStmt.EvalTemp -> setEnv(env, "t:${stmt.tempId}", exprOrigins(stmt.expr, env))
                            is IrStmt.AssignTemp -> setEnv(env, "t:${stmt.tempId}", atomOrigins(stmt.value, env))
                            is IrStmt.StoreLocal -> setEnv(env, "l:${stmt.localId}", atomOrigins(stmt.value, env))
                            is IrStmt.StoreGlobal -> {
                                for (o in expandTransitive(atomOrigins(stmt.value, env))) {
                                    if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                }
                            }
                            is IrStmt.FieldSet -> {
                                val owners = atomOrigins(stmt.target, env)
                                if (owners.any { it.startsWith("param:") || it.startsWith("global:") }) {
                                    for (o in expandTransitive(atomOrigins(stmt.value, env))) {
                                        if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                    }
                                }
                            }
                            is IrStmt.StoreCell -> {
                                val cells = atomOrigins(stmt.cell, env)
                                val valTrans = expandTransitive(atomOrigins(stmt.value, env))
                                val localCellPrefix = "localcell:${fn.id}:l"
                                for (co in cells) {
                                    if (co.startsWith(localCellPrefix)) {
                                        val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                        if (lid != null) env["l:$lid"] = env["l:$lid"].orEmpty() + valTrans
                                    }
                                }
                                if (cells.any { it.startsWith("param:") || it.startsWith("global:") }) {
                                    for (o in valTrans) {
                                        if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                    }
                                }
                            }
                            is IrStmt.RegisterCallback -> {
                                for (ca in stmt.capturedAtoms) {
                                    if (isRefBearing(ca.type, structById)) {
                                        for (o in expandTransitive(atomOrigins(ca, env))) {
                                            if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                        }
                                    }
                                }
                            }
                            is IrStmt.Call -> {
                                val cs = summaries[stmt.targetFunctionId]
                                if (cs != null) {
                                    for (rp in cs.retainedParams) {
                                        val arg = stmt.args.getOrNull(rp) ?: continue
                                        for (o in expandTransitive(atomOrigins(arg, env))) {
                                            if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                        }
                                    }
                                    if (stmt.destTempId != null) {
                                        val out = LinkedHashSet<String>()
                                        for (ra in cs.returnAliases) {
                                            if (ra.startsWith("param:")) {
                                                val idx = ra.removePrefix("param:").toInt()
                                                stmt.args.getOrNull(idx)?.let { out.addAll(atomOrigins(it, env)) }
                                            } else {
                                                out += ra
                                            }
                                        }
                                        env["t:${stmt.destTempId}"] = out
                                    }
                                }
                            }
                            is IrStmt.IntrinsicCall -> {
                                val c = contracts[stmt.intrinsicId]
                                if (c != null) {
                                    for (i in stmt.args.indices) {
                                        val mode = c.paramModes.getOrNull(i) ?: ParamAccessMode.READ
                                        if (i in c.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA) {
                                            for (o in expandTransitive(atomOrigins(stmt.args[i], env))) {
                                                if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                            }
                                        }
                                    }
                                }
                                if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                            }
                            else -> Unit
                        }
                    }
                    val t = blk.terminator
                    if (t is IrTerminator.Return && t.value != null) {
                        retAliases.addAll(atomOrigins(t.value, env))
                    }
                }
                val next = ValFunctionSummary(retAliases, retParams)
                if (next != summaries[fid]) {
                    summaries[fid] = next
                    globalChanged = true
                }
            }
        }
        if (globalChanged) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = null,
                summary = "Independent validator: interprocedural summary fixed-point failed to converge within ${budgets.maxFixpointIterations} iterations",
            )
        }
        return summaries
    }

    private fun computeIndependentParamStrBounds(
        reachableFns: Set<String>,
        fnById: Map<String, IrFunction>,
        reachableBlocksByFn: Map<String, List<IrBlock>>,
        budgets: StorageBudgetConfig,
    ): Pair<Map<String, Map<Int, Long?>>, Map<String, Long?>> {
        val paramBounds = LinkedHashMap<String, LinkedHashMap<Int, Long?>>()
        val paramSeen = LinkedHashMap<String, MutableSet<Int>>()
        val returnBounds = LinkedHashMap<String, Long?>()
        val returnSeen = HashSet<String>()
        fun merge(prev: Long?, next: Long?, seen: Boolean): Long? {
            if (!seen) return next
            if (prev == null || next == null) return null
            return maxOf(prev, next)
        }
        var changed = true
        var iter = 0
        while (changed && iter < budgets.maxFixpointIterations) {
            changed = false
            iter++
            for (fid in reachableFns) {
                val fn = fnById[fid] ?: continue
                val maxVar = HashMap<String, Long?>()
                val seenVar = HashSet<String>()
                for (p in fn.params) {
                    if (isStrOrNullableStr(p.type)) {
                        maxVar["p:${p.index}"] = declaredStrBound(p.type) ?: paramBounds[fid]?.get(p.index)
                        seenVar += "p:${p.index}"
                    }
                }
                fun boundOf(a: IrAtom): Long? = when (a) {
                    is IrAtom.ConstStr -> a.byteLen.toLong()
                    is IrAtom.ConstNull -> 0L
                    is IrAtom.ParamRef -> declaredStrBound(a.type) ?: maxVar["p:${a.paramIndex}"]
                    is IrAtom.LocalRef -> declaredStrBound(a.type) ?: maxVar["l:${a.localId}"]
                    is IrAtom.TempRef -> declaredStrBound(a.type) ?: maxVar["t:${a.tempId}"]
                    is IrAtom.GlobalRef -> declaredStrBound(a.type)
                    else -> null
                }
                fun rec(k: String, b: Long?): Boolean {
                    val s = k in seenVar
                    val prev = maxVar[k]
                    val next = merge(prev, b, s)
                    if (!s || next != prev) {
                        seenVar += k
                        maxVar[k] = next
                        return true
                    }
                    return false
                }
                val blocks = reachableBlocksByFn[fid].orEmpty()
                var innerChanged = true
                var innerIter = 0
                while (innerChanged && innerIter < budgets.maxFixpointIterations) {
                    innerChanged = false
                    innerIter++
                    for (blk in blocks) {
                        for (stmt in blk.statements) {
                            when (stmt) {
                                is IrStmt.FormatString -> if (rec("t:${stmt.destTempId}", stmt.capacityBytes.toLong())) innerChanged = true
                                is IrStmt.AssignTemp -> if (isStrOrNullableStr(stmt.type)) {
                                    if (rec("t:${stmt.tempId}", boundOf(stmt.value))) innerChanged = true
                                }
                                is IrStmt.StoreLocal -> if (isStrOrNullableStr(stmt.value.type)) {
                                    if (rec("l:${stmt.localId}", boundOf(stmt.value))) innerChanged = true
                                }
                                is IrStmt.EvalTemp -> if (isStrOrNullableStr(stmt.type)) {
                                    val b = when (val e = stmt.expr) {
                                        is IrExpr.Atom -> boundOf(e.atom)
                                        is IrExpr.WrapNullable -> boundOf(e.value)
                                        is IrExpr.UnwrapNullable -> boundOf(e.operand)
                                        else -> declaredStrBound(stmt.type)
                                    }
                                    if (rec("t:${stmt.tempId}", b)) innerChanged = true
                                }
                                is IrStmt.Call -> {
                                    val tm = paramBounds.getOrPut(stmt.targetFunctionId) { LinkedHashMap() }
                                    val ts = paramSeen.getOrPut(stmt.targetFunctionId) { HashSet() }
                                    stmt.args.forEachIndexed { idx, arg ->
                                        if (isStrOrNullableStr(arg.type)) {
                                            val ab = boundOf(arg)
                                            val already = idx in ts
                                            val prev = tm[idx]
                                            val next = merge(prev, ab, already)
                                            if (!already || next != prev) {
                                                ts += idx
                                                tm[idx] = next
                                                changed = true
                                            }
                                        }
                                    }
                                    if (stmt.destTempId != null && isStrOrNullableStr(stmt.returnType)) {
                                        val rb = if (stmt.targetFunctionId in returnSeen) returnBounds[stmt.targetFunctionId]
                                        else declaredStrBound(stmt.returnType)
                                        if (rec("t:${stmt.destTempId}", rb)) innerChanged = true
                                    }
                                }
                                else -> Unit
                            }
                        }
                        val term = blk.terminator
                        if (term is IrTerminator.Return && term.value != null && isStrOrNullableStr(fn.returnType)) {
                            val rb = boundOf(term.value)
                            val already = fid in returnSeen
                            val prev = returnBounds[fid]
                            val next = merge(prev, rb, already)
                            if (!already || next != prev) {
                                returnSeen += fid
                                returnBounds[fid] = next
                                changed = true
                            }
                        }
                    }
                }
            }
        }
        return paramBounds to returnBounds
    }

    private fun independentlyVerifyCallbacks(
        module: IrModule,
        structById: Map<String, IrStructDef>,
        reachableFns: Set<String>,
        reachableBlocksByFn: Map<String, List<IrBlock>>,
        loopInfoByFn: Map<String, CfgLoopAnalysis>,
        budgets: StorageBudgetConfig,
        contracts: Map<String, StorageBindingContract>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fnById = module.functions.associateBy { it.id }
        val callbackSlotById = module.callbackSlots.associateBy { it.slotId }
        val globals = module.globals.map { EffectGlobal(it.id, 4L, 4L, it.isMutable, it.span) }
        fun vName(a: IrAtom): String? = when (a) {
            is IrAtom.ParamRef -> "p:${a.paramIndex}"
            is IrAtom.LocalRef -> "l:${a.localId}"
            is IrAtom.TempRef -> "t:${a.tempId}"
            else -> null
        }
        val fns = mutableListOf<EffectFunction>()
        for (fid in reachableFns) {
            val fn = fnById[fid] ?: continue
            val li = loopInfoByFn[fid] ?: continue
            val blocks = reachableBlocksByFn[fid].orEmpty()
            var nextSynthBlockId = (blocks.maxOfOrNull { it.id } ?: 0) + 1000
            val outBlks = mutableListOf<EffectBlock>()
            for (blk in blocks) {
                val inLoop = blk.id in li.loopBlocks
                val scope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.LOCAL_FRAME
                var curBlockId = blk.id
                var curLabel = blk.label
                var ops = mutableListOf<EffectOp>()
                for ((idx, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.AllocIntArray -> ops += EffectOp.Alloc("val_arr:${fn.id}:slot_${stmt.slotId}", "t:${stmt.destTempId}", scope, 1L, 0L, 4L, span = stmt.span)
                        is IrStmt.AllocStruct -> {
                            ops += EffectOp.Alloc("val_st:${fn.id}:slot_${stmt.slotId}", "t:${stmt.destTempId}", scope, 1L, 0L, 4L, span = stmt.span)
                            stmt.fieldValues.forEachIndexed { fIdx, fv ->
                                if (isRefBearing(fv.type, structById)) {
                                    vName(fv)?.let { vn -> ops += EffectOp.FieldStore("t:${stmt.destTempId}", "f$fIdx", vn, stmt.span) }
                                }
                            }
                        }
                        is IrStmt.FormatString -> ops += EffectOp.Alloc("val_sb:${fn.id}:slot_${stmt.slotId}", "t:${stmt.destTempId}", scope, 1L, 0L, 4L, mutable = false, span = stmt.span)
                        is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                            is IrExpr.Atom -> vName(e.atom)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                            is IrExpr.WrapNullable -> vName(e.value)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                            is IrExpr.UnwrapNullable -> vName(e.operand)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                            is IrExpr.SliceView -> vName(e.array)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                            is IrExpr.AddrOfLocal -> ops += EffectOp.CreateCapturedCell("${fn.id}_l${e.localId}_b${blk.id}_s${idx}", "t:${stmt.tempId}", StorageScopeKind.LOCAL_FRAME, 4L, true, stmt.span)
                            is IrExpr.ConstructStructVal -> {
                                val refArgs = e.fieldValues.mapNotNull { fv -> if (isRefBearing(fv.type, structById)) vName(fv) else null }
                                if (refArgs.size == 1) {
                                    ops += EffectOp.Alias("t:${stmt.tempId}", refArgs[0], stmt.span)
                                } else if (refArgs.size > 1) {
                                    ops += EffectOp.Alloc("val_sv:${fn.id}:b${blk.id}_s${idx}", "t:${stmt.tempId}", scope, 1L, 0L, 4L, mutable = false, span = stmt.span)
                                    refArgs.forEachIndexed { rIdx, vn -> ops += EffectOp.FieldStore("t:${stmt.tempId}", "f$rIdx", vn, stmt.span) }
                                }
                            }
                            is IrExpr.FieldGet -> vName(e.target)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                            is IrExpr.LoadCell -> vName(e.cell)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                            else -> Unit
                        }
                        is IrStmt.AssignTemp -> vName(stmt.value)?.let { ops += EffectOp.Alias("t:${stmt.tempId}", it, stmt.span) }
                        is IrStmt.StoreLocal -> vName(stmt.value)?.let { ops += EffectOp.Alias("l:${stmt.localId}", it, stmt.span) }
                        is IrStmt.FieldSet -> {
                            val tName = vName(stmt.target)
                            val vN = vName(stmt.value)
                            if (tName != null && vN != null && isRefBearing(stmt.value.type, structById)) {
                                ops += EffectOp.FieldStore(tName, "f${stmt.fieldIndex}", vN, stmt.span)
                            }
                        }
                        is IrStmt.StoreCell -> {
                            val cName = vName(stmt.cell)
                            val vN = vName(stmt.value)
                            if (cName != null && vN != null && isRefBearing(stmt.value.type, structById)) {
                                ops += EffectOp.FieldStore(cName, "cell", vN, stmt.span)
                            }
                        }
                        is IrStmt.RegisterCallback -> {
                            val caps = stmt.capturedAtoms.filter { isRefBearing(it.type, structById) }.mapNotNull { vName(it) }
                            ops += EffectOp.RegisterCallback(stmt.slotId, stmt.handlerFunctionId, StorageScopeKind.STATIC_STARTUP, caps, emptyList(), false, stmt.span)
                        }
                        is IrStmt.ClearCallback -> ops += EffectOp.DeregisterCallback(stmt.slotId, stmt.span)
                        is IrStmt.DispatchCallback -> {
                            // C5: Model dispatch as non-deterministic call to any registered handler in slot (or no-op)
                            val cbSlot = callbackSlotById[stmt.slotId]
                            val handlers = cbSlot?.handlers?.filter { it.handlerFunctionId in reachableFns }.orEmpty()
                            if (handlers.isNotEmpty()) {
                                val joinId = nextSynthBlockId++
                                val branchTargets = handlers.map { it to nextSynthBlockId++ }
                                val emptyId = nextSynthBlockId++
                                var prevBlockId = curBlockId
                                var prevLabel = curLabel
                                var prevOps = ops
                                for ((hIdx, pair) in branchTargets.withIndex()) {
                                    val (_, hBlkId) = pair
                                    val nextElseId = if (hIdx == branchTargets.lastIndex) emptyId else nextSynthBlockId++
                                    outBlks += EffectBlock(prevBlockId, prevLabel, prevOps, EffectTerminator.Branch(hBlkId, nextElseId, stmt.span))
                                    if (hIdx < branchTargets.lastIndex) {
                                        prevBlockId = nextElseId
                                        prevLabel = "${blk.label}_disp_${idx}_$hIdx"
                                        prevOps = mutableListOf()
                                    }
                                }
                                for ((h, hBlkId) in branchTargets) {
                                    val args = h.capturedParamTypes.indices.map { cIdx -> "__cb_cap_${stmt.slotId}_${h.tag}_$cIdx" }
                                    outBlks += EffectBlock(
                                        hBlkId,
                                        "${blk.label}_disp_${idx}_h${h.tag}",
                                        listOf(EffectOp.Call(h.handlerFunctionId, args, null, span = stmt.span)),
                                        EffectTerminator.Goto(joinId, stmt.span),
                                    )
                                }
                                outBlks += EffectBlock(emptyId, "${blk.label}_disp_${idx}_none", emptyList(), EffectTerminator.Goto(joinId, stmt.span))
                                curBlockId = joinId
                                curLabel = "${blk.label}_disp_${idx}_join"
                                ops = mutableListOf()
                            }
                        }
                        is IrStmt.Call -> if (stmt.targetFunctionId in reachableFns) {
                            ops += EffectOp.Call(stmt.targetFunctionId, stmt.args.mapIndexed { i, a -> vName(a) ?: "__c$i" }, stmt.destTempId?.let { "t:$it" }, span = stmt.span)
                        }
                        else -> Unit
                    }
                }
                val term = when (val t = blk.terminator) {
                    is IrTerminator.Goto -> EffectTerminator.Goto(t.targetBlockId, t.span)
                    is IrTerminator.Branch -> EffectTerminator.Branch(t.trueBlockId, t.falseBlockId, t.span)
                    is IrTerminator.Return -> EffectTerminator.Return(t.value?.let { vName(it) }, t.span)
                    is IrTerminator.Fault -> EffectTerminator.FaultExit(t.detail, t.span)
                    is IrTerminator.Switch -> EffectTerminator.Switch(
                        (t.cases.map { it.second } + t.defaultBlockId).distinct(),
                        t.span,
                    )
                }
                outBlks += EffectBlock(curBlockId, curLabel, ops, term)
            }
            fns += EffectFunction(fn.id, fn.kotlinName, fn.params.map { "p:${it.index}" }, outBlks, false, span = fn.span)
        }
        // C5: Synthesize startup root invoking all global initializers before entryFunctionId
        val initCalls = module.globals.mapNotNull { it.initFunctionId }.filter { it in reachableFns }
        val rootOps = mutableListOf<EffectOp>()
        for (initId in initCalls) {
            rootOps += EffectOp.Call(initId, emptyList(), null, span = fnById[initId]?.span ?: SourceSpan("<init>", 1, 1, 0, 0))
        }
        val entrySpan = fnById[module.entryFunctionId]?.span ?: SourceSpan("<entry>", 1, 1, 0, 0)
        rootOps += EffectOp.Call(module.entryFunctionId, emptyList(), null, span = entrySpan)
        val rootId = "__kotl_val_effect_root__"
        fns += EffectFunction(
            id = rootId,
            name = rootId,
            paramNames = emptyList(),
            blocks = listOf(EffectBlock(0, "entry", rootOps, EffectTerminator.Return(null, entrySpan))),
            isEntry = true,
            span = entrySpan,
        )
        val effBudgets = budgets.copy(
            maxStaticRamBytes = maxOf(budgets.maxStaticRamBytes, 1024L * 1024L),
            maxScratchBytes = maxOf(budgets.maxScratchBytes, 1024L * 1024L),
            maxStackBytes = maxOf(budgets.maxStackBytes, 1024L * 1024L),
            maxTotalRamBytes = maxOf(budgets.maxTotalRamBytes, 4L * 1024L * 1024L),
        )
        val res = AliasAndEffectEngine.analyze(
            module = EffectModule(rootId, globals, fns),
            budgets = effBudgets,
            contracts = contracts,
            skipPlanAndFingerprints = true,
        )
        val codes = setOf(
            StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            StorageDiagnosticCodes.CROSS_LIFETIME_REFERENCE_CYCLE,
            StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
            StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
            StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
        )
        for (d in res.analysis.diagnostics) {
            if (d.code in codes) diagnostics += d
        }
    }

    private fun independentlyVerifyFunction(
        fn: IrFunction,
        structById: Map<String, IrStructDef>,
        reachableBlocks: List<IrBlock>,
        loopBlocks: Set<Int>,
        allocBySiteId: Map<String, PlannedAllocation>,
        independentSummaries: Map<String, ValFunctionSummary>,
        ownCallerSlotSpec: CallerSlotSpec?,
        callerSlotSpecs: Map<String, CallerSlotSpec>,
        paramMaxStrBytes: Map<Int, Long?>,
        returnMaxStrBytesByFn: Map<String, Long?>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        independentLivePtsOut: MutableMap<String, Set<Int>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        if (reachableBlocks.isEmpty()) return
        val blockById = reachableBlocks.associateBy { it.id }
        val succs = LinkedHashMap<Int, List<Int>>()
        val pointOf = HashMap<Pair<Int, Int>, Int>()
        var nextPt = 0

        for (blk in reachableBlocks) {
            for (i in blk.statements.indices) pointOf[blk.id to i] = nextPt++
            pointOf[blk.id to blk.statements.size] = nextPt++
            succs[blk.id] = when (val t = blk.terminator) {
                is IrTerminator.Goto -> listOf(t.targetBlockId).filter { it in blockById }
                is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId).filter { it in blockById }
                is IrTerminator.Switch -> (t.cases.map { it.second } + t.defaultBlockId).filter { it in blockById }.distinct()
                else -> emptyList()
            }
        }

        val entryId = reachableBlocks.first().id
        val ptsIn = LinkedHashMap<Int, LinkedHashMap<String, LinkedHashSet<String>>>()
        val bodyFieldPts = LinkedHashMap<Pair<String, Int>, MutableSet<String>>()
        val bodyFieldPtsByOwner = LinkedHashMap<String, MutableSet<String>>()
        val callReturnStrBoundByTemp = HashMap<Int, Long?>()
        val initBodyPts = LinkedHashMap<String, LinkedHashSet<String>>()
        for (p in fn.params) {
            if (isRefBearing(p.type, structById)) {
                initBodyPts["p:${p.index}"] = linkedSetOf("param:${p.index}")
            }
        }
        ptsIn[entryId] = initBodyPts

        fun addBodyFieldPts(owner: String, fieldIdx: Int, vals: Set<String>): Boolean {
            if (vals.isEmpty()) return false
            val added = bodyFieldPts.getOrPut(owner to fieldIdx) { LinkedHashSet() }.addAll(vals)
            if (added) {
                bodyFieldPtsByOwner.getOrPut(owner) { LinkedHashSet() }.addAll(vals)
            }
            return added
        }

        fun setEnv(env: LinkedHashMap<String, Set<String>>, key: String, orig: Set<String>) {
            if (orig.isEmpty()) env.remove(key) else env[key] = orig
        }

        fun atomSites(atom: IrAtom, env: Map<String, Set<String>>): Set<String> = when (atom) {
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.GlobalRef -> if (isRefBearing(atom.type, structById)) setOf("global:${atom.globalId}") else emptySet()
            is IrAtom.ConstStr -> setOf("strlit:${atom.literalId}:${atom.byteLen}")
            else -> emptySet()
        }

        fun expandBodySites(seeds: Set<String>): Set<String> {
            if (seeds.isEmpty() || bodyFieldPtsByOwner.isEmpty()) return seeds
            var anyOut = false
            for (s in seeds) {
                if (s in bodyFieldPtsByOwner) { anyOut = true; break }
            }
            if (!anyOut) return seeds
            val visited = LinkedHashSet<String>(seeds)
            val q = ArrayDeque<String>()
            seeds.forEach { q.addLast(it) }
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                val vals = bodyFieldPtsByOwner[cur] ?: continue
                for (v in vals) {
                    if (visited.add(v)) q.addLast(v)
                }
            }
            return visited
        }

        fun exprSites(expr: IrExpr, env: Map<String, Set<String>>): Set<String> = when (expr) {
            is IrExpr.Atom -> atomSites(expr.atom, env)
            is IrExpr.WrapNullable -> atomSites(expr.value, env)
            is IrExpr.UnwrapNullable -> atomSites(expr.operand, env)
            is IrExpr.SliceView -> atomSites(expr.array, env)
            is IrExpr.AddrOfLocal -> setOf("localcell:${fn.id}:l${expr.localId}")
            is IrExpr.ConstructStructVal -> {
                val out = LinkedHashSet<String>()
                for (fv in expr.fieldValues) out.addAll(atomSites(fv, env))
                out
            }
            is IrExpr.FieldGet -> {
                val out = LinkedHashSet<String>()
                for (ow in atomSites(expr.target, env)) {
                    bodyFieldPts[ow to expr.fieldIndex]?.let { out.addAll(it) }
                    bodyFieldPts[ow to -1]?.let { out.addAll(it) }
                    if (isRefBearing(expr.type, structById) &&
                        (ow.startsWith("param:") || ow.startsWith("global:") || expr.target.type is IrType.StructVal)
                    ) {
                        out += ow
                    }
                }
                out
            }
            is IrExpr.LoadCell -> {
                val out = LinkedHashSet<String>()
                val localCellPrefix = "localcell:${fn.id}:l"
                for (co in atomSites(expr.cell, env)) {
                    if (co.startsWith(localCellPrefix)) {
                        val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                        if (lid != null) out.addAll(env["l:$lid"].orEmpty())
                    }
                    bodyFieldPts[co to 0]?.let { out.addAll(it) }
                    if (isRefBearing(expr.type, structById) &&
                        (co.startsWith("param:") || co.startsWith("global:"))
                    ) {
                        out += co
                    }
                }
                out
            }
            else -> emptySet()
        }

        val byteBufCapBySlot = fn.byteBufSlots.associate { it.slotId to it.capacityBytes.toLong() }

        fun joinMapInto(
            target: LinkedHashMap<String, LinkedHashSet<String>>,
            src: Map<String, Set<String>>,
        ): Boolean {
            var modified = false
            for ((k, v) in src) {
                if (v.isEmpty()) continue
                val existing = target[k]
                if (existing == null) {
                    target[k] = LinkedHashSet(v)
                    modified = true
                } else if (existing.addAll(v)) {
                    modified = true
                }
            }
            return modified
        }

        var fieldPtsGrew = false
        fun resolveCallDestSites(blkId: Int, stmtIdx: Int, stmt: IrStmt.Call, env: Map<String, Set<String>>): Set<String> {
            val out = LinkedHashSet<String>()
            if (stmt.targetFunctionId in callerSlotSpecs) {
                val csId = "callslot:${fn.id}:b${blkId}_s${stmtIdx}"
                out += csId
                for (arg in stmt.args) {
                    val argSites = atomSites(arg, env)
                    if (addBodyFieldPts(csId, -1, argSites)) {
                        fieldPtsGrew = true
                    }
                }
            }
            val cs = independentSummaries[stmt.targetFunctionId]
            if (cs != null) {
                for (ra in cs.returnAliases) {
                    if (ra.startsWith("param:")) {
                        val pIdx = ra.removePrefix("param:").toInt()
                        stmt.args.getOrNull(pIdx)?.let { out.addAll(atomSites(it, env)) }
                    } else if (ra.startsWith("global:")) {
                        out += ra
                    }
                }
            }
            if (stmt.destTempId != null && isStrOrNullableStr(stmt.returnType)) {
                callReturnStrBoundByTemp[stmt.destTempId] = returnMaxStrBytesByFn[stmt.targetFunctionId]
            }
            return out
        }

        var changed = true
        var iter = 0
        while (changed && iter < budgets.maxFixpointIterations) {
            changed = false
            fieldPtsGrew = false
            iter++
            for (blk in reachableBlocks) {
                val start = ptsIn[blk.id] ?: continue
                val env = LinkedHashMap<String, Set<String>>(start.size * 2)
                for ((k, v) in start) {
                    if (v.isNotEmpty()) env[k] = v
                }
                for ((i, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                        is IrStmt.AllocStruct -> {
                            val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                            env["t:${stmt.destTempId}"] = setOf(siteId)
                            stmt.fieldValues.forEachIndexed { fIdx, fv ->
                                val fvOrig = atomSites(fv, env)
                                if (addBodyFieldPts(siteId, fIdx, fvOrig)) {
                                    fieldPtsGrew = true
                                }
                            }
                        }
                        is IrStmt.FormatString -> env["t:${stmt.destTempId}"] = setOf("sbuf:${fn.id}:slot_${stmt.slotId}")
                        is IrStmt.EvalTemp -> setEnv(env, "t:${stmt.tempId}", exprSites(stmt.expr, env))
                        is IrStmt.AssignTemp -> setEnv(env, "t:${stmt.tempId}", atomSites(stmt.value, env))
                        is IrStmt.StoreLocal -> setEnv(env, "l:${stmt.localId}", atomSites(stmt.value, env))
                        is IrStmt.FieldSet -> {
                            val valOrig = atomSites(stmt.value, env)
                            if (valOrig.isNotEmpty()) {
                                for (ow in atomSites(stmt.target, env)) {
                                    if (addBodyFieldPts(ow, stmt.fieldIndex, valOrig)) {
                                        fieldPtsGrew = true
                                    }
                                }
                            }
                        }
                        is IrStmt.StoreCell -> {
                            val valOrig = atomSites(stmt.value, env)
                            if (valOrig.isNotEmpty()) {
                                val localCellPrefix = "localcell:${fn.id}:l"
                                for (co in atomSites(stmt.cell, env)) {
                                    if (co.startsWith(localCellPrefix)) {
                                        val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                        if (lid != null) env["l:$lid"] = env["l:$lid"].orEmpty() + valOrig
                                    }
                                    if (addBodyFieldPts(co, 0, valOrig)) {
                                        fieldPtsGrew = true
                                    }
                                }
                            }
                        }
                        is IrStmt.Call -> if (stmt.destTempId != null) setEnv(env, "t:${stmt.destTempId}", resolveCallDestSites(blk.id, i, stmt, env))
                        is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env.remove("t:${stmt.destTempId}")
                        else -> Unit
                    }
                }
                for (s in succs[blk.id].orEmpty()) {
                    val target = ptsIn[s]
                    if (target == null) {
                        val m = LinkedHashMap<String, LinkedHashSet<String>>(env.size * 2)
                        for ((k, v) in env) {
                            if (v.isNotEmpty()) m[k] = LinkedHashSet(v)
                        }
                        ptsIn[s] = m
                        changed = true
                    } else if (joinMapInto(target, env)) {
                        changed = true
                    }
                }
            }
            if (fieldPtsGrew) changed = true
        }
        if (changed) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = fn.span,
                summary = "Independent validator: points-to fixed-point in '${fn.kotlinName}' failed to converge within ${budgets.maxFixpointIterations} iterations",
            )
        }

        // Independent backward liveness restricted to reference-bearing vars using BitSet (C4: fail closed if non-convergent!)
        val refVarKeysList = ArrayList<String>()
        val paramRefBit = IntArray(fn.params.size) { -1 }
        val localRefBit = IntArray(fn.locals.size) { -1 }
        val tempRefBit = IntArray(fn.temps.size) { -1 }
        val paramRefMap = HashMap<Int, Int>()
        val localRefMap = HashMap<Int, Int>()
        val tempRefMap = HashMap<Int, Int>()
        for (p in fn.params) {
            if (isRefBearing(p.type, structById)) {
                val bi = refVarKeysList.size
                refVarKeysList.add("p:${p.index}")
                if (p.index in paramRefBit.indices) paramRefBit[p.index] = bi else paramRefMap[p.index] = bi
            }
        }
        for (l in fn.locals) {
            if (isRefBearing(l.type, structById)) {
                val bi = refVarKeysList.size
                refVarKeysList.add("l:${l.id}")
                if (l.id in localRefBit.indices) localRefBit[l.id] = bi else localRefMap[l.id] = bi
            }
        }
        for (t in fn.temps) {
            if (isRefBearing(t.type, structById)) {
                val bi = refVarKeysList.size
                refVarKeysList.add("t:${t.id}")
                if (t.id in tempRefBit.indices) tempRefBit[t.id] = bi else tempRefMap[t.id] = bi
            }
        }
        val refVarKeys = refVarKeysList.toTypedArray()
        val numRefVars = refVarKeys.size

        fun paramBit(idx: Int): Int = if (idx in paramRefBit.indices) paramRefBit[idx] else (paramRefMap[idx] ?: -1)
        fun localBit(id: Int): Int = if (id in localRefBit.indices) localRefBit[id] else (localRefMap[id] ?: -1)
        fun tempBit(id: Int): Int = if (id in tempRefBit.indices) tempRefBit[id] else (tempRefMap[id] ?: -1)

        fun markRead(atom: IrAtom?, bs: BitSet) {
            val bi = when (atom) {
                is IrAtom.TempRef -> tempBit(atom.tempId)
                is IrAtom.LocalRef -> localBit(atom.localId)
                is IrAtom.ParamRef -> paramBit(atom.paramIndex)
                else -> -1
            }
            if (bi >= 0) bs.set(bi)
        }

        fun markUsesOf(stmt: IrStmt, bs: BitSet) {
            when (stmt) {
                is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                    is IrExpr.Atom -> markRead(e.atom, bs)
                    is IrExpr.Unary -> markRead(e.operand, bs)
                    is IrExpr.Binary -> { markRead(e.left, bs); markRead(e.right, bs) }
                    is IrExpr.Cast -> markRead(e.operand, bs)
                    is IrExpr.ArrayLen -> markRead(e.array, bs)
                    is IrExpr.ArrayGet -> { markRead(e.array, bs); markRead(e.index, bs) }
                    is IrExpr.WrapNullable -> markRead(e.value, bs)
                    is IrExpr.IsNull -> markRead(e.operand, bs)
                    is IrExpr.UnwrapNullable -> markRead(e.operand, bs)
                    is IrExpr.FieldGet -> markRead(e.target, bs)
                    is IrExpr.ConstructStructVal -> e.fieldValues.forEach { markRead(it, bs) }
                    is IrExpr.AddrOfLocal -> { val bi = localBit(e.localId); if (bi >= 0) bs.set(bi) }
                    is IrExpr.LoadCell -> markRead(e.cell, bs)
                    is IrExpr.StrUtf16Len -> markRead(e.str, bs)
                    is IrExpr.StrByteLen -> markRead(e.str, bs)
                    is IrExpr.StrEq -> { markRead(e.left, bs); markRead(e.right, bs) }
                    is IrExpr.SliceView -> { markRead(e.array, bs); markRead(e.length, bs) }
                }
                is IrStmt.AssignTemp -> markRead(stmt.value, bs)
                is IrStmt.StoreLocal -> markRead(stmt.value, bs)
                is IrStmt.StoreGlobal -> markRead(stmt.value, bs)
                is IrStmt.AllocIntArray -> Unit
                is IrStmt.ArraySet -> { markRead(stmt.array, bs); markRead(stmt.index, bs); markRead(stmt.value, bs) }
                is IrStmt.AllocStruct -> stmt.fieldValues.forEach { markRead(it, bs) }
                is IrStmt.FieldSet -> { markRead(stmt.target, bs); markRead(stmt.value, bs) }
                is IrStmt.StoreCell -> { markRead(stmt.cell, bs); markRead(stmt.value, bs) }
                is IrStmt.FormatString -> stmt.parts.forEach { markRead(it, bs) }
                is IrStmt.RegisterCallback -> stmt.capturedAtoms.forEach { markRead(it, bs) }
                is IrStmt.DispatchCallback,
                is IrStmt.ClearCallback,
                is IrStmt.EnterReclaimScope,
                is IrStmt.ExitReclaimScope,
                is IrStmt.BeginBorrow,
                is IrStmt.EndBorrow,
                is IrStmt.SurrenderValue,
                -> Unit
                is IrStmt.Call -> stmt.args.forEach { markRead(it, bs) }
                is IrStmt.IntrinsicCall -> stmt.args.forEach { markRead(it, bs) }
            }
        }

        fun defBitOf(stmt: IrStmt): Int = when (stmt) {
            is IrStmt.EvalTemp -> tempBit(stmt.tempId)
            is IrStmt.AssignTemp -> tempBit(stmt.tempId)
            is IrStmt.StoreLocal -> localBit(stmt.localId)
            is IrStmt.AllocIntArray -> tempBit(stmt.destTempId)
            is IrStmt.AllocStruct -> tempBit(stmt.destTempId)
            is IrStmt.FormatString -> tempBit(stmt.destTempId)
            is IrStmt.Call -> stmt.destTempId?.let { tempBit(it) } ?: -1
            is IrStmt.IntrinsicCall -> stmt.destTempId?.let { tempBit(it) } ?: -1
            else -> -1
        }

        fun markTermReads(t: IrTerminator, bs: BitSet) {
            when (t) {
                is IrTerminator.Branch -> markRead(t.condition, bs)
                is IrTerminator.Switch -> markRead(t.subject, bs)
                is IrTerminator.Return -> markRead(t.value, bs)
                else -> Unit
            }
        }

        val liveIn = LinkedHashMap<Int, BitSet>(reachableBlocks.size * 2)
        val liveOut = LinkedHashMap<Int, BitSet>(reachableBlocks.size * 2)
        for (b in reachableBlocks) {
            liveIn[b.id] = BitSet(numRefVars)
            liveOut[b.id] = BitSet(numRefVars)
        }

        if (numRefVars > 0) {
            val blkUse = LinkedHashMap<Int, BitSet>(reachableBlocks.size * 2)
            val blkDef = LinkedHashMap<Int, BitSet>(reachableBlocks.size * 2)
            for (b in reachableBlocks) {
                val u = BitSet(numRefVars)
                val d = BitSet(numRefVars)
                markTermReads(b.terminator, u)
                for (stmt in b.statements.asReversed()) {
                    val defB = defBitOf(stmt)
                    if (defB >= 0) {
                        u.clear(defB)
                        d.set(defB)
                    }
                    markUsesOf(stmt, u)
                }
                blkUse[b.id] = u
                blkDef[b.id] = d
            }

            val tmpOut = BitSet(numRefVars)
            val tmpIn = BitSet(numRefVars)
            var lChanged = true
            var lIter = 0
            while (lChanged && lIter < budgets.maxFixpointIterations) {
                lChanged = false
                lIter++
                for (b in reachableBlocks.asReversed()) {
                    tmpOut.clear()
                    for (s in succs[b.id].orEmpty()) {
                        liveIn[s]?.let { tmpOut.or(it) }
                    }
                    tmpIn.clear()
                    tmpIn.or(tmpOut)
                    tmpIn.andNot(blkDef.getValue(b.id))
                    tmpIn.or(blkUse.getValue(b.id))
                    val curOut = liveOut.getValue(b.id)
                    val curIn = liveIn.getValue(b.id)
                    if (tmpOut != curOut || tmpIn != curIn) {
                        curOut.clear()
                        curOut.or(tmpOut)
                        curIn.clear()
                        curIn.or(tmpIn)
                        lChanged = true
                    }
                }
            }
            if (lChanged) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = fn.span,
                    summary = "Independent validator: backward liveness fixed-point in '${fn.kotlinName}' failed to converge within ${budgets.maxFixpointIterations} iterations",
                )
            }
        }

        val fnSitePts = LinkedHashMap<String, MutableSet<Int>>()
        val localPrefix = "alloc:${fn.id}:slot_"
        val structPrefix = "structalloc:${fn.id}:slot_"
        val sbufPrefix = "sbuf:${fn.id}:slot_"
        val cellPrefix = "localcell:${fn.id}:"
        val callSlotPrefix = "callslot:${fn.id}:"
        fun isPlannedOwnedSite(siteId: String): Boolean =
            siteId.startsWith(localPrefix) ||
                siteId.startsWith(structPrefix) ||
                siteId.startsWith(sbufPrefix) ||
                siteId.startsWith(callSlotPrefix)
        fun isOwnedSite(siteId: String): Boolean = isPlannedOwnedSite(siteId) || siteId.startsWith(cellPrefix)

        // C2: Caller-materialized callslot:* lives in THIS function's frame (rank 1 or 0), NEVER rank 3!
        // Rank 3 is strictly reserved for incoming Param and the callee's single delegated kotl_out_slot.
        val allowedDelegatedSite = ownCallerSlotSpec?.let {
            if (it.isStruct) "structalloc:${fn.id}:slot_${it.returnedSlotId}"
            else "alloc:${fn.id}:slot_${it.returnedSlotId}"
        }
        fun siteLifetimeRank(siteId: String): Int = when {
            siteId.startsWith("global:") || siteId.startsWith("strlit:") -> 4
            siteId.startsWith("param:") -> 3
            siteId == allowedDelegatedSite -> 3
            siteId.startsWith(callSlotPrefix) -> {
                if (allocBySiteId[siteId]?.scope == StorageScopeKind.ITERATION_SCRATCH) 0 else 1
            }
            siteId.startsWith(localPrefix) || siteId.startsWith(structPrefix) || siteId.startsWith(sbufPrefix) -> {
                if (allocBySiteId[siteId]?.scope == StorageScopeKind.ITERATION_SCRATCH) 0 else 1
            }
            siteId.startsWith(cellPrefix) -> 1
            else -> 1
        }

        fun worstStrBytes(arg: IrAtom, pts: Map<String, Set<String>>): Long? {
            if (arg is IrAtom.ConstStr) return arg.byteLen.toLong()
            if (arg is IrAtom.ConstNull) return 0L
            var maxB: Long? = declaredStrBound(arg.type)
            if (arg is IrAtom.TempRef && arg.tempId in callReturnStrBoundByTemp) {
                val rb = callReturnStrBoundByTemp[arg.tempId] ?: return null
                maxB = if (maxB == null) rb else maxOf(maxB, rb)
            }
            var unbounded = false
            for (s in atomSites(arg, pts)) {
                when {
                    s.startsWith(sbufPrefix) -> {
                        val sid = s.removePrefix(sbufPrefix).toIntOrNull()
                        val cap = sid?.let { byteBufCapBySlot[it] }
                        if (cap == null) unbounded = true else maxB = if (maxB == null) cap else maxOf(maxB, cap)
                    }
                    s.startsWith("strlit:") -> {
                        val b = s.substringAfterLast(':').toLongOrNull()
                        if (b == null) unbounded = true else maxB = if (maxB == null) b else maxOf(maxB, b)
                    }
                    s.startsWith("param:") -> {
                        val pidx = s.removePrefix("param:").toIntOrNull()
                        val pb = pidx?.let { paramMaxStrBytes[it] }
                        if (pb == null) unbounded = true else maxB = if (maxB == null) pb else maxOf(maxB, pb)
                    }
                    else -> unbounded = true
                }
            }
            return if (unbounded) null else maxB
        }

        fun anyLiveVar(bs: BitSet, pred: (String) -> Boolean): Boolean {
            if (bs.isEmpty) return false
            var b = bs.nextSetBit(0)
            while (b >= 0) {
                if (pred(refVarKeys[b])) return true
                b = bs.nextSetBit(b + 1)
            }
            return false
        }

        fun forEachLiveVar(bs: BitSet, action: (String) -> Unit) {
            if (bs.isEmpty) return
            var b = bs.nextSetBit(0)
            while (b >= 0) {
                action(refVarKeys[b])
                b = bs.nextSetBit(b + 1)
            }
        }

        val liveUnionBuf = BitSet(numRefVars)
        for (blk in reachableBlocks) {
            val env = LinkedHashMap<String, Set<String>>()
            ptsIn[blk.id]?.forEach { (k, v) -> if (v.isNotEmpty()) env[k] = v }
            val envBefore = ArrayList<Map<String, Set<String>>>(blk.statements.size + 1)
            for ((i, stmt) in blk.statements.withIndex()) {
                envBefore += HashMap(env)
                when (stmt) {
                    is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                    is IrStmt.AllocStruct -> env["t:${stmt.destTempId}"] = setOf("structalloc:${fn.id}:slot_${stmt.slotId}")
                    is IrStmt.FormatString -> env["t:${stmt.destTempId}"] = setOf("sbuf:${fn.id}:slot_${stmt.slotId}")
                    is IrStmt.EvalTemp -> setEnv(env, "t:${stmt.tempId}", exprSites(stmt.expr, env))
                    is IrStmt.AssignTemp -> setEnv(env, "t:${stmt.tempId}", atomSites(stmt.value, env))
                    is IrStmt.StoreLocal -> setEnv(env, "l:${stmt.localId}", atomSites(stmt.value, env))
                    is IrStmt.StoreCell -> {
                        val valOrig = atomSites(stmt.value, env)
                        if (valOrig.isNotEmpty()) {
                            val localCellPrefix = "localcell:${fn.id}:l"
                            for (co in atomSites(stmt.cell, env)) {
                                if (co.startsWith(localCellPrefix)) {
                                    val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                    if (lid != null) env["l:$lid"] = env["l:$lid"].orEmpty() + valOrig
                                }
                            }
                        }
                    }
                    is IrStmt.Call -> if (stmt.destTempId != null) setEnv(env, "t:${stmt.destTempId}", resolveCallDestSites(blk.id, i, stmt, env))
                    is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env.remove("t:${stmt.destTempId}")
                    else -> Unit
                }
            }
            envBefore += HashMap(env)

            val liveAfterArr = Array(blk.statements.size) { BitSet(numRefVars) }
            val liveBeforeArr = Array(blk.statements.size) { BitSet(numRefVars) }
            val curLive = (liveOut[blk.id]?.clone() as? BitSet) ?: BitSet(numRefVars)
            markTermReads(blk.terminator, curLive)
            val liveAtTerm = curLive.clone() as BitSet
            for (i in blk.statements.indices.reversed()) {
                liveAfterArr[i] = curLive.clone() as BitSet
                val defB = defBitOf(blk.statements[i])
                if (defB >= 0) curLive.clear(defB)
                markUsesOf(blk.statements[i], curLive)
                liveBeforeArr[i] = curLive.clone() as BitSet
            }

            fun checkBorrowLive(atom: IrAtom, pt: Int, pts: Map<String, Set<String>>, span: SourceSpan) {
                for (siteId in expandBodySites(atomSites(atom, pts))) {
                    if (!isPlannedOwnedSite(siteId)) continue
                    val planned = allocBySiteId[siteId] ?: continue
                    if (pt < planned.liveStartPoint || pt > planned.liveEndPoint) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                            span = span,
                            summary = "Access/borrow of '$siteId' at program point $pt occurs outside planned live interval [${planned.liveStartPoint}..${planned.liveEndPoint}]",
                        )
                    }
                }
            }

            for ((i, stmt) in blk.statements.withIndex()) {
                val pt = pointOf.getValue(blk.id to i)
                val pts = envBefore[i]
                liveUnionBuf.clear()
                liveUnionBuf.or(liveBeforeArr[i])
                liveUnionBuf.or(liveAfterArr[i])
                forEachLiveVar(liveUnionBuf) { vk ->
                    for (siteId in expandBodySites(pts[vk].orEmpty())) {
                        if (isPlannedOwnedSite(siteId)) fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
                    }
                }

                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
                        fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
                        val leaked = anyLiveVar(liveBeforeArr[i]) { vk -> siteId in expandBodySites(pts[vk].orEmpty()) }
                        if (leaked) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                span = stmt.span,
                                summary = "Independent validator: loop-reallocated '$siteId' still has a live reference at re-allocation",
                            )
                        }
                    }
                    is IrStmt.AllocStruct -> {
                        val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                        fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
                        val leaked = anyLiveVar(liveBeforeArr[i]) { vk -> siteId in expandBodySites(pts[vk].orEmpty()) }
                        if (leaked) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                span = stmt.span,
                                summary = "Independent validator: loop-reallocated '$siteId' still has a live reference at re-allocation",
                            )
                        }
                        val ownerRank = if (siteId == allowedDelegatedSite && blk.id !in loopBlocks) 3
                        else if (blk.id in loopBlocks) 0 else 1
                        stmt.fieldValues.forEach { fv ->
                            checkBorrowLive(fv, pt, pts, stmt.span)
                            // C1 + C2 + C3: Struct construction may NOT store shorter-lived reference into longer-lived struct!
                            for (vo in expandBodySites(atomSites(fv, pts))) {
                                if (isOwnedSite(vo) && ownerRank > siteLifetimeRank(vo)) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = stmt.span,
                                        summary = "Independent validator: shorter-lived storage '$vo' stored into longer-lived struct '$siteId'",
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.FormatString -> {
                        val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                        fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
                        val leaked = anyLiveVar(liveBeforeArr[i]) { vk -> siteId in expandBodySites(pts[vk].orEmpty()) }
                        if (leaked) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                span = stmt.span,
                                summary = "Independent validator: loop-reallocated '$siteId' still has a live reference at re-allocation",
                            )
                        }
                        stmt.parts.forEach { checkBorrowLive(it, pt, pts, stmt.span) }
                    }
                    is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                        is IrExpr.ArrayGet -> checkBorrowLive(e.array, pt, pts, stmt.span)
                        is IrExpr.ArrayLen -> checkBorrowLive(e.array, pt, pts, stmt.span)
                        is IrExpr.FieldGet -> checkBorrowLive(e.target, pt, pts, stmt.span)
                        is IrExpr.ConstructStructVal -> e.fieldValues.forEach { checkBorrowLive(it, pt, pts, stmt.span) }
                        is IrExpr.LoadCell -> checkBorrowLive(e.cell, pt, pts, stmt.span)
                        is IrExpr.StrUtf16Len -> checkBorrowLive(e.str, pt, pts, stmt.span)
                        is IrExpr.StrByteLen -> checkBorrowLive(e.str, pt, pts, stmt.span)
                        is IrExpr.StrEq -> {
                            checkBorrowLive(e.left, pt, pts, stmt.span)
                            checkBorrowLive(e.right, pt, pts, stmt.span)
                        }
                        is IrExpr.SliceView -> checkBorrowLive(e.array, pt, pts, stmt.span)
                        else -> Unit
                    }
                    is IrStmt.ArraySet -> checkBorrowLive(stmt.array, pt, pts, stmt.span)
                    is IrStmt.FieldSet -> {
                        checkBorrowLive(stmt.target, pt, pts, stmt.span)
                        checkBorrowLive(stmt.value, pt, pts, stmt.span)
                        // C1 + C2 + C3: Independent FieldSet lifetime containment check!
                        val targetSites = atomSites(stmt.target, pts)
                        val valSites = expandBodySites(atomSites(stmt.value, pts))
                        for (ow in targetSites) {
                            val owRank = siteLifetimeRank(ow)
                            for (vo in valSites) {
                                if (isOwnedSite(vo) && owRank > siteLifetimeRank(vo)) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = stmt.span,
                                        summary = "Independent validator: shorter-lived storage '$vo' escapes into longer-lived field owner '$ow'",
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.StoreCell -> {
                        checkBorrowLive(stmt.cell, pt, pts, stmt.span)
                        checkBorrowLive(stmt.value, pt, pts, stmt.span)
                        // C4: Independent StoreCell lifetime containment check!
                        val cellSites = atomSites(stmt.cell, pts)
                        val valSites = expandBodySites(atomSites(stmt.value, pts))
                        for (co in cellSites) {
                            val coRank = siteLifetimeRank(co)
                            for (vo in valSites) {
                                if (isOwnedSite(vo) && coRank > siteLifetimeRank(vo)) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = stmt.span,
                                        summary = "Independent validator: shorter-lived storage '$vo' escapes into longer-lived captured cell '$co'",
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.Call -> {
                        if (stmt.targetFunctionId in callerSlotSpecs) {
                            val callSiteId = "callslot:${fn.id}:b${blk.id}_s${i}"
                            fnSitePts.getOrPut(callSiteId) { LinkedHashSet() }.add(pt)
                            val leaked = anyLiveVar(liveBeforeArr[i]) { vk -> callSiteId in expandBodySites(pts[vk].orEmpty()) }
                            if (leaked) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                    span = stmt.span,
                                    summary = "Independent validator: loop caller-slot '$callSiteId' still has a live reference across loop back-edge",
                                )
                            }
                        }
                        val calleeSum = independentSummaries[stmt.targetFunctionId]
                        stmt.args.forEachIndexed { idx, arg ->
                            checkBorrowLive(arg, pt, pts, stmt.span)
                            if (calleeSum != null && idx in calleeSum.retainedParams) {
                                for (s in expandBodySites(atomSites(arg, pts))) {
                                    if (isOwnedSite(s)) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                            span = stmt.span,
                                            summary = "Independent validator: local/caller-slot storage '$s' retained past scope by callee '${stmt.targetFunctionId}'",
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is IrStmt.IntrinsicCall -> {
                        val c = contracts[stmt.intrinsicId]
                        if (c != null && c.requiresCompletionProof) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
                                span = stmt.span,
                                summary = "Independent validator: native binding '${stmt.intrinsicId}' requires completion/cancellation proof",
                            )
                        }
                        stmt.args.forEachIndexed { idx, arg ->
                            checkBorrowLive(arg, pt, pts, stmt.span)
                            if (c != null) {
                                val mode = c.paramModes.getOrNull(idx) ?: ParamAccessMode.READ
                                if (idx in c.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA) {
                                    for (s in expandBodySites(atomSites(arg, pts))) {
                                        if (isOwnedSite(s)) {
                                            diagnostics += StorageDiagnostic(
                                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                                span = stmt.span,
                                                summary = "Independent validator: local/caller-slot storage '$s' retained by native binding '${stmt.intrinsicId}'",
                                            )
                                        }
                                    }
                                }
                                if (isStrOrNullableStr(arg.type) && c.outputMaxBytes != null) {
                                    val maxB = worstStrBytes(arg, pts)
                                    if (maxB == null || maxB > c.outputMaxBytes) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                                            span = stmt.span,
                                            summary = "Independent validator: String arg#$idx (${maxB?.let { "${it}B" } ?: "unbounded"}) exceeds '${stmt.intrinsicId}' outputMaxBytes (${c.outputMaxBytes}B)",
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is IrStmt.StoreGlobal -> {
                        for (s in expandBodySites(atomSites(stmt.value, pts))) {
                            if (isOwnedSite(s)) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                    span = stmt.span,
                                    summary = "Independent validator: local/caller-slot storage '$s' escapes into static global '${stmt.globalId}'",
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }

            // Terminator liveness & return escape check (C1 + C2 + C5: only the single allowed CALLER_SLOT may be returned!)
            val termPt = pointOf.getValue(blk.id to blk.statements.size)
            val termPts = envBefore[blk.statements.size]
            forEachLiveVar(liveAtTerm) { vk ->
                for (siteId in expandBodySites(termPts[vk].orEmpty())) {
                    if (isPlannedOwnedSite(siteId)) fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(termPt)
                }
            }
            val term = blk.terminator
            if (term is IrTerminator.Return && term.value != null) {
                for (s in expandBodySites(atomSites(term.value, termPts))) {
                    if (isOwnedSite(s) && s != allowedDelegatedSite) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                            span = term.span,
                            summary = "Independent validator: local/caller-slot storage '$s' escapes via return from '${fn.kotlinName}'",
                        )
                    }
                }
            }
        }

        for ((siteId, actualPts) in fnSitePts) {
            independentLivePtsOut[siteId] = actualPts
            val planned = allocBySiteId[siteId] ?: continue
            if (actualPts.isNotEmpty()) {
                val actualMin = actualPts.min()
                val actualMax = actualPts.max()
                if (planned.liveStartPoint > actualMin || planned.liveEndPoint < actualMax) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                        span = planned.span,
                        summary = "Planned live interval [${planned.liveStartPoint}..${planned.liveEndPoint}] for '$siteId' does not cover actual CFG live range [$actualMin..$actualMax]",
                    )
                }
            }
        }
    }

    private fun computeTransitiveReachability(
        nodes: Set<String>,
        directEdges: Map<String, Set<String>>,
    ): Map<String, Set<String>> {
        val result = LinkedHashMap<String, Set<String>>()
        for (start in nodes) {
            val visited = LinkedHashSet<String>()
            val q = ArrayDeque<String>()
            for (next in directEdges[start].orEmpty()) {
                if (visited.add(next)) q.addLast(next)
            }
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                for (v in directEdges[u].orEmpty()) {
                    if (visited.add(v)) q.addLast(v)
                }
            }
            result[start] = visited
        }
        return result
    }

    private fun verifyZeroLiveOverlaps(
        allocations: List<PlannedAllocation>,
        independentLivePts: Map<String, Set<Int>>,
        reaches: Map<String, Set<String>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val byRegion = allocations.groupBy { it.region }
        for ((regionName, rawList) in byRegion) {
            val validAllocs = ArrayList<Pair<PlannedAllocation, Long>>(rawList.size)
            for (a in rawList) {
                if (a.sizeBytes <= 0L || a.offsetBytes < 0L) continue
                val aEnd = try {
                    StorageMath.checkedAdd(a.offsetBytes, a.sizeBytes, a.span, "overlap check '${a.siteId}'")
                } catch (ex: StorageOverflowException) {
                    diagnostics += ex.diagnostic
                    continue
                }
                validAllocs += a to aEnd
            }
            validAllocs.sortBy { it.first.offsetBytes }

            for (i in validAllocs.indices) {
                val (a, aEnd) = validAllocs[i]
                for (j in i + 1 until validAllocs.size) {
                    val (b, bEnd) = validAllocs[j]
                    if (b.offsetBytes >= aEnd) break
                    if (a.offsetBytes >= bEnd) continue

                    val sameOwner = a.ownerFunctionId == b.ownerFunctionId
                    if (sameOwner) {
                        val intervalOverlap = !(a.liveEndPoint < b.liveStartPoint || b.liveEndPoint < a.liveStartPoint)
                        val ptsA = independentLivePts[a.siteId]
                        val ptsB = independentLivePts[b.siteId]
                        val cfgPtsOverlap = ptsA != null && ptsB != null && ptsA.any { it in ptsB }
                        val staticAlwaysLive = a.scope == StorageScopeKind.STATIC_STARTUP || b.scope == StorageScopeKind.STATIC_STARTUP

                        if (intervalOverlap || cfgPtsOverlap || staticAlwaysLive) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                span = b.span,
                                summary = "Overlapping live storage slots in region '$regionName': '${a.siteId}' [${a.offsetBytes}..$aEnd) and '${b.siteId}' [${b.offsetBytes}..$bEnd)",
                                originDetail = "'${a.siteId}' live [${a.liveStartPoint}..${a.liveEndPoint}] conflicts with '${b.siteId}' live [${b.liveStartPoint}..${b.liveEndPoint}]",
                                remediationHint = "Assign disjoint byte ranges to simultaneously live allocations or prove disjoint lifetimes before slot reuse.",
                            )
                        }
                    } else {
                        // C4: Cross-function overlap in shared/non-frame region!
                        val sharedRegion = !a.inFunctionFrame || !b.inFunctionFrame
                        val staticAlwaysLive = a.scope == StorageScopeKind.STATIC_STARTUP || b.scope == StorageScopeKind.STATIC_STARTUP
                        val callRelated = b.ownerFunctionId in reaches[a.ownerFunctionId].orEmpty() ||
                            a.ownerFunctionId in reaches[b.ownerFunctionId].orEmpty()
                        if (sharedRegion && (staticAlwaysLive || callRelated)) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.INVALID_OR_OVERLAPPING_SLOT,
                                span = b.span,
                                summary = "Cross-function overlapping live storage slots in shared region '$regionName': '${a.siteId}' (${a.ownerFunctionId}) [${a.offsetBytes}..$aEnd) and '${b.siteId}' (${b.ownerFunctionId}) [${b.offsetBytes}..$bEnd)",
                                remediationHint = "Assign disjoint byte ranges to caller and callee allocations sharing a non-frame region.",
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * C1 + H3: Independently recompute static bytes, transitive scratch peak, transitive frame peak,
     * and total RAM directly from IrModule + allocations; reject under-reported plan.peak* AND
     * verify budgets!
     */
    private fun verifyIndependentPeaksAndBudgets(
        entryId: String,
        initRootIds: Set<String>,
        reachableFns: Set<String>,
        directCallees: Map<String, Set<String>>,
        intrinsicCallees: Map<String, Set<String>>,
        scalarFrameBytesByFn: Map<String, Long>,
        plan: StoragePlan,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        try {
            // 1. Recompute static bytes from actual static allocations & static region
            var actualStatic = 0L
            for (a in plan.allocations) {
                if (a.scope == StorageScopeKind.STATIC_STARTUP && a.offsetBytes >= 0L && a.sizeBytes >= 0L) {
                    val end = StorageMath.checkedAdd(a.offsetBytes, a.sizeBytes, a.span, "validator static end")
                    if (end > actualStatic) actualStatic = end
                }
            }
            for (r in plan.regions) {
                if (r.kind == StorageRegionKind.STATIC_DATA && r.sizeBytes > actualStatic) actualStatic = r.sizeBytes
            }

            // 2. Recompute per-function own frame bytes and own scratch bytes directly from allocations + scalars
            val ownFrameByFn = LinkedHashMap<String, Long>()
            val ownScratchByFn = LinkedHashMap<String, Long>()
            val allocsByOwner = plan.allocations.groupBy { it.ownerFunctionId }
            for (fid in reachableFns) {
                val fnAllocs = allocsByOwner[fid].orEmpty()
                var maxFrameEnd = scalarFrameBytesByFn[fid] ?: 0L
                var maxScratchEnd = 0L
                var scratchInFrame = false
                for (a in fnAllocs) {
                    if (a.offsetBytes < 0L || a.sizeBytes < 0L) continue
                    val end = StorageMath.checkedAdd(a.offsetBytes, a.sizeBytes, a.span, "validator fn alloc end")
                    when {
                        a.regionKind == StorageRegionKind.ITERATION_SCRATCH -> {
                            if (end > maxScratchEnd) maxScratchEnd = end
                            if (a.inFunctionFrame) scratchInFrame = true
                        }
                        a.inFunctionFrame -> {
                            if (end > maxFrameEnd) maxFrameEnd = end
                        }
                    }
                }
                val inFrameScratch = if (scratchInFrame) maxScratchEnd else 0L
                ownFrameByFn[fid] = StorageMath.checkedAdd(maxFrameEnd, inFrameScratch, null, "validator ownFrame '$fid'")
                ownScratchByFn[fid] = maxScratchEnd
            }

            // 3. Recompute transitive DAG frame peak & transitive DAG scratch peak!
            val transFrame = LinkedHashMap<String, Long>()
            val transScratch = LinkedHashMap<String, Long>()

            fun dfsFrame(fid: String, visiting: MutableSet<String>): Long {
                transFrame[fid]?.let { return it }
                if (!visiting.add(fid)) return ownFrameByFn[fid] ?: 0L
                var maxChild = 0L
                for (c in directCallees[fid].orEmpty()) {
                    val sub = dfsFrame(c, visiting)
                    if (sub > maxChild) maxChild = sub
                }
                for (intrId in intrinsicCallees[fid].orEmpty()) {
                    val sb = contracts[intrId]?.stackBytes ?: 0L
                    if (sb > maxChild) maxChild = sb
                }
                visiting.remove(fid)
                val total = StorageMath.checkedAdd(ownFrameByFn[fid] ?: 0L, maxChild, null, "validator transFrame '$fid'")
                transFrame[fid] = total
                return total
            }

            fun dfsScratch(fid: String, visiting: MutableSet<String>): Long {
                transScratch[fid]?.let { return it }
                if (!visiting.add(fid)) return ownScratchByFn[fid] ?: 0L
                var maxChild = 0L
                for (c in directCallees[fid].orEmpty()) {
                    val sub = dfsScratch(c, visiting)
                    if (sub > maxChild) maxChild = sub
                }
                visiting.remove(fid)
                val total = StorageMath.checkedAdd(ownScratchByFn[fid] ?: 0L, maxChild, null, "validator transScratch '$fid'")
                transScratch[fid] = total
                return total
            }

            var actualPeakFrame = dfsFrame(entryId, mutableSetOf())
            var actualPeakScratch = dfsScratch(entryId, mutableSetOf())
            for (initId in initRootIds) {
                if (initId in reachableFns) {
                    actualPeakFrame = maxOf(actualPeakFrame, dfsFrame(initId, mutableSetOf()))
                    actualPeakScratch = maxOf(actualPeakScratch, dfsScratch(initId, mutableSetOf()))
                }
            }

            // Reject forged / under-reported peaks!
            if (plan.peakStaticBytes < actualStatic) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: forged peakStaticBytes (${plan.peakStaticBytes}B) < actual ($actualStatic B)",
                )
            }
            if (plan.peakScratchBytes < actualPeakScratch) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: forged peakScratchBytes (${plan.peakScratchBytes}B) < actual transitive scratch ($actualPeakScratch B)",
                )
            }
            if (plan.maxEstimatedIrFrameBytes < actualPeakFrame) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: forged maxEstimatedIrFrameBytes (${plan.maxEstimatedIrFrameBytes}B) < actual transitive frame ($actualPeakFrame B)",
                )
            }

            // Enforce budgets against max(declared, independently recomputed)!
            val effectiveStatic = maxOf(plan.peakStaticBytes, actualStatic)
            val effectiveScratch = maxOf(plan.peakScratchBytes, actualPeakScratch)
            val effectiveFrame = maxOf(plan.maxEstimatedIrFrameBytes, actualPeakFrame)

            if (effectiveStatic > budgets.maxStaticRamBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: static RAM ($effectiveStatic B) exceeds maxStaticRamBytes (${budgets.maxStaticRamBytes} B)",
                )
            }
            if (effectiveScratch > budgets.maxScratchBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: transitive scratch ($effectiveScratch B) exceeds maxScratchBytes (${budgets.maxScratchBytes} B)",
                )
            }
            if (effectiveFrame > budgets.maxStackBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: transitive stack frame ($effectiveFrame B) exceeds maxStackBytes (${budgets.maxStackBytes} B)",
                )
            }

            val dedicatedScratch = plan.regions
                .filter { it.kind == StorageRegionKind.ITERATION_SCRATCH && !it.inFunctionFrame }
                .fold(0L) { acc, r -> StorageMath.checkedAdd(acc, r.sizeBytes, null, "validator dedicated scratch") }
            val totalRam = StorageMath.checkedAdd(
                StorageMath.checkedAdd(effectiveStatic, dedicatedScratch, null, "validator total RAM"),
                effectiveFrame,
                null,
                "validator total RAM",
            )
            if (totalRam > budgets.maxTotalRamBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                    span = null,
                    summary = "Independent validator: total RAM ($totalRam B) exceeds maxTotalRamBytes (${budgets.maxTotalRamBytes} B)",
                )
            }
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
        }
    }

    private fun checkAcyclicCallGraph(
        reachableFns: Set<String>,
        directCallees: Map<String, Set<String>>,
        fnById: Map<String, IrFunction>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val state = HashMap<String, Int>()
        fun dfs(u: String) {
            state[u] = 1
            for (v in directCallees[u].orEmpty()) {
                when (state[v] ?: 0) {
                    1 -> diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                        span = fnById[u]?.span,
                        summary = "Independent validator: call-graph cycle detected involving '${fnById[u]?.kotlinName ?: u}' -> '${fnById[v]?.kotlinName ?: v}'",
                    )
                    0 -> dfs(v)
                }
            }
            state[u] = 2
        }
        for (fid in reachableFns) {
            if ((state[fid] ?: 0) == 0) dfs(fid)
        }
    }
}
