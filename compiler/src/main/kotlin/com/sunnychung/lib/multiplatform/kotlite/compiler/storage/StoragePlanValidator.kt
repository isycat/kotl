package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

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
        val returnedSlotId: Int,
        val length: Int,
        val byteSize: Long,
    )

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
        for (fn in module.functions) {
            val allIds = fn.blocks.map { it.id }
            val allSet = allIds.toSet()
            val succs = LinkedHashMap<Int, List<Int>>()
            for (b in fn.blocks) {
                succs[b.id] = when (val t = b.terminator) {
                    is IrTerminator.Goto -> listOf(t.targetBlockId).filter { it in allSet }
                    is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId).filter { it in allSet }
                    else -> emptyList()
                }
            }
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
            fnById = fnById,
            reachableBlocksByFn = reachableBlocksByFn,
            contracts = contracts,
            budgets = budgets,
            diagnostics = diagnostics,
        )

        // 5. C5: Independently validate CALLER_SLOT callees (single non-loop directly returned slot, no mixed returns!)
        val callerSlotSpecs = LinkedHashMap<String, CallerSlotSpec>()
        for (fid in reachableFns) {
            if (fid !in callerSlotFunctions) continue
            val fn = fnById.getValue(fid)
            val li = loopInfoByFn.getValue(fid)
            val retOrigins = independentSummaries[fid]?.returnAliases.orEmpty()
            val localPrefix = "alloc:${fn.id}:slot_"
            val retLocals = retOrigins.filter { it.startsWith(localPrefix) }
            val retNonLocals = retOrigins.filter { !it.startsWith(localPrefix) }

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
                val slotId = retLocals.single().removePrefix(localPrefix).toIntOrNull()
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
                                callerSlotSpecs[fid] = CallerSlotSpec(slotId, allocStmt.length, bytes)
                            } catch (ex: StorageOverflowException) {
                                diagnostics += ex.diagnostic
                            }
                        }
                    }
                }
            }
        }

        // 6. Independently collect ALL expected allocation sites & validate fn.arraySlots consistency (C1, C5, M3)
        val expectedSites = LinkedHashMap<String, ExpectedSite>()
        for (g in module.globals) {
            try {
                val abi = StorageAbi.layoutOf(g.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes)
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

        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            val li = loopInfoByFn.getValue(fid)
            val ownSpec = callerSlotSpecs[fid]

            // M3: Check fn.arraySlots uniqueness & exact match against AllocIntArray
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
            val seenAllocSlots = HashSet<Int>()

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
                                    val isDelegated = ownSpec != null && ownSpec.returnedSlotId == stmt.slotId && !inLoop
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
                                    requiredAlignment = 4L,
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
                    val lay = StorageAbi.layoutOf(l.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes)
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
                reachableBlocks = reachableBlocksByFn.getValue(fid),
                allocBySiteId = allocBySiteId,
                independentSummaries = independentSummaries,
                ownCallerSlotSpec = callerSlotSpecs[fid],
                callerSlotSpecs = callerSlotSpecs,
                contracts = contracts,
                budgets = budgets,
                independentLivePtsOut = independentLivePts,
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
     * C4: Independent monotone CFG fixed-point interprocedural summary engine inside validator.
     */
    private fun computeIndependentSummaries(
        reachableFns: Set<String>,
        fnById: Map<String, IrFunction>,
        reachableBlocksByFn: Map<String, List<IrBlock>>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        diagnostics: MutableList<StorageDiagnostic>,
    ): Map<String, ValFunctionSummary> {
        val summaries = LinkedHashMap<String, ValFunctionSummary>()
        for (fid in reachableFns) summaries[fid] = ValFunctionSummary(emptySet(), emptySet())

        fun atomOrigins(atom: IrAtom, env: Map<String, Set<String>>): Set<String> = when (atom) {
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.GlobalRef -> setOf("global:${atom.globalId}")
            else -> emptySet()
        }

        fun mergeMaps(a: Map<String, Set<String>>?, b: Map<String, Set<String>>): Map<String, Set<String>> {
            if (a == null) return b
            val m = LinkedHashMap<String, MutableSet<String>>()
            for ((k, v) in a) m.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b) m.getOrPut(k) { LinkedHashSet() }.addAll(v)
            return m.mapValues { it.value.toSet() }
        }

        var globalChanged = true
        var globalIter = 0
        while (globalChanged && globalIter < budgets.maxFixpointIterations) {
            globalChanged = false
            globalIter++
            for (fid in reachableFns) {
                val fn = fnById.getValue(fid)
                val blocks = reachableBlocksByFn.getValue(fid)
                if (blocks.isEmpty()) continue
                val blockIds = blocks.map { it.id }.toSet()
                val inPts = LinkedHashMap<Int, Map<String, Set<String>>>()
                val outPts = LinkedHashMap<Int, Map<String, Set<String>>>()
                inPts[blocks.first().id] = fn.params.associate { "p:${it.index}" to setOf("param:${it.index}") }

                var innerChanged = true
                var innerIter = 0
                while (innerChanged && innerIter < budgets.maxFixpointIterations) {
                    innerChanged = false
                    innerIter++
                    for (blk in blocks) {
                        val start = inPts[blk.id] ?: continue
                        val env = LinkedHashMap<String, Set<String>>(start)
                        for (stmt in blk.statements) {
                            when (stmt) {
                                is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                                is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomOrigins(stmt.expr.atom, env) else emptySet()
                                is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomOrigins(stmt.value, env)
                                is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomOrigins(stmt.value, env)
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
                                    env["t:${stmt.destTempId}"] = out
                                }
                                is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                                else -> Unit
                            }
                        }
                        if (env != outPts[blk.id]) {
                            outPts[blk.id] = env
                            innerChanged = true
                        }
                        val succs = when (val t = blk.terminator) {
                            is IrTerminator.Goto -> listOf(t.targetBlockId)
                            is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                            else -> emptyList()
                        }
                        for (s in succs) {
                            if (s !in blockIds) continue
                            val joined = mergeMaps(inPts[s], env)
                            if (joined != inPts[s]) {
                                inPts[s] = joined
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
                    val env = LinkedHashMap<String, Set<String>>(inPts[blk.id].orEmpty())
                    for (stmt in blk.statements) {
                        when (stmt) {
                            is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                            is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomOrigins(stmt.expr.atom, env) else emptySet()
                            is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomOrigins(stmt.value, env)
                            is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomOrigins(stmt.value, env)
                            is IrStmt.StoreGlobal -> {
                                for (o in atomOrigins(stmt.value, env)) {
                                    if (o.startsWith("param:")) retParams += o.removePrefix("param:").toInt()
                                }
                            }
                            is IrStmt.Call -> {
                                val cs = summaries[stmt.targetFunctionId]
                                if (cs != null) {
                                    for (rp in cs.retainedParams) {
                                        val arg = stmt.args.getOrNull(rp) ?: continue
                                        for (o in atomOrigins(arg, env)) {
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
                                            for (o in atomOrigins(stmt.args[i], env)) {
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

    private fun independentlyVerifyFunction(
        fn: IrFunction,
        reachableBlocks: List<IrBlock>,
        allocBySiteId: Map<String, PlannedAllocation>,
        independentSummaries: Map<String, ValFunctionSummary>,
        ownCallerSlotSpec: CallerSlotSpec?,
        callerSlotSpecs: Map<String, CallerSlotSpec>,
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
                else -> emptyList()
            }
        }

        val entryId = reachableBlocks.first().id
        val ptsIn = LinkedHashMap<Int, Map<String, Set<String>>>()
        val ptsOut = LinkedHashMap<Int, Map<String, Set<String>>>()
        ptsIn[entryId] = fn.params.associate { "p:${it.index}" to setOf("param:${it.index}") }

        fun atomSites(atom: IrAtom, env: Map<String, Set<String>>): Set<String> = when (atom) {
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.GlobalRef -> setOf("global:${atom.globalId}")
            else -> emptySet()
        }

        fun mergeMaps(a: Map<String, Set<String>>?, b: Map<String, Set<String>>): Map<String, Set<String>> {
            if (a == null) return b
            val m = LinkedHashMap<String, MutableSet<String>>()
            for ((k, v) in a) m.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b) m.getOrPut(k) { LinkedHashSet() }.addAll(v)
            return m.mapValues { it.value.toSet() }
        }

        fun resolveCallDestSites(blkId: Int, stmtIdx: Int, stmt: IrStmt.Call, env: Map<String, Set<String>>): Set<String> {
            val out = LinkedHashSet<String>()
            if (stmt.targetFunctionId in callerSlotSpecs) {
                out += "callslot:${fn.id}:b${blkId}_s${stmtIdx}"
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
            return out
        }

        var changed = true
        var iter = 0
        while (changed && iter < budgets.maxFixpointIterations) {
            changed = false
            iter++
            for (blk in reachableBlocks) {
                val start = ptsIn[blk.id] ?: continue
                val env = LinkedHashMap(start)
                for ((i, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                        is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomSites(stmt.expr.atom, env) else emptySet()
                        is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomSites(stmt.value, env)
                        is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomSites(stmt.value, env)
                        is IrStmt.Call -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = resolveCallDestSites(blk.id, i, stmt, env)
                        is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                        else -> Unit
                    }
                }
                if (env != ptsOut[blk.id]) {
                    ptsOut[blk.id] = env
                    changed = true
                }
                for (s in succs[blk.id].orEmpty()) {
                    val joined = mergeMaps(ptsIn[s], env)
                    if (joined != ptsIn[s]) {
                        ptsIn[s] = joined
                        changed = true
                    }
                }
            }
        }
        if (changed) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                span = fn.span,
                summary = "Independent validator: points-to fixed-point in '${fn.kotlinName}' failed to converge within ${budgets.maxFixpointIterations} iterations",
            )
        }

        // Independent backward liveness over reachable CFG (C4: fail closed if non-convergent!)
        val liveIn = LinkedHashMap<Int, Set<String>>()
        val liveOut = LinkedHashMap<Int, Set<String>>()
        for (b in reachableBlocks) {
            liveIn[b.id] = emptySet()
            liveOut[b.id] = emptySet()
        }

        fun readKeys(atom: IrAtom?): Set<String> = when (atom) {
            is IrAtom.TempRef -> setOf("t:${atom.tempId}")
            is IrAtom.LocalRef -> setOf("l:${atom.localId}")
            is IrAtom.ParamRef -> setOf("p:${atom.paramIndex}")
            else -> emptySet()
        }

        fun usesOf(stmt: IrStmt): Set<String> = when (stmt) {
            is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                is IrExpr.Atom -> readKeys(e.atom)
                is IrExpr.Unary -> readKeys(e.operand)
                is IrExpr.Binary -> readKeys(e.left) + readKeys(e.right)
                is IrExpr.Cast -> readKeys(e.operand)
                is IrExpr.ArrayLen -> readKeys(e.array)
                is IrExpr.ArrayGet -> readKeys(e.array) + readKeys(e.index)
            }
            is IrStmt.AssignTemp -> readKeys(stmt.value)
            is IrStmt.StoreLocal -> readKeys(stmt.value)
            is IrStmt.StoreGlobal -> readKeys(stmt.value)
            is IrStmt.AllocIntArray -> emptySet()
            is IrStmt.ArraySet -> readKeys(stmt.array) + readKeys(stmt.index) + readKeys(stmt.value)
            is IrStmt.Call -> stmt.args.flatMapTo(LinkedHashSet()) { readKeys(it) }
            is IrStmt.IntrinsicCall -> stmt.args.flatMapTo(LinkedHashSet()) { readKeys(it) }
        }

        fun defOf(stmt: IrStmt): String? = when (stmt) {
            is IrStmt.EvalTemp -> "t:${stmt.tempId}"
            is IrStmt.AssignTemp -> "t:${stmt.tempId}"
            is IrStmt.StoreLocal -> "l:${stmt.localId}"
            is IrStmt.AllocIntArray -> "t:${stmt.destTempId}"
            is IrStmt.Call -> stmt.destTempId?.let { "t:$it" }
            is IrStmt.IntrinsicCall -> stmt.destTempId?.let { "t:$it" }
            else -> null
        }

        fun termReadKeys(t: IrTerminator): Set<String> = when (t) {
            is IrTerminator.Branch -> readKeys(t.condition)
            is IrTerminator.Return -> readKeys(t.value)
            else -> emptySet()
        }

        var lChanged = true
        var lIter = 0
        while (lChanged && lIter < budgets.maxFixpointIterations) {
            lChanged = false
            lIter++
            for (b in reachableBlocks.asReversed()) {
                val out = LinkedHashSet<String>()
                for (s in succs[b.id].orEmpty()) out.addAll(liveIn[s].orEmpty())
                val cur = LinkedHashSet(out)
                cur.addAll(termReadKeys(b.terminator))
                for (stmt in b.statements.asReversed()) {
                    defOf(stmt)?.let { cur.remove(it) }
                    cur.addAll(usesOf(stmt))
                }
                if (out != liveOut[b.id] || cur != liveIn[b.id]) {
                    liveOut[b.id] = out
                    liveIn[b.id] = cur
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

        val fnSitePts = LinkedHashMap<String, MutableSet<Int>>()
        val localPrefix = "alloc:${fn.id}:slot_"
        val callSlotPrefix = "callslot:${fn.id}:"
        fun isOwnedSite(siteId: String): Boolean = siteId.startsWith(localPrefix) || siteId.startsWith(callSlotPrefix)

        for (blk in reachableBlocks) {
            val env = LinkedHashMap(ptsIn[blk.id].orEmpty())
            val envBefore = ArrayList<Map<String, Set<String>>>(blk.statements.size + 1)
            for ((i, stmt) in blk.statements.withIndex()) {
                envBefore += HashMap(env)
                when (stmt) {
                    is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                    is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomSites(stmt.expr.atom, env) else emptySet()
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomSites(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomSites(stmt.value, env)
                    is IrStmt.Call -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = resolveCallDestSites(blk.id, i, stmt, env)
                    is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                    else -> Unit
                }
            }
            envBefore += HashMap(env)

            val liveAfterArr = Array<Set<String>>(blk.statements.size) { emptySet() }
            val liveBeforeArr = Array<Set<String>>(blk.statements.size) { emptySet() }
            val curLive = LinkedHashSet<String>(liveOut[blk.id].orEmpty())
            curLive.addAll(termReadKeys(blk.terminator))
            val liveAtTerm = HashSet(curLive)
            for (i in blk.statements.indices.reversed()) {
                liveAfterArr[i] = HashSet(curLive)
                defOf(blk.statements[i])?.let { curLive.remove(it) }
                curLive.addAll(usesOf(blk.statements[i]))
                liveBeforeArr[i] = HashSet(curLive)
            }

            fun checkBorrowLive(atom: IrAtom, pt: Int, pts: Map<String, Set<String>>, span: SourceSpan) {
                for (siteId in atomSites(atom, pts)) {
                    if (!isOwnedSite(siteId)) continue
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
                val liveHere = liveBeforeArr[i] + liveAfterArr[i]
                for (vk in liveHere) {
                    for (siteId in pts[vk].orEmpty()) {
                        if (isOwnedSite(siteId)) fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
                    }
                }

                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
                        fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
                        val leaked = liveBeforeArr[i].any { vk -> siteId in pts[vk].orEmpty() }
                        if (leaked) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                span = stmt.span,
                                summary = "Independent validator: loop-reallocated '$siteId' still has a live reference at re-allocation",
                            )
                        }
                    }
                    is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                        is IrExpr.ArrayGet -> checkBorrowLive(e.array, pt, pts, stmt.span)
                        is IrExpr.ArrayLen -> checkBorrowLive(e.array, pt, pts, stmt.span)
                        else -> Unit
                    }
                    is IrStmt.ArraySet -> checkBorrowLive(stmt.array, pt, pts, stmt.span)
                    is IrStmt.Call -> {
                        if (stmt.targetFunctionId in callerSlotSpecs) {
                            val callSiteId = "callslot:${fn.id}:b${blk.id}_s${i}"
                            fnSitePts.getOrPut(callSiteId) { LinkedHashSet() }.add(pt)
                            val leaked = liveBeforeArr[i].any { vk -> callSiteId in pts[vk].orEmpty() }
                            if (leaked) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = stmt.span,
                                    summary = "Independent validator: loop caller-slot '$callSiteId' still has a live reference across loop back-edge",
                                )
                            }
                        }
                        val calleeSum = independentSummaries[stmt.targetFunctionId]
                        stmt.args.forEachIndexed { idx, arg ->
                            checkBorrowLive(arg, pt, pts, stmt.span)
                            if (calleeSum != null && idx in calleeSum.retainedParams) {
                                for (s in atomSites(arg, pts)) {
                                    if (isOwnedSite(s)) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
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
                                    for (s in atomSites(arg, pts)) {
                                        if (isOwnedSite(s)) {
                                            diagnostics += StorageDiagnostic(
                                                code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                                span = stmt.span,
                                                summary = "Independent validator: local/caller-slot storage '$s' retained by native binding '${stmt.intrinsicId}'",
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is IrStmt.StoreGlobal -> {
                        for (s in atomSites(stmt.value, pts)) {
                            if (isOwnedSite(s)) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                                    span = stmt.span,
                                    summary = "Independent validator: local/caller-slot storage '$s' escapes into static global '${stmt.globalId}'",
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }

            // Terminator liveness & return escape check (C5: only the single allowed CALLER_SLOT may be returned!)
            val termPt = pointOf.getValue(blk.id to blk.statements.size)
            val termPts = envBefore[blk.statements.size]
            for (vk in liveAtTerm) {
                for (siteId in termPts[vk].orEmpty()) {
                    if (isOwnedSite(siteId)) fnSitePts.getOrPut(siteId) { LinkedHashSet() }.add(termPt)
                }
            }
            val term = blk.terminator
            if (term is IrTerminator.Return && term.value != null) {
                val allowedSite = ownCallerSlotSpec?.let { "alloc:${fn.id}:slot_${it.returnedSlotId}" }
                for (s in atomSites(term.value, termPts)) {
                    if (isOwnedSite(s) && s != allowedSite) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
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
        for ((regionName, list) in byRegion) {
            for (i in list.indices) {
                val a = list[i]
                if (a.sizeBytes <= 0L || a.offsetBytes < 0L) continue
                val aEnd = try {
                    StorageMath.checkedAdd(a.offsetBytes, a.sizeBytes, a.span, "overlap check '${a.siteId}'")
                } catch (ex: StorageOverflowException) {
                    diagnostics += ex.diagnostic
                    continue
                }
                for (j in i + 1 until list.size) {
                    val b = list[j]
                    if (b.sizeBytes <= 0L || b.offsetBytes < 0L) continue
                    val bEnd = try {
                        StorageMath.checkedAdd(b.offsetBytes, b.sizeBytes, b.span, "overlap check '${b.siteId}'")
                    } catch (ex: StorageOverflowException) {
                        diagnostics += ex.diagnostic
                        continue
                    }

                    val bytesOverlap = a.offsetBytes < bEnd && b.offsetBytes < aEnd
                    if (!bytesOverlap) continue

                    val sameOwner = a.ownerFunctionId == b.ownerFunctionId
                    if (sameOwner) {
                        val intervalOverlap = !(a.liveEndPoint < b.liveStartPoint || b.liveEndPoint < a.liveStartPoint)
                        val ptsA = independentLivePts[a.siteId]
                        val ptsB = independentLivePts[b.siteId]
                        val cfgPtsOverlap = ptsA != null && ptsB != null && (ptsA intersect ptsB).isNotEmpty()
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
