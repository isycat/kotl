package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Independent structural, type, definite-assignment, array-bounds, array-immutability,
 * entry-signature, and call-graph verifier over [IrModule]. Fails closed with
 * [IrVerificationException] on any violated invariant.
 */
object IrVerifier {

    fun verify(
        module: IrModule,
        maxStaticArrayLength: Int = 16_384,
    ) {
        val errors = mutableListOf<IrVerificationError>()
        val fnById = LinkedHashMap<String, IrFunction>()
        for (fn in module.functions) {
            if (fn.id in fnById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-FN",
                    functionId = fn.id,
                    blockId = null,
                    span = fn.span,
                    message = "Duplicate IR function id '${fn.id}'",
                )
            } else {
                fnById[fn.id] = fn
            }
        }

        val globalById = LinkedHashMap<String, IrGlobal>()
        for (g in module.globals) {
            if (g.id in globalById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-GLOBAL",
                    functionId = null,
                    blockId = null,
                    span = g.span,
                    message = "Duplicate IR global id '${g.id}'",
                )
            } else {
                globalById[g.id] = g
            }
            if (!g.type.isScalarValue()) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-GLOBAL-TYPE",
                    functionId = null,
                    blockId = null,
                    span = g.span,
                    message = "Global '${g.id}' must be a scalar type in Phase 5, got ${g.type.displayName}",
                )
            }
            val constInit = g.constantInit
            if (constInit != null) {
                if (!isConstantLiteralAtom(constInit)) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-GLOBAL-CONST-ATOM",
                        functionId = null,
                        blockId = null,
                        span = g.span,
                        message = "Global '${g.id}' constantInit must be a scalar literal constant atom, got $constInit",
                    )
                } else if (!constInit.type.isAssignableTo(g.type)) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-GLOBAL-INIT",
                        functionId = null,
                        blockId = null,
                        span = g.span,
                        message = "Global '${g.id}' constant initializer type ${constInit.type.displayName} does not match ${g.type.displayName}",
                    )
                }
            }
            val initFnId = g.initFunctionId
            if (initFnId != null) {
                val initFn = fnById[initFnId]
                if (initFn == null) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-GLOBAL-INIT-FN",
                        functionId = null,
                        blockId = null,
                        span = g.span,
                        message = "Global '${g.id}' references missing initializer function '$initFnId'",
                    )
                } else if (initFn.params.isNotEmpty() || initFn.returnType !== IrType.UNIT) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-GLOBAL-INIT-SIG",
                        functionId = initFn.id,
                        blockId = null,
                        span = initFn.span,
                        message = "Global initializer '${initFn.id}' must have signature () -> Unit, got (${initFn.params.size} params) -> ${initFn.returnType.displayName}",
                    )
                }
            }
        }

        val intrinsicById = LinkedHashMap<String, IntrinsicContract>()
        for (intr in module.intrinsics) {
            if (intr.id in intrinsicById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-INTRINSIC",
                    functionId = null,
                    blockId = null,
                    span = null,
                    message = "Duplicate intrinsic id '${intr.id}'",
                )
            } else {
                intrinsicById[intr.id] = intr
            }
        }

        // H3: Strictly verify entry function presence, unique isEntry flag, and zero parameters.
        val entryMarked = module.functions.filter { it.isEntry }
        if (entryMarked.size != 1) {
            errors += IrVerificationError(
                code = "KOTL-IRV-ENTRY-COUNT",
                functionId = module.entryFunctionId,
                blockId = null,
                span = null,
                message = "Expected exactly 1 entry function marked isEntry=true, found ${entryMarked.size}",
            )
        }
        val entryFn = fnById[module.entryFunctionId]
        if (entryFn == null) {
            errors += IrVerificationError(
                code = "KOTL-IRV-MISSING-ENTRY",
                functionId = module.entryFunctionId,
                blockId = null,
                span = null,
                message = "Entry function '${module.entryFunctionId}' is missing from IR module",
            )
        } else {
            if (!entryFn.isEntry) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-ENTRY-FLAG",
                    functionId = entryFn.id,
                    blockId = null,
                    span = entryFn.span,
                    message = "Designated entry function '${entryFn.id}' must have isEntry=true",
                )
            }
            if (entryFn.params.isNotEmpty()) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-ENTRY-PARAMS",
                    functionId = entryFn.id,
                    blockId = null,
                    span = entryFn.span,
                    message = "Entry function '${entryFn.id}' must take 0 parameters in Phase 5, got ${entryFn.params.size}",
                )
            }
        }

        // Verify each function structurally, type-wise, and for definite assignment.
        val callEdges = LinkedHashMap<String, MutableSet<String>>()
        for (fn in module.functions) {
            callEdges[fn.id] = LinkedHashSet()
            verifyFunction(fn, fnById, globalById, intrinsicById, maxStaticArrayLength, callEdges.getValue(fn.id), errors)
        }

        // Verify zero direct or mutual recursion in call graph.
        verifyAcyclicCallGraph(fnById, callEdges, errors)

        if (errors.isNotEmpty()) {
            throw IrVerificationException(errors)
        }
    }

    private fun isConstantLiteralAtom(atom: IrAtom): Boolean = when (atom) {
        is IrAtom.ConstI32,
        is IrAtom.ConstI64,
        is IrAtom.ConstU32,
        is IrAtom.ConstU64,
        is IrAtom.ConstBool,
        -> true
        else -> false
    }

    private fun verifyFunction(
        fn: IrFunction,
        fnById: Map<String, IrFunction>,
        globalById: Map<String, IrGlobal>,
        intrinsicById: Map<String, IntrinsicContract>,
        maxStaticArrayLength: Int,
        calleesOut: MutableSet<String>,
        errors: MutableList<IrVerificationError>,
    ) {
        if (fn.returnType is IrType.IntArray) {
            errors += IrVerificationError(
                code = "KOTL-IRV-ARRAY-RETURN",
                functionId = fn.id,
                blockId = null,
                span = fn.span,
                message = "Returning IntArray from '${fn.id}' is prohibited in Phase 5 (stack storage would escape)",
            )
        }

        // M1: Verify contiguous, duplicate-free declaration indices.
        fn.params.forEachIndexed { idx, p ->
            if (p.index != idx) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-PARAM-INDEX",
                    functionId = fn.id,
                    blockId = null,
                    span = p.span,
                    message = "Parameter '${p.name}' has non-contiguous index ${p.index} (expected $idx)",
                )
            }
        }
        fn.locals.forEachIndexed { idx, l ->
            if (l.id != idx) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-LOCAL-INDEX",
                    functionId = fn.id,
                    blockId = null,
                    span = l.span,
                    message = "Local '${l.name}' has non-contiguous id ${l.id} (expected $idx)",
                )
            }
            // C3: No mutable IntArray local variables in Phase 5 (prevents loop-slot aliasing).
            if (l.type is IrType.IntArray && l.isMutable) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-ARRAY-MUTABLE-LOCAL",
                    functionId = fn.id,
                    blockId = null,
                    span = l.span,
                    message = "Mutable IntArray local '${l.name}' is prohibited in Phase 5",
                )
            }
        }
        fn.temps.forEachIndexed { idx, t ->
            if (t.id != idx) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-TEMP-INDEX",
                    functionId = fn.id,
                    blockId = null,
                    span = fn.span,
                    message = "Temp t_${t.id} has non-contiguous id (expected $idx)",
                )
            }
        }
        fn.arraySlots.forEachIndexed { idx, slot ->
            if (slot.slotId != idx) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-SLOT-INDEX",
                    functionId = fn.id,
                    blockId = null,
                    span = slot.span,
                    message = "Static array slot ${slot.slotId} has non-contiguous id (expected $idx)",
                )
            }
            if (slot.length < 0 || slot.length > maxStaticArrayLength) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-ARRAY-BOUNDS",
                    functionId = fn.id,
                    blockId = null,
                    span = slot.span,
                    message = "Static array slot ${slot.slotId} has invalid length ${slot.length} (allowed 0..$maxStaticArrayLength)",
                )
            }
        }

        if (fn.blocks.isEmpty()) {
            errors += IrVerificationError(
                code = "KOTL-IRV-EMPTY-CFG",
                functionId = fn.id,
                blockId = null,
                span = fn.span,
                message = "Function '${fn.id}' has no CFG blocks",
            )
            return
        }

        val blockById = LinkedHashMap<Int, IrBlock>()
        for (b in fn.blocks) {
            if (b.id in blockById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-BLOCK",
                    functionId = fn.id,
                    blockId = b.id,
                    span = b.terminator.span,
                    message = "Duplicate block id ${b.id}",
                )
            } else {
                blockById[b.id] = b
            }
        }

        val tempTypes = fn.temps.associate { it.id to it.type }
        val localById = fn.locals.associateBy { it.id }
        val slotById = fn.arraySlots.associateBy { it.slotId }

        // C3: Verify no IntArray local is written more than once statically.
        val arrayLocalWriteCount = HashMap<Int, Int>()
        for (b in fn.blocks) {
            for (stmt in b.statements) {
                if (stmt is IrStmt.StoreLocal) {
                    val l = localById[stmt.localId]
                    if (l != null && l.type is IrType.IntArray) {
                        val count = (arrayLocalWriteCount[l.id] ?: 0) + 1
                        arrayLocalWriteCount[l.id] = count
                        if (count > 1) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ARRAY-REASSIGN",
                                functionId = fn.id,
                                blockId = b.id,
                                span = stmt.span,
                                message = "IntArray local '${l.name}' (lv_${l.id}) is overwritten after initialization",
                            )
                        }
                    }
                }
            }
        }

        fun checkAtom(
            atom: IrAtom,
            definedTemps: Set<Int>,
            definedLocals: Set<Int>,
            checkDefiniteAssign: Boolean,
            blockId: Int,
            span: SourceSpan,
        ) {
            when (atom) {
                is IrAtom.ConstI32,
                is IrAtom.ConstI64,
                is IrAtom.ConstU32,
                is IrAtom.ConstU64,
                is IrAtom.ConstBool,
                is IrAtom.ConstUnit,
                -> Unit
                is IrAtom.TempRef -> {
                    val declared = tempTypes[atom.tempId]
                    if (declared == null) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-UNDECLARED-TEMP",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Reference to undeclared temp t_${atom.tempId}",
                        )
                    } else {
                        // M1: Strict exact type equality (no bidirectional IntArray length erasure).
                        if (declared != atom.type) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-TEMP-TYPE",
                                functionId = fn.id,
                                blockId = blockId,
                                span = span,
                                message = "Temp t_${atom.tempId} declared as ${declared.displayName} but referenced as ${atom.type.displayName}",
                            )
                        }
                        if (checkDefiniteAssign && atom.tempId !in definedTemps) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNDEF-TEMP",
                                functionId = fn.id,
                                blockId = blockId,
                                span = span,
                                message = "Temp t_${atom.tempId} used before definite definition",
                            )
                        }
                    }
                }
                is IrAtom.ParamRef -> {
                    val param = fn.params.getOrNull(atom.paramIndex)
                    if (param == null) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-BAD-PARAM",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Parameter index ${atom.paramIndex} out of range (arity ${fn.params.size})",
                        )
                    } else if (param.type != atom.type) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-PARAM-TYPE",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Parameter '${param.name}' has type ${param.type.displayName} but referenced as ${atom.type.displayName}",
                        )
                    }
                }
                is IrAtom.LocalRef -> {
                    val local = localById[atom.localId]
                    if (local == null) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-UNDECLARED-LOCAL",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Reference to undeclared local lv_${atom.localId}",
                        )
                    } else {
                        if (local.type != atom.type) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-LOCAL-TYPE",
                                functionId = fn.id,
                                blockId = blockId,
                                span = span,
                                message = "Local '${local.name}' has type ${local.type.displayName} but referenced as ${atom.type.displayName}",
                            )
                        }
                        if (checkDefiniteAssign && atom.localId !in definedLocals) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNDEF-LOCAL",
                                functionId = fn.id,
                                blockId = blockId,
                                span = span,
                                message = "Local '${local.name}' (lv_${atom.localId}) used before definite assignment",
                            )
                        }
                    }
                }
                is IrAtom.GlobalRef -> {
                    val g = globalById[atom.globalId]
                    if (g == null) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-UNRESOLVED-GLOBAL",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Reference to unresolved global '${atom.globalId}'",
                        )
                    } else if (g.type != atom.type) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-GLOBAL-REF-TYPE",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Global '${g.id}' has type ${g.type.displayName} but referenced as ${atom.type.displayName}",
                        )
                    }
                }
            }
        }

        // Compute reachable blocks and predecessors from entry block (blocks.first().id).
        val entryId = fn.blocks.first().id
        val reachable = LinkedHashSet<Int>()
        val predecessors = LinkedHashMap<Int, MutableList<Int>>()
        val queue = ArrayDeque<Int>()
        reachable += entryId
        queue.addLast(entryId)

        fun addEdge(from: Int, to: Int, span: SourceSpan) {
            if (to !in blockById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-BAD-TARGET",
                    functionId = fn.id,
                    blockId = from,
                    span = span,
                    message = "Terminator jumps to non-existent block bb_$to",
                )
                return
            }
            predecessors.getOrPut(to) { mutableListOf() }.add(from)
            if (reachable.add(to)) {
                queue.addLast(to)
            }
        }

        while (queue.isNotEmpty()) {
            val bid = queue.removeFirst()
            val blk = blockById.getValue(bid)
            when (val term = blk.terminator) {
                is IrTerminator.Goto -> addEdge(bid, term.targetBlockId, term.span)
                is IrTerminator.Branch -> {
                    addEdge(bid, term.trueBlockId, term.span)
                    addEdge(bid, term.falseBlockId, term.span)
                }
                is IrTerminator.Return, is IrTerminator.Fault -> Unit
            }
        }

        // M1: Reject unreachable dead blocks (must have been pruned before verification).
        for (blk in fn.blocks) {
            if (blk.id !in reachable) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-UNREACHABLE-BLOCK",
                    functionId = fn.id,
                    blockId = blk.id,
                    span = blk.terminator.span,
                    message = "Unreachable dead block bb_${blk.id} ('${blk.label}') present in IR",
                )
            }
        }

        // Forward definite-assignment dataflow on reachable blocks for temps & locals.
        val allTempIds = tempTypes.keys
        val allLocalIds = localById.keys
        val outTemps = LinkedHashMap<Int, Set<Int>>()
        val outLocals = LinkedHashMap<Int, Set<Int>>()
        val inTemps = LinkedHashMap<Int, Set<Int>>()
        val inLocals = LinkedHashMap<Int, Set<Int>>()
        for (bid in reachable) {
            outTemps[bid] = allTempIds
            outLocals[bid] = allLocalIds
        }

        val maxIters = reachable.size * 4 + 16
        var changed = true
        var iter = 0
        while (changed && iter < maxIters) {
            changed = false
            iter++
            for (bid in reachable) {
                val preds = predecessors[bid].orEmpty().filter { it in reachable }
                val curInT = if (bid == entryId) {
                    emptySet()
                } else {
                    preds.map { outTemps.getValue(it) }.reduceOrNull { a, b -> a intersect b } ?: emptySet()
                }
                val curInL = if (bid == entryId) {
                    emptySet()
                } else {
                    preds.map { outLocals.getValue(it) }.reduceOrNull { a, b -> a intersect b } ?: emptySet()
                }
                inTemps[bid] = curInT
                inLocals[bid] = curInL

                val tSet = curInT.toMutableSet()
                val lSet = curInL.toMutableSet()
                for (stmt in blockById.getValue(bid).statements) {
                    when (stmt) {
                        is IrStmt.EvalTemp -> tSet += stmt.tempId
                        is IrStmt.AssignTemp -> tSet += stmt.tempId
                        is IrStmt.StoreLocal -> lSet += stmt.localId
                        is IrStmt.AllocIntArray -> tSet += stmt.destTempId
                        is IrStmt.Call -> stmt.destTempId?.let { tSet += it }
                        is IrStmt.IntrinsicCall -> stmt.destTempId?.let { tSet += it }
                        is IrStmt.StoreGlobal, is IrStmt.ArraySet -> Unit
                    }
                }
                if (tSet != outTemps[bid] || lSet != outLocals[bid]) {
                    outTemps[bid] = tSet
                    outLocals[bid] = lSet
                    changed = true
                }
            }
        }
        if (changed) {
            errors += IrVerificationError(
                code = "KOTL-IRV-DATAFLOW-DIVERGED",
                functionId = fn.id,
                blockId = null,
                span = fn.span,
                message = "Definite-assignment dataflow failed to converge within $maxIters iterations",
            )
        }

        // Verify statements and terminators across ALL blocks (checking definite assignment on reachable blocks).
        for (blk in fn.blocks) {
            val bid = blk.id
            val isReachable = bid in reachable
            val defT = if (isReachable) inTemps.getValue(bid).toMutableSet() else mutableSetOf()
            val defL = if (isReachable) inLocals.getValue(bid).toMutableSet() else mutableSetOf()

            for (stmt in blk.statements) {
                when (stmt) {
                    is IrStmt.EvalTemp -> {
                        verifyExpr(stmt.expr, defT, defL, isReachable, bid, ::checkAtom, fn.id, errors)
                        val declType = tempTypes[stmt.tempId]
                        if (declType == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNDECLARED-TEMP",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "EvalTemp targets undeclared temp t_${stmt.tempId}",
                            )
                        } else if (!stmt.expr.type.isAssignableTo(declType) || !stmt.type.isAssignableTo(declType)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-EVAL-TYPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "EvalTemp t_${stmt.tempId} type mismatch: expr=${stmt.expr.type.displayName}, stmt=${stmt.type.displayName}, decl=${declType.displayName}",
                            )
                        }
                        defT += stmt.tempId
                    }
                    is IrStmt.AssignTemp -> {
                        checkAtom(stmt.value, defT, defL, isReachable, bid, stmt.span)
                        val declType = tempTypes[stmt.tempId]
                        if (declType == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNDECLARED-TEMP",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AssignTemp targets undeclared temp t_${stmt.tempId}",
                            )
                        } else if (!stmt.value.type.isAssignableTo(declType)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ASSIGN-TEMP-TYPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "Cannot assign ${stmt.value.type.displayName} to temp t_${stmt.tempId} (${declType.displayName})",
                            )
                        }
                        defT += stmt.tempId
                    }
                    is IrStmt.StoreLocal -> {
                        checkAtom(stmt.value, defT, defL, isReachable, bid, stmt.span)
                        val local = localById[stmt.localId]
                        if (local == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNDECLARED-LOCAL",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "StoreLocal targets undeclared local lv_${stmt.localId}",
                            )
                        } else if (!stmt.value.type.isAssignableTo(local.type)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-STORE-LOCAL-TYPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "Cannot store ${stmt.value.type.displayName} into local '${local.name}' (${local.type.displayName})",
                            )
                        }
                        defL += stmt.localId
                    }
                    is IrStmt.StoreGlobal -> {
                        checkAtom(stmt.value, defT, defL, isReachable, bid, stmt.span)
                        val g = globalById[stmt.globalId]
                        if (g == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNRESOLVED-GLOBAL",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "StoreGlobal targets unresolved global '${stmt.globalId}'",
                            )
                        } else if (!stmt.value.type.isAssignableTo(g.type)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-STORE-GLOBAL-TYPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "Cannot store ${stmt.value.type.displayName} into global '${g.id}' (${g.type.displayName})",
                            )
                        }
                    }
                    is IrStmt.AllocIntArray -> {
                        val slot = slotById[stmt.slotId]
                        if (slot == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNDECLARED-SLOT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AllocIntArray references undeclared backing slot ${stmt.slotId}",
                            )
                        } else if (slot.length != stmt.length || stmt.length < 0 || stmt.length > maxStaticArrayLength) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ARRAY-LEN",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AllocIntArray slot ${stmt.slotId} length ${stmt.length} does not match declared slot length ${slot.length}",
                            )
                        }
                        val declType = tempTypes[stmt.destTempId]
                        if (declType !is IrType.IntArray) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ALLOC-DEST",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AllocIntArray dest t_${stmt.destTempId} must have IntArray type",
                            )
                        }
                        defT += stmt.destTempId
                    }
                    is IrStmt.ArraySet -> {
                        checkAtom(stmt.array, defT, defL, isReachable, bid, stmt.span)
                        checkAtom(stmt.index, defT, defL, isReachable, bid, stmt.span)
                        checkAtom(stmt.value, defT, defL, isReachable, bid, stmt.span)
                        if (stmt.array.type !is IrType.IntArray) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ARRAYSET-SUBJ",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "ArraySet target must be IntArray, got ${stmt.array.type.displayName}",
                            )
                        }
                        if (stmt.index.type !== IrType.I32) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ARRAYSET-IDX",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "ArraySet index must be Int, got ${stmt.index.type.displayName}",
                            )
                        }
                        if (stmt.value.type !== IrType.I32) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ARRAYSET-VAL",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "ArraySet value must be Int, got ${stmt.value.type.displayName}",
                            )
                        }
                    }
                    is IrStmt.Call -> {
                        stmt.args.forEach { checkAtom(it, defT, defL, isReachable, bid, stmt.span) }
                        val callee = fnById[stmt.targetFunctionId]
                        if (callee == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNRESOLVED-CALL",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "Call to unresolved function '${stmt.targetFunctionId}'",
                            )
                        } else {
                            calleesOut += callee.id
                            if (stmt.args.size != callee.params.size) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-CALL-ARITY",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "Call to '${callee.id}' expected ${callee.params.size} args, got ${stmt.args.size}",
                                )
                            } else {
                                for (i in stmt.args.indices) {
                                    if (!stmt.args[i].type.isAssignableTo(callee.params[i].type)) {
                                        errors += IrVerificationError(
                                            code = "KOTL-IRV-CALL-ARGTYPE",
                                            functionId = fn.id,
                                            blockId = bid,
                                            span = stmt.span,
                                            message = "Call to '${callee.id}' arg $i expected ${callee.params[i].type.displayName}, got ${stmt.args[i].type.displayName}",
                                        )
                                    }
                                }
                            }
                            if (stmt.returnType != callee.returnType) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-CALL-RETTYPE",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "Call to '${callee.id}' return type ${stmt.returnType.displayName} != ${callee.returnType.displayName}",
                                )
                            }
                        }
                        if (stmt.destTempId != null) {
                            val declType = tempTypes[stmt.destTempId]
                            if (declType == null || !stmt.returnType.isAssignableTo(declType)) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-CALL-DEST",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "Call dest temp t_${stmt.destTempId} type mismatch with ${stmt.returnType.displayName}",
                                )
                            }
                            defT += stmt.destTempId
                        }
                    }
                    is IrStmt.IntrinsicCall -> {
                        stmt.args.forEach { checkAtom(it, defT, defL, isReachable, bid, stmt.span) }
                        val intr = intrinsicById[stmt.intrinsicId]
                        if (intr == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-UNRESOLVED-INTRINSIC",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "Call to unregistered intrinsic '${stmt.intrinsicId}'",
                            )
                        } else {
                            if (stmt.args.size != intr.paramTypes.size) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-INTRINSIC-ARITY",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "Intrinsic '${intr.id}' expected ${intr.paramTypes.size} args, got ${stmt.args.size}",
                                )
                            } else {
                                for (i in stmt.args.indices) {
                                    if (!stmt.args[i].type.isAssignableTo(intr.paramTypes[i])) {
                                        errors += IrVerificationError(
                                            code = "KOTL-IRV-INTRINSIC-ARGTYPE",
                                            functionId = fn.id,
                                            blockId = bid,
                                            span = stmt.span,
                                            message = "Intrinsic '${intr.id}' arg $i expected ${intr.paramTypes[i].displayName}, got ${stmt.args[i].type.displayName}",
                                        )
                                    }
                                }
                            }
                            if (stmt.returnType != intr.returnType) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-INTRINSIC-RETTYPE",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "Intrinsic '${intr.id}' return type ${stmt.returnType.displayName} != ${intr.returnType.displayName}",
                                )
                            }
                        }
                        if (stmt.destTempId != null) {
                            val declType = tempTypes[stmt.destTempId]
                            if (declType == null || !stmt.returnType.isAssignableTo(declType)) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-INTRINSIC-DEST",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "Intrinsic dest temp t_${stmt.destTempId} type mismatch with ${stmt.returnType.displayName}",
                                )
                            }
                            defT += stmt.destTempId
                        }
                    }
                }
            }

            when (val term = blk.terminator) {
                is IrTerminator.Goto -> Unit
                is IrTerminator.Branch -> {
                    checkAtom(term.condition, defT, defL, isReachable, bid, term.span)
                    if (term.condition.type !== IrType.BOOL) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-BRANCH-COND",
                            functionId = fn.id,
                            blockId = bid,
                            span = term.span,
                            message = "Branch condition must be Boolean, got ${term.condition.type.displayName}",
                        )
                    }
                }
                is IrTerminator.Return -> {
                    if (fn.returnType === IrType.UNIT || fn.returnType === IrType.VOID) {
                        if (term.value != null && term.value.type !== IrType.UNIT) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-RETURN-UNIT",
                                functionId = fn.id,
                                blockId = bid,
                                span = term.span,
                                message = "Unit function '${fn.id}' returned ${term.value.type.displayName}",
                            )
                        }
                    } else {
                        if (term.value == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-RETURN-MISSING",
                                functionId = fn.id,
                                blockId = bid,
                                span = term.span,
                                message = "Function '${fn.id}' must return ${fn.returnType.displayName}, got empty return",
                            )
                        } else {
                            checkAtom(term.value, defT, defL, isReachable, bid, term.span)
                            if (!term.value.type.isAssignableTo(fn.returnType)) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-RETURN-TYPE",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = term.span,
                                    message = "Function '${fn.id}' returns ${fn.returnType.displayName}, got ${term.value.type.displayName}",
                                )
                            }
                        }
                    }
                }
                is IrTerminator.Fault -> Unit
            }
        }
    }

    private fun verifyExpr(
        expr: IrExpr,
        defT: Set<Int>,
        defL: Set<Int>,
        checkDefiniteAssign: Boolean,
        blockId: Int,
        checkAtom: (IrAtom, Set<Int>, Set<Int>, Boolean, Int, SourceSpan) -> Unit,
        fnId: String,
        errors: MutableList<IrVerificationError>,
    ) {
        when (expr) {
            is IrExpr.Atom -> checkAtom(expr.atom, defT, defL, checkDefiniteAssign, blockId, expr.span)
            is IrExpr.Unary -> {
                checkAtom(expr.operand, defT, defL, checkDefiniteAssign, blockId, expr.span)
                val ok = when (expr.op) {
                    IrUnaryOp.NEG -> expr.operand.type.isSignedInt() && expr.type == expr.operand.type
                    IrUnaryOp.NOT -> expr.operand.type === IrType.BOOL && expr.type === IrType.BOOL
                    IrUnaryOp.BIT_INV -> expr.operand.type.isInteger() && expr.type == expr.operand.type
                }
                if (!ok) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-UNARY-TYPE",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "Invalid unary op ${expr.op} on ${expr.operand.type.displayName} -> ${expr.type.displayName}",
                    )
                }
            }
            is IrExpr.Binary -> {
                checkAtom(expr.left, defT, defL, checkDefiniteAssign, blockId, expr.span)
                checkAtom(expr.right, defT, defL, checkDefiniteAssign, blockId, expr.span)
                val lt = expr.left.type
                val rt = expr.right.type
                val ok = when (expr.op) {
                    IrBinaryOp.ADD, IrBinaryOp.SUB, IrBinaryOp.MUL, IrBinaryOp.DIV, IrBinaryOp.REM ->
                        lt.isInteger() && lt == rt && expr.type == lt
                    IrBinaryOp.EQ, IrBinaryOp.NE ->
                        lt.isScalarValue() && lt == rt && expr.type === IrType.BOOL
                    IrBinaryOp.LT, IrBinaryOp.LE, IrBinaryOp.GT, IrBinaryOp.GE ->
                        lt.isInteger() && lt == rt && expr.type === IrType.BOOL
                    IrBinaryOp.SHL, IrBinaryOp.SHR ->
                        lt.isInteger() && rt === IrType.I32 && expr.type == lt
                    IrBinaryOp.USHR ->
                        lt.isSignedInt() && rt === IrType.I32 && expr.type == lt
                    IrBinaryOp.BIT_AND, IrBinaryOp.BIT_OR, IrBinaryOp.BIT_XOR ->
                        (lt.isInteger() || lt === IrType.BOOL) && lt == rt && expr.type == lt
                }
                if (!ok) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-BINARY-TYPE",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "Invalid binary op ${expr.op} on (${lt.displayName}, ${rt.displayName}) -> ${expr.type.displayName}",
                    )
                }
            }
            is IrExpr.Cast -> {
                checkAtom(expr.operand, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (!expr.operand.type.isInteger() || !expr.targetType.isInteger()) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-CAST-TYPE",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "Invalid cast from ${expr.operand.type.displayName} to ${expr.targetType.displayName}",
                    )
                }
            }
            is IrExpr.ArrayLen -> {
                checkAtom(expr.array, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.array.type !is IrType.IntArray) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-ARRAYLEN",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "ArrayLen operand must be IntArray, got ${expr.array.type.displayName}",
                    )
                }
            }
            is IrExpr.ArrayGet -> {
                checkAtom(expr.array, defT, defL, checkDefiniteAssign, blockId, expr.span)
                checkAtom(expr.index, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.array.type !is IrType.IntArray || expr.index.type !== IrType.I32) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-ARRAYGET",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "ArrayGet requires (IntArray, Int), got (${expr.array.type.displayName}, ${expr.index.type.displayName})",
                    )
                }
            }
        }
    }

    private fun verifyAcyclicCallGraph(
        fnById: Map<String, IrFunction>,
        callEdges: Map<String, Set<String>>,
        errors: MutableList<IrVerificationError>,
    ) {
        val state = HashMap<String, Int>()
        val stack = ArrayList<String>()

        fun dfs(id: String) {
            when (state[id] ?: 0) {
                2 -> return
                1 -> {
                    val start = stack.indexOf(id)
                    val cycle = (stack.subList(start, stack.size) + id).joinToString(" -> ")
                    errors += IrVerificationError(
                        code = "KOTL-IRV-RECURSION",
                        functionId = id,
                        blockId = null,
                        span = fnById[id]?.span,
                        message = "Direct or mutual recursion is prohibited in Phase 5: $cycle",
                    )
                    return
                }
            }
            state[id] = 1
            stack.add(id)
            for (callee in callEdges[id].orEmpty()) {
                if (callee in fnById) {
                    dfs(callee)
                }
            }
            stack.removeAt(stack.lastIndex)
            state[id] = 2
        }

        for (id in fnById.keys) {
            if ((state[id] ?: 0) == 0) {
                dfs(id)
            }
        }
    }
}
