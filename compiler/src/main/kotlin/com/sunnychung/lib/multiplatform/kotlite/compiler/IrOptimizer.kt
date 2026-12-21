package com.sunnychung.lib.multiplatform.kotlite.compiler

import java.nio.charset.StandardCharsets
import java.util.BitSet

/**
 * Deterministic, sound, semantics-preserving IR optimization pipeline for Kotl.
 *
 * Runs between [ReachabilityPruner] and [IrVerifier] in [KotlCompilerPipeline]:
 * 1. [constantFoldAndSimplify]: exact Kotlin two's-complement constant folding, algebraic
 *    identities, dead branch/switch folding, and direct-[IrStmt.AllocIntArray] `ArrayLen` folding
 *    (never folding [IrExpr.SliceView] lengths!).
 * 2. [copyAndTempProp]: global single-def propagation for constants/params/entry-defined immutables
 *    and intrablock copy propagation with precise write/call/cell invalidation.
 * 3. [checkElim]: dominator-based bounds-check elimination (`boundsChecked = false`), null-check
 *    elimination (`checked = false`), and full-overwrite zero-init elimination (`skipZeroInit = true`).
 * 4. [cfgCleanupAndDce]: trampoline threading, unreachable block removal, single-predecessor
 *    block merging, pure-statement DCE, and contiguous temp/local ID compaction.
 */
object IrOptimizer {

    fun optimize(module: IrModule): IrModule {
        val optimizedFns = module.functions.map { optimizeFunction(it, module) }
        return module.copy(functions = optimizedFns)
    }

    fun optimizeFunction(fn: IrFunction, module: IrModule): IrFunction {
        if (fn.blocks.isEmpty()) return fn
        var cur = fn
        for (round in 0 until 6) {
            val prev = cur
            cur = constantFoldAndSimplify(cur, module)
            cur = copyAndTempProp(cur)
            cur = cfgCleanupAndDce(cur)
            if (cur == prev) break
        }
        cur = checkElim(cur)
        cur = cfgCleanupAndDce(cur)
        return cur
    }

    // =========================================================================
    // Pass 1: Constant Folding, Algebraic Simplification & Dead-Branch Folding
    // =========================================================================
    private fun constantFoldAndSimplify(fn: IrFunction, module: IrModule): IrFunction {
        val literalById = module.stringLiterals.associateBy { it.id }
        val localById = fn.locals.associateBy { it.id }

        // Count definitions so we only inspect true single-def temps and immutable single-def locals.
        val tempDefCount = HashMap<Int, Int>(fn.temps.size * 2)
        val localWriteCount = HashMap<Int, Int>(fn.locals.size * 2)
        val singleDefExpr = HashMap<Int, IrExpr>()
        val singleDefAssign = HashMap<Int, IrAtom>()
        val directAllocLenByTemp = HashMap<Int, Int>()
        val directAllocLenByLocal = HashMap<Int, Int>()

        for (blk in fn.blocks) {
            for (stmt in blk.statements) {
                when (stmt) {
                    is IrStmt.EvalTemp -> {
                        tempDefCount[stmt.tempId] = (tempDefCount[stmt.tempId] ?: 0) + 1
                        singleDefExpr[stmt.tempId] = stmt.expr
                        if (stmt.expr is IrExpr.Atom) singleDefAssign[stmt.tempId] = stmt.expr.atom
                    }
                    is IrStmt.AssignTemp -> {
                        tempDefCount[stmt.tempId] = (tempDefCount[stmt.tempId] ?: 0) + 1
                        singleDefAssign[stmt.tempId] = stmt.value
                    }
                    is IrStmt.AllocIntArray -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        directAllocLenByTemp[stmt.destTempId] = stmt.length
                    }
                    is IrStmt.AllocStruct -> tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                    is IrStmt.FormatString -> tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                    is IrStmt.Call -> stmt.destTempId?.let { tempDefCount[it] = (tempDefCount[it] ?: 0) + 1 }
                    is IrStmt.IntrinsicCall -> stmt.destTempId?.let { tempDefCount[it] = (tempDefCount[it] ?: 0) + 1 }
                    is IrStmt.StoreLocal -> localWriteCount[stmt.localId] = (localWriteCount[stmt.localId] ?: 0) + 1
                    else -> Unit
                }
            }
        }
        // Remove multi-def entries from single-def maps.
        for ((tid, cnt) in tempDefCount) {
            if (cnt != 1) {
                singleDefExpr.remove(tid)
                singleDefAssign.remove(tid)
                directAllocLenByTemp.remove(tid)
            }
        }

        // Propagate direct AllocIntArray lengths through pure copies ONLY (NEVER SliceView!).
        var allocChanged = true
        while (allocChanged) {
            allocChanged = false
            for ((tid, src) in singleDefAssign) {
                if (tid in directAllocLenByTemp) continue
                val srcLen = when (src) {
                    is IrAtom.TempRef -> directAllocLenByTemp[src.tempId]
                    is IrAtom.LocalRef -> directAllocLenByLocal[src.localId]
                    else -> null
                }
                if (srcLen != null) {
                    directAllocLenByTemp[tid] = srcLen
                    allocChanged = true
                }
            }
            for (blk in fn.blocks) {
                for (stmt in blk.statements) {
                    if (stmt is IrStmt.StoreLocal && stmt.localId !in directAllocLenByLocal) {
                        val loc = localById[stmt.localId]
                        if (loc != null && !loc.isMutable && !loc.isCapturedCell && localWriteCount[loc.id] == 1) {
                            val srcLen = when (val v = stmt.value) {
                                is IrAtom.TempRef -> directAllocLenByTemp[v.tempId]
                                is IrAtom.LocalRef -> directAllocLenByLocal[v.localId]
                                else -> null
                            }
                            if (srcLen != null) {
                                directAllocLenByLocal[loc.id] = srcLen
                                allocChanged = true
                            }
                        }
                    }
                }
            }
        }

        val newBlocks = fn.blocks.map { blk ->
            // Track intrablock single-block pure unary NOT & WrapNullable defs for safe `!!b` and `Wrap->Unwrap`.
            val blkNotOf = HashMap<Int, IrAtom>()
            val blkWrapOf = HashMap<Int, IrAtom>()
            val blkMutatedLocals = HashSet<Int>()

            val newStmts = ArrayList<IrStmt>(blk.statements.size)
            for (stmt in blk.statements) {
                if (stmt is IrStmt.EvalTemp) {
                    val simplified = simplifyEvalTemp(
                        stmt = stmt,
                        directAllocLenByTemp = directAllocLenByTemp,
                        directAllocLenByLocal = directAllocLenByLocal,
                        singleDefExpr = singleDefExpr,
                        literalById = literalById,
                        blkNotOf = blkNotOf,
                        blkWrapOf = blkWrapOf,
                    )
                    newStmts += simplified
                    // Track same-block defs if the resulting statement is Unary(NOT) or WrapNullable
                    if (simplified is IrStmt.EvalTemp) {
                        when (val e = simplified.expr) {
                            is IrExpr.Unary -> if (e.op == IrUnaryOp.NOT && isSafeLocalFoldAtom(e.operand, localById, blkMutatedLocals)) {
                                blkNotOf[simplified.tempId] = e.operand
                            }
                            is IrExpr.WrapNullable -> if (isSafeLocalFoldAtom(e.value, localById, blkMutatedLocals)) {
                                blkWrapOf[simplified.tempId] = e.value
                            }
                            else -> Unit
                        }
                    }
                    // Invalidate any recorded entry referencing overwritten temp
                    blkNotOf.entries.removeIf { (k, v) -> k != stmt.tempId && v is IrAtom.TempRef && v.tempId == stmt.tempId }
                    blkWrapOf.entries.removeIf { (k, v) -> k != stmt.tempId && v is IrAtom.TempRef && v.tempId == stmt.tempId }
                } else {
                    newStmts += stmt
                    when (stmt) {
                        is IrStmt.StoreLocal -> {
                            blkMutatedLocals += stmt.localId
                            blkNotOf.entries.removeIf { (_, v) -> v is IrAtom.LocalRef && v.localId == stmt.localId }
                            blkWrapOf.entries.removeIf { (_, v) -> v is IrAtom.LocalRef && v.localId == stmt.localId }
                        }
                        is IrStmt.StoreGlobal -> {
                            blkNotOf.entries.removeIf { (_, v) -> v is IrAtom.GlobalRef && v.globalId == stmt.globalId }
                            blkWrapOf.entries.removeIf { (_, v) -> v is IrAtom.GlobalRef && v.globalId == stmt.globalId }
                        }
                        is IrStmt.StoreCell, is IrStmt.Call, is IrStmt.IntrinsicCall, is IrStmt.DispatchCallback -> {
                            blkNotOf.entries.removeIf { (_, v) -> v is IrAtom.GlobalRef || (v is IrAtom.LocalRef && localById[v.localId]?.isCapturedCell == true) }
                            blkWrapOf.entries.removeIf { (_, v) -> v is IrAtom.GlobalRef || (v is IrAtom.LocalRef && localById[v.localId]?.isCapturedCell == true) }
                        }
                        is IrStmt.AssignTemp -> {
                            blkNotOf.remove(stmt.tempId)
                            blkWrapOf.remove(stmt.tempId)
                            blkNotOf.entries.removeIf { (_, v) -> v is IrAtom.TempRef && v.tempId == stmt.tempId }
                            blkWrapOf.entries.removeIf { (_, v) -> v is IrAtom.TempRef && v.tempId == stmt.tempId }
                        }
                        else -> Unit
                    }
                }
            }

            val newTerm = simplifyTerminator(blk.terminator)
            blk.copy(statements = newStmts, terminator = newTerm)
        }

        return fn.copy(blocks = newBlocks)
    }

    private fun isSafeLocalFoldAtom(
        atom: IrAtom,
        localById: Map<Int, IrLocal>,
        blkMutatedLocals: Set<Int>,
    ): Boolean = when (atom) {
        is IrAtom.ConstI32,
        is IrAtom.ConstI64,
        is IrAtom.ConstU32,
        is IrAtom.ConstU64,
        is IrAtom.ConstBool,
        is IrAtom.ConstUnit,
        is IrAtom.ConstNull,
        is IrAtom.ConstStr,
        is IrAtom.ParamRef,
        is IrAtom.TempRef,
        -> true
        is IrAtom.LocalRef -> {
            val l = localById[atom.localId]
            l != null && !l.isCapturedCell && atom.localId !in blkMutatedLocals
        }
        is IrAtom.GlobalRef -> false
    }

    private fun simplifyEvalTemp(
        stmt: IrStmt.EvalTemp,
        directAllocLenByTemp: Map<Int, Int>,
        directAllocLenByLocal: Map<Int, Int>,
        singleDefExpr: Map<Int, IrExpr>,
        literalById: Map<Int, IrStringLiteral>,
        blkNotOf: Map<Int, IrAtom>,
        blkWrapOf: Map<Int, IrAtom>,
    ): IrStmt {
        val expr = stmt.expr
        val foldedAtom: IrAtom? = when (expr) {
            is IrExpr.Atom -> expr.atom
            is IrExpr.Unary -> foldUnary(expr, blkNotOf)
            is IrExpr.Binary -> {
                val folded = foldBinary(expr)
                if (folded != null) {
                    folded
                } else {
                    // Check binary -> unary rewrites (`x / -1` -> `NEG(x)`, `b == false` -> `NOT(b)`)
                    val rewrittenExpr = rewriteBinaryToUnary(expr)
                    if (rewrittenExpr != null) {
                        return stmt.copy(expr = rewrittenExpr)
                    }
                    null
                }
            }
            is IrExpr.Cast -> foldCast(expr)
            is IrExpr.ArrayLen -> {
                val len = when (val a = expr.array) {
                    is IrAtom.TempRef -> directAllocLenByTemp[a.tempId]
                    is IrAtom.LocalRef -> directAllocLenByLocal[a.localId]
                    else -> null
                }
                len?.let { IrAtom.ConstI32(it) }
            }
            is IrExpr.IsNull -> when (val op = expr.operand) {
                is IrAtom.ConstNull -> IrAtom.ConstBool(true)
                is IrAtom.TempRef -> if (singleDefExpr[op.tempId] is IrExpr.WrapNullable) IrAtom.ConstBool(false) else null
                else -> null
            }
            is IrExpr.UnwrapNullable -> {
                val op = expr.operand
                if (op is IrAtom.TempRef) {
                    val inner = blkWrapOf[op.tempId]
                    if (inner != null && inner.type.isAssignableTo(stmt.type)) inner else null
                } else {
                    null
                }
            }
            is IrExpr.StrByteLen -> {
                val s = expr.str
                if (s is IrAtom.ConstStr) IrAtom.ConstI32(s.byteLen) else null
            }
            is IrExpr.StrUtf16Len -> {
                val s = expr.str
                val lit = if (s is IrAtom.ConstStr) literalById[s.literalId] else null
                lit?.let { IrAtom.ConstI32(String(it.utf8Bytes.toByteArray(), StandardCharsets.UTF_8).length) }
            }
            is IrExpr.StrEq -> {
                val l = expr.left
                val r = expr.right
                if (l is IrAtom.ConstStr && r is IrAtom.ConstStr) {
                    val lit1 = literalById[l.literalId]
                    val lit2 = literalById[r.literalId]
                    if (lit1 != null && lit2 != null) {
                        val eq = lit1.utf8Bytes == lit2.utf8Bytes
                        IrAtom.ConstBool(if (expr.negate) !eq else eq)
                    } else null
                } else null
            }
            else -> null
        }

        if (foldedAtom != null && foldedAtom.type.isAssignableTo(stmt.type)) {
            return IrStmt.AssignTemp(stmt.tempId, stmt.type, foldedAtom, stmt.span)
        }
        return stmt
    }

    private fun foldUnary(expr: IrExpr.Unary, blkNotOf: Map<Int, IrAtom>): IrAtom? {
        val op = expr.operand
        return when (expr.op) {
            IrUnaryOp.NEG -> when (op) {
                is IrAtom.ConstI32 -> IrAtom.ConstI32(-op.value)
                is IrAtom.ConstI64 -> IrAtom.ConstI64(-op.value)
                else -> null
            }
            IrUnaryOp.NOT -> when (op) {
                is IrAtom.ConstBool -> IrAtom.ConstBool(!op.value)
                is IrAtom.TempRef -> blkNotOf[op.tempId]
                else -> null
            }
            IrUnaryOp.BIT_INV -> when (op) {
                is IrAtom.ConstI32 -> IrAtom.ConstI32(op.value.inv())
                is IrAtom.ConstI64 -> IrAtom.ConstI64(op.value.inv())
                is IrAtom.ConstU32 -> IrAtom.ConstU32(op.value.inv())
                is IrAtom.ConstU64 -> IrAtom.ConstU64(op.value.inv())
                else -> null
            }
        }
    }

    private fun rewriteBinaryToUnary(expr: IrExpr.Binary): IrExpr? {
        val l = expr.left
        val r = expr.right
        // Signed `x / -1` -> `NEG(x)` (exact Kotlin wrapping: INT_MIN / -1 == INT_MIN == -INT_MIN, zero fault!)
        if (expr.op == IrBinaryOp.DIV) {
            if (l.type === IrType.I32 && r is IrAtom.ConstI32 && r.value == -1) {
                return IrExpr.Unary(IrUnaryOp.NEG, l, IrType.I32, expr.span)
            }
            if (l.type === IrType.I64 && r is IrAtom.ConstI64 && r.value == -1L) {
                return IrExpr.Unary(IrUnaryOp.NEG, l, IrType.I64, expr.span)
            }
        }
        // Boolean comparisons with false/true
        if (l.type === IrType.BOOL && r.type === IrType.BOOL) {
            if (expr.op == IrBinaryOp.EQ) {
                if (r is IrAtom.ConstBool && !r.value) return IrExpr.Unary(IrUnaryOp.NOT, l, IrType.BOOL, expr.span)
                if (l is IrAtom.ConstBool && !l.value) return IrExpr.Unary(IrUnaryOp.NOT, r, IrType.BOOL, expr.span)
            } else if (expr.op == IrBinaryOp.NE) {
                if (r is IrAtom.ConstBool && r.value) return IrExpr.Unary(IrUnaryOp.NOT, l, IrType.BOOL, expr.span)
                if (l is IrAtom.ConstBool && l.value) return IrExpr.Unary(IrUnaryOp.NOT, r, IrType.BOOL, expr.span)
            }
        }
        return null
    }

    private fun foldBinary(expr: IrExpr.Binary): IrAtom? {
        val l = expr.left
        val r = expr.right

        // 1. Constant-constant exact Kotlin folding (NEVER fold div/rem by 0!)
        when {
            l is IrAtom.ConstI32 && r is IrAtom.ConstI32 -> {
                val a = l.value
                val b = r.value
                return when (expr.op) {
                    IrBinaryOp.ADD -> IrAtom.ConstI32(a + b)
                    IrBinaryOp.SUB -> IrAtom.ConstI32(a - b)
                    IrBinaryOp.MUL -> IrAtom.ConstI32(a * b)
                    IrBinaryOp.DIV -> if (b == 0) null else IrAtom.ConstI32(if (a == Int.MIN_VALUE && b == -1) Int.MIN_VALUE else a / b)
                    IrBinaryOp.REM -> if (b == 0) null else IrAtom.ConstI32(if (a == Int.MIN_VALUE && b == -1) 0 else a % b)
                    IrBinaryOp.EQ -> IrAtom.ConstBool(a == b)
                    IrBinaryOp.NE -> IrAtom.ConstBool(a != b)
                    IrBinaryOp.LT -> IrAtom.ConstBool(a < b)
                    IrBinaryOp.LE -> IrAtom.ConstBool(a <= b)
                    IrBinaryOp.GT -> IrAtom.ConstBool(a > b)
                    IrBinaryOp.GE -> IrAtom.ConstBool(a >= b)
                    IrBinaryOp.SHL -> IrAtom.ConstI32(a shl (b and 31))
                    IrBinaryOp.SHR -> IrAtom.ConstI32(a shr (b and 31))
                    IrBinaryOp.USHR -> IrAtom.ConstI32(a ushr (b and 31))
                    IrBinaryOp.BIT_AND -> IrAtom.ConstI32(a and b)
                    IrBinaryOp.BIT_OR -> IrAtom.ConstI32(a or b)
                    IrBinaryOp.BIT_XOR -> IrAtom.ConstI32(a xor b)
                }
            }
            l is IrAtom.ConstI64 && r is IrAtom.ConstI64 -> {
                val a = l.value
                val b = r.value
                return when (expr.op) {
                    IrBinaryOp.ADD -> IrAtom.ConstI64(a + b)
                    IrBinaryOp.SUB -> IrAtom.ConstI64(a - b)
                    IrBinaryOp.MUL -> IrAtom.ConstI64(a * b)
                    IrBinaryOp.DIV -> if (b == 0L) null else IrAtom.ConstI64(if (a == Long.MIN_VALUE && b == -1L) Long.MIN_VALUE else a / b)
                    IrBinaryOp.REM -> if (b == 0L) null else IrAtom.ConstI64(if (a == Long.MIN_VALUE && b == -1L) 0L else a % b)
                    IrBinaryOp.EQ -> IrAtom.ConstBool(a == b)
                    IrBinaryOp.NE -> IrAtom.ConstBool(a != b)
                    IrBinaryOp.LT -> IrAtom.ConstBool(a < b)
                    IrBinaryOp.LE -> IrAtom.ConstBool(a <= b)
                    IrBinaryOp.GT -> IrAtom.ConstBool(a > b)
                    IrBinaryOp.GE -> IrAtom.ConstBool(a >= b)
                    IrBinaryOp.BIT_AND -> IrAtom.ConstI64(a and b)
                    IrBinaryOp.BIT_OR -> IrAtom.ConstI64(a or b)
                    IrBinaryOp.BIT_XOR -> IrAtom.ConstI64(a xor b)
                    else -> null
                }
            }
            l is IrAtom.ConstI64 && r is IrAtom.ConstI32 -> {
                val a = l.value
                val s = r.value and 63
                return when (expr.op) {
                    IrBinaryOp.SHL -> IrAtom.ConstI64(a shl s)
                    IrBinaryOp.SHR -> IrAtom.ConstI64(a shr s)
                    IrBinaryOp.USHR -> IrAtom.ConstI64(a ushr s)
                    else -> null
                }
            }
            l is IrAtom.ConstU32 && r is IrAtom.ConstU32 -> {
                val a = l.value
                val b = r.value
                return when (expr.op) {
                    IrBinaryOp.ADD -> IrAtom.ConstU32(a + b)
                    IrBinaryOp.SUB -> IrAtom.ConstU32(a - b)
                    IrBinaryOp.MUL -> IrAtom.ConstU32(a * b)
                    IrBinaryOp.DIV -> if (b == 0u) null else IrAtom.ConstU32(a / b)
                    IrBinaryOp.REM -> if (b == 0u) null else IrAtom.ConstU32(a % b)
                    IrBinaryOp.EQ -> IrAtom.ConstBool(a == b)
                    IrBinaryOp.NE -> IrAtom.ConstBool(a != b)
                    IrBinaryOp.LT -> IrAtom.ConstBool(a < b)
                    IrBinaryOp.LE -> IrAtom.ConstBool(a <= b)
                    IrBinaryOp.GT -> IrAtom.ConstBool(a > b)
                    IrBinaryOp.GE -> IrAtom.ConstBool(a >= b)
                    IrBinaryOp.BIT_AND -> IrAtom.ConstU32(a and b)
                    IrBinaryOp.BIT_OR -> IrAtom.ConstU32(a or b)
                    IrBinaryOp.BIT_XOR -> IrAtom.ConstU32(a xor b)
                    else -> null
                }
            }
            l is IrAtom.ConstU32 && r is IrAtom.ConstI32 -> {
                val a = l.value
                val s = r.value and 31
                return when (expr.op) {
                    IrBinaryOp.SHL -> IrAtom.ConstU32(a shl s)
                    IrBinaryOp.SHR -> IrAtom.ConstU32(a shr s)
                    else -> null
                }
            }
            l is IrAtom.ConstU64 && r is IrAtom.ConstU64 -> {
                val a = l.value
                val b = r.value
                return when (expr.op) {
                    IrBinaryOp.ADD -> IrAtom.ConstU64(a + b)
                    IrBinaryOp.SUB -> IrAtom.ConstU64(a - b)
                    IrBinaryOp.MUL -> IrAtom.ConstU64(a * b)
                    IrBinaryOp.DIV -> if (b == 0uL) null else IrAtom.ConstU64(a / b)
                    IrBinaryOp.REM -> if (b == 0uL) null else IrAtom.ConstU64(a % b)
                    IrBinaryOp.EQ -> IrAtom.ConstBool(a == b)
                    IrBinaryOp.NE -> IrAtom.ConstBool(a != b)
                    IrBinaryOp.LT -> IrAtom.ConstBool(a < b)
                    IrBinaryOp.LE -> IrAtom.ConstBool(a <= b)
                    IrBinaryOp.GT -> IrAtom.ConstBool(a > b)
                    IrBinaryOp.GE -> IrAtom.ConstBool(a >= b)
                    IrBinaryOp.BIT_AND -> IrAtom.ConstU64(a and b)
                    IrBinaryOp.BIT_OR -> IrAtom.ConstU64(a or b)
                    IrBinaryOp.BIT_XOR -> IrAtom.ConstU64(a xor b)
                    else -> null
                }
            }
            l is IrAtom.ConstU64 && r is IrAtom.ConstI32 -> {
                val a = l.value
                val s = r.value and 63
                return when (expr.op) {
                    IrBinaryOp.SHL -> IrAtom.ConstU64(a shl s)
                    IrBinaryOp.SHR -> IrAtom.ConstU64(a shr s)
                    else -> null
                }
            }
            l is IrAtom.ConstBool && r is IrAtom.ConstBool -> {
                val a = l.value
                val b = r.value
                return when (expr.op) {
                    IrBinaryOp.EQ -> IrAtom.ConstBool(a == b)
                    IrBinaryOp.NE -> IrAtom.ConstBool(a != b)
                    IrBinaryOp.BIT_AND -> IrAtom.ConstBool(a && b)
                    IrBinaryOp.BIT_OR -> IrAtom.ConstBool(a || b)
                    IrBinaryOp.BIT_XOR -> IrAtom.ConstBool(a xor b)
                    else -> null
                }
            }
        }

        // 2. Algebraic identities
        fun isZero(a: IrAtom): Boolean = when (a) {
            is IrAtom.ConstI32 -> a.value == 0
            is IrAtom.ConstI64 -> a.value == 0L
            is IrAtom.ConstU32 -> a.value == 0u
            is IrAtom.ConstU64 -> a.value == 0uL
            else -> false
        }
        fun isOne(a: IrAtom): Boolean = when (a) {
            is IrAtom.ConstI32 -> a.value == 1
            is IrAtom.ConstI64 -> a.value == 1L
            is IrAtom.ConstU32 -> a.value == 1u
            is IrAtom.ConstU64 -> a.value == 1uL
            else -> false
        }
        fun isNegOneSigned(a: IrAtom): Boolean = when (a) {
            is IrAtom.ConstI32 -> a.value == -1
            is IrAtom.ConstI64 -> a.value == -1L
            else -> false
        }
        fun zeroOf(t: IrType): IrAtom? = when (t) {
            IrType.I32 -> IrAtom.ConstI32(0)
            IrType.I64 -> IrAtom.ConstI64(0L)
            IrType.U32 -> IrAtom.ConstU32(0u)
            IrType.U64 -> IrAtom.ConstU64(0uL)
            else -> null
        }

        return when (expr.op) {
            IrBinaryOp.ADD -> when {
                isZero(r) -> l
                isZero(l) -> r
                else -> null
            }
            IrBinaryOp.SUB -> when {
                isZero(r) -> l
                l == r -> zeroOf(expr.type)
                else -> null
            }
            IrBinaryOp.MUL -> when {
                isOne(r) -> l
                isOne(l) -> r
                isZero(r) || isZero(l) -> zeroOf(expr.type)
                else -> null
            }
            IrBinaryOp.DIV -> if (isOne(r)) l else null
            IrBinaryOp.REM -> if (isOne(r) || isNegOneSigned(r)) zeroOf(expr.type) else null
            IrBinaryOp.SHL, IrBinaryOp.SHR, IrBinaryOp.USHR -> {
                val mask = if (l.type === IrType.I64 || l.type === IrType.U64) 63 else 31
                if (r is IrAtom.ConstI32 && (r.value and mask) == 0) l else null
            }
            IrBinaryOp.BIT_AND -> when {
                isZero(r) || isZero(l) -> zeroOf(expr.type)
                l == r -> l
                l is IrAtom.ConstBool && !l.value -> IrAtom.ConstBool(false)
                r is IrAtom.ConstBool && !r.value -> IrAtom.ConstBool(false)
                l is IrAtom.ConstBool && l.value -> r
                r is IrAtom.ConstBool && r.value -> l
                else -> null
            }
            IrBinaryOp.BIT_OR -> when {
                isZero(r) -> l
                isZero(l) -> r
                l == r -> l
                l is IrAtom.ConstBool && l.value -> IrAtom.ConstBool(true)
                r is IrAtom.ConstBool && r.value -> IrAtom.ConstBool(true)
                l is IrAtom.ConstBool && !l.value -> r
                r is IrAtom.ConstBool && !r.value -> l
                else -> null
            }
            IrBinaryOp.BIT_XOR -> when {
                isZero(r) -> l
                isZero(l) -> r
                l == r -> zeroOf(expr.type) ?: if (expr.type === IrType.BOOL) IrAtom.ConstBool(false) else null
                l is IrAtom.ConstBool && !l.value -> r
                r is IrAtom.ConstBool && !r.value -> l
                else -> null
            }
            IrBinaryOp.EQ -> when {
                l == r && l.type.isScalarValue() -> IrAtom.ConstBool(true)
                l is IrAtom.ConstBool && l.value -> r
                r is IrAtom.ConstBool && r.value -> l
                else -> null
            }
            IrBinaryOp.NE -> when {
                l == r && l.type.isScalarValue() -> IrAtom.ConstBool(false)
                l is IrAtom.ConstBool && !l.value -> r
                r is IrAtom.ConstBool && !r.value -> l
                else -> null
            }
            IrBinaryOp.LT, IrBinaryOp.GT -> if (l == r) IrAtom.ConstBool(false) else null
            IrBinaryOp.LE, IrBinaryOp.GE -> if (l == r) IrAtom.ConstBool(true) else null
        }
    }

    private fun foldCast(expr: IrExpr.Cast): IrAtom? {
        val op = expr.operand
        if (op.type == expr.targetType) return op
        return when (expr.targetType) {
            IrType.I32 -> when (op) {
                is IrAtom.ConstI32 -> op
                is IrAtom.ConstI64 -> IrAtom.ConstI32(op.value.toInt())
                is IrAtom.ConstU32 -> IrAtom.ConstI32(op.value.toInt())
                is IrAtom.ConstU64 -> IrAtom.ConstI32(op.value.toInt())
                else -> null
            }
            IrType.I64 -> when (op) {
                is IrAtom.ConstI32 -> IrAtom.ConstI64(op.value.toLong())
                is IrAtom.ConstI64 -> op
                is IrAtom.ConstU32 -> IrAtom.ConstI64(op.value.toLong())
                is IrAtom.ConstU64 -> IrAtom.ConstI64(op.value.toLong())
                else -> null
            }
            IrType.U32 -> when (op) {
                is IrAtom.ConstI32 -> IrAtom.ConstU32(op.value.toUInt())
                is IrAtom.ConstI64 -> IrAtom.ConstU32(op.value.toUInt())
                is IrAtom.ConstU32 -> op
                is IrAtom.ConstU64 -> IrAtom.ConstU32(op.value.toUInt())
                else -> null
            }
            IrType.U64 -> when (op) {
                is IrAtom.ConstI32 -> IrAtom.ConstU64(op.value.toULong())
                is IrAtom.ConstI64 -> IrAtom.ConstU64(op.value.toULong())
                is IrAtom.ConstU32 -> IrAtom.ConstU64(op.value.toULong())
                is IrAtom.ConstU64 -> op
                else -> null
            }
            else -> null
        }
    }

    private fun simplifyTerminator(term: IrTerminator): IrTerminator = when (term) {
        is IrTerminator.Branch -> when {
            term.condition is IrAtom.ConstBool ->
                IrTerminator.Goto(if (term.condition.value) term.trueBlockId else term.falseBlockId, term.span)
            term.trueBlockId == term.falseBlockId ->
                IrTerminator.Goto(term.trueBlockId, term.span)
            else -> term
        }
        is IrTerminator.Switch -> {
            val constKey: Long? = when (val s = term.subject) {
                is IrAtom.ConstI32 -> s.value.toLong()
                is IrAtom.ConstI64 -> s.value
                is IrAtom.ConstU32 -> s.value.toLong()
                is IrAtom.ConstU64 -> s.value.toLong()
                else -> null
            }
            if (constKey != null) {
                val target = term.cases.firstOrNull { it.first == constKey }?.second ?: term.defaultBlockId
                IrTerminator.Goto(target, term.span)
            } else if (term.cases.all { it.second == term.defaultBlockId }) {
                IrTerminator.Goto(term.defaultBlockId, term.span)
            } else {
                term
            }
        }
        else -> term
    }

    // =========================================================================
    // Pass 2: Global Single-Def + Intrablock Copy & Temp Propagation
    // =========================================================================
    private fun copyAndTempProp(fn: IrFunction): IrFunction {
        val localById = fn.locals.associateBy { it.id }
        val tempTypeById = fn.temps.associate { it.id to it.type }
        val entryId = fn.blocks.first().id
        val entryHasPred = fn.blocks.any { b ->
            when (val t = b.terminator) {
                is IrTerminator.Goto -> t.targetBlockId == entryId
                is IrTerminator.Branch -> t.trueBlockId == entryId || t.falseBlockId == entryId
                is IrTerminator.Switch -> t.defaultBlockId == entryId || t.cases.any { it.second == entryId }
                else -> false
            }
        }

        val addrTakenLocals = HashSet<Int>()
        for (l in fn.locals) {
            if (l.isCapturedCell) addrTakenLocals += l.id
        }
        val tempDefCount = HashMap<Int, Int>(fn.temps.size * 2)
        val tempDefBlock = HashMap<Int, Int>(fn.temps.size * 2)
        val localWriteCount = HashMap<Int, Int>(fn.locals.size * 2)
        val localWriteBlock = HashMap<Int, Int>(fn.locals.size * 2)
        val rawTempCopy = HashMap<Int, IrAtom>()
        val rawLocalInit = HashMap<Int, IrAtom>()
        val surrenderTransferTemps = HashSet<Int>()

        for (blk in fn.blocks) {
            var prevStmt: IrStmt? = null
            for (stmt in blk.statements) {
                if (prevStmt is IrStmt.SurrenderValue && stmt is IrStmt.AssignTemp && stmt.value == prevStmt.target) {
                    surrenderTransferTemps += stmt.tempId
                }
                prevStmt = stmt
                when (stmt) {
                    is IrStmt.EvalTemp -> {
                        tempDefCount[stmt.tempId] = (tempDefCount[stmt.tempId] ?: 0) + 1
                        tempDefBlock[stmt.tempId] = blk.id
                        val e = stmt.expr
                        if (e is IrExpr.Atom) rawTempCopy[stmt.tempId] = e.atom
                        else if (e is IrExpr.AddrOfLocal) addrTakenLocals += e.localId
                    }
                    is IrStmt.AssignTemp -> {
                        tempDefCount[stmt.tempId] = (tempDefCount[stmt.tempId] ?: 0) + 1
                        tempDefBlock[stmt.tempId] = blk.id
                        rawTempCopy[stmt.tempId] = stmt.value
                    }
                    is IrStmt.StoreLocal -> {
                        localWriteCount[stmt.localId] = (localWriteCount[stmt.localId] ?: 0) + 1
                        localWriteBlock[stmt.localId] = blk.id
                        rawLocalInit[stmt.localId] = stmt.value
                    }
                    is IrStmt.AllocIntArray -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        tempDefBlock[stmt.destTempId] = blk.id
                    }
                    is IrStmt.AllocStruct -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        tempDefBlock[stmt.destTempId] = blk.id
                    }
                    is IrStmt.FormatString -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        tempDefBlock[stmt.destTempId] = blk.id
                    }
                    is IrStmt.Call -> stmt.destTempId?.let {
                        tempDefCount[it] = (tempDefCount[it] ?: 0) + 1
                        tempDefBlock[it] = blk.id
                    }
                    is IrStmt.IntrinsicCall -> stmt.destTempId?.let {
                        tempDefCount[it] = (tempDefCount[it] ?: 0) + 1
                        tempDefBlock[it] = blk.id
                    }
                    is IrStmt.RegisterCallback -> addrTakenLocals.addAll(stmt.capturedLocalIds)
                    else -> Unit
                }
            }
        }

        fun isConstLiteral(a: IrAtom): Boolean = when (a) {
            is IrAtom.ConstI32,
            is IrAtom.ConstI64,
            is IrAtom.ConstU32,
            is IrAtom.ConstU64,
            is IrAtom.ConstBool,
            is IrAtom.ConstUnit,
            is IrAtom.ConstNull,
            is IrAtom.ConstStr,
            -> true
            else -> false
        }

        // Build global substitution map for constants, ParamRefs, and entry-block non-loop immutable locals/temps.
        val globalTempSub = HashMap<Int, IrAtom>()
        val globalLocalSub = HashMap<Int, IrAtom>()

        for ((lid, v) in rawLocalInit) {
            val l = localById[lid] ?: continue
            if (!l.isMutable && lid !in addrTakenLocals && localWriteCount[lid] == 1 && v.type == l.type) {
                if (isConstLiteral(v) || v is IrAtom.ParamRef) {
                    globalLocalSub[lid] = v
                }
            }
        }

        fun isGloballyInvariant(a: IrAtom): Boolean = when (a) {
            is IrAtom.ConstI32,
            is IrAtom.ConstI64,
            is IrAtom.ConstU32,
            is IrAtom.ConstU64,
            is IrAtom.ConstBool,
            is IrAtom.ConstUnit,
            is IrAtom.ConstNull,
            is IrAtom.ConstStr,
            is IrAtom.ParamRef,
            -> true
            is IrAtom.LocalRef -> {
                val l = localById[a.localId]
                !entryHasPred && l != null && !l.isMutable && a.localId !in addrTakenLocals &&
                    localWriteCount[a.localId] == 1 && localWriteBlock[a.localId] == entryId
            }
            is IrAtom.TempRef -> {
                !entryHasPred && tempDefCount[a.tempId] == 1 && tempDefBlock[a.tempId] == entryId
            }
            is IrAtom.GlobalRef -> false
        }

        for ((tid, rawSrc) in rawTempCopy) {
            if (tempDefCount[tid] != 1 || tid in surrenderTransferTemps) continue
            val tType = tempTypeById[tid] ?: continue
            val src = if (rawSrc is IrAtom.LocalRef) (globalLocalSub[rawSrc.localId] ?: rawSrc) else rawSrc
            if (src.type == tType && isGloballyInvariant(src) && !(src is IrAtom.TempRef && src.tempId == tid)) {
                globalTempSub[tid] = src
            }
        }

        // Resolve transitive global chains safely (cycle-protected).
        fun resolveGlobal(atom: IrAtom): IrAtom {
            var cur = atom
            val seenT = HashSet<Int>()
            val seenL = HashSet<Int>()
            while (true) {
                cur = when (cur) {
                    is IrAtom.TempRef -> {
                        if (!seenT.add(cur.tempId)) break
                        globalTempSub[cur.tempId] ?: break
                    }
                    is IrAtom.LocalRef -> {
                        if (!seenL.add(cur.localId)) break
                        globalLocalSub[cur.localId] ?: break
                    }
                    else -> break
                }
            }
            return cur
        }

        val newBlocks = fn.blocks.map { blk ->
            val blkTempMap = HashMap<Int, IrAtom>()
            val blkLocalMap = HashMap<Int, IrAtom>()

            fun resolveAtom(atom: IrAtom): IrAtom {
                var cur = resolveGlobal(atom)
                val seenT = HashSet<Int>()
                val seenL = HashSet<Int>()
                while (true) {
                    cur = when (cur) {
                        is IrAtom.TempRef -> {
                            if (!seenT.add(cur.tempId)) break
                            val nxt = blkTempMap[cur.tempId] ?: globalTempSub[cur.tempId] ?: break
                            if (nxt.type == cur.type) nxt else break
                        }
                        is IrAtom.LocalRef -> {
                            if (cur.localId in addrTakenLocals || !seenL.add(cur.localId)) break
                            val nxt = blkLocalMap[cur.localId] ?: globalLocalSub[cur.localId] ?: break
                            if (nxt.type == cur.type) nxt else break
                        }
                        else -> break
                    }
                }
                return cur
            }

            fun invalidateTemp(tid: Int) {
                blkTempMap.remove(tid)
                blkTempMap.entries.removeIf { (_, v) -> v is IrAtom.TempRef && v.tempId == tid }
                blkLocalMap.entries.removeIf { (_, v) -> v is IrAtom.TempRef && v.tempId == tid }
            }

            fun invalidateLocal(lid: Int) {
                blkLocalMap.remove(lid)
                blkTempMap.entries.removeIf { (_, v) -> v is IrAtom.LocalRef && v.localId == lid }
                blkLocalMap.entries.removeIf { (_, v) -> v is IrAtom.LocalRef && v.localId == lid }
            }

            fun invalidateGlobal(gid: String) {
                blkTempMap.entries.removeIf { (_, v) -> v is IrAtom.GlobalRef && v.globalId == gid }
                blkLocalMap.entries.removeIf { (_, v) -> v is IrAtom.GlobalRef && v.globalId == gid }
            }

            fun invalidateCallEffects() {
                blkTempMap.entries.removeIf { (_, v) ->
                    v is IrAtom.GlobalRef || (v is IrAtom.LocalRef && v.localId in addrTakenLocals)
                }
                blkLocalMap.entries.removeIf { (_, v) ->
                    v is IrAtom.GlobalRef || (v is IrAtom.LocalRef && v.localId in addrTakenLocals)
                }
            }

            val newStmts = ArrayList<IrStmt>(blk.statements.size)
            var prevRewritten: IrStmt? = null
            for (stmt in blk.statements) {
                val rewritten = mapStmtReadAtoms(stmt, ::resolveAtom)
                newStmts += rewritten
                val isSurrenderTransfer = prevRewritten is IrStmt.SurrenderValue &&
                    rewritten is IrStmt.AssignTemp &&
                    rewritten.value == prevRewritten.target
                when (rewritten) {
                    is IrStmt.AssignTemp -> {
                        invalidateTemp(rewritten.tempId)
                        if (!isSurrenderTransfer &&
                            rewritten.tempId !in surrenderTransferTemps &&
                            rewritten.value.type == rewritten.type &&
                            !(rewritten.value is IrAtom.TempRef && rewritten.value.tempId == rewritten.tempId)
                        ) {
                            blkTempMap[rewritten.tempId] = rewritten.value
                        }
                    }
                    is IrStmt.EvalTemp -> {
                        invalidateTemp(rewritten.tempId)
                        val e = rewritten.expr
                        if (e is IrExpr.Atom && e.atom.type == rewritten.type && !(e.atom is IrAtom.TempRef && e.atom.tempId == rewritten.tempId)) {
                            blkTempMap[rewritten.tempId] = e.atom
                        }
                    }
                    is IrStmt.StoreLocal -> {
                        invalidateLocal(rewritten.localId)
                        val loc = localById[rewritten.localId]
                        if (loc != null && rewritten.localId !in addrTakenLocals && rewritten.value.type == loc.type &&
                            !(rewritten.value is IrAtom.LocalRef && rewritten.value.localId == rewritten.localId)
                        ) {
                            blkLocalMap[rewritten.localId] = rewritten.value
                        }
                    }
                    is IrStmt.StoreGlobal -> invalidateGlobal(rewritten.globalId)
                    is IrStmt.StoreCell -> {
                        // A MutCell could alias any address-taken local (or parameter cell)
                        invalidateCallEffects()
                    }
                    is IrStmt.AllocIntArray -> invalidateTemp(rewritten.destTempId)
                    is IrStmt.AllocStruct -> invalidateTemp(rewritten.destTempId)
                    is IrStmt.FormatString -> invalidateTemp(rewritten.destTempId)
                    is IrStmt.Call -> {
                        rewritten.destTempId?.let { invalidateTemp(it) }
                        invalidateCallEffects()
                    }
                    is IrStmt.IntrinsicCall -> {
                        rewritten.destTempId?.let { invalidateTemp(it) }
                        invalidateCallEffects()
                    }
                    is IrStmt.DispatchCallback -> invalidateCallEffects()
                    is IrStmt.ArraySet,
                    is IrStmt.FieldSet,
                    is IrStmt.RegisterCallback,
                    is IrStmt.ClearCallback,
                    is IrStmt.EnterReclaimScope,
                    is IrStmt.ExitReclaimScope,
                    is IrStmt.BeginBorrow,
                    is IrStmt.EndBorrow,
                    is IrStmt.SurrenderValue,
                    -> Unit
                }
                prevRewritten = rewritten
            }
            val newTerm = mapTermReadAtoms(blk.terminator, ::resolveAtom)
            blk.copy(statements = newStmts, terminator = newTerm)
        }
        return fn.copy(blocks = newBlocks)
    }

    // =========================================================================
    // Pass 3: Dominator-Based Bounds, Null & Zero-Init Check Elimination
    // =========================================================================
    private sealed interface ValKey {
        data class Temp(val id: Int) : ValKey
        data class Param(val idx: Int) : ValKey
        data class Local(val id: Int) : ValKey
    }

    private data class InductionVarInfo(
        val localId: Int,
        val headerBlockId: Int,
        val bodyEntryBlockId: Int,
        val headerSnapshotTemps: Set<Int>,
        val initValue: Int,
        val step: Int,
        val isInclusive: Boolean,
        val upperConst: Int?, // exclusive bound if !isInclusive, inclusive bound if isInclusive
        val upperArrayKey: ValKey?, // exclusive ArrayLen(arr) if !isInclusive, inclusive ArrayLen(arr)-1 if isInclusive
        val upperArrayType: IrType.IntArray?,
    )

    private fun checkElim(fn: IrFunction): IrFunction {
        val n = fn.blocks.size
        if (n == 0) return fn
        val blockById = fn.blocks.associateBy { it.id }
        val blockIdxById = HashMap<Int, Int>(n * 2)
        fn.blocks.forEachIndexed { idx, b -> blockIdxById[b.id] = idx }
        val localById = fn.locals.associateBy { it.id }

        // 1. Build CFG succs/preds + RPO + BitSet dominators
        val succs = Array(n) { i ->
            val raw = when (val t = fn.blocks[i].terminator) {
                is IrTerminator.Goto -> listOf(t.targetBlockId)
                is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                is IrTerminator.Switch -> t.cases.map { it.second } + t.defaultBlockId
                else -> emptyList()
            }
            val seen = LinkedHashSet<Int>(raw.size * 2)
            for (tid in raw) {
                val idx = blockIdxById[tid]
                if (idx != null) seen += idx
            }
            seen.toIntArray()
        }
        val predsList = Array(n) { mutableListOf<Int>() }
        for (u in 0 until n) {
            for (v in succs[u]) predsList[v] += u
        }
        val preds = Array(n) { predsList[it].toIntArray() }

        // Compute RPO from entry (idx 0)
        val postOrder = ArrayList<Int>(n)
        val dfsVis = BooleanArray(n)
        val dfsStack = ArrayList<Pair<Int, Int>>()
        dfsVis[0] = true
        dfsStack.add(0 to 0)
        while (dfsStack.isNotEmpty()) {
            val topIdx = dfsStack.lastIndex
            val (u, edgePos) = dfsStack[topIdx]
            if (edgePos < succs[u].size) {
                dfsStack[topIdx] = u to (edgePos + 1)
                val v = succs[u][edgePos]
                if (!dfsVis[v]) {
                    dfsVis[v] = true
                    dfsStack.add(v to 0)
                }
            } else {
                dfsStack.removeAt(topIdx)
                postOrder.add(u)
            }
        }
        val rpo = postOrder.asReversed()
        val reachableMask = BitSet(n)
        for (u in rpo) reachableMask.set(u)

        val dom = Array(n) { i ->
            BitSet(n).apply {
                if (i == 0) set(0) else or(reachableMask)
            }
        }
        val tmpDom = BitSet(n)
        var domChanged = true
        while (domChanged) {
            domChanged = false
            for (b in rpo) {
                if (b == 0) continue
                val ps = preds[b]
                var first = true
                tmpDom.clear()
                for (p in ps) {
                    if (!reachableMask.get(p)) continue
                    if (first) {
                        tmpDom.or(dom[p])
                        first = false
                    } else {
                        tmpDom.and(dom[p])
                    }
                }
                tmpDom.set(b)
                if (tmpDom != dom[b]) {
                    dom[b].clear()
                    dom[b].or(tmpDom)
                    domChanged = true
                }
            }
        }

        fun dominates(aIdx: Int, bIdx: Int): Boolean = reachableMask.get(bIdx) && dom[bIdx].get(aIdx)

        fun canReenterWithout(nodeIdx: Int, stopIdx: Int): Boolean {
            val vis = BooleanArray(n)
            val q = ArrayDeque<Int>()
            for (s in succs[nodeIdx]) {
                if (s == nodeIdx) return true
                if (s != stopIdx && !vis[s]) {
                    vis[s] = true
                    q.addLast(s)
                }
            }
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                for (v in succs[u]) {
                    if (v == nodeIdx) return true
                    if (v != stopIdx && !vis[v]) {
                        vis[v] = true
                        q.addLast(v)
                    }
                }
            }
            return false
        }

        // 2. Gather single-def expressions, direct AllocIntArray lengths, and local write sites
        val addrTakenLocals = HashSet<Int>()
        for (l in fn.locals) if (l.isCapturedCell) addrTakenLocals += l.id
        val tempDefCount = HashMap<Int, Int>(fn.temps.size * 2)
        val tempDefLoc = HashMap<Int, Pair<Int, Int>>(fn.temps.size * 2)
        val singleDefExpr = HashMap<Int, IrExpr>()
        val singleDefAssign = HashMap<Int, IrAtom>()
        val directAllocLenByTemp = HashMap<Int, Int>()
        val directAllocLenByLocal = HashMap<Int, Int>()
        val localWrites = HashMap<Int, MutableList<Triple<Int, Int, IrStmt.StoreLocal>>>() // lid -> [(blkIdx, stmtIdx, stmt)]

        for ((bIdx, blk) in fn.blocks.withIndex()) {
            for ((sIdx, stmt) in blk.statements.withIndex()) {
                when (stmt) {
                    is IrStmt.EvalTemp -> {
                        tempDefCount[stmt.tempId] = (tempDefCount[stmt.tempId] ?: 0) + 1
                        tempDefLoc[stmt.tempId] = bIdx to sIdx
                        singleDefExpr[stmt.tempId] = stmt.expr
                        if (stmt.expr is IrExpr.Atom) singleDefAssign[stmt.tempId] = stmt.expr.atom
                        if (stmt.expr is IrExpr.AddrOfLocal) addrTakenLocals += stmt.expr.localId
                    }
                    is IrStmt.AssignTemp -> {
                        tempDefCount[stmt.tempId] = (tempDefCount[stmt.tempId] ?: 0) + 1
                        tempDefLoc[stmt.tempId] = bIdx to sIdx
                        singleDefAssign[stmt.tempId] = stmt.value
                    }
                    is IrStmt.AllocIntArray -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        tempDefLoc[stmt.destTempId] = bIdx to sIdx
                        directAllocLenByTemp[stmt.destTempId] = stmt.length
                    }
                    is IrStmt.AllocStruct -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        tempDefLoc[stmt.destTempId] = bIdx to sIdx
                    }
                    is IrStmt.FormatString -> {
                        tempDefCount[stmt.destTempId] = (tempDefCount[stmt.destTempId] ?: 0) + 1
                        tempDefLoc[stmt.destTempId] = bIdx to sIdx
                    }
                    is IrStmt.Call -> stmt.destTempId?.let {
                        tempDefCount[it] = (tempDefCount[it] ?: 0) + 1
                        tempDefLoc[it] = bIdx to sIdx
                    }
                    is IrStmt.IntrinsicCall -> stmt.destTempId?.let {
                        tempDefCount[it] = (tempDefCount[it] ?: 0) + 1
                        tempDefLoc[it] = bIdx to sIdx
                    }
                    is IrStmt.StoreLocal -> localWrites.getOrPut(stmt.localId) { mutableListOf() }.add(Triple(bIdx, sIdx, stmt))
                    is IrStmt.RegisterCallback -> addrTakenLocals.addAll(stmt.capturedLocalIds)
                    else -> Unit
                }
            }
        }
        for ((tid, cnt) in tempDefCount) {
            if (cnt != 1) {
                tempDefLoc.remove(tid)
                singleDefExpr.remove(tid)
                singleDefAssign.remove(tid)
                directAllocLenByTemp.remove(tid)
            }
        }

        // Propagate direct AllocIntArray lengths (never SliceView!)
        var allocCh = true
        while (allocCh) {
            allocCh = false
            for ((tid, src) in singleDefAssign) {
                if (tid in directAllocLenByTemp) continue
                val l = when (src) {
                    is IrAtom.TempRef -> directAllocLenByTemp[src.tempId]
                    is IrAtom.LocalRef -> directAllocLenByLocal[src.localId]
                    else -> null
                }
                if (l != null) { directAllocLenByTemp[tid] = l; allocCh = true }
            }
            for ((lid, writes) in localWrites) {
                if (lid in directAllocLenByLocal) continue
                val loc = localById[lid]
                if (loc != null && !loc.isMutable && lid !in addrTakenLocals && writes.size == 1) {
                    val v = writes[0].third.value
                    val l = when (v) {
                        is IrAtom.TempRef -> directAllocLenByTemp[v.tempId]
                        is IrAtom.LocalRef -> directAllocLenByLocal[v.localId]
                        else -> null
                    }
                    if (l != null) { directAllocLenByLocal[lid] = l; allocCh = true }
                }
            }
        }

        fun directAllocLenOf(atom: IrAtom): Int? = when (atom) {
            is IrAtom.TempRef -> directAllocLenByTemp[atom.tempId]
            is IrAtom.LocalRef -> directAllocLenByLocal[atom.localId]
            else -> null
        }

        fun valKeyOf(atom: IrAtom): ValKey? = when (atom) {
            is IrAtom.TempRef -> if (tempDefCount[atom.tempId] == 1) ValKey.Temp(atom.tempId) else null
            is IrAtom.ParamRef -> ValKey.Param(atom.paramIndex)
            is IrAtom.LocalRef -> ValKey.Local(atom.localId)
            else -> null
        }

        fun isImmutableLocal(lid: Int): Boolean {
            val loc = localById[lid] ?: return false
            return !loc.isMutable && lid !in addrTakenLocals
        }

        fun canonicalArrayKey(atom: IrAtom): ValKey? {
            var cur = atom
            val seen = HashSet<Int>()
            while (true) {
                when (cur) {
                    is IrAtom.TempRef -> {
                        if (tempDefCount[cur.tempId] != 1 || !seen.add(cur.tempId)) return valKeyOf(cur)
                        val nxt = singleDefAssign[cur.tempId] ?: return ValKey.Temp(cur.tempId)
                        if (nxt is IrAtom.LocalRef && !isImmutableLocal(nxt.localId)) {
                            return ValKey.Temp(cur.tempId)
                        }
                        cur = nxt
                    }
                    is IrAtom.LocalRef -> {
                        if (isImmutableLocal(cur.localId) && localWrites[cur.localId]?.size == 1) {
                            val nxt = localWrites.getValue(cur.localId)[0].third.value
                            if (nxt is IrAtom.TempRef || nxt is IrAtom.ParamRef) {
                                cur = nxt
                                continue
                            }
                        }
                        return ValKey.Local(cur.localId)
                    }
                    is IrAtom.ParamRef -> return ValKey.Param(cur.paramIndex)
                    else -> return null
                }
            }
        }

        fun arrayLenTargetOf(atom: IrAtom): Pair<ValKey, IrType.IntArray?>? {
            if (atom !is IrAtom.TempRef || tempDefCount[atom.tempId] != 1) return null
            val e = singleDefExpr[atom.tempId] ?: return null
            if (e is IrExpr.ArrayLen) {
                val k = canonicalArrayKey(e.array) ?: return null
                return k to (e.array.type as? IrType.IntArray)
            }
            if (e is IrExpr.Atom) return arrayLenTargetOf(e.atom)
            return null
        }

        fun isLocalUnmodifiedBetween(fromIdx: Int, toIdx: Int, toStmtIdx: Int, lid: Int): Boolean {
            if (lid in addrTakenLocals) return false
            val writes = localWrites[lid].orEmpty()
            if (writes.isEmpty()) return true
            if (fromIdx == toIdx) {
                return writes.none { (b, s, _) -> b == toIdx && s < toStmtIdx }
            }
            // Check toIdx before toStmtIdx first
            if (writes.any { (b, s, _) -> b == toIdx && s < toStmtIdx }) return false
            // BFS backward from toIdx stopping at fromIdx
            val writeBlocks = writes.mapTo(HashSet()) { it.first }
            val vis = BooleanArray(n)
            val q = ArrayDeque<Int>()
            for (p in preds[toIdx]) {
                if (!vis[p]) {
                    vis[p] = true
                    q.addLast(p)
                }
            }
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                if (cur in writeBlocks) return false
                if (cur == fromIdx) continue
                for (p in preds[cur]) {
                    if (!vis[p]) {
                        vis[p] = true
                        q.addLast(p)
                    }
                }
            }
            return true
        }

        // 3. Collect branch-refined facts on single-predecessor branch edges (fromIdx -> targetIdx)
        val nonNullFacts = mutableListOf<Pair<Int, ValKey>>() // (targetIdx, nonNullValKey)
        val nonEmptyArrayFacts = mutableListOf<Pair<Int, ValKey>>() // (targetIdx, arrayValKey with len > 0)
        val nonNegFacts = mutableListOf<Pair<Int, ValKey>>() // (targetIdx, valKey >= 0)
        val upperConstFacts = mutableListOf<Triple<Int, ValKey, Int>>() // (targetIdx, idxKey, exclusiveUpperConst)
        val upperArrLenFacts = mutableListOf<Triple<Int, ValKey, Pair<ValKey, IrType.IntArray?>>>() // (targetIdx, idxKey, (arrKey, arrType))

        fun isLocalUnmodifiedToBranch(readBlkIdx: Int, readStmtIdx: Int, branchBlkIdx: Int, lid: Int): Boolean {
            if (lid in addrTakenLocals) return false
            if (isImmutableLocal(lid) && (localWrites[lid]?.size ?: 0) <= 1) return true
            if (readBlkIdx != branchBlkIdx) return false
            return localWrites[lid].orEmpty().none { (wb, ws, _) -> wb == branchBlkIdx && ws > readStmtIdx }
        }

        fun conditionValKeys(atom: IrAtom, evalBlkIdx: Int, evalStmtIdx: Int, branchBlkIdx: Int): List<ValKey> {
            val keys = ArrayList<ValKey>(2)
            when (atom) {
                is IrAtom.LocalRef -> {
                    if (isLocalUnmodifiedToBranch(evalBlkIdx, evalStmtIdx, branchBlkIdx, atom.localId)) {
                        keys += ValKey.Local(atom.localId)
                    }
                }
                is IrAtom.ParamRef -> keys += ValKey.Param(atom.paramIndex)
                is IrAtom.TempRef -> {
                    if (tempDefCount[atom.tempId] == 1) {
                        keys += ValKey.Temp(atom.tempId)
                        val src = singleDefAssign[atom.tempId]
                        val snapLoc = tempDefLoc[atom.tempId]
                        when (src) {
                            is IrAtom.ParamRef -> keys += ValKey.Param(src.paramIndex)
                            is IrAtom.TempRef -> if (tempDefCount[src.tempId] == 1) keys += ValKey.Temp(src.tempId)
                            is IrAtom.LocalRef -> {
                                if (snapLoc != null && isLocalUnmodifiedToBranch(snapLoc.first, snapLoc.second, branchBlkIdx, src.localId)) {
                                    keys += ValKey.Local(src.localId)
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                else -> Unit
            }
            return keys
        }

        fun recordConditionFacts(branchBlkIdx: Int, targetIdx: Int, condAtom: IrAtom, polarity: Boolean) {
            if (condAtom !is IrAtom.TempRef || tempDefCount[condAtom.tempId] != 1) return
            val e = singleDefExpr[condAtom.tempId] ?: return
            val defLoc = tempDefLoc[condAtom.tempId] ?: return
            when (e) {
                is IrExpr.Unary -> if (e.op == IrUnaryOp.NOT) {
                    recordConditionFacts(branchBlkIdx, targetIdx, e.operand, !polarity)
                }
                is IrExpr.IsNull -> {
                    if (!polarity) {
                        for (k in conditionValKeys(e.operand, defLoc.first, defLoc.second, branchBlkIdx)) {
                            nonNullFacts += targetIdx to k
                        }
                    }
                }
                is IrExpr.Binary -> {
                    val effectiveOp = if (polarity) e.op else negateRelOp(e.op) ?: return
                    val l = e.left
                    val r = e.right

                    // Check non-empty array guards: len > 0, len >= 1, len != 0, 0 < len, 1 <= len, 0 != len
                    arrayLenTargetOf(l)?.let { (arrKey, _) ->
                        if (r is IrAtom.ConstI32) {
                            val provesNonEmpty = when (effectiveOp) {
                                IrBinaryOp.GT -> r.value >= 0
                                IrBinaryOp.GE -> r.value >= 1
                                IrBinaryOp.NE -> r.value == 0
                                else -> false
                            }
                            if (provesNonEmpty) nonEmptyArrayFacts += targetIdx to arrKey
                        }
                    }
                    arrayLenTargetOf(r)?.let { (arrKey, _) ->
                        if (l is IrAtom.ConstI32) {
                            val provesNonEmpty = when (effectiveOp) {
                                IrBinaryOp.LT -> l.value >= 0
                                IrBinaryOp.LE -> l.value >= 1
                                IrBinaryOp.NE -> l.value == 0
                                else -> false
                            }
                            if (provesNonEmpty) nonEmptyArrayFacts += targetIdx to arrKey
                        }
                    }

                    // Check lower bound `x >= 0` / `x > -1` / `0 <= x` / `-1 < x`
                    fun recordNonNeg(atom: IrAtom) {
                        for (k in conditionValKeys(atom, defLoc.first, defLoc.second, branchBlkIdx)) {
                            nonNegFacts += targetIdx to k
                        }
                    }
                    if (r is IrAtom.ConstI32 && ((effectiveOp == IrBinaryOp.GE && r.value >= 0) || (effectiveOp == IrBinaryOp.GT && r.value >= -1))) {
                        recordNonNeg(l)
                    }
                    if (l is IrAtom.ConstI32 && ((effectiveOp == IrBinaryOp.LE && l.value >= 0) || (effectiveOp == IrBinaryOp.LT && l.value >= -1))) {
                        recordNonNeg(r)
                    }

                    // Check upper bound `x < bound` / `x <= bound` / `bound > x` / `bound >= x`
                    fun recordUpper(idxAtom: IrAtom, boundAtom: IrAtom, inclusive: Boolean) {
                        val keys = conditionValKeys(idxAtom, defLoc.first, defLoc.second, branchBlkIdx)
                        if (keys.isEmpty()) return
                        if (boundAtom is IrAtom.ConstI32) {
                            val excl = if (!inclusive) boundAtom.value
                            else if (boundAtom.value < Int.MAX_VALUE) boundAtom.value + 1 else return
                            for (k in keys) upperConstFacts += Triple(targetIdx, k, excl)
                        } else if (!inclusive) {
                            val arrTarget = arrayLenTargetOf(boundAtom)
                            if (arrTarget != null) {
                                for (k in keys) upperArrLenFacts += Triple(targetIdx, k, arrTarget)
                            }
                        } else {
                            // `idx <= arr.len - 1`
                            if (boundAtom is IrAtom.TempRef && tempDefCount[boundAtom.tempId] == 1) {
                                val be = singleDefExpr[boundAtom.tempId]
                                if (be is IrExpr.Binary && be.op == IrBinaryOp.SUB && be.right is IrAtom.ConstI32 && be.right.value == 1) {
                                    val arrTarget = arrayLenTargetOf(be.left)
                                    if (arrTarget != null) {
                                        for (k in keys) upperArrLenFacts += Triple(targetIdx, k, arrTarget)
                                    }
                                }
                            }
                        }
                    }

                    when (effectiveOp) {
                        IrBinaryOp.LT -> recordUpper(l, r, inclusive = false)
                        IrBinaryOp.LE -> recordUpper(l, r, inclusive = true)
                        IrBinaryOp.GT -> recordUpper(r, l, inclusive = false)
                        IrBinaryOp.GE -> recordUpper(r, l, inclusive = true)
                        else -> Unit
                    }
                }
                else -> Unit
            }
        }

        for ((bIdx, blk) in fn.blocks.withIndex()) {
            if (!reachableMask.get(bIdx)) continue
            val term = blk.terminator
            if (term is IrTerminator.Branch && term.trueBlockId != term.falseBlockId) {
                val tIdx = blockIdxById[term.trueBlockId]
                val fIdx = blockIdxById[term.falseBlockId]
                if (tIdx != null && preds[tIdx].size == 1 && preds[tIdx][0] == bIdx) {
                    recordConditionFacts(bIdx, tIdx, term.condition, polarity = true)
                }
                if (fIdx != null && preds[fIdx].size == 1 && preds[fIdx][0] == bIdx) {
                    recordConditionFacts(bIdx, fIdx, term.condition, polarity = false)
                }
            }
        }

        // 4. Identify safe non-negative monotone induction variables (`0 until bound` and `0..end`)
        val inductionVars = mutableListOf<InductionVarInfo>()
        for ((lid, writes) in localWrites) {
            val loc = localById[lid] ?: continue
            if (loc.type !== IrType.I32 || lid in addrTakenLocals || writes.size != 2) continue

            // Expect 1 constant non-negative init write and 1 `+step` (step > 0) increment write!
            var initWrite: Triple<Int, Int, IrStmt.StoreLocal>? = null
            var initConst = -1
            var incWrite: Triple<Int, Int, IrStmt.StoreLocal>? = null
            var incStep = 0
            var incBaseTemp: Int? = null

            for (w in writes) {
                val v = w.third.value
                if (v is IrAtom.ConstI32 && v.value >= 0) {
                    if (initWrite == null) {
                        initWrite = w
                        initConst = v.value
                    }
                } else if (v is IrAtom.TempRef && tempDefCount[v.tempId] == 1) {
                    val e = singleDefExpr[v.tempId]
                    if (e is IrExpr.Binary && e.op == IrBinaryOp.ADD) {
                        val (lhs, rhs) = e.left to e.right
                        val (base, stepAtom) = when {
                            rhs is IrAtom.ConstI32 && rhs.value > 0 -> lhs to rhs
                            lhs is IrAtom.ConstI32 && lhs.value > 0 -> rhs to lhs
                            else -> null to null
                        }
                        if (base != null && stepAtom != null) {
                            val matchesIv = (base is IrAtom.LocalRef && base.localId == lid) ||
                                (base is IrAtom.TempRef && tempDefCount[base.tempId] == 1 &&
                                    singleDefAssign[base.tempId].let { it is IrAtom.LocalRef && it.localId == lid })
                            if (matchesIv && incWrite == null) {
                                incWrite = w
                                incStep = stepAtom.value
                                incBaseTemp = (base as? IrAtom.TempRef)?.tempId
                            }
                        }
                    }
                }
            }
            if (initWrite == null || incWrite == null || incStep <= 0) continue

            // Find loop header block: must be dominated by initWrite.first and must dominate incWrite.first!
            val initBlkIdx = initWrite.first
            val incBlkIdx = incWrite.first

            // Pattern 1: Standard `while` / `for (i in 0 until N)` header `hdrIdx` branching into `bodyEntryIdx`
            for (hdrIdx in rpo) {
                if (hdrIdx == initBlkIdx) continue
                if (!dominates(initBlkIdx, hdrIdx) || !dominates(hdrIdx, incBlkIdx)) continue
                val hdrBlk = fn.blocks[hdrIdx]
                val term = hdrBlk.terminator as? IrTerminator.Branch ?: continue
                if (term.trueBlockId == term.falseBlockId) continue
                val tIdx = blockIdxById[term.trueBlockId] ?: continue
                val fIdx = blockIdxById[term.falseBlockId] ?: continue

                // Collect temps in hdrBlk that snapshot LocalRef(lid)
                val hdrSnapshots = HashSet<Int>()
                for (st in hdrBlk.statements) {
                    if (st is IrStmt.EvalTemp && st.expr is IrExpr.Atom && st.expr.atom is IrAtom.LocalRef && st.expr.atom.localId == lid) {
                        if (tempDefCount[st.tempId] == 1) hdrSnapshots += st.tempId
                    } else if (st is IrStmt.AssignTemp && st.value is IrAtom.LocalRef && st.value.localId == lid) {
                        if (tempDefCount[st.tempId] == 1) hdrSnapshots += st.tempId
                    }
                }
                if (incBaseTemp != null && incBaseTemp !in hdrSnapshots &&
                    !(singleDefAssign[incBaseTemp] is IrAtom.LocalRef && (singleDefAssign[incBaseTemp] as IrAtom.LocalRef).localId == lid)
                ) {
                    continue
                }

                // Check which branch enters the loop body (dominates incBlkIdx and has unique pred hdrIdx)
                val (bodyEntryIdx, polarity) = when {
                    dominates(tIdx, incBlkIdx) && preds[tIdx].size == 1 && preds[tIdx][0] == hdrIdx -> tIdx to true
                    dominates(fIdx, incBlkIdx) && preds[fIdx].size == 1 && preds[fIdx][0] == hdrIdx -> fIdx to false
                    else -> continue
                }

                // Extract upper bound on `lid` from `term.condition` with `polarity`
                val bound = extractUpperBoundFromCond(
                    condAtom = term.condition,
                    polarity = polarity,
                    lid = lid,
                    hdrIdx = hdrIdx,
                    hdrSnapshots = hdrSnapshots,
                    tempDefCount = tempDefCount,
                    tempDefLoc = tempDefLoc,
                    singleDefExpr = singleDefExpr,
                    arrayLenTargetOf = ::arrayLenTargetOf,
                ) ?: continue

                // Verify incBlkIdx executes at most once per hdrIdx visit (not inside an inner loop!)
                if (canReenterWithout(incBlkIdx, hdrIdx)) continue

                // Verify no signed overflow possible when incrementing: bound <= Int.MAX_VALUE - (step - 1)
                val safeNoOverflow = if (incStep == 1) {
                    true // Since iv < bound <= Int.MAX_VALUE (or iv <= bound < Int.MAX_VALUE), iv + 1 cannot overflow!
                } else {
                    bound.constBound != null && bound.constBound <= Int.MAX_VALUE - incStep
                }
                if (!safeNoOverflow) continue

                inductionVars += InductionVarInfo(
                    localId = lid,
                    headerBlockId = hdrBlk.id,
                    bodyEntryBlockId = fn.blocks[bodyEntryIdx].id,
                    headerSnapshotTemps = hdrSnapshots,
                    initValue = initConst,
                    step = incStep,
                    isInclusive = bound.inclusive,
                    upperConst = bound.constBound,
                    upperArrayKey = bound.arrKey,
                    upperArrayType = bound.arrType,
                )
            }

            // Pattern 2: Inclusive `for (i in 0..end)` (`start <= end` guard in preheader, `i == end` exit in step block)
            if (incStep == 1) {
                val initBlk = fn.blocks[initBlkIdx]
                val preSucc = (initBlk.terminator as? IrTerminator.Goto)?.targetBlockId?.let { blockIdxById[it] }
                if (preSucc != null && dominates(initBlkIdx, preSucc) && dominates(preSucc, incBlkIdx)) {
                    // Check if initBlk is gated by `initConst <= end` on its single pred!
                    if (preds[initBlkIdx].size == 1) {
                        val guardIdx = preds[initBlkIdx][0]
                        val guardTerm = fn.blocks[guardIdx].terminator as? IrTerminator.Branch
                        if (guardTerm != null && guardTerm.trueBlockId != guardTerm.falseBlockId) {
                            val guardPol = if (blockIdxById[guardTerm.trueBlockId] == initBlkIdx) true
                            else if (blockIdxById[guardTerm.falseBlockId] == initBlkIdx) false else null
                            // And check if incBlkIdx is gated by `iv != end` on its single pred!
                            if (guardPol != null && preds[incBlkIdx].size == 1) {
                                val stepIdx = preds[incBlkIdx][0]
                                val stepTerm = fn.blocks[stepIdx].terminator as? IrTerminator.Branch
                                if (stepTerm != null && stepTerm.trueBlockId != stepTerm.falseBlockId) {
                                    val stepPol = if (blockIdxById[stepTerm.trueBlockId] == incBlkIdx) true
                                    else if (blockIdxById[stepTerm.falseBlockId] == incBlkIdx) false else null
                                    if (stepPol != null) {
                                        val endAtom = extractInclusiveLoopEnd(
                                            guardCond = guardTerm.condition,
                                            guardPol = guardPol,
                                            stepCond = stepTerm.condition,
                                            stepPol = stepPol,
                                            initConst = initConst,
                                            lid = lid,
                                            tempDefCount = tempDefCount,
                                            singleDefExpr = singleDefExpr,
                                            singleDefAssign = singleDefAssign,
                                        )
                                        if (endAtom != null && !canReenterWithout(incBlkIdx, stepIdx)) {
                                            var upperC: Int? = null
                                            var upperArr: Pair<ValKey, IrType.IntArray?>? = null
                                            if (endAtom is IrAtom.ConstI32 && endAtom.value < Int.MAX_VALUE) {
                                                upperC = endAtom.value
                                            } else if (endAtom is IrAtom.TempRef && tempDefCount[endAtom.tempId] == 1) {
                                                val ee = singleDefExpr[endAtom.tempId]
                                                if (ee is IrExpr.Binary && ee.op == IrBinaryOp.SUB && ee.right is IrAtom.ConstI32 && ee.right.value == 1) {
                                                    upperArr = arrayLenTargetOf(ee.left)
                                                }
                                            }
                                            if (upperC != null || upperArr != null) {
                                                inductionVars += InductionVarInfo(
                                                    localId = lid,
                                                    headerBlockId = fn.blocks[preSucc].id,
                                                    bodyEntryBlockId = fn.blocks[preSucc].id,
                                                    headerSnapshotTemps = emptySet(),
                                                    initValue = initConst,
                                                    step = 1,
                                                    isInclusive = true,
                                                    upperConst = upperC,
                                                    upperArrayKey = upperArr?.first,
                                                    upperArrayType = upperArr?.second,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Helper: check if `idxAtom` is provably in-bounds for `arrAtom` at `(bIdx, sIdx)`.
        fun isProvenInBounds(bIdx: Int, sIdx: Int, arrAtom: IrAtom, idxAtom: IrAtom): Boolean {
            val allocLen = directAllocLenOf(arrAtom)
            val arrKey = canonicalArrayKey(arrAtom)
            val arrKeyImmutable = arrKey == null || arrKey !is ValKey.Local || isImmutableLocal(arrKey.id)

            // Proof A: direct constant index on AllocIntArray
            if (idxAtom is IrAtom.ConstI32 && allocLen != null && idxAtom.value >= 0 && idxAtom.value < allocLen) {
                return true
            }

            // Proof B: index 0 dominated by len > 0
            if (idxAtom is IrAtom.ConstI32 && idxAtom.value == 0 && arrKey != null && arrKeyImmutable) {
                if (nonEmptyArrayFacts.any { (tIdx, k) ->
                    k == arrKey && dominates(tIdx, bIdx) &&
                        (arrKey !is ValKey.Local || isLocalUnmodifiedBetween(tIdx, bIdx, sIdx, arrKey.id))
                }) {
                    return true
                }
            }

            // Proof C: Induction variable dominating this block
            for (iv in inductionVars) {
                val bodyIdx = blockIdxById[iv.bodyEntryBlockId] ?: continue
                if (!dominates(bodyIdx, bIdx)) continue
                val matchesIdx = (idxAtom is IrAtom.TempRef && idxAtom.tempId in iv.headerSnapshotTemps) ||
                    (idxAtom is IrAtom.LocalRef && idxAtom.localId == iv.localId && isLocalUnmodifiedBetween(bodyIdx, bIdx, sIdx, iv.localId))
                if (!matchesIdx) continue

                val hdrIdx = blockIdxById[iv.headerBlockId]
                val arrStableInLoop = arrKey != null && arrKeyImmutable && (
                    arrKey !is ValKey.Local || (
                        (hdrIdx == null || localWrites[arrKey.id].orEmpty().none { (wb, _, _) -> dominates(hdrIdx, wb) }) &&
                            isLocalUnmodifiedBetween(bodyIdx, bIdx, sIdx, arrKey.id)
                        )
                    )
                val upperOk = when {
                    iv.upperConst != null && allocLen != null ->
                        if (iv.isInclusive) iv.upperConst < allocLen else iv.upperConst <= allocLen
                    iv.upperArrayKey != null && arrKey != null && iv.upperArrayKey == arrKey && arrStableInLoop -> true
                    // Eager map/copy: `outArr = AllocIntArray(bound)`, loop runs `0 until srcArr.len` where `srcArr.fixedLength <= bound`!
                    !iv.isInclusive && iv.upperArrayType != null && allocLen != null &&
                        iv.upperArrayType.fixedLength != null && iv.upperArrayType.fixedLength <= allocLen -> true
                    else -> false
                }
                if (upperOk) return true
            }

            // Proof D: Explicit branch-guarded `0 <= idx` AND `idx < arr.len` (or `idx < constN <= allocLen`)
            val idxKey = valKeyOf(idxAtom)
            if (idxKey != null) {
                fun factValidAt(targetIdx: Int, k: ValKey): Boolean {
                    if (k != idxKey || !dominates(targetIdx, bIdx)) return false
                    return if (k is ValKey.Local) isLocalUnmodifiedBetween(targetIdx, bIdx, sIdx, k.id) else true
                }
                val hasLower = nonNegFacts.any { (tIdx, k) -> factValidAt(tIdx, k) }
                if (hasLower) {
                    val hasUpperConst = allocLen != null && upperConstFacts.any { (tIdx, k, excl) ->
                        excl <= allocLen && factValidAt(tIdx, k)
                    }
                    if (hasUpperConst) return true
                    val hasUpperArr = upperArrLenFacts.any { (tIdx, k, pair) ->
                        val arrFixed = pair.second?.fixedLength
                        val arrMatchesStable = arrKey != null && pair.first == arrKey && arrKeyImmutable &&
                            (arrKey !is ValKey.Local || isLocalUnmodifiedBetween(tIdx, bIdx, sIdx, arrKey.id))
                        factValidAt(tIdx, k) && (
                            arrMatchesStable ||
                                (allocLen != null && arrFixed != null && arrFixed <= allocLen)
                            )
                    }
                    if (hasUpperArr) return true
                }
            }
            return false
        }

        // Helper: check if `operand` of `UnwrapNullable` is provably non-null at `(bIdx, sIdx)`.
        fun isProvenNonNull(bIdx: Int, sIdx: Int, operand: IrAtom): Boolean {
            if (operand is IrAtom.TempRef && tempDefCount[operand.tempId] == 1) {
                if (singleDefExpr[operand.tempId] is IrExpr.WrapNullable) return true
            }
            val directKey = valKeyOf(operand)
            val snapLocal: Triple<Int, Int, Int>? = if (operand is IrAtom.TempRef && tempDefCount[operand.tempId] == 1) {
                val src = singleDefAssign[operand.tempId]
                val loc = tempDefLoc[operand.tempId]
                if (src is IrAtom.LocalRef && loc != null) Triple(src.localId, loc.first, loc.second) else null
            } else null
            val snapOtherKey: ValKey? = if (operand is IrAtom.TempRef && tempDefCount[operand.tempId] == 1) {
                val src = singleDefAssign[operand.tempId]
                if (src != null && src !is IrAtom.LocalRef) valKeyOf(src) else null
            } else null
            for ((tIdx, k) in nonNullFacts) {
                if (!dominates(tIdx, bIdx)) continue
                if (k == directKey) {
                    if (k !is ValKey.Local || isLocalUnmodifiedBetween(tIdx, bIdx, sIdx, k.id)) return true
                } else if (k == snapOtherKey) {
                    return true
                } else if (snapLocal != null && k is ValKey.Local && k.id == snapLocal.first) {
                    val (lid, snapBlk, snapStmt) = snapLocal
                    if ((isImmutableLocal(lid) && (localWrites[lid]?.size ?: 0) <= 1) ||
                        (dominates(tIdx, snapBlk) && isLocalUnmodifiedBetween(tIdx, snapBlk, snapStmt, lid))
                    ) {
                        return true
                    }
                }
            }
            return false
        }

        // 5. Prove `skipZeroInit = true` on `AllocIntArray` immediately followed by unconditional full `0 until len` overwrite loop
        val skipZeroInitAllocs = HashSet<Pair<Int, Int>>() // (blockIdx, stmtIdx)
        for ((bIdx, blk) in fn.blocks.withIndex()) {
            if (!reachableMask.get(bIdx)) continue
            for ((sIdx, stmt) in blk.statements.withIndex()) {
                if (stmt is IrStmt.AllocIntArray && !stmt.skipZeroInit) {
                    if (stmt.length == 0 || canSkipZeroInit(
                            fn = fn,
                            allocBlkIdx = bIdx,
                            allocStmtIdx = sIdx,
                            alloc = stmt,
                            blockIdxById = blockIdxById,
                            preds = preds,
                            succs = succs,
                            dom = dom,
                            localById = localById,
                            addrTakenLocals = addrTakenLocals,
                            tempDefCount = tempDefCount,
                            singleDefExpr = singleDefExpr,
                            singleDefAssign = singleDefAssign,
                        )
                    ) {
                        skipZeroInitAllocs += bIdx to sIdx
                    }
                }
            }
        }

        // 6. Rewrite blocks with eliminated checks & skipZeroInit flags
        val updatedBlocks = fn.blocks.mapIndexed { bIdx, blk ->
            if (!reachableMask.get(bIdx)) return@mapIndexed blk
            var modified = false
            val stmts = blk.statements.mapIndexed { sIdx, stmt ->
                when (stmt) {
                    is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                        is IrExpr.ArrayGet -> if (e.boundsChecked && isProvenInBounds(bIdx, sIdx, e.array, e.index)) {
                            modified = true
                            stmt.copy(expr = e.copy(boundsChecked = false))
                        } else stmt
                        is IrExpr.UnwrapNullable -> if (e.checked && isProvenNonNull(bIdx, sIdx, e.operand)) {
                            modified = true
                            stmt.copy(expr = e.copy(checked = false))
                        } else stmt
                        else -> stmt
                    }
                    is IrStmt.ArraySet -> if (stmt.boundsChecked && isProvenInBounds(bIdx, sIdx, stmt.array, stmt.index)) {
                        modified = true
                        stmt.copy(boundsChecked = false)
                    } else stmt
                    is IrStmt.AllocIntArray -> if (!stmt.skipZeroInit && (bIdx to sIdx) in skipZeroInitAllocs) {
                        modified = true
                        stmt.copy(skipZeroInit = true)
                    } else stmt
                    else -> stmt
                }
            }
            if (modified) blk.copy(statements = stmts) else blk
        }
        return fn.copy(blocks = updatedBlocks)
    }

    private data class UpperBoundMatch(
        val inclusive: Boolean,
        val constBound: Int?,
        val arrKey: ValKey?,
        val arrType: IrType.IntArray?,
    )

    private fun extractUpperBoundFromCond(
        condAtom: IrAtom,
        polarity: Boolean,
        lid: Int,
        hdrIdx: Int,
        hdrSnapshots: Set<Int>,
        tempDefCount: Map<Int, Int>,
        tempDefLoc: Map<Int, Pair<Int, Int>>,
        singleDefExpr: Map<Int, IrExpr>,
        arrayLenTargetOf: (IrAtom) -> Pair<ValKey, IrType.IntArray?>?,
    ): UpperBoundMatch? {
        if (condAtom !is IrAtom.TempRef || tempDefCount[condAtom.tempId] != 1) return null
        if (tempDefLoc[condAtom.tempId]?.first != hdrIdx) return null
        val e = singleDefExpr[condAtom.tempId] ?: return null
        if (e is IrExpr.Unary && e.op == IrUnaryOp.NOT) {
            return extractUpperBoundFromCond(e.operand, !polarity, lid, hdrIdx, hdrSnapshots, tempDefCount, tempDefLoc, singleDefExpr, arrayLenTargetOf)
        }
        if (e !is IrExpr.Binary) return null
        val op = if (polarity) e.op else negateRelOp(e.op) ?: return null
        fun isIv(a: IrAtom): Boolean =
            (a is IrAtom.LocalRef && a.localId == lid) || (a is IrAtom.TempRef && a.tempId in hdrSnapshots)

        val (boundAtom, inclusive) = when {
            isIv(e.left) && op == IrBinaryOp.LT -> e.right to false
            isIv(e.left) && op == IrBinaryOp.LE -> e.right to true
            isIv(e.right) && op == IrBinaryOp.GT -> e.left to false
            isIv(e.right) && op == IrBinaryOp.GE -> e.left to true
            else -> return null
        }

        if (boundAtom is IrAtom.ConstI32) {
            if (inclusive && boundAtom.value == Int.MAX_VALUE) return null
            return UpperBoundMatch(inclusive, boundAtom.value, null, null)
        }
        if (!inclusive) {
            val arrT = arrayLenTargetOf(boundAtom) ?: return null
            return UpperBoundMatch(false, null, arrT.first, arrT.second)
        }
        if (boundAtom is IrAtom.TempRef && tempDefCount[boundAtom.tempId] == 1) {
            val be = singleDefExpr[boundAtom.tempId]
            if (be is IrExpr.Binary && be.op == IrBinaryOp.SUB && be.right is IrAtom.ConstI32 && be.right.value == 1) {
                val arrT = arrayLenTargetOf(be.left) ?: return null
                return UpperBoundMatch(true, null, arrT.first, arrT.second)
            }
        }
        return null
    }

    private fun extractInclusiveLoopEnd(
        guardCond: IrAtom,
        guardPol: Boolean,
        stepCond: IrAtom,
        stepPol: Boolean,
        initConst: Int,
        lid: Int,
        tempDefCount: Map<Int, Int>,
        singleDefExpr: Map<Int, IrExpr>,
        singleDefAssign: Map<Int, IrAtom>,
    ): IrAtom? {
        // Expect guardCond (with guardPol) == (initConst <= endAtom) and stepCond (with stepPol) == (iv != endAtom)
        if (guardCond !is IrAtom.TempRef || tempDefCount[guardCond.tempId] != 1) return null
        val ge = singleDefExpr[guardCond.tempId] as? IrExpr.Binary ?: return null
        val gOp = if (guardPol) ge.op else negateRelOp(ge.op) ?: return null
        val guardEnd: IrAtom = when {
            ge.left is IrAtom.ConstI32 && ge.left.value == initConst && gOp == IrBinaryOp.LE -> ge.right
            ge.right is IrAtom.ConstI32 && ge.right.value == initConst && gOp == IrBinaryOp.GE -> ge.left
            else -> return null
        }

        if (stepCond !is IrAtom.TempRef || tempDefCount[stepCond.tempId] != 1) return null
        val se = singleDefExpr[stepCond.tempId] as? IrExpr.Binary ?: return null
        val sOp = if (stepPol) se.op else negateRelOp(se.op) ?: return null
        if (sOp != IrBinaryOp.NE) return null
        fun isIv(a: IrAtom): Boolean =
            (a is IrAtom.LocalRef && a.localId == lid) ||
                (a is IrAtom.TempRef && tempDefCount[a.tempId] == 1 &&
                    singleDefAssign[a.tempId].let { it is IrAtom.LocalRef && it.localId == lid })
        val stepEnd: IrAtom = when {
            isIv(se.left) -> se.right
            isIv(se.right) -> se.left
            else -> return null
        }
        return if (stepEnd == guardEnd) guardEnd else null
    }

    private fun canSkipZeroInit(
        fn: IrFunction,
        allocBlkIdx: Int,
        allocStmtIdx: Int,
        alloc: IrStmt.AllocIntArray,
        blockIdxById: Map<Int, Int>,
        preds: Array<IntArray>,
        succs: Array<IntArray>,
        dom: Array<BitSet>,
        localById: Map<Int, IrLocal>,
        addrTakenLocals: Set<Int>,
        tempDefCount: Map<Int, Int>,
        singleDefExpr: Map<Int, IrExpr>,
        singleDefAssign: Map<Int, IrAtom>,
    ): Boolean {
        val allocBlk = fn.blocks[allocBlkIdx]
        val arrTemps = hashSetOf(alloc.destTempId)
        val arrLocals = HashSet<Int>()

        fun isArrAtom(a: IrAtom): Boolean =
            (a is IrAtom.TempRef && a.tempId in arrTemps) || (a is IrAtom.LocalRef && a.localId in arrLocals)

        fun stmtReadsOrEscapesArr(stmt: IrStmt, allowArrayLen: Boolean): Boolean {
            var bad = false
            fun chk(a: IrAtom?) {
                if (a != null && isArrAtom(a)) bad = true
            }
            when (stmt) {
                is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                    is IrExpr.ArrayLen -> if (!allowArrayLen) chk(e.array)
                    is IrExpr.Atom -> chk(e.atom)
                    is IrExpr.Unary -> chk(e.operand)
                    is IrExpr.Binary -> { chk(e.left); chk(e.right) }
                    is IrExpr.Cast -> chk(e.operand)
                    is IrExpr.ArrayGet -> { chk(e.array); chk(e.index) }
                    is IrExpr.WrapNullable -> chk(e.value)
                    is IrExpr.IsNull -> chk(e.operand)
                    is IrExpr.UnwrapNullable -> chk(e.operand)
                    is IrExpr.FieldGet -> chk(e.target)
                    is IrExpr.ConstructStructVal -> e.fieldValues.forEach(::chk)
                    is IrExpr.AddrOfLocal -> if (e.localId in arrLocals) bad = true
                    is IrExpr.LoadCell -> chk(e.cell)
                    is IrExpr.StrUtf16Len -> chk(e.str)
                    is IrExpr.StrByteLen -> chk(e.str)
                    is IrExpr.StrEq -> { chk(e.left); chk(e.right) }
                    is IrExpr.SliceView -> { chk(e.array); chk(e.length) }
                }
                is IrStmt.AssignTemp -> chk(stmt.value)
                is IrStmt.StoreLocal -> chk(stmt.value)
                is IrStmt.StoreGlobal -> chk(stmt.value)
                is IrStmt.AllocIntArray -> Unit
                is IrStmt.ArraySet -> { chk(stmt.array); chk(stmt.index); chk(stmt.value) }
                is IrStmt.AllocStruct -> stmt.fieldValues.forEach(::chk)
                is IrStmt.FieldSet -> { chk(stmt.target); chk(stmt.value) }
                is IrStmt.StoreCell -> { chk(stmt.cell); chk(stmt.value) }
                is IrStmt.FormatString -> stmt.parts.forEach(::chk)
                is IrStmt.RegisterCallback -> stmt.capturedAtoms.forEach(::chk)
                is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> Unit
                is IrStmt.Call -> stmt.args.forEach(::chk)
                is IrStmt.IntrinsicCall -> stmt.args.forEach(::chk)
                is IrStmt.EnterReclaimScope,
                is IrStmt.ExitReclaimScope,
                is IrStmt.BeginBorrow,
                is IrStmt.EndBorrow,
                is IrStmt.SurrenderValue,
                -> Unit
            }
            return bad
        }

        // Track locals initialized to 0 in allocBlk before loop entry, and verify no reads/escapes of arr after allocStmtIdx.
        val zeroInitLocals = HashMap<Int, Boolean>()
        for (i in 0 until allocStmtIdx) {
            val st = allocBlk.statements[i]
            if (st is IrStmt.StoreLocal) {
                zeroInitLocals[st.localId] = (st.value is IrAtom.ConstI32 && st.value.value == 0)
            }
        }
        for (i in (allocStmtIdx + 1) until allocBlk.statements.size) {
            val st = allocBlk.statements[i]
            when {
                st is IrStmt.AssignTemp && isArrAtom(st.value) -> {
                    if (tempDefCount[st.tempId] != 1) return false
                    arrTemps += st.tempId
                }
                st is IrStmt.EvalTemp && st.expr is IrExpr.Atom && isArrAtom(st.expr.atom) -> {
                    if (tempDefCount[st.tempId] != 1) return false
                    arrTemps += st.tempId
                }
                st is IrStmt.StoreLocal && isArrAtom(st.value) -> {
                    val loc = localById[st.localId]
                    if (loc == null || loc.isMutable || st.localId in addrTakenLocals || st.localId in arrLocals) return false
                    arrLocals += st.localId
                }
                st is IrStmt.StoreLocal -> {
                    if (st.localId in arrLocals) return false
                    zeroInitLocals[st.localId] = (st.value is IrAtom.ConstI32 && st.value.value == 0)
                }
                else -> if (stmtReadsOrEscapesArr(st, allowArrayLen = true)) return false
            }
        }
        val gotoHdr = allocBlk.terminator as? IrTerminator.Goto ?: return false
        val hdrIdx = blockIdxById[gotoHdr.targetBlockId] ?: return false
        val hdrBlk = fn.blocks[hdrIdx]

        // Header must be `Branch(iv < length, bodyBlk, exitBlk)` (or reversed) with unique entry into bodyBlk.
        val hdrTerm = hdrBlk.terminator as? IrTerminator.Branch ?: return false
        if (hdrTerm.trueBlockId == hdrTerm.falseBlockId) return false
        val tIdx = blockIdxById[hdrTerm.trueBlockId] ?: return false
        val fIdx = blockIdxById[hdrTerm.falseBlockId] ?: return false

        // Find candidate iv local initialized to 0 in allocBlk and tested against `alloc.length` in hdrBlk
        var matchedIv: Int? = null
        var bodyEntryIdx = -1
        var exitIdx = -1
        val hdrSnapshots = HashSet<Int>()

        for ((lid, isZero) in zeroInitLocals) {
            if (!isZero || lid in addrTakenLocals) continue
            val loc = localById[lid] ?: continue
            if (loc.type !== IrType.I32) continue
            val snaps = HashSet<Int>()
            for (st in hdrBlk.statements) {
                if (st is IrStmt.EvalTemp && st.expr is IrExpr.Atom && st.expr.atom is IrAtom.LocalRef && st.expr.atom.localId == lid && tempDefCount[st.tempId] == 1) {
                    snaps += st.tempId
                } else if (st is IrStmt.AssignTemp && st.value is IrAtom.LocalRef && st.value.localId == lid && tempDefCount[st.tempId] == 1) {
                    snaps += st.tempId
                }
            }
            fun condMatchesFullLen(pol: Boolean): Boolean {
                val c = hdrTerm.condition
                if (c !is IrAtom.TempRef || tempDefCount[c.tempId] != 1) return false
                val e = singleDefExpr[c.tempId] as? IrExpr.Binary ?: return false
                val op = if (pol) e.op else negateRelOp(e.op) ?: return false
                fun isIv(a: IrAtom): Boolean = (a is IrAtom.LocalRef && a.localId == lid) || (a is IrAtom.TempRef && a.tempId in snaps)
                fun isExactLen(a: IrAtom): Boolean =
                    (a is IrAtom.ConstI32 && a.value == alloc.length) ||
                        (a is IrAtom.TempRef && tempDefCount[a.tempId] == 1 &&
                            singleDefExpr[a.tempId].let { it is IrExpr.ArrayLen && isArrAtom(it.array) })
                return (isIv(e.left) && op == IrBinaryOp.LT && isExactLen(e.right)) ||
                    (isIv(e.right) && op == IrBinaryOp.GT && isExactLen(e.left))
            }
            if (condMatchesFullLen(true) && preds[tIdx].size == 1 && preds[tIdx][0] == hdrIdx) {
                matchedIv = lid; bodyEntryIdx = tIdx; exitIdx = fIdx; hdrSnapshots.addAll(snaps); break
            } else if (condMatchesFullLen(false) && preds[fIdx].size == 1 && preds[fIdx][0] == hdrIdx) {
                matchedIv = lid; bodyEntryIdx = fIdx; exitIdx = tIdx; hdrSnapshots.addAll(snaps); break
            }
        }
        val ivLid = matchedIv ?: return false

        // Header must have no reads/escapes of arr (except ArrayLen) and no writes to ivLid or arrLocals
        for (st in hdrBlk.statements) {
            if (st is IrStmt.StoreLocal && (st.localId == ivLid || st.localId in arrLocals)) return false
            if (stmtReadsOrEscapesArr(st, allowArrayLen = true)) return false
        }

        // Collect all blocks reachable from bodyEntryIdx without passing through hdrIdx!
        // Reject if ANY block exits the loop (jumps to exitIdx or Return, or escapes hdrIdx's dominance!).
        val bodyBlocks = LinkedHashSet<Int>()
        val q = ArrayDeque<Int>()
        bodyBlocks += bodyEntryIdx
        q.addLast(bodyEntryIdx)
        var hasBackEdge = false
        while (q.isNotEmpty()) {
            val u = q.removeFirst()
            if (!dom[u].get(bodyEntryIdx)) return false
            val term = fn.blocks[u].terminator
            when (term) {
                is IrTerminator.Return -> return false // early return leaves tail uninitialized!
                is IrTerminator.Fault -> Unit // trap halts program immediately; never reads uninit memory
                is IrTerminator.Goto, is IrTerminator.Branch, is IrTerminator.Switch -> {
                    for (v in succs[u]) {
                        if (v == hdrIdx) {
                            hasBackEdge = true
                        } else if (v == exitIdx) {
                            return false // early break leaves tail uninitialized!
                        } else if (bodyBlocks.add(v)) {
                            q.addLast(v)
                        }
                    }
                }
            }
        }
        if (!hasBackEdge) return false

        // Verify hdrIdx has ONLY predecessors allocBlkIdx and blocks inside bodyBlocks!
        for (p in preds[hdrIdx]) {
            if (p != allocBlkIdx && p !in bodyBlocks) return false
        }

        // Now verify EVERY path from bodyEntryIdx to hdrIdx:
        // (1) NEVER reads or escapes arr (except ArraySet(arr, iv, _)),
        // (2) Executes ArraySet(arr, iv, _) BEFORE iv is incremented,
        // (3) Increments iv by EXACTLY +1 once and never modifies iv otherwise!
        // Run forward must-state analysis over bodyBlocks: state = (writtenArr: Boolean, incCount: Int in {0, 1, 2+})
        // Actually even cleaner: verify each block's effect on (wroteArr, incCount) and verify all paths reaching hdrIdx have wroteArr=true && incCount==1!
        val blkWrote = HashMap<Int, Boolean>()
        val blkInc = HashMap<Int, Int>()
        for (u in bodyBlocks) {
            var wrote = false
            var incs = 0
            for (st in fn.blocks[u].statements) {
                when (st) {
                    is IrStmt.ArraySet -> {
                        if (isArrAtom(st.array)) {
                            // Value expression must not reference arr; index must be current iv (before increment)!
                            if (isArrAtom(st.value) || isArrAtom(st.index)) return false
                            val idxIsCurIv = incs == 0 && (
                                (st.index is IrAtom.TempRef && st.index.tempId in hdrSnapshots) ||
                                    (st.index is IrAtom.LocalRef && st.index.localId == ivLid)
                                )
                            if (idxIsCurIv) wrote = true
                        } else {
                            if (stmtReadsOrEscapesArr(st, allowArrayLen = false)) return false
                        }
                    }
                    is IrStmt.StoreLocal -> {
                        if (st.localId in arrLocals || isArrAtom(st.value)) return false
                        if (st.localId == ivLid) {
                            val v = st.value
                            val isPlusOne = v is IrAtom.TempRef && tempDefCount[v.tempId] == 1 &&
                                singleDefExpr[v.tempId].let { e ->
                                    if (e is IrExpr.Binary && e.op == IrBinaryOp.ADD) {
                                        val isCurIv = { a: IrAtom ->
                                            (a is IrAtom.LocalRef && a.localId == ivLid) ||
                                                (a is IrAtom.TempRef && a.tempId in hdrSnapshots) ||
                                                (a is IrAtom.TempRef && tempDefCount[a.tempId] == 1 &&
                                                    singleDefAssign[a.tempId].let { it is IrAtom.LocalRef && it.localId == ivLid })
                                        }
                                        (isCurIv(e.left) && e.right is IrAtom.ConstI32 && e.right.value == 1) ||
                                            (isCurIv(e.right) && e.left is IrAtom.ConstI32 && e.left.value == 1)
                                    } else false
                                }
                            if (!isPlusOne) return false
                            incs++
                        }
                    }
                    else -> if (stmtReadsOrEscapesArr(st, allowArrayLen = true)) return false
                }
            }
            if (incs > 1) return false
            blkWrote[u] = wrote
            blkInc[u] = incs
        }

        // Propagate path states `(wrote, incs)` across acyclic/reducible bodyBlocks to hdrIdx.
        // State bitmask: bit 0 = (wrote=F, inc=0), bit 1 = (wrote=T, inc=0), bit 2 = (wrote=F, inc=1), bit 3 = (wrote=T, inc=1), bit 4 = invalid (inc>=2 or write-after-inc)
        val inMask = HashMap<Int, Int>()
        inMask[bodyEntryIdx] = 1 // starts at (wrote=F, inc=0)
        var hdrInMask = 0
        var stChanged = true
        var stIter = 0
        while (stChanged && stIter < bodyBlocks.size + 4) {
            stChanged = false
            stIter++
            for (u in bodyBlocks) {
                val m = inMask[u] ?: continue
                val w = blkWrote.getValue(u)
                val inc = blkInc.getValue(u)
                var outM = 0
                for (bit in 0..4) {
                    if ((m and (1 shl bit)) == 0) continue
                    if (bit == 4) { outM = outM or (1 shl 4); continue }
                    val prevW = (bit and 1) != 0
                    val prevInc = (bit ushr 1) and 1
                    val nextInc = prevInc + inc
                    if (nextInc > 1 || (prevInc > 0 && w)) {
                        outM = outM or (1 shl 4)
                    } else {
                        val nextW = prevW || w
                        outM = outM or (1 shl ((if (nextW) 1 else 0) or (nextInc shl 1)))
                    }
                }
                for (v in succs[u]) {
                    if (v == hdrIdx) {
                        val nextH = hdrInMask or outM
                        if (nextH != hdrInMask) { hdrInMask = nextH; stChanged = true }
                    } else if (v in bodyBlocks) {
                        val prevV = inMask[v] ?: 0
                        val nextV = prevV or outM
                        if (nextV != prevV) { inMask[v] = nextV; stChanged = true }
                    }
                }
            }
        }
        // ALL back-edges into hdrIdx MUST have strictly state bit 3 (`wrote=true && inc==1`) and NO other bit!
        return !stChanged && hdrInMask == (1 shl 3)
    }

    private fun negateRelOp(op: IrBinaryOp): IrBinaryOp? = when (op) {
        IrBinaryOp.EQ -> IrBinaryOp.NE
        IrBinaryOp.NE -> IrBinaryOp.EQ
        IrBinaryOp.LT -> IrBinaryOp.GE
        IrBinaryOp.LE -> IrBinaryOp.GT
        IrBinaryOp.GT -> IrBinaryOp.LE
        IrBinaryOp.GE -> IrBinaryOp.LT
        else -> null
    }

    // =========================================================================
    // Pass 4: CFG Cleanup, Iterative Pure DCE & Dense Temp/Local Compaction
    // =========================================================================
    private fun cfgCleanupAndDce(fn: IrFunction): IrFunction {
        if (fn.blocks.isEmpty()) return fn
        var blocks = fn.blocks

        // 4a. Simplify degenerate terminators + thread empty Goto trampolines + prune unreachable + merge single-pred fallthroughs
        var cfgChanged = true
        while (cfgChanged) {
            cfgChanged = false

            // 1. Simplify terminators
            blocks = blocks.map { b ->
                val nt = simplifyTerminator(b.terminator)
                if (nt != b.terminator) { cfgChanged = true; b.copy(terminator = nt) } else b
            }

            // 2. Thread empty Goto trampolines
            val byId = blocks.associateBy { it.id }
            val entryId = blocks.first().id
            fun resolveTrampoline(startId: Int): Int {
                var cur = startId
                val seen = HashSet<Int>()
                while (seen.add(cur)) {
                    val b = byId[cur] ?: break
                    if (b.id != entryId && b.statements.isEmpty() && b.terminator is IrTerminator.Goto) {
                        cur = b.terminator.targetBlockId
                    } else {
                        break
                    }
                }
                return cur
            }
            blocks = blocks.map { b ->
                val nt = when (val t = b.terminator) {
                    is IrTerminator.Goto -> {
                        val r = resolveTrampoline(t.targetBlockId)
                        if (r != t.targetBlockId) t.copy(targetBlockId = r) else t
                    }
                    is IrTerminator.Branch -> {
                        val rt = resolveTrampoline(t.trueBlockId)
                        val rf = resolveTrampoline(t.falseBlockId)
                        if (rt != t.trueBlockId || rf != t.falseBlockId) t.copy(trueBlockId = rt, falseBlockId = rf) else t
                    }
                    is IrTerminator.Switch -> {
                        val rd = resolveTrampoline(t.defaultBlockId)
                        var anyC = rd != t.defaultBlockId
                        val rc = t.cases.map { (k, target) ->
                            val r = resolveTrampoline(target)
                            if (r != target) anyC = true
                            k to r
                        }
                        if (anyC) t.copy(cases = rc, defaultBlockId = rd) else t
                    }
                    else -> t
                }
                if (nt != b.terminator) { cfgChanged = true; b.copy(terminator = nt) } else b
            }

            // 3. Drop unreachable blocks
            val reach = LinkedHashSet<Int>()
            val q = ArrayDeque<Int>()
            val curById = blocks.associateBy { it.id }
            reach += entryId
            q.addLast(entryId)
            while (q.isNotEmpty()) {
                val bid = q.removeFirst()
                val blk = curById[bid] ?: continue
                when (val t = blk.terminator) {
                    is IrTerminator.Goto -> if (reach.add(t.targetBlockId)) q.addLast(t.targetBlockId)
                    is IrTerminator.Branch -> {
                        if (reach.add(t.trueBlockId)) q.addLast(t.trueBlockId)
                        if (reach.add(t.falseBlockId)) q.addLast(t.falseBlockId)
                    }
                    is IrTerminator.Switch -> {
                        for ((_, target) in t.cases) {
                            if (reach.add(target)) q.addLast(target)
                        }
                        if (reach.add(t.defaultBlockId)) q.addLast(t.defaultBlockId)
                    }
                    else -> Unit
                }
            }
            if (reach.size < blocks.size) {
                blocks = blocks.filter { it.id in reach }
                cfgChanged = true
            }

            // 4. Merge single-predecessor fallthrough blocks (A -> B where predEdgeCount[B] == 1 and B != entryId)
            val predEdgeCount = HashMap<Int, Int>(blocks.size * 2)
            for (b in blocks) {
                when (val t = b.terminator) {
                    is IrTerminator.Goto -> predEdgeCount[t.targetBlockId] = (predEdgeCount[t.targetBlockId] ?: 0) + 1
                    is IrTerminator.Branch -> {
                        predEdgeCount[t.trueBlockId] = (predEdgeCount[t.trueBlockId] ?: 0) + 1
                        predEdgeCount[t.falseBlockId] = (predEdgeCount[t.falseBlockId] ?: 0) + 1
                    }
                    is IrTerminator.Switch -> {
                        for ((_, target) in t.cases) {
                            predEdgeCount[target] = (predEdgeCount[target] ?: 0) + 1
                        }
                        predEdgeCount[t.defaultBlockId] = (predEdgeCount[t.defaultBlockId] ?: 0) + 1
                    }
                    else -> Unit
                }
            }
            val blockMap = blocks.associateByTo(LinkedHashMap()) { it.id }
            val mergedAway = HashSet<Int>()
            for (b in blocks) {
                if (b.id in mergedAway) continue
                var cur = blockMap.getValue(b.id)
                while (true) {
                    val gt = cur.terminator as? IrTerminator.Goto ?: break
                    val targetId = gt.targetBlockId
                    if (targetId == cur.id || targetId == entryId || targetId in mergedAway) break
                    if ((predEdgeCount[targetId] ?: 0) != 1) break
                    val targetBlk = blockMap[targetId] ?: break
                    cur = cur.copy(
                        statements = cur.statements + targetBlk.statements,
                        terminator = targetBlk.terminator,
                    )
                    blockMap[cur.id] = cur
                    mergedAway += targetId
                    cfgChanged = true
                }
            }
            if (mergedAway.isNotEmpty()) {
                blocks = blocks.mapNotNull { if (it.id in mergedAway) null else blockMap.getValue(it.id) }
            }
        }

        // 4b. Iterative DCE of unread pure temps and unread non-address-taken locals
        val addrTakenLocals = HashSet<Int>()
        for (l in fn.locals) if (l.isCapturedCell) addrTakenLocals += l.id
        for (blk in blocks) {
            for (st in blk.statements) {
                if (st is IrStmt.EvalTemp && st.expr is IrExpr.AddrOfLocal) addrTakenLocals += st.expr.localId
                if (st is IrStmt.RegisterCallback) addrTakenLocals.addAll(st.capturedLocalIds)
            }
        }

        var dceChanged = true
        while (dceChanged) {
            dceChanged = false
            val readTemps = HashSet<Int>(fn.temps.size * 2)
            val readLocals = HashSet<Int>(fn.locals.size * 2)
            fun markRead(a: IrAtom?) {
                when (a) {
                    is IrAtom.TempRef -> readTemps += a.tempId
                    is IrAtom.LocalRef -> readLocals += a.localId
                    else -> Unit
                }
            }
            for (blk in blocks) {
                for (st in blk.statements) {
                    visitStmtReadAtoms(st, ::markRead)
                    if (st is IrStmt.EvalTemp && st.expr is IrExpr.AddrOfLocal) readLocals += st.expr.localId
                    if (st is IrStmt.RegisterCallback) readLocals.addAll(st.capturedLocalIds)
                }
                visitTermReadAtoms(blk.terminator, ::markRead)
            }

            blocks = blocks.map { blk ->
                var blkMod = false
                val kept = ArrayList<IrStmt>(blk.statements.size)
                for (st in blk.statements) {
                    val dead = when (st) {
                        is IrStmt.AssignTemp -> st.tempId !in readTemps
                        is IrStmt.EvalTemp -> st.tempId !in readTemps && isPureExpr(st.expr)
                        is IrStmt.StoreLocal -> st.localId !in readLocals && st.localId !in addrTakenLocals
                        else -> false
                    }
                    if (dead) {
                        blkMod = true
                        dceChanged = true
                    } else {
                        kept += st
                    }
                }
                if (blkMod) blk.copy(statements = kept) else blk
            }
        }

        // 4c. Compact unused temps and locals cleanly while maintaining 0..N-1 contiguous IDs!
        val liveTemps = HashSet<Int>(fn.temps.size * 2)
        val liveLocals = HashSet<Int>(fn.locals.size * 2)
        fun markLive(a: IrAtom?) {
            when (a) {
                is IrAtom.TempRef -> liveTemps += a.tempId
                is IrAtom.LocalRef -> liveLocals += a.localId
                else -> Unit
            }
        }
        for (blk in blocks) {
            for (st in blk.statements) {
                visitStmtReadAtoms(st, ::markLive)
                when (st) {
                    is IrStmt.EvalTemp -> {
                        liveTemps += st.tempId
                        if (st.expr is IrExpr.AddrOfLocal) liveLocals += st.expr.localId
                    }
                    is IrStmt.AssignTemp -> liveTemps += st.tempId
                    is IrStmt.StoreLocal -> liveLocals += st.localId
                    is IrStmt.AllocIntArray -> liveTemps += st.destTempId
                    is IrStmt.AllocStruct -> liveTemps += st.destTempId
                    is IrStmt.FormatString -> liveTemps += st.destTempId
                    is IrStmt.Call -> st.destTempId?.let { liveTemps += it }
                    is IrStmt.IntrinsicCall -> st.destTempId?.let { liveTemps += it }
                    is IrStmt.RegisterCallback -> liveLocals.addAll(st.capturedLocalIds)
                    else -> Unit
                }
            }
            visitTermReadAtoms(blk.terminator, ::markLive)
        }

        val needTempCompact = liveTemps.size < fn.temps.size
        val needLocalCompact = liveLocals.size < fn.locals.size
        if (!needTempCompact && !needLocalCompact) {
            return fn.copy(blocks = blocks)
        }

        val tempRemap = HashMap<Int, Int>(liveTemps.size * 2)
        val newTemps = ArrayList<IrTempDecl>(liveTemps.size)
        for (t in fn.temps) {
            if (t.id in liveTemps) {
                val nid = newTemps.size
                tempRemap[t.id] = nid
                newTemps += t.copy(id = nid)
            }
        }

        val localRemap = HashMap<Int, Int>(liveLocals.size * 2)
        val newLocals = ArrayList<IrLocal>(liveLocals.size)
        for (l in fn.locals) {
            if (l.id in liveLocals) {
                val nid = newLocals.size
                localRemap[l.id] = nid
                newLocals += l.copy(id = nid)
            }
        }

        fun rAtom(a: IrAtom): IrAtom = when (a) {
            is IrAtom.TempRef -> tempRemap[a.tempId]?.let { if (it != a.tempId) a.copy(tempId = it) else a } ?: a
            is IrAtom.LocalRef -> localRemap[a.localId]?.let { if (it != a.localId) a.copy(localId = it) else a } ?: a
            else -> a
        }

        val compactedBlocks = blocks.map { blk ->
            val newStmts = blk.statements.map { st ->
                val base = mapStmtReadAtoms(st, ::rAtom)
                when (base) {
                    is IrStmt.EvalTemp -> {
                        val nt = tempRemap[base.tempId] ?: base.tempId
                        val ne = if (base.expr is IrExpr.AddrOfLocal) {
                            val nl = localRemap[base.expr.localId] ?: base.expr.localId
                            if (nl != base.expr.localId) base.expr.copy(localId = nl) else base.expr
                        } else base.expr
                        if (nt != base.tempId || ne !== base.expr) base.copy(tempId = nt, expr = ne) else base
                    }
                    is IrStmt.AssignTemp -> {
                        val nt = tempRemap[base.tempId] ?: base.tempId
                        if (nt != base.tempId) base.copy(tempId = nt) else base
                    }
                    is IrStmt.StoreLocal -> {
                        val nl = localRemap[base.localId] ?: base.localId
                        if (nl != base.localId) base.copy(localId = nl) else base
                    }
                    is IrStmt.AllocIntArray -> {
                        val nt = tempRemap[base.destTempId] ?: base.destTempId
                        if (nt != base.destTempId) base.copy(destTempId = nt) else base
                    }
                    is IrStmt.AllocStruct -> {
                        val nt = tempRemap[base.destTempId] ?: base.destTempId
                        if (nt != base.destTempId) base.copy(destTempId = nt) else base
                    }
                    is IrStmt.FormatString -> {
                        val nt = tempRemap[base.destTempId] ?: base.destTempId
                        if (nt != base.destTempId) base.copy(destTempId = nt) else base
                    }
                    is IrStmt.Call -> {
                        val nt = base.destTempId?.let { tempRemap[it] ?: it }
                        if (nt != base.destTempId) base.copy(destTempId = nt) else base
                    }
                    is IrStmt.IntrinsicCall -> {
                        val nt = base.destTempId?.let { tempRemap[it] ?: it }
                        if (nt != base.destTempId) base.copy(destTempId = nt) else base
                    }
                    is IrStmt.RegisterCallback -> {
                        val nCaps = base.capturedLocalIds.map { localRemap[it] ?: it }
                        if (nCaps != base.capturedLocalIds) base.copy(capturedLocalIds = nCaps) else base
                    }
                    else -> base
                }
            }
            val newTerm = mapTermReadAtoms(blk.terminator, ::rAtom)
            blk.copy(statements = newStmts, terminator = newTerm)
        }

        return fn.copy(
            locals = newLocals,
            temps = newTemps,
            blocks = compactedBlocks,
        )
    }

    private fun isPureExpr(expr: IrExpr): Boolean = when (expr) {
        is IrExpr.ArrayGet -> !expr.boundsChecked
        is IrExpr.UnwrapNullable -> !expr.checked
        is IrExpr.Binary -> if (expr.op == IrBinaryOp.DIV || expr.op == IrBinaryOp.REM) {
            when (val r = expr.right) {
                is IrAtom.ConstI32 -> r.value != 0
                is IrAtom.ConstI64 -> r.value != 0L
                is IrAtom.ConstU32 -> r.value != 0u
                is IrAtom.ConstU64 -> r.value != 0uL
                else -> false
            }
        } else {
            true
        }
        else -> true
    }

    // =========================================================================
    // Generic IR Atom Visitor / Mapper Helpers
    // =========================================================================
    private fun visitExprReadAtoms(e: IrExpr, f: (IrAtom) -> Unit) {
        when (e) {
            is IrExpr.Atom -> f(e.atom)
            is IrExpr.Unary -> f(e.operand)
            is IrExpr.Binary -> { f(e.left); f(e.right) }
            is IrExpr.Cast -> f(e.operand)
            is IrExpr.ArrayLen -> f(e.array)
            is IrExpr.ArrayGet -> { f(e.array); f(e.index) }
            is IrExpr.WrapNullable -> f(e.value)
            is IrExpr.IsNull -> f(e.operand)
            is IrExpr.UnwrapNullable -> f(e.operand)
            is IrExpr.FieldGet -> f(e.target)
            is IrExpr.ConstructStructVal -> e.fieldValues.forEach(f)
            is IrExpr.AddrOfLocal -> Unit
            is IrExpr.LoadCell -> f(e.cell)
            is IrExpr.StrUtf16Len -> f(e.str)
            is IrExpr.StrByteLen -> f(e.str)
            is IrExpr.StrEq -> { f(e.left); f(e.right) }
            is IrExpr.SliceView -> { f(e.array); f(e.length) }
        }
    }

    private fun visitStmtReadAtoms(s: IrStmt, f: (IrAtom) -> Unit) {
        when (s) {
            is IrStmt.EvalTemp -> visitExprReadAtoms(s.expr, f)
            is IrStmt.AssignTemp -> f(s.value)
            is IrStmt.StoreLocal -> f(s.value)
            is IrStmt.StoreGlobal -> f(s.value)
            is IrStmt.AllocIntArray -> Unit
            is IrStmt.ArraySet -> { f(s.array); f(s.index); f(s.value) }
            is IrStmt.AllocStruct -> s.fieldValues.forEach(f)
            is IrStmt.FieldSet -> { f(s.target); f(s.value) }
            is IrStmt.StoreCell -> { f(s.cell); f(s.value) }
            is IrStmt.FormatString -> s.parts.forEach(f)
            is IrStmt.RegisterCallback -> s.capturedAtoms.forEach(f)
            is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> Unit
            is IrStmt.Call -> s.args.forEach(f)
            is IrStmt.IntrinsicCall -> s.args.forEach(f)
            is IrStmt.EnterReclaimScope, is IrStmt.ExitReclaimScope, is IrStmt.EndBorrow -> Unit
            is IrStmt.BeginBorrow -> f(s.target)
            is IrStmt.SurrenderValue -> f(s.target)
        }
    }

    private fun visitTermReadAtoms(t: IrTerminator, f: (IrAtom) -> Unit) {
        when (t) {
            is IrTerminator.Branch -> f(t.condition)
            is IrTerminator.Return -> t.value?.let(f)
            is IrTerminator.Switch -> f(t.subject)
            is IrTerminator.Goto, is IrTerminator.Fault -> Unit
        }
    }

    private fun mapExprReadAtoms(e: IrExpr, f: (IrAtom) -> IrAtom): IrExpr = when (e) {
        is IrExpr.Atom -> e.copy(atom = f(e.atom))
        is IrExpr.Unary -> e.copy(operand = f(e.operand))
        is IrExpr.Binary -> e.copy(left = f(e.left), right = f(e.right))
        is IrExpr.Cast -> e.copy(operand = f(e.operand))
        is IrExpr.ArrayLen -> e.copy(array = f(e.array))
        is IrExpr.ArrayGet -> e.copy(array = f(e.array), index = f(e.index))
        is IrExpr.WrapNullable -> e.copy(value = f(e.value))
        is IrExpr.IsNull -> e.copy(operand = f(e.operand))
        is IrExpr.UnwrapNullable -> e.copy(operand = f(e.operand))
        is IrExpr.FieldGet -> e.copy(target = f(e.target))
        is IrExpr.ConstructStructVal -> e.copy(fieldValues = e.fieldValues.map(f))
        is IrExpr.AddrOfLocal -> e
        is IrExpr.LoadCell -> e.copy(cell = f(e.cell))
        is IrExpr.StrUtf16Len -> e.copy(str = f(e.str))
        is IrExpr.StrByteLen -> e.copy(str = f(e.str))
        is IrExpr.StrEq -> e.copy(left = f(e.left), right = f(e.right))
        is IrExpr.SliceView -> e.copy(array = f(e.array), length = f(e.length))
    }

    private fun mapStmtReadAtoms(s: IrStmt, f: (IrAtom) -> IrAtom): IrStmt = when (s) {
        is IrStmt.EvalTemp -> s.copy(expr = mapExprReadAtoms(s.expr, f))
        is IrStmt.AssignTemp -> s.copy(value = f(s.value))
        is IrStmt.StoreLocal -> s.copy(value = f(s.value))
        is IrStmt.StoreGlobal -> s.copy(value = f(s.value))
        is IrStmt.AllocIntArray -> s
        is IrStmt.ArraySet -> s.copy(array = f(s.array), index = f(s.index), value = f(s.value))
        is IrStmt.AllocStruct -> s.copy(fieldValues = s.fieldValues.map(f))
        is IrStmt.FieldSet -> s.copy(target = f(s.target), value = f(s.value))
        is IrStmt.StoreCell -> s.copy(cell = f(s.cell), value = f(s.value))
        is IrStmt.FormatString -> s.copy(parts = s.parts.map(f))
        is IrStmt.RegisterCallback -> s.copy(capturedAtoms = s.capturedAtoms.map(f))
        is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> s
        is IrStmt.Call -> s.copy(args = s.args.map(f))
        is IrStmt.IntrinsicCall -> s.copy(args = s.args.map(f))
        is IrStmt.EnterReclaimScope, is IrStmt.ExitReclaimScope, is IrStmt.EndBorrow -> s
        is IrStmt.BeginBorrow -> s.copy(target = f(s.target))
        is IrStmt.SurrenderValue -> s.copy(target = f(s.target))
    }

    private fun mapTermReadAtoms(t: IrTerminator, f: (IrAtom) -> IrAtom): IrTerminator = when (t) {
        is IrTerminator.Branch -> t.copy(condition = f(t.condition))
        is IrTerminator.Return -> t.copy(value = t.value?.let(f))
        is IrTerminator.Switch -> t.copy(subject = f(t.subject))
        is IrTerminator.Goto, is IrTerminator.Fault -> t
    }
}
