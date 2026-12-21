package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import java.util.BitSet

/**
 * Independent structural, type, definite-assignment, array-bounds, array-immutability,
 * struct/nullable/string/cell/callback/caller-slot, entry-signature, and call-graph verifier
 * over [IrModule]. Fails closed with [IrVerificationException] on any violated invariant.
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

        val structById = LinkedHashMap<String, IrStructDef>()
        for (s in module.structs) {
            if (s.id in structById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-STRUCT",
                    functionId = null,
                    blockId = null,
                    span = s.span,
                    message = "Duplicate IR struct id '${s.id}'",
                )
            } else {
                structById[s.id] = s
                s.fields.forEachIndexed { idx, f ->
                    if (f.index != idx) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-FIELD-INDEX",
                            functionId = null,
                            blockId = null,
                            span = f.span,
                            message = "Struct '${s.id}' field '${f.name}' has non-contiguous index ${f.index} (expected $idx)",
                        )
                    }
                }
            }
        }

        val literalById = LinkedHashMap<Int, IrStringLiteral>()
        for (lit in module.stringLiterals) {
            if (lit.id in literalById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-STRLIT",
                    functionId = null,
                    blockId = null,
                    span = null,
                    message = "Duplicate string literal id ${lit.id}",
                )
            } else {
                literalById[lit.id] = lit
            }
        }

        val callbackSlotById = LinkedHashMap<String, IrCallbackSlot>()
        for (slot in module.callbackSlots) {
            if (slot.slotId in callbackSlotById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-DUP-CALLBACK-SLOT",
                    functionId = null,
                    blockId = null,
                    span = slot.span,
                    message = "Duplicate callback slot '${slot.slotId}'",
                )
            } else {
                callbackSlotById[slot.slotId] = slot
                for (h in slot.handlers) {
                    if (h.handlerFunctionId !in fnById) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-MISSING-CALLBACK-FN",
                            functionId = null,
                            blockId = null,
                            span = h.span,
                            message = "Callback slot '${slot.slotId}' references missing handler '${h.handlerFunctionId}'",
                        )
                    }
                }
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
            if (!isAllowedGlobalType(g.type)) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-GLOBAL-TYPE",
                    functionId = null,
                    blockId = null,
                    span = g.span,
                    message = "Global '${g.id}' has unsupported global type ${g.type.displayName}",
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
                        message = "Global '${g.id}' constantInit must be a literal constant atom, got $constInit",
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

        // Strictly verify entry function presence, unique isEntry flag, and zero parameters.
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
                    message = "Entry function '${entryFn.id}' must take 0 parameters, got ${entryFn.params.size}",
                )
            }
        }

        val callEdges = LinkedHashMap<String, MutableSet<String>>()
        for (fn in module.functions) {
            callEdges[fn.id] = LinkedHashSet()
            verifyFunction(
                fn = fn,
                module = module,
                fnById = fnById,
                globalById = globalById,
                intrinsicById = intrinsicById,
                structById = structById,
                literalById = literalById,
                callbackSlotById = callbackSlotById,
                maxStaticArrayLength = maxStaticArrayLength,
                calleesOut = callEdges.getValue(fn.id),
                errors = errors,
            )
        }

        verifyAcyclicCallGraph(fnById, callEdges, errors)

        if (errors.isNotEmpty()) {
            throw IrVerificationException(errors)
        }
    }

    private fun isAllowedGlobalType(type: IrType): Boolean = when (type) {
        IrType.I32, IrType.I64, IrType.U32, IrType.U64, IrType.BOOL -> true
        is IrType.StrView -> true
        is IrType.StructVal -> true
        is IrType.Nullable -> isAllowedGlobalType(type.inner)
        else -> false
    }

    private fun isConstantLiteralAtom(atom: IrAtom): Boolean = when (atom) {
        is IrAtom.ConstI32,
        is IrAtom.ConstI64,
        is IrAtom.ConstU32,
        is IrAtom.ConstU64,
        is IrAtom.ConstBool,
        is IrAtom.ConstNull,
        is IrAtom.ConstStr,
        -> true
        else -> false
    }

    private fun verifyFunction(
        fn: IrFunction,
        module: IrModule,
        fnById: Map<String, IrFunction>,
        globalById: Map<String, IrGlobal>,
        intrinsicById: Map<String, IntrinsicContract>,
        structById: Map<String, IrStructDef>,
        literalById: Map<Int, IrStringLiteral>,
        callbackSlotById: Map<String, IrCallbackSlot>,
        maxStaticArrayLength: Int,
        calleesOut: MutableSet<String>,
        errors: MutableList<IrVerificationError>,
    ) {
        val isCallerSlotFn = fn.id in module.callerSlotFunctionIds || fn.callerSlotReturn != null
        val retType = fn.returnType
        if (retType is IrType.IntArray && !isCallerSlotFn) {
            errors += IrVerificationError(
                code = "KOTL-IRV-ARRAY-RETURN",
                functionId = fn.id,
                blockId = null,
                span = fn.span,
                message = "Returning IntArray from '${fn.id}' without verified CALLER_SLOT contract is prohibited (stack storage would escape)",
            )
        }
        if (retType is IrType.StructRef && !isCallerSlotFn) {
            errors += IrVerificationError(
                code = "KOTL-IRV-STRUCTREF-RETURN",
                functionId = fn.id,
                blockId = null,
                span = fn.span,
                message = "Returning StructRef from '${fn.id}' without verified CALLER_SLOT contract is prohibited (stack storage would escape)",
            )
        }
        // L4: Enforce Nullable(IntArray) and Nullable(StructRef) return rules (CALLER_SLOT cannot carry nullable pointers)
        if (retType is IrType.Nullable) {
            var inner: IrType = retType.inner
            while (inner is IrType.Nullable) inner = inner.inner
            if (inner is IrType.IntArray) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-ARRAY-RETURN",
                    functionId = fn.id,
                    blockId = null,
                    span = fn.span,
                    message = "Returning nullable IntArray? from '${fn.id}' is prohibited (stack storage cannot safely escape via nullable slice)",
                )
            } else if (inner is IrType.StructRef) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-STRUCTREF-RETURN",
                    functionId = fn.id,
                    blockId = null,
                    span = fn.span,
                    message = "Returning nullable StructRef '${inner.structId}?' from '${fn.id}' is prohibited (stack storage cannot safely escape via nullable pointer)",
                )
            }
        }
        when (val csr = fn.callerSlotReturn) {
            is IrCallerSlotReturn.IntArraySlot -> if (retType !is IrType.IntArray) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-CALLER-SLOT-TYPE",
                    functionId = fn.id,
                    blockId = null,
                    span = fn.span,
                    message = "CALLER_SLOT IntArraySlot on '${fn.id}' requires IntArray return type, got ${retType.displayName}",
                )
            }
            is IrCallerSlotReturn.StructSlot -> if (retType != IrType.StructRef(csr.structId)) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-CALLER-SLOT-TYPE",
                    functionId = fn.id,
                    blockId = null,
                    span = fn.span,
                    message = "CALLER_SLOT StructSlot('${csr.structId}') on '${fn.id}' requires StructRef return type, got ${retType.displayName}",
                )
            }
            null -> Unit
        }

        // Verify contiguous, duplicate-free declaration indices.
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
            if (l.type is IrType.IntArray && l.isMutable) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-ARRAY-MUTABLE-LOCAL",
                    functionId = fn.id,
                    blockId = null,
                    span = l.span,
                    message = "Mutable IntArray local '${l.name}' is prohibited",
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
        fn.structSlots.forEachIndexed { idx, slot ->
            if (slot.slotId != idx) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-STRUCT-SLOT-INDEX",
                    functionId = fn.id,
                    blockId = null,
                    span = slot.span,
                    message = "Struct slot ${slot.slotId} has non-contiguous id (expected $idx)",
                )
            }
            if (slot.structId !in structById) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-UNKNOWN-STRUCT",
                    functionId = fn.id,
                    blockId = null,
                    span = slot.span,
                    message = "Struct slot ${slot.slotId} references unknown struct '${slot.structId}'",
                )
            }
        }
        fn.byteBufSlots.forEachIndexed { idx, slot ->
            if (slot.slotId != idx) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-BYTEBUF-SLOT-INDEX",
                    functionId = fn.id,
                    blockId = null,
                    span = slot.span,
                    message = "ByteBuf slot ${slot.slotId} has non-contiguous id (expected $idx)",
                )
            }
            if (slot.capacityBytes < 0) {
                errors += IrVerificationError(
                    code = "KOTL-IRV-BYTEBUF-BOUNDS",
                    functionId = fn.id,
                    blockId = null,
                    span = slot.span,
                    message = "ByteBuf slot ${slot.slotId} has negative capacity ${slot.capacityBytes}",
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
        val structSlotById = fn.structSlots.associateBy { it.slotId }
        val byteBufSlotById = fn.byteBufSlots.associateBy { it.slotId }

        // Verify no IntArray local is written more than once statically.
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

        val numTemps = fn.temps.size
        val numLocals = fn.locals.size
        val tempsContiguous = fn.temps.indices.all { fn.temps[it].id == it }
        val localsContiguous = fn.locals.indices.all { fn.locals[it].id == it }
        val tempBitIndex: (Int) -> Int = if (tempsContiguous) {
            { id: Int -> if (id in 0 until numTemps) id else -1 }
        } else {
            val m = HashMap<Int, Int>(numTemps * 2)
            fn.temps.forEachIndexed { idx, t -> m[t.id] = idx };
            { id: Int -> m[id] ?: -1 }
        }
        val localBitIndex: (Int) -> Int = if (localsContiguous) {
            { id: Int -> if (id in 0 until numLocals) id else -1 }
        } else {
            val m = HashMap<Int, Int>(numLocals * 2)
            fn.locals.forEachIndexed { idx, l -> m[l.id] = idx };
            { id: Int -> m[id] ?: -1 }
        }

        fun markTempDef(bs: BitSet, tempId: Int) {
            val bi = tempBitIndex(tempId)
            if (bi >= 0) bs.set(bi)
        }

        fun markLocalDef(bs: BitSet, localId: Int) {
            val bi = localBitIndex(localId)
            if (bi >= 0) bs.set(bi)
        }

        fun checkAtom(
            atom: IrAtom,
            definedTemps: BitSet,
            definedLocals: BitSet,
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
                is IrAtom.ConstNull,
                -> Unit
                is IrAtom.ConstStr -> {
                    val lit = literalById[atom.literalId]
                    if (lit == null) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-UNDECLARED-STRLIT",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "Reference to undeclared string literal #${atom.literalId}",
                        )
                    } else if (lit.utf8Bytes.size != atom.byteLen) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-STRLIT-LEN",
                            functionId = fn.id,
                            blockId = blockId,
                            span = span,
                            message = "ConstStr #${atom.literalId} byteLen ${atom.byteLen} != ${lit.utf8Bytes.size}",
                        )
                    }
                }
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
                        if (declared != atom.type) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-TEMP-TYPE",
                                functionId = fn.id,
                                blockId = blockId,
                                span = span,
                                message = "Temp t_${atom.tempId} declared as ${declared.displayName} but referenced as ${atom.type.displayName}",
                            )
                        }
                        val bi = tempBitIndex(atom.tempId)
                        if (checkDefiniteAssign && (bi < 0 || !definedTemps.get(bi))) {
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
                        val bi = localBitIndex(atom.localId)
                        if (checkDefiniteAssign && (bi < 0 || !definedLocals.get(bi))) {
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

        // Compute reachable blocks, predecessors, and successors from entry block.
        val entryId = fn.blocks.first().id
        val reachable = LinkedHashSet<Int>()
        val predecessors = LinkedHashMap<Int, MutableSet<Int>>()
        val successors = LinkedHashMap<Int, MutableSet<Int>>()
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
            predecessors.getOrPut(to) { LinkedHashSet() }.add(from)
            successors.getOrPut(from) { LinkedHashSet() }.add(to)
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
                is IrTerminator.Switch -> {
                    for ((_, target) in term.cases) {
                        addEdge(bid, target, term.span)
                    }
                    addEdge(bid, term.defaultBlockId, term.span)
                }
                is IrTerminator.Return, is IrTerminator.Fault -> Unit
            }
        }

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

        // Compute RPO order on reachable blocks for fast BitSet definite-assignment dataflow.
        val postOrder = ArrayList<Int>(reachable.size)
        val dfsVisited = HashSet<Int>(reachable.size * 2)
        val dfsStack = ArrayList<Pair<Int, Iterator<Int>>>()
        dfsVisited.add(entryId)
        dfsStack.add(entryId to successors[entryId].orEmpty().iterator())
        while (dfsStack.isNotEmpty()) {
            val top = dfsStack[dfsStack.lastIndex]
            if (top.second.hasNext()) {
                val nxt = top.second.next()
                if (dfsVisited.add(nxt)) {
                    dfsStack.add(nxt to successors[nxt].orEmpty().iterator())
                }
            } else {
                dfsStack.removeAt(dfsStack.lastIndex)
                postOrder.add(top.first)
            }
        }
        val rpo = postOrder.asReversed()
        val nReach = rpo.size
        val rpoIndex = HashMap<Int, Int>(nReach * 2)
        for (i in 0 until nReach) {
            rpoIndex[rpo[i]] = i
        }
        val predIdx = Array(nReach) { i ->
            val ps = predecessors[rpo[i]].orEmpty()
            val arr = IntArray(ps.size)
            var k = 0
            for (p in ps) {
                val pi = rpoIndex[p]
                if (pi != null) arr[k++] = pi
            }
            if (k == arr.size) arr else arr.copyOf(k)
        }
        val succIdx = Array(nReach) { i ->
            val ss = successors[rpo[i]].orEmpty()
            val arr = IntArray(ss.size)
            var k = 0
            for (s in ss) {
                val si = rpoIndex[s]
                if (si != null) arr[k++] = si
            }
            if (k == arr.size) arr else arr.copyOf(k)
        }

        // Precompute per-block gen BitSets once.
        val genT = Array(nReach) { BitSet(numTemps) }
        val genL = Array(nReach) { BitSet(numLocals) }
        for (i in 0 until nReach) {
            val gT = genT[i]
            val gL = genL[i]
            for (stmt in blockById.getValue(rpo[i]).statements) {
                when (stmt) {
                    is IrStmt.EvalTemp -> markTempDef(gT, stmt.tempId)
                    is IrStmt.AssignTemp -> markTempDef(gT, stmt.tempId)
                    is IrStmt.StoreLocal -> markLocalDef(gL, stmt.localId)
                    is IrStmt.AllocIntArray -> markTempDef(gT, stmt.destTempId)
                    is IrStmt.AllocStruct -> markTempDef(gT, stmt.destTempId)
                    is IrStmt.FormatString -> markTempDef(gT, stmt.destTempId)
                    is IrStmt.Call -> stmt.destTempId?.let { markTempDef(gT, it) }
                    is IrStmt.IntrinsicCall -> stmt.destTempId?.let { markTempDef(gT, it) }
                    is IrStmt.StoreGlobal,
                    is IrStmt.ArraySet,
                    is IrStmt.FieldSet,
                    is IrStmt.StoreCell,
                    is IrStmt.RegisterCallback,
                    is IrStmt.DispatchCallback,
                    is IrStmt.ClearCallback,
                    is IrStmt.EnterReclaimScope,
                    is IrStmt.ExitReclaimScope,
                    is IrStmt.BeginBorrow,
                    is IrStmt.EndBorrow,
                    is IrStmt.SurrenderValue,
                    -> Unit
                }
            }
        }

        // Forward definite-assignment BitSet dataflow in RPO with dirty worklist.
        val allT = BitSet(numTemps).apply { set(0, numTemps) }
        val allL = BitSet(numLocals).apply { set(0, numLocals) }
        val inT = Array(nReach) { BitSet(numTemps) }
        val inL = Array(nReach) { BitSet(numLocals) }
        val outT = Array(nReach) { allT.clone() as BitSet }
        val outL = Array(nReach) { allL.clone() as BitSet }
        val tmpT = BitSet(numTemps)
        val tmpL = BitSet(numLocals)
        val dirty = BooleanArray(nReach) { true }

        val maxIters = nReach * 4 + 16
        var anyDirty = true
        var iter = 0
        while (anyDirty && iter < maxIters) {
            anyDirty = false
            iter++
            for (i in 0 until nReach) {
                if (!dirty[i]) continue
                dirty[i] = false
                val curInT = inT[i]
                val curInL = inL[i]
                if (rpo[i] == entryId) {
                    curInT.clear()
                    curInL.clear()
                } else {
                    val ps = predIdx[i]
                    if (ps.isEmpty()) {
                        curInT.clear()
                        curInL.clear()
                    } else {
                        curInT.clear()
                        curInT.or(outT[ps[0]])
                        curInL.clear()
                        curInL.or(outL[ps[0]])
                        for (k in 1 until ps.size) {
                            curInT.and(outT[ps[k]])
                            curInL.and(outL[ps[k]])
                        }
                    }
                }
                tmpT.clear()
                tmpT.or(curInT)
                tmpT.or(genT[i])
                tmpL.clear()
                tmpL.or(curInL)
                tmpL.or(genL[i])
                if (tmpT != outT[i] || tmpL != outL[i]) {
                    outT[i].clear()
                    outT[i].or(tmpT)
                    outL[i].clear()
                    outL[i].or(tmpL)
                    for (s in succIdx[i]) {
                        dirty[s] = true
                        if (s <= i) anyDirty = true
                    }
                }
            }
        }
        if (anyDirty) {
            errors += IrVerificationError(
                code = "KOTL-IRV-DATAFLOW-DIVERGED",
                functionId = fn.id,
                blockId = null,
                span = fn.span,
                message = "Definite-assignment dataflow failed to converge within $maxIters iterations",
            )
        }

        // Verify statements and terminators across ALL blocks.
        for (blk in fn.blocks) {
            val bid = blk.id
            val rIdx = rpoIndex[bid]
            val isReachable = rIdx != null
            val defT = if (rIdx != null) (inT[rIdx].clone() as BitSet) else BitSet(numTemps)
            val defL = if (rIdx != null) (inL[rIdx].clone() as BitSet) else BitSet(numLocals)

            for (stmt in blk.statements) {
                when (stmt) {
                    is IrStmt.EvalTemp -> {
                        verifyExpr(stmt.expr, defT, defL, isReachable, bid, localById, localBitIndex, structById, ::checkAtom, fn.id, errors)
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
                        markTempDef(defT, stmt.tempId)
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
                        markTempDef(defT, stmt.tempId)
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
                        markLocalDef(defL, stmt.localId)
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
                        markTempDef(defT, stmt.destTempId)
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
                    is IrStmt.AllocStruct -> {
                        stmt.fieldValues.forEach { checkAtom(it, defT, defL, isReachable, bid, stmt.span) }
                        val slot = structSlotById[stmt.slotId]
                        val sdef = structById[stmt.structId]
                        if (slot == null || slot.structId != stmt.structId || sdef == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ALLOC-STRUCT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AllocStruct slot ${stmt.slotId} / struct '${stmt.structId}' undeclared or mismatched",
                            )
                        } else if (stmt.fieldValues.size != sdef.fields.size) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-STRUCT-ARITY",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AllocStruct '${stmt.structId}' expected ${sdef.fields.size} fields, got ${stmt.fieldValues.size}",
                            )
                        } else {
                            for (i in stmt.fieldValues.indices) {
                                if (!stmt.fieldValues[i].type.isAssignableTo(sdef.fields[i].type)) {
                                    errors += IrVerificationError(
                                        code = "KOTL-IRV-STRUCT-FIELD-TYPE",
                                        functionId = fn.id,
                                        blockId = bid,
                                        span = stmt.span,
                                        message = "AllocStruct '${stmt.structId}' field $i expected ${sdef.fields[i].type.displayName}, got ${stmt.fieldValues[i].type.displayName}",
                                    )
                                }
                            }
                        }
                        val declType = tempTypes[stmt.destTempId]
                        if (declType != IrType.StructRef(stmt.structId)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-ALLOC-STRUCT-DEST",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "AllocStruct dest t_${stmt.destTempId} must be StructRef(${stmt.structId}), got ${declType?.displayName}",
                            )
                        }
                        markTempDef(defT, stmt.destTempId)
                    }
                    is IrStmt.FieldSet -> {
                        checkAtom(stmt.target, defT, defL, isReachable, bid, stmt.span)
                        checkAtom(stmt.value, defT, defL, isReachable, bid, stmt.span)
                        val sdef = structById[stmt.structId]
                        val field = sdef?.fields?.getOrNull(stmt.fieldIndex)
                        if (sdef == null || field == null || stmt.target.type != IrType.StructRef(stmt.structId)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-FIELDSET",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "FieldSet invalid struct '${stmt.structId}' field #${stmt.fieldIndex} on ${stmt.target.type.displayName}",
                            )
                        } else if (!field.isMutable) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-FIELDSET-IMMUT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "FieldSet cannot mutate val field '${sdef.kotlinName}.${field.name}'",
                            )
                        } else if (!stmt.value.type.isAssignableTo(field.type)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-FIELDSET-TYPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "FieldSet '${sdef.kotlinName}.${field.name}' expected ${field.type.displayName}, got ${stmt.value.type.displayName}",
                            )
                        }
                    }
                    is IrStmt.StoreCell -> {
                        checkAtom(stmt.cell, defT, defL, isReachable, bid, stmt.span)
                        checkAtom(stmt.value, defT, defL, isReachable, bid, stmt.span)
                        val cellType = stmt.cell.type
                        if (cellType !is IrType.MutCell || !stmt.value.type.isAssignableTo(cellType.inner)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-STORECELL",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "StoreCell target ${cellType.displayName} incompatible with ${stmt.value.type.displayName}",
                            )
                        }
                    }
                    is IrStmt.FormatString -> {
                        stmt.parts.forEach { checkAtom(it, defT, defL, isReachable, bid, stmt.span) }
                        val slot = byteBufSlotById[stmt.slotId]
                        if (slot == null || slot.capacityBytes != stmt.capacityBytes) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-FMTSTR-SLOT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "FormatString slot ${stmt.slotId} capacity ${stmt.capacityBytes} mismatches declared ${slot?.capacityBytes}",
                            )
                        }
                        val declType = tempTypes[stmt.destTempId]
                        if (declType !is IrType.StrView) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-FMTSTR-DEST",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "FormatString dest t_${stmt.destTempId} must be StrView, got ${declType?.displayName}",
                            )
                        }
                        markTempDef(defT, stmt.destTempId)
                    }
                    is IrStmt.RegisterCallback -> {
                        stmt.capturedAtoms.forEach { checkAtom(it, defT, defL, isReachable, bid, stmt.span) }
                        val slot = callbackSlotById[stmt.slotId]
                        if (slot == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-CALLBACK-SLOT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "RegisterCallback targets undeclared slot '${stmt.slotId}'",
                            )
                        } else {
                            // L4: Validate handlerTag, handlerFunctionId match, and capture arity/types!
                            val handler = slot.handlers.firstOrNull { it.tag == stmt.handlerTag }
                            if (handler == null) {
                                errors += IrVerificationError(
                                    code = "KOTL-IRV-CALLBACK-TAG",
                                    functionId = fn.id,
                                    blockId = bid,
                                    span = stmt.span,
                                    message = "RegisterCallback references unknown handlerTag ${stmt.handlerTag} in slot '${stmt.slotId}'",
                                )
                            } else {
                                if (handler.handlerFunctionId != stmt.handlerFunctionId) {
                                    errors += IrVerificationError(
                                        code = "KOTL-IRV-CALLBACK-HANDLER-MISMATCH",
                                        functionId = fn.id,
                                        blockId = bid,
                                        span = stmt.span,
                                        message = "RegisterCallback tag ${stmt.handlerTag} targets '${stmt.handlerFunctionId}' but slot declares '${handler.handlerFunctionId}'",
                                    )
                                }
                                if (stmt.capturedAtoms.size != handler.capturedParamTypes.size) {
                                    errors += IrVerificationError(
                                        code = "KOTL-IRV-CALLBACK-ARITY",
                                        functionId = fn.id,
                                        blockId = bid,
                                        span = stmt.span,
                                        message = "RegisterCallback for slot '${stmt.slotId}' tag ${stmt.handlerTag} passed ${stmt.capturedAtoms.size} capture(s), expected ${handler.capturedParamTypes.size}",
                                    )
                                } else {
                                    for (ci in stmt.capturedAtoms.indices) {
                                        if (!stmt.capturedAtoms[ci].type.isAssignableTo(handler.capturedParamTypes[ci])) {
                                            errors += IrVerificationError(
                                                code = "KOTL-IRV-CALLBACK-CAPTYPE",
                                                functionId = fn.id,
                                                blockId = bid,
                                                span = stmt.span,
                                                message = "RegisterCallback capture #$ci expected ${handler.capturedParamTypes[ci].displayName}, got ${stmt.capturedAtoms[ci].type.displayName}",
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        val handlerFn = fnById[stmt.handlerFunctionId]
                        if (handlerFn == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-CALLBACK-FN",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "RegisterCallback references unresolved handler '${stmt.handlerFunctionId}'",
                            )
                        } else if (handlerFn.params.size != stmt.capturedAtoms.size) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-CALLBACK-ARITY",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "RegisterCallback handler '${handlerFn.id}' expects ${handlerFn.params.size} param(s), got ${stmt.capturedAtoms.size}",
                            )
                        } else {
                            for (ci in stmt.capturedAtoms.indices) {
                                if (!stmt.capturedAtoms[ci].type.isAssignableTo(handlerFn.params[ci].type)) {
                                    errors += IrVerificationError(
                                        code = "KOTL-IRV-CALLBACK-CAPTYPE",
                                        functionId = fn.id,
                                        blockId = bid,
                                        span = stmt.span,
                                        message = "RegisterCallback handler '${handlerFn.id}' param #$ci expected ${handlerFn.params[ci].type.displayName}, got ${stmt.capturedAtoms[ci].type.displayName}",
                                    )
                                }
                            }
                        }
                    }
                    is IrStmt.DispatchCallback -> {
                        val slot = callbackSlotById[stmt.slotId]
                        if (slot == null) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-CALLBACK-SLOT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "DispatchCallback targets undeclared slot '${stmt.slotId}'",
                            )
                        } else {
                            for (h in slot.handlers) {
                                if (h.handlerFunctionId in fnById) {
                                    calleesOut += h.handlerFunctionId
                                }
                            }
                        }
                    }
                    is IrStmt.ClearCallback -> {
                        if (stmt.slotId !in callbackSlotById) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-CALLBACK-SLOT",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "ClearCallback targets undeclared slot '${stmt.slotId}'",
                            )
                        }
                    }
                    is IrStmt.EnterReclaimScope -> {
                        if (stmt.scopeId < 0) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-XMM-SCOPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "EnterReclaimScope scopeId must be >= 0, got ${stmt.scopeId}",
                            )
                        }
                    }
                    is IrStmt.ExitReclaimScope -> {
                        if (stmt.scopeId < 0) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-XMM-SCOPE",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "ExitReclaimScope scopeId must be >= 0, got ${stmt.scopeId}",
                            )
                        }
                    }
                    is IrStmt.BeginBorrow -> {
                        if (stmt.borrowId < 0) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-XMM-BORROW",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "BeginBorrow borrowId must be >= 0, got ${stmt.borrowId}",
                            )
                        }
                        checkAtom(stmt.target, defT, defL, isReachable, bid, stmt.span)
                    }
                    is IrStmt.EndBorrow -> {
                        if (stmt.borrowId < 0) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-XMM-BORROW",
                                functionId = fn.id,
                                blockId = bid,
                                span = stmt.span,
                                message = "EndBorrow borrowId must be >= 0, got ${stmt.borrowId}",
                            )
                        }
                    }
                    is IrStmt.SurrenderValue -> {
                        checkAtom(stmt.target, defT, defL, isReachable, bid, stmt.span)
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
                            if (stmt.returnType != callee.returnType && !callee.returnType.isAssignableTo(stmt.returnType)) {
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
                            markTempDef(defT, stmt.destTempId)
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
                            markTempDef(defT, stmt.destTempId)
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
                is IrTerminator.Switch -> {
                    checkAtom(term.subject, defT, defL, isReachable, bid, term.span)
                    if (!term.subject.type.isInteger()) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-SWITCH-SUBJ",
                            functionId = fn.id,
                            blockId = bid,
                            span = term.span,
                            message = "Switch subject must be an integer type, got ${term.subject.type.displayName}",
                        )
                    }
                    val seenKeys = HashSet<Long>(term.cases.size * 2)
                    for ((k, _) in term.cases) {
                        if (!seenKeys.add(k)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-SWITCH-DUP-CASE",
                                functionId = fn.id,
                                blockId = bid,
                                span = term.span,
                                message = "Switch has duplicate case key $k",
                            )
                        }
                        val outOfRange = when (term.subject.type) {
                            IrType.I32 -> k < Int.MIN_VALUE.toLong() || k > Int.MAX_VALUE.toLong()
                            IrType.U32 -> k < 0L || k > 0xFFFF_FFFFL
                            else -> false
                        }
                        if (outOfRange) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-SWITCH-RANGE",
                                functionId = fn.id,
                                blockId = bid,
                                span = term.span,
                                message = "Switch case key $k out of range for ${term.subject.type.displayName}",
                            )
                        }
                    }
                }
            }
        }
    }

    private fun isDirectEqCompatible(lt: IrType, rt: IrType): Boolean = when {
        lt.isScalarValue() && lt == rt -> true
        lt is IrType.StructRef && lt == rt -> true
        lt is IrType.StructVal && lt == rt -> true
        lt is IrType.IntArray && rt is IrType.IntArray -> true
        lt is IrType.StrView && rt is IrType.StrView -> true
        lt is IrType.Nullable && rt is IrType.Nullable -> isDirectEqCompatible(lt.inner, rt.inner)
        else -> false
    }

    private fun verifyExpr(
        expr: IrExpr,
        defT: BitSet,
        defL: BitSet,
        checkDefiniteAssign: Boolean,
        blockId: Int,
        localById: Map<Int, IrLocal>,
        localBitIndex: (Int) -> Int,
        structById: Map<String, IrStructDef>,
        checkAtom: (IrAtom, BitSet, BitSet, Boolean, Int, SourceSpan) -> Unit,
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
                        isDirectEqCompatible(lt, rt) && expr.type === IrType.BOOL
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
            is IrExpr.WrapNullable -> {
                checkAtom(expr.value, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (!expr.value.type.isAssignableTo(expr.innerType)) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-WRAP-NULL",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "WrapNullable value ${expr.value.type.displayName} incompatible with ${expr.innerType.displayName}",
                    )
                }
            }
            is IrExpr.IsNull -> {
                checkAtom(expr.operand, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.operand.type !is IrType.Nullable) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-ISNULL",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "IsNull requires Nullable operand, got ${expr.operand.type.displayName}",
                    )
                }
            }
            is IrExpr.UnwrapNullable -> {
                checkAtom(expr.operand, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.operand.type !is IrType.Nullable) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-UNWRAP-NULL",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "UnwrapNullable requires Nullable operand, got ${expr.operand.type.displayName}",
                    )
                }
            }
            is IrExpr.FieldGet -> {
                checkAtom(expr.target, defT, defL, checkDefiniteAssign, blockId, expr.span)
                val sdef = structById[expr.structId]
                val field = sdef?.fields?.getOrNull(expr.fieldIndex)
                val validTarget = expr.target.type == IrType.StructVal(expr.structId) ||
                    expr.target.type == IrType.StructRef(expr.structId)
                if (sdef == null || field == null || !validTarget || !field.type.isAssignableTo(expr.type)) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-FIELDGET",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "Invalid FieldGet struct='${expr.structId}' idx=${expr.fieldIndex} target=${expr.target.type.displayName}",
                    )
                }
            }
            is IrExpr.ConstructStructVal -> {
                expr.fieldValues.forEach { checkAtom(it, defT, defL, checkDefiniteAssign, blockId, expr.span) }
                val sdef = structById[expr.structId]
                if (sdef == null || expr.fieldValues.size != sdef.fields.size) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-CONSTRUCT-STRUCT",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "Invalid ConstructStructVal '${expr.structId}' (${expr.fieldValues.size} args)",
                    )
                } else {
                    for (i in expr.fieldValues.indices) {
                        if (!expr.fieldValues[i].type.isAssignableTo(sdef.fields[i].type)) {
                            errors += IrVerificationError(
                                code = "KOTL-IRV-CONSTRUCT-FIELD-TYPE",
                                functionId = fnId,
                                blockId = blockId,
                                span = expr.span,
                                message = "ConstructStructVal '${expr.structId}' field $i expected ${sdef.fields[i].type.displayName}, got ${expr.fieldValues[i].type.displayName}",
                            )
                        }
                    }
                }
            }
            is IrExpr.AddrOfLocal -> {
                val local = localById[expr.localId]
                if (local == null || local.type != expr.innerType) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-ADDROF-LOCAL",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "AddrOfLocal lv_${expr.localId} undeclared or type mismatch with ${expr.innerType.displayName}",
                    )
                } else {
                    val bi = localBitIndex(expr.localId)
                    if (checkDefiniteAssign && (bi < 0 || !defL.get(bi))) {
                        errors += IrVerificationError(
                            code = "KOTL-IRV-UNDEF-LOCAL",
                            functionId = fnId,
                            blockId = blockId,
                            span = expr.span,
                            message = "AddrOfLocal takes address of local '${local.name}' (lv_${local.id}) before definite assignment",
                        )
                    }
                }
            }
            is IrExpr.LoadCell -> {
                checkAtom(expr.cell, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.cell.type !is IrType.MutCell) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-LOADCELL",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "LoadCell requires MutCell operand, got ${expr.cell.type.displayName}",
                    )
                }
            }
            is IrExpr.StrUtf16Len -> {
                checkAtom(expr.str, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.str.type !is IrType.StrView) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-STRLEN",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "StrUtf16Len requires StrView operand, got ${expr.str.type.displayName}",
                    )
                }
            }
            is IrExpr.StrByteLen -> {
                checkAtom(expr.str, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.str.type !is IrType.StrView) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-STRLEN",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "StrByteLen requires StrView operand, got ${expr.str.type.displayName}",
                    )
                }
            }
            is IrExpr.StrEq -> {
                checkAtom(expr.left, defT, defL, checkDefiniteAssign, blockId, expr.span)
                checkAtom(expr.right, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.left.type !is IrType.StrView || expr.right.type !is IrType.StrView) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-STREQ",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "StrEq requires (StrView, StrView), got (${expr.left.type.displayName}, ${expr.right.type.displayName})",
                    )
                }
            }
            is IrExpr.SliceView -> {
                checkAtom(expr.array, defT, defL, checkDefiniteAssign, blockId, expr.span)
                checkAtom(expr.length, defT, defL, checkDefiniteAssign, blockId, expr.span)
                if (expr.array.type !is IrType.IntArray || expr.length.type !== IrType.I32) {
                    errors += IrVerificationError(
                        code = "KOTL-IRV-SLICEVIEW",
                        functionId = fnId,
                        blockId = blockId,
                        span = expr.span,
                        message = "SliceView requires (IntArray, Int), got (${expr.array.type.displayName}, ${expr.length.type.displayName})",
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
                        message = "Direct or mutual recursion is prohibited: $cycle",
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
