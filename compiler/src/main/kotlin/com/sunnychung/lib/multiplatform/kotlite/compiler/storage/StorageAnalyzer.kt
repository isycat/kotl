package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Phase 6A + 6B Storage Analyzer over lowered [IrModule] (hardened for C2, C4, C5, H1, H3, M2, M3).
 */
object StorageAnalyzer {

    private sealed interface IrOrigin {
        val originId: String
        val scope: StorageScopeKind

        data class ArraySlot(
            val fnId: String,
            val slotId: Int,
            override val scope: StorageScopeKind,
        ) : IrOrigin {
            override val originId: String = "alloc:$fnId:slot_$slotId"
        }

        data class Param(
            val fnId: String,
            val paramIndex: Int,
        ) : IrOrigin {
            override val originId: String = "param:$paramIndex"
            override val scope: StorageScopeKind = StorageScopeKind.CALLER_SLOT
        }

        data class Global(val globalId: String) : IrOrigin {
            override val originId: String = "global:$globalId"
            override val scope: StorageScopeKind = StorageScopeKind.STATIC_STARTUP
        }

        data class CallerResult(
            val ownerFnId: String,
            val siteId: String,
            override val scope: StorageScopeKind,
            val span: SourceSpan,
            val byteSize: Long,
        ) : IrOrigin {
            override val originId: String = siteId
        }
    }

    private data class FunctionCfgInfo(
        val fn: IrFunction,
        val reachableBlocks: List<IrBlock>,
        val blockById: Map<Int, IrBlock>,
        val succs: Map<Int, List<Int>>,
        val loopBlocks: Set<Int>,
        val backEdges: Set<Pair<Int, Int>>,
        val pointOf: Map<Pair<Int, Int>, Int>,
    )

    private data class CallerSlotCalleeContract(
        val returnedSlotId: Int,
        val elementLength: Int,
        val byteSize: Long,
    )

    fun analyze(
        module: IrModule,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
        contracts: Map<String, StorageBindingContract> = StandardStorageContracts.ALL,
        compilerFlags: List<String> = budgets.compilerFlags,
        callerSlotFunctions: Set<String> = emptySet(),
    ): StorageAnalysisResult {
        val diagnostics = mutableListOf<StorageDiagnostic>()
        val fnById = module.functions.associateBy { it.id }
        val globalById = module.globals.associateBy { it.id }

        val entryFn = fnById[module.entryFunctionId]
        if (entryFn == null) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                span = null,
                summary = "Entry function '${module.entryFunctionId}' missing from IrModule",
                remediationHint = "Compile a module containing a valid closed entry function.",
            )
            return StorageAnalysisResult(false, null, emptyList(), diagnostics)
        }

        // 1. Precompute CFGs with Tarjan SCC loop detection strictly over reachable blocks (H1)
        val cfgByFn = LinkedHashMap<String, FunctionCfgInfo>()
        for (fn in module.functions) {
            cfgByFn[fn.id] = buildCfg(fn)
        }

        // 2. Closed call-graph traversal from entry + global initializers (M3)
        val reachableFns = LinkedHashSet<String>()
        val callPathToFn = LinkedHashMap<String, List<String>>()
        val directCallees = LinkedHashMap<String, MutableSet<String>>()
        val callGraphEdges = mutableListOf<CallGraphEdge>()
        val intrinsicCallsByFn = LinkedHashMap<String, MutableList<Pair<IrStmt.IntrinsicCall, Boolean>>>()
        val initRootIds = LinkedHashSet<String>()

        val bfs = ArrayDeque<String>()
        fun enqueueRoot(fid: String, path: List<String>) {
            if (fid in fnById && reachableFns.add(fid)) {
                callPathToFn[fid] = path
                bfs.addLast(fid)
            }
        }

        enqueueRoot(entryFn.id, listOf(entryFn.kotlinName))
        for (g in module.globals) {
            val initId = g.initFunctionId
            if (initId != null) {
                val initFn = fnById[initId]
                if (initFn == null) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                        span = g.span,
                        summary = "Global '${g.kotlinName}' references unresolved initializer '$initId'",
                        callPath = listOf("<init>", g.kotlinName, initId),
                        remediationHint = "Ensure global initializer functions are lowered into the closed IR module.",
                    )
                } else {
                    initRootIds += initId
                    enqueueRoot(initId, listOf("<init>", initFn.kotlinName))
                }
            }
        }

        while (bfs.isNotEmpty()) {
            val fid = bfs.removeFirst()
            val cfg = cfgByFn.getValue(fid)
            val callees = directCallees.getOrPut(fid) { LinkedHashSet() }
            val intrList = intrinsicCallsByFn.getOrPut(fid) { mutableListOf() }

            for (blk in cfg.reachableBlocks) {
                val inLoop = blk.id in cfg.loopBlocks
                for (stmt in blk.statements) {
                    when (stmt) {
                        is IrStmt.Call -> {
                            val target = fnById[stmt.targetFunctionId]
                            if (target == null) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                    span = stmt.span,
                                    summary = "Opaque or unresolved call to '${stmt.targetFunctionId}'",
                                    callPath = callPathToFn.getValue(fid) + stmt.targetFunctionId,
                                    remediationHint = "All reachable functions must be statically resolved in the closed call graph.",
                                )
                            } else {
                                callees += target.id
                                callGraphEdges += CallGraphEdge(
                                    callerId = fid,
                                    calleeId = target.id,
                                    isIntrinsic = false,
                                    callSiteSpan = stmt.span,
                                    inLoop = inLoop,
                                )
                                if (reachableFns.add(target.id)) {
                                    callPathToFn[target.id] = callPathToFn.getValue(fid) + target.kotlinName
                                    bfs.addLast(target.id)
                                }
                            }
                        }
                        is IrStmt.IntrinsicCall -> {
                            intrList += stmt to inLoop
                            val contract = contracts[stmt.intrinsicId]
                            if (contract == null || !contract.modeled) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.UNMODELED_NATIVE_BINDING,
                                    span = stmt.span,
                                    summary = "Call to unmodeled native binding '${stmt.intrinsicId}'",
                                    originDetail = "binding '${stmt.intrinsicId}' lacks a reviewed StorageBindingContract",
                                    callPath = callPathToFn.getValue(fid) + stmt.intrinsicId,
                                    remediationHint = "Provide a versioned, modeled StorageBindingContract declaring ownership, retention, and stack bounds.",
                                )
                            } else if (contract.allocatesNativeHeap) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.UNMODELED_NATIVE_BINDING,
                                    span = stmt.span,
                                    summary = "Native binding '${stmt.intrinsicId}' allocates from native heap",
                                    originDetail = "contract '${contract.bindingId}' v${contract.contractVersion} sets allocatesNativeHeap=true",
                                    callPath = callPathToFn.getValue(fid) + stmt.intrinsicId,
                                    remediationHint = "Native heap allocation is forbidden in the strict storage profile; pass bounded caller storage instead.",
                                )
                            } else {
                                callGraphEdges += CallGraphEdge(
                                    callerId = fid,
                                    calleeId = stmt.intrinsicId,
                                    isIntrinsic = true,
                                    callSiteSpan = stmt.span,
                                    inLoop = inLoop,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // 3. Reject direct or mutual recursion without proven tailrec transformation (KOTL-XMM-003)
        detectRecursion(reachableFns, directCallees, fnById, callPathToFn, diagnostics)

        // 4. Context-sensitive call-context discovery from entry + global initializers (M3) with explicit cap (KOTL-XMM-011)
        val contextsByFn = LinkedHashMap<String, LinkedHashSet<String>>()
        val ctxQueue = ArrayDeque<Pair<String, String>>()
        val allRoots = linkedSetOf(entryFn.id) + initRootIds
        for (rootId in allRoots) {
            if (rootId in reachableFns) {
                contextsByFn.getOrPut(rootId) { LinkedHashSet() }.add("root")
                ctxQueue.addLast(rootId to "root")
            }
        }
        var ctxSteps = 0
        var ctxLimitHit = false
        while (ctxQueue.isNotEmpty() && !ctxLimitHit) {
            ctxSteps++
            if (ctxSteps > budgets.maxFixpointIterations * 8) {
                ctxLimitHit = true
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                    span = entryFn.span,
                    summary = "Call-context expansion exceeded analysis limit",
                    remediationHint = "Simplify call fan-out or specialize call sites.",
                )
                break
            }
            val (fid, parentTag) = ctxQueue.removeFirst()
            val cfg = cfgByFn[fid] ?: continue
            var callOrdinal = 0
            for (blk in cfg.reachableBlocks) {
                for (stmt in blk.statements) {
                    if (stmt is IrStmt.Call && stmt.targetFunctionId in fnById) {
                        val argShape = stmt.args.joinToString(",") { a ->
                            when (a) {
                                is IrAtom.ParamRef -> "P${a.paramIndex}"
                                is IrAtom.LocalRef -> "L${a.localId}"
                                is IrAtom.TempRef -> "T${a.tempId}"
                                is IrAtom.GlobalRef -> "G:${a.globalId}"
                                else -> "C"
                            }
                        }
                        val ctxKey = "$fid#$callOrdinal($argShape)[$parentTag]"
                        callOrdinal++
                        val set = contextsByFn.getOrPut(stmt.targetFunctionId) { LinkedHashSet() }
                        if (ctxKey !in set) {
                            if (set.size >= budgets.maxContextsPerFunction) {
                                ctxLimitHit = true
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                                    span = stmt.span,
                                    summary = "Call-context cap (${budgets.maxContextsPerFunction}) exceeded for '${stmt.targetFunctionId}'",
                                    callPath = (callPathToFn[fid] ?: listOf(cfg.fn.kotlinName)) + stmt.targetFunctionId,
                                    remediationHint = "Widened to unknown and failed closed; reduce distinct call contexts.",
                                )
                                break
                            }
                            set += ctxKey
                            ctxQueue.addLast(stmt.targetFunctionId to ctxKey)
                        }
                    }
                }
                if (ctxLimitHit) break
            }
        }

        // 5. Monotone CFG fixed-point interprocedural summary computation (C2, C4)
        val summaries = LinkedHashMap<String, FunctionStorageSummary>()
        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            summaries[fid] = FunctionStorageSummary(
                functionId = fid,
                kotlinName = fn.kotlinName,
                contextCount = contextsByFn[fid]?.size ?: 1,
                returnAliasOrigins = emptySet(),
                retainedParamIndices = emptySet(),
                writtenLocations = emptySet(),
                capturedCells = emptySet(),
                allocationSiteIds = emptyList(),
                callbackMultiplicity = emptyMap(),
                acquiredResources = emptySet(),
                releasedResources = emptySet(),
                ownFrameBytes = 0L,
                peakScratchBytes = 0L,
                transitiveFrameBytes = 0L,
                outputMaxBytes = computeOutputMaxBytes(fn, budgets),
                hasFailureEdges = false,
                usesCallerResultSlot = fid in callerSlotFunctions,
            )
        }

        var sumChanged = true
        var sumIter = 0
        var sumLimitHit = false
        while (sumChanged && sumIter < budgets.maxFixpointIterations && !sumLimitHit) {
            sumChanged = false
            sumIter++
            for (fid in reachableFns) {
                val cfg = cfgByFn.getValue(fid)
                val (next, converged) = computeIrFunctionSummaryMonotone(
                    cfg = cfg,
                    summaries = summaries,
                    contracts = contracts,
                    budgets = budgets,
                    contextCount = contextsByFn[fid]?.size ?: 1,
                    usesCallerSlot = fid in callerSlotFunctions,
                )
                if (!converged) {
                    sumLimitHit = true
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                        span = cfg.fn.span,
                        summary = "Intraprocedural summary CFG fixed-point in '${cfg.fn.kotlinName}' exceeded ${budgets.maxFixpointIterations} iterations",
                        callPath = callPathToFn[fid] ?: listOf(cfg.fn.kotlinName),
                        remediationHint = "Simplify alias flow inside '${cfg.fn.kotlinName}'.",
                    )
                    break
                }
                if (next != summaries[fid]) {
                    summaries[fid] = next
                    sumChanged = true
                }
            }
        }
        if (sumChanged && !sumLimitHit) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                span = entryFn.span,
                summary = "IR function summary fixed-point did not converge within ${budgets.maxFixpointIterations} iterations",
                remediationHint = "Simplify mutually dependent call summaries.",
            )
        }

        // 5b. C5: Validate CALLER_SLOT callees strictly!
        // Only a single non-loop directly-returned AllocIntArray is admitted as CALLER_SLOT;
        // mixed returns (param/global + alloc) or loop-allocated returns are REJECTED (KOTL-XMM-004)!
        val callerSlotContracts = LinkedHashMap<String, CallerSlotCalleeContract>()
        for (fid in reachableFns) {
            if (fid !in callerSlotFunctions) continue
            val cfg = cfgByFn.getValue(fid)
            val fn = cfg.fn
            val callPath = callPathToFn[fid] ?: listOf(fn.kotlinName)
            val retOrigins = summaries[fid]?.returnAliasOrigins.orEmpty()
            val localPrefix = "alloc:${fn.id}:slot_"
            val returnedLocalSlots = retOrigins.filter { it.startsWith(localPrefix) }
            val returnedNonLocal = retOrigins.filter { !it.startsWith(localPrefix) }

            if (returnedLocalSlots.isNotEmpty() && returnedNonLocal.isNotEmpty()) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = fn.span,
                    summary = "Caller-slot function '${fn.kotlinName}' mixes newly allocated local IntArray with non-local alias(es) ${returnedNonLocal.joinToString(", ")}",
                    originDetail = "returned origins: ${retOrigins.sorted().joinToString(", ")}",
                    retentionDetail = "cannot mix caller-provided slot allocation with aliased parameter/global returns without corrupting aliasing or escaping",
                    callPath = callPath,
                    remediationHint = "Return either strictly a newly constructed caller-slot array or strictly an aliased input parameter.",
                    siteId = returnedLocalSlots.first(),
                )
                continue
            }
            if (returnedLocalSlots.size > 1) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = fn.span,
                    summary = "Caller-slot function '${fn.kotlinName}' returns multiple distinct local allocations (${returnedLocalSlots.joinToString(", ")})",
                    callPath = callPath,
                    remediationHint = "Construct the caller-provided result in a single bounded allocation site.",
                    siteId = returnedLocalSlots.first(),
                )
                continue
            }
            if (returnedLocalSlots.size == 1) {
                val retSiteId = returnedLocalSlots.single()
                val slotId = retSiteId.removePrefix(localPrefix).toIntOrNull()
                if (slotId != null) {
                    val allocLoc = cfg.reachableBlocks.firstNotNullOfOrNull { blk ->
                        blk.statements.firstOrNull { it is IrStmt.AllocIntArray && it.slotId == slotId }?.let { blk to (it as IrStmt.AllocIntArray) }
                    }
                    if (allocLoc != null) {
                        val (blk, allocStmt) = allocLoc
                        if (blk.id in cfg.loopBlocks) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                span = allocStmt.span,
                                summary = "Caller-slot function '${fn.kotlinName}' allocates returned IntArray(${allocStmt.length}) inside a loop",
                                originDetail = "$retSiteId at ${allocStmt.span.file}:${allocStmt.span.line}",
                                retentionDetail = "loop-allocated storage cannot be bound to a single caller result slot",
                                callPath = callPath,
                                remediationHint = "Move the returned IntArray allocation outside the loop.",
                                siteId = retSiteId,
                            )
                        } else if (allocStmt.length in 0..budgets.maxStaticArrayLength) {
                            try {
                                val bytes = StorageMath.checkedMul(allocStmt.length.toLong(), 4L, allocStmt.span, "CALLER_SLOT '${fn.kotlinName}'")
                                callerSlotContracts[fid] = CallerSlotCalleeContract(slotId, allocStmt.length, bytes)
                            } catch (ex: StorageOverflowException) {
                                diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = retSiteId)
                            }
                        }
                    }
                }
            }
        }

        // 6. Per-function points-to, backward liveness (with loop back-edge check!), escape verification,
        //    CALLER_SLOT materialization at call sites, and allocation origin creation.
        val originsBySiteId = LinkedHashMap<String, AllocationOrigin>()
        val siteLivePoints = LinkedHashMap<String, Set<Int>>()
        val siteLiveRange = LinkedHashMap<String, Pair<Int, Int>>()

        // Static globals first
        for (g in module.globals) {
            try {
                val abi = StorageAbi.layoutOf(g.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes)
                val alignedSize = if (abi.sizeBytes == 0L) 0L else StorageMath.checkedAlignUp(
                    abi.sizeBytes,
                    abi.alignmentBytes,
                    g.span,
                    "global '${g.kotlinName}'",
                )
                val siteId = "global:${g.id}"
                originsBySiteId[siteId] = AllocationOrigin(
                    siteId = siteId,
                    functionId = "<static>",
                    blockId = null,
                    stmtIndex = null,
                    span = g.span,
                    scope = StorageScopeKind.STATIC_STARTUP,
                    elementCount = 1L,
                    elementSizeBytes = abi.sizeBytes,
                    headerBytes = 0L,
                    transitivePayloadBytes = 0L,
                    alignmentBytes = abi.alignmentBytes,
                    totalBytes = alignedSize,
                    zeroInitializedOnReuse = false,
                    inFunctionFrame = false,
                    description = "global ${g.kotlinName}: ${g.type.displayName}",
                )
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic.copy(siteId = "global:${g.id}")
            }
        }

        val scalarFrameBytesByFn = LinkedHashMap<String, Long>()
        for (fid in reachableFns) {
            val cfg = cfgByFn.getValue(fid)
            val callPath = callPathToFn[fid] ?: listOf(cfg.fn.kotlinName)
            val ownCallerSlotContract = callerSlotContracts[fid]

            // M3: Validate fn.arraySlots uniqueness and consistency against AllocIntArray statements
            validateFunctionArraySlots(cfg, callPath, diagnostics)

            // Account scalar/slice locals frame overhead
            try {
                var scalarCursor = 0L
                for (l in cfg.fn.locals) {
                    val lay = StorageAbi.layoutOf(l.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes)
                    if (lay.sizeBytes > 0L) {
                        scalarCursor = StorageMath.checkedAlignUp(scalarCursor, lay.alignmentBytes, l.span, "local '${l.name}'")
                        scalarCursor = StorageMath.checkedAdd(scalarCursor, lay.sizeBytes, l.span, "local '${l.name}'")
                    }
                }
                scalarFrameBytesByFn[fid] = scalarCursor
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic.copy(callPath = callPath)
                scalarFrameBytesByFn[fid] = 0L
            }

            analyzeIrFunctionBody(
                cfg = cfg,
                callPath = callPath,
                fnById = fnById,
                globalById = globalById,
                summaries = summaries,
                contracts = contracts,
                budgets = budgets,
                ownCallerSlotContract = ownCallerSlotContract,
                callerSlotContracts = callerSlotContracts,
                originsBySiteId = originsBySiteId,
                siteLivePoints = siteLivePoints,
                siteLiveRange = siteLiveRange,
                diagnostics = diagnostics,
            )
        }

        // 7. Deterministic aligned offset assignment, conflict-free scratch packing, transitive peaks (H3) & exact budgets!
        val regions = mutableListOf<PlannedRegion>()
        val plannedAllocations = mutableListOf<PlannedAllocation>()
        var peakStaticBytes = 0L
        var peakScratchBytes = 0L
        var maxEstimatedIrFrameBytes = 0L

        try {
            val staticOrigins = originsBySiteId.values.filter { it.scope == StorageScopeKind.STATIC_STARTUP }
            var staticCursor = 0L
            var staticAlign = 1L
            for (origin in staticOrigins) {
                staticCursor = StorageMath.checkedAlignUp(staticCursor, origin.alignmentBytes, origin.span, "static offset")
                val off = staticCursor
                staticCursor = StorageMath.checkedAdd(staticCursor, origin.totalBytes, origin.span, "static size")
                staticAlign = maxOf(staticAlign, origin.alignmentBytes)
                plannedAllocations += PlannedAllocation(
                    siteId = origin.siteId,
                    scope = origin.scope,
                    region = "static_data",
                    regionKind = StorageRegionKind.STATIC_DATA,
                    offsetBytes = off,
                    sizeBytes = origin.totalBytes,
                    alignmentBytes = origin.alignmentBytes,
                    liveStartPoint = 0,
                    liveEndPoint = Int.MAX_VALUE,
                    reusableSlotGroup = null,
                    ownerFunctionId = origin.functionId,
                    span = origin.span,
                    zeroInitializedOnReuse = false,
                    inFunctionFrame = false,
                )
            }
            peakStaticBytes = staticCursor
            if (staticOrigins.isNotEmpty() || peakStaticBytes > 0L) {
                regions += PlannedRegion(
                    name = "static_data",
                    kind = StorageRegionKind.STATIC_DATA,
                    ownerFunctionId = null,
                    sizeBytes = peakStaticBytes,
                    alignmentBytes = staticAlign,
                    capacityLimitBytes = budgets.maxStaticRamBytes,
                    inFunctionFrame = false,
                )
            }
            if (peakStaticBytes > budgets.maxStaticRamBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = staticOrigins.lastOrNull()?.span ?: entryFn.span,
                    summary = "Static RAM requirement ($peakStaticBytes bytes) exceeds maxStaticRamBytes (${budgets.maxStaticRamBytes} bytes) by ${peakStaticBytes - budgets.maxStaticRamBytes} byte(s)",
                    remediationHint = "Reduce static globals or raise maxStaticRamBytes.",
                    siteId = staticOrigins.lastOrNull()?.siteId,
                )
            }

            val ownFrameBytesByFn = LinkedHashMap<String, Long>()
            val ownScratchBytesByFn = LinkedHashMap<String, Long>()

            for (fid in reachableFns) {
                val fn = fnById.getValue(fid)
                val fnOrigins = originsBySiteId.values.filter {
                    it.functionId == fid && it.scope != StorageScopeKind.STATIC_STARTUP
                }
                val scratchOrigins = fnOrigins.filter { it.scope == StorageScopeKind.ITERATION_SCRATCH }
                val calleeDelegatedCallerSlots = fnOrigins.filter { it.scope == StorageScopeKind.CALLER_SLOT && !it.inFunctionFrame }
                val frameOrigins = fnOrigins.filter {
                    it.scope != StorageScopeKind.ITERATION_SCRATCH && !(it.scope == StorageScopeKind.CALLER_SLOT && !it.inFunctionFrame)
                }

                // Callee-side write-through CALLER_SLOT contract (0 bytes on callee frame; materialized on caller!)
                if (calleeDelegatedCallerSlots.isNotEmpty()) {
                    var csCursor = 0L
                    var csAlign = 4L
                    for (origin in calleeDelegatedCallerSlots) {
                        csCursor = StorageMath.checkedAlignUp(csCursor, origin.alignmentBytes, origin.span, "caller_slot offset '$fid'")
                        val off = csCursor
                        csCursor = StorageMath.checkedAdd(csCursor, origin.totalBytes, origin.span, "caller_slot size '$fid'")
                        csAlign = maxOf(csAlign, origin.alignmentBytes)
                        val (lStart, lEnd) = siteLiveRange[origin.siteId] ?: (0 to 0)
                        plannedAllocations += PlannedAllocation(
                            siteId = origin.siteId,
                            scope = StorageScopeKind.CALLER_SLOT,
                            region = "caller_slot:$fid",
                            regionKind = StorageRegionKind.CALLER_SLOT,
                            offsetBytes = off,
                            sizeBytes = origin.totalBytes,
                            alignmentBytes = origin.alignmentBytes,
                            liveStartPoint = lStart,
                            liveEndPoint = lEnd,
                            reusableSlotGroup = null,
                            ownerFunctionId = fid,
                            span = origin.span,
                            zeroInitializedOnReuse = false,
                            inFunctionFrame = false,
                        )
                    }
                    regions += PlannedRegion(
                        name = "caller_slot:$fid",
                        kind = StorageRegionKind.CALLER_SLOT,
                        ownerFunctionId = fid,
                        sizeBytes = csCursor,
                        alignmentBytes = csAlign,
                        capacityLimitBytes = budgets.maxStackBytes,
                        inFunctionFrame = false,
                    )
                }

                // Pack frame-scoped allocations (locals + LOCAL_FRAME arrays + caller-materialized CALLER_SLOTs)
                var frameCursor = scalarFrameBytesByFn[fid] ?: 0L
                var frameAlign = 4L
                for (origin in frameOrigins) {
                    val (lStart, lEnd) = siteLiveRange[origin.siteId] ?: (0 to 0)
                    frameCursor = StorageMath.checkedAlignUp(frameCursor, origin.alignmentBytes, origin.span, "frame offset in '$fid'")
                    val off = frameCursor
                    frameCursor = StorageMath.checkedAdd(frameCursor, origin.totalBytes, origin.span, "frame size in '$fid'")
                    frameAlign = maxOf(frameAlign, origin.alignmentBytes)
                    plannedAllocations += PlannedAllocation(
                        siteId = origin.siteId,
                        scope = origin.scope,
                        region = "frame:$fid",
                        regionKind = StorageRegionKind.LOCAL_FRAME,
                        offsetBytes = off,
                        sizeBytes = origin.totalBytes,
                        alignmentBytes = origin.alignmentBytes,
                        liveStartPoint = lStart,
                        liveEndPoint = lEnd,
                        reusableSlotGroup = null,
                        ownerFunctionId = fid,
                        span = origin.span,
                        zeroInitializedOnReuse = origin.zeroInitializedOnReuse,
                        inFunctionFrame = true,
                    )
                }

                // Pack iteration-scratch allocations soundly checking ALL placed occupants overlapping [cand, cand + size)!
                val placedScratch = mutableListOf<Pair<PlannedAllocation, Set<Int>>>()
                var scratchRegionSize = 0L
                var scratchAlign = 4L

                for (origin in scratchOrigins) {
                    val livePts = siteLivePoints[origin.siteId].orEmpty()
                    val (lStart, lEnd) = siteLiveRange[origin.siteId] ?: (0 to 0)
                    val candidates = sortedSetOf(0L)
                    for ((prev, _) in placedScratch) {
                        val prevEnd = StorageMath.checkedAdd(prev.offsetBytes, prev.sizeBytes, origin.span, "scratch end")
                        candidates += StorageMath.checkedAlignUp(prevEnd, origin.alignmentBytes, origin.span, "scratch align")
                    }
                    var chosenOffset: Long? = null
                    for (cand in candidates) {
                        if (cand % origin.alignmentBytes != 0L) continue
                        val candEnd = StorageMath.checkedAdd(cand, origin.totalBytes, origin.span, "scratch candidate end")
                        val conflicts = placedScratch.any { (prev, prevPts) ->
                            val prevEnd = StorageMath.checkedAdd(prev.offsetBytes, prev.sizeBytes, origin.span, "placed scratch end")
                            val bytesOverlap = origin.totalBytes > 0L && prev.sizeBytes > 0L && cand < prevEnd && prev.offsetBytes < candEnd
                            if (!bytesOverlap) {
                                false
                            } else {
                                val intervalOverlap = !(lEnd < prev.liveStartPoint || prev.liveEndPoint < lStart)
                                val ptOverlap = (livePts intersect prevPts).isNotEmpty()
                                intervalOverlap || ptOverlap
                            }
                        }
                        if (!conflicts) {
                            chosenOffset = cand
                            break
                        }
                    }

                    val off = chosenOffset ?: StorageMath.checkedAlignUp(scratchRegionSize, origin.alignmentBytes, origin.span, "scratch offset")
                    val endOff = StorageMath.checkedAdd(off, origin.totalBytes, origin.span, "scratch end")
                    if (endOff > scratchRegionSize) scratchRegionSize = endOff
                    scratchAlign = maxOf(scratchAlign, origin.alignmentBytes)

                    val pa = PlannedAllocation(
                        siteId = origin.siteId,
                        scope = StorageScopeKind.ITERATION_SCRATCH,
                        region = "scratch:$fid",
                        regionKind = StorageRegionKind.ITERATION_SCRATCH,
                        offsetBytes = off,
                        sizeBytes = origin.totalBytes,
                        alignmentBytes = origin.alignmentBytes,
                        liveStartPoint = lStart,
                        liveEndPoint = lEnd,
                        reusableSlotGroup = "scratch_grp_$off",
                        ownerFunctionId = fid,
                        span = origin.span,
                        zeroInitializedOnReuse = true,
                        inFunctionFrame = origin.inFunctionFrame,
                    )
                    placedScratch += pa to livePts
                    plannedAllocations += pa
                }

                if (frameCursor > 0L) {
                    regions += PlannedRegion(
                        name = "frame:$fid",
                        kind = StorageRegionKind.LOCAL_FRAME,
                        ownerFunctionId = fid,
                        sizeBytes = frameCursor,
                        alignmentBytes = frameAlign,
                        capacityLimitBytes = budgets.maxStackBytes,
                        inFunctionFrame = true,
                    )
                }
                if (scratchRegionSize > 0L) {
                    val anyInFrame = scratchOrigins.any { it.inFunctionFrame }
                    regions += PlannedRegion(
                        name = "scratch:$fid",
                        kind = StorageRegionKind.ITERATION_SCRATCH,
                        ownerFunctionId = fid,
                        sizeBytes = scratchRegionSize,
                        alignmentBytes = scratchAlign,
                        capacityLimitBytes = budgets.maxScratchBytes,
                        inFunctionFrame = anyInFrame,
                    )
                }

                val inFrameScratchBytes = if (scratchOrigins.any { it.inFunctionFrame }) scratchRegionSize else 0L
                val ownFrame = StorageMath.checkedAdd(frameCursor, inFrameScratchBytes, fn.span, "own frame '$fid'")
                ownFrameBytesByFn[fid] = ownFrame
                ownScratchBytesByFn[fid] = scratchRegionSize
            }

            // H3: Compute BOTH transitive call-graph peak frame AND transitive call-graph peak scratch across DAG!
            val transitiveFrame = LinkedHashMap<String, Long>()
            val transitiveScratch = LinkedHashMap<String, Long>()

            fun calcTransitiveFrame(fid: String, visiting: MutableSet<String>): Long {
                transitiveFrame[fid]?.let { return it }
                if (!visiting.add(fid)) return ownFrameBytesByFn[fid] ?: 0L
                var maxChild = 0L
                for (callee in directCallees[fid].orEmpty()) {
                    val c = calcTransitiveFrame(callee, visiting)
                    if (c > maxChild) maxChild = c
                }
                for ((intr, _) in intrinsicCallsByFn[fid].orEmpty()) {
                    val contract = contracts[intr.intrinsicId]
                    if (contract != null && contract.stackBytes > maxChild) {
                        maxChild = contract.stackBytes
                    }
                }
                visiting.remove(fid)
                val total = StorageMath.checkedAdd(ownFrameBytesByFn[fid] ?: 0L, maxChild, fnById[fid]?.span, "transitive frame '$fid'")
                transitiveFrame[fid] = total
                return total
            }

            fun calcTransitiveScratch(fid: String, visiting: MutableSet<String>): Long {
                transitiveScratch[fid]?.let { return it }
                if (!visiting.add(fid)) return ownScratchBytesByFn[fid] ?: 0L
                var maxChild = 0L
                for (callee in directCallees[fid].orEmpty()) {
                    val c = calcTransitiveScratch(callee, visiting)
                    if (c > maxChild) maxChild = c
                }
                visiting.remove(fid)
                val total = StorageMath.checkedAdd(ownScratchBytesByFn[fid] ?: 0L, maxChild, fnById[fid]?.span, "transitive scratch '$fid'")
                transitiveScratch[fid] = total
                return total
            }

            for (fid in reachableFns) {
                val tf = calcTransitiveFrame(fid, mutableSetOf())
                val ts = calcTransitiveScratch(fid, mutableSetOf())
                val cur = summaries.getValue(fid)
                summaries[fid] = cur.copy(
                    ownFrameBytes = ownFrameBytesByFn[fid] ?: 0L,
                    peakScratchBytes = ts,
                    transitiveFrameBytes = tf,
                )
            }

            var rootPeakFrame = transitiveFrame[entryFn.id] ?: 0L
            var rootPeakScratch = transitiveScratch[entryFn.id] ?: 0L
            for (initId in initRootIds) {
                val initFrame = transitiveFrame[initId] ?: 0L
                val initScratch = transitiveScratch[initId] ?: 0L
                if (initFrame > rootPeakFrame) rootPeakFrame = initFrame
                if (initScratch > rootPeakScratch) rootPeakScratch = initScratch
            }
            maxEstimatedIrFrameBytes = rootPeakFrame
            peakScratchBytes = rootPeakScratch

            if (peakScratchBytes > budgets.maxScratchBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = entryFn.span,
                    summary = "Peak transitive iteration scratch ($peakScratchBytes bytes) exceeds maxScratchBytes (${budgets.maxScratchBytes} bytes) by ${peakScratchBytes - budgets.maxScratchBytes} byte(s)",
                    remediationHint = "Shrink loop-local scratch arrays or raise maxScratchBytes.",
                )
            }
            if (maxEstimatedIrFrameBytes > budgets.maxStackBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = entryFn.span,
                    summary = "Estimated peak IR call-graph stack frame ($maxEstimatedIrFrameBytes bytes) exceeds maxStackBytes (${budgets.maxStackBytes} bytes) by ${maxEstimatedIrFrameBytes - budgets.maxStackBytes} byte(s)",
                    remediationHint = "Reduce local frame array sizes or call depth.",
                )
            }

            val dedicatedScratch = regions
                .filter { it.kind == StorageRegionKind.ITERATION_SCRATCH && !it.inFunctionFrame }
                .fold(0L) { acc, r -> StorageMath.checkedAdd(acc, r.sizeBytes, entryFn.span, "dedicated scratch sum") }
            val totalRam = StorageMath.checkedAdd(
                StorageMath.checkedAdd(peakStaticBytes, dedicatedScratch, entryFn.span, "total RAM"),
                maxEstimatedIrFrameBytes,
                entryFn.span,
                "total RAM",
            )
            if (totalRam > budgets.maxTotalRamBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = entryFn.span,
                    summary = "Total RAM requirement ($totalRam bytes) exceeds maxTotalRamBytes (${budgets.maxTotalRamBytes} bytes) by ${totalRam - budgets.maxTotalRamBytes} byte(s)",
                    remediationHint = "Reduce static globals, scratch buffers, or call-frame allocations.",
                )
            }
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
        }

        // 8. M2: Match site obligations STRICTLY by explicit `diag.siteId == origin.siteId`!
        val plannedBySite = plannedAllocations.associateBy { it.siteId }
        val siteReports = mutableListOf<StorageSiteReport>()
        for (origin in originsBySiteId.values) {
            val planned = plannedBySite[origin.siteId]
            val regionKind = planned?.regionKind ?: when (origin.scope) {
                StorageScopeKind.STATIC_STARTUP -> StorageRegionKind.STATIC_DATA
                StorageScopeKind.ITERATION_SCRATCH -> StorageRegionKind.ITERATION_SCRATCH
                StorageScopeKind.CALLER_SLOT -> StorageRegionKind.CALLER_SLOT
                else -> StorageRegionKind.LOCAL_FRAME
            }
            val limit = when (regionKind) {
                StorageRegionKind.STATIC_DATA -> budgets.maxStaticRamBytes
                StorageRegionKind.ITERATION_SCRATCH -> budgets.maxScratchBytes
                else -> budgets.maxStackBytes
            }
            val siteDiags = diagnostics.filter { it.siteId == origin.siteId }
            val safeDiag = siteDiags.firstOrNull {
                it.code in setOf(
                    StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
                )
            }
            val reclDiag = siteDiags.firstOrNull {
                it.code in setOf(
                    StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                )
            }
            val capDiag = siteDiags.firstOrNull {
                it.code in setOf(
                    StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                    StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
                    StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                )
            }
            val safeOk = safeDiag == null
            val reclOk = reclDiag == null
            val capOk = origin.totalBytes <= limit && capDiag == null
            val reclKind = when (origin.scope) {
                StorageScopeKind.STATIC_STARTUP -> "firmware-lifetime static state"
                StorageScopeKind.ITERATION_SCRATCH -> "loop back-edge reusable scratch (fresh zero-initialization preserved)"
                StorageScopeKind.CALLER_SLOT -> "caller-provided result slot"
                StorageScopeKind.ENCLOSED_OBJECT -> "enclosed bounded owner"
                StorageScopeKind.LOCAL_FRAME -> "function frame scope exit"
            }
            siteReports += StorageSiteReport(
                origin = origin,
                planned = planned,
                obligations = SiteObligations(
                    safeAccess = SafeAccessObligation(
                        siteId = origin.siteId,
                        satisfied = safeOk,
                        evidence = if (safeOk) "All reads/writes/borrows strictly within ${origin.scope} live interval" else safeDiag.summary,
                        violationCode = if (safeOk) null else safeDiag.code,
                    ),
                    reclamation = ReclamationObligation(
                        siteId = origin.siteId,
                        satisfied = reclOk,
                        reclamationKind = reclKind,
                        evidence = if (reclOk) "Proven reclaimed via $reclKind" else reclDiag.summary,
                        violationCode = if (reclOk) null else reclDiag.code,
                    ),
                    capacity = CapacityObligation(
                        siteId = origin.siteId,
                        region = regionKind,
                        requiredBytes = origin.totalBytes,
                        budgetBytes = limit,
                        satisfied = capOk,
                        evidence = "${origin.totalBytes} / $limit bytes (${origin.elementCount} x ${origin.elementSizeBytes}B, align=${origin.alignmentBytes}B)",
                        violationCode = if (capOk) null else (capDiag?.code ?: StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED),
                    ),
                ),
            )
        }

        val irFp = StorageFingerprints.irFingerprintSha256(module)
        val profileFp = StorageFingerprints.targetProfileSha256(budgets)
        val flagsFp = StorageFingerprints.compilerFlagsFingerprint(compilerFlags)
        val contractsFp = StorageFingerprints.contractsFingerprint(contracts)
        val verified = diagnostics.isEmpty()

        val planFp = StorageFingerprints.computePlanFingerprint(
            planVersion = 1,
            irFingerprintSha256 = irFp,
            targetProfileSha256 = profileFp,
            compilerFlagsFingerprint = flagsFp,
            contractsFingerprint = contractsFp,
            regions = regions,
            allocations = plannedAllocations,
            functionSummaries = summaries,
            callGraphEdges = callGraphEdges,
            peakStaticBytes = peakStaticBytes,
            peakScratchBytes = peakScratchBytes,
            maxEstimatedIrFrameBytes = maxEstimatedIrFrameBytes,
            obligationsVerified = verified,
        )

        val plan = if (verified) {
            StoragePlan(
                planVersion = 1,
                irFingerprintSha256 = irFp,
                targetProfileSha256 = profileFp,
                compilerFlagsFingerprint = flagsFp,
                contractsFingerprint = contractsFp,
                regions = regions,
                allocations = plannedAllocations,
                functionSummaries = summaries.toMap(),
                callGraphEdges = callGraphEdges,
                peakStaticBytes = peakStaticBytes,
                peakScratchBytes = peakScratchBytes,
                maxEstimatedIrFrameBytes = maxEstimatedIrFrameBytes,
                obligationsVerified = true,
                planFingerprintSha256 = planFp,
            )
        } else null

        return StorageAnalysisResult(
            passed = verified,
            plan = plan,
            siteReports = siteReports,
            diagnostics = diagnostics,
        )
    }

    private fun validateFunctionArraySlots(
        cfg: FunctionCfgInfo,
        callPath: List<String>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fn = cfg.fn
        val declaredSlotById = LinkedHashMap<Int, Int>()
        for (slot in fn.arraySlots) {
            if (slot.slotId in declaredSlotById) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                    span = slot.span,
                    summary = "Duplicate declared IrArraySlot id ${slot.slotId} in '${fn.kotlinName}'",
                    callPath = callPath,
                    siteId = "alloc:${fn.id}:slot_${slot.slotId}",
                )
            } else {
                declaredSlotById[slot.slotId] = slot.length
            }
        }
        val seenAllocSlots = HashSet<Int>()
        for (blk in cfg.reachableBlocks) {
            for (stmt in blk.statements) {
                if (stmt is IrStmt.AllocIntArray) {
                    val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
                    if (!seenAllocSlots.add(stmt.slotId)) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                            span = stmt.span,
                            summary = "Duplicate AllocIntArray targeting slotId ${stmt.slotId} in '${fn.kotlinName}'",
                            callPath = callPath,
                            remediationHint = "Each AllocIntArray statement must use a unique declared slotId.",
                            siteId = siteId,
                        )
                    }
                    val declLen = declaredSlotById[stmt.slotId]
                    if (declLen == null || declLen != stmt.length) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                            span = stmt.span,
                            summary = "AllocIntArray slotId=${stmt.slotId} length=${stmt.length} does not match declared fn.arraySlots (${declLen ?: "missing"})",
                            callPath = callPath,
                            siteId = siteId,
                        )
                    }
                }
            }
        }
    }

    private fun computeOutputMaxBytes(fn: IrFunction, budgets: StorageBudgetConfig): Long? {
        val ret = fn.returnType
        return if (ret is IrType.IntArray) {
            ret.fixedLength?.let { len -> if (len >= 0) len.toLong() * 4L else null }
        } else {
            StorageAbi.layoutOf(ret, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes).sizeBytes
        }
    }

    private fun buildCfg(fn: IrFunction): FunctionCfgInfo {
        val allBlockById = fn.blocks.associateBy { it.id }
        val succs = LinkedHashMap<Int, List<Int>>()
        for (b in fn.blocks) {
            succs[b.id] = when (val t = b.terminator) {
                is IrTerminator.Goto -> listOf(t.targetBlockId).filter { it in allBlockById }
                is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId).filter { it in allBlockById }
                is IrTerminator.Return, is IrTerminator.Fault -> emptyList()
            }
        }
        val loopAnalysis = if (fn.blocks.isNotEmpty()) {
            CfgLoopDetector.analyze(fn.blocks.first().id, fn.blocks.map { it.id }, succs)
        } else {
            CfgLoopAnalysis(emptySet(), emptySet(), emptySet(), emptyMap())
        }
        val reachableBlocks = fn.blocks.filter { it.id in loopAnalysis.reachableIds }
        val blockById = reachableBlocks.associateBy { it.id }
        val pointOf = HashMap<Pair<Int, Int>, Int>()
        var pt = 0
        for (b in reachableBlocks) {
            for (i in b.statements.indices) pointOf[b.id to i] = pt++
            pointOf[b.id to b.statements.size] = pt++
        }
        return FunctionCfgInfo(
            fn = fn,
            reachableBlocks = reachableBlocks,
            blockById = blockById,
            succs = succs,
            loopBlocks = loopAnalysis.loopBlocks,
            backEdges = loopAnalysis.loopBackEdges,
            pointOf = pointOf,
        )
    }

    private fun detectRecursion(
        reachableFns: Set<String>,
        directCallees: Map<String, Set<String>>,
        fnById: Map<String, IrFunction>,
        callPathToFn: Map<String, List<String>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val state = HashMap<String, Int>()
        val stack = mutableListOf<String>()

        fun dfs(u: String) {
            state[u] = 1
            stack += u
            for (v in directCallees[u].orEmpty()) {
                when (state[v] ?: 0) {
                    1 -> {
                        val idx = stack.indexOf(v)
                        val cycleIds = stack.subList(idx, stack.size) + v
                        val cycleNames = cycleIds.map { fnById[it]?.kotlinName ?: it }
                        val fn = fnById[u]
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.UNPROVEN_RECURSION,
                            span = fn?.span,
                            summary = "Recursion without proven tailrec transformation: ${cycleNames.joinToString(" -> ")}",
                            callPath = (callPathToFn[v] ?: listOf(cycleNames.first())) + cycleNames.drop(1),
                            remediationHint = "Rewrite recursive control flow as a bounded loop or proven tailrec loop.",
                        )
                    }
                    0 -> dfs(v)
                }
            }
            stack.removeAt(stack.lastIndex)
            state[u] = 2
        }

        for (fid in reachableFns) {
            if ((state[fid] ?: 0) == 0) dfs(fid)
        }
    }

    /**
     * C2: Monotone CFG forward union fixed-point summary computation over reachable blocks!
     * Preserves aliases across ALL branches (e.g. `if (c) param0 else safeGlobal`) and propagates
     * BOTH `retainedParamIndices` AND `ParamAccessMode.{RETAIN, PINNED_DMA}`!
     */
    private fun computeIrFunctionSummaryMonotone(
        cfg: FunctionCfgInfo,
        summaries: Map<String, FunctionStorageSummary>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        contextCount: Int,
        usesCallerSlot: Boolean,
    ): Pair<FunctionStorageSummary, Boolean> {
        val fn = cfg.fn
        if (cfg.reachableBlocks.isEmpty()) {
            return FunctionStorageSummary(
                functionId = fn.id,
                kotlinName = fn.kotlinName,
                contextCount = contextCount.coerceAtMost(budgets.maxContextsPerFunction),
                returnAliasOrigins = emptySet(),
                retainedParamIndices = emptySet(),
                writtenLocations = emptySet(),
                capturedCells = emptySet(),
                allocationSiteIds = emptyList(),
                callbackMultiplicity = emptyMap(),
                acquiredResources = emptySet(),
                releasedResources = emptySet(),
                ownFrameBytes = 0L,
                peakScratchBytes = 0L,
                transitiveFrameBytes = 0L,
                outputMaxBytes = computeOutputMaxBytes(fn, budgets),
                hasFailureEdges = false,
                usesCallerResultSlot = usesCallerSlot,
            ) to true
        }

        val entryId = cfg.reachableBlocks.first().id
        val initPts = fn.params.associate { "p:${it.index}" to setOf("param:${it.index}") }
        val inPts = LinkedHashMap<Int, Map<String, Set<String>>>()
        val outPts = LinkedHashMap<Int, Map<String, Set<String>>>()
        inPts[entryId] = initPts

        fun atomOrigins(atom: IrAtom, env: Map<String, Set<String>>): Set<String> = when (atom) {
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.GlobalRef -> setOf("global:${atom.globalId}")
            else -> emptySet()
        }

        fun joinMap(a: Map<String, Set<String>>?, b: Map<String, Set<String>>): Map<String, Set<String>> {
            if (a == null) return b
            val res = LinkedHashMap<String, MutableSet<String>>()
            for ((k, v) in a) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            return res.mapValues { it.value.toSet() }
        }

        var changed = true
        var iter = 0
        while (changed && iter < budgets.maxFixpointIterations) {
            changed = false
            iter++
            for (blk in cfg.reachableBlocks) {
                val start = inPts[blk.id] ?: continue
                val env = LinkedHashMap<String, Set<String>>(start)
                for (stmt in blk.statements) {
                    when (stmt) {
                        is IrStmt.AllocIntArray -> env["t:${stmt.destTempId}"] = setOf("alloc:${fn.id}:slot_${stmt.slotId}")
                        is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomOrigins(stmt.expr.atom, env) else emptySet()
                        is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomOrigins(stmt.value, env)
                        is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomOrigins(stmt.value, env)
                        is IrStmt.Call -> if (stmt.destTempId != null) {
                            val cSum = summaries[stmt.targetFunctionId]
                            val out = LinkedHashSet<String>()
                            if (cSum != null) {
                                for (ra in cSum.returnAliasOrigins) {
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
                        is IrStmt.StoreGlobal, is IrStmt.ArraySet -> Unit
                    }
                }
                if (env != outPts[blk.id]) {
                    outPts[blk.id] = env
                    changed = true
                }
                for (s in cfg.succs[blk.id].orEmpty()) {
                    if (s !in cfg.blockById) continue
                    val merged = joinMap(inPts[s], env)
                    if (merged != inPts[s]) {
                        inPts[s] = merged
                        changed = true
                    }
                }
            }
        }
        val converged = !changed

        val returnAliases = LinkedHashSet<String>()
        val retainedParams = LinkedHashSet<Int>()
        val written = LinkedHashSet<String>()
        val allocSites = LinkedHashSet<String>()
        var hasFailure = false

        for (blk in cfg.reachableBlocks) {
            val env = LinkedHashMap<String, Set<String>>(inPts[blk.id].orEmpty())
            for (stmt in blk.statements) {
                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
                        allocSites += siteId
                        env["t:${stmt.destTempId}"] = setOf(siteId)
                    }
                    is IrStmt.EvalTemp -> {
                        if (stmt.expr is IrExpr.Atom) {
                            env["t:${stmt.tempId}"] = atomOrigins(stmt.expr.atom, env)
                        } else {
                            env["t:${stmt.tempId}"] = emptySet()
                            if (stmt.expr is IrExpr.ArrayGet) hasFailure = true
                        }
                    }
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomOrigins(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomOrigins(stmt.value, env)
                    is IrStmt.StoreGlobal -> {
                        written += "global:${stmt.globalId}"
                        for (o in atomOrigins(stmt.value, env)) {
                            if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                        }
                    }
                    is IrStmt.ArraySet -> {
                        hasFailure = true
                        written.addAll(atomOrigins(stmt.array, env))
                    }
                    is IrStmt.Call -> {
                        val cSum = summaries[stmt.targetFunctionId]
                        if (cSum != null) {
                            if (cSum.hasFailureEdges) hasFailure = true
                            for (rp in cSum.retainedParamIndices) {
                                val arg = stmt.args.getOrNull(rp) ?: continue
                                for (o in atomOrigins(arg, env)) {
                                    if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                                }
                            }
                            if (stmt.destTempId != null) {
                                val out = LinkedHashSet<String>()
                                for (ra in cSum.returnAliasOrigins) {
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
                            if (c.mayFault) hasFailure = true
                            // C2: Propagate BOTH retainedParamIndices AND paramModes in {RETAIN, PINNED_DMA}!
                            for (i in stmt.args.indices) {
                                val mode = c.paramModes.getOrNull(i) ?: ParamAccessMode.READ
                                val retains = i in c.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA
                                if (retains) {
                                    for (o in atomOrigins(stmt.args[i], env)) {
                                        if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                                    }
                                }
                            }
                        }
                        if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                    }
                }
            }
            when (val t = blk.terminator) {
                is IrTerminator.Return -> t.value?.let { returnAliases.addAll(atomOrigins(it, env)) }
                is IrTerminator.Fault -> hasFailure = true
                else -> Unit
            }
        }

        val summary = FunctionStorageSummary(
            functionId = fn.id,
            kotlinName = fn.kotlinName,
            contextCount = contextCount.coerceAtMost(budgets.maxContextsPerFunction),
            returnAliasOrigins = returnAliases,
            retainedParamIndices = retainedParams,
            writtenLocations = written,
            capturedCells = emptySet(),
            allocationSiteIds = allocSites.toList(),
            callbackMultiplicity = emptyMap(),
            acquiredResources = emptySet(),
            releasedResources = emptySet(),
            ownFrameBytes = 0L,
            peakScratchBytes = 0L,
            transitiveFrameBytes = 0L,
            outputMaxBytes = computeOutputMaxBytes(fn, budgets),
            hasFailureEdges = hasFailure,
            usesCallerResultSlot = usesCallerSlot,
        )
        return summary to converged
    }

    private fun analyzeIrFunctionBody(
        cfg: FunctionCfgInfo,
        callPath: List<String>,
        fnById: Map<String, IrFunction>,
        globalById: Map<String, IrGlobal>,
        summaries: Map<String, FunctionStorageSummary>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        ownCallerSlotContract: CallerSlotCalleeContract?,
        callerSlotContracts: Map<String, CallerSlotCalleeContract>,
        originsBySiteId: MutableMap<String, AllocationOrigin>,
        siteLivePoints: MutableMap<String, Set<Int>>,
        siteLiveRange: MutableMap<String, Pair<Int, Int>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fn = cfg.fn
        if (cfg.reachableBlocks.isEmpty()) return

        // 1. Register AllocIntArray origins AND caller-materialized CALLER_SLOT origins at call sites (C5)
        val slotScopeMap = LinkedHashMap<Int, StorageScopeKind>()
        val slotSpanMap = LinkedHashMap<Int, SourceSpan>()
        val slotLenMap = LinkedHashMap<Int, Int>()
        val allocStmtLocations = mutableListOf<Triple<Int, Int, IrStmt.AllocIntArray>>()
        val callSlotLocations = mutableListOf<Triple<Int, Int, IrOrigin.CallerResult>>()

        for (blk in cfg.reachableBlocks) {
            val inLoop = blk.id in cfg.loopBlocks
            for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        allocStmtLocations += Triple(blk.id, stmtIdx, stmt)
                        slotSpanMap[stmt.slotId] = stmt.span
                        slotLenMap[stmt.slotId] = stmt.length
                        val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"

                        if (stmt.length < 0 || stmt.length > budgets.maxStaticArrayLength) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = stmt.span,
                                summary = "IntArray(${stmt.length}) exceeds static allocation cap (${budgets.maxStaticArrayLength}) or has negative length",
                                originDetail = "$siteId at ${stmt.span.file}:${stmt.span.line}",
                                callPath = callPath,
                                remediationHint = "Use a fixed non-negative length within maxStaticArrayLength (${budgets.maxStaticArrayLength}).",
                                siteId = siteId,
                            )
                            continue
                        }

                        // C5: ONLY the single non-loop directly returned slot gets CALLER_SLOT!
                        val isDelegatedCallerSlot = ownCallerSlotContract != null && ownCallerSlotContract.returnedSlotId == stmt.slotId && !inLoop
                        val scope = when {
                            isDelegatedCallerSlot -> StorageScopeKind.CALLER_SLOT
                            inLoop -> StorageScopeKind.ITERATION_SCRATCH
                            else -> StorageScopeKind.LOCAL_FRAME
                        }
                        slotScopeMap[stmt.slotId] = scope

                        try {
                            val totalBytes = StorageMath.checkedMul(stmt.length.toLong(), 4L, stmt.span, "IntArray(${stmt.length})")
                            val alignedTotal = if (totalBytes == 0L) 0L else StorageMath.checkedAlignUp(totalBytes, 4L, stmt.span, "IntArray alignment")
                            originsBySiteId[siteId] = AllocationOrigin(
                                siteId = siteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = stmtIdx,
                                span = stmt.span,
                                scope = scope,
                                elementCount = stmt.length.toLong(),
                                elementSizeBytes = 4L,
                                headerBytes = 0L,
                                transitivePayloadBytes = 0L,
                                alignmentBytes = 4L,
                                totalBytes = alignedTotal,
                                zeroInitializedOnReuse = scope == StorageScopeKind.ITERATION_SCRATCH,
                                inFunctionFrame = !isDelegatedCallerSlot,
                                description = "IntArray(${stmt.length})",
                            )
                        } catch (ex: StorageOverflowException) {
                            diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = siteId)
                        }
                    }
                    is IrStmt.Call -> {
                        val calleeSlot = callerSlotContracts[stmt.targetFunctionId]
                        if (calleeSlot != null) {
                            val callSiteId = "callslot:${fn.id}:b${blk.id}_s${stmtIdx}"
                            val scope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.CALLER_SLOT
                            val crOrigin = IrOrigin.CallerResult(fn.id, callSiteId, scope, stmt.span, calleeSlot.byteSize)
                            callSlotLocations += Triple(blk.id, stmtIdx, crOrigin)
                            originsBySiteId[callSiteId] = AllocationOrigin(
                                siteId = callSiteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = stmtIdx,
                                span = stmt.span,
                                scope = scope,
                                elementCount = calleeSlot.elementLength.toLong(),
                                elementSizeBytes = 4L,
                                headerBytes = 0L,
                                transitivePayloadBytes = 0L,
                                alignmentBytes = 4L,
                                totalBytes = calleeSlot.byteSize,
                                zeroInitializedOnReuse = scope == StorageScopeKind.ITERATION_SCRATCH,
                                inFunctionFrame = true,
                                description = "caller-slot result from ${fnById[stmt.targetFunctionId]?.kotlinName ?: stmt.targetFunctionId} (IntArray(${calleeSlot.elementLength}))",
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }

        val callSlotByStmtKey = callSlotLocations.associate { (b, s, cr) -> (b to s) to cr }

        // 2. Forward conservative-union points-to analysis across reachable CFG blocks
        val entryId = cfg.reachableBlocks.first().id
        val ptsIn = LinkedHashMap<Int, Map<String, Set<IrOrigin>>>()
        val ptsOut = LinkedHashMap<Int, Map<String, Set<IrOrigin>>>()
        ptsIn[entryId] = fn.params.associate { "p:${it.index}" to setOf(IrOrigin.Param(fn.id, it.index)) }

        fun atomPts(atom: IrAtom, env: Map<String, Set<IrOrigin>>): Set<IrOrigin> = when (atom) {
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.GlobalRef -> setOf(IrOrigin.Global(atom.globalId))
            else -> emptySet()
        }

        fun joinPts(a: Map<String, Set<IrOrigin>>?, b: Map<String, Set<IrOrigin>>): Map<String, Set<IrOrigin>> {
            if (a == null) return b
            val res = LinkedHashMap<String, MutableSet<IrOrigin>>()
            for ((k, v) in a) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            return res.mapValues { it.value.toSet() }
        }

        fun stepPts(blk: IrBlock, start: Map<String, Set<IrOrigin>>): Map<String, Set<IrOrigin>> {
            val env = LinkedHashMap<String, Set<IrOrigin>>(start)
            for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        val sc = slotScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        env["t:${stmt.destTempId}"] = setOf(IrOrigin.ArraySlot(fn.id, stmt.slotId, sc))
                    }
                    is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomPts(stmt.expr.atom, env) else emptySet()
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomPts(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomPts(stmt.value, env)
                    is IrStmt.Call -> if (stmt.destTempId != null) {
                        val out = LinkedHashSet<IrOrigin>()
                        val materialized = callSlotByStmtKey[blk.id to stmtIdx]
                        if (materialized != null) {
                            out += materialized
                        }
                        val cSum = summaries[stmt.targetFunctionId]
                        if (cSum != null) {
                            for (ra in cSum.returnAliasOrigins) {
                                if (ra.startsWith("param:")) {
                                    val idx = ra.removePrefix("param:").toInt()
                                    stmt.args.getOrNull(idx)?.let { out.addAll(atomPts(it, env)) }
                                } else if (ra.startsWith("global:")) {
                                    out += IrOrigin.Global(ra.removePrefix("global:"))
                                }
                            }
                        }
                        env["t:${stmt.destTempId}"] = out
                    }
                    is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                    is IrStmt.StoreGlobal, is IrStmt.ArraySet -> Unit
                }
            }
            return env
        }

        var ptsChanged = true
        var ptsIter = 0
        while (ptsChanged && ptsIter < budgets.maxFixpointIterations) {
            ptsChanged = false
            ptsIter++
            for (blk in cfg.reachableBlocks) {
                val curIn = ptsIn[blk.id] ?: continue
                val curOut = stepPts(blk, curIn)
                if (curOut != ptsOut[blk.id]) {
                    ptsOut[blk.id] = curOut
                    ptsChanged = true
                }
                for (succId in cfg.succs[blk.id].orEmpty()) {
                    if (succId !in cfg.blockById) continue
                    val merged = joinPts(ptsIn[succId], curOut)
                    if (merged != ptsIn[succId]) {
                        ptsIn[succId] = merged
                        ptsChanged = true
                    }
                }
            }
        }
        if (ptsChanged) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                span = fn.span,
                summary = "Points-to analysis in '${fn.kotlinName}' exceeded maxFixpointIterations (${budgets.maxFixpointIterations})",
                callPath = callPath,
                remediationHint = "Simplify loop reference flow.",
            )
        }

        // 3. Exact backward liveness analysis over reachable CFG (C4: fail closed if non-convergent!)
        val liveInBlock = LinkedHashMap<Int, Set<String>>()
        val liveOutBlock = LinkedHashMap<Int, Set<String>>()
        for (blk in cfg.reachableBlocks) {
            liveInBlock[blk.id] = emptySet()
            liveOutBlock[blk.id] = emptySet()
        }

        fun atomReadKeys(atom: IrAtom?): Set<String> = when (atom) {
            is IrAtom.TempRef -> setOf("t:${atom.tempId}")
            is IrAtom.LocalRef -> setOf("l:${atom.localId}")
            is IrAtom.ParamRef -> setOf("p:${atom.paramIndex}")
            else -> emptySet()
        }

        fun stmtUses(stmt: IrStmt): Set<String> = when (stmt) {
            is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                is IrExpr.Atom -> atomReadKeys(e.atom)
                is IrExpr.Unary -> atomReadKeys(e.operand)
                is IrExpr.Binary -> atomReadKeys(e.left) + atomReadKeys(e.right)
                is IrExpr.Cast -> atomReadKeys(e.operand)
                is IrExpr.ArrayLen -> atomReadKeys(e.array)
                is IrExpr.ArrayGet -> atomReadKeys(e.array) + atomReadKeys(e.index)
            }
            is IrStmt.AssignTemp -> atomReadKeys(stmt.value)
            is IrStmt.StoreLocal -> atomReadKeys(stmt.value)
            is IrStmt.StoreGlobal -> atomReadKeys(stmt.value)
            is IrStmt.AllocIntArray -> emptySet()
            is IrStmt.ArraySet -> atomReadKeys(stmt.array) + atomReadKeys(stmt.index) + atomReadKeys(stmt.value)
            is IrStmt.Call -> stmt.args.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
            is IrStmt.IntrinsicCall -> stmt.args.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
        }

        fun stmtDef(stmt: IrStmt): String? = when (stmt) {
            is IrStmt.EvalTemp -> "t:${stmt.tempId}"
            is IrStmt.AssignTemp -> "t:${stmt.tempId}"
            is IrStmt.StoreLocal -> "l:${stmt.localId}"
            is IrStmt.AllocIntArray -> "t:${stmt.destTempId}"
            is IrStmt.Call -> stmt.destTempId?.let { "t:$it" }
            is IrStmt.IntrinsicCall -> stmt.destTempId?.let { "t:$it" }
            is IrStmt.StoreGlobal, is IrStmt.ArraySet -> null
        }

        fun termUses(term: IrTerminator): Set<String> = when (term) {
            is IrTerminator.Branch -> atomReadKeys(term.condition)
            is IrTerminator.Return -> atomReadKeys(term.value)
            is IrTerminator.Goto, is IrTerminator.Fault -> emptySet()
        }

        var liveChanged = true
        var liveIter = 0
        while (liveChanged && liveIter < budgets.maxFixpointIterations) {
            liveChanged = false
            liveIter++
            for (blk in cfg.reachableBlocks.asReversed()) {
                val outSet = LinkedHashSet<String>()
                for (s in cfg.succs[blk.id].orEmpty()) outSet.addAll(liveInBlock[s].orEmpty())
                val cur = LinkedHashSet<String>(outSet)
                cur.addAll(termUses(blk.terminator))
                for (stmt in blk.statements.asReversed()) {
                    stmtDef(stmt)?.let { cur.remove(it) }
                    cur.addAll(stmtUses(stmt))
                }
                if (outSet != liveOutBlock[blk.id] || cur != liveInBlock[blk.id]) {
                    liveOutBlock[blk.id] = outSet
                    liveInBlock[blk.id] = cur
                    liveChanged = true
                }
            }
        }
        if (liveChanged) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                span = fn.span,
                summary = "Backward liveness analysis in '${fn.kotlinName}' exceeded maxFixpointIterations (${budgets.maxFixpointIterations})",
                callPath = callPath,
                remediationHint = "Simplify CFG loop structure.",
            )
        }

        // 4. Per-statement live sets, loop back-edge checks (for BOTH AllocIntArray and CallerResult!),
        //    escape checks, and contract completion-proof enforcement (H3)!
        val ptsBeforeStmt = HashMap<Pair<Int, Int>, Map<String, Set<IrOrigin>>>()
        val liveBeforeStmt = HashMap<Pair<Int, Int>, Set<String>>()
        val liveAfterStmt = HashMap<Pair<Int, Int>, Set<String>>()

        for (blk in cfg.reachableBlocks) {
            val env = LinkedHashMap<String, Set<IrOrigin>>(ptsIn[blk.id].orEmpty())
            for ((idx, stmt) in blk.statements.withIndex()) {
                ptsBeforeStmt[blk.id to idx] = HashMap(env)
                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        val sc = slotScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        env["t:${stmt.destTempId}"] = setOf(IrOrigin.ArraySlot(fn.id, stmt.slotId, sc))
                    }
                    is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = if (stmt.expr is IrExpr.Atom) atomPts(stmt.expr.atom, env) else emptySet()
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomPts(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomPts(stmt.value, env)
                    is IrStmt.Call -> if (stmt.destTempId != null) {
                        val out = LinkedHashSet<IrOrigin>()
                        callSlotByStmtKey[blk.id to idx]?.let { out += it }
                        val cSum = summaries[stmt.targetFunctionId]
                        if (cSum != null) {
                            for (ra in cSum.returnAliasOrigins) {
                                if (ra.startsWith("param:")) {
                                    val pIdx = ra.removePrefix("param:").toInt()
                                    stmt.args.getOrNull(pIdx)?.let { out.addAll(atomPts(it, env)) }
                                } else if (ra.startsWith("global:")) {
                                    out += IrOrigin.Global(ra.removePrefix("global:"))
                                }
                            }
                        }
                        env["t:${stmt.destTempId}"] = out
                    }
                    is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                    else -> Unit
                }
            }
            ptsBeforeStmt[blk.id to blk.statements.size] = HashMap(env)

            val liveAfter = LinkedHashSet<String>(liveOutBlock[blk.id].orEmpty())
            liveAfter.addAll(termUses(blk.terminator))
            liveBeforeStmt[blk.id to blk.statements.size] = HashSet(liveAfter)
            for (idx in blk.statements.indices.reversed()) {
                val stmt = blk.statements[idx]
                liveAfterStmt[blk.id to idx] = HashSet(liveAfter)
                stmtDef(stmt)?.let { liveAfter.remove(it) }
                liveAfter.addAll(stmtUses(stmt))
                liveBeforeStmt[blk.id to idx] = HashSet(liveAfter)
            }
        }

        val mutableSiteLivePts = LinkedHashMap<String, MutableSet<Int>>()

        fun isFrameOwnedOrigin(o: IrOrigin): Boolean =
            (o is IrOrigin.ArraySlot && o.fnId == fn.id) || (o is IrOrigin.CallerResult && o.ownerFnId == fn.id)

        fun originSpanOf(o: IrOrigin, fallback: SourceSpan): SourceSpan = when (o) {
            is IrOrigin.ArraySlot -> slotSpanMap[o.slotId] ?: fallback
            is IrOrigin.CallerResult -> o.span
            else -> fallback
        }

        fun originDescOf(o: IrOrigin): String = when (o) {
            is IrOrigin.ArraySlot -> "IntArray(${slotLenMap[o.slotId] ?: 0})"
            is IrOrigin.CallerResult -> "caller-slot ${o.siteId} (${o.byteSize}B)"
            else -> o.originId
        }

        // Loop back-edge survival checks for AllocIntArray
        for ((bid, idx, stmt) in allocStmtLocations) {
            val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
            val pt = cfg.pointOf.getValue(bid to idx)
            mutableSiteLivePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)

            val beforeLive = liveBeforeStmt[bid to idx].orEmpty()
            val beforePts = ptsBeforeStmt[bid to idx].orEmpty()
            val survivingVar = beforeLive.firstOrNull { varKey ->
                beforePts[varKey].orEmpty().any { it is IrOrigin.ArraySlot && it.fnId == fn.id && it.slotId == stmt.slotId }
            }
            if (survivingVar != null) {
                val len = slotLenMap[stmt.slotId] ?: stmt.length
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = stmt.span,
                    summary = "Loop-allocated IntArray($len) slot_${stmt.slotId} is still aliased by '$survivingVar' across loop back-edge",
                    originDetail = "slot_${stmt.slotId} comes from IntArray($len) at ${stmt.span.file}:${stmt.span.line}",
                    retentionDetail = "reference '$survivingVar' survives into the next iteration before prior storage is reclaimed",
                    callPath = callPath,
                    remediationHint = "Consume or overwrite all references to the previous iteration's array before the loop back-edge.",
                    siteId = siteId,
                )
            }
        }

        // C5: Loop back-edge survival checks for caller-materialized CALLER_SLOTs!
        for ((bid, idx, cr) in callSlotLocations) {
            val pt = cfg.pointOf.getValue(bid to idx)
            mutableSiteLivePts.getOrPut(cr.siteId) { LinkedHashSet() }.add(pt)
            val beforeLive = liveBeforeStmt[bid to idx].orEmpty()
            val beforePts = ptsBeforeStmt[bid to idx].orEmpty()
            val survivingVar = beforeLive.firstOrNull { varKey ->
                beforePts[varKey].orEmpty().any { it is IrOrigin.CallerResult && it.siteId == cr.siteId }
            }
            if (survivingVar != null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = cr.span,
                    summary = "Loop caller-slot '${cr.siteId}' is still aliased by '$survivingVar' across loop back-edge",
                    originDetail = "${cr.siteId} allocated at ${cr.span.file}:${cr.span.line}",
                    retentionDetail = "reference '$survivingVar' survives into the next iteration before caller-slot reuse",
                    callPath = callPath,
                    remediationHint = "Consume all references to the caller-slot result before the loop back-edge.",
                    siteId = cr.siteId,
                )
            }
        }

        for (blk in cfg.reachableBlocks) {
            for (idx in blk.statements.indices) {
                val pt = cfg.pointOf.getValue(blk.id to idx)
                val ptsHere = ptsBeforeStmt[blk.id to idx].orEmpty()
                val liveVarsHere = liveBeforeStmt[blk.id to idx].orEmpty() + liveAfterStmt[blk.id to idx].orEmpty()
                for (vk in liveVarsHere) {
                    for (o in ptsHere[vk].orEmpty()) {
                        if (isFrameOwnedOrigin(o)) {
                            mutableSiteLivePts.getOrPut(o.originId) { LinkedHashSet() }.add(pt)
                        }
                    }
                }

                val stmt = blk.statements[idx]
                when (stmt) {
                    is IrStmt.StoreGlobal -> {
                        val g = globalById[stmt.globalId]
                        for (o in atomPts(stmt.value, ptsHere)) {
                            if (isFrameOwnedOrigin(o)) {
                                val sp = originSpanOf(o, stmt.span)
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                    span = stmt.span,
                                    summary = "${g?.kotlinName ?: stmt.globalId} = <local array>",
                                    originDetail = "value comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                    retentionDetail = "${g?.kotlinName ?: stmt.globalId} survives beyond '${fn.kotlinName}' through static global '${stmt.globalId}'",
                                    callPath = callPath,
                                    remediationHint = "Use a bounded static array instead of storing a local/caller-slot slice into a global.",
                                    siteId = o.originId,
                                )
                            }
                        }
                    }
                    is IrStmt.Call -> {
                        val cSum = summaries[stmt.targetFunctionId]
                        if (cSum != null) {
                            for (rp in cSum.retainedParamIndices) {
                                val arg = stmt.args.getOrNull(rp) ?: continue
                                for (o in atomPts(arg, ptsHere)) {
                                    if (isFrameOwnedOrigin(o)) {
                                        val sp = originSpanOf(o, stmt.span)
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                            span = stmt.span,
                                            summary = "${cSum.kotlinName}(arg#$rp)",
                                            originDetail = "arg#$rp comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                            retentionDetail = "retained beyond ${o.scope} scope by '${cSum.kotlinName}'",
                                            callPath = callPath + (fnById[stmt.targetFunctionId]?.kotlinName ?: stmt.targetFunctionId),
                                            remediationHint = "Consume the array before returning or move storage to a static/bounded owner.",
                                            siteId = o.originId,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is IrStmt.IntrinsicCall -> {
                        val contract = contracts[stmt.intrinsicId]
                        if (contract != null && contract.modeled && !contract.allocatesNativeHeap) {
                            // H3: Fail closed when contract requires completion/cancellation proof!
                            if (contract.requiresCompletionProof) {
                                val firstLocalSite = stmt.args.firstNotNullOfOrNull { a ->
                                    atomPts(a, ptsHere).firstOrNull { isFrameOwnedOrigin(it) }?.originId
                                }
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
                                    span = stmt.span,
                                    summary = "Native binding '${stmt.intrinsicId}' requires completion/cancellation proof",
                                    originDetail = "contract '${contract.bindingId}' v${contract.contractVersion} sets requiresCompletionProof=true",
                                    callPath = callPath + stmt.intrinsicId,
                                    remediationHint = "Provide explicit synchronous completion or cancellation proof before scope exit.",
                                    siteId = firstLocalSite,
                                )
                            }
                            for (i in stmt.args.indices) {
                                val mode = contract.paramModes.getOrNull(i) ?: ParamAccessMode.READ
                                val retained = i in contract.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA
                                if (retained) {
                                    for (o in atomPts(stmt.args[i], ptsHere)) {
                                        if (isFrameOwnedOrigin(o)) {
                                            val sp = originSpanOf(o, stmt.span)
                                            diagnostics += StorageDiagnostic(
                                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                                span = stmt.span,
                                                summary = "${stmt.intrinsicId}(arg#$i)",
                                                originDetail = "arg#$i comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                                retentionDetail = "native binding '${stmt.intrinsicId}' retains pointer (${mode.name}) past ${o.scope} scope without completion proof",
                                                callPath = callPath + stmt.intrinsicId,
                                                remediationHint = "Use pinned static storage with explicit completion/cancellation proof.",
                                                siteId = o.originId,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }

            // Record live points at terminator too & check Return escapes (for BOTH ArraySlot and CallerResult!)
            val termPt = cfg.pointOf.getValue(blk.id to blk.statements.size)
            val termPts = ptsBeforeStmt[blk.id to blk.statements.size].orEmpty()
            val termLiveVars = liveBeforeStmt[blk.id to blk.statements.size].orEmpty()
            for (vk in termLiveVars) {
                for (o in termPts[vk].orEmpty()) {
                    if (isFrameOwnedOrigin(o)) {
                        mutableSiteLivePts.getOrPut(o.originId) { LinkedHashSet() }.add(termPt)
                    }
                }
            }

            val term = blk.terminator
            if (term is IrTerminator.Return && term.value != null) {
                for (o in atomPts(term.value, termPts)) {
                    if (isFrameOwnedOrigin(o)) {
                        mutableSiteLivePts.getOrPut(o.originId) { LinkedHashSet() }.add(termPt)
                        val isAllowedCallerSlotReturn = o is IrOrigin.ArraySlot &&
                            ownCallerSlotContract != null &&
                            ownCallerSlotContract.returnedSlotId == o.slotId &&
                            o.scope == StorageScopeKind.CALLER_SLOT
                        if (!isAllowedCallerSlotReturn) {
                            val sp = originSpanOf(o, term.span)
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                span = term.span,
                                summary = "return ${originDescOf(o)} escapes '${fn.kotlinName}'",
                                originDetail = "returned value comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                retentionDetail = "local/caller-slot storage of '${fn.kotlinName}' is reclaimed on return (never silently copy a reference to hide an escape)",
                                callPath = callPath,
                                remediationHint = "Accept a caller-provided destination array or allocate via a verified caller result slot.",
                                siteId = o.originId,
                            )
                        }
                    }
                }
            }
        }

        for ((siteId, ptsSet) in mutableSiteLivePts) {
            siteLivePoints[siteId] = ptsSet
            if (ptsSet.isNotEmpty()) {
                siteLiveRange[siteId] = ptsSet.min() to ptsSet.max()
            }
        }
    }
}
