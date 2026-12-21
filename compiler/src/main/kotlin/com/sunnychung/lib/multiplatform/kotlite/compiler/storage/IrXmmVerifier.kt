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
 *   `StoreGlobal`, `Return`, `RegisterCallback`, `PINNED_DMA`/`RETAIN`, or retaining calls).
 * - `KOTL-XMM-203`: values under an active `BeginBorrow` cannot be passed to `SurrenderValue`.
 * - `KOTL-XMM-204`: actively borrowed storage slots cannot be invalidated/reallocated while borrowed.
 * - `KOTL-XMM-101`: when `requireExplicitSurrender` is enabled, storing a non-scalar value into a
 *   global or passing it to a retaining/`PINNED_DMA` sink requires a preceding `SurrenderValue`.
 * - `KOTL-XMM-102`: when `requireExplicitReclaim` is enabled, loop-local allocations
 *   (`AllocIntArray`, `AllocStruct`, `FormatString`) require an enclosing `EnterReclaimScope`.
 * - `KOTL-XMM-103`: when `requireExplicitBorrow` is enabled, passing a non-scalar parameter or
 *   global to a non-retaining helper call requires an enclosing `BeginBorrow`.
 */
internal object IrXmmVerifier {

    private data class BlockState(
        val pts: LinkedHashMap<String, LinkedHashSet<String>>,
        val mayActiveReclaim: LinkedHashSet<Int>,
        val mustActiveReclaim: LinkedHashSet<Int>,
        val exitedReclaim: LinkedHashSet<Int>,
        val mayActiveBorrows: LinkedHashMap<Int, LinkedHashSet<String>>,
        val mustActiveBorrows: LinkedHashMap<Int, LinkedHashSet<String>>,
        val mustSurrendered: LinkedHashSet<String>,
    ) {
        fun deepCopy(): BlockState = BlockState(
            pts = pts.mapValuesTo(LinkedHashMap(pts.size * 2)) { LinkedHashSet(it.value) },
            mayActiveReclaim = LinkedHashSet(mayActiveReclaim),
            mustActiveReclaim = LinkedHashSet(mustActiveReclaim),
            exitedReclaim = LinkedHashSet(exitedReclaim),
            mayActiveBorrows = mayActiveBorrows.mapValuesTo(LinkedHashMap(mayActiveBorrows.size * 2)) { LinkedHashSet(it.value) },
            mustActiveBorrows = mustActiveBorrows.mapValuesTo(LinkedHashMap(mustActiveBorrows.size * 2)) { LinkedHashSet(it.value) },
            mustSurrendered = LinkedHashSet(mustSurrendered),
        )
    }

    private fun emptyState(): BlockState = BlockState(
        pts = LinkedHashMap(),
        mayActiveReclaim = LinkedHashSet(),
        mustActiveReclaim = LinkedHashSet(),
        exitedReclaim = LinkedHashSet(),
        mayActiveBorrows = LinkedHashMap(),
        mustActiveBorrows = LinkedHashMap(),
        mustSurrendered = LinkedHashSet(),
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
        if (target.mustSurrendered.retainAll(incoming.mustSurrendered)) changed = true
        return changed
    }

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

        // Maps allocation origin -> reclaim scopeIds active when allocated, and struct/cell origin -> embedded origins.
        val allocReclaimScopes = LinkedHashMap<String, LinkedHashSet<Int>>()
        val embeddedOrigins = LinkedHashMap<String, LinkedHashSet<String>>()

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
            blkId: Int,
            stmtIdx: Int,
            stmt: IrStmt,
            st: BlockState,
            emitDiags: Boolean,
            emittedKeys: MutableSet<String>,
        ) {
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
                val bid = matchingActiveBorrow(atom, st) ?: return
                report(
                    code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                    span = span,
                    summary = "Borrowed value from borrow #$bid escapes into $sinkDesc",
                    originDetail = "value is actively borrowed under borrow #$bid",
                    retentionDetail = "$sinkDesc outlives borrow #$bid",
                    remediationHint = "Do not return, store into a global, or pass a borrowed reference to a retaining/DMA sink.",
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
                    checkPostExitReclaimUse(stmt.target, stmt.span, "borrow #${stmt.borrowId}")
                    val keys = LinkedHashSet<String>()
                    atomKey(stmt.target)?.let { keys += it }
                    keys.addAll(atomOrigins(stmt.target, st.pts))
                    st.mayActiveBorrows[stmt.borrowId] = LinkedHashSet(keys)
                    st.mustActiveBorrows[stmt.borrowId] = LinkedHashSet(keys)
                }
                is IrStmt.EndBorrow -> {
                    st.mayActiveBorrows.remove(stmt.borrowId)
                    st.mustActiveBorrows.remove(stmt.borrowId)
                }
                is IrStmt.SurrenderValue -> {
                    checkPostExitReclaimUse(stmt.target, stmt.span, "surrender")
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
                    }
                    atomKey(stmt.target)?.let { st.mustSurrendered += it }
                    st.mustSurrendered.addAll(atomOrigins(stmt.target, st.pts))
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
                    st.pts["t:${stmt.destTempId}"] = linkedSetOf(siteId)
                    st.mustSurrendered.remove("t:${stmt.destTempId}")
                    st.mustSurrendered.remove(siteId)
                }
                is IrStmt.AllocStruct -> {
                    val siteId = "structalloc:${fn.id}:slot_${stmt.slotId}"
                    for (fv in stmt.fieldValues) {
                        checkPostExitReclaimUse(fv, stmt.span, "struct '${stmt.structId}' construction")
                        if (isNonScalarType(fv.type)) {
                            embeddedOrigins.getOrPut(siteId) { LinkedHashSet() }.addAll(atomOrigins(fv, st.pts))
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
                    st.pts["t:${stmt.destTempId}"] = linkedSetOf(siteId)
                    st.mustSurrendered.remove("t:${stmt.destTempId}")
                    st.mustSurrendered.remove(siteId)
                }
                is IrStmt.FormatString -> {
                    val siteId = "sbuf:${fn.id}:slot_${stmt.slotId}"
                    for (p in stmt.parts) {
                        checkPostExitReclaimUse(p, stmt.span, "string formatting")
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
                    st.pts["t:${stmt.destTempId}"] = linkedSetOf(siteId)
                    st.mustSurrendered.remove("t:${stmt.destTempId}")
                    st.mustSurrendered.remove(siteId)
                }
                is IrStmt.EvalTemp -> {
                    when (val e = stmt.expr) {
                        is IrExpr.Atom -> checkPostExitReclaimUse(e.atom, stmt.span, "value read")
                        is IrExpr.Unary -> checkPostExitReclaimUse(e.operand, stmt.span, "unary op")
                        is IrExpr.Binary -> {
                            checkPostExitReclaimUse(e.left, stmt.span, "binary op")
                            checkPostExitReclaimUse(e.right, stmt.span, "binary op")
                        }
                        is IrExpr.Cast -> checkPostExitReclaimUse(e.operand, stmt.span, "cast")
                        is IrExpr.ArrayLen -> checkPostExitReclaimUse(e.array, stmt.span, "array length")
                        is IrExpr.ArrayGet -> {
                            checkPostExitReclaimUse(e.array, stmt.span, "array read")
                            checkPostExitReclaimUse(e.index, stmt.span, "array index")
                        }
                        is IrExpr.WrapNullable -> checkPostExitReclaimUse(e.value, stmt.span, "nullable wrap")
                        is IrExpr.IsNull -> checkPostExitReclaimUse(e.operand, stmt.span, "null check")
                        is IrExpr.UnwrapNullable -> checkPostExitReclaimUse(e.operand, stmt.span, "nullable unwrap")
                        is IrExpr.FieldGet -> checkPostExitReclaimUse(e.target, stmt.span, "field read")
                        is IrExpr.ConstructStructVal -> e.fieldValues.forEach { checkPostExitReclaimUse(it, stmt.span, "struct value") }
                        is IrExpr.AddrOfLocal -> Unit
                        is IrExpr.LoadCell -> checkPostExitReclaimUse(e.cell, stmt.span, "cell read")
                        is IrExpr.StrUtf16Len -> checkPostExitReclaimUse(e.str, stmt.span, "string length")
                        is IrExpr.StrByteLen -> checkPostExitReclaimUse(e.str, stmt.span, "string byte length")
                        is IrExpr.StrEq -> {
                            checkPostExitReclaimUse(e.left, stmt.span, "string equality")
                            checkPostExitReclaimUse(e.right, stmt.span, "string equality")
                        }
                        is IrExpr.SliceView -> {
                            checkPostExitReclaimUse(e.array, stmt.span, "slice view")
                            checkPostExitReclaimUse(e.length, stmt.span, "slice length")
                        }
                    }
                    val origs = exprOrigins(stmt.expr, st.pts, fn.id, stmt.tempId)
                    if (origs.isEmpty()) st.pts.remove("t:${stmt.tempId}")
                    else st.pts["t:${stmt.tempId}"] = LinkedHashSet(origs)
                    val expr = stmt.expr
                    if (expr is IrExpr.Atom && isSurrendered(expr.atom, st)) {
                        st.mustSurrendered += "t:${stmt.tempId}"
                    } else {
                        st.mustSurrendered.remove("t:${stmt.tempId}")
                    }
                }
                is IrStmt.AssignTemp -> {
                    checkPostExitReclaimUse(stmt.value, stmt.span, "temp assignment")
                    val origs = atomOrigins(stmt.value, st.pts)
                    if (origs.isEmpty()) st.pts.remove("t:${stmt.tempId}")
                    else st.pts["t:${stmt.tempId}"] = LinkedHashSet(origs)
                    if (isSurrendered(stmt.value, st)) {
                        st.mustSurrendered += "t:${stmt.tempId}"
                    } else {
                        st.mustSurrendered.remove("t:${stmt.tempId}")
                    }
                }
                is IrStmt.StoreLocal -> {
                    checkPostExitReclaimUse(stmt.value, stmt.span, "local store")
                    val origs = atomOrigins(stmt.value, st.pts)
                    if (origs.isEmpty()) st.pts.remove("l:${stmt.localId}")
                    else st.pts["l:${stmt.localId}"] = LinkedHashSet(origs)
                    if (isSurrendered(stmt.value, st)) {
                        st.mustSurrendered += "l:${stmt.localId}"
                    } else {
                        st.mustSurrendered.remove("l:${stmt.localId}")
                    }
                }
                is IrStmt.StoreGlobal -> {
                    val gName = globalById[stmt.globalId]?.kotlinName ?: stmt.globalId
                    val sinkDesc = "global '$gName'"
                    checkReclaimEscapeSink(stmt.value, stmt.span, sinkDesc)
                    checkBorrowEscapeSink(stmt.value, stmt.span, sinkDesc)
                    checkSurrenderRequired(stmt.value, stmt.span, sinkDesc)
                }
                is IrStmt.ArraySet -> {
                    checkPostExitReclaimUse(stmt.array, stmt.span, "array write")
                    checkPostExitReclaimUse(stmt.index, stmt.span, "array index")
                    checkPostExitReclaimUse(stmt.value, stmt.span, "array element write")
                }
                is IrStmt.FieldSet -> {
                    checkPostExitReclaimUse(stmt.target, stmt.span, "field write target")
                    checkPostExitReclaimUse(stmt.value, stmt.span, "field write value")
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
                        if (ownerOrigs.any { it.startsWith("global:") || it.startsWith("param:") }) {
                            checkBorrowEscapeSink(stmt.value, stmt.span, "outer struct field")
                        }
                    }
                }
                is IrStmt.StoreCell -> {
                    checkPostExitReclaimUse(stmt.cell, stmt.span, "captured cell write")
                    checkPostExitReclaimUse(stmt.value, stmt.span, "captured cell value")
                    val cellOrigs = atomOrigins(stmt.cell, st.pts)
                    val valOrigs = expandOrigins(atomOrigins(stmt.value, st.pts))
                    val localCellPrefix = "localcell:${fn.id}:l"
                    for (co in cellOrigs) {
                        if (co.startsWith(localCellPrefix)) {
                            val lid = co.removePrefix(localCellPrefix).toIntOrNull()
                            if (lid != null && valOrigs.isNotEmpty()) {
                                st.pts.getOrPut("l:$lid") { LinkedHashSet() }.addAll(valOrigs)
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
                    }
                }
                is IrStmt.RegisterCallback -> {
                    val sinkDesc = "callback slot '${stmt.slotId}'"
                    for (ca in stmt.capturedAtoms) {
                        checkReclaimEscapeSink(ca, stmt.span, sinkDesc)
                        checkBorrowEscapeSink(ca, stmt.span, sinkDesc)
                        checkSurrenderRequired(ca, stmt.span, sinkDesc)
                    }
                }
                is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> Unit
                is IrStmt.Call -> {
                    val calleeName = fnById[stmt.targetFunctionId]?.kotlinName ?: stmt.targetFunctionId
                    val retained = retainedParamsByFn[stmt.targetFunctionId].orEmpty()
                    for (i in stmt.args.indices) {
                        val arg = stmt.args[i]
                        checkPostExitReclaimUse(arg, stmt.span, "call '$calleeName'")
                        if (i in retained) {
                            val sinkDesc = "retaining parameter #$i of '$calleeName'"
                            checkReclaimEscapeSink(arg, stmt.span, sinkDesc)
                            checkBorrowEscapeSink(arg, stmt.span, sinkDesc)
                            checkSurrenderRequired(arg, stmt.span, sinkDesc)
                        } else {
                            checkBorrowRequired(arg, stmt.span, "helper call '$calleeName'")
                        }
                    }
                    val dest = stmt.destTempId
                    if (dest != null) {
                        val out = LinkedHashSet<String>()
                        for (ra in returnAliasesByFn[stmt.targetFunctionId].orEmpty()) {
                            if (ra.startsWith("param:")) {
                                val pIdx = ra.removePrefix("param:").toIntOrNull()
                                if (pIdx != null) {
                                    stmt.args.getOrNull(pIdx)?.let { out.addAll(atomOrigins(it, st.pts)) }
                                }
                            } else if (ra.startsWith("global:")) {
                                out += ra
                            }
                        }
                        if (out.isEmpty() && isNonScalarType(stmt.returnType)) {
                            out += "callres:${fn.id}:b${blkId}_s$stmtIdx"
                        }
                        if (out.isEmpty()) st.pts.remove("t:$dest")
                        else st.pts["t:$dest"] = out
                        st.mustSurrendered.remove("t:$dest")
                    }
                }
                is IrStmt.IntrinsicCall -> {
                    val contract = contracts[stmt.intrinsicId]
                    for (i in stmt.args.indices) {
                        val arg = stmt.args[i]
                        checkPostExitReclaimUse(arg, stmt.span, "intrinsic '${stmt.intrinsicId}'")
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
                            st.pts["t:$dest"] = linkedSetOf("intrres:${fn.id}:b${blkId}_s$stmtIdx")
                        } else {
                            st.pts.remove("t:$dest")
                        }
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
                    stepStmt(blk.id, idx, stmt, st, emitDiags = false, emittedKeys = dummyDedup)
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
                stepStmt(blk.id, idx, stmt, st, emitDiags = true, emittedKeys = emittedKeys)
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
                            val bid = matchingActiveBorrow(rv, st)
                            if (bid != null) {
                                val dedupKey = "${StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE}|${term.span.file}:${term.span.line}:${term.span.col}|return:$bid"
                                if (emittedKeys.add(dedupKey)) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.BORROW_SCOPE_ESCAPE,
                                        span = term.span,
                                        summary = "Borrowed value from borrow #$bid cannot escape via function return",
                                        originDetail = "value is actively borrowed under borrow #$bid",
                                        retentionDetail = "returning from '${fn.kotlinName}' outlives borrow #$bid",
                                        callPath = callPath,
                                        remediationHint = "Do not return a borrowed reference from inside borrow(...) { }.",
                                    )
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
