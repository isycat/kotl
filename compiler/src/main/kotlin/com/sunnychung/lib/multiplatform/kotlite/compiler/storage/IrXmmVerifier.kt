package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Stateless, deterministic, CFG-aware IR-level Extreme Memory Management (XMM) verifier.
 *
 * Independently invoked by both [StorageAnalyzer] and [StoragePlanValidator] (sharing zero mutable
 * state) to enforce:
 * - `KOTL-XMM-201`: allocations inside `EnterReclaimScope` cannot escape past `ExitReclaimScope`
 *   (via `StoreGlobal`, `Return`, `RegisterCallback`, `PINNED_DMA`/`RETAIN`, outer field/cell write,
 *   or post-exit use).
 * - `KOTL-XMM-202`: values tracked under `BeginBorrow` cannot escape past `EndBorrow` (via
 *   `StoreGlobal`, `Return`, `RegisterCallback`, `PINNED_DMA`/`RETAIN`, outer local/field/cell
 *   stores, retaining calls, or post-`EndBorrow` use).
 * - `KOTL-XMM-203`: values under an active `BeginBorrow` cannot be passed to `SurrenderValue`.
 * - `KOTL-XMM-204`: actively borrowed storage slots cannot be invalidated/reallocated while borrowed.
 * - `KOTL-XMM-206`: surrendered bindings cannot be used or re-surrendered until reassigned.
 * - `KOTL-XMM-207`: pre-surrender aliases pointing to surrendered storage cannot be used after surrender.
 * - `KOTL-XMM-101`: when `requireExplicitSurrender` is enabled, storing a non-scalar value into a
 *   global or passing it to a retaining/`PINNED_DMA` sink requires a preceding `SurrenderValue`.
 * - `KOTL-XMM-102`: when `requireExplicitReclaim` is enabled, loop-local allocations
 *   (`AllocIntArray`, `AllocStruct`, `FormatString`) require an enclosing `EnterReclaimScope`.
 * - `KOTL-XMM-103`: when `requireExplicitBorrow` is enabled, passing a non-scalar parameter or
 *   global to a non-retaining helper call requires an enclosing `BeginBorrow`.
 */
internal object IrXmmVerifier {

    private data class PendingSurrenderTransfer(
        val targetAtom: IrAtom,
        val token: String,
        val origins: Set<String>,
    )

    private data class BlockState(
        val pts: LinkedHashMap<String, LinkedHashSet<String>>,
        val mayActiveReclaim: LinkedHashSet<Int>,
        val mustActiveReclaim: LinkedHashSet<Int>,
        val exitedReclaim: LinkedHashSet<Int>,
        val mayActiveBorrows: LinkedHashMap<Int, LinkedHashSet<String>>,
        val mustActiveBorrows: LinkedHashMap<Int, LinkedHashSet<String>>,
        val endedBorrows: LinkedHashSet<Int>,
        val borrowOriginIds: LinkedHashMap<String, LinkedHashSet<Int>>,
        val mustInitializedLocals: LinkedHashSet<Int>,
        val borrowOuterLocals: LinkedHashMap<Int, LinkedHashSet<Int>>,
        val mustSurrendered: LinkedHashSet<String>,
        val surrenderedVars: LinkedHashSet<String>,
        val originSurrenderEpoch: LinkedHashMap<String, LinkedHashSet<String>>,
        val varEpoch: LinkedHashMap<String, LinkedHashSet<String>>,
        var pendingSurrenderTransfer: PendingSurrenderTransfer? = null,
    ) {
        fun deepCopy(): BlockState = BlockState(
            pts = pts.mapValuesTo(LinkedHashMap(pts.size * 2)) { LinkedHashSet(it.value) },
            mayActiveReclaim = LinkedHashSet(mayActiveReclaim),
            mustActiveReclaim = LinkedHashSet(mustActiveReclaim),
            exitedReclaim = LinkedHashSet(exitedReclaim),
            mayActiveBorrows = mayActiveBorrows.mapValuesTo(LinkedHashMap(mayActiveBorrows.size * 2)) { LinkedHashSet(it.value) },
            mustActiveBorrows = mustActiveBorrows.mapValuesTo(LinkedHashMap(mustActiveBorrows.size * 2)) { LinkedHashSet(it.value) },
            endedBorrows = LinkedHashSet(endedBorrows),
            borrowOriginIds = borrowOriginIds.mapValuesTo(LinkedHashMap(borrowOriginIds.size * 2)) { LinkedHashSet(it.value) },
            mustInitializedLocals = LinkedHashSet(mustInitializedLocals),
            borrowOuterLocals = borrowOuterLocals.mapValuesTo(LinkedHashMap(borrowOuterLocals.size * 2)) { LinkedHashSet(it.value) },
            mustSurrendered = LinkedHashSet(mustSurrendered),
            surrenderedVars = LinkedHashSet(surrenderedVars),
            originSurrenderEpoch = originSurrenderEpoch.mapValuesTo(LinkedHashMap(originSurrenderEpoch.size * 2)) { LinkedHashSet(it.value) },
            varEpoch = varEpoch.mapValuesTo(LinkedHashMap(varEpoch.size * 2)) { LinkedHashSet(it.value) },
            pendingSurrenderTransfer = null,
        )
    }

    private fun emptyState(): BlockState = BlockState(
        pts = LinkedHashMap(),
        mayActiveReclaim = LinkedHashSet(),
        mustActiveReclaim = LinkedHashSet(),
        exitedReclaim = LinkedHashSet(),
        mayActiveBorrows = LinkedHashMap(),
        mustActiveBorrows = LinkedHashMap(),
        endedBorrows = LinkedHashSet(),
        borrowOriginIds = LinkedHashMap(),
        mustInitializedLocals = LinkedHashSet(),
        borrowOuterLocals = LinkedHashMap(),
        mustSurrendered = LinkedHashSet(),
        surrenderedVars = LinkedHashSet(),
        originSurrenderEpoch = LinkedHashMap(),
        varEpoch = LinkedHashMap(),
        pendingSurrenderTransfer = null,
    )

    private fun isNonScalarType(type: IrType): Boolean = when (type) {
        IrType.I32, IrType.I64, IrType.U32, IrType.U64, IrType.BOOL, IrType.UNIT, IrType.VOID -> false
        is IrType.Nullable -> isNonScalarType(type.inner)
        is IrType.IntArray, is IrType.StructRef, is IrType.StructVal, is IrType.StrView, is IrType.MutCell -> true
    }

    private fun atomKey(atom: IrAtom): String? = when (atom) {
        is IrAtom.TempRef -> "t:${atom.tempId}"
        is IrAtom.LocalRef -> "l:${atom.localId}"
        is IrAtom.ParamRef -> "p:${atom.paramIndex}"
        is IrAtom.GlobalRef -> "g:${atom.globalId}"
        is IrAtom.ConstStr -> "conststr:${atom.literalId}"
        else -> null
    }

    private fun atomOrigins(atom: IrAtom, pts: Map<String, Set<String>>): Set<String> = when (atom) {
        is IrAtom.TempRef -> pts["t:${atom.tempId}"].orEmpty()
        is IrAtom.LocalRef -> pts["l:${atom.localId}"].orEmpty()
        is IrAtom.ParamRef -> setOf("param:${atom.paramIndex}")
        is IrAtom.GlobalRef -> setOf("global:${atom.globalId}")
        is IrAtom.ConstStr -> setOf("conststr:${atom.literalId}")
        else -> emptySet()
    }

    private fun exprOrigins(
        expr: IrExpr,
        pts: Map<String, Set<String>>,
        fnId: String,
        destTempId: Int,
    ): Set<String> = when (expr) {
        is IrExpr.Atom -> atomOrigins(expr.atom, pts)
        is IrExpr.WrapNullable -> atomOrigins(expr.value, pts)
        is IrExpr.UnwrapNullable -> atomOrigins(expr.operand, pts)
        is IrExpr.SliceView -> atomOrigins(expr.array, pts)
        is IrExpr.FieldGet -> if (isNonScalarType(expr.type)) atomOrigins(expr.target, pts) else emptySet()
        is IrExpr.LoadCell -> if (isNonScalarType(expr.type)) atomOrigins(expr.cell, pts) else emptySet()
        is IrExpr.AddrOfLocal -> setOf("localcell:$fnId:l${expr.localId}")
        is IrExpr.ConstructStructVal -> buildSet {
            add("val:$fnId:t_$destTempId")
            for (fv in expr.fieldValues) {
                if (isNonScalarType(fv.type)) addAll(atomOrigins(fv, pts))
            }
        }
        else -> emptySet()
    }

    private fun joinInto(target: BlockState, incoming: BlockState): Boolean {
        var changed = false
        for ((k, v) in incoming.pts) {
            if (v.isEmpty()) continue
            val dst = target.pts.getOrPut(k) { LinkedHashSet() }
            if (dst.addAll(v)) changed = true
        }
        if (target.mayActiveReclaim.addAll(incoming.mayActiveReclaim)) changed = true
        if (target.mustActiveReclaim.retainAll(incoming.mustActiveReclaim)) changed = true
        if (target.exitedReclaim.addAll(incoming.exitedReclaim)) changed = true
        for ((bid, keys) in incoming.mayActiveBorrows) {
            val dst = target.mayActiveBorrows.getOrPut(bid) { LinkedHashSet() }
            if (dst.addAll(keys)) changed = true
        }
        val mustBorrowIt = target.mustActiveBorrows.entries.iterator()
        while (mustBorrowIt.hasNext()) {
            val (bid, keys) = mustBorrowIt.next()
            val incKeys = incoming.mustActiveBorrows[bid]
            if (incKeys == null) {
                mustBorrowIt.remove()
                changed = true
            } else if (keys.retainAll(incKeys)) {
                changed = true
            }
        }
        if (target.endedBorrows.addAll(incoming.endedBorrows)) changed = true
        for ((k, bids) in incoming.borrowOriginIds) {
            if (bids.isEmpty()) continue
            val dst = target.borrowOriginIds.getOrPut(k) { LinkedHashSet() }
            if (dst.addAll(bids)) changed = true
        }
        if (target.mustInitializedLocals.retainAll(incoming.mustInitializedLocals)) changed = true
        val outerLocIt = target.borrowOuterLocals.entries.iterator()
        while (outerLocIt.hasNext()) {
            val (bid, lids) = outerLocIt.next()
            val incLids = incoming.borrowOuterLocals[bid]
            if (incLids == null) {
                outerLocIt.remove()
                changed = true
            } else if (lids.retainAll(incLids)) {
                changed = true
            }
        }
        if (target.mustSurrendered.retainAll(incoming.mustSurrendered)) changed = true
        if (target.surrenderedVars.addAll(incoming.surrenderedVars)) changed = true
        for ((orig, toks) in incoming.originSurrenderEpoch) {
            if (toks.isEmpty()) continue
            val dst = target.originSurrenderEpoch.getOrPut(orig) { LinkedHashSet() }
            if (dst.addAll(toks)) changed = true
        }
        for ((k, toks) in incoming.varEpoch) {
            if (toks.isEmpty()) continue
            val dst = target.varEpoch.getOrPut(k) { LinkedHashSet() }
            if (dst.addAll(toks)) changed = true
        }
        return changed
    }

    private fun isSyntheticRandomHelper(fn: IrFunction): Boolean =
        fn.moduleId == "kotlin.random" && fn.id.startsWith("kotl_xorwow_")

    fun verify(
        module: IrModule,
        reachableFns: Collection<String>,
        reachableBlocksByFn: Map<String, List<IrBlock>>,
        succsByFn: Map<String, Map<Int, List<Int>>>,
        loopBlocksByFn: Map<String, Set<Int>>,
        retainedParamsByFn: Map<String, Set<Int>>,
        returnAliasesByFn: Map<String, Set<String>>,
        contracts: Map<String, StorageBindingContract>,
        policy: MemoryExplicitnessPolicy,
        callPathByFn: Map<String, List<String>>,
        maxFixpointIterations: Int,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val fnById = module.functions.associateBy { it.id }
        val globalById = module.globals.associateBy { it.id }

        for (fid in reachableFns) {
            val fn = fnById[fid] ?: continue
            if (isSyntheticRandomHelper(fn)) continue
            val blocks = reachableBlocksByFn[fid].orEmpty()
            if (blocks.isEmpty()) continue
            val hasXmmMarkers = blocks.any { b ->
                b.statements.any {
                    it is IrStmt.EnterReclaimScope ||
                        it is IrStmt.ExitReclaimScope ||
                        it is IrStmt.BeginBorrow ||
                        it is IrStmt.EndBorrow ||
                        it is IrStmt.SurrenderValue
                }
            }
            if (!hasXmmMarkers && !policy.anyRequired) continue

            verifyFunction(
                fn = fn,
                fnById = fnById,
                globalById = globalById,
                blocks = blocks,
                succs = succsByFn[fid].orEmpty(),
                loopBlocks = loopBlocksByFn[fid].orEmpty(),
                retainedParamsByFn = retainedParamsByFn,
                returnAliasesByFn = returnAliasesByFn,
                contracts = contracts,
                policy = policy,
                callPath = callPathByFn[fid] ?: listOf(fn.kotlinName),
                maxFixpointIterations = maxFixpointIterations,
                diagnostics = diagnostics,
            )
        }
    }

    private fun verifyFunction(
        fn: IrFunction,
        fnById: Map<String, IrFunction>,
        globalById: Map<String, com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal>,
        blocks: List<IrBlock>,
        succs: Map<Int, List<Int>>,
        loopBlocks: Set<Int>,
        retainedParamsByFn: Map<String, Set<Int>>,
        returnAliasesByFn: Map<String, Set<String>>,
        contracts: Map<String, StorageBindingContract>,
        policy: MemoryExplicitnessPolicy,
        callPath: List<String>,
        maxFixpointIterations: Int,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val blockById = blocks.associateBy { it.id }
        val entryId = blocks.first().id

        // Maps allocation origin -> reclaim/borrow scopeIds active when allocated, and struct/cell origin -> embedded origins/borrows.
        val allocReclaimScopes = LinkedHashMap<String, LinkedHashSet<Int>>()
        val allocBorrowScopes = LinkedHashMap<String, LinkedHashSet<Int>>()
        val embeddedOrigins = LinkedHashMap<String, LinkedHashSet<String>>()
        val embeddedBorrowIds = LinkedHashMap<String, LinkedHashSet<Int>>()

        fun expandOrigins(raw: Set<String>): Set<String> {
            if (raw.isEmpty() || embeddedOrigins.isEmpty()) return raw
            val out = LinkedHashSet<String>(raw)
            val q = ArrayDeque<String>()
            q.addAll(raw)
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                val kids = embeddedOrigins[cur] ?: continue
                for (k in kids) {
                    if (out.add(k)) q.addLast(k)
                }
            }
            return out
        }

        fun storedBorrowOriginIds(atom: IrAtom, st: BlockState): Set<Int> {
            if (!isNonScalarType(atom.type) || atom is IrAtom.ConstNull) return emptySet()
            val out = LinkedHashSet<Int>()
            val k = atomKey(atom)
            if (k != null) {
                st.borrowOriginIds[k]?.let { out.addAll(it) }
            }
            val localCellPrefix = "localcell:${fn.id}:l"
            for (o in expandOrigins(atomOrigins(atom, st.pts))) {
                st.borrowOriginIds[o]?.let { out.addAll(it) }
                embeddedBorrowIds[o]?.let { out.addAll(it) }
                if (o.startsWith(localCellPrefix)) {
                    val lid = o.removePrefix(localCellPrefix).toIntOrNull()
                    if (lid != null) {
                        st.borrowOriginIds["l:$lid"]?.let { out.addAll(it) }
                    }
                }
            }
            return out
        }

        fun effectiveBorrowIds(atom: IrAtom, st: BlockState): Set<Int> {
            if (!isNonScalarType(atom.type) || atom is IrAtom.ConstNull) return emptySet()
            val out = LinkedHashSet<Int>(storedBorrowOriginIds(atom, st))
            val k = atomKey(atom)
            val origs = expandOrigins(atomOrigins(atom, st.pts))
            for ((bid, keys) in st.mayActiveBorrows) {
                if ((k != null && k in keys) || origs.any { it in keys }) {
                    out += bid
                }
            }
            return out
        }

        fun copyEpochFromAtom(atom: IrAtom, st: BlockState): LinkedHashSet<String> {
            val out = LinkedHashSet<String>()
            val k = atomKey(atom)
            if (k != null) {
                st.varEpoch[k]?.let { out.addAll(it) }
            }
            val localCellPrefix = "localcell:${fn.id}:l"
            for (o in atomOrigins(atom, st.pts)) {
                if (o.startsWith(localCellPrefix)) {
                    val lid = o.removePrefix(localCellPrefix).toIntOrNull()
                    if (lid != null) {
                        st.varEpoch["l:$lid"]?.let { out.addAll(it) }
                    }
                }
            }
            return out
        }

        fun isSurrendered(atom: IrAtom, st: BlockState): Boolean {
            val k = atomKey(atom)
            if (k != null && k in st.mustSurrendered) return true
            val origs = atomOrigins(atom, st.pts)
            return origs.isNotEmpty() && origs.all { it in st.mustSurrendered }
        }

        fun isCoveredByMustBorrow(atom: IrAtom, st: BlockState): Boolean {
            val k = atomKey(atom)
            val origs = atomOrigins(atom, st.pts)
            for ((_, keys) in st.mustActiveBorrows) {
                if (k != null && k in keys) return true
                if (origs.any { it in keys }) return true
            }
            return false
        }

        fun matchingActiveBorrow(atom: IrAtom, st: BlockState): Int? {
            val k = atomKey(atom)
            val origs = expandOrigins(atomOrigins(atom, st.pts))
            for ((bid, keys) in st.mayActiveBorrows) {
                if ((k != null && k in keys) || origs.any { it in keys }) return bid
            }
            return null
        }

        fun stepStmt(
            blk: IrBlock,
            stmtIdx: Int,
            stmt: IrStmt,
            st: BlockState,
            emitDiags: Boolean,
            emittedKeys: MutableSet<String>,
        ) {
            val blkId = blk.id
            val pendingTransfer = st.pendingSurrenderTransfer
            st.pendingSurrenderTransfer = null

            fun report(
                code: String,
                span: SourceSpan,
                summary: String,
                originDetail: String? = null,
                retentionDetail: String? = null,
                remediationHint: String? = null,
                siteId: String? = null,
            ) {
                if (!emitDiags) return
                val dedupKey = "$code|${span.file}:${span.line}:${span.col}|$summary"
                if (emittedKeys.add(dedupKey)) {
                    diagnostics += StorageDiagnostic(
                        code = code,
                        span = span,
                        summary = summary,
                        originDetail = originDetail,
                        retentionDetail = retentionDetail,
                        callPath = callPath,
                        remediationHint = remediationHint,
                        siteId = siteId,
                    )
                }
            }

            fun checkPostExitReclaimUse(atom: IrAtom, span: SourceSpan, context: String) {
                if (!emitDiags) return
                for (o in expandOrigins(atomOrigins(atom, st.pts))) {
                    val scopes = allocReclaimScopes[o] ?: continue
                    for (sc in scopes) {
                        if (sc in st.exitedReclaim && sc !in st.mustActiveReclaim) {
                            report(
                                code = StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE,
                                span = span,
                                summary = "Allocation '$o' escapes reclaim scope #$sc at $context",
                                originDetail = "'$o' was allocated inside reclaim scope #$sc",
                                retentionDetail = "reclaim scope #$sc has already exited before $context",
                                remediationHint = "Keep all uses of reclaim-scoped allocations inside the enclosing reclaim { } block.",
                                siteId = if (o.startsWith("alloc:") || o.startsWith("structalloc:") || o.startsWith("sbuf:")) o else null,
                            )
                        }
                    }
                }
            }

            fun checkPostEndBorrowUse(atom: IrAtom, span: SourceSpan, context: String) {
                if (!emitDiags || !isNonScalarType(atom.type) || atom is IrAtom.ConstNull) return
                for (bid in storedBorrowOriginIds(atom, st)) {
                    if (bid in st.endedBorrows && bid !in st.mustActiveBorrows) {
                        report(
                            code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                            span = span,
                            summary = "Borrowed value from borrow #$bid escapes past EndBorrow at $context",
                            originDetail = "value derives from scoped borrow #$bid",
                            retentionDetail = "borrow #$bid has already ended before $context",
                            remediationHint = "Keep all uses of borrowed references inside the enclosing borrow(...) { } block.",
                        )
                    }
                }
            }

            fun checkSurrenderUse(atom: IrAtom, span: SourceSpan, context: String) {
                if (!emitDiags || !isNonScalarType(atom.type) || atom is IrAtom.ConstNull || atom is IrAtom.ConstStr) return
                val k = atomKey(atom)
                if (k != null && k in st.surrenderedVars) {
                    report(
                        code = StorageDiagnosticCodes.USE_AFTER_SURRENDER,
                        span = span,
                        summary = "Surrendered value '$k' cannot be used after surrender at $context",
                        originDetail = "ownership of '$k' was previously surrendered",
                        retentionDetail = "use occurs at $context without intervening reassignment",
                        remediationHint = "Use the transferred result of surrender(...) or reassign the variable before reading it again.",
                    )
                    return
                }
                val heldEpochs = if (k != null) st.varEpoch[k].orEmpty() else emptySet()
                for (o in expandOrigins(atomOrigins(atom, st.pts))) {
                    if (o.startsWith("conststr:")) continue
                    val activeEpochs = st.originSurrenderEpoch[o]
                    if (!activeEpochs.isNullOrEmpty() && activeEpochs.any { it !in heldEpochs }) {
                        report(
                            code = StorageDiagnosticCodes.SURRENDER_WITH_LIVE_ALIAS,
                            span = span,
                            summary = "Live alias referencing surrendered storage '$o' cannot be used at $context",
                            originDetail = "storage '$o' was surrendered through another binding",
                            retentionDetail = "pre-surrender alias remains read at $context",
                            remediationHint = "Eliminate live aliases before calling surrender(...), or borrow instead of surrendering.",
                            siteId = if (o.startsWith("alloc:") || o.startsWith("structalloc:") || o.startsWith("sbuf:")) o else null,
                        )
                        return
                    }
                }
            }

            fun checkAtomRead(atom: IrAtom, span: SourceSpan, context: String) {
                checkPostExitReclaimUse(atom, span, context)
                checkPostEndBorrowUse(atom, span, context)
                checkSurrenderUse(atom, span, context)
            }

            fun checkReclaimEscapeSink(atom: IrAtom, span: SourceSpan, sinkDesc: String) {
                if (!emitDiags) return
                for (o in expandOrigins(atomOrigins(atom, st.pts))) {
                    val scopes = allocReclaimScopes[o] ?: continue
                    if (scopes.isNotEmpty()) {
                        val sc = scopes.first()
                        report(
                            code = StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE,
                            span = span,
                            summary = "Allocation '$o' from reclaim scope #$sc escapes into $sinkDesc",
                            originDetail = "'$o' was allocated inside reclaim scope #$sc",
                            retentionDetail = "$sinkDesc outlives reclaim scope #$sc",
                            remediationHint = "Do not store, return, retain, or pass reclaim-scoped storage to DMA/callbacks.",
                            siteId = if (o.startsWith("alloc:") || o.startsWith("structalloc:") || o.startsWith("sbuf:")) o else null,
                        )
                    }
                }
            }

            fun checkBorrowEscapeSink(atom: IrAtom, span: SourceSpan, sinkDesc: String) {
                if (!emitDiags || !isNonScalarType(atom.type) || atom is IrAtom.ConstNull) return
                val bids = effectiveBorrowIds(atom, st)
                if (bids.isEmpty()) return
                val bid = bids.first()
                report(
                    code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                    span = span,
                    summary = "Borrowed value from borrow #$bid escapes into $sinkDesc",
                    originDetail = "value is borrowed under borrow #$bid",
                    retentionDetail = "$sinkDesc outlives borrow #$bid",
                    remediationHint = "Do not return, store into a global/outer variable, or pass a borrowed reference to a retaining/DMA sink.",
                )
            }

            fun checkSurrenderRequired(atom: IrAtom, span: SourceSpan, sinkDesc: String) {
                if (!emitDiags || !policy.requireExplicitSurrender || fn.isSyntheticInitializer) return
                if (!isNonScalarType(atom.type) || atom is IrAtom.ConstNull) return
                if (!isSurrendered(atom, st)) {
                    report(
                        code = StorageDiagnosticCodes.EXPLICIT_SURRENDER_REQUIRED,
                        span = span,
                        summary = "Explicit surrender(...) required when transferring non-scalar value into $sinkDesc",
                        remediationHint = "Wrap the transferred value with surrender(...) or surrender(value) { ... }.",
                    )
                }
            }

            fun checkBorrowRequired(atom: IrAtom, span: SourceSpan, callDesc: String) {
                if (!emitDiags || !policy.requireExplicitBorrow || fn.isSyntheticInitializer) return
                if (!isNonScalarType(atom.type) || atom is IrAtom.ConstNull) return
                val origs = atomOrigins(atom, st.pts)
                val isParamOrGlobal = atom is IrAtom.ParamRef || atom is IrAtom.GlobalRef ||
                    origs.any { it.startsWith("param:") || it.startsWith("global:") }
                if (isParamOrGlobal && !isCoveredByMustBorrow(atom, st)) {
                    report(
                        code = StorageDiagnosticCodes.EXPLICIT_BORROW_REQUIRED,
                        span = span,
                        summary = "Explicit borrow(...) required when passing shared/parameter storage to $callDesc",
                        remediationHint = "Wrap the call in borrow(value) { ... }.",
                    )
                }
            }

            val inLoop = blkId in loopBlocks
            when (stmt) {
                is IrStmt.EnterReclaimScope -> {
                    st.mayActiveReclaim += stmt.scopeId
                    st.mustActiveReclaim += stmt.scopeId
                    st.exitedReclaim -= stmt.scopeId
                }
                is IrStmt.ExitReclaimScope -> {
                    st.mayActiveReclaim -= stmt.scopeId
                    st.mustActiveReclaim -= stmt.scopeId
                    st.exitedReclaim += stmt.scopeId
                }
                is IrStmt.BeginBorrow -> {
                    checkAtomRead(stmt.target, stmt.span, "borrow #${stmt.borrowId}")
                    val keys = LinkedHashSet<String>()
                    atomKey(stmt.target)?.let { keys += it }
                    keys.addAll(atomOrigins(stmt.target, st.pts))
                    st.mayActiveBorrows[stmt.borrowId] = LinkedHashSet(keys)
                    st.mustActiveBorrows[stmt.borrowId] = LinkedHashSet(keys)
                    st.endedBorrows -= stmt.borrowId
                    st.borrowOuterLocals[stmt.borrowId] = LinkedHashSet(st.mustInitializedLocals)
                }
                is IrStmt.EndBorrow -> {
                    st.mayActiveBorrows.remove(stmt.borrowId)
                    st.mustActiveBorrows.remove(stmt.borrowId)
                    st.borrowOuterLocals.remove(stmt.borrowId)
                    st.endedBorrows += stmt.borrowId
                }
                is IrStmt.SurrenderValue -> {
                    checkAtomRead(stmt.target, stmt.span, "surrender")
                    val activeBid = matchingActiveBorrow(stmt.target, st)
                    if (activeBid != null) {
                        val directBorrowed = atomKey(stmt.target)?.let { k -> st.mayActiveBorrows[activeBid]?.contains(k) == true } == true
                        val code = if (directBorrowed) {
                            StorageDiagnosticCodes.SURRENDER_OF_BORROWED
                        } else {
                            StorageDiagnosticCodes.INVALIDATION_OF_BORROWED
                        }
                        report(
                            code = code,
                            span = stmt.span,
                            summary = "Cannot surrender value while borrow #$activeBid is active",
                            originDetail = "borrow #$activeBid holds an active scoped reference to this storage",
                            remediationHint = "End the borrow(...) { } scope before surrendering ownership.",
                        )
                    } else {
                        val derivedBids = storedBorrowOriginIds(stmt.target, st)
                        if (derivedBids.isNotEmpty()) {
                            val bid = derivedBids.first()
                            report(
                                code = StorageDiagnosticCodes.SURRENDER_OF_BORROWED,
                                span = stmt.span,
                                summary = "Cannot surrender borrowed reference derived from borrow #$bid",
                                originDetail = "value derives from scoped borrow #$bid",
                                remediationHint = "Only owned storage (not borrowed aliases) may be surrendered.",
                            )
                        }
                    }
                    val targetKey = atomKey(stmt.target)
                    targetKey?.let { st.mustSurrendered += it }
                    st.mustSurrendered.addAll(atomOrigins(stmt.target, st.pts))
                    if (isNonScalarType(stmt.target.type) && stmt.target !is IrAtom.ConstNull && stmt.target !is IrAtom.ConstStr) {
                        val token = "surr:${blkId}:${stmtIdx}"
                        val targetOrigs = expandOrigins(atomOrigins(stmt.target, st.pts))
                        if (targetKey != null) {
                            st.surrenderedVars += targetKey
                        }
                        for (o in targetOrigs) {
                            if (!o.startsWith("conststr:")) {
                                st.originSurrenderEpoch[o] = linkedSetOf(token)
                            }
                        }
                        st.pendingSurrenderTransfer = PendingSurrenderTransfer(
                            targetAtom = stmt.target,
                            token = token,
                            origins = targetOrigs,
                        )
                    }
                }
                is IrStmt.AllocIntArray -> {
                    val siteId = "alloc:${fn.id}:slot_${stmt.slotId}"
                    for ((bid, keys) in st.mayActiveBorrows) {
                        if (siteId in keys) {
                            report(
                                code = StorageDiagnosticCodes.INVALIDATION_OF_BORROWED,
                                span = stmt.span,
                                summary = "Storage '$siteId' cannot be re-allocated while borrow #$bid is active",
                                remediationHint = "Close borrow #$bid before re-entering or reallocating this slot.",
                                siteId = siteId,
                            )
                        }
                    }
                    if (policy.requireExplicitReclaim && inLoop && st.mustActiveReclaim.isEmpty()) {
                        report(
                            code = StorageDiagnosticCodes.EXPLICIT_RECLAIM_REQUIRED,
                            span = stmt.span,
                            summary = "Explicit reclaim { } required for loop allocation IntArray(${stmt.length})",
                            originDetail = "$siteId at ${stmt.span.file}:${stmt.span.line}",
                            remediationHint = "Wrap loop-local IntArray allocations inside reclaim { ... }.",
                            siteId = siteId,
                        )
                    }
                    if (st.mayActiveReclaim.isNotEmpty()) {
                        allocReclaimScopes.getOrPut(siteId) { LinkedHashSet() }.addAll(st.mayActiveReclaim)
                    }
                    if (st.mayActiveBorrows.isNotEmpty()) {
                        allocBorrowScopes.getOrPut(siteId) { LinkedHashSet() }.addAll(st.mayActiveBorrows.keys)
                    }
                    st.pts["t:${stmt.destTempId}"] = linkedSetOf(siteId)
                    st.borrowOriginIds.remove("t:${stmt.destTempId}")
                    st.varEpoch.remove("t:${stmt.destTempId}")
                    st.surrenderedVars.remove("t:${stmt.destTempId}")
                    st.originSurrenderEpoch.remove(siteId)
                    st.mustSurrendered.remove("t:${stmt.destTempId}")
                    st.mustSurrendered.remove(siteId)
                }
                is IrStmt.AllocStruct -> {
                    val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                    for (fv in stmt.fieldValues) {
                        checkAtomRead(fv, stmt.span, "struct '${stmt.structId}' construction")
                        if (isNonScalarType(fv.type)) {
                            embeddedOrigins.getOrPut(siteId) { LinkedHashSet() }.addAll(atomOrigins(fv, st.pts))
                            val fvBids = effectiveBorrowIds(fv, st)
                            if (fvBids.isNotEmpty()) {
                                embeddedBorrowIds.getOrPut(siteId) { LinkedHashSet() }.addAll(fvBids)
                            }
                        }
                    }
                    for ((bid, keys) in st.mayActiveBorrows) {
                        if (siteId in keys) {
                            report(
                                code = StorageDiagnosticCodes.INVALIDATION_OF_BORROWED,
                                span = stmt.span,
                                summary = "Storage '$siteId' cannot be re-allocated while borrow #$bid is active",
                                remediationHint = "Close borrow #$bid before reallocating this struct slot.",
                                siteId = siteId,
                            )
                        }
                    }
                    if (policy.requireExplicitReclaim && inLoop && st.mustActiveReclaim.isEmpty()) {
                        report(
                            code = StorageDiagnosticCodes.EXPLICIT_RECLAIM_REQUIRED,
                            span = stmt.span,
                            summary = "Explicit reclaim { } required for loop struct allocation '${stmt.structId}'",
                            originDetail = "$siteId at ${stmt.span.file}:${stmt.span.line}",
                            remediationHint = "Wrap loop-local struct allocations inside reclaim { ... }.",
                            siteId = siteId,
                        )
                    }
                    if (st.mayActiveReclaim.isNotEmpty()) {
                        allocReclaimScopes.getOrPut(siteId) { LinkedHashSet() }.addAll(st.mayActiveReclaim)
                    }
                    if (st.mayActiveBorrows.isNotEmpty()) {
                        allocBorrowScopes.getOrPut(siteId) { LinkedHashSet() }.addAll(st.mayActiveBorrows.keys)
                    }
                    st.pts["t:${stmt.destTempId}"] = linkedSetOf(siteId)
                    st.borrowOriginIds.remove("t:${stmt.destTempId}")
                    st.varEpoch.remove("t:${stmt.destTempId}")
                    st.surrenderedVars.remove("t:${stmt.destTempId}")
                    st.originSurrenderEpoch.remove(siteId)
                    st.mustSurrendered.remove("t:${stmt.destTempId}")
                    st.mustSurrendered.remove(siteId)
                }
                is IrStmt.FormatString -> {
                    val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                    for (p in stmt.parts) {
                        checkAtomRead(p, stmt.span, "string formatting")
                    }
                    for ((bid, keys) in st.mayActiveBorrows) {
                        if (siteId in keys) {
                            report(
                                code = StorageDiagnosticCodes.INVALIDATION_OF_BORROWED,
                                span = stmt.span,
                                summary = "String buffer '$siteId' cannot be re-allocated while borrow #$bid is active",
                                remediationHint = "Close borrow #$bid before formatting into this buffer again.",
                                siteId = siteId,
                            )
                        }
                    }
                    if (policy.requireExplicitReclaim && inLoop && st.mustActiveReclaim.isEmpty()) {
                        report(
                            code = StorageDiagnosticCodes.EXPLICIT_RECLAIM_REQUIRED,
                            span = stmt.span,
                            summary = "Explicit reclaim { } required for loop string buffer allocation (${stmt.capacityBytes}B)",
                            originDetail = "$siteId at ${stmt.span.file}:${stmt.span.line}",
                            remediationHint = "Wrap loop-local formatted strings inside reclaim { ... }.",
                            siteId = siteId,
                        )
                    }
                    if (st.mayActiveReclaim.isNotEmpty()) {
                        allocReclaimScopes.getOrPut(siteId) { LinkedHashSet() }.addAll(st.mayActiveReclaim)
                    }
                    if (st.mayActiveBorrows.isNotEmpty()) {
                        allocBorrowScopes.getOrPut(siteId) { LinkedHashSet() }.addAll(st.mayActiveBorrows.keys)
                    }
                    st.pts["t:${stmt.destTempId}"] = linkedSetOf(siteId)
                    st.borrowOriginIds.remove("t:${stmt.destTempId}")
                    st.varEpoch.remove("t:${stmt.destTempId}")
                    st.surrenderedVars.remove("t:${stmt.destTempId}")
                    st.originSurrenderEpoch.remove(siteId)
                    st.mustSurrendered.remove("t:${stmt.destTempId}")
                    st.mustSurrendered.remove(siteId)
                }
                is IrStmt.EvalTemp -> {
                    when (val e = stmt.expr) {
                        is IrExpr.Atom -> checkAtomRead(e.atom, stmt.span, "value read")
                        is IrExpr.Unary -> checkAtomRead(e.operand, stmt.span, "unary op")
                        is IrExpr.Binary -> {
                            checkAtomRead(e.left, stmt.span, "binary op")
                            checkAtomRead(e.right, stmt.span, "binary op")
                        }
                        is IrExpr.Cast -> checkAtomRead(e.operand, stmt.span, "cast")
                        is IrExpr.ArrayLen -> checkAtomRead(e.array, stmt.span, "array length")
                        is IrExpr.ArrayGet -> {
                            checkAtomRead(e.array, stmt.span, "array read")
                            checkAtomRead(e.index, stmt.span, "array index")
                        }
                        is IrExpr.WrapNullable -> checkAtomRead(e.value, stmt.span, "nullable wrap")
                        is IrExpr.IsNull -> checkAtomRead(e.operand, stmt.span, "null check")
                        is IrExpr.UnwrapNullable -> checkAtomRead(e.operand, stmt.span, "nullable unwrap")
                        is IrExpr.FieldGet -> checkAtomRead(e.target, stmt.span, "field read")
                        is IrExpr.ConstructStructVal -> e.fieldValues.forEach { checkAtomRead(it, stmt.span, "struct value") }
                        is IrExpr.AddrOfLocal -> Unit
                        is IrExpr.LoadCell -> checkAtomRead(e.cell, stmt.span, "cell read")
                        is IrExpr.StrUtf16Len -> checkAtomRead(e.str, stmt.span, "string length")
                        is IrExpr.StrByteLen -> checkAtomRead(e.str, stmt.span, "string byte length")
                        is IrExpr.StrEq -> {
                            checkAtomRead(e.left, stmt.span, "string equality")
                            checkAtomRead(e.right, stmt.span, "string equality")
                        }
                        is IrExpr.SliceView -> {
                            checkAtomRead(e.array, stmt.span, "slice view")
                            checkAtomRead(e.length, stmt.span, "slice length")
                        }
                    }
                    val origs = exprOrigins(stmt.expr, st.pts, fn.id, stmt.tempId)
                    if (origs.isEmpty()) st.pts.remove("t:${stmt.tempId}")
                    else st.pts["t:${stmt.tempId}"] = LinkedHashSet(origs)
                    val expr = stmt.expr
                    val outBids = LinkedHashSet<Int>()
                    val outEpochs = LinkedHashSet<String>()
                    if (isNonScalarType(stmt.type)) {
                        when (expr) {
                            is IrExpr.Atom -> {
                                outBids.addAll(effectiveBorrowIds(expr.atom, st))
                                outEpochs.addAll(copyEpochFromAtom(expr.atom, st))
                            }
                            is IrExpr.WrapNullable -> {
                                outBids.addAll(effectiveBorrowIds(expr.value, st))
                                outEpochs.addAll(copyEpochFromAtom(expr.value, st))
                            }
                            is IrExpr.UnwrapNullable -> {
                                outBids.addAll(effectiveBorrowIds(expr.operand, st))
                                outEpochs.addAll(copyEpochFromAtom(expr.operand, st))
                            }
                            is IrExpr.SliceView -> {
                                outBids.addAll(effectiveBorrowIds(expr.array, st))
                                outEpochs.addAll(copyEpochFromAtom(expr.array, st))
                            }
                            is IrExpr.FieldGet -> {
                                outBids.addAll(effectiveBorrowIds(expr.target, st))
                                outEpochs.addAll(copyEpochFromAtom(expr.target, st))
                            }
                            is IrExpr.LoadCell -> {
                                outBids.addAll(effectiveBorrowIds(expr.cell, st))
                                outEpochs.addAll(copyEpochFromAtom(expr.cell, st))
                            }
                            is IrExpr.ConstructStructVal -> {
                                for (fv in expr.fieldValues) {
                                    if (isNonScalarType(fv.type)) {
                                        outBids.addAll(effectiveBorrowIds(fv, st))
                                        outEpochs.addAll(copyEpochFromAtom(fv, st))
                                    }
                                }
                                st.originSurrenderEpoch.remove("val:${fn.id}:t_${stmt.tempId}")
                            }
                            else -> Unit
                        }
                    }
                    if (outBids.isEmpty()) st.borrowOriginIds.remove("t:${stmt.tempId}")
                    else st.borrowOriginIds["t:${stmt.tempId}"] = outBids
                    if (outEpochs.isEmpty()) st.varEpoch.remove("t:${stmt.tempId}")
                    else st.varEpoch["t:${stmt.tempId}"] = outEpochs
                    st.surrenderedVars.remove("t:${stmt.tempId}")
                    if (expr is IrExpr.Atom && isSurrendered(expr.atom, st)) {
                        st.mustSurrendered += "t:${stmt.tempId}"
                    } else {
                        st.mustSurrendered.remove("t:${stmt.tempId}")
                    }
                }
                is IrStmt.AssignTemp -> {
                    val isSurrenderTransfer = pendingTransfer != null && stmt.value == pendingTransfer.targetAtom
                    if (isSurrenderTransfer) {
                        checkPostExitReclaimUse(stmt.value, stmt.span, "surrender transfer")
                        checkPostEndBorrowUse(stmt.value, stmt.span, "surrender transfer")
                    } else {
                        checkAtomRead(stmt.value, stmt.span, "temp assignment")
                    }
                    val origs = atomOrigins(stmt.value, st.pts)
                    if (origs.isEmpty()) st.pts.remove("t:${stmt.tempId}")
                    else st.pts["t:${stmt.tempId}"] = LinkedHashSet(origs)
                    val valBids = if (isNonScalarType(stmt.type)) effectiveBorrowIds(stmt.value, st) else emptySet()
                    if (valBids.isEmpty()) st.borrowOriginIds.remove("t:${stmt.tempId}")
                    else st.borrowOriginIds["t:${stmt.tempId}"] = LinkedHashSet(valBids)
                    st.surrenderedVars.remove("t:${stmt.tempId}")
                    if (isSurrenderTransfer) {
                        st.varEpoch["t:${stmt.tempId}"] = linkedSetOf(pendingTransfer!!.token)
                        st.mustSurrendered += "t:${stmt.tempId}"
                    } else {
                        val valEpochs = copyEpochFromAtom(stmt.value, st)
                        if (valEpochs.isEmpty()) st.varEpoch.remove("t:${stmt.tempId}")
                        else st.varEpoch["t:${stmt.tempId}"] = valEpochs
                        if (isSurrendered(stmt.value, st)) {
                            st.mustSurrendered += "t:${stmt.tempId}"
                        } else {
                            st.mustSurrendered.remove("t:${stmt.tempId}")
                        }
                    }
                }
                is IrStmt.StoreLocal -> {
                    checkAtomRead(stmt.value, stmt.span, "local store")
                    st.mustInitializedLocals += stmt.localId
                    val origs = atomOrigins(stmt.value, st.pts)
                    if (origs.isEmpty()) st.pts.remove("l:${stmt.localId}")
                    else st.pts["l:${stmt.localId}"] = LinkedHashSet(origs)
                    st.surrenderedVars.remove("l:${stmt.localId}")
                    val valEpochs = copyEpochFromAtom(stmt.value, st)
                    if (valEpochs.isEmpty()) st.varEpoch.remove("l:${stmt.localId}")
                    else st.varEpoch["l:${stmt.localId}"] = valEpochs
                    if (isNonScalarType(stmt.value.type) && stmt.value !is IrAtom.ConstNull) {
                        val valBids = effectiveBorrowIds(stmt.value, st)
                        if (valBids.isEmpty()) {
                            st.borrowOriginIds.remove("l:${stmt.localId}")
                        } else {
                            st.borrowOriginIds["l:${stmt.localId}"] = LinkedHashSet(valBids)
                            for (bid in valBids) {
                                if (stmt.localId in st.borrowOuterLocals[bid].orEmpty()) {
                                    report(
                                        code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                                        span = stmt.span,
                                        summary = "Borrowed value from borrow #$bid escapes into outer local variable",
                                        originDetail = "value is borrowed under borrow #$bid",
                                        retentionDetail = "target local variable outlives borrow #$bid",
                                        remediationHint = "Do not assign a borrowed reference into a variable declared outside borrow(...) { }.",
                                    )
                                }
                            }
                        }
                    } else {
                        st.borrowOriginIds.remove("l:${stmt.localId}")
                    }
                    if (isSurrendered(stmt.value, st)) {
                        st.mustSurrendered += "l:${stmt.localId}"
                    } else {
                        st.mustSurrendered.remove("l:${stmt.localId}")
                    }
                }
                is IrStmt.StoreGlobal -> {
                    val gName = globalById[stmt.globalId]?.kotlinName ?: stmt.globalId
                    val sinkDesc = "global '$gName'"
                    checkAtomRead(stmt.value, stmt.span, sinkDesc)
                    checkReclaimEscapeSink(stmt.value, stmt.span, sinkDesc)
                    checkBorrowEscapeSink(stmt.value, stmt.span, sinkDesc)
                    checkSurrenderRequired(stmt.value, stmt.span, sinkDesc)
                    st.surrenderedVars.remove("g:${stmt.globalId}")
                    st.originSurrenderEpoch.remove("global:${stmt.globalId}")
                }
                is IrStmt.ArraySet -> {
                    checkAtomRead(stmt.array, stmt.span, "array write")
                    checkAtomRead(stmt.index, stmt.span, "array index")
                    checkAtomRead(stmt.value, stmt.span, "array element write")
                }
                is IrStmt.FieldSet -> {
                    checkAtomRead(stmt.target, stmt.span, "field write target")
                    checkAtomRead(stmt.value, stmt.span, "field write value")
                    val ownerOrigs = atomOrigins(stmt.target, st.pts)
                    val valOrigs = expandOrigins(atomOrigins(stmt.value, st.pts))
                    if (isNonScalarType(stmt.value.type)) {
                        for (ow in ownerOrigs) {
                            embeddedOrigins.getOrPut(ow) { LinkedHashSet() }.addAll(valOrigs)
                        }
                        for (vo in valOrigs) {
                            val voScopes = allocReclaimScopes[vo] ?: continue
                            for (sc in voScopes) {
                                if (ownerOrigs.any { ow -> sc !in allocReclaimScopes[ow].orEmpty() }) {
                                    report(
                                        code = StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE,
                                        span = stmt.span,
                                        summary = "Reclaim-scoped allocation '$vo' escapes into outer struct field",
                                        originDetail = "'$vo' was allocated inside reclaim scope #$sc",
                                        retentionDetail = "target struct outlives reclaim scope #$sc",
                                        remediationHint = "Do not store a reclaim-scoped reference into an outer-scope object field.",
                                        siteId = if (vo.startsWith("alloc:") || vo.startsWith("structalloc:") || vo.startsWith("sbuf:")) vo else null,
                                    )
                                }
                            }
                        }
                        if (stmt.value !is IrAtom.ConstNull) {
                            val valBids = effectiveBorrowIds(stmt.value, st)
                            if (valBids.isNotEmpty()) {
                                for (ow in ownerOrigs) {
                                    embeddedBorrowIds.getOrPut(ow) { LinkedHashSet() }.addAll(valBids)
                                }
                                for (bid in valBids) {
                                    if (ownerOrigs.isEmpty() || ownerOrigs.any { ow -> bid !in allocBorrowScopes[ow].orEmpty() }) {
                                        report(
                                            code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                                            span = stmt.span,
                                            summary = "Borrowed value from borrow #$bid escapes into outer struct field",
                                            originDetail = "value is borrowed under borrow #$bid",
                                            retentionDetail = "target struct outlives borrow #$bid",
                                            remediationHint = "Do not store a borrowed reference into a struct field that outlives borrow(...) { }.",
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                is IrStmt.StoreCell -> {
                    checkAtomRead(stmt.cell, stmt.span, "captured cell write")
                    checkAtomRead(stmt.value, stmt.span, "captured cell value")
                    val cellOrigs = atomOrigins(stmt.cell, st.pts)
                    val valOrigs = expandOrigins(atomOrigins(stmt.value, st.pts))
                    val valBids = if (isNonScalarType(stmt.value.type) && stmt.value !is IrAtom.ConstNull) {
                        effectiveBorrowIds(stmt.value, st)
                    } else {
                        emptySet()
                    }
                    val valEpochs = copyEpochFromAtom(stmt.value, st)
                    val localCellPrefix = "localcell:${fn.id}:l"
                    for (co in cellOrigs) {
                        if (valBids.isNotEmpty()) {
                            embeddedBorrowIds.getOrPut(co) { LinkedHashSet() }.addAll(valBids)
                        }
                        if (co.startsWith(localCellPrefix)) {
                            val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                            if (lid != null) {
                                if (valOrigs.isNotEmpty()) {
                                    st.pts.getOrPut("l:$lid") { LinkedHashSet() }.addAll(valOrigs)
                                }
                                st.surrenderedVars.remove("l:$lid")
                                if (valBids.isNotEmpty()) {
                                    st.borrowOriginIds.getOrPut("l:$lid") { LinkedHashSet() }.addAll(valBids)
                                }
                                if (valEpochs.isNotEmpty()) {
                                    st.varEpoch.getOrPut("l:$lid") { LinkedHashSet() }.addAll(valEpochs)
                                }
                            }
                        }
                    }
                    if (isNonScalarType(stmt.value.type)) {
                        for (vo in valOrigs) {
                            val voScopes = allocReclaimScopes[vo] ?: continue
                            for (sc in voScopes) {
                                if (cellOrigs.any { co -> sc !in allocReclaimScopes[co].orEmpty() }) {
                                    report(
                                        code = StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE,
                                        span = stmt.span,
                                        summary = "Reclaim-scoped allocation '$vo' escapes into outer captured cell",
                                        originDetail = "'$vo' was allocated inside reclaim scope #$sc",
                                        retentionDetail = "captured cell outlives reclaim scope #$sc",
                                        remediationHint = "Do not assign a reclaim-scoped reference into an outer captured variable.",
                                        siteId = if (vo.startsWith("alloc:") || vo.startsWith("structalloc:") || vo.startsWith("sbuf:")) vo else null,
                                    )
                                }
                            }
                        }
                        for (bid in valBids) {
                            val escapesCell = cellOrigs.isEmpty() || cellOrigs.any { co ->
                                if (co.startsWith(localCellPrefix)) {
                                    val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                                    lid == null || lid in st.borrowOuterLocals[bid].orEmpty() || bid !in allocBorrowScopes[co].orEmpty()
                                } else {
                                    bid !in allocBorrowScopes[co].orEmpty()
                                }
                            }
                            if (escapesCell) {
                                report(
                                    code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                                    span = stmt.span,
                                    summary = "Borrowed value from borrow #$bid escapes into outer captured cell",
                                    originDetail = "value is borrowed under borrow #$bid",
                                    retentionDetail = "captured cell outlives borrow #$bid",
                                    remediationHint = "Do not assign a borrowed reference into an outer captured variable.",
                                )
                            }
                        }
                    }
                }
                is IrStmt.RegisterCallback -> {
                    val sinkDesc = "callback slot '${stmt.slotId}'"
                    for (ca in stmt.capturedAtoms) {
                        checkAtomRead(ca, stmt.span, sinkDesc)
                        checkReclaimEscapeSink(ca, stmt.span, sinkDesc)
                        checkBorrowEscapeSink(ca, stmt.span, sinkDesc)
                        checkSurrenderRequired(ca, stmt.span, sinkDesc)
                    }
                }
                is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> Unit
                is IrStmt.Call -> {
                    val calleeFn = fnById[stmt.targetFunctionId]
                    val calleeName = calleeFn?.kotlinName ?: stmt.targetFunctionId
                    val isSyntheticRandomCall = calleeFn != null && isSyntheticRandomHelper(calleeFn)
                    val retained = retainedParamsByFn[stmt.targetFunctionId].orEmpty()
                    for (i in stmt.args.indices) {
                        val arg = stmt.args[i]
                        checkAtomRead(arg, stmt.span, "call '$calleeName'")
                        if (i in retained) {
                            val sinkDesc = "retaining parameter #$i of '$calleeName'"
                            checkReclaimEscapeSink(arg, stmt.span, sinkDesc)
                            checkBorrowEscapeSink(arg, stmt.span, sinkDesc)
                            checkSurrenderRequired(arg, stmt.span, sinkDesc)
                        } else if (!isSyntheticRandomCall) {
                            checkBorrowRequired(arg, stmt.span, "helper call '$calleeName'")
                        }
                    }
                    val dest = stmt.destTempId
                    if (dest != null) {
                        val out = LinkedHashSet<String>()
                        val retBids = LinkedHashSet<Int>()
                        val retEpochs = LinkedHashSet<String>()
                        for (ra in returnAliasesByFn[stmt.targetFunctionId].orEmpty()) {
                            if (ra.startsWith("param:")) {
                                val pIdx = ra.removePrefix("param:").toIntOrNull()
                                if (pIdx != null) {
                                    stmt.args.getOrNull(pIdx)?.let { arg ->
                                        out.addAll(atomOrigins(arg, st.pts))
                                        retBids.addAll(effectiveBorrowIds(arg, st))
                                        retEpochs.addAll(copyEpochFromAtom(arg, st))
                                    }
                                }
                            } else if (ra.startsWith("global:")) {
                                out += ra
                            }
                        }
                        if (out.isEmpty() && isNonScalarType(stmt.returnType)) {
                            val callOrigin = "callres:${fn.id}:b${blkId}_s$stmtIdx"
                            out += callOrigin
                            // C10: Attach active reclaim scopes to fresh CALLER_SLOT / non-scalar returns,
                            // except when this call is the direct independent final return expression immediately
                            // exiting a single reclaim scope (e.g. `val cfg = reclaim { val j = parse(); buildConfig(j) }`).
                            val immediatelyExitsScopeId: Int? = when (val next = blk.statements.getOrNull(stmtIdx + 1)) {
                                is IrStmt.ExitReclaimScope -> next.scopeId
                                is IrStmt.AssignTemp -> if (next.value is IrAtom.TempRef && next.value.tempId == dest) {
                                    (blk.statements.getOrNull(stmtIdx + 2) as? IrStmt.ExitReclaimScope)?.scopeId
                                } else {
                                    null
                                }
                                else -> null
                            }
                            val attachedReclaim = if (immediatelyExitsScopeId != null) {
                                st.mayActiveReclaim.filter { it != immediatelyExitsScopeId }
                            } else {
                                st.mayActiveReclaim
                            }
                            if (attachedReclaim.isNotEmpty()) {
                                allocReclaimScopes.getOrPut(callOrigin) { LinkedHashSet() }.addAll(attachedReclaim)
                            }
                            if (st.mayActiveBorrows.isNotEmpty()) {
                                allocBorrowScopes.getOrPut(callOrigin) { LinkedHashSet() }.addAll(st.mayActiveBorrows.keys)
                            }
                            st.originSurrenderEpoch.remove(callOrigin)
                        }
                        if (out.isEmpty()) st.pts.remove("t:$dest")
                        else st.pts["t:$dest"] = out
                        if (retBids.isEmpty()) st.borrowOriginIds.remove("t:$dest")
                        else st.borrowOriginIds["t:$dest"] = retBids
                        if (retEpochs.isEmpty()) st.varEpoch.remove("t:$dest")
                        else st.varEpoch["t:$dest"] = retEpochs
                        st.surrenderedVars.remove("t:$dest")
                        st.mustSurrendered.remove("t:$dest")
                    }
                }
                is IrStmt.IntrinsicCall -> {
                    val contract = contracts[stmt.intrinsicId]
                    for (i in stmt.args.indices) {
                        val arg = stmt.args[i]
                        checkAtomRead(arg, stmt.span, "intrinsic '${stmt.intrinsicId}'")
                        val mode = contract?.paramModes?.getOrNull(i) ?: ParamAccessMode.READ
                        val isRetaining = (contract != null && i in contract.retainedParamIndices) ||
                            mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA
                        if (isRetaining) {
                            val sinkDesc = "${mode.name} intrinsic '${stmt.intrinsicId}'"
                            checkReclaimEscapeSink(arg, stmt.span, sinkDesc)
                            checkBorrowEscapeSink(arg, stmt.span, sinkDesc)
                            checkSurrenderRequired(arg, stmt.span, sinkDesc)
                        } else {
                            checkBorrowRequired(arg, stmt.span, "intrinsic '${stmt.intrinsicId}'")
                        }
                    }
                    val dest = stmt.destTempId
                    if (dest != null) {
                        if (isNonScalarType(stmt.returnType)) {
                            val intrOrigin = "intrres:${fn.id}:b${blkId}_s$stmtIdx"
                            st.pts["t:$dest"] = linkedSetOf(intrOrigin)
                            if (st.mayActiveReclaim.isNotEmpty()) {
                                allocReclaimScopes.getOrPut(intrOrigin) { LinkedHashSet() }.addAll(st.mayActiveReclaim)
                            }
                            if (st.mayActiveBorrows.isNotEmpty()) {
                                allocBorrowScopes.getOrPut(intrOrigin) { LinkedHashSet() }.addAll(st.mayActiveBorrows.keys)
                            }
                            st.originSurrenderEpoch.remove(intrOrigin)
                        } else {
                            st.pts.remove("t:$dest")
                        }
                        st.borrowOriginIds.remove("t:$dest")
                        st.varEpoch.remove("t:$dest")
                        st.surrenderedVars.remove("t:$dest")
                        st.mustSurrendered.remove("t:$dest")
                    }
                }
            }
        }

        // Phase 1: Forward fixed-point over reachable blocks
        val inState = LinkedHashMap<Int, BlockState>(blocks.size * 2)
        inState[entryId] = emptyState()

        var changed = true
        var iter = 0
        val dummyDedup = HashSet<String>()
        while (changed && iter < maxFixpointIterations) {
            changed = false
            iter++
            for (blk in blocks) {
                val curIn = inState[blk.id] ?: continue
                val st = curIn.deepCopy()
                for ((idx, stmt) in blk.statements.withIndex()) {
                    stepStmt(blk, idx, stmt, st, emitDiags = false, emittedKeys = dummyDedup)
                }
                for (sId in succs[blk.id].orEmpty()) {
                    if (sId !in blockById) continue
                    val target = inState[sId]
                    if (target == null) {
                        inState[sId] = st.deepCopy()
                        changed = true
                    } else if (joinInto(target, st)) {
                        changed = true
                    }
                }
            }
        }

        // Phase 2: Final diagnostic verification pass with converged CFG state
        val emittedKeys = HashSet<String>()
        for (blk in blocks) {
            val curIn = inState[blk.id] ?: continue
            val st = curIn.deepCopy()
            for ((idx, stmt) in blk.statements.withIndex()) {
                stepStmt(blk, idx, stmt, st, emitDiags = true, emittedKeys = emittedKeys)
            }
            when (val term = blk.terminator) {
                is IrTerminator.Return -> {
                    val rv = term.value
                    if (rv != null) {
                        for (o in expandOrigins(atomOrigins(rv, st.pts))) {
                            val scopes = allocReclaimScopes[o] ?: continue
                            if (scopes.isNotEmpty()) {
                                val sc = scopes.first()
                                val dedupKey = "${StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE}|${term.span.file}:${term.span.line}:${term.span.col}|return:$o"
                                if (emittedKeys.add(dedupKey)) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.RECLAIM_SCOPE_ESCAPE,
                                        span = term.span,
                                        summary = "Allocation '$o' from reclaim scope #$sc cannot escape via function return",
                                        originDetail = "'$o' was allocated inside reclaim scope #$sc",
                                        retentionDetail = "returning from '${fn.kotlinName}' outlives reclaim scope #$sc",
                                        callPath = callPath,
                                        remediationHint = "Compute a scalar result inside reclaim { } or allocate outside the reclaim scope.",
                                        siteId = if (o.startsWith("alloc:") || o.startsWith("structalloc:") || o.startsWith("sbuf:")) o else null,
                                    )
                                }
                            }
                        }
                        if (isNonScalarType(rv.type) && rv !is IrAtom.ConstNull) {
                            val bids = effectiveBorrowIds(rv, st)
                            if (bids.isNotEmpty()) {
                                val bid = bids.first()
                                val dedupKey = "${StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE}|${term.span.file}:${term.span.line}:${term.span.col}|return:$bid"
                                if (emittedKeys.add(dedupKey)) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                                        span = term.span,
                                        summary = "Borrowed value from borrow #$bid cannot escape via function return",
                                        originDetail = "value is borrowed under borrow #$bid",
                                        retentionDetail = "returning from '${fn.kotlinName}' outlives borrow #$bid",
                                        callPath = callPath,
                                        remediationHint = "Do not return a borrowed reference from inside or after borrow(...) { }.",
                                    )
                                }
                            }
                            if (rv !is IrAtom.ConstStr) {
                                val rvKey = atomKey(rv)
                                if (rvKey != null && rvKey in st.surrenderedVars) {
                                    val dedupKey = "${StorageDiagnosticCodes.USE_AFTER_SURRENDER}|${term.span.file}:${term.span.line}:${term.span.col}|return:$rvKey"
                                    if (emittedKeys.add(dedupKey)) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.USE_AFTER_SURRENDER,
                                            span = term.span,
                                            summary = "Surrendered value '$rvKey' cannot be returned after surrender",
                                            originDetail = "ownership of '$rvKey' was previously surrendered",
                                            retentionDetail = "returned from '${fn.kotlinName}' without intervening reassignment",
                                            callPath = callPath,
                                            remediationHint = "Return the transferred value from surrender(...) or reassign before returning.",
                                        )
                                    }
                                } else {
                                    val heldEpochs = if (rvKey != null) st.varEpoch[rvKey].orEmpty() else emptySet()
                                    for (o in expandOrigins(atomOrigins(rv, st.pts))) {
                                        if (o.startsWith("conststr:")) continue
                                        val activeEpochs = st.originSurrenderEpoch[o]
                                        if (!activeEpochs.isNullOrEmpty() && activeEpochs.any { it !in heldEpochs }) {
                                            val dedupKey = "${StorageDiagnosticCodes.SURRENDER_WITH_LIVE_ALIAS}|${term.span.file}:${term.span.line}:${term.span.col}|return:$o"
                                            if (emittedKeys.add(dedupKey)) {
                                                diagnostics += StorageDiagnostic(
                                                    code = StorageDiagnosticCodes.SURRENDER_WITH_LIVE_ALIAS,
                                                    span = term.span,
                                                    summary = "Live alias referencing surrendered storage '$o' cannot be returned",
                                                    originDetail = "storage '$o' was surrendered through another binding",
                                                    retentionDetail = "pre-surrender alias returned from '${fn.kotlinName}'",
                                                    callPath = callPath,
                                                    remediationHint = "Eliminate live aliases before calling surrender(...).",
                                                    siteId = if (o.startsWith("alloc:") || o.startsWith("structalloc:") || o.startsWith("sbuf:")) o else null,
                                                )
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                is IrTerminator.Goto, is IrTerminator.Branch, is IrTerminator.Switch, is IrTerminator.Fault -> Unit
            }
        }
    }
}
