package com.sunnychung.lib.multiplatform.kotlite.compiler

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Pure, zero-heap, UB-free IR synthesis for Kotlin's deterministic `kotlin.random.Random(seed)`
 * (`XorWowRandom`, Marsaglia 2003).
 *
 * Represented as an ordinary 24-byte mutable [IrStructDef] (`x, y, z, w, v, addend`) so
 * `StorageAnalyzer`, `StoragePlanValidator`, `IrOptimizer`, `C11Emitter`, XMM ownership rules,
 * `CALLER_SLOT` out-parameters, and `PostLinkEvidenceVerifier` handle `Random` identically to
 * user-defined structs with zero special-case runtime machinery and 0 B overhead when unused.
 */
internal object XorWowRandomIr {
    const val RANDOM_STRUCT_ID: String = "kotlin.random.Random"
    const val FN_WARMUP: String = "kotl_xorwow_warmup"
    const val FN_NEXT_INT: String = "kotl_xorwow_next_int"
    const val FN_NEXT_BITS: String = "kotl_xorwow_next_bits"
    const val FN_NEXT_INT_RANGE: String = "kotl_xorwow_next_int_range"
    const val FN_NEXT_LONG: String = "kotl_xorwow_next_long"
    const val FN_NEXT_LONG_RANGE: String = "kotl_xorwow_next_long_range"
    const val FN_NEXT_UINT_RANGE: String = "kotl_xorwow_next_uint_range"
    const val FN_NEXT_ULONG_RANGE: String = "kotl_xorwow_next_ulong_range"

    val RANDOM_REF_TYPE: IrType.StructRef = IrType.StructRef(RANDOM_STRUCT_ID)
    private val SPAN = SourceSpan("kotlin/random/XorWowRandom.kt", 1, 1, 1, 1)

    val RANDOM_STRUCT_DEF: IrStructDef = IrStructDef(
        id = RANDOM_STRUCT_ID,
        kotlinName = "Random",
        fqn = RANDOM_STRUCT_ID,
        moduleId = "kotlin.random",
        isData = false,
        hasMutableFields = true,
        fields = listOf("__xw_x", "__xw_y", "__xw_z", "__xw_w", "__xw_v", "__xw_addend").mapIndexed { idx, name ->
            IrStructField(
                index = idx,
                name = name,
                refName = "kotlin.random.Random.$name",
                type = IrType.I32,
                isMutable = true,
                span = SPAN,
            )
        },
        span = SPAN,
    )

    private val deps: Map<String, List<String>> = mapOf(
        FN_WARMUP to listOf(FN_NEXT_INT),
        FN_NEXT_INT to emptyList(),
        FN_NEXT_BITS to listOf(FN_NEXT_INT),
        FN_NEXT_INT_RANGE to listOf(FN_NEXT_INT, FN_NEXT_BITS),
        FN_NEXT_LONG to listOf(FN_NEXT_INT),
        FN_NEXT_LONG_RANGE to listOf(FN_NEXT_LONG, FN_NEXT_INT, FN_NEXT_BITS),
        FN_NEXT_UINT_RANGE to listOf(FN_NEXT_INT_RANGE),
        FN_NEXT_ULONG_RANGE to listOf(FN_NEXT_LONG_RANGE),
    )

    private val canonicalOrder: List<String> = listOf(
        FN_NEXT_INT,
        FN_WARMUP,
        FN_NEXT_BITS,
        FN_NEXT_INT_RANGE,
        FN_NEXT_LONG,
        FN_NEXT_LONG_RANGE,
        FN_NEXT_UINT_RANGE,
        FN_NEXT_ULONG_RANGE,
    )

    fun buildReachableHelpers(requested: Set<String>): List<IrFunction> {
        if (requested.isEmpty()) return emptyList()
        val closure = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        for (id in requested) {
            if (closure.add(id)) queue.addLast(id)
        }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (d in deps[cur].orEmpty()) {
                if (closure.add(d)) queue.addLast(d)
            }
        }
        return canonicalOrder.filter { it in closure }.map { id ->
            when (id) {
                FN_NEXT_INT -> buildNextInt()
                FN_WARMUP -> buildWarmup()
                FN_NEXT_BITS -> buildNextBits()
                FN_NEXT_INT_RANGE -> buildNextIntRange()
                FN_NEXT_LONG -> buildNextLong()
                FN_NEXT_LONG_RANGE -> buildNextLongRange()
                FN_NEXT_UINT_RANGE -> buildNextUIntRange()
                FN_NEXT_ULONG_RANGE -> buildNextULongRange()
                else -> error("Unknown XorWow helper '$id'")
            }
        }
    }

    private class FnBuilder(
        val id: String,
        val kotlinName: String,
        val params: List<IrParam>,
        val returnType: IrType,
    ) {
        val locals = mutableListOf<IrLocal>()
        val temps = mutableListOf<IrTempDecl>()
        val blocks = mutableListOf<IrBlock>()
        private var nextBlockId = 0
        private var curId = -1
        private var curLabel = ""
        private var curStmts = mutableListOf<IrStmt>()
        private var terminated = true

        fun allocBlock(): Int = nextBlockId++

        fun startBlock(id: Int, label: String) {
            check(terminated) { "Previous block $curId was not terminated before starting $id" }
            curId = id
            curLabel = label
            curStmts = mutableListOf()
            terminated = false
        }

        fun terminate(term: IrTerminator) {
            check(!terminated) { "Block $curId already terminated" }
            blocks += IrBlock(curId, curLabel, curStmts.toList(), term)
            terminated = true
        }

        fun local(name: String, type: IrType, mutable: Boolean = true): IrAtom.LocalRef {
            val id = locals.size
            locals += IrLocal(id, name, "$kotlinName.$name", type, mutable, SPAN)
            return IrAtom.LocalRef(id, name, type)
        }

        fun newTemp(type: IrType): Int {
            val id = temps.size
            temps += IrTempDecl(id, type)
            return id
        }

        fun eval(expr: IrExpr): IrAtom.TempRef {
            val tid = newTemp(expr.type)
            curStmts += IrStmt.EvalTemp(tid, expr.type, expr, SPAN)
            return IrAtom.TempRef(tid, expr.type)
        }

        fun store(loc: IrAtom.LocalRef, value: IrAtom) {
            curStmts += IrStmt.StoreLocal(loc.localId, value, SPAN)
        }

        fun load(loc: IrAtom.LocalRef): IrAtom.TempRef = eval(IrExpr.Atom(loc, SPAN))

        fun getField(rng: IrAtom, idx: Int): IrAtom.TempRef =
            eval(IrExpr.FieldGet(rng, RANDOM_STRUCT_ID, idx, IrType.I32, SPAN))

        fun setField(rng: IrAtom, idx: Int, value: IrAtom) {
            curStmts += IrStmt.FieldSet(rng, RANDOM_STRUCT_ID, idx, value, SPAN)
        }

        fun bin(op: IrBinaryOp, a: IrAtom, b: IrAtom, type: IrType = a.type): IrAtom.TempRef =
            eval(IrExpr.Binary(op, a, b, type, SPAN))

        fun un(op: IrUnaryOp, a: IrAtom, type: IrType = a.type): IrAtom.TempRef =
            eval(IrExpr.Unary(op, a, type, SPAN))

        fun cast(a: IrAtom, target: IrType): IrAtom.TempRef =
            eval(IrExpr.Cast(a, target, SPAN))

        fun call(fnId: String, args: List<IrAtom>, retType: IrType): IrAtom? {
            val tid = if (retType === IrType.UNIT || retType === IrType.VOID) null else newTemp(retType)
            curStmts += IrStmt.Call(fnId, args, tid, retType, SPAN)
            return tid?.let { IrAtom.TempRef(it, retType) }
        }

        fun callDiscard(fnId: String, args: List<IrAtom>, retType: IrType) {
            curStmts += IrStmt.Call(fnId, args, null, retType, SPAN)
        }

        fun emitFastLog2(nAtom: IrAtom): IrAtom.TempRef {
            val r = local("lg_r", IrType.I32)
            val t = local("lg_t", IrType.I32)
            store(r, IrAtom.ConstI32(0))
            store(t, nAtom)
            for (shift in intArrayOf(16, 8, 4, 2, 1)) {
                val tv = load(t)
                val hi = bin(IrBinaryOp.USHR, tv, IrAtom.ConstI32(shift), IrType.I32)
                val nz = bin(IrBinaryOp.NE, hi, IrAtom.ConstI32(0), IrType.BOOL)
                val thenB = allocBlock()
                val doneB = allocBlock()
                terminate(IrTerminator.Branch(nz, thenB, doneB, SPAN))
                startBlock(thenB, "lg_s$shift")
                val rv = load(r)
                store(r, bin(IrBinaryOp.ADD, rv, IrAtom.ConstI32(shift), IrType.I32))
                store(t, hi)
                terminate(IrTerminator.Goto(doneB, SPAN))
                startBlock(doneB, "lg_d$shift")
            }
            return load(r)
        }

        /**
         * Division-free unsigned remainder `a % d` for `0 <= a <= MAX_VALUE`, `1 <= d <= MAX_VALUE`.
         * Avoids emitting `__aeabi_uidivmod` / `__aeabi_uldivmod` / `__udivdi3` on bare-metal MCUs
         * without hardware 32-bit or 64-bit dividers (e.g. RP2040 Cortex-M0+, RV32IMC).
         */
        fun emitPositiveRem(aAtom: IrAtom, dAtom: IrAtom, type: IrType): IrAtom.TempRef {
            val rem = local("rem_r", type)
            val div = local("rem_d", type)
            store(rem, aAtom)
            store(div, dAtom)
            val halfRem = bin(IrBinaryOp.USHR, aAtom, IrAtom.ConstI32(1), type)

            val upHdr = allocBlock()
            val upBody = allocBlock()
            val downHdr = allocBlock()
            val downBody = allocBlock()
            val downSub = allocBlock()
            val downNext = allocBlock()
            val doneB = allocBlock()

            terminate(IrTerminator.Goto(upHdr, SPAN))

            startBlock(upHdr, "rem_up_h")
            val dv1 = load(div)
            val canDouble = bin(IrBinaryOp.LE, dv1, halfRem, IrType.BOOL)
            terminate(IrTerminator.Branch(canDouble, upBody, downHdr, SPAN))

            startBlock(upBody, "rem_up_b")
            store(div, bin(IrBinaryOp.SHL, dv1, IrAtom.ConstI32(1), type))
            terminate(IrTerminator.Goto(upHdr, SPAN))

            startBlock(downHdr, "rem_dn_h")
            val dv2 = load(div)
            val keepGoing = bin(IrBinaryOp.GE, dv2, dAtom, IrType.BOOL)
            terminate(IrTerminator.Branch(keepGoing, downBody, doneB, SPAN))

            startBlock(downBody, "rem_dn_b")
            val rv = load(rem)
            val canSub = bin(IrBinaryOp.GE, rv, dv2, IrType.BOOL)
            terminate(IrTerminator.Branch(canSub, downSub, downNext, SPAN))

            startBlock(downSub, "rem_dn_s")
            store(rem, bin(IrBinaryOp.SUB, rv, dv2, type))
            terminate(IrTerminator.Goto(downNext, SPAN))

            startBlock(downNext, "rem_dn_n")
            store(div, bin(IrBinaryOp.USHR, dv2, IrAtom.ConstI32(1), type))
            terminate(IrTerminator.Goto(downHdr, SPAN))

            startBlock(doneB, "rem_done")
            return load(rem)
        }

        fun build(): IrFunction = IrFunction(
            id = id,
            kotlinName = kotlinName,
            moduleId = "kotlin.random",
            packageName = "kotlin.random",
            params = params,
            returnType = returnType,
            locals = locals.toList(),
            temps = temps.toList(),
            arraySlots = emptyList(),
            blocks = blocks.toList(),
            isEntry = false,
            isSyntheticInitializer = false,
            span = SPAN,
        )
    }

    /** Exact Kotlin stdlib `XorWowRandom.nextInt()`. */
    private fun buildNextInt(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_INT,
            kotlinName = "xorwowNextInt",
            params = listOf(IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN)),
            returnType = IrType.I32,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val entry = b.allocBlock()
        b.startBlock(entry, "entry")
        val x0 = b.getField(rng, 0)
        val t0 = b.bin(IrBinaryOp.BIT_XOR, x0, b.bin(IrBinaryOp.USHR, x0, IrAtom.ConstI32(2)))
        b.setField(rng, 0, b.getField(rng, 1))
        b.setField(rng, 1, b.getField(rng, 2))
        b.setField(rng, 2, b.getField(rng, 3))
        val v0 = b.getField(rng, 4)
        b.setField(rng, 3, v0)
        val t1 = b.bin(IrBinaryOp.BIT_XOR, t0, b.bin(IrBinaryOp.SHL, t0, IrAtom.ConstI32(1)))
        val t2 = b.bin(IrBinaryOp.BIT_XOR, t1, v0)
        val t3 = b.bin(IrBinaryOp.BIT_XOR, t2, b.bin(IrBinaryOp.SHL, v0, IrAtom.ConstI32(4)))
        b.setField(rng, 4, t3)
        val a1 = b.bin(IrBinaryOp.ADD, b.getField(rng, 5), IrAtom.ConstI32(362437))
        b.setField(rng, 5, a1)
        val res = b.bin(IrBinaryOp.ADD, t3, a1)
        b.terminate(IrTerminator.Return(res, SPAN))
        return b.build()
    }

    /** 64-iteration warmup performed by Kotlin stdlib `XorWowRandom` constructor. */
    private fun buildWarmup(): IrFunction {
        val b = FnBuilder(
            id = FN_WARMUP,
            kotlinName = "xorwowWarmup",
            params = listOf(IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN)),
            returnType = IrType.UNIT,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val i = b.local("i", IrType.I32)
        val entry = b.allocBlock()
        val hdr = b.allocBlock()
        val body = b.allocBlock()
        val exit = b.allocBlock()
        b.startBlock(entry, "entry")
        b.store(i, IrAtom.ConstI32(0))
        b.terminate(IrTerminator.Goto(hdr, SPAN))
        b.startBlock(hdr, "hdr")
        val iv = b.load(i)
        val cond = b.bin(IrBinaryOp.LT, iv, IrAtom.ConstI32(64), IrType.BOOL)
        b.terminate(IrTerminator.Branch(cond, body, exit, SPAN))
        b.startBlock(body, "body")
        b.callDiscard(FN_NEXT_INT, listOf(rng), IrType.I32)
        b.store(i, b.bin(IrBinaryOp.ADD, iv, IrAtom.ConstI32(1)))
        b.terminate(IrTerminator.Goto(hdr, SPAN))
        b.startBlock(exit, "exit")
        b.terminate(IrTerminator.Return(null, SPAN))
        return b.build()
    }

    /** Exact Kotlin stdlib `XorWowRandom.nextBits(bitCount)`: `(nextInt() ushr (32 - bitCount)) and (-bitCount shr 31)`. */
    private fun buildNextBits(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_BITS,
            kotlinName = "xorwowNextBits",
            params = listOf(
                IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN),
                IrParam(1, "bitCount", "bitCount", IrType.I32, SPAN),
            ),
            returnType = IrType.I32,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val bitCount = IrAtom.ParamRef(1, "bitCount", IrType.I32)
        val entry = b.allocBlock()
        b.startBlock(entry, "entry")
        val r = b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!
        val sh = b.bin(IrBinaryOp.SUB, IrAtom.ConstI32(32), bitCount)
        val hi = b.bin(IrBinaryOp.USHR, r, sh)
        val neg = b.un(IrUnaryOp.NEG, bitCount)
        val mask = b.bin(IrBinaryOp.SHR, neg, IrAtom.ConstI32(31))
        val res = b.bin(IrBinaryOp.BIT_AND, hi, mask)
        b.terminate(IrTerminator.Return(res, SPAN))
        return b.build()
    }

    /** Exact Kotlin stdlib `Random.nextInt(from, until)`. */
    private fun buildNextIntRange(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_INT_RANGE,
            kotlinName = "xorwowNextIntRange",
            params = listOf(
                IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN),
                IrParam(1, "from", "from", IrType.I32, SPAN),
                IrParam(2, "until", "until", IrType.I32, SPAN),
            ),
            returnType = IrType.I32,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val from = IrAtom.ParamRef(1, "from", IrType.I32)
        val until = IrAtom.ParamRef(2, "until", IrType.I32)

        val entry = b.allocBlock()
        val faultB = b.allocBlock()
        val okB = b.allocBlock()
        val smallCheckB = b.allocBlock()
        val pow2B = b.allocBlock()
        val rejLoopB = b.allocBlock()
        val rejDoneB = b.allocBlock()
        val wideLoopB = b.allocBlock()
        val wideCheck2B = b.allocBlock()
        val wideRetB = b.allocBlock()

        b.startBlock(entry, "entry")
        val valid = b.bin(IrBinaryOp.LT, from, until, IrType.BOOL)
        b.terminate(IrTerminator.Branch(valid, okB, faultB, SPAN))

        b.startBlock(faultB, "bad_range")
        b.terminate(IrTerminator.Fault(IrFaultKind.ILLEGAL_ARGUMENT, "Random range is empty", SPAN))

        b.startBlock(okB, "ok")
        val n = b.bin(IrBinaryOp.SUB, until, from)
        val nPos = b.bin(IrBinaryOp.GT, n, IrAtom.ConstI32(0), IrType.BOOL)
        val nMin = b.bin(IrBinaryOp.EQ, n, IrAtom.ConstI32(Int.MIN_VALUE), IrType.BOOL)
        val useBounded = b.bin(IrBinaryOp.BIT_OR, nPos, nMin, IrType.BOOL)
        b.terminate(IrTerminator.Branch(useBounded, smallCheckB, wideLoopB, SPAN))

        b.startBlock(smallCheckB, "pow2_chk")
        val negN = b.un(IrUnaryOp.NEG, n)
        val isPow2 = b.bin(IrBinaryOp.EQ, b.bin(IrBinaryOp.BIT_AND, n, negN), n, IrType.BOOL)
        b.terminate(IrTerminator.Branch(isPow2, pow2B, rejLoopB, SPAN))

        b.startBlock(pow2B, "pow2")
        val bitCount = b.emitFastLog2(n)
        val rndP2 = b.call(FN_NEXT_BITS, listOf(rng, bitCount), IrType.I32)!!
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, from, rndP2), SPAN))

        val rejRes = b.local("rej_v", IrType.I32)
        b.startBlock(rejLoopB, "rej_loop")
        val bits = b.bin(IrBinaryOp.USHR, b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!, IrAtom.ConstI32(1))
        val v = b.emitPositiveRem(bits, n, IrType.I32)
        b.store(rejRes, v)
        val nMinus1 = b.bin(IrBinaryOp.SUB, n, IrAtom.ConstI32(1))
        val check = b.bin(IrBinaryOp.ADD, b.bin(IrBinaryOp.SUB, bits, v), nMinus1)
        val accepted = b.bin(IrBinaryOp.GE, check, IrAtom.ConstI32(0), IrType.BOOL)
        b.terminate(IrTerminator.Branch(accepted, rejDoneB, rejLoopB, SPAN))

        b.startBlock(rejDoneB, "rej_done")
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, from, b.load(rejRes)), SPAN))

        val wideV = b.local("wide_v", IrType.I32)
        b.startBlock(wideLoopB, "wide_loop")
        val wv = b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!
        b.store(wideV, wv)
        val geFrom = b.bin(IrBinaryOp.GE, wv, from, IrType.BOOL)
        b.terminate(IrTerminator.Branch(geFrom, wideCheck2B, wideLoopB, SPAN))

        b.startBlock(wideCheck2B, "wide_chk2")
        val ltUntil = b.bin(IrBinaryOp.LT, b.load(wideV), until, IrType.BOOL)
        b.terminate(IrTerminator.Branch(ltUntil, wideRetB, wideLoopB, SPAN))

        b.startBlock(wideRetB, "wide_ret")
        b.terminate(IrTerminator.Return(b.load(wideV), SPAN))

        return b.build()
    }

    /** Exact Kotlin stdlib `Random.nextLong()`: `(nextInt().toLong() shl 32) + nextInt()`. */
    private fun buildNextLong(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_LONG,
            kotlinName = "xorwowNextLong",
            params = listOf(IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN)),
            returnType = IrType.I64,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val entry = b.allocBlock()
        b.startBlock(entry, "entry")
        val hi32 = b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!
        val lo32 = b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!
        val hi64 = b.bin(IrBinaryOp.SHL, b.cast(hi32, IrType.I64), IrAtom.ConstI32(32))
        val lo64 = b.cast(lo32, IrType.I64)
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, hi64, lo64), SPAN))
        return b.build()
    }

    /** Exact Kotlin stdlib `Random.nextLong(from, until)`. */
    private fun buildNextLongRange(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_LONG_RANGE,
            kotlinName = "xorwowNextLongRange",
            params = listOf(
                IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN),
                IrParam(1, "from", "from", IrType.I64, SPAN),
                IrParam(2, "until", "until", IrType.I64, SPAN),
            ),
            returnType = IrType.I64,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val from = IrAtom.ParamRef(1, "from", IrType.I64)
        val until = IrAtom.ParamRef(2, "until", IrType.I64)
        val mask32 = IrAtom.ConstI64(0xFFFFFFFFL)

        val entry = b.allocBlock()
        val faultB = b.allocBlock()
        val okB = b.allocBlock()
        val pow2ChkB = b.allocBlock()
        val pow2LowB = b.allocBlock()
        val pow2HighChkB = b.allocBlock()
        val pow2High1B = b.allocBlock()
        val pow2HighNB = b.allocBlock()
        val rejLoopB = b.allocBlock()
        val rejDoneB = b.allocBlock()
        val wideLoopB = b.allocBlock()
        val wideCheck2B = b.allocBlock()
        val wideRetB = b.allocBlock()

        b.startBlock(entry, "entry")
        b.terminate(IrTerminator.Branch(b.bin(IrBinaryOp.LT, from, until, IrType.BOOL), okB, faultB, SPAN))

        b.startBlock(faultB, "bad_range")
        b.terminate(IrTerminator.Fault(IrFaultKind.ILLEGAL_ARGUMENT, "Random range is empty", SPAN))

        b.startBlock(okB, "ok")
        val n = b.bin(IrBinaryOp.SUB, until, from)
        val nPos = b.bin(IrBinaryOp.GT, n, IrAtom.ConstI64(0L), IrType.BOOL)
        b.terminate(IrTerminator.Branch(nPos, pow2ChkB, wideLoopB, SPAN))

        b.startBlock(pow2ChkB, "pow2_chk")
        val negN = b.un(IrUnaryOp.NEG, n)
        val isPow2 = b.bin(IrBinaryOp.EQ, b.bin(IrBinaryOp.BIT_AND, n, negN), n, IrType.BOOL)
        val nLowLoc = b.local("n_low", IrType.I32)
        val nHighLoc = b.local("n_high", IrType.I32)
        b.store(nLowLoc, b.cast(n, IrType.I32))
        b.store(nHighLoc, b.cast(b.bin(IrBinaryOp.USHR, n, IrAtom.ConstI32(32)), IrType.I32))
        val pow2BranchB = b.allocBlock()
        b.terminate(IrTerminator.Branch(isPow2, pow2BranchB, rejLoopB, SPAN))

        b.startBlock(pow2BranchB, "pow2_br")
        val lowNz = b.bin(IrBinaryOp.NE, b.load(nLowLoc), IrAtom.ConstI32(0), IrType.BOOL)
        b.terminate(IrTerminator.Branch(lowNz, pow2LowB, pow2HighChkB, SPAN))

        b.startBlock(pow2LowB, "pow2_low")
        val bcLow = b.emitFastLog2(b.load(nLowLoc))
        val rLow = b.bin(IrBinaryOp.BIT_AND, b.cast(b.call(FN_NEXT_BITS, listOf(rng, bcLow), IrType.I32)!!, IrType.I64), mask32)
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, from, rLow), SPAN))

        b.startBlock(pow2HighChkB, "pow2_hi_chk")
        val hiIs1 = b.bin(IrBinaryOp.EQ, b.load(nHighLoc), IrAtom.ConstI32(1), IrType.BOOL)
        b.terminate(IrTerminator.Branch(hiIs1, pow2High1B, pow2HighNB, SPAN))

        b.startBlock(pow2High1B, "pow2_hi1")
        val rH1 = b.bin(IrBinaryOp.BIT_AND, b.cast(b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!, IrType.I64), mask32)
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, from, rH1), SPAN))

        b.startBlock(pow2HighNB, "pow2_hin")
        val bcHi = b.emitFastLog2(b.load(nHighLoc))
        val hiPart = b.bin(IrBinaryOp.SHL, b.cast(b.call(FN_NEXT_BITS, listOf(rng, bcHi), IrType.I32)!!, IrType.I64), IrAtom.ConstI32(32))
        val loPart = b.bin(IrBinaryOp.BIT_AND, b.cast(b.call(FN_NEXT_INT, listOf(rng), IrType.I32)!!, IrType.I64), mask32)
        val rHn = b.bin(IrBinaryOp.ADD, hiPart, loPart)
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, from, rHn), SPAN))

        val rejRes = b.local("rej_v", IrType.I64)
        b.startBlock(rejLoopB, "rej_loop")
        val bits = b.bin(IrBinaryOp.USHR, b.call(FN_NEXT_LONG, listOf(rng), IrType.I64)!!, IrAtom.ConstI32(1))
        val v = b.emitPositiveRem(bits, n, IrType.I64)
        b.store(rejRes, v)
        val nMinus1 = b.bin(IrBinaryOp.SUB, n, IrAtom.ConstI64(1L))
        val check = b.bin(IrBinaryOp.ADD, b.bin(IrBinaryOp.SUB, bits, v), nMinus1)
        val accepted = b.bin(IrBinaryOp.GE, check, IrAtom.ConstI64(0L), IrType.BOOL)
        b.terminate(IrTerminator.Branch(accepted, rejDoneB, rejLoopB, SPAN))

        b.startBlock(rejDoneB, "rej_done")
        b.terminate(IrTerminator.Return(b.bin(IrBinaryOp.ADD, from, b.load(rejRes)), SPAN))

        val wideV = b.local("wide_v", IrType.I64)
        b.startBlock(wideLoopB, "wide_loop")
        val wv = b.call(FN_NEXT_LONG, listOf(rng), IrType.I64)!!
        b.store(wideV, wv)
        b.terminate(IrTerminator.Branch(b.bin(IrBinaryOp.GE, wv, from, IrType.BOOL), wideCheck2B, wideLoopB, SPAN))

        b.startBlock(wideCheck2B, "wide_chk2")
        b.terminate(IrTerminator.Branch(b.bin(IrBinaryOp.LT, b.load(wideV), until, IrType.BOOL), wideRetB, wideLoopB, SPAN))

        b.startBlock(wideRetB, "wide_ret")
        b.terminate(IrTerminator.Return(b.load(wideV), SPAN))

        return b.build()
    }

    /** Exact Kotlin stdlib `Random.nextUInt(from, until)`. */
    private fun buildNextUIntRange(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_UINT_RANGE,
            kotlinName = "xorwowNextUIntRange",
            params = listOf(
                IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN),
                IrParam(1, "from", "from", IrType.U32, SPAN),
                IrParam(2, "until", "until", IrType.U32, SPAN),
            ),
            returnType = IrType.U32,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val from = IrAtom.ParamRef(1, "from", IrType.U32)
        val until = IrAtom.ParamRef(2, "until", IrType.U32)
        val signBit = IrAtom.ConstU32(0x80000000u)
        val entry = b.allocBlock()
        val okB = b.allocBlock()
        val faultB = b.allocBlock()
        b.startBlock(entry, "entry")
        b.terminate(IrTerminator.Branch(b.bin(IrBinaryOp.LT, from, until, IrType.BOOL), okB, faultB, SPAN))
        b.startBlock(faultB, "bad_range")
        b.terminate(IrTerminator.Fault(IrFaultKind.ILLEGAL_ARGUMENT, "Random range is empty", SPAN))
        b.startBlock(okB, "ok")
        val sFrom = b.cast(b.bin(IrBinaryOp.BIT_XOR, from, signBit), IrType.I32)
        val sUntil = b.cast(b.bin(IrBinaryOp.BIT_XOR, until, signBit), IrType.I32)
        val sRes = b.call(FN_NEXT_INT_RANGE, listOf(rng, sFrom, sUntil), IrType.I32)!!
        val uRes = b.bin(IrBinaryOp.BIT_XOR, b.cast(sRes, IrType.U32), signBit)
        b.terminate(IrTerminator.Return(uRes, SPAN))
        return b.build()
    }

    /** Exact Kotlin stdlib `Random.nextULong(from, until)`. */
    private fun buildNextULongRange(): IrFunction {
        val b = FnBuilder(
            id = FN_NEXT_ULONG_RANGE,
            kotlinName = "xorwowNextULongRange",
            params = listOf(
                IrParam(0, "rng", "rng", RANDOM_REF_TYPE, SPAN),
                IrParam(1, "from", "from", IrType.U64, SPAN),
                IrParam(2, "until", "until", IrType.U64, SPAN),
            ),
            returnType = IrType.U64,
        )
        val rng = IrAtom.ParamRef(0, "rng", RANDOM_REF_TYPE)
        val from = IrAtom.ParamRef(1, "from", IrType.U64)
        val until = IrAtom.ParamRef(2, "until", IrType.U64)
        val signBit = IrAtom.ConstU64(0x8000000000000000uL)
        val entry = b.allocBlock()
        val okB = b.allocBlock()
        val faultB = b.allocBlock()
        b.startBlock(entry, "entry")
        b.terminate(IrTerminator.Branch(b.bin(IrBinaryOp.LT, from, until, IrType.BOOL), okB, faultB, SPAN))
        b.startBlock(faultB, "bad_range")
        b.terminate(IrTerminator.Fault(IrFaultKind.ILLEGAL_ARGUMENT, "Random range is empty", SPAN))
        b.startBlock(okB, "ok")
        val sFrom = b.cast(b.bin(IrBinaryOp.BIT_XOR, from, signBit), IrType.I64)
        val sUntil = b.cast(b.bin(IrBinaryOp.BIT_XOR, until, signBit), IrType.I64)
        val sRes = b.call(FN_NEXT_LONG_RANGE, listOf(rng, sFrom, sUntil), IrType.I64)!!
        val uRes = b.bin(IrBinaryOp.BIT_XOR, b.cast(sRes, IrType.U64), signBit)
        b.terminate(IrTerminator.Return(uRes, SPAN))
        return b.build()
    }
}
