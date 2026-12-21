package com.sunnychung.lib.multiplatform.kotlite.compiler

/**
 * Result of [ReachabilityPruner.prune], carrying the pruned [IrModule] alongside exact
 * retained and pruned symbol audit records.
 */
data class ReachabilityPruneResult(
    val module: IrModule,
    val retainedSymbols: List<IrSymbolDecision>,
    val prunedSymbols: List<IrSymbolDecision>,
)

/**
 * Computes the exact transitive reachable set of functions, globals, structs, string literals,
 * callback slots, and intrinsics from the designated entry function(s), pruning all unreachable
 * declarations before IR verification and C emission.
 */
object ReachabilityPruner {

    fun prune(
        module: IrModule,
        entryFunctionIds: Set<String> = setOf(module.entryFunctionId),
    ): ReachabilityPruneResult {
        val fnById = module.functions.associateBy { it.id }
        val globalById = module.globals.associateBy { it.id }
        val intrinsicById = module.intrinsics.associateBy { it.id }
        val structById = module.structs.associateBy { it.id }
        val callbackSlotById = module.callbackSlots.associateBy { it.slotId }

        val reachedFunctions = LinkedHashMap<String, String>() // id -> reason
        val reachedGlobals = LinkedHashMap<String, String>() // id -> reason
        val reachedIntrinsics = LinkedHashMap<String, String>() // id -> reason
        val reachedStructs = LinkedHashMap<String, String>() // id -> reason
        val reachedLiteralIds = LinkedHashSet<Int>()
        val reachedCallbackSlotIds = LinkedHashSet<String>()
        val registeredHandlerTagsBySlot = LinkedHashMap<String, MutableSet<Int>>()

        val worklist = ArrayDeque<String>()

        fun markFn(fnId: String, reason: String) {
            if (fnId in fnById && fnId !in reachedFunctions) {
                reachedFunctions[fnId] = reason
                worklist.addLast(fnId)
            }
        }

        fun markStruct(structId: String, reason: String) {
            val s = structById[structId] ?: return
            if (structId !in reachedStructs) {
                reachedStructs[structId] = reason
                val queue = ArrayDeque<IrType>()
                s.fields.forEach { queue.addLast(it.type) }
                while (queue.isNotEmpty()) {
                    when (val t = queue.removeFirst()) {
                        is IrType.StructVal -> markStruct(t.structId, "field of $structId")
                        is IrType.StructRef -> markStruct(t.structId, "field of $structId")
                        is IrType.Nullable -> queue.addLast(t.inner)
                        is IrType.MutCell -> queue.addLast(t.inner)
                        else -> Unit
                    }
                }
            }
        }

        fun scanType(type: IrType, reason: String) {
            when (type) {
                is IrType.StructVal -> markStruct(type.structId, reason)
                is IrType.StructRef -> markStruct(type.structId, reason)
                is IrType.Nullable -> scanType(type.inner, reason)
                is IrType.MutCell -> scanType(type.inner, reason)
                else -> Unit
            }
        }

        for (entryId in entryFunctionIds) {
            markFn(entryId, "entry root")
        }

        val impureGlobalsByModule = LinkedHashMap<String, MutableList<IrGlobal>>()
        for (g in module.globals) {
            if (g.initFunctionId != null) {
                impureGlobalsByModule.getOrPut(g.moduleId) { mutableListOf() }.add(g)
            }
        }
        val activeModules = LinkedHashSet<String>()

        lateinit var activateModule: (String) -> Unit

        fun markGlobal(globalId: String, reason: String) {
            val g = globalById[globalId] ?: return
            if (globalId !in reachedGlobals) {
                reachedGlobals[globalId] = reason
                activateModule(g.moduleId)
                scanType(g.type, "global $globalId")
                val constInit = g.constantInit
                if (constInit is IrAtom.ConstStr) reachedLiteralIds += constInit.literalId
                val initFnId = g.initFunctionId
                if (initFnId != null) {
                    markFn(initFnId, "initializer of reachable global $globalId")
                }
            }
        }

        activateModule = { modId: String ->
            if (activeModules.add(modId)) {
                val impure = impureGlobalsByModule[modId]
                if (impure != null) {
                    for (g in impure) {
                        if (g.id !in reachedGlobals) {
                            markGlobal(g.id, "impure/non-constant initializer root in active module '${g.moduleId}'")
                        }
                    }
                }
            }
        }

        for (entryId in entryFunctionIds) {
            fnById[entryId]?.moduleId?.let { activateModule(it) }
        }

        fun scanAtom(atom: IrAtom?, referrer: String) {
            if (atom == null) return
            scanType(atom.type, "atom in $referrer")
            when (atom) {
                is IrAtom.GlobalRef -> markGlobal(atom.globalId, "referenced by $referrer")
                is IrAtom.ConstStr -> reachedLiteralIds += atom.literalId
                else -> Unit
            }
        }

        fun scanExpr(expr: IrExpr, referrer: String) {
            scanType(expr.type, "expr in $referrer")
            when (expr) {
                is IrExpr.Atom -> scanAtom(expr.atom, referrer)
                is IrExpr.Unary -> scanAtom(expr.operand, referrer)
                is IrExpr.Binary -> {
                    scanAtom(expr.left, referrer)
                    scanAtom(expr.right, referrer)
                }
                is IrExpr.Cast -> scanAtom(expr.operand, referrer)
                is IrExpr.ArrayLen -> scanAtom(expr.array, referrer)
                is IrExpr.ArrayGet -> {
                    scanAtom(expr.array, referrer)
                    scanAtom(expr.index, referrer)
                }
                is IrExpr.WrapNullable -> scanAtom(expr.value, referrer)
                is IrExpr.IsNull -> scanAtom(expr.operand, referrer)
                is IrExpr.UnwrapNullable -> scanAtom(expr.operand, referrer)
                is IrExpr.FieldGet -> {
                    markStruct(expr.structId, "FieldGet in $referrer")
                    scanAtom(expr.target, referrer)
                }
                is IrExpr.ConstructStructVal -> {
                    markStruct(expr.structId, "ConstructStructVal in $referrer")
                    expr.fieldValues.forEach { scanAtom(it, referrer) }
                }
                is IrExpr.AddrOfLocal -> scanType(expr.innerType, "AddrOfLocal in $referrer")
                is IrExpr.LoadCell -> scanAtom(expr.cell, referrer)
                is IrExpr.StrUtf16Len -> scanAtom(expr.str, referrer)
                is IrExpr.StrByteLen -> scanAtom(expr.str, referrer)
                is IrExpr.StrEq -> {
                    scanAtom(expr.left, referrer)
                    scanAtom(expr.right, referrer)
                }
                is IrExpr.SliceView -> {
                    scanAtom(expr.array, referrer)
                    scanAtom(expr.length, referrer)
                }
            }
        }

        while (worklist.isNotEmpty()) {
            val fnId = worklist.removeFirst()
            val fn = fnById.getValue(fnId)
            activateModule(fn.moduleId)
            scanType(fn.returnType, "return of $fnId")
            fn.params.forEach { scanType(it.type, "param of $fnId") }
            fn.locals.forEach { scanType(it.type, "local of $fnId") }
            fn.temps.forEach { scanType(it.type, "temp of $fnId") }
            fn.structSlots.forEach { markStruct(it.structId, "struct slot of $fnId") }

            for (block in fn.blocks) {
                for (stmt in block.statements) {
                    when (stmt) {
                        is IrStmt.EvalTemp -> scanExpr(stmt.expr, fnId)
                        is IrStmt.AssignTemp -> scanAtom(stmt.value, fnId)
                        is IrStmt.StoreLocal -> scanAtom(stmt.value, fnId)
                        is IrStmt.StoreGlobal -> {
                            markGlobal(stmt.globalId, "written by $fnId")
                            scanAtom(stmt.value, fnId)
                        }
                        is IrStmt.AllocIntArray -> Unit
                        is IrStmt.ArraySet -> {
                            scanAtom(stmt.array, fnId)
                            scanAtom(stmt.index, fnId)
                            scanAtom(stmt.value, fnId)
                        }
                        is IrStmt.AllocStruct -> {
                            markStruct(stmt.structId, "AllocStruct in $fnId")
                            stmt.fieldValues.forEach { scanAtom(it, fnId) }
                        }
                        is IrStmt.FieldSet -> {
                            markStruct(stmt.structId, "FieldSet in $fnId")
                            scanAtom(stmt.target, fnId)
                            scanAtom(stmt.value, fnId)
                        }
                        is IrStmt.StoreCell -> {
                            scanAtom(stmt.cell, fnId)
                            scanAtom(stmt.value, fnId)
                        }
                        is IrStmt.FormatString -> {
                            stmt.parts.forEach { scanAtom(it, fnId) }
                        }
                        is IrStmt.RegisterCallback -> {
                            reachedCallbackSlotIds += stmt.slotId
                            registeredHandlerTagsBySlot.getOrPut(stmt.slotId) { LinkedHashSet() }.add(stmt.handlerTag)
                            stmt.capturedAtoms.forEach { scanAtom(it, fnId) }
                            markFn(stmt.handlerFunctionId, "registered callback for slot '${stmt.slotId}' by $fnId")
                        }
                        is IrStmt.DispatchCallback -> {
                            // L5: Only handlers registered via reachable RegisterCallback statements are reachable!
                            reachedCallbackSlotIds += stmt.slotId
                        }
                        is IrStmt.ClearCallback -> {
                            reachedCallbackSlotIds += stmt.slotId
                        }
                        is IrStmt.Call -> {
                            stmt.args.forEach { scanAtom(it, fnId) }
                            markFn(stmt.targetFunctionId, "called by $fnId")
                        }
                        is IrStmt.IntrinsicCall -> {
                            stmt.args.forEach { scanAtom(it, fnId) }
                            val intrId = stmt.intrinsicId
                            if (intrId in intrinsicById && intrId !in reachedIntrinsics) {
                                reachedIntrinsics[intrId] = "called by $fnId"
                            }
                        }
                        is IrStmt.EnterReclaimScope,
                        is IrStmt.ExitReclaimScope,
                        is IrStmt.EndBorrow,
                        -> Unit
                        is IrStmt.BeginBorrow -> scanAtom(stmt.target, fnId)
                        is IrStmt.SurrenderValue -> scanAtom(stmt.target, fnId)
                    }
                }
                when (val term = block.terminator) {
                    is IrTerminator.Goto -> Unit
                    is IrTerminator.Branch -> scanAtom(term.condition, fnId)
                    is IrTerminator.Return -> scanAtom(term.value, fnId)
                    is IrTerminator.Fault -> Unit
                    is IrTerminator.Switch -> scanAtom(term.subject, fnId)
                }
            }
        }

        val entryDesc = entryFunctionIds.sorted().joinToString(", ")
        val retained = mutableListOf<IrSymbolDecision>()
        val pruned = mutableListOf<IrSymbolDecision>()
        pruned.addAll(module.prePrunedSymbols)

        val keptFunctions = mutableListOf<IrFunction>()
        for (fn in module.functions) {
            val reason = reachedFunctions[fn.id]
            if (reason != null) {
                keptFunctions += fn
                retained += IrSymbolDecision(
                    kind = IrSymbolKind.FUNCTION,
                    id = fn.id,
                    kotlinName = fn.kotlinName,
                    moduleId = fn.moduleId,
                    retained = true,
                    reason = reason,
                )
            } else {
                pruned += IrSymbolDecision(
                    kind = IrSymbolKind.FUNCTION,
                    id = fn.id,
                    kotlinName = fn.kotlinName,
                    moduleId = fn.moduleId,
                    retained = false,
                    reason = "unreachable from entry [$entryDesc]",
                )
            }
        }

        val keptGlobals = mutableListOf<IrGlobal>()
        for (g in module.globals) {
            val reason = reachedGlobals[g.id]
            if (reason != null) {
                keptGlobals += g
                retained += IrSymbolDecision(
                    kind = IrSymbolKind.GLOBAL,
                    id = g.id,
                    kotlinName = g.kotlinName,
                    moduleId = g.moduleId,
                    retained = true,
                    reason = reason,
                )
            } else {
                pruned += IrSymbolDecision(
                    kind = IrSymbolKind.GLOBAL,
                    id = g.id,
                    kotlinName = g.kotlinName,
                    moduleId = g.moduleId,
                    retained = false,
                    reason = "unreachable from entry [$entryDesc]",
                )
            }
        }

        val keptStructs = mutableListOf<IrStructDef>()
        for (s in module.structs) {
            val reason = reachedStructs[s.id]
            if (reason != null) {
                keptStructs += s
                retained += IrSymbolDecision(
                    kind = IrSymbolKind.CLASS,
                    id = s.id,
                    kotlinName = s.kotlinName,
                    moduleId = s.moduleId,
                    retained = true,
                    reason = reason,
                )
            } else {
                pruned += IrSymbolDecision(
                    kind = IrSymbolKind.CLASS,
                    id = s.id,
                    kotlinName = s.kotlinName,
                    moduleId = s.moduleId,
                    retained = false,
                    reason = "unreachable struct from entry [$entryDesc]",
                )
            }
        }

        val keptIntrinsics = mutableListOf<IntrinsicContract>()
        for (intr in module.intrinsics) {
            val reason = reachedIntrinsics[intr.id]
            if (reason != null) {
                keptIntrinsics += intr
                retained += IrSymbolDecision(
                    kind = IrSymbolKind.INTRINSIC,
                    id = intr.id,
                    kotlinName = intr.kotlinName,
                    moduleId = "<intrinsic>",
                    retained = true,
                    reason = reason,
                )
            } else {
                pruned += IrSymbolDecision(
                    kind = IrSymbolKind.INTRINSIC,
                    id = intr.id,
                    kotlinName = intr.kotlinName,
                    moduleId = "<intrinsic>",
                    retained = false,
                    reason = "unused intrinsic",
                )
            }
        }

        val keptLiterals = module.stringLiterals.filter { it.id in reachedLiteralIds }
        val keptFnIds = keptFunctions.mapTo(HashSet()) { it.id }
        val keptCallbackSlots = module.callbackSlots
            .filter { it.slotId in reachedCallbackSlotIds }
            .map { slot ->
                val regTags = registeredHandlerTagsBySlot[slot.slotId].orEmpty()
                slot.copy(handlers = slot.handlers.filter { it.handlerFunctionId in keptFnIds && it.tag in regTags })
            }
        val keptCallerSlotIds = module.callerSlotFunctionIds.filterTo(LinkedHashSet()) { it in keptFnIds }

        val prunedModule = IrModule(
            entryFunctionId = module.entryFunctionId,
            functions = keptFunctions,
            globals = keptGlobals,
            intrinsics = keptIntrinsics,
            noFloat = module.noFloat,
            prePrunedSymbols = emptyList(),
            structs = keptStructs,
            stringLiterals = keptLiterals,
            callbackSlots = keptCallbackSlots,
            callerSlotFunctionIds = keptCallerSlotIds,
        )

        return ReachabilityPruneResult(
            module = prunedModule,
            retainedSymbols = retained.sortedWith(compareBy<IrSymbolDecision> { it.kind.name }.thenBy { it.id }),
            prunedSymbols = pruned.sortedWith(compareBy<IrSymbolDecision> { it.kind.name }.thenBy { it.id }),
        )
    }
}
