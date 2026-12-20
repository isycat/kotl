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
 * Computes the exact transitive reachable set of functions, globals, and intrinsics from the
 * designated entry function(s), pruning all unreachable user functions, pure unused globals,
 * unused imports, and unrelated libraries before IR verification and C emission.
 *
 * Globals with non-constant (potentially impure or faulting) initializers (`initFunctionId != null`)
 * in active modules are retained as initialization roots so observable initialization effects
 * can never be silently dropped.
 */
object ReachabilityPruner {

    fun prune(
        module: IrModule,
        entryFunctionIds: Set<String> = setOf(module.entryFunctionId),
    ): ReachabilityPruneResult {
        val fnById = module.functions.associateBy { it.id }
        val globalById = module.globals.associateBy { it.id }
        val intrinsicById = module.intrinsics.associateBy { it.id }

        val reachedFunctions = LinkedHashMap<String, String>() // id -> reason
        val reachedGlobals = LinkedHashMap<String, String>() // id -> reason
        val reachedIntrinsics = LinkedHashMap<String, String>() // id -> reason

        val worklist = ArrayDeque<String>()

        for (entryId in entryFunctionIds) {
            if (entryId in fnById && entryId !in reachedFunctions) {
                reachedFunctions[entryId] = "entry root"
                worklist.addLast(entryId)
            }
        }

        // H5: Retain any global in the active IR module whose initializer is non-constant/impure
        // so side effects or runtime faults during top-level initialization are never silently dropped.
        val activeModules = LinkedHashSet<String>()
        for (entryId in entryFunctionIds) {
            fnById[entryId]?.moduleId?.let { activeModules += it }
        }

        fun markGlobal(globalId: String, reason: String) {
            val g = globalById[globalId] ?: return
            if (globalId !in reachedGlobals) {
                reachedGlobals[globalId] = reason
                activeModules += g.moduleId
                val initFnId = g.initFunctionId
                if (initFnId != null && initFnId in fnById && initFnId !in reachedFunctions) {
                    reachedFunctions[initFnId] = "initializer of reachable global $globalId"
                    worklist.addLast(initFnId)
                }
            }
        }

        fun scanAtom(atom: IrAtom?, referrer: String) {
            if (atom is IrAtom.GlobalRef) {
                markGlobal(atom.globalId, "referenced by $referrer")
            }
        }

        fun scanExpr(expr: IrExpr, referrer: String) {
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
            }
        }

        fun enqueueImpureGlobalsInActiveModules() {
            for (g in module.globals) {
                if (g.id !in reachedGlobals && g.initFunctionId != null && g.moduleId in activeModules) {
                    markGlobal(g.id, "impure/non-constant initializer root in active module '${g.moduleId}'")
                }
            }
        }

        enqueueImpureGlobalsInActiveModules()

        while (worklist.isNotEmpty()) {
            val fnId = worklist.removeFirst()
            val fn = fnById.getValue(fnId)
            activeModules += fn.moduleId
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
                        is IrStmt.Call -> {
                            stmt.args.forEach { scanAtom(it, fnId) }
                            val target = stmt.targetFunctionId
                            if (target in fnById && target !in reachedFunctions) {
                                reachedFunctions[target] = "called by $fnId"
                                worklist.addLast(target)
                            }
                        }
                        is IrStmt.IntrinsicCall -> {
                            stmt.args.forEach { scanAtom(it, fnId) }
                            val intrId = stmt.intrinsicId
                            if (intrId in intrinsicById && intrId !in reachedIntrinsics) {
                                reachedIntrinsics[intrId] = "called by $fnId"
                            }
                        }
                    }
                }
                when (val term = block.terminator) {
                    is IrTerminator.Goto -> Unit
                    is IrTerminator.Branch -> scanAtom(term.condition, fnId)
                    is IrTerminator.Return -> scanAtom(term.value, fnId)
                    is IrTerminator.Fault -> Unit
                }
            }
            enqueueImpureGlobalsInActiveModules()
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

        val prunedModule = IrModule(
            entryFunctionId = module.entryFunctionId,
            functions = keptFunctions,
            globals = keptGlobals,
            intrinsics = keptIntrinsics,
            noFloat = module.noFloat,
            prePrunedSymbols = emptyList(),
        )

        return ReachabilityPruneResult(
            module = prunedModule,
            retainedSymbols = retained.sortedWith(compareBy<IrSymbolDecision> { it.kind.name }.thenBy { it.id }),
            prunedSymbols = pruned.sortedWith(compareBy<IrSymbolDecision> { it.kind.name }.thenBy { it.id }),
        )
    }
}
