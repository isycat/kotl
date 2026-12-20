package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrCallbackSlot
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStructDef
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

        data class StructSlot(
            val fnId: String,
            val slotId: Int,
            val structId: String,
            override val scope: StorageScopeKind,
        ) : IrOrigin {
            override val originId: String = "structalloc:$fnId:slot_$slotId"
        }

        data class ByteBufSlot(
            val fnId: String,
            val slotId: Int,
            val capacityBytes: Int,
            override val scope: StorageScopeKind,
        ) : IrOrigin {
            override val originId: String = "sbuf:$fnId:slot_$slotId"
        }

        data class LocalCell(
            val fnId: String,
            val localId: Int,
        ) : IrOrigin {
            override val originId: String = "localcell:$fnId:l$localId"
            override val scope: StorageScopeKind = StorageScopeKind.LOCAL_FRAME
        }

        data class ConstStrOrigin(
            val literalId: Int,
            val byteLen: Int,
        ) : IrOrigin {
            override val originId: String = "strlit:$literalId:$byteLen"
            override val scope: StorageScopeKind = StorageScopeKind.STATIC_STARTUP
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
            val alignmentBytes: Long = 4L,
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
        val isStruct: Boolean,
        val returnedSlotId: Int,
        val elementLength: Int,
        val elementSizeBytes: Long,
        val alignmentBytes: Long,
        val byteSize: Long,
        val description: String,
    )

    private fun isReferenceBearingType(
        type: IrType,
        structById: Map<String, IrStructDef> = emptyMap(),
        visiting: Set<String> = emptySet(),
    ): Boolean = when (type) {
        is IrType.IntArray, is IrType.StructRef, is IrType.StrView, is IrType.MutCell -> true
        is IrType.Nullable -> isReferenceBearingType(type.inner, structById, visiting)
        is IrType.StructVal -> {
            if (type.structId in visiting) false
            else structById[type.structId]?.fields?.any {
                isReferenceBearingType(it.type, structById, visiting + type.structId)
            } == true
        }
        else -> false
    }

    private fun scopeRank(s: StorageScopeKind): Int = when (s) {
        StorageScopeKind.STATIC_STARTUP -> 4
        StorageScopeKind.CALLER_SLOT -> 3
        StorageScopeKind.ENCLOSED_OBJECT -> 2
        StorageScopeKind.LOCAL_FRAME -> 1
        StorageScopeKind.ITERATION_SCRATCH -> 0
    }

    /**
     * C2: Caller-materialized `callslot_*` (`IrOrigin.CallerResult`) lives inside THIS function's
     * own stack frame (rank 1 = LOCAL_FRAME, or rank 0 = ITERATION_SCRATCH in a loop), NEVER in
     * the caller's caller (rank 3 = CALLER_SLOT)! Rank 3 is strictly reserved for incoming `Param`
     * origins and the callee's single delegated `kotl_out_slot`.
     */
    private fun originLifetimeRank(o: IrOrigin): Int = when (o) {
        is IrOrigin.CallerResult -> if (o.scope == StorageScopeKind.ITERATION_SCRATCH) 0 else 1
        else -> scopeRank(o.scope)
    }

    private fun isLongerLivedOrigin(holder: IrOrigin, value: IrOrigin): Boolean =
        originLifetimeRank(holder) > originLifetimeRank(value)

    private fun isLongerLivedScope(holderScope: StorageScopeKind, value: IrOrigin): Boolean =
        scopeRank(holderScope) > originLifetimeRank(value)

    private fun computeCallbackSlotLayout(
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
                    cur = StorageMath.checkedAlignUp(cur, lay.alignmentBytes, h.span, "callback slot '${cb.slotId}' capture")
                    cur = StorageMath.checkedAdd(cur, lay.sizeBytes, h.span, "callback slot '${cb.slotId}' capture")
                    maxAlign = maxOf(maxAlign, lay.alignmentBytes)
                }
            }
            if (cur > maxCapBytes) maxCapBytes = cur
        }
        val tagAndCap = StorageMath.checkedAdd(4L, maxCapBytes, cb.span, "callback slot '${cb.slotId}'")
        return AbiTypeLayout(
            sizeBytes = StorageMath.checkedAlignUp(tagAndCap, maxAlign, cb.span, "callback slot '${cb.slotId}' align"),
            alignmentBytes = maxAlign,
        )
    }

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
        val structById = module.structs.associateBy { it.id }
        val callbackSlotById = module.callbackSlots.associateBy { it.slotId }
        val effectiveCallerSlotFunctions = callerSlotFunctions + module.callerSlotFunctionIds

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
                        is IrStmt.DispatchCallback -> {
                            val cbSlot = callbackSlotById[stmt.slotId]
                            if (cbSlot == null) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                    span = stmt.span,
                                    summary = "Dispatch to undeclared callback slot '${stmt.slotId}'",
                                    callPath = callPathToFn.getValue(fid) + "dispatch(${stmt.slotId})",
                                    remediationHint = "Declare finite callback slot '${stmt.slotId}' in IrModule.callbackSlots.",
                                )
                            } else {
                                for (h in cbSlot.handlers) {
                                    val target = fnById[h.handlerFunctionId]
                                    if (target == null) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                            span = stmt.span,
                                            summary = "Callback slot '${stmt.slotId}' references unresolved handler '${h.handlerFunctionId}'",
                                            callPath = callPathToFn.getValue(fid) + h.handlerFunctionId,
                                            remediationHint = "All registered callback handlers must exist in the closed IR module.",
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
                outputMaxBytes = computeOutputMaxBytes(fn, budgets, structById),
                hasFailureEdges = false,
                usesCallerResultSlot = fid in effectiveCallerSlotFunctions,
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
                    structById = structById,
                    contextCount = contextsByFn[fid]?.size ?: 1,
                    usesCallerSlot = fid in effectiveCallerSlotFunctions,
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
        // Only a single non-loop directly-returned AllocIntArray or AllocStruct is admitted as CALLER_SLOT;
        // mixed returns (param/global + alloc), sbuf/localcell returns, or loop-allocated returns are REJECTED (KOTL-XMM-004)!
        val callerSlotContracts = LinkedHashMap<String, CallerSlotCalleeContract>()
        for (fid in reachableFns) {
            if (fid !in effectiveCallerSlotFunctions) continue
            val cfg = cfgByFn.getValue(fid)
            val fn = cfg.fn
            val callPath = callPathToFn[fid] ?: listOf(fn.kotlinName)
            val retOrigins = summaries[fid]?.returnAliasOrigins.orEmpty()
            val arrPrefix = "alloc:${fn.id}:slot_"
            val structPrefix = "structalloc:${fn.id}:slot_"
            val sbufPrefix = "sbuf:${fn.id}:slot_"
            val cellPrefix = "localcell:${fn.id}:"
            val returnedLocalSlots = retOrigins.filter {
                it.startsWith(arrPrefix) || it.startsWith(structPrefix) || it.startsWith(sbufPrefix) || it.startsWith(cellPrefix)
            }
            val returnedNonLocal = retOrigins.filter { it !in returnedLocalSlots }

            if (returnedLocalSlots.isNotEmpty() && returnedNonLocal.isNotEmpty()) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = fn.span,
                    summary = "Caller-slot function '${fn.kotlinName}' mixes newly allocated local storage with non-local alias(es) ${returnedNonLocal.joinToString(", ")}",
                    originDetail = "returned origins: ${retOrigins.sorted().joinToString(", ")}",
                    retentionDetail = "cannot mix caller-provided slot allocation with aliased parameter/global returns without corrupting aliasing or escaping",
                    callPath = callPath,
                    remediationHint = "Return either strictly a newly constructed caller-slot aggregate or strictly an aliased input parameter.",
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
                if (retSiteId.startsWith(arrPrefix)) {
                    val slotId = retSiteId.removePrefix(arrPrefix).toIntOrNull()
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
                                    callerSlotContracts[fid] = CallerSlotCalleeContract(
                                        isStruct = false,
                                        returnedSlotId = slotId,
                                        elementLength = allocStmt.length,
                                        elementSizeBytes = 4L,
                                        alignmentBytes = 4L,
                                        byteSize = bytes,
                                        description = "IntArray(${allocStmt.length})",
                                    )
                                } catch (ex: StorageOverflowException) {
                                    diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = retSiteId)
                                }
                            }
                        }
                    }
                } else if (retSiteId.startsWith(structPrefix)) {
                    val slotId = retSiteId.removePrefix(structPrefix).toIntOrNull()
                    if (slotId != null) {
                        val allocLoc = cfg.reachableBlocks.firstNotNullOfOrNull { blk ->
                            blk.statements.firstOrNull { it is IrStmt.AllocStruct && it.slotId == slotId }?.let { blk to (it as IrStmt.AllocStruct) }
                        }
                        if (allocLoc != null) {
                            val (blk, allocStmt) = allocLoc
                            if (blk.id in cfg.loopBlocks) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                    span = allocStmt.span,
                                    summary = "Caller-slot function '${fn.kotlinName}' allocates returned struct '${allocStmt.structId}' inside a loop",
                                    originDetail = "$retSiteId at ${allocStmt.span.file}:${allocStmt.span.line}",
                                    retentionDetail = "loop-allocated storage cannot be bound to a single caller result slot",
                                    callPath = callPath,
                                    remediationHint = "Move the returned struct construction outside the loop.",
                                    siteId = retSiteId,
                                )
                            } else {
                                try {
                                    val abi = StorageAbi.layoutOf(
                                        IrType.StructVal(allocStmt.structId),
                                        budgets.pointerSizeBytes,
                                        budgets.pointerAlignmentBytes,
                                        structById,
                                    )
                                    val defName = structById[allocStmt.structId]?.kotlinName ?: allocStmt.structId
                                    callerSlotContracts[fid] = CallerSlotCalleeContract(
                                        isStruct = true,
                                        returnedSlotId = slotId,
                                        elementLength = 1,
                                        elementSizeBytes = abi.sizeBytes,
                                        alignmentBytes = abi.alignmentBytes,
                                        byteSize = abi.sizeBytes,
                                        description = "struct $defName",
                                    )
                                } catch (ex: StorageOverflowException) {
                                    diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = retSiteId)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5c. Compute DAG-propagated worst-case UTF-8 byte lengths for String & String? parameters
        //     and returns (M7) so output-capped native bindings (KOTL-XMM-014) verify soundly.
        val (paramMaxStrBytesByFn, returnMaxStrBytesByFn) = computeInterproceduralParamStrBounds(
            reachableFns = reachableFns,
            cfgByFn = cfgByFn,
            budgets = budgets,
        )

        // 6. Per-function points-to, backward liveness (with loop back-edge check!), escape verification,
        //    CALLER_SLOT materialization at call sites, and allocation origin creation.
        val originsBySiteId = LinkedHashMap<String, AllocationOrigin>()
        val siteLivePoints = LinkedHashMap<String, Set<Int>>()
        val siteLiveRange = LinkedHashMap<String, Pair<Int, Int>>()

        // Static globals first
        for (g in module.globals) {
            try {
                val abi = StorageAbi.layoutOf(g.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes, structById)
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
        // Static finite callback slots
        for (cb in module.callbackSlots) {
            val siteId = "cbslot:${cb.slotId}"
            try {
                val abi = computeCallbackSlotLayout(cb, budgets, structById)
                originsBySiteId[siteId] = AllocationOrigin(
                    siteId = siteId,
                    functionId = "<static>",
                    blockId = null,
                    stmtIndex = null,
                    span = cb.span,
                    scope = StorageScopeKind.STATIC_STARTUP,
                    elementCount = cb.maxRegistrations.toLong(),
                    elementSizeBytes = abi.sizeBytes,
                    headerBytes = 4L,
                    transitivePayloadBytes = (abi.sizeBytes - 4L).coerceAtLeast(0L),
                    alignmentBytes = abi.alignmentBytes,
                    totalBytes = abi.sizeBytes,
                    zeroInitializedOnReuse = false,
                    inFunctionFrame = false,
                    description = "callback slot '${cb.slotId}' (max=${cb.maxRegistrations})",
                )
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic.copy(siteId = siteId)
            }
        }

        val scalarFrameBytesByFn = LinkedHashMap<String, Long>()
        for (fid in reachableFns) {
            val cfg = cfgByFn.getValue(fid)
            val callPath = callPathToFn[fid] ?: listOf(cfg.fn.kotlinName)
            val ownCallerSlotContract = callerSlotContracts[fid]

            // M3: Validate fn.arraySlots, fn.structSlots, fn.byteBufSlots uniqueness & consistency
            validateFunctionArraySlots(cfg, callPath, diagnostics)
            validateFunctionStructAndByteBufSlots(cfg, structById, callPath, diagnostics)

            // Account scalar/slice/struct-val/nullable locals frame overhead
            try {
                var scalarCursor = 0L
                for (l in cfg.fn.locals) {
                    val lay = StorageAbi.layoutOf(l.type, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes, structById)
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
                structById = structById,
                summaries = summaries,
                contracts = contracts,
                budgets = budgets,
                ownCallerSlotContract = ownCallerSlotContract,
                callerSlotContracts = callerSlotContracts,
                paramMaxStrBytes = paramMaxStrBytesByFn[fid].orEmpty(),
                returnMaxStrBytesByFn = returnMaxStrBytesByFn,
                originsBySiteId = originsBySiteId,
                siteLivePoints = siteLivePoints,
                siteLiveRange = siteLiveRange,
                diagnostics = diagnostics,
            )
        }

        // 6b. Phase 7 Tier 3 bounded callbacks: bridge to Phase 6 AliasAndEffectEngine for
        //     overwritten-callback (KOTL-XMM-006) & escaping-frame-capture (KOTL-XMM-004) proofs!
        if (module.callbackSlots.isNotEmpty()) {
            verifyCallbacksViaAliasAndEffectEngine(
                module = module,
                reachableFns = reachableFns,
                cfgByFn = cfgByFn,
                structById = structById,
                budgets = budgets,
                contracts = contracts,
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

    private fun validateFunctionStructAndByteBufSlots(
        cfg: FunctionCfgInfo,
        structById: Map<String, IrStructDef>,
        callPath: List<String>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fn = cfg.fn
        val declaredStructById = LinkedHashMap<Int, String>()
        for (slot in fn.structSlots) {
            if (slot.slotId in declaredStructById) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                    span = slot.span,
                    summary = "Duplicate declared IrStructSlot id ${slot.slotId} in '${fn.kotlinName}'",
                    callPath = callPath,
                    siteId = "structalloc:${fn.id}:slot_${slot.slotId}",
                )
            } else {
                declaredStructById[slot.slotId] = slot.structId
            }
        }
        val declaredBufById = LinkedHashMap<Int, Int>()
        for (slot in fn.byteBufSlots) {
            if (slot.slotId in declaredBufById) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                    span = slot.span,
                    summary = "Duplicate declared IrByteBufSlot id ${slot.slotId} in '${fn.kotlinName}'",
                    callPath = callPath,
                    siteId = "sbuf:${fn.id}:slot_${slot.slotId}",
                )
            } else {
                declaredBufById[slot.slotId] = slot.capacityBytes
            }
        }
        val seenStructSlots = HashSet<Int>()
        val seenBufSlots = HashSet<Int>()
        for (blk in cfg.reachableBlocks) {
            for (stmt in blk.statements) {
                when (stmt) {
                    is IrStmt.AllocStruct -> {
                        val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                        if (!seenStructSlots.add(stmt.slotId)) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = stmt.span,
                                summary = "Duplicate AllocStruct targeting slotId ${stmt.slotId} in '${fn.kotlinName}'",
                                callPath = callPath,
                                siteId = siteId,
                            )
                        }
                        if (declaredStructById[stmt.slotId] != stmt.structId || stmt.structId !in structById) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = stmt.span,
                                summary = "AllocStruct slotId=${stmt.slotId} struct='${stmt.structId}' mismatches declared fn.structSlots",
                                callPath = callPath,
                                siteId = siteId,
                            )
                        }
                    }
                    is IrStmt.FormatString -> {
                        val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                        if (!seenBufSlots.add(stmt.slotId)) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = stmt.span,
                                summary = "Duplicate FormatString targeting slotId ${stmt.slotId} in '${fn.kotlinName}'",
                                callPath = callPath,
                                siteId = siteId,
                            )
                        }
                        if (declaredBufById[stmt.slotId] != stmt.capacityBytes || stmt.capacityBytes < 0) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = stmt.span,
                                summary = "FormatString slotId=${stmt.slotId} capacity=${stmt.capacityBytes} mismatches declared fn.byteBufSlots",
                                callPath = callPath,
                                siteId = siteId,
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun computeOutputMaxBytes(
        fn: IrFunction,
        budgets: StorageBudgetConfig,
        structById: Map<String, IrStructDef>,
    ): Long? {
        val ret = fn.returnType
        return when (ret) {
            is IrType.IntArray -> ret.fixedLength?.let { len -> if (len >= 0) len.toLong() * 4L else null }
            is IrType.StrView -> ret.maxByteLength?.toLong()
            else -> StorageAbi.layoutOf(ret, budgets.pointerSizeBytes, budgets.pointerAlignmentBytes, structById).sizeBytes
        }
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

    private fun computeInterproceduralParamStrBounds(
        reachableFns: Set<String>,
        cfgByFn: Map<String, FunctionCfgInfo>,
        budgets: StorageBudgetConfig,
    ): Pair<Map<String, Map<Int, Long?>>, Map<String, Long?>> {
        // M7: Track worst-case UTF-8 byte lengths for String AND String? parameters & return values
        // across intraprocedural CFG fixpoints (handling loop back-edge reassignments) + interprocedural calls!
        val paramBounds = LinkedHashMap<String, LinkedHashMap<Int, Long?>>()
        val paramHasCaller = LinkedHashMap<String, MutableSet<Int>>()
        val returnBounds = LinkedHashMap<String, Long?>()
        val returnHasValue = HashSet<String>()

        fun mergeBound(existing: Long?, incoming: Long?, alreadySeen: Boolean): Long? {
            if (!alreadySeen) return incoming
            if (existing == null || incoming == null) return null
            return maxOf(existing, incoming)
        }

        var changed = true
        var iter = 0
        while (changed && iter < budgets.maxFixpointIterations) {
            changed = false
            iter++
            for (fid in reachableFns) {
                val cfg = cfgByFn[fid] ?: continue
                val fn = cfg.fn
                val maxByVar = HashMap<String, Long?>()
                val seenVar = HashSet<String>()
                for (p in fn.params) {
                    if (isStrOrNullableStr(p.type)) {
                        val b = declaredStrBound(p.type) ?: paramBounds[fid]?.get(p.index)
                        maxByVar["p:${p.index}"] = b
                        seenVar += "p:${p.index}"
                    }
                }
                fun atomBound(a: IrAtom): Long? = when (a) {
                    is IrAtom.ConstStr -> a.byteLen.toLong()
                    is IrAtom.ConstNull -> 0L
                    is IrAtom.ParamRef -> declaredStrBound(a.type) ?: maxByVar["p:${a.paramIndex}"]
                    is IrAtom.LocalRef -> declaredStrBound(a.type) ?: maxByVar["l:${a.localId}"]
                    is IrAtom.TempRef -> declaredStrBound(a.type) ?: maxByVar["t:${a.tempId}"]
                    is IrAtom.GlobalRef -> declaredStrBound(a.type)
                    else -> null
                }
                fun recordVar(key: String, bound: Long?): Boolean {
                    val already = key in seenVar
                    val prev = maxByVar[key]
                    val next = mergeBound(prev, bound, already)
                    if (!already || next != prev) {
                        seenVar += key
                        maxByVar[key] = next
                        return true
                    }
                    return false
                }
                var innerChanged = true
                var innerIter = 0
                while (innerChanged && innerIter < budgets.maxFixpointIterations) {
                    innerChanged = false
                    innerIter++
                    for (blk in cfg.reachableBlocks) {
                        for (stmt in blk.statements) {
                            when (stmt) {
                                is IrStmt.FormatString -> if (recordVar("t:${stmt.destTempId}", stmt.capacityBytes.toLong())) innerChanged = true
                                is IrStmt.AssignTemp -> if (isStrOrNullableStr(stmt.type)) {
                                    if (recordVar("t:${stmt.tempId}", atomBound(stmt.value))) innerChanged = true
                                }
                                is IrStmt.StoreLocal -> if (isStrOrNullableStr(stmt.value.type)) {
                                    if (recordVar("l:${stmt.localId}", atomBound(stmt.value))) innerChanged = true
                                }
                                is IrStmt.EvalTemp -> if (isStrOrNullableStr(stmt.type)) {
                                    val b = when (val e = stmt.expr) {
                                        is IrExpr.Atom -> atomBound(e.atom)
                                        is IrExpr.WrapNullable -> atomBound(e.value)
                                        is IrExpr.UnwrapNullable -> atomBound(e.operand)
                                        else -> declaredStrBound(stmt.type)
                                    }
                                    if (recordVar("t:${stmt.tempId}", b)) innerChanged = true
                                }
                                is IrStmt.Call -> {
                                    val targetMap = paramBounds.getOrPut(stmt.targetFunctionId) { LinkedHashMap() }
                                    val seenSet = paramHasCaller.getOrPut(stmt.targetFunctionId) { HashSet() }
                                    stmt.args.forEachIndexed { idx, arg ->
                                        if (isStrOrNullableStr(arg.type)) {
                                            val argB = atomBound(arg)
                                            val already = idx in seenSet
                                            val prev = targetMap[idx]
                                            val next = mergeBound(prev, argB, already)
                                            if (!already || next != prev) {
                                                seenSet += idx
                                                targetMap[idx] = next
                                                changed = true
                                            }
                                        }
                                    }
                                    if (stmt.destTempId != null && isStrOrNullableStr(stmt.returnType)) {
                                        val retB = declaredStrBound(stmt.returnType)
                                            ?: if (stmt.targetFunctionId in returnHasValue) returnBounds[stmt.targetFunctionId] else null
                                        if (recordVar("t:${stmt.destTempId}", retB)) innerChanged = true
                                    }
                                }
                                else -> Unit
                            }
                        }
                        val term = blk.terminator
                        if (term is IrTerminator.Return && term.value != null && isStrOrNullableStr(fn.returnType)) {
                            val rb = atomBound(term.value)
                            val already = fid in returnHasValue
                            val prev = returnBounds[fid]
                            val next = mergeBound(prev, rb, already)
                            if (!already || next != prev) {
                                returnHasValue += fid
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

    private fun verifyCallbacksViaAliasAndEffectEngine(
        module: IrModule,
        reachableFns: Set<String>,
        cfgByFn: Map<String, FunctionCfgInfo>,
        structById: Map<String, IrStructDef>,
        budgets: StorageBudgetConfig,
        contracts: Map<String, StorageBindingContract>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fnById = module.functions.associateBy { it.id }
        val cbSlotById = module.callbackSlots.associateBy { it.slotId }
        val effectGlobals = module.globals.map { g ->
            EffectGlobal(
                id = g.id,
                sizeBytes = 4L,
                alignmentBytes = 4L,
                mutable = g.isMutable,
                span = g.span,
            )
        }
        val effectFns = mutableListOf<EffectFunction>()
        fun atomVarName(a: IrAtom): String? = when (a) {
            is IrAtom.ParamRef -> "p:${a.paramIndex}"
            is IrAtom.LocalRef -> "l:${a.localId}"
            is IrAtom.TempRef -> "t:${a.tempId}"
            else -> null
        }

        for (fid in reachableFns) {
            val cfg = cfgByFn[fid] ?: continue
            val fn = fnById[fid] ?: continue
            var nextSynthBlkId = (cfg.reachableBlocks.maxOfOrNull { it.id } ?: 0) + 1000
            val eBlocks = mutableListOf<EffectBlock>()
            for (blk in cfg.reachableBlocks) {
                val inLoop = blk.id in cfg.loopBlocks
                val scope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.LOCAL_FRAME
                var curBlkId = blk.id
                var curLabel = blk.label
                var ops = mutableListOf<EffectOp>()
                for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.AllocIntArray -> ops += EffectOp.Alloc(
                            siteId = "cb_arr:${fn.id}:slot_${stmt.slotId}",
                            destVar = "t:${stmt.destTempId}",
                            scope = scope,
                            elementCount = 1L,
                            elementPayloadMaxBytes = 4L,
                            mutable = true,
                            zeroInitializedOnReuse = inLoop,
                            span = stmt.span,
                        )
                        is IrStmt.AllocStruct -> {
                            ops += EffectOp.Alloc(
                                siteId = "cb_struct:${fn.id}:slot_${stmt.slotId}",
                                destVar = "t:${stmt.destTempId}",
                                scope = scope,
                                elementCount = 1L,
                                elementPayloadMaxBytes = 4L,
                                mutable = true,
                                zeroInitializedOnReuse = inLoop,
                                span = stmt.span,
                            )
                            stmt.fieldValues.forEachIndexed { fIdx, fv ->
                                atomVarName(fv)?.let { fvn ->
                                    ops += EffectOp.FieldStore("t:${stmt.destTempId}", "f$fIdx", fvn, stmt.span)
                                }
                            }
                        }
                        is IrStmt.FormatString -> ops += EffectOp.Alloc(
                            siteId = "cb_sbuf:${fn.id}:slot_${stmt.slotId}",
                            destVar = "t:${stmt.destTempId}",
                            scope = scope,
                            elementCount = 1L,
                            elementPayloadMaxBytes = 4L,
                            mutable = false,
                            zeroInitializedOnReuse = inLoop,
                            span = stmt.span,
                        )
                        is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                            is IrExpr.Atom -> atomVarName(e.atom)?.let { src ->
                                ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                            }
                            is IrExpr.WrapNullable -> atomVarName(e.value)?.let { src ->
                                ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                            }
                            is IrExpr.UnwrapNullable -> atomVarName(e.operand)?.let { src ->
                                ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                            }
                            is IrExpr.SliceView -> atomVarName(e.array)?.let { src ->
                                ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                            }
                            is IrExpr.ConstructStructVal -> {
                                // C1: Carry embedded field origins into StructVal temp!
                                val refFields = e.fieldValues.mapNotNull { fv ->
                                    if (isReferenceBearingType(fv.type, structById)) atomVarName(fv) else null
                                }
                                if (refFields.size == 1) {
                                    ops += EffectOp.Alias("t:${stmt.tempId}", refFields.single(), stmt.span)
                                } else if (refFields.size > 1) {
                                    ops += EffectOp.Alloc(
                                        siteId = "cb_sval:${fn.id}:b${blk.id}_s${stmtIdx}",
                                        destVar = "t:${stmt.tempId}",
                                        scope = scope,
                                        elementCount = 1L,
                                        elementPayloadMaxBytes = 4L,
                                        mutable = false,
                                        span = stmt.span,
                                    )
                                    refFields.forEachIndexed { idx, rv ->
                                        ops += EffectOp.FieldStore("t:${stmt.tempId}", "f$idx", rv, stmt.span)
                                    }
                                }
                            }
                            is IrExpr.FieldGet -> if (isReferenceBearingType(e.type, structById)) {
                                atomVarName(e.target)?.let { src ->
                                    ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                                }
                            }
                            is IrExpr.LoadCell -> if (isReferenceBearingType(e.type, structById)) {
                                atomVarName(e.cell)?.let { src ->
                                    ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                                }
                            }
                            is IrExpr.AddrOfLocal -> ops += EffectOp.CreateCapturedCell(
                                cellId = "${fn.id}_l${e.localId}_b${blk.id}_s${stmtIdx}",
                                destVar = "t:${stmt.tempId}",
                                scope = StorageScopeKind.LOCAL_FRAME,
                                sizeBytes = 4L,
                                mutable = true,
                                span = stmt.span,
                            )
                            else -> Unit
                        }
                        is IrStmt.AssignTemp -> atomVarName(stmt.value)?.let { src ->
                            ops += EffectOp.Alias("t:${stmt.tempId}", src, stmt.span)
                        }
                        is IrStmt.StoreLocal -> atomVarName(stmt.value)?.let { src ->
                            ops += EffectOp.Alias("l:${stmt.localId}", src, stmt.span)
                        }
                        is IrStmt.FieldSet -> {
                            val ow = atomVarName(stmt.target)
                            val vv = atomVarName(stmt.value)
                            if (ow != null && vv != null) {
                                ops += EffectOp.FieldStore(ow, "f${stmt.fieldIndex}", vv, stmt.span)
                            }
                        }
                        is IrStmt.StoreCell -> {
                            val cw = atomVarName(stmt.cell)
                            val vv = atomVarName(stmt.value)
                            if (cw != null && vv != null) {
                                ops += EffectOp.FieldStore(cw, "cell", vv, stmt.span)
                            }
                        }
                        is IrStmt.RegisterCallback -> {
                            val capVars = mutableListOf<String>()
                            for (ca in stmt.capturedAtoms) {
                                if (isReferenceBearingType(ca.type, structById)) {
                                    atomVarName(ca)?.let { capVars += it }
                                }
                            }
                            ops += EffectOp.RegisterCallback(
                                slotId = stmt.slotId,
                                callbackName = stmt.handlerFunctionId,
                                slotOwnerScope = StorageScopeKind.STATIC_STARTUP,
                                capturedVars = capVars,
                                retainedBufferVars = emptyList(),
                                previousReleaseProven = false,
                                span = stmt.span,
                            )
                        }
                        is IrStmt.DispatchCallback -> {
                            // C5: Branch non-deterministically to every handler registered for this slot
                            // (plus an empty-slot fallthrough) so handler bodies & nested registrations are verified!
                            val slot = cbSlotById[stmt.slotId]
                            val activeHandlers = slot?.handlers?.filter { it.handlerFunctionId in reachableFns }.orEmpty()
                            if (activeHandlers.isNotEmpty()) {
                                val joinBlkId = nextSynthBlkId++
                                var prevBlkId = curBlkId
                                var prevLabel = curLabel
                                var prevOps = ops
                                for (h in activeHandlers) {
                                    val hBlkId = nextSynthBlkId++
                                    val nextBranchBlkId = nextSynthBlkId++
                                    eBlocks += EffectBlock(
                                        id = prevBlkId,
                                        label = prevLabel,
                                        ops = prevOps,
                                        terminator = EffectTerminator.Branch(hBlkId, nextBranchBlkId, stmt.span),
                                    )
                                    eBlocks += EffectBlock(
                                        id = hBlkId,
                                        label = "cb_dispatch_${h.tag}",
                                        ops = listOf(
                                            EffectOp.Call(
                                                calleeId = h.handlerFunctionId,
                                                argVars = h.capturedParamTypes.indices.map { "__cb_cap_$it" },
                                                destVar = null,
                                                span = stmt.span,
                                            )
                                        ),
                                        terminator = EffectTerminator.Goto(joinBlkId, stmt.span),
                                    )
                                    prevBlkId = nextBranchBlkId
                                    prevLabel = "cb_dispatch_next_${h.tag}"
                                    prevOps = mutableListOf()
                                }
                                // Final fallthrough branch (slot might be empty at dispatch!)
                                eBlocks += EffectBlock(
                                    id = prevBlkId,
                                    label = prevLabel,
                                    ops = prevOps,
                                    terminator = EffectTerminator.Goto(joinBlkId, stmt.span),
                                )
                                curBlkId = joinBlkId
                                curLabel = "cb_dispatch_join"
                                ops = mutableListOf()
                            }
                        }
                        is IrStmt.ClearCallback -> ops += EffectOp.DeregisterCallback(
                            slotId = stmt.slotId,
                            span = stmt.span,
                        )
                        is IrStmt.Call -> if (stmt.targetFunctionId in reachableFns) {
                            ops += EffectOp.Call(
                                calleeId = stmt.targetFunctionId,
                                argVars = stmt.args.mapIndexed { idx, a -> atomVarName(a) ?: "__const_$idx" },
                                destVar = stmt.destTempId?.let { "t:$it" },
                                span = stmt.span,
                            )
                        }
                        else -> Unit
                    }
                }
                val eTerm = when (val t = blk.terminator) {
                    is IrTerminator.Goto -> EffectTerminator.Goto(t.targetBlockId, t.span)
                    is IrTerminator.Branch -> EffectTerminator.Branch(t.trueBlockId, t.falseBlockId, t.span)
                    is IrTerminator.Return -> EffectTerminator.Return(t.value?.let { atomVarName(it) }, t.span)
                    is IrTerminator.Fault -> EffectTerminator.FaultExit(t.detail, t.span)
                }
                eBlocks += EffectBlock(curBlkId, curLabel, ops, eTerm)
            }
            effectFns += EffectFunction(
                id = fn.id,
                name = fn.kotlinName,
                paramNames = fn.params.map { "p:${it.index}" },
                blocks = eBlocks,
                isEntry = false,
                span = fn.span,
            )
        }

        // C5: Synthesize root calling all global initializers before entryFunctionId!
        val entrySpan = fnById[module.entryFunctionId]?.span ?: module.callbackSlots.first().span
        val rootOps = mutableListOf<EffectOp>()
        for (g in module.globals) {
            val initId = g.initFunctionId
            if (initId != null && initId in reachableFns) {
                rootOps += EffectOp.Call(initId, emptyList(), null, span = g.span)
            }
        }
        rootOps += EffectOp.Call(module.entryFunctionId, emptyList(), null, span = entrySpan)
        val rootFnId = "__kotl_effect_root__"
        effectFns += EffectFunction(
            id = rootFnId,
            name = "<root>",
            paramNames = emptyList(),
            blocks = listOf(EffectBlock(0, "entry", rootOps, EffectTerminator.Return(null, entrySpan))),
            isEntry = true,
            span = entrySpan,
        )

        val effectModule = EffectModule(
            entryFunctionId = rootFnId,
            globals = effectGlobals,
            functions = effectFns,
        )
        // Use generous RAM budgets because exact capacity budgets are enforced directly by StorageAnalyzer.
        val effectBudgets = budgets.copy(
            maxStaticRamBytes = maxOf(budgets.maxStaticRamBytes, 1024L * 1024L),
            maxScratchBytes = maxOf(budgets.maxScratchBytes, 1024L * 1024L),
            maxStackBytes = maxOf(budgets.maxStackBytes, 1024L * 1024L),
            maxTotalRamBytes = maxOf(budgets.maxTotalRamBytes, 4L * 1024L * 1024L),
        )
        val effectRes = AliasAndEffectEngine.analyze(effectModule, effectBudgets, contracts)
        val callbackCodes = setOf(
            StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
            StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
            StorageDiagnosticCodes.CROSS_LIFETIME_REFERENCE_CYCLE,
            StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
            StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
            StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
        )
        for (d in effectRes.analysis.diagnostics) {
            if (d.code in callbackCodes) {
                diagnostics += d
            }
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
        structById: Map<String, IrStructDef>,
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
                outputMaxBytes = computeOutputMaxBytes(fn, budgets, structById),
                hasFailureEdges = false,
                usesCallerResultSlot = usesCallerSlot,
            ) to true
        }

        val entryId = cfg.reachableBlocks.first().id
        val initPts = fn.params.associate { "p:${it.index}" to setOf("param:${it.index}") }
        val inPts = LinkedHashMap<Int, Map<String, Set<String>>>()
        val outPts = LinkedHashMap<Int, Map<String, Set<String>>>()
        val fieldPts = LinkedHashMap<Pair<String, Int>, MutableSet<String>>()
        inPts[entryId] = initPts

        fun atomOrigins(atom: IrAtom, env: Map<String, Set<String>>): Set<String> = when (atom) {
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.GlobalRef -> setOf("global:${atom.globalId}")
            else -> emptySet()
        }

        fun expandTransitiveOrigins(seeds: Set<String>): Set<String> {
            if (seeds.isEmpty() || fieldPts.isEmpty()) return seeds
            val visited = LinkedHashSet<String>(seeds)
            val q = ArrayDeque<String>()
            seeds.forEach { q.addLast(it) }
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                for ((k, vals) in fieldPts) {
                    if (k.first == cur) {
                        for (v in vals) {
                            if (visited.add(v)) q.addLast(v)
                        }
                    }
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
                val targetOrigins = atomOrigins(expr.target, env)
                for (ow in targetOrigins) {
                    fieldPts[ow to expr.fieldIndex]?.let { out.addAll(it) }
                    if (isReferenceBearingType(expr.type, structById) &&
                        (ow.startsWith("param:") || ow.startsWith("global:") || expr.target.type is IrType.StructVal)
                    ) {
                        out += ow
                    }
                }
                out
            }
            is IrExpr.LoadCell -> {
                val out = LinkedHashSet<String>()
                val cellOrigins = atomOrigins(expr.cell, env)
                val localCellPrefix = "localcell:${fn.id}:l"
                for (co in cellOrigins) {
                    if (co.startsWith(localCellPrefix)) {
                        val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                        if (lid != null) out.addAll(env["l:$lid"].orEmpty())
                    }
                    fieldPts[co to 0]?.let { out.addAll(it) }
                    if (isReferenceBearingType(expr.type, structById) &&
                        (co.startsWith("param:") || co.startsWith("global:"))
                    ) {
                        out += co
                    }
                }
                out
            }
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
                        is IrStmt.AllocStruct -> {
                            val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                            env["t:${stmt.destTempId}"] = setOf(siteId)
                            stmt.fieldValues.forEachIndexed { fIdx, fv ->
                                val fvOrig = atomOrigins(fv, env)
                                if (fvOrig.isNotEmpty() && fieldPts.getOrPut(siteId to fIdx) { LinkedHashSet() }.addAll(fvOrig)) {
                                    changed = true
                                }
                            }
                        }
                        is IrStmt.FormatString -> env["t:${stmt.destTempId}"] = setOf("sbuf:${fn.id}:slot_${stmt.slotId}")
                        is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = exprOrigins(stmt.expr, env)
                        is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomOrigins(stmt.value, env)
                        is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomOrigins(stmt.value, env)
                        is IrStmt.FieldSet -> {
                            val valOrig = atomOrigins(stmt.value, env)
                            if (valOrig.isNotEmpty()) {
                                for (ow in atomOrigins(stmt.target, env)) {
                                    if (fieldPts.getOrPut(ow to stmt.fieldIndex) { LinkedHashSet() }.addAll(valOrig)) {
                                        changed = true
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
                                        if (lid != null) {
                                            env["l:$lid"] = env["l:$lid"].orEmpty() + valOrig
                                        }
                                    }
                                    if (fieldPts.getOrPut(co to 0) { LinkedHashSet() }.addAll(valOrig)) {
                                        changed = true
                                    }
                                }
                            }
                        }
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
                        is IrStmt.StoreGlobal,
                        is IrStmt.ArraySet,
                        is IrStmt.RegisterCallback,
                        is IrStmt.DispatchCallback,
                        is IrStmt.ClearCallback,
                        -> Unit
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
        val capturedCells = LinkedHashSet<String>()
        val allocSites = LinkedHashSet<String>()
        val cbMult = LinkedHashMap<String, Int>()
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
                    is IrStmt.AllocStruct -> {
                        val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                        allocSites += siteId
                        env["t:${stmt.destTempId}"] = setOf(siteId)
                    }
                    is IrStmt.FormatString -> {
                        val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                        allocSites += siteId
                        env["t:${stmt.destTempId}"] = setOf(siteId)
                    }
                    is IrStmt.EvalTemp -> {
                        env["t:${stmt.tempId}"] = exprOrigins(stmt.expr, env)
                        when (val e = stmt.expr) {
                            is IrExpr.ArrayGet -> hasFailure = true
                            is IrExpr.UnwrapNullable -> if (e.checked) hasFailure = true
                            is IrExpr.AddrOfLocal -> capturedCells += "local:${fn.id}:l${e.localId}"
                            else -> Unit
                        }
                    }
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomOrigins(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomOrigins(stmt.value, env)
                    is IrStmt.StoreGlobal -> {
                        written += "global:${stmt.globalId}"
                        for (o in expandTransitiveOrigins(atomOrigins(stmt.value, env))) {
                            if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                        }
                    }
                    is IrStmt.ArraySet -> {
                        hasFailure = true
                        written.addAll(atomOrigins(stmt.array, env))
                    }
                    is IrStmt.FieldSet -> {
                        val owners = atomOrigins(stmt.target, env)
                        written.addAll(owners)
                        // C3: Storing into a param/global struct retains all transitive param origins of value!
                        if (owners.any { it.startsWith("param:") || it.startsWith("global:") }) {
                            for (o in expandTransitiveOrigins(atomOrigins(stmt.value, env))) {
                                if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                            }
                        }
                    }
                    is IrStmt.StoreCell -> {
                        val cells = atomOrigins(stmt.cell, env)
                        written.addAll(cells)
                        val valTrans = expandTransitiveOrigins(atomOrigins(stmt.value, env))
                        val localCellPrefix = "localcell:${fn.id}:l"
                        for (co in cells) {
                            if (co.startsWith(localCellPrefix)) {
                                val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                if (lid != null) env["l:$lid"] = env["l:$lid"].orEmpty() + valTrans
                            }
                        }
                        // C4: Writing into a param/global MutCell retains all transitive param origins of value!
                        if (cells.any { it.startsWith("param:") || it.startsWith("global:") }) {
                            for (o in valTrans) {
                                if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                            }
                        }
                    }
                    is IrStmt.RegisterCallback -> {
                        cbMult[stmt.slotId] = (cbMult[stmt.slotId] ?: 0) + 1
                        for (ca in stmt.capturedAtoms) {
                            if (isReferenceBearingType(ca.type, structById)) {
                                for (o in expandTransitiveOrigins(atomOrigins(ca, env))) {
                                    if (o.startsWith("param:")) retainedParams += o.removePrefix("param:").toInt()
                                }
                            }
                        }
                    }
                    is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> Unit
                    is IrStmt.Call -> {
                        val cSum = summaries[stmt.targetFunctionId]
                        if (cSum != null) {
                            if (cSum.hasFailureEdges) hasFailure = true
                            for (rp in cSum.retainedParamIndices) {
                                val arg = stmt.args.getOrNull(rp) ?: continue
                                for (o in expandTransitiveOrigins(atomOrigins(arg, env))) {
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
                                    for (o in expandTransitiveOrigins(atomOrigins(stmt.args[i], env))) {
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
            capturedCells = capturedCells,
            allocationSiteIds = allocSites.toList(),
            callbackMultiplicity = cbMult,
            acquiredResources = emptySet(),
            releasedResources = emptySet(),
            ownFrameBytes = 0L,
            peakScratchBytes = 0L,
            transitiveFrameBytes = 0L,
            outputMaxBytes = computeOutputMaxBytes(fn, budgets, structById),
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
        structById: Map<String, IrStructDef>,
        summaries: Map<String, FunctionStorageSummary>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        ownCallerSlotContract: CallerSlotCalleeContract?,
        callerSlotContracts: Map<String, CallerSlotCalleeContract>,
        paramMaxStrBytes: Map<Int, Long?>,
        returnMaxStrBytesByFn: Map<String, Long?>,
        originsBySiteId: MutableMap<String, AllocationOrigin>,
        siteLivePoints: MutableMap<String, Set<Int>>,
        siteLiveRange: MutableMap<String, Pair<Int, Int>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fn = cfg.fn
        if (cfg.reachableBlocks.isEmpty()) return

        // 1. Register AllocIntArray, AllocStruct, FormatString, and caller-materialized CALLER_SLOT origins
        val slotScopeMap = LinkedHashMap<Int, StorageScopeKind>()
        val slotSpanMap = LinkedHashMap<Int, SourceSpan>()
        val slotLenMap = LinkedHashMap<Int, Int>()
        val structSlotScopeMap = LinkedHashMap<Int, StorageScopeKind>()
        val structSlotSpanMap = LinkedHashMap<Int, SourceSpan>()
        val byteBufScopeMap = LinkedHashMap<Int, StorageScopeKind>()
        val byteBufSpanMap = LinkedHashMap<Int, SourceSpan>()
        val allocStmtLocations = mutableListOf<Triple<Int, Int, IrStmt.AllocIntArray>>()
        val structStmtLocations = mutableListOf<Triple<Int, Int, IrStmt.AllocStruct>>()
        val formatStmtLocations = mutableListOf<Triple<Int, Int, IrStmt.FormatString>>()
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
                        val isDelegatedCallerSlot = ownCallerSlotContract != null &&
                            !ownCallerSlotContract.isStruct &&
                            ownCallerSlotContract.returnedSlotId == stmt.slotId &&
                            !inLoop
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
                    is IrStmt.AllocStruct -> {
                        structStmtLocations += Triple(blk.id, stmtIdx, stmt)
                        structSlotSpanMap[stmt.slotId] = stmt.span
                        val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                        val isDelegatedCallerSlot = ownCallerSlotContract != null &&
                            ownCallerSlotContract.isStruct &&
                            ownCallerSlotContract.returnedSlotId == stmt.slotId &&
                            !inLoop
                        val scope = when {
                            isDelegatedCallerSlot -> StorageScopeKind.CALLER_SLOT
                            inLoop -> StorageScopeKind.ITERATION_SCRATCH
                            else -> StorageScopeKind.LOCAL_FRAME
                        }
                        structSlotScopeMap[stmt.slotId] = scope
                        try {
                            val abi = StorageAbi.layoutOf(
                                IrType.StructVal(stmt.structId),
                                budgets.pointerSizeBytes,
                                budgets.pointerAlignmentBytes,
                                structById,
                            )
                            val name = structById[stmt.structId]?.kotlinName ?: stmt.structId
                            originsBySiteId[siteId] = AllocationOrigin(
                                siteId = siteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = stmtIdx,
                                span = stmt.span,
                                scope = scope,
                                elementCount = 1L,
                                elementSizeBytes = abi.sizeBytes,
                                headerBytes = 0L,
                                transitivePayloadBytes = 0L,
                                alignmentBytes = abi.alignmentBytes,
                                totalBytes = abi.sizeBytes,
                                zeroInitializedOnReuse = scope == StorageScopeKind.ITERATION_SCRATCH,
                                inFunctionFrame = !isDelegatedCallerSlot,
                                description = "struct $name",
                            )
                        } catch (ex: StorageOverflowException) {
                            diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = siteId)
                        }
                    }
                    is IrStmt.FormatString -> {
                        formatStmtLocations += Triple(blk.id, stmtIdx, stmt)
                        byteBufSpanMap[stmt.slotId] = stmt.span
                        val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                        val scope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.LOCAL_FRAME
                        byteBufScopeMap[stmt.slotId] = scope
                        if (stmt.capacityBytes >= 0) {
                            originsBySiteId[siteId] = AllocationOrigin(
                                siteId = siteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = stmtIdx,
                                span = stmt.span,
                                scope = scope,
                                elementCount = stmt.capacityBytes.toLong(),
                                elementSizeBytes = 1L,
                                headerBytes = 0L,
                                transitivePayloadBytes = 0L,
                                alignmentBytes = 1L,
                                totalBytes = stmt.capacityBytes.toLong(),
                                zeroInitializedOnReuse = scope == StorageScopeKind.ITERATION_SCRATCH,
                                inFunctionFrame = true,
                                description = "StringBuffer(${stmt.capacityBytes}B)",
                            )
                        }
                    }
                    is IrStmt.Call -> {
                        val calleeSlot = callerSlotContracts[stmt.targetFunctionId]
                        if (calleeSlot != null) {
                            val callSiteId = "callslot:${fn.id}:b${blk.id}_s${stmtIdx}"
                            val planScope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.CALLER_SLOT
                            val originScope = if (inLoop) StorageScopeKind.ITERATION_SCRATCH else StorageScopeKind.LOCAL_FRAME
                            val crOrigin = IrOrigin.CallerResult(
                                ownerFnId = fn.id,
                                siteId = callSiteId,
                                scope = originScope,
                                span = stmt.span,
                                byteSize = calleeSlot.byteSize,
                                alignmentBytes = calleeSlot.alignmentBytes,
                            )
                            callSlotLocations += Triple(blk.id, stmtIdx, crOrigin)
                            originsBySiteId[callSiteId] = AllocationOrigin(
                                siteId = callSiteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = stmtIdx,
                                span = stmt.span,
                                scope = planScope,
                                elementCount = calleeSlot.elementLength.toLong(),
                                elementSizeBytes = calleeSlot.elementSizeBytes,
                                headerBytes = 0L,
                                transitivePayloadBytes = 0L,
                                alignmentBytes = calleeSlot.alignmentBytes,
                                totalBytes = calleeSlot.byteSize,
                                zeroInitializedOnReuse = planScope == StorageScopeKind.ITERATION_SCRATCH,
                                inFunctionFrame = true,
                                description = "caller-slot result from ${fnById[stmt.targetFunctionId]?.kotlinName ?: stmt.targetFunctionId} (${calleeSlot.description})",
                            )
                        }
                    }
                    else -> Unit
                }
            }
        }

        val callSlotByStmtKey = callSlotLocations.associate { (b, s, cr) -> (b to s) to cr }

        // 2. Forward conservative-union points-to + field/cell points-to analysis across reachable CFG blocks
        val entryId = cfg.reachableBlocks.first().id
        val ptsIn = LinkedHashMap<Int, Map<String, Set<IrOrigin>>>()
        val ptsOut = LinkedHashMap<Int, Map<String, Set<IrOrigin>>>()
        val bodyFieldPts = LinkedHashMap<Pair<String, Int>, MutableSet<IrOrigin>>()
        val callReturnStrBoundByTemp = HashMap<Int, Long?>()
        ptsIn[entryId] = fn.params.associate { "p:${it.index}" to setOf(IrOrigin.Param(fn.id, it.index)) }

        fun atomPts(atom: IrAtom, env: Map<String, Set<IrOrigin>>): Set<IrOrigin> = when (atom) {
            is IrAtom.ParamRef -> env["p:${atom.paramIndex}"].orEmpty()
            is IrAtom.LocalRef -> env["l:${atom.localId}"].orEmpty()
            is IrAtom.TempRef -> env["t:${atom.tempId}"].orEmpty()
            is IrAtom.GlobalRef -> setOf(IrOrigin.Global(atom.globalId))
            is IrAtom.ConstStr -> setOf(IrOrigin.ConstStrOrigin(atom.literalId, atom.byteLen))
            else -> emptySet()
        }

        fun expandBodyOrigins(seeds: Set<IrOrigin>): Set<IrOrigin> {
            if (seeds.isEmpty() || bodyFieldPts.isEmpty()) return seeds
            val visited = LinkedHashSet<IrOrigin>(seeds)
            val seenIds = HashSet<String>(seeds.map { it.originId })
            val q = ArrayDeque<IrOrigin>()
            seeds.forEach { q.addLast(it) }
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                for ((k, vals) in bodyFieldPts) {
                    if (k.first == cur.originId) {
                        for (v in vals) {
                            if (seenIds.add(v.originId)) {
                                visited += v
                                q.addLast(v)
                            }
                        }
                    }
                }
            }
            return visited
        }

        fun exprPts(expr: IrExpr, env: Map<String, Set<IrOrigin>>): Set<IrOrigin> = when (expr) {
            is IrExpr.Atom -> atomPts(expr.atom, env)
            is IrExpr.WrapNullable -> atomPts(expr.value, env)
            is IrExpr.UnwrapNullable -> atomPts(expr.operand, env)
            is IrExpr.SliceView -> atomPts(expr.array, env)
            is IrExpr.AddrOfLocal -> setOf(IrOrigin.LocalCell(fn.id, expr.localId))
            is IrExpr.ConstructStructVal -> {
                val out = LinkedHashSet<IrOrigin>()
                for (fv in expr.fieldValues) out.addAll(atomPts(fv, env))
                out
            }
            is IrExpr.FieldGet -> {
                val out = LinkedHashSet<IrOrigin>()
                val targetOrig = atomPts(expr.target, env)
                for (ow in targetOrig) {
                    bodyFieldPts[ow.originId to expr.fieldIndex]?.let { out.addAll(it) }
                    bodyFieldPts[ow.originId to -1]?.let { out.addAll(it) }
                    if (isReferenceBearingType(expr.type, structById) &&
                        (ow is IrOrigin.Param || ow is IrOrigin.Global || expr.target.type is IrType.StructVal)
                    ) {
                        out += ow
                    }
                }
                out
            }
            is IrExpr.LoadCell -> {
                val out = LinkedHashSet<IrOrigin>()
                for (co in atomPts(expr.cell, env)) {
                    if (co is IrOrigin.LocalCell && co.fnId == fn.id) {
                        out.addAll(env["l:${co.localId}"].orEmpty())
                    }
                    bodyFieldPts[co.originId to 0]?.let { out.addAll(it) }
                    if (isReferenceBearingType(expr.type, structById) &&
                        (co is IrOrigin.Param || co is IrOrigin.Global)
                    ) {
                        out += co
                    }
                }
                out
            }
            else -> emptySet()
        }

        fun joinPts(a: Map<String, Set<IrOrigin>>?, b: Map<String, Set<IrOrigin>>): Map<String, Set<IrOrigin>> {
            if (a == null) return b
            val res = LinkedHashMap<String, MutableSet<IrOrigin>>()
            for ((k, v) in a) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            return res.mapValues { it.value.toSet() }
        }

        var fieldPtsGrew = false
        fun stepPts(blk: IrBlock, start: Map<String, Set<IrOrigin>>): Map<String, Set<IrOrigin>> {
            val env = LinkedHashMap<String, Set<IrOrigin>>(start)
            for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                when (stmt) {
                    is IrStmt.AllocIntArray -> {
                        val sc = slotScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        env["t:${stmt.destTempId}"] = setOf(IrOrigin.ArraySlot(fn.id, stmt.slotId, sc))
                    }
                    is IrStmt.AllocStruct -> {
                        val sc = structSlotScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        val sOrig = IrOrigin.StructSlot(fn.id, stmt.slotId, stmt.structId, sc)
                        env["t:${stmt.destTempId}"] = setOf(sOrig)
                        stmt.fieldValues.forEachIndexed { fIdx, fv ->
                            val fvOrig = atomPts(fv, env)
                            if (fvOrig.isNotEmpty() && bodyFieldPts.getOrPut(sOrig.originId to fIdx) { LinkedHashSet() }.addAll(fvOrig)) {
                                fieldPtsGrew = true
                            }
                        }
                    }
                    is IrStmt.FormatString -> {
                        val sc = byteBufScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        env["t:${stmt.destTempId}"] = setOf(IrOrigin.ByteBufSlot(fn.id, stmt.slotId, stmt.capacityBytes, sc))
                    }
                    is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = exprPts(stmt.expr, env)
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomPts(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomPts(stmt.value, env)
                    is IrStmt.FieldSet -> {
                        val valOrig = atomPts(stmt.value, env)
                        if (valOrig.isNotEmpty()) {
                            for (ow in atomPts(stmt.target, env)) {
                                if (bodyFieldPts.getOrPut(ow.originId to stmt.fieldIndex) { LinkedHashSet() }.addAll(valOrig)) {
                                    fieldPtsGrew = true
                                }
                            }
                        }
                    }
                    is IrStmt.StoreCell -> {
                        val valOrig = atomPts(stmt.value, env)
                        if (valOrig.isNotEmpty()) {
                            for (co in atomPts(stmt.cell, env)) {
                                if (co is IrOrigin.LocalCell && co.fnId == fn.id) {
                                    env["l:${co.localId}"] = env["l:${co.localId}"].orEmpty() + valOrig
                                }
                                if (bodyFieldPts.getOrPut(co.originId to 0) { LinkedHashSet() }.addAll(valOrig)) {
                                    fieldPtsGrew = true
                                }
                            }
                        }
                    }
                    is IrStmt.Call -> if (stmt.destTempId != null) {
                        val out = LinkedHashSet<IrOrigin>()
                        val materialized = callSlotByStmtKey[blk.id to stmtIdx]
                        if (materialized != null) {
                            out += materialized
                            for (arg in stmt.args) {
                                val argOrig = atomPts(arg, env)
                                if (argOrig.isNotEmpty() &&
                                    bodyFieldPts.getOrPut(materialized.originId to -1) { LinkedHashSet() }.addAll(argOrig)
                                ) {
                                    fieldPtsGrew = true
                                }
                            }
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
                        if (isStrOrNullableStr(stmt.returnType)) {
                            callReturnStrBoundByTemp[stmt.destTempId] = returnMaxStrBytesByFn[stmt.targetFunctionId]
                        }
                        env["t:${stmt.destTempId}"] = out
                    }
                    is IrStmt.IntrinsicCall -> if (stmt.destTempId != null) env["t:${stmt.destTempId}"] = emptySet()
                    is IrStmt.StoreGlobal,
                    is IrStmt.ArraySet,
                    is IrStmt.RegisterCallback,
                    is IrStmt.DispatchCallback,
                    is IrStmt.ClearCallback,
                    -> Unit
                }
            }
            return env
        }

        var ptsChanged = true
        var ptsIter = 0
        while (ptsChanged && ptsIter < budgets.maxFixpointIterations) {
            ptsChanged = false
            fieldPtsGrew = false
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
            if (fieldPtsGrew) ptsChanged = true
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
                is IrExpr.WrapNullable -> atomReadKeys(e.value)
                is IrExpr.IsNull -> atomReadKeys(e.operand)
                is IrExpr.UnwrapNullable -> atomReadKeys(e.operand)
                is IrExpr.FieldGet -> atomReadKeys(e.target)
                is IrExpr.ConstructStructVal -> e.fieldValues.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
                is IrExpr.AddrOfLocal -> setOf("l:${e.localId}")
                is IrExpr.LoadCell -> atomReadKeys(e.cell)
                is IrExpr.StrUtf16Len -> atomReadKeys(e.str)
                is IrExpr.StrByteLen -> atomReadKeys(e.str)
                is IrExpr.StrEq -> atomReadKeys(e.left) + atomReadKeys(e.right)
                is IrExpr.SliceView -> atomReadKeys(e.array) + atomReadKeys(e.length)
            }
            is IrStmt.AssignTemp -> atomReadKeys(stmt.value)
            is IrStmt.StoreLocal -> atomReadKeys(stmt.value)
            is IrStmt.StoreGlobal -> atomReadKeys(stmt.value)
            is IrStmt.AllocIntArray -> emptySet()
            is IrStmt.ArraySet -> atomReadKeys(stmt.array) + atomReadKeys(stmt.index) + atomReadKeys(stmt.value)
            is IrStmt.AllocStruct -> stmt.fieldValues.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
            is IrStmt.FieldSet -> atomReadKeys(stmt.target) + atomReadKeys(stmt.value)
            is IrStmt.StoreCell -> atomReadKeys(stmt.cell) + atomReadKeys(stmt.value)
            is IrStmt.FormatString -> stmt.parts.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
            is IrStmt.RegisterCallback -> stmt.capturedAtoms.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
            is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> emptySet()
            is IrStmt.Call -> stmt.args.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
            is IrStmt.IntrinsicCall -> stmt.args.flatMapTo(LinkedHashSet()) { atomReadKeys(it) }
        }

        fun stmtDef(stmt: IrStmt): String? = when (stmt) {
            is IrStmt.EvalTemp -> "t:${stmt.tempId}"
            is IrStmt.AssignTemp -> "t:${stmt.tempId}"
            is IrStmt.StoreLocal -> "l:${stmt.localId}"
            is IrStmt.AllocIntArray -> "t:${stmt.destTempId}"
            is IrStmt.AllocStruct -> "t:${stmt.destTempId}"
            is IrStmt.FormatString -> "t:${stmt.destTempId}"
            is IrStmt.Call -> stmt.destTempId?.let { "t:$it" }
            is IrStmt.IntrinsicCall -> stmt.destTempId?.let { "t:$it" }
            is IrStmt.StoreGlobal,
            is IrStmt.ArraySet,
            is IrStmt.FieldSet,
            is IrStmt.StoreCell,
            is IrStmt.RegisterCallback,
            is IrStmt.DispatchCallback,
            is IrStmt.ClearCallback,
            -> null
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

        // 4. Per-statement live sets, loop back-edge checks, escape checks, string output caps & completion proofs!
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
                    is IrStmt.AllocStruct -> {
                        val sc = structSlotScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        env["t:${stmt.destTempId}"] = setOf(IrOrigin.StructSlot(fn.id, stmt.slotId, stmt.structId, sc))
                    }
                    is IrStmt.FormatString -> {
                        val sc = byteBufScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        env["t:${stmt.destTempId}"] = setOf(IrOrigin.ByteBufSlot(fn.id, stmt.slotId, stmt.capacityBytes, sc))
                    }
                    is IrStmt.EvalTemp -> env["t:${stmt.tempId}"] = exprPts(stmt.expr, env)
                    is IrStmt.AssignTemp -> env["t:${stmt.tempId}"] = atomPts(stmt.value, env)
                    is IrStmt.StoreLocal -> env["l:${stmt.localId}"] = atomPts(stmt.value, env)
                    is IrStmt.StoreCell -> {
                        val valOrig = atomPts(stmt.value, env)
                        if (valOrig.isNotEmpty()) {
                            for (co in atomPts(stmt.cell, env)) {
                                if (co is IrOrigin.LocalCell && co.fnId == fn.id) {
                                    env["l:${co.localId}"] = env["l:${co.localId}"].orEmpty() + valOrig
                                }
                            }
                        }
                    }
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

        fun isPlannedFrameSite(o: IrOrigin): Boolean =
            (o is IrOrigin.ArraySlot && o.fnId == fn.id) ||
                (o is IrOrigin.StructSlot && o.fnId == fn.id) ||
                (o is IrOrigin.ByteBufSlot && o.fnId == fn.id) ||
                (o is IrOrigin.CallerResult && o.ownerFnId == fn.id)

        fun isFrameOwnedOrigin(o: IrOrigin): Boolean =
            isPlannedFrameSite(o) || (o is IrOrigin.LocalCell && o.fnId == fn.id)

        fun originSpanOf(o: IrOrigin, fallback: SourceSpan): SourceSpan = when (o) {
            is IrOrigin.ArraySlot -> slotSpanMap[o.slotId] ?: fallback
            is IrOrigin.StructSlot -> structSlotSpanMap[o.slotId] ?: fallback
            is IrOrigin.ByteBufSlot -> byteBufSpanMap[o.slotId] ?: fallback
            is IrOrigin.CallerResult -> o.span
            else -> fallback
        }

        fun originDescOf(o: IrOrigin): String = when (o) {
            is IrOrigin.ArraySlot -> "IntArray(${slotLenMap[o.slotId] ?: 0})"
            is IrOrigin.StructSlot -> "struct ${structById[o.structId]?.kotlinName ?: o.structId}"
            is IrOrigin.ByteBufSlot -> "StringBuffer(${o.capacityBytes}B)"
            is IrOrigin.LocalCell -> "local captured cell #${o.localId}"
            is IrOrigin.CallerResult -> "caller-slot ${o.siteId} (${o.byteSize}B)"
            else -> o.originId
        }

        // Loop back-edge survival checks (using transitive field/cell reachability for C1!)
        for ((bid, idx, stmt) in allocStmtLocations) {
            val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
            val pt = cfg.pointOf.getValue(bid to idx)
            mutableSiteLivePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)

            val beforeLive = liveBeforeStmt[bid to idx].orEmpty()
            val beforePts = ptsBeforeStmt[bid to idx].orEmpty()
            val survivingVar = beforeLive.firstOrNull { varKey ->
                expandBodyOrigins(beforePts[varKey].orEmpty()).any { it is IrOrigin.ArraySlot && it.fnId == fn.id && it.slotId == stmt.slotId }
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

        for ((bid, idx, stmt) in structStmtLocations) {
            val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
            val pt = cfg.pointOf.getValue(bid to idx)
            mutableSiteLivePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
            val beforeLive = liveBeforeStmt[bid to idx].orEmpty()
            val beforePts = ptsBeforeStmt[bid to idx].orEmpty()
            val survivingVar = beforeLive.firstOrNull { varKey ->
                expandBodyOrigins(beforePts[varKey].orEmpty()).any { it is IrOrigin.StructSlot && it.fnId == fn.id && it.slotId == stmt.slotId }
            }
            if (survivingVar != null) {
                val name = structById[stmt.structId]?.kotlinName ?: stmt.structId
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = stmt.span,
                    summary = "Loop-allocated struct $name slot_${stmt.slotId} is still aliased by '$survivingVar' across loop back-edge",
                    originDetail = "$siteId at ${stmt.span.file}:${stmt.span.line}",
                    retentionDetail = "reference '$survivingVar' survives into the next iteration before prior struct storage is reclaimed",
                    callPath = callPath,
                    remediationHint = "Consume all references to the previous iteration's struct instance before the loop back-edge.",
                    siteId = siteId,
                )
            }
        }

        for ((bid, idx, stmt) in formatStmtLocations) {
            val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
            val pt = cfg.pointOf.getValue(bid to idx)
            mutableSiteLivePts.getOrPut(siteId) { LinkedHashSet() }.add(pt)
            val beforeLive = liveBeforeStmt[bid to idx].orEmpty()
            val beforePts = ptsBeforeStmt[bid to idx].orEmpty()
            val survivingVar = beforeLive.firstOrNull { varKey ->
                expandBodyOrigins(beforePts[varKey].orEmpty()).any { it is IrOrigin.ByteBufSlot && it.fnId == fn.id && it.slotId == stmt.slotId }
            }
            if (survivingVar != null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = stmt.span,
                    summary = "Loop-allocated formatted string buffer slot_${stmt.slotId} is still aliased by '$survivingVar' across loop back-edge",
                    originDetail = "$siteId (${stmt.capacityBytes}B) at ${stmt.span.file}:${stmt.span.line}",
                    retentionDetail = "reference '$survivingVar' survives into the next iteration before string buffer reuse",
                    callPath = callPath,
                    remediationHint = "Consume the formatted string before the loop back-edge.",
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
                expandBodyOrigins(beforePts[varKey].orEmpty()).any { it is IrOrigin.CallerResult && it.siteId == cr.siteId }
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

        fun worstCaseStrBytes(arg: IrAtom, ptsHere: Map<String, Set<IrOrigin>>): Long? {
            if (arg is IrAtom.ConstStr) return arg.byteLen.toLong()
            if (arg is IrAtom.ConstNull) return 0L
            val origins = expandBodyOrigins(atomPts(arg, ptsHere))
            var maxB: Long? = declaredStrBound(arg.type)
            if (arg is IrAtom.TempRef && arg.tempId in callReturnStrBoundByTemp) {
                val cb = callReturnStrBoundByTemp[arg.tempId]
                if (cb == null) return null
                maxB = if (maxB == null) cb else maxOf(maxB, cb)
            }
            var hasUnbounded = false
            for (o in origins) {
                when (o) {
                    is IrOrigin.ByteBufSlot -> {
                        val c = o.capacityBytes.toLong()
                        maxB = if (maxB == null) c else maxOf(maxB, c)
                    }
                    is IrOrigin.ConstStrOrigin -> {
                        val c = o.byteLen.toLong()
                        maxB = if (maxB == null) c else maxOf(maxB, c)
                    }
                    is IrOrigin.Param -> {
                        val pb = paramMaxStrBytes[o.paramIndex]
                        if (pb == null) {
                            hasUnbounded = true
                        } else {
                            maxB = if (maxB == null) pb else maxOf(maxB, pb)
                        }
                    }
                    else -> hasUnbounded = true
                }
            }
            return if (hasUnbounded) null else maxB
        }

        for (blk in cfg.reachableBlocks) {
            for (idx in blk.statements.indices) {
                val pt = cfg.pointOf.getValue(blk.id to idx)
                val ptsHere = ptsBeforeStmt[blk.id to idx].orEmpty()
                val liveVarsHere = liveBeforeStmt[blk.id to idx].orEmpty() + liveAfterStmt[blk.id to idx].orEmpty()
                for (vk in liveVarsHere) {
                    for (o in expandBodyOrigins(ptsHere[vk].orEmpty())) {
                        if (isPlannedFrameSite(o)) {
                            mutableSiteLivePts.getOrPut(o.originId) { LinkedHashSet() }.add(pt)
                        }
                    }
                }

                val stmt = blk.statements[idx]
                when (stmt) {
                    is IrStmt.StoreGlobal -> {
                        val g = globalById[stmt.globalId]
                        for (o in expandBodyOrigins(atomPts(stmt.value, ptsHere))) {
                            if (isFrameOwnedOrigin(o)) {
                                val sp = originSpanOf(o, stmt.span)
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                    span = stmt.span,
                                    summary = "${g?.kotlinName ?: stmt.globalId} = <local storage>",
                                    originDetail = "value comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                    retentionDetail = "${g?.kotlinName ?: stmt.globalId} survives beyond '${fn.kotlinName}' through static global '${stmt.globalId}'",
                                    callPath = callPath,
                                    remediationHint = "Use bounded static storage instead of storing a local/caller-slot reference into a global.",
                                    siteId = if (isPlannedFrameSite(o)) o.originId else null,
                                )
                            }
                        }
                    }
                    is IrStmt.FieldSet -> {
                        val ownerOrigins = atomPts(stmt.target, ptsHere)
                        val valueOrigins = expandBodyOrigins(atomPts(stmt.value, ptsHere))
                        for (owner in ownerOrigins) {
                            for (vo in valueOrigins) {
                                if (isFrameOwnedOrigin(vo) && isLongerLivedOrigin(owner, vo)) {
                                    val sp = originSpanOf(vo, stmt.span)
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = stmt.span,
                                        summary = "Field write stores shorter-lived ${originDescOf(vo)} (${vo.scope}) into longer-lived ${owner.originId} (${owner.scope})",
                                        originDetail = "value comes from ${originDescOf(vo)} at ${sp.file}:${sp.line}",
                                        retentionDetail = "target ${owner.originId} outlives ${vo.scope} storage",
                                        callPath = callPath,
                                        remediationHint = "Do not store a shorter-lived frame/loop reference into a longer-lived object field.",
                                        siteId = if (isPlannedFrameSite(vo)) vo.originId else null,
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.StoreCell -> {
                        // C4: Storing a shorter-lived frame/loop origin into an outer captured MutCell fails closed with KOTL-XMM-004!
                        val cellOrigins = atomPts(stmt.cell, ptsHere)
                        val valueOrigins = expandBodyOrigins(atomPts(stmt.value, ptsHere))
                        for (cellOrig in cellOrigins) {
                            for (vo in valueOrigins) {
                                if (isFrameOwnedOrigin(vo) && isLongerLivedOrigin(cellOrig, vo)) {
                                    val sp = originSpanOf(vo, stmt.span)
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = stmt.span,
                                        summary = "Captured cell write stores shorter-lived ${originDescOf(vo)} (${vo.scope}) into longer-lived cell ${cellOrig.originId} (${cellOrig.scope})",
                                        originDetail = "value comes from ${originDescOf(vo)} at ${sp.file}:${sp.line}",
                                        retentionDetail = "captured cell ${cellOrig.originId} outlives ${vo.scope} storage",
                                        callPath = callPath,
                                        remediationHint = "Do not assign a frame/loop-allocated reference or formatted string into an outer captured variable.",
                                        siteId = if (isPlannedFrameSite(vo)) vo.originId else null,
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.AllocStruct -> {
                        val ownerScope = structSlotScopeMap[stmt.slotId] ?: StorageScopeKind.LOCAL_FRAME
                        for (fv in stmt.fieldValues) {
                            for (vo in expandBodyOrigins(atomPts(fv, ptsHere))) {
                                if (isFrameOwnedOrigin(vo) && isLongerLivedScope(ownerScope, vo)) {
                                    val sp = originSpanOf(vo, stmt.span)
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = stmt.span,
                                        summary = "Struct construction embeds shorter-lived ${originDescOf(vo)} (${vo.scope}) into $ownerScope struct",
                                        originDetail = "field value comes from ${originDescOf(vo)} at ${sp.file}:${sp.line}",
                                        retentionDetail = "constructed struct ($ownerScope) outlives ${vo.scope} storage",
                                        callPath = callPath,
                                        remediationHint = "Avoid embedding frame/loop references inside a longer-lived or returned struct.",
                                        siteId = if (isPlannedFrameSite(vo)) vo.originId else null,
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.Call -> {
                        val cSum = summaries[stmt.targetFunctionId]
                        if (cSum != null) {
                            for (rp in cSum.retainedParamIndices) {
                                val arg = stmt.args.getOrNull(rp) ?: continue
                                for (o in expandBodyOrigins(atomPts(arg, ptsHere))) {
                                    if (isFrameOwnedOrigin(o)) {
                                        val sp = originSpanOf(o, stmt.span)
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                            span = stmt.span,
                                            summary = "${cSum.kotlinName}(arg#$rp)",
                                            originDetail = "arg#$rp comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                            retentionDetail = "retained beyond ${o.scope} scope by '${cSum.kotlinName}'",
                                            callPath = callPath + (fnById[stmt.targetFunctionId]?.kotlinName ?: stmt.targetFunctionId),
                                            remediationHint = "Consume the value before returning or move storage to a static/bounded owner.",
                                            siteId = if (isPlannedFrameSite(o)) o.originId else null,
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
                                    expandBodyOrigins(atomPts(a, ptsHere)).firstOrNull { isPlannedFrameSite(it) }?.originId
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
                                val arg = stmt.args[i]
                                val mode = contract.paramModes.getOrNull(i) ?: ParamAccessMode.READ
                                val retained = i in contract.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA
                                if (retained) {
                                    for (o in expandBodyOrigins(atomPts(arg, ptsHere))) {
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
                                                siteId = if (isPlannedFrameSite(o)) o.originId else null,
                                            )
                                        }
                                    }
                                }
                                // Phase 7: Bounded string output capacity verification (KOTL-XMM-014 — reject implicit truncation!)
                                if (isStrOrNullableStr(arg.type) && contract.outputMaxBytes != null) {
                                    val maxBytes = worstCaseStrBytes(arg, ptsHere)
                                    val siteId = expandBodyOrigins(atomPts(arg, ptsHere)).firstOrNull { isPlannedFrameSite(it) }?.originId
                                    if (maxBytes == null) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                                            span = stmt.span,
                                            summary = "Unbounded String passed to output-capped binding '${stmt.intrinsicId}' (cap ${contract.outputMaxBytes}B)",
                                            originDetail = "worst-case UTF-8 byte length of arg#$i could not be statically proven <= ${contract.outputMaxBytes} bytes",
                                            callPath = callPath + stmt.intrinsicId,
                                            remediationHint = "Use a statically bounded string literal or template within ${contract.outputMaxBytes} UTF-8 bytes; implicit truncation is rejected.",
                                            siteId = siteId,
                                        )
                                    } else if (maxBytes > contract.outputMaxBytes) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.STRING_OUTPUT_CAPACITY_EXCEEDED,
                                            span = stmt.span,
                                            summary = "String worst-case UTF-8 length (${maxBytes}B) exceeds '${stmt.intrinsicId}' output cap (${contract.outputMaxBytes}B) — implicit truncation rejected",
                                            originDetail = "arg#$i requires up to $maxBytes UTF-8 bytes, exceeding contract '${contract.bindingId}' outputMaxBytes=${contract.outputMaxBytes}",
                                            callPath = callPath + stmt.intrinsicId,
                                            remediationHint = "Shorten the formatted template/literal or increase outputMaxBytes on '${stmt.intrinsicId}'.",
                                            siteId = siteId,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }

            // Record live points at terminator too & check Return escapes (including transitive embedded origins for C1!)
            val termPt = cfg.pointOf.getValue(blk.id to blk.statements.size)
            val termPts = ptsBeforeStmt[blk.id to blk.statements.size].orEmpty()
            val termLiveVars = liveBeforeStmt[blk.id to blk.statements.size].orEmpty()
            for (vk in termLiveVars) {
                for (o in expandBodyOrigins(termPts[vk].orEmpty())) {
                    if (isPlannedFrameSite(o)) {
                        mutableSiteLivePts.getOrPut(o.originId) { LinkedHashSet() }.add(termPt)
                    }
                }
            }

            val term = blk.terminator
            if (term is IrTerminator.Return && term.value != null) {
                for (o in expandBodyOrigins(atomPts(term.value, termPts))) {
                    if (isFrameOwnedOrigin(o)) {
                        if (isPlannedFrameSite(o)) {
                            mutableSiteLivePts.getOrPut(o.originId) { LinkedHashSet() }.add(termPt)
                        }
                        val isAllowedArrayCallerSlot = o is IrOrigin.ArraySlot &&
                            ownCallerSlotContract != null &&
                            !ownCallerSlotContract.isStruct &&
                            ownCallerSlotContract.returnedSlotId == o.slotId &&
                            o.scope == StorageScopeKind.CALLER_SLOT
                        val isAllowedStructCallerSlot = o is IrOrigin.StructSlot &&
                            ownCallerSlotContract != null &&
                            ownCallerSlotContract.isStruct &&
                            ownCallerSlotContract.returnedSlotId == o.slotId &&
                            o.scope == StorageScopeKind.CALLER_SLOT
                        if (!isAllowedArrayCallerSlot && !isAllowedStructCallerSlot) {
                            val sp = originSpanOf(o, term.span)
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                span = term.span,
                                summary = "return ${originDescOf(o)} escapes '${fn.kotlinName}'",
                                originDetail = "returned value comes from ${originDescOf(o)} at ${sp.file}:${sp.line}",
                                retentionDetail = "local/caller-slot storage of '${fn.kotlinName}' is reclaimed on return (never silently copy a reference to hide an escape)",
                                callPath = callPath,
                                remediationHint = "Accept a caller-provided destination or construct via a verified caller result slot.",
                                siteId = if (isPlannedFrameSite(o)) o.originId else null,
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
