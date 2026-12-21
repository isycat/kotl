package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.CompiledIrResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBinaryOp
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrCallerSlotReturn
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFaultKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStructDef
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrSymbolDecision
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrUnaryOp
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrVerifier
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

data class C11EmitOptions(
    val unitName: String = "kotl_app",
    val emitHeader: Boolean = true,
) {
    init {
        require(UNIT_NAME_REGEX.matches(unitName)) {
            "Invalid C11 unitName '$unitName': must match ^[A-Za-z0-9_-]+$"
        }
    }

    companion object {
        private val UNIT_NAME_REGEX = Regex("^[A-Za-z0-9_-]+$")
    }
}

data class SourceMapEntry(
    val cLine: Int,
    val fileId: Int,
    val file: String,
    val line: Int,
    val col: Int,
)

data class FaultSiteRecord(
    val cLine: Int,
    val fileId: Int,
    val file: String,
    val line: Int,
    val kind: String,
)

data class EmittedC11Unit(
    val unitName: String,
    val cFileName: String,
    val headerFileName: String,
    val cSource: String,
    val headerSource: String,
    val entryCSymbol: String,
    val entryReturnType: IrType,
    val cSymbolByFunctionId: Map<String, String>,
    val cSymbolByGlobalId: Map<String, String>,
    val fileIdByPath: Map<String, Int>,
    val sourceMapEntries: List<SourceMapEntry>,
    val faultSites: List<FaultSiteRecord>,
    val sourceMapYaml: String,
    val symbolManifestYaml: String,
    val irFingerprintSha256: String = "",
    val cSourceSha256: String = "",
    val emittedHelperSymbols: Set<String> = emptySet(),
    val helperCallEdges: Map<String, Set<String>> = emptyMap(),
)

/**
 * Emits portable, freestanding `-std=c11 -Wall -Wextra -Werror` C source, header,
 * deterministic YAML 1.2 source map, and deterministic YAML 1.2 reachable-symbol manifest
 * from a verified [IrModule].
 *
 * Guarantees:
 * - Zero `<stdlib.h>` `malloc`/`free`, zero `<stdio.h>`, zero floats when `noFloat = true`.
 * - Two's-complement wrapping signed arithmetic via unsigned operations (zero C signed overflow UB).
 * - Checked division/remainder trapping on `0` and handling `INT_MIN / -1` without UB/SIGFPE,
 *   with direct specialization for non-zero constant divisors.
 * - Exact Kotlin shift masking (`& 31` / `& 63`) and 1-op arithmetic right shift on GCC/Clang
 *   with branchless portable fallback.
 * - Single-comparison unsigned bounds checks when `boundsChecked == true`, and direct unchecked
 *   indexing when proven safe (`boundsChecked == false`).
 * - Single-field scalar `StructVal` unboxing, 4B NULL-pointer niche for `Nullable(StructRef)`,
 *   intrablock pure-temp expression folding, and idiomatic structured `while`/`if`/`switch` emission.
 */
object C11Emitter {

    /**
     * Emits from an already-verified [CompiledIrResult] produced by `KotlCompilerPipeline.compile`
     * without repeating `IrVerifier.verify`.
     */
    fun emit(
        compiled: CompiledIrResult,
        options: C11EmitOptions = C11EmitOptions(),
    ): EmittedC11Unit = Session(
        module = compiled.module,
        retainedSymbols = compiled.retainedSymbols,
        prunedSymbols = compiled.prunedSymbols,
        options = options,
    ).emit()

    fun emit(
        module: IrModule,
        retainedSymbols: List<IrSymbolDecision> = emptyList(),
        prunedSymbols: List<IrSymbolDecision> = emptyList(),
        options: C11EmitOptions = C11EmitOptions(),
    ): EmittedC11Unit {
        IrVerifier.verify(module)
        return Session(module, retainedSymbols, prunedSymbols, options).emit()
    }

    private enum class ConstDivKind {
        RUNTIME_HELPER,
        DIRECT_CONST,
        NEG_ONE,
    }

    private sealed interface FnEmitEntry {
        data class Label(val blockId: Int, val safeLabel: String) : FnEmitEntry
        data class Plain(val line: String) : FnEmitEntry
        data class Mapped(val line: String, val span: SourceSpan, val faultKinds: List<String> = emptyList()) : FnEmitEntry
    }

    private data class LoopEmitCtx(
        val continueTarget: Int,
        val breakTarget: Int,
    )

    private data class FoldCandidate(
        val stmtIdx: Int,
        val exprStr: String,
        val depth: Int,
        val readLocals: Set<Int>,
        val readGlobals: Set<String>,
        val readsArrayMem: Boolean,
        val readsStructMem: Boolean,
        val readsCellMem: Boolean,
        val readsStrMem: Boolean,
    )

    private data class BlockFoldInfo(
        val foldedStmtIndices: Set<Int>,
        val foldedExprByTemp: Map<Int, String>,
    )

    private class Session(
        private val module: IrModule,
        private val retainedSymbols: List<IrSymbolDecision>,
        private val prunedSymbols: List<IrSymbolDecision>,
        private val options: C11EmitOptions,
    ) {
        private val cFileName = "${options.unitName}.c"
        private val headerFileName = "${options.unitName}.h"
        private val headerGuard = "KOTL_${sanitizeIdent(options.unitName).uppercase()}_H"

        private val fnById = module.functions.associateBy { it.id }
        private val intrinsicById = module.intrinsics.associateBy { it.id }
        private val structById = module.structs.associateBy { it.id }
        private val callbackSlotById = module.callbackSlots.associateBy { it.slotId }

        private val cSymByFnId = LinkedHashMap<String, String>(module.functions.size * 2)
        private val cSymByGlobalId = LinkedHashMap<String, String>(module.globals.size * 2)
        private val cStructById = LinkedHashMap<String, String>(module.structs.size * 2)
        private val structIndexById = LinkedHashMap<String, Int>(module.structs.size * 2)
        private val cFieldNamesByStructId = HashMap<String, Array<String>>(module.structs.size * 2)
        private val cParamNamesByFnId = HashMap<String, Array<String>>(module.functions.size * 2)
        private val cLocalNamesByFnId = HashMap<String, Array<String>>(module.functions.size * 2)

        private val fileIdByPath = LinkedHashMap<String, Int>()
        private val sourceMapEntries = mutableListOf<SourceMapEntry>()
        private val faultSites = mutableListOf<FaultSiteRecord>()

        // Populated in a single merged scanModule() pass
        private var usesIntArray: Boolean = false
        private var usesStrView: Boolean = false
        private val structIdsUsedAsRef = HashSet<String>()
        private val unboxedScalarStructIds = HashSet<String>()
        private val usedNullableTypes = mutableListOf<IrType.Nullable>()
        private val usedCheckedUnwrapTypes = LinkedHashSet<IrType.Nullable>()
        private val usedStructEqIds = LinkedHashSet<String>()
        private val usedNullableEqTypes = LinkedHashSet<IrType.Nullable>()
        private val usedHelpers = LinkedHashSet<String>()
        private val usedStringLiteralIds = LinkedHashSet<Int>()

        private val emittedHelperSymbols = LinkedHashSet<String>()
        private val helperCallEdges = LinkedHashMap<String, MutableSet<String>>()

        private val cOut = StringBuilder(4096)
        private var currentCLine = 1

        fun emit(): EmittedC11Unit {
            assignSymbols()
            scanModule()

            val entryFn = fnById.getValue(module.entryFunctionId)
            val entryCSymbol = cSymByFnId.getValue(entryFn.id)
            val header = buildHeader(entryFn, entryCSymbol)
            buildCSource(entryFn)

            val sourceMapYaml = buildSourceMapYaml()
            val symbolManifestYaml = buildSymbolManifestYaml(entryFn, entryCSymbol)

            val cSrc = cOut.toString()
            return EmittedC11Unit(
                unitName = options.unitName,
                cFileName = cFileName,
                headerFileName = headerFileName,
                cSource = cSrc,
                headerSource = header,
                entryCSymbol = entryCSymbol,
                entryReturnType = entryFn.returnType,
                cSymbolByFunctionId = cSymByFnId.toMap(),
                cSymbolByGlobalId = cSymByGlobalId.toMap(),
                fileIdByPath = fileIdByPath.toMap(),
                sourceMapEntries = sourceMapEntries.toList(),
                faultSites = faultSites.toList(),
                sourceMapYaml = sourceMapYaml,
                symbolManifestYaml = symbolManifestYaml,
                irFingerprintSha256 = StorageFingerprints.irFingerprintSha256(module),
                cSourceSha256 = StorageFingerprints.sha256Hex(cSrc),
                emittedHelperSymbols = emittedHelperSymbols.toSet(),
                helperCallEdges = helperCallEdges.mapValues { it.value.toSet() },
            )
        }

        private fun assignSymbols() {
            var fnIdx = 0
            for (fn in module.functions) {
                val cName = if (fn.isEntry) {
                    "kotl_main"
                } else {
                    "kotl_fn_${fnIdx}_${sanitizeIdent(fn.kotlinName)}"
                }
                cSymByFnId[fn.id] = cName
                cParamNamesByFnId[fn.id] = Array(fn.params.size) { i ->
                    val p = fn.params[i]
                    "p_${p.index}_${sanitizeIdent(p.name)}"
                }
                cLocalNamesByFnId[fn.id] = Array(fn.locals.size) { i ->
                    val l = fn.locals[i]
                    "lv_${l.id}_${sanitizeIdent(l.name)}"
                }
                fnIdx++
            }
            var gIdx = 0
            for (g in module.globals) {
                cSymByGlobalId[g.id] = "kotl_g_${gIdx}_${sanitizeIdent(g.kotlinName)}"
                gIdx++
            }
            var sIdx = 0
            for (s in module.structs) {
                structIndexById[s.id] = sIdx
                cStructById[s.id] = "kotl_struct_${sIdx}_${sanitizeIdent(s.kotlinName)}_t"
                cFieldNamesByStructId[s.id] = Array(s.fields.size) { i ->
                    val f = s.fields[i]
                    "f_${f.index}_${sanitizeIdent(f.name)}"
                }
                sIdx++
            }
        }

        private fun isNullPointerNiche(n: IrType.Nullable): Boolean = n.inner is IrType.StructRef

        private fun isUnboxedScalarStruct(structId: String): Boolean = structId in unboxedScalarStructIds

        private fun canonicalNullableType(n: IrType.Nullable): IrType.Nullable =
            IrType.Nullable(normalizeInnerType(n.inner))

        private fun normalizeInnerType(t: IrType): IrType = when (t) {
            is IrType.IntArray -> IrType.IntArray(null)
            is IrType.StrView -> IrType.StrView(null)
            is IrType.Nullable -> IrType.Nullable(normalizeInnerType(t.inner))
            is IrType.MutCell -> IrType.MutCell(normalizeInnerType(t.inner))
            else -> t
        }

        private fun classifyConstantDivisor(lt: IrType, r: IrAtom): ConstDivKind = when {
            lt === IrType.I32 && r is IrAtom.ConstI32 -> when (r.value) {
                0 -> ConstDivKind.RUNTIME_HELPER
                -1 -> ConstDivKind.NEG_ONE
                else -> ConstDivKind.DIRECT_CONST
            }
            lt === IrType.I64 && r is IrAtom.ConstI64 -> when (r.value) {
                0L -> ConstDivKind.RUNTIME_HELPER
                -1L -> ConstDivKind.NEG_ONE
                else -> ConstDivKind.DIRECT_CONST
            }
            lt === IrType.U32 && r is IrAtom.ConstU32 ->
                if (r.value == 0u) ConstDivKind.RUNTIME_HELPER else ConstDivKind.DIRECT_CONST
            lt === IrType.U64 && r is IrAtom.ConstU64 ->
                if (r.value == 0uL) ConstDivKind.RUNTIME_HELPER else ConstDivKind.DIRECT_CONST
            else -> ConstDivKind.RUNTIME_HELPER
        }

        /**
         * Single merged module scan collecting file IDs, type usage, unboxed scalar structs,
         * nullable types, checked unwraps, transitive equality helpers, and runtime helpers.
         */
        private fun scanModule() {
            val files = sortedSetOf<String>()
            val orderedNullables = LinkedHashSet<IrType.Nullable>()
            val rawEqTypes = LinkedHashSet<IrType>()

            if (module.stringLiterals.isNotEmpty()) usesStrView = true

            fun walkType(t: IrType) {
                when (t) {
                    is IrType.IntArray -> usesIntArray = true
                    is IrType.StrView -> usesStrView = true
                    is IrType.StructRef -> structIdsUsedAsRef += t.structId
                    is IrType.Nullable -> {
                        val cn = canonicalNullableType(t)
                        walkType(cn.inner)
                        orderedNullables += cn
                    }
                    is IrType.MutCell -> walkType(t.inner)
                    else -> Unit
                }
            }

            fun walkAtom(a: IrAtom?) {
                if (a == null) return
                walkType(a.type)
                if (a is IrAtom.ConstStr) {
                    usedStringLiteralIds += a.literalId
                }
            }

            fun registerFmtType(t: IrType) {
                when (t) {
                    IrType.I32 -> { usedHelpers += "kotl_fmt_i32"; usedHelpers += "kotl_fmt_u32" }
                    IrType.I64 -> { usedHelpers += "kotl_fmt_i64"; usedHelpers += "kotl_fmt_u64"; usedHelpers += "kotl_fmt_u32" }
                    IrType.U32 -> usedHelpers += "kotl_fmt_u32"
                    IrType.U64 -> { usedHelpers += "kotl_fmt_u64"; usedHelpers += "kotl_fmt_u32" }
                    IrType.BOOL -> usedHelpers += "kotl_fmt_bool"
                    is IrType.StrView -> usedHelpers += "kotl_fmt_str"
                    is IrType.Nullable -> {
                        usedHelpers += "kotl_fmt_null"
                        registerFmtType(t.inner)
                    }
                    else -> usedHelpers += "kotl_fmt_str"
                }
            }

            for (s in module.structs) {
                files += s.span.file
                for (f in s.fields) walkType(f.type)
            }
            for (g in module.globals) {
                files += g.span.file
                walkType(g.type)
                walkAtom(g.constantInit)
            }
            for (intr in module.intrinsics) {
                intr.paramTypes.forEach(::walkType)
                walkType(intr.returnType)
            }
            for (cb in module.callbackSlots) {
                files += cb.span.file
                for (h in cb.handlers) h.capturedParamTypes.forEach(::walkType)
            }

            for (fn in module.functions) {
                files += fn.span.file
                if (fn.arraySlots.isNotEmpty()) usesIntArray = true
                if (fn.byteBufSlots.isNotEmpty()) usesStrView = true
                for (ss in fn.structSlots) structIdsUsedAsRef += ss.structId
                walkType(fn.returnType)
                fn.params.forEach { walkType(it.type) }
                fn.locals.forEach { walkType(it.type) }
                fn.temps.forEach { walkType(it.type) }

                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        files += stmt.span.file
                        when (stmt) {
                            is IrStmt.AllocIntArray -> if (stmt.length > 0 && !stmt.skipZeroInit) {
                                usedHelpers += "kotl_zero_i32"
                            }
                            is IrStmt.AllocStruct -> {
                                structIdsUsedAsRef += stmt.structId
                                stmt.fieldValues.forEach(::walkAtom)
                            }
                            is IrStmt.ArraySet -> {
                                walkAtom(stmt.array)
                                walkAtom(stmt.index)
                                walkAtom(stmt.value)
                                if (stmt.boundsChecked) {
                                    usedHelpers += "kotl_i32_array_set"
                                }
                            }
                            is IrStmt.FormatString -> {
                                for (p in stmt.parts) {
                                    if (p is IrAtom.ConstNull) {
                                        usedHelpers += "kotl_fmt_null"
                                    } else {
                                        walkAtom(p)
                                        registerFmtType(p.type)
                                    }
                                }
                            }
                            is IrStmt.AssignTemp -> {
                                walkType(stmt.type)
                                walkAtom(stmt.value)
                            }
                            is IrStmt.StoreLocal -> walkAtom(stmt.value)
                            is IrStmt.StoreGlobal -> walkAtom(stmt.value)
                            is IrStmt.FieldSet -> { walkAtom(stmt.target); walkAtom(stmt.value) }
                            is IrStmt.StoreCell -> { walkAtom(stmt.cell); walkAtom(stmt.value) }
                            is IrStmt.RegisterCallback -> stmt.capturedAtoms.forEach(::walkAtom)
                            is IrStmt.Call -> {
                                walkType(stmt.returnType)
                                stmt.args.forEach(::walkAtom)
                            }
                            is IrStmt.IntrinsicCall -> {
                                walkType(stmt.returnType)
                                stmt.args.forEach(::walkAtom)
                            }
                            is IrStmt.EvalTemp -> {
                                walkType(stmt.type)
                                walkType(stmt.expr.type)
                                when (val e = stmt.expr) {
                                    is IrExpr.Atom -> walkAtom(e.atom)
                                    is IrExpr.ArrayLen -> walkAtom(e.array)
                                    is IrExpr.ArrayGet -> {
                                        walkAtom(e.array); walkAtom(e.index)
                                        if (e.boundsChecked) usedHelpers += "kotl_i32_array_get"
                                    }
                                    is IrExpr.WrapNullable -> walkAtom(e.value)
                                    is IrExpr.IsNull -> walkAtom(e.operand)
                                    is IrExpr.FieldGet -> walkAtom(e.target)
                                    is IrExpr.ConstructStructVal -> e.fieldValues.forEach(::walkAtom)
                                    is IrExpr.LoadCell -> walkAtom(e.cell)
                                    is IrExpr.StrByteLen -> walkAtom(e.str)
                                    is IrExpr.StrUtf16Len -> {
                                        walkAtom(e.str)
                                        usedHelpers += "kotl_str_utf16_len"
                                    }
                                    is IrExpr.StrEq -> {
                                        walkAtom(e.left); walkAtom(e.right)
                                        usedHelpers += "kotl_str_eq"
                                    }
                                    is IrExpr.SliceView -> { walkAtom(e.array); walkAtom(e.length) }
                                    is IrExpr.Cast -> walkAtom(e.operand)
                                    is IrExpr.UnwrapNullable -> {
                                        walkAtom(e.operand)
                                        if (e.checked) {
                                            val opT = e.operand.type
                                            if (opT is IrType.Nullable) usedCheckedUnwrapTypes += canonicalNullableType(opT)
                                        }
                                    }
                                    is IrExpr.Unary -> {
                                        walkAtom(e.operand)
                                        if (e.op == IrUnaryOp.NEG) {
                                            when (e.type) {
                                                IrType.I32 -> usedHelpers += "kotl_neg_i32"
                                                IrType.I64 -> usedHelpers += "kotl_neg_i64"
                                                else -> Unit
                                            }
                                        }
                                    }
                                    is IrExpr.Binary -> {
                                        walkAtom(e.left); walkAtom(e.right)
                                        val lt = e.left.type
                                        when (e.op) {
                                            IrBinaryOp.ADD -> if (lt === IrType.I32) usedHelpers += "kotl_add_i32" else if (lt === IrType.I64) usedHelpers += "kotl_add_i64"
                                            IrBinaryOp.SUB -> if (lt === IrType.I32) usedHelpers += "kotl_sub_i32" else if (lt === IrType.I64) usedHelpers += "kotl_sub_i64"
                                            IrBinaryOp.MUL -> if (lt === IrType.I32) usedHelpers += "kotl_mul_i32" else if (lt === IrType.I64) usedHelpers += "kotl_mul_i64"
                                            IrBinaryOp.DIV -> when (classifyConstantDivisor(lt, e.right)) {
                                                ConstDivKind.RUNTIME_HELPER -> when (lt) {
                                                    IrType.I32 -> usedHelpers += "kotl_div_i32"
                                                    IrType.I64 -> usedHelpers += "kotl_div_i64"
                                                    IrType.U32 -> usedHelpers += "kotl_div_u32"
                                                    IrType.U64 -> usedHelpers += "kotl_div_u64"
                                                    else -> Unit
                                                }
                                                ConstDivKind.NEG_ONE -> when (lt) {
                                                    IrType.I32 -> usedHelpers += "kotl_neg_i32"
                                                    IrType.I64 -> usedHelpers += "kotl_neg_i64"
                                                    else -> Unit
                                                }
                                                ConstDivKind.DIRECT_CONST -> Unit
                                            }
                                            IrBinaryOp.REM -> if (classifyConstantDivisor(lt, e.right) == ConstDivKind.RUNTIME_HELPER) {
                                                when (lt) {
                                                    IrType.I32 -> usedHelpers += "kotl_rem_i32"
                                                    IrType.I64 -> usedHelpers += "kotl_rem_i64"
                                                    IrType.U32 -> usedHelpers += "kotl_rem_u32"
                                                    IrType.U64 -> usedHelpers += "kotl_rem_u64"
                                                    else -> Unit
                                                }
                                            }
                                            IrBinaryOp.SHL -> when (lt) {
                                                IrType.I32 -> usedHelpers += "kotl_shl_i32"
                                                IrType.I64 -> usedHelpers += "kotl_shl_i64"
                                                IrType.U32 -> usedHelpers += "kotl_shl_u32"
                                                IrType.U64 -> usedHelpers += "kotl_shl_u64"
                                                else -> Unit
                                            }
                                            IrBinaryOp.SHR -> when (lt) {
                                                IrType.I32 -> usedHelpers += "kotl_shr_i32"
                                                IrType.I64 -> usedHelpers += "kotl_shr_i64"
                                                IrType.U32 -> usedHelpers += "kotl_shr_u32"
                                                IrType.U64 -> usedHelpers += "kotl_shr_u64"
                                                else -> Unit
                                            }
                                            IrBinaryOp.USHR -> when (lt) {
                                                IrType.I32 -> usedHelpers += "kotl_ushr_i32"
                                                IrType.I64 -> usedHelpers += "kotl_ushr_i64"
                                                else -> Unit
                                            }
                                            IrBinaryOp.EQ, IrBinaryOp.NE -> rawEqTypes += lt
                                            else -> Unit
                                        }
                                    }
                                    else -> Unit
                                }
                            }
                            else -> Unit
                        }
                    }
                    files += blk.terminator.span.file
                    when (val t = blk.terminator) {
                        is IrTerminator.Branch -> walkAtom(t.condition)
                        is IrTerminator.Return -> walkAtom(t.value)
                        is IrTerminator.Switch -> walkAtom(t.subject)
                        is IrTerminator.Goto, is IrTerminator.Fault -> Unit
                    }
                }
            }

            // Assign deterministic sorted file IDs
            var nextFileId = 1
            for (f in files) {
                fileIdByPath[f] = nextFileId++
            }

            usedNullableTypes.addAll(orderedNullables)

            // Identify single-field immutable scalar StructVals eligible for zero-sret unboxing
            for (s in module.structs) {
                if (s.isData && !s.hasMutableFields && s.fields.size == 1 &&
                    s.fields[0].type.isScalarValue() && s.id !in structIdsUsedAsRef
                ) {
                    unboxedScalarStructIds += s.id
                }
            }

            // Compute transitive closure of equality helpers (struct -> nested struct/nullable/str)
            fun registerEqDeps(t: IrType) {
                when (t) {
                    is IrType.StrView -> usedHelpers += "kotl_str_eq"
                    is IrType.StructVal -> {
                        if (!isUnboxedScalarStruct(t.structId) && usedStructEqIds.add(t.structId)) {
                            structById[t.structId]?.fields?.forEach { registerEqDeps(it.type) }
                        }
                    }
                    is IrType.Nullable -> {
                        if (!isNullPointerNiche(t)) {
                            val cn = canonicalNullableType(t)
                            if (usedNullableEqTypes.add(cn)) {
                                registerEqDeps(cn.inner)
                            }
                        }
                    }
                    else -> Unit
                }
            }
            for (t in rawEqTypes) registerEqDeps(t)
        }

        private fun fileIdOf(span: SourceSpan): Int = fileIdByPath[span.file] ?: 0

        private fun emitLine(line: String = "") {
            cOut.append(line).append('\n')
            currentCLine++
        }

        private fun emitMappedLine(line: String, span: SourceSpan) {
            val cLine = currentCLine
            val fid = fileIdOf(span)
            sourceMapEntries += SourceMapEntry(cLine, fid, span.file, span.line, span.col)
            emitLine(line)
        }

        private fun orderedStructs(): List<IrStructDef> {
            val visited = HashSet<String>()
            val out = mutableListOf<IrStructDef>()
            fun dfs(s: IrStructDef) {
                if (!visited.add(s.id)) return
                for (f in s.fields) {
                    var ft: IrType = f.type
                    while (ft is IrType.Nullable) ft = ft.inner
                    if (ft is IrType.StructVal) {
                        structById[ft.structId]?.let(::dfs)
                    }
                }
                out += s
            }
            for (s in module.structs) dfs(s)
            return out
        }

        private fun appendAggregateTypeDecls(sb: StringBuilder) {
            if (usesIntArray) {
                sb.append("typedef struct {\n")
                sb.append("    int32_t *data;\n")
                sb.append("    int32_t len;\n")
                sb.append("} kotl_i32_slice_t;\n\n")
            }
            if (usesStrView) {
                sb.append("#define KOTL_HAS_STR_VIEW 1\n")
                sb.append("typedef struct {\n")
                sb.append("    const uint8_t *data;\n")
                sb.append("    int32_t byte_len;\n")
                sb.append("} kotl_str_view_t;\n\n")
            }
            val structs = orderedStructs()
            val emittedNullables = HashSet<IrType.Nullable>()
            val definedStructIds = HashSet<String>()
            if (structs.isNotEmpty()) {
                for (s in structs) {
                    val cSym = cStructById.getValue(s.id)
                    if (isUnboxedScalarStruct(s.id)) {
                        sb.append("typedef ${cType(s.fields[0].type)} $cSym;\n")
                        definedStructIds += s.id
                    } else {
                        val cTag = cSym.removeSuffix("_t")
                        sb.append("typedef struct $cTag $cSym;\n")
                    }
                }
                sb.append('\n')
            }
            // H1: Interleave Nullable typedef emission inside topological struct order so `Inner?` is
            // defined immediately after `struct Inner` and BEFORE any `struct Outer { Inner? a; }`!
            fun referencedStructValIds(t: IrType): Set<String> = when (t) {
                is IrType.StructVal -> setOf(t.structId)
                is IrType.Nullable -> referencedStructValIds(t.inner)
                else -> emptySet()
            }
            fun emitNullableTypedef(n: IrType.Nullable) {
                val cn = canonicalNullableType(n)
                if (!emittedNullables.add(cn)) return
                val cName = nullableCType(cn)
                when {
                    isNullPointerNiche(cn) -> sb.append("typedef ${cType(cn.inner)} $cName;\n")
                    cn.inner === IrType.UNIT || cn.inner === IrType.VOID -> sb.append("typedef struct { bool has_value; } $cName;\n")
                    else -> sb.append("typedef struct { bool has_value; ${cType(cn.inner)} value; } $cName;\n")
                }
            }
            fun emitReadyNullables() {
                var progress = true
                while (progress) {
                    progress = false
                    for (n in usedNullableTypes) {
                        val cn = canonicalNullableType(n)
                        if (cn in emittedNullables) continue
                        val cnInner = cn.inner
                        val innerReady = if (cnInner is IrType.Nullable) canonicalNullableType(cnInner) in emittedNullables else true
                        val structsReady = referencedStructValIds(cnInner).all { it in definedStructIds }
                        if (innerReady && structsReady) {
                            emitNullableTypedef(cn)
                            progress = true
                        }
                    }
                }
            }
            emitReadyNullables()
            val boxedStructs = structs.filter { !isUnboxedScalarStruct(it.id) }
            if (boxedStructs.isNotEmpty()) {
                for (s in boxedStructs) {
                    val cTag = cStructById.getValue(s.id).removeSuffix("_t")
                    val fieldNames = cFieldNamesByStructId.getValue(s.id)
                    sb.append("struct $cTag {\n")
                    if (s.fields.isEmpty()) {
                        sb.append("    uint8_t _empty;\n")
                    } else {
                        for (f in s.fields) {
                            sb.append("    ${cType(f.type)} ${fieldNames[f.index]};\n")
                        }
                    }
                    sb.append("};\n")
                    definedStructIds += s.id
                    emitReadyNullables()
                }
                sb.append('\n')
            } else if (emittedNullables.isNotEmpty()) {
                sb.append('\n')
            }
            val beforeTail = emittedNullables.size
            for (n in usedNullableTypes) emitNullableTypedef(n)
            if (emittedNullables.size > beforeTail) sb.append('\n')
        }

        private fun buildHeader(entryFn: IrFunction, entryCSymbol: String): String {
            val sb = StringBuilder(1024)
            sb.append("/* Generated by Kotl freestanding C11 backend. */\n")
            sb.append("#ifndef ").append(headerGuard).append('\n')
            sb.append("#define ").append(headerGuard).append("\n\n")
            sb.append("#include <stdint.h>\n")
            sb.append("#include <stdbool.h>\n")
            sb.append("#include <stddef.h>\n\n")
            sb.append("enum {\n")
            sb.append("    KOTL_FAULT_DIV_BY_ZERO = 1,\n")
            sb.append("    KOTL_FAULT_INDEX_OUT_OF_BOUNDS = 2,\n")
            sb.append("    KOTL_FAULT_UNREACHABLE = 3,\n")
            sb.append("    KOTL_FAULT_NULL_POINTER = 4,\n")
            sb.append("    KOTL_FAULT_ILLEGAL_ARGUMENT = 5,\n")
            sb.append("    KOTL_FAULT_NO_SUCH_ELEMENT = 6\n")
            sb.append("};\n\n")
            sb.append("_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code);\n\n")
            if (usesIntArray || usesStrView || module.structs.isNotEmpty() || usedNullableTypes.isNotEmpty()) {
                appendAggregateTypeDecls(sb)
            }
            if (module.intrinsics.isNotEmpty()) {
                sb.append("/* Reachable board/host intrinsics */\n")
                for (intr in module.intrinsics) {
                    sb.append(formatIntrinsicDecl(intr)).append(";\n")
                }
                sb.append('\n')
            }
            sb.append("void kotl_init_globals(void);\n")
            sb.append(cType(entryFn.returnType)).append(' ').append(entryCSymbol).append("(void);\n\n")
            sb.append("#endif /* ").append(headerGuard).append(" */\n")
            return sb.toString()
        }

        private fun formatIntrinsicDecl(intr: IntrinsicContract): String {
            val ret = cType(intr.returnType)
            val params = if (intr.paramTypes.isEmpty()) {
                "void"
            } else {
                intr.paramTypes.mapIndexed { idx, t -> "${cType(t)} p_$idx" }.joinToString(", ")
            }
            return "$ret ${intr.cSymbol}($params)"
        }

        private fun buildCSource(entryFn: IrFunction) {
            emitLine("/* Generated by Kotl freestanding C11 backend (no-float=${module.noFloat}). */")
            emitLine("#include <stdint.h>")
            emitLine("#include <stdbool.h>")
            emitLine("#include <stddef.h>")
            emitLine("#if defined(__GNUC__) || defined(__clang__)")
            emitLine("#define KOTL_MAYBE_UNUSED __attribute__((unused))")
            emitLine("#define KOTL_ALWAYS_INLINE static __attribute__((always_inline)) inline")
            emitLine("#else")
            emitLine("#define KOTL_MAYBE_UNUSED")
            emitLine("#define KOTL_ALWAYS_INLINE static inline")
            emitLine("#endif")
            if (options.emitHeader) {
                emitLine("#include \"$headerFileName\"")
            } else {
                emitLine("enum { KOTL_FAULT_DIV_BY_ZERO = 1, KOTL_FAULT_INDEX_OUT_OF_BOUNDS = 2, KOTL_FAULT_UNREACHABLE = 3, KOTL_FAULT_NULL_POINTER = 4, KOTL_FAULT_ILLEGAL_ARGUMENT = 5, KOTL_FAULT_NO_SUCH_ELEMENT = 6 };")
                emitLine("_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code);")
                val decls = StringBuilder()
                appendAggregateTypeDecls(decls)
                if (decls.isNotEmpty()) {
                    for (ln in decls.toString().trimEnd('\n').split('\n')) emitLine(ln)
                }
                for (intr in module.intrinsics) {
                    emitLine("${formatIntrinsicDecl(intr)};")
                }
            }
            emitLine()

            emitHelpers()

            // Immutable .rodata UTF-8 string literals (zero heap, strictly demand-emitted)
            val liveLits = module.stringLiterals.filter { it.id in usedStringLiteralIds }
            if (liveLits.isNotEmpty()) {
                emitLine("/* Immutable .rodata UTF-8 string literals */")
                for (lit in liveLits) {
                    if (lit.utf8Bytes.isEmpty()) {
                        emitLine("static const uint8_t kotl_str_lit_${lit.id}[1] = { 0u };")
                    } else {
                        val bytes = lit.utf8Bytes.joinToString(", ") { "${it.toInt() and 0xFF}u" }
                        emitLine("static const uint8_t kotl_str_lit_${lit.id}[${lit.utf8Bytes.size}] = { $bytes };")
                    }
                }
                emitLine()
            }

            // Globals
            val hasAnyNonConstGlobalInit = module.globals.any { it.initFunctionId != null }
            if (module.globals.isNotEmpty()) {
                emitLine("/* Reachable globals */")
                for (g in module.globals) {
                    val cName = cSymByGlobalId.getValue(g.id)
                    val deferToInitFn = hasAnyNonConstGlobalInit && g.isMutable && g.constantInit != null
                    val initStr = if (deferToInitFn) {
                        defaultZeroLiteral(g.type)
                    } else {
                        g.constantInit?.let { formatStaticConstInit(it) } ?: defaultZeroLiteral(g.type)
                    }
                    emitMappedLine("static KOTL_MAYBE_UNUSED ${cType(g.type)} $cName = $initStr;", g.span)
                }
                emitLine()
            }

            // H3: Finite static callback slots using a C `union` across handlers so actual .bss
            // matches `4 + max_h(capBytes(h))` static RAM accounting (zero heap, zero function pointers)!
            if (module.callbackSlots.isNotEmpty()) {
                emitLine("/* Bounded finite callback slots */")
                for (slot in module.callbackSlots) {
                    val sId = sanitizeIdent(slot.slotId)
                    emitLine("static KOTL_MAYBE_UNUSED int32_t kotl_cb_${sId}_tag = INT32_C(0);")
                    val capHandlers = slot.handlers.filter { it.capturedParamTypes.isNotEmpty() }
                    if (capHandlers.isNotEmpty()) {
                        emitLine("static union {")
                        for (h in capHandlers) {
                            emitLine("    struct {")
                            h.capturedParamTypes.forEachIndexed { idx, pt ->
                                emitLine("        ${cType(pt)} c$idx;")
                            }
                            emitLine("    } h${h.tag};")
                        }
                        emitLine("} kotl_cb_${sId}_cap;")
                    }
                }
                emitLine()
            }

            // Forward declarations for all non-entry functions
            val nonEntryFns = module.functions.filter { !it.isEntry }
            if (nonEntryFns.isNotEmpty()) {
                emitLine("/* Forward declarations */")
                for (fn in nonEntryFns) {
                    emitLine("static ${formatFunctionSignature(fn)};")
                }
                emitLine()
            }

            // Emit all non-entry functions
            for (fn in nonEntryFns) {
                emitFunction(fn, isStatic = true)
                emitLine()
            }

            // Emit global initializer entrypoint in exact topological source order
            emitLine("void kotl_init_globals(void) {")
            for (g in module.globals) {
                val initFnId = g.initFunctionId
                if (initFnId != null) {
                    val initCSym = cSymByFnId.getValue(initFnId)
                    emitMappedLine("    $initCSym();", g.span)
                } else if (hasAnyNonConstGlobalInit && g.isMutable && g.constantInit != null) {
                    val cName = cSymByGlobalId.getValue(g.id)
                    emitMappedLine("    $cName = ${formatConstAtom(g.constantInit!!)};", g.span)
                }
            }
            emitLine("}")
            emitLine()

            // Emit entry function
            emitFunction(entryFn, isStatic = false)
        }

        private fun registerHelper(name: String, calls: List<String> = emptyList()) {
            emittedHelperSymbols += name
            if (calls.isNotEmpty()) {
                helperCallEdges.getOrPut(name) { LinkedHashSet() }.addAll(calls)
            }
        }

        private fun collectEqCallsForType(type: IrType): List<String> = when (type) {
            is IrType.StrView -> listOf("kotl_str_eq")
            is IrType.StructVal -> if (isUnboxedScalarStruct(type.structId)) emptyList() else listOf("kotl_eq_struct_${structIndexById.getValue(type.structId)}")
            is IrType.Nullable -> if (isNullPointerNiche(type)) emptyList() else listOf("kotl_eq_opt_${nullableTag(type.inner)}")
            else -> emptyList()
        }

        private fun emitHelpers() {
            val needAny = usedHelpers.isNotEmpty() ||
                usedCheckedUnwrapTypes.isNotEmpty() ||
                usedStructEqIds.isNotEmpty() ||
                usedNullableEqTypes.isNotEmpty()
            if (!needAny) return
            emitLine("/* UB-free fixed-width helpers (strictly demand-emitted) */")
            if ("kotl_add_i32" in usedHelpers) { registerHelper("kotl_add_i32"); emitLine("KOTL_ALWAYS_INLINE int32_t kotl_add_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a + (uint32_t)b); }") }
            if ("kotl_sub_i32" in usedHelpers) { registerHelper("kotl_sub_i32"); emitLine("KOTL_ALWAYS_INLINE int32_t kotl_sub_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a - (uint32_t)b); }") }
            if ("kotl_mul_i32" in usedHelpers) { registerHelper("kotl_mul_i32"); emitLine("KOTL_ALWAYS_INLINE int32_t kotl_mul_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a * (uint32_t)b); }") }
            if ("kotl_neg_i32" in usedHelpers) { registerHelper("kotl_neg_i32"); emitLine("KOTL_ALWAYS_INLINE int32_t kotl_neg_i32(int32_t a) { return (int32_t)(0u - (uint32_t)a); }") }
            if ("kotl_add_i64" in usedHelpers) { registerHelper("kotl_add_i64"); emitLine("KOTL_ALWAYS_INLINE int64_t kotl_add_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a + (uint64_t)b); }") }
            if ("kotl_sub_i64" in usedHelpers) { registerHelper("kotl_sub_i64"); emitLine("KOTL_ALWAYS_INLINE int64_t kotl_sub_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a - (uint64_t)b); }") }
            if ("kotl_mul_i64" in usedHelpers) { registerHelper("kotl_mul_i64"); emitLine("KOTL_ALWAYS_INLINE int64_t kotl_mul_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a * (uint64_t)b); }") }
            if ("kotl_neg_i64" in usedHelpers) { registerHelper("kotl_neg_i64"); emitLine("KOTL_ALWAYS_INLINE int64_t kotl_neg_i64(int64_t a) { return (int64_t)(0ull - (uint64_t)a); }") }

            if ("kotl_div_i32" in usedHelpers) {
                registerHelper("kotl_div_i32", listOf("kotl_fault"))
                emitLine("static inline int32_t kotl_div_i32(int32_t a, int32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT32_MIN && b == -1) { return INT32_MIN; }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_i32" in usedHelpers) {
                registerHelper("kotl_rem_i32", listOf("kotl_fault"))
                emitLine("static inline int32_t kotl_rem_i32(int32_t a, int32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT32_MIN && b == -1) { return 0; }")
                emitLine("    return a % b;")
                emitLine("}")
            }
            if ("kotl_div_i64" in usedHelpers) {
                registerHelper("kotl_div_i64", listOf("kotl_fault"))
                emitLine("static inline int64_t kotl_div_i64(int64_t a, int64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT64_MIN && b == -1) { return INT64_MIN; }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_i64" in usedHelpers) {
                registerHelper("kotl_rem_i64", listOf("kotl_fault"))
                emitLine("static inline int64_t kotl_rem_i64(int64_t a, int64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT64_MIN && b == -1) { return 0; }")
                emitLine("    return a % b;")
                emitLine("}")
            }
            if ("kotl_div_u32" in usedHelpers) {
                registerHelper("kotl_div_u32", listOf("kotl_fault"))
                emitLine("static inline uint32_t kotl_div_u32(uint32_t a, uint32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0u) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_u32" in usedHelpers) {
                registerHelper("kotl_rem_u32", listOf("kotl_fault"))
                emitLine("static inline uint32_t kotl_rem_u32(uint32_t a, uint32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0u) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a % b;")
                emitLine("}")
            }
            if ("kotl_div_u64" in usedHelpers) {
                registerHelper("kotl_div_u64", listOf("kotl_fault"))
                emitLine("static inline uint64_t kotl_div_u64(uint64_t a, uint64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0ull) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_u64" in usedHelpers) {
                registerHelper("kotl_rem_u64", listOf("kotl_fault"))
                emitLine("static inline uint64_t kotl_rem_u64(uint64_t a, uint64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0ull) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a % b;")
                emitLine("}")
            }

            if ("kotl_shl_i32" in usedHelpers) {
                registerHelper("kotl_shl_i32")
                emitLine("KOTL_ALWAYS_INLINE int32_t kotl_shl_i32(int32_t a, int32_t b) { return (int32_t)(((uint32_t)a) << (((uint32_t)b) & 31u)); }")
            }
            if ("kotl_ushr_i32" in usedHelpers) {
                registerHelper("kotl_ushr_i32")
                emitLine("KOTL_ALWAYS_INLINE int32_t kotl_ushr_i32(int32_t a, int32_t b) { return (int32_t)(((uint32_t)a) >> (((uint32_t)b) & 31u)); }")
            }
            if ("kotl_shr_i32" in usedHelpers) {
                registerHelper("kotl_shr_i32")
                emitLine("KOTL_ALWAYS_INLINE int32_t kotl_shr_i32(int32_t a, int32_t b) {")
                emitLine("#if defined(__GNUC__) || defined(__clang__)")
                emitLine("    return a >> (int32_t)(((uint32_t)b) & 31u);")
                emitLine("#else")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    uint32_t ua = (uint32_t)a;")
                emitLine("    uint32_t m = UINT32_C(0) - (ua >> 31u);")
                emitLine("    return (int32_t)(((ua ^ m) >> s) ^ m);")
                emitLine("#endif")
                emitLine("}")
            }
            if ("kotl_shl_i64" in usedHelpers) {
                registerHelper("kotl_shl_i64")
                emitLine("KOTL_ALWAYS_INLINE int64_t kotl_shl_i64(int64_t a, int32_t b) { return (int64_t)(((uint64_t)a) << (((uint32_t)b) & 63u)); }")
            }
            if ("kotl_ushr_i64" in usedHelpers) {
                registerHelper("kotl_ushr_i64")
                emitLine("KOTL_ALWAYS_INLINE int64_t kotl_ushr_i64(int64_t a, int32_t b) { return (int64_t)(((uint64_t)a) >> (((uint32_t)b) & 63u)); }")
            }
            if ("kotl_shr_i64" in usedHelpers) {
                registerHelper("kotl_shr_i64")
                emitLine("KOTL_ALWAYS_INLINE int64_t kotl_shr_i64(int64_t a, int32_t b) {")
                emitLine("#if defined(__GNUC__) || defined(__clang__)")
                emitLine("    return a >> (int32_t)(((uint32_t)b) & 63u);")
                emitLine("#else")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    uint64_t ua = (uint64_t)a;")
                emitLine("    uint64_t m = UINT64_C(0) - (ua >> 63u);")
                emitLine("    return (int64_t)(((ua ^ m) >> s) ^ m);")
                emitLine("#endif")
                emitLine("}")
            }
            if ("kotl_shl_u32" in usedHelpers) { registerHelper("kotl_shl_u32"); emitLine("KOTL_ALWAYS_INLINE uint32_t kotl_shl_u32(uint32_t a, int32_t b) { return a << (((uint32_t)b) & 31u); }") }
            if ("kotl_shr_u32" in usedHelpers) { registerHelper("kotl_shr_u32"); emitLine("KOTL_ALWAYS_INLINE uint32_t kotl_shr_u32(uint32_t a, int32_t b) { return a >> (((uint32_t)b) & 31u); }") }
            if ("kotl_shl_u64" in usedHelpers) { registerHelper("kotl_shl_u64"); emitLine("KOTL_ALWAYS_INLINE uint64_t kotl_shl_u64(uint64_t a, int32_t b) { return a << (((uint32_t)b) & 63u); }") }
            if ("kotl_shr_u64" in usedHelpers) { registerHelper("kotl_shr_u64"); emitLine("KOTL_ALWAYS_INLINE uint64_t kotl_shr_u64(uint64_t a, int32_t b) { return a >> (((uint32_t)b) & 63u); }") }

            if (usesIntArray) {
                if ("kotl_zero_i32" in usedHelpers) {
                    registerHelper("kotl_zero_i32")
                    emitLine("#if defined(__clang__)")
                    emitLine("__attribute__((no_builtin(\"memset\")))")
                    emitLine("#elif defined(__GNUC__)")
                    emitLine("__attribute__((optimize(\"no-tree-loop-distribute-patterns\")))")
                    emitLine("#endif")
                    emitLine("static inline void kotl_zero_i32(int32_t *dst, int32_t count) {")
                    emitLine("#if defined(__clang__) || defined(__GNUC__)")
                    emitLine("    for (int32_t i = INT32_C(0); i < count; ++i) { dst[i] = INT32_C(0); }")
                    emitLine("#else")
                    emitLine("    volatile int32_t *p = dst;")
                    emitLine("    for (int32_t i = INT32_C(0); i < count; ++i) { p[i] = INT32_C(0); }")
                    emitLine("#endif")
                    emitLine("}")
                }
                if ("kotl_i32_array_get" in usedHelpers) {
                    registerHelper("kotl_i32_array_get", listOf("kotl_fault"))
                    emitLine("static inline int32_t kotl_i32_array_get(kotl_i32_slice_t arr, int32_t idx, uint32_t fid, uint32_t ln) {")
                    emitLine("    if ((uint32_t)idx >= (uint32_t)arr.len) { kotl_fault(fid, ln, KOTL_FAULT_INDEX_OUT_OF_BOUNDS); }")
                    emitLine("    return arr.data[idx];")
                    emitLine("}")
                }
                if ("kotl_i32_array_set" in usedHelpers) {
                    registerHelper("kotl_i32_array_set", listOf("kotl_fault"))
                    emitLine("static inline void kotl_i32_array_set(kotl_i32_slice_t arr, int32_t idx, int32_t val, uint32_t fid, uint32_t ln) {")
                    emitLine("    if ((uint32_t)idx >= (uint32_t)arr.len) { kotl_fault(fid, ln, KOTL_FAULT_INDEX_OUT_OF_BOUNDS); }")
                    emitLine("    arr.data[idx] = val;")
                    emitLine("}")
                }
            }
            if ("kotl_str_utf16_len" in usedHelpers) {
                registerHelper("kotl_str_utf16_len")
                emitLine("static inline int32_t kotl_str_utf16_len(kotl_str_view_t s) {")
                emitLine("    int32_t units = INT32_C(0);")
                emitLine("    int32_t i = INT32_C(0);")
                emitLine("    while (i < s.byte_len) {")
                emitLine("        uint8_t b = s.data[i];")
                emitLine("        if (b < 0x80u) { units += INT32_C(1); i += INT32_C(1); }")
                emitLine("        else if ((b & 0xE0u) == 0xC0u) { units += INT32_C(1); i += INT32_C(2); }")
                emitLine("        else if ((b & 0xF0u) == 0xE0u) { units += INT32_C(1); i += INT32_C(3); }")
                emitLine("        else if ((b & 0xF8u) == 0xF0u) { units += INT32_C(2); i += INT32_C(4); }")
                emitLine("        else { units += INT32_C(1); i += INT32_C(1); }")
                emitLine("    }")
                emitLine("    return units;")
                emitLine("}")
            }
            if ("kotl_str_eq" in usedHelpers) {
                registerHelper("kotl_str_eq")
                emitLine("static inline bool kotl_str_eq(kotl_str_view_t a, kotl_str_view_t b) {")
                emitLine("    if (a.byte_len != b.byte_len) { return false; }")
                emitLine("    for (int32_t i = INT32_C(0); i < a.byte_len; ++i) {")
                emitLine("        if (a.data[i] != b.data[i]) { return false; }")
                emitLine("    }")
                emitLine("    return true;")
                emitLine("}")
            }
            if ("kotl_fmt_str" in usedHelpers) {
                registerHelper("kotl_fmt_str")
                emitLine("static inline int32_t kotl_fmt_str(uint8_t *dst, int32_t pos, int32_t cap, kotl_str_view_t s) {")
                emitLine("    for (int32_t i = INT32_C(0); i < s.byte_len && pos < cap; ++i) { dst[pos++] = s.data[i]; }")
                emitLine("    return pos;")
                emitLine("}")
            }
            if ("kotl_fmt_u32" in usedHelpers) {
                registerHelper("kotl_fmt_u32")
                emitLine("static inline int32_t kotl_fmt_u32(uint8_t *dst, int32_t pos, int32_t cap, uint32_t v) {")
                emitLine("    static const uint32_t p10[10] = { UINT32_C(1000000000), UINT32_C(100000000), UINT32_C(10000000), UINT32_C(1000000), UINT32_C(100000), UINT32_C(10000), UINT32_C(1000), UINT32_C(100), UINT32_C(10), UINT32_C(1) };")
                emitLine("    bool started = false;")
                emitLine("    for (int32_t k = INT32_C(0); k < INT32_C(10); ++k) {")
                emitLine("        uint32_t d = UINT32_C(0);")
                emitLine("        uint32_t step = p10[k];")
                emitLine("        while (v >= step) { v -= step; ++d; }")
                emitLine("        if (d != UINT32_C(0) || started || k == INT32_C(9)) { started = true; if (pos < cap) { dst[pos++] = (uint8_t)('0' + (uint8_t)d); } }")
                emitLine("    }")
                emitLine("    return pos;")
                emitLine("}")
            }
            if ("kotl_fmt_i32" in usedHelpers) {
                registerHelper("kotl_fmt_i32", listOf("kotl_fmt_u32"))
                emitLine("static inline int32_t kotl_fmt_i32(uint8_t *dst, int32_t pos, int32_t cap, int32_t v) {")
                emitLine("    uint32_t mag = (uint32_t)v;")
                emitLine("    if (v < INT32_C(0)) { if (pos < cap) { dst[pos++] = (uint8_t)'-'; } mag = UINT32_C(0) - mag; }")
                emitLine("    return kotl_fmt_u32(dst, pos, cap, mag);")
                emitLine("}")
            }
            if ("kotl_fmt_u64" in usedHelpers) {
                registerHelper("kotl_fmt_u64", listOf("kotl_fmt_u32"))
                emitLine("static inline int32_t kotl_fmt_u64(uint8_t *dst, int32_t pos, int32_t cap, uint64_t v) {")
                emitLine("    if (v <= (uint64_t)UINT32_MAX) { return kotl_fmt_u32(dst, pos, cap, (uint32_t)v); }")
                emitLine("    static const uint64_t p10[20] = { UINT64_C(10000000000000000000), UINT64_C(1000000000000000000), UINT64_C(100000000000000000), UINT64_C(10000000000000000), UINT64_C(1000000000000000), UINT64_C(100000000000000), UINT64_C(10000000000000), UINT64_C(1000000000000), UINT64_C(100000000000), UINT64_C(10000000000), UINT64_C(1000000000), UINT64_C(100000000), UINT64_C(10000000), UINT64_C(1000000), UINT64_C(100000), UINT64_C(10000), UINT64_C(1000), UINT64_C(100), UINT64_C(10), UINT64_C(1) };")
                emitLine("    bool started = false;")
                emitLine("    for (int32_t k = INT32_C(0); k < INT32_C(20); ++k) {")
                emitLine("        uint32_t d = UINT32_C(0);")
                emitLine("        uint64_t step = p10[k];")
                emitLine("        while (v >= step) { v -= step; ++d; }")
                emitLine("        if (d != UINT32_C(0) || started || k == INT32_C(19)) { started = true; if (pos < cap) { dst[pos++] = (uint8_t)('0' + (uint8_t)d); } }")
                emitLine("    }")
                emitLine("    return pos;")
                emitLine("}")
            }
            if ("kotl_fmt_i64" in usedHelpers) {
                registerHelper("kotl_fmt_i64", listOf("kotl_fmt_u64"))
                emitLine("static inline int32_t kotl_fmt_i64(uint8_t *dst, int32_t pos, int32_t cap, int64_t v) {")
                emitLine("    uint64_t mag = (uint64_t)v;")
                emitLine("    if (v < INT64_C(0)) { if (pos < cap) { dst[pos++] = (uint8_t)'-'; } mag = UINT64_C(0) - mag; }")
                emitLine("    return kotl_fmt_u64(dst, pos, cap, mag);")
                emitLine("}")
            }
            if ("kotl_fmt_bool" in usedHelpers) {
                registerHelper("kotl_fmt_bool")
                emitLine("static inline int32_t kotl_fmt_bool(uint8_t *dst, int32_t pos, int32_t cap, bool v) {")
                emitLine("    static const uint8_t t_str[4] = { 't', 'r', 'u', 'e' };")
                emitLine("    static const uint8_t f_str[5] = { 'f', 'a', 'l', 's', 'e' };")
                emitLine("    const uint8_t *src = v ? t_str : f_str;")
                emitLine("    int32_t len = v ? INT32_C(4) : INT32_C(5);")
                emitLine("    for (int32_t i = INT32_C(0); i < len && pos < cap; ++i) { dst[pos++] = src[i]; }")
                emitLine("    return pos;")
                emitLine("}")
            }
            if ("kotl_fmt_null" in usedHelpers) {
                registerHelper("kotl_fmt_null")
                emitLine("static inline int32_t kotl_fmt_null(uint8_t *dst, int32_t pos, int32_t cap) {")
                emitLine("    static const uint8_t n_str[4] = { 'n', 'u', 'l', 'l' };")
                emitLine("    for (int32_t i = INT32_C(0); i < INT32_C(4) && pos < cap; ++i) { dst[pos++] = n_str[i]; }")
                emitLine("    return pos;")
                emitLine("}")
            }
            for (n in usedCheckedUnwrapTypes) {
                val tag = nullableTag(n.inner)
                val optC = nullableCType(n)
                registerHelper("kotl_unwrap_$tag", listOf("kotl_fault"))
                when {
                    isNullPointerNiche(n) -> {
                        emitLine("static inline ${cType(n.inner)} kotl_unwrap_$tag($optC opt, uint32_t fid, uint32_t ln) {")
                        emitLine("    if (opt == NULL) { kotl_fault(fid, ln, KOTL_FAULT_NULL_POINTER); }")
                        emitLine("    return opt;")
                        emitLine("}")
                    }
                    n.inner === IrType.UNIT || n.inner === IrType.VOID -> {
                        emitLine("static inline void kotl_unwrap_$tag($optC opt, uint32_t fid, uint32_t ln) {")
                        emitLine("    if (!opt.has_value) { kotl_fault(fid, ln, KOTL_FAULT_NULL_POINTER); }")
                        emitLine("}")
                    }
                    else -> {
                        emitLine("static inline ${cType(n.inner)} kotl_unwrap_$tag($optC opt, uint32_t fid, uint32_t ln) {")
                        emitLine("    if (!opt.has_value) { kotl_fault(fid, ln, KOTL_FAULT_NULL_POINTER); }")
                        emitLine("    return opt.value;")
                        emitLine("}")
                    }
                }
            }

            // Emit struct & nullable equality helpers in topological dependency order (inner before outer!)
            val emittedStructEq = HashSet<String>()
            val emittedNullableEq = HashSet<IrType.Nullable>()
            fun eqDepReady(t: IrType): Boolean = when (t) {
                is IrType.StructVal -> isUnboxedScalarStruct(t.structId) || t.structId in emittedStructEq
                is IrType.Nullable -> isNullPointerNiche(t) || canonicalNullableType(t) in emittedNullableEq
                else -> true
            }
            fun emitStructEq(sid: String) {
                val def = structById.getValue(sid)
                val stC = cStructById.getValue(sid)
                val idx = structIndexById.getValue(sid)
                val fieldNames = cFieldNamesByStructId.getValue(sid)
                val hName = "kotl_eq_struct_$idx"
                registerHelper(hName, def.fields.flatMap { collectEqCallsForType(it.type) })
                emitLine("static inline bool $hName($stC a, $stC b) {")
                if (def.fields.isEmpty()) {
                    emitLine("    (void)a; (void)b; return true;")
                } else {
                    val checks = def.fields.joinToString(" && ") { f ->
                        val fname = fieldNames[f.index]
                        formatEqualityExpr(f.type, "a.$fname", "b.$fname")
                    }
                    emitLine("    return $checks;")
                }
                emitLine("}")
                emittedStructEq += sid
            }
            fun emitNullableEq(n: IrType.Nullable) {
                val tag = nullableTag(n.inner)
                val optC = nullableCType(n)
                val hName = "kotl_eq_opt_$tag"
                registerHelper(hName, collectEqCallsForType(n.inner))
                emitLine("static inline bool $hName($optC a, $optC b) {")
                emitLine("    if (!a.has_value && !b.has_value) { return true; }")
                emitLine("    if (a.has_value != b.has_value) { return false; }")
                if (n.inner === IrType.UNIT || n.inner === IrType.VOID) {
                    emitLine("    return true;")
                } else {
                    emitLine("    return ${formatEqualityExpr(n.inner, "a.value", "b.value")};")
                }
                emitLine("}")
                emittedNullableEq += n
            }

            var eqProgress = true
            while (eqProgress) {
                eqProgress = false
                for (sid in usedStructEqIds) {
                    if (sid in emittedStructEq) continue
                    val def = structById[sid] ?: continue
                    if (def.fields.all { eqDepReady(it.type) }) {
                        emitStructEq(sid)
                        eqProgress = true
                    }
                }
                for (n in usedNullableEqTypes) {
                    if (n in emittedNullableEq) continue
                    if (eqDepReady(n.inner)) {
                        emitNullableEq(n)
                        eqProgress = true
                    }
                }
            }
            for (sid in usedStructEqIds) if (sid !in emittedStructEq) emitStructEq(sid)
            for (n in usedNullableEqTypes) if (n !in emittedNullableEq) emitNullableEq(n)
            emitLine()
        }

        private fun formatEqualityExpr(type: IrType, l: String, r: String): String = when (type) {
            is IrType.StrView -> "kotl_str_eq($l, $r)"
            is IrType.StructVal -> if (isUnboxedScalarStruct(type.structId)) {
                "($l == $r)"
            } else {
                "kotl_eq_struct_${structIndexById.getValue(type.structId)}($l, $r)"
            }
            is IrType.Nullable -> if (isNullPointerNiche(type)) {
                "($l == $r)"
            } else {
                "kotl_eq_opt_${nullableTag(type.inner)}($l, $r)"
            }
            is IrType.IntArray -> "(($l.data == $r.data) && ($l.len == $r.len))"
            else -> "($l == $r)"
        }

        private fun formatFunctionSignature(fn: IrFunction): String {
            val cName = cSymByFnId.getValue(fn.id)
            val ret = cType(fn.returnType)
            val paramNames = cParamNamesByFnId.getValue(fn.id)
            val paramDecls = fn.params.map { p ->
                "${cType(p.type)} ${paramNames[p.index]}"
            }.toMutableList()
            when (val csr = fn.callerSlotReturn) {
                is IrCallerSlotReturn.IntArraySlot -> paramDecls += "int32_t *kotl_out_slot"
                is IrCallerSlotReturn.StructSlot -> paramDecls += "${cStructById.getValue(csr.structId)} *kotl_out_slot"
                null -> Unit
            }
            val params = if (paramDecls.isEmpty()) "void" else paramDecls.joinToString(", ")
            return "$ret $cName($params)"
        }

        private data class FunctionUsage(
            val usedParams: Set<Int>,
            val readLocals: Set<Int>,
            val writtenLocals: Set<Int>,
            val readTemps: Set<Int>,
            val writtenTemps: Set<Int>,
            val usedSlots: Set<Int>,
            val usedStructSlots: Set<Int>,
            val usedByteBufSlots: Set<Int>,
            val callSlotIdByStmtKey: Map<Pair<Int, Int>, Pair<Int, IrCallerSlotReturn>>,
            val tempDefCount: Map<Int, Int>,
            val tempReadCount: Map<Int, Int>,
            val uniqueTempReadSite: Map<Int, Pair<Int, Int>>, // tid -> (blockId, stmtIdx or blk.statements.size for terminator)
        )

        private fun analyzeUsage(fn: IrFunction): FunctionUsage {
            val usedParams = HashSet<Int>()
            val readLocals = HashSet<Int>()
            val writtenLocals = HashSet<Int>()
            val readTemps = HashSet<Int>()
            val writtenTemps = HashSet<Int>()
            val usedSlots = HashSet<Int>()
            val usedStructSlots = HashSet<Int>()
            val usedByteBufSlots = HashSet<Int>()
            val callSlotIdByStmtKey = LinkedHashMap<Pair<Int, Int>, Pair<Int, IrCallerSlotReturn>>()
            val tempDefCount = HashMap<Int, Int>(fn.temps.size * 2)
            val tempReadCount = HashMap<Int, Int>(fn.temps.size * 2)
            val uniqueTempReadSite = HashMap<Int, Pair<Int, Int>>(fn.temps.size * 2)
            var nextCallSlotId = 0

            fun scanRead(a: IrAtom?, blkId: Int, siteIdx: Int) {
                when (a) {
                    is IrAtom.ParamRef -> usedParams += a.paramIndex
                    is IrAtom.LocalRef -> readLocals += a.localId
                    is IrAtom.TempRef -> {
                        readTemps += a.tempId
                        val cnt = (tempReadCount[a.tempId] ?: 0) + 1
                        tempReadCount[a.tempId] = cnt
                        if (cnt == 1) uniqueTempReadSite[a.tempId] = blkId to siteIdx else uniqueTempReadSite.remove(a.tempId)
                    }
                    else -> Unit
                }
            }

            fun recordDef(tid: Int) {
                tempDefCount[tid] = (tempDefCount[tid] ?: 0) + 1
            }

            for (blk in fn.blocks) {
                val bid = blk.id
                for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.EvalTemp -> {
                            writtenTemps += stmt.tempId
                            recordDef(stmt.tempId)
                            when (val e = stmt.expr) {
                                is IrExpr.Atom -> scanRead(e.atom, bid, stmtIdx)
                                is IrExpr.Unary -> scanRead(e.operand, bid, stmtIdx)
                                is IrExpr.Binary -> { scanRead(e.left, bid, stmtIdx); scanRead(e.right, bid, stmtIdx) }
                                is IrExpr.Cast -> scanRead(e.operand, bid, stmtIdx)
                                is IrExpr.ArrayLen -> scanRead(e.array, bid, stmtIdx)
                                is IrExpr.ArrayGet -> { scanRead(e.array, bid, stmtIdx); scanRead(e.index, bid, stmtIdx) }
                                is IrExpr.WrapNullable -> scanRead(e.value, bid, stmtIdx)
                                is IrExpr.IsNull -> scanRead(e.operand, bid, stmtIdx)
                                is IrExpr.UnwrapNullable -> scanRead(e.operand, bid, stmtIdx)
                                is IrExpr.FieldGet -> scanRead(e.target, bid, stmtIdx)
                                is IrExpr.ConstructStructVal -> e.fieldValues.forEach { scanRead(it, bid, stmtIdx) }
                                is IrExpr.AddrOfLocal -> {
                                    readLocals += e.localId
                                    writtenLocals += e.localId
                                }
                                is IrExpr.LoadCell -> scanRead(e.cell, bid, stmtIdx)
                                is IrExpr.StrUtf16Len -> scanRead(e.str, bid, stmtIdx)
                                is IrExpr.StrByteLen -> scanRead(e.str, bid, stmtIdx)
                                is IrExpr.StrEq -> { scanRead(e.left, bid, stmtIdx); scanRead(e.right, bid, stmtIdx) }
                                is IrExpr.SliceView -> { scanRead(e.array, bid, stmtIdx); scanRead(e.length, bid, stmtIdx) }
                            }
                        }
                        is IrStmt.AssignTemp -> {
                            writtenTemps += stmt.tempId
                            recordDef(stmt.tempId)
                            scanRead(stmt.value, bid, stmtIdx)
                        }
                        is IrStmt.StoreLocal -> {
                            writtenLocals += stmt.localId
                            scanRead(stmt.value, bid, stmtIdx)
                        }
                        is IrStmt.StoreGlobal -> scanRead(stmt.value, bid, stmtIdx)
                        is IrStmt.AllocIntArray -> {
                            usedSlots += stmt.slotId
                            writtenTemps += stmt.destTempId
                            recordDef(stmt.destTempId)
                        }
                        is IrStmt.ArraySet -> {
                            scanRead(stmt.array, bid, stmtIdx)
                            scanRead(stmt.index, bid, stmtIdx)
                            scanRead(stmt.value, bid, stmtIdx)
                        }
                        is IrStmt.AllocStruct -> {
                            usedStructSlots += stmt.slotId
                            writtenTemps += stmt.destTempId
                            recordDef(stmt.destTempId)
                            stmt.fieldValues.forEach { scanRead(it, bid, stmtIdx) }
                        }
                        is IrStmt.FieldSet -> { scanRead(stmt.target, bid, stmtIdx); scanRead(stmt.value, bid, stmtIdx) }
                        is IrStmt.StoreCell -> { scanRead(stmt.cell, bid, stmtIdx); scanRead(stmt.value, bid, stmtIdx) }
                        is IrStmt.FormatString -> {
                            usedByteBufSlots += stmt.slotId
                            writtenTemps += stmt.destTempId
                            recordDef(stmt.destTempId)
                            stmt.parts.forEach { scanRead(it, bid, stmtIdx) }
                        }
                        is IrStmt.RegisterCallback -> stmt.capturedAtoms.forEach { scanRead(it, bid, stmtIdx) }
                        is IrStmt.DispatchCallback,
                        is IrStmt.ClearCallback,
                        is IrStmt.EnterReclaimScope,
                        is IrStmt.ExitReclaimScope,
                        is IrStmt.BeginBorrow,
                        is IrStmt.EndBorrow,
                        is IrStmt.SurrenderValue,
                        -> Unit
                        is IrStmt.Call -> {
                            stmt.args.forEach { scanRead(it, bid, stmtIdx) }
                            stmt.destTempId?.let { recordDef(it) }
                            val callee = fnById[stmt.targetFunctionId]
                            val csr = callee?.callerSlotReturn
                            if (csr != null) {
                                callSlotIdByStmtKey[bid to stmtIdx] = nextCallSlotId++ to csr
                            }
                        }
                        is IrStmt.IntrinsicCall -> {
                            stmt.args.forEach { scanRead(it, bid, stmtIdx) }
                            stmt.destTempId?.let { recordDef(it) }
                        }
                    }
                }
                val termIdx = blk.statements.size
                when (val t = blk.terminator) {
                    is IrTerminator.Branch -> scanRead(t.condition, bid, termIdx)
                    is IrTerminator.Return -> scanRead(t.value, bid, termIdx)
                    is IrTerminator.Switch -> scanRead(t.subject, bid, termIdx)
                    is IrTerminator.Goto, is IrTerminator.Fault -> Unit
                }
            }
            for (blk in fn.blocks) {
                for (stmt in blk.statements) {
                    if (stmt is IrStmt.Call) {
                        val dest = stmt.destTempId
                        if (dest != null && dest in readTemps) writtenTemps += dest
                    }
                    if (stmt is IrStmt.IntrinsicCall) {
                        val dest = stmt.destTempId
                        if (dest != null && dest in readTemps) writtenTemps += dest
                    }
                }
            }
            return FunctionUsage(
                usedParams = usedParams,
                readLocals = readLocals,
                writtenLocals = writtenLocals,
                readTemps = readTemps,
                writtenTemps = writtenTemps,
                usedSlots = usedSlots,
                usedStructSlots = usedStructSlots,
                usedByteBufSlots = usedByteBufSlots,
                callSlotIdByStmtKey = callSlotIdByStmtKey,
                tempDefCount = tempDefCount,
                tempReadCount = tempReadCount,
                uniqueTempReadSite = uniqueTempReadSite,
            )
        }

        private fun isFoldablePureExpr(e: IrExpr): Boolean = when (e) {
            is IrExpr.Atom,
            is IrExpr.Unary,
            is IrExpr.Cast,
            is IrExpr.ArrayLen,
            is IrExpr.IsNull,
            is IrExpr.FieldGet,
            is IrExpr.AddrOfLocal,
            is IrExpr.LoadCell,
            is IrExpr.StrByteLen,
            is IrExpr.StrUtf16Len,
            is IrExpr.StrEq,
            -> true
            is IrExpr.ArrayGet -> !e.boundsChecked
            is IrExpr.UnwrapNullable -> !e.checked && e.type !== IrType.UNIT && e.type !== IrType.VOID
            is IrExpr.Binary -> if (e.op == IrBinaryOp.DIV || e.op == IrBinaryOp.REM) {
                classifyConstantDivisor(e.left.type, e.right) != ConstDivKind.RUNTIME_HELPER
            } else {
                true
            }
            is IrExpr.WrapNullable,
            is IrExpr.ConstructStructVal,
            is IrExpr.SliceView,
            -> false
        }

        private fun computeBlockFoldInfo(fn: IrFunction, blk: IrBlock, usage: FunctionUsage): BlockFoldInfo {
            if (blk.statements.isEmpty()) return BlockFoldInfo(emptySet(), emptyMap())
            val candidates = HashMap<Int, FoldCandidate>()
            val foldedStmtIndices = HashSet<Int>()
            val foldedExprByTemp = HashMap<Int, String>()

            fun consumerDisallowsFold(stmt: IrStmt, tid: Int): Boolean = when (stmt) {
                // FormatString evaluates nullable parts twice (has_value + value)
                is IrStmt.FormatString -> stmt.parts.any { p -> p is IrAtom.TempRef && p.tempId == tid && p.type is IrType.Nullable }
                // IntArray equality evaluates both operands twice (.data + .len)
                is IrStmt.EvalTemp -> {
                    val e = stmt.expr
                    e is IrExpr.Binary && (e.op == IrBinaryOp.EQ || e.op == IrBinaryOp.NE) && e.left.type is IrType.IntArray
                }
                else -> false
            }

            fun collectReadDepsFromAtom(
                a: IrAtom,
                locs: MutableSet<Int>,
                globs: MutableSet<String>,
                flags: BooleanArray, // [0]=arr, [1]=struct, [2]=cell, [3]=str
                maxDepth: IntArray,
            ) {
                when (a) {
                    is IrAtom.LocalRef -> locs += a.localId
                    is IrAtom.GlobalRef -> globs += a.globalId
                    is IrAtom.TempRef -> {
                        val c = candidates[a.tempId]
                        if (c != null) {
                            locs.addAll(c.readLocals)
                            globs.addAll(c.readGlobals)
                            if (c.readsArrayMem) flags[0] = true
                            if (c.readsStructMem) flags[1] = true
                            if (c.readsCellMem) flags[2] = true
                            if (c.readsStrMem) flags[3] = true
                            if (c.depth > maxDepth[0]) maxDepth[0] = c.depth
                        }
                    }
                    else -> Unit
                }
            }

            fun consumeAtom(a: IrAtom?, disallow: Boolean) {
                if (disallow || a !is IrAtom.TempRef) return
                val cand = candidates.remove(a.tempId) ?: return
                foldedStmtIndices += cand.stmtIdx
                foldedExprByTemp[a.tempId] = cand.exprStr
            }

            fun consumeStmtReads(stmt: IrStmt) {
                when (stmt) {
                    is IrStmt.EvalTemp -> {
                        val dis = consumerDisallowsFold(stmt, -1)
                        when (val e = stmt.expr) {
                            is IrExpr.Atom -> consumeAtom(e.atom, dis)
                            is IrExpr.Unary -> consumeAtom(e.operand, dis)
                            is IrExpr.Binary -> { consumeAtom(e.left, dis); consumeAtom(e.right, dis) }
                            is IrExpr.Cast -> consumeAtom(e.operand, dis)
                            is IrExpr.ArrayLen -> consumeAtom(e.array, dis)
                            is IrExpr.ArrayGet -> { consumeAtom(e.array, dis); consumeAtom(e.index, dis) }
                            is IrExpr.WrapNullable -> consumeAtom(e.value, dis)
                            is IrExpr.IsNull -> consumeAtom(e.operand, dis)
                            is IrExpr.UnwrapNullable -> consumeAtom(e.operand, dis)
                            is IrExpr.FieldGet -> consumeAtom(e.target, dis)
                            is IrExpr.ConstructStructVal -> e.fieldValues.forEach { consumeAtom(it, dis) }
                            is IrExpr.AddrOfLocal -> Unit
                            is IrExpr.LoadCell -> consumeAtom(e.cell, dis)
                            is IrExpr.StrUtf16Len -> consumeAtom(e.str, dis)
                            is IrExpr.StrByteLen -> consumeAtom(e.str, dis)
                            is IrExpr.StrEq -> { consumeAtom(e.left, dis); consumeAtom(e.right, dis) }
                            is IrExpr.SliceView -> { consumeAtom(e.array, dis); consumeAtom(e.length, dis) }
                        }
                    }
                    is IrStmt.AssignTemp -> consumeAtom(stmt.value, false)
                    is IrStmt.StoreLocal -> consumeAtom(stmt.value, false)
                    is IrStmt.StoreGlobal -> consumeAtom(stmt.value, false)
                    is IrStmt.AllocIntArray -> Unit
                    is IrStmt.ArraySet -> {
                        consumeAtom(stmt.array, false)
                        consumeAtom(stmt.index, false)
                        consumeAtom(stmt.value, false)
                    }
                    is IrStmt.AllocStruct -> stmt.fieldValues.forEach { consumeAtom(it, false) }
                    is IrStmt.FieldSet -> { consumeAtom(stmt.target, false); consumeAtom(stmt.value, false) }
                    is IrStmt.StoreCell -> { consumeAtom(stmt.cell, false); consumeAtom(stmt.value, false) }
                    is IrStmt.FormatString -> stmt.parts.forEach { p ->
                        consumeAtom(p, p.type is IrType.Nullable)
                    }
                    is IrStmt.RegisterCallback -> stmt.capturedAtoms.forEach { consumeAtom(it, false) }
                    is IrStmt.DispatchCallback,
                    is IrStmt.ClearCallback,
                    is IrStmt.EnterReclaimScope,
                    is IrStmt.ExitReclaimScope,
                    is IrStmt.BeginBorrow,
                    is IrStmt.EndBorrow,
                    is IrStmt.SurrenderValue,
                    -> Unit
                    is IrStmt.Call -> stmt.args.forEach { consumeAtom(it, false) }
                    is IrStmt.IntrinsicCall -> stmt.args.forEach { consumeAtom(it, false) }
                }
            }

            fun invalidateForStmt(stmt: IrStmt) {
                when (stmt) {
                    is IrStmt.StoreLocal -> {
                        val isCell = fn.locals[stmt.localId].isCapturedCell
                        candidates.entries.removeIf { (_, c) -> stmt.localId in c.readLocals || (isCell && c.readsCellMem) }
                    }
                    is IrStmt.StoreGlobal -> candidates.entries.removeIf { (_, c) -> stmt.globalId in c.readGlobals }
                    is IrStmt.AllocIntArray, is IrStmt.ArraySet -> candidates.entries.removeIf { (_, c) -> c.readsArrayMem }
                    is IrStmt.AllocStruct, is IrStmt.FieldSet -> candidates.entries.removeIf { (_, c) -> c.readsStructMem }
                    is IrStmt.StoreCell -> candidates.entries.removeIf { (_, c) ->
                        c.readsCellMem || c.readGlobals.isNotEmpty() || c.readLocals.any { fn.locals[it].isCapturedCell }
                    }
                    is IrStmt.FormatString -> candidates.entries.removeIf { (_, c) -> c.readsStrMem }
                    is IrStmt.Call, is IrStmt.IntrinsicCall, is IrStmt.DispatchCallback -> candidates.entries.removeIf { (_, c) ->
                        c.readsArrayMem || c.readsStructMem || c.readsCellMem || c.readGlobals.isNotEmpty() ||
                            c.readLocals.any { fn.locals[it].isCapturedCell }
                    }
                    else -> Unit
                }
            }

            for ((idx, stmt) in blk.statements.withIndex()) {
                // XMM Layer 2: zero-runtime-cost annotations emit zero C code and never disrupt folding or loop structuring.
                if (stmt is IrStmt.EnterReclaimScope ||
                    stmt is IrStmt.ExitReclaimScope ||
                    stmt is IrStmt.BeginBorrow ||
                    stmt is IrStmt.EndBorrow ||
                    stmt is IrStmt.SurrenderValue
                ) {
                    foldedStmtIndices += idx
                    continue
                }
                // Collect dependencies BEFORE consuming candidates (in case stmt itself becomes a candidate!)
                var newCand: FoldCandidate? = null
                val destTid = when (stmt) {
                    is IrStmt.EvalTemp -> if (isFoldablePureExpr(stmt.expr)) stmt.tempId else null
                    is IrStmt.AssignTemp -> stmt.tempId
                    else -> null
                }
                if (destTid != null && usage.tempDefCount[destTid] == 1 && usage.tempReadCount[destTid] == 1) {
                    val useSite = usage.uniqueTempReadSite[destTid]
                    if (useSite != null && useSite.first == blk.id && useSite.second > idx) {
                        val useStmt = blk.statements.getOrNull(useSite.second)
                        if (useStmt == null || !consumerDisallowsFold(useStmt, destTid)) {
                            val locs = HashSet<Int>()
                            val globs = HashSet<String>()
                            val flags = BooleanArray(4)
                            val maxDepth = IntArray(1)
                            when (stmt) {
                                is IrStmt.AssignTemp -> collectReadDepsFromAtom(stmt.value, locs, globs, flags, maxDepth)
                                is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                                    is IrExpr.Atom -> collectReadDepsFromAtom(e.atom, locs, globs, flags, maxDepth)
                                    is IrExpr.Unary -> collectReadDepsFromAtom(e.operand, locs, globs, flags, maxDepth)
                                    is IrExpr.Binary -> {
                                        collectReadDepsFromAtom(e.left, locs, globs, flags, maxDepth)
                                        collectReadDepsFromAtom(e.right, locs, globs, flags, maxDepth)
                                    }
                                    is IrExpr.Cast -> collectReadDepsFromAtom(e.operand, locs, globs, flags, maxDepth)
                                    is IrExpr.ArrayLen -> collectReadDepsFromAtom(e.array, locs, globs, flags, maxDepth)
                                    is IrExpr.ArrayGet -> {
                                        flags[0] = true
                                        collectReadDepsFromAtom(e.array, locs, globs, flags, maxDepth)
                                        collectReadDepsFromAtom(e.index, locs, globs, flags, maxDepth)
                                    }
                                    is IrExpr.IsNull -> collectReadDepsFromAtom(e.operand, locs, globs, flags, maxDepth)
                                    is IrExpr.UnwrapNullable -> collectReadDepsFromAtom(e.operand, locs, globs, flags, maxDepth)
                                    is IrExpr.FieldGet -> {
                                        if (e.target.type is IrType.StructRef) flags[1] = true
                                        collectReadDepsFromAtom(e.target, locs, globs, flags, maxDepth)
                                    }
                                    is IrExpr.AddrOfLocal -> Unit
                                    is IrExpr.LoadCell -> {
                                        flags[2] = true
                                        collectReadDepsFromAtom(e.cell, locs, globs, flags, maxDepth)
                                    }
                                    is IrExpr.StrByteLen -> collectReadDepsFromAtom(e.str, locs, globs, flags, maxDepth)
                                    is IrExpr.StrUtf16Len -> {
                                        flags[3] = true
                                        collectReadDepsFromAtom(e.str, locs, globs, flags, maxDepth)
                                    }
                                    is IrExpr.StrEq -> {
                                        flags[3] = true
                                        collectReadDepsFromAtom(e.left, locs, globs, flags, maxDepth)
                                        collectReadDepsFromAtom(e.right, locs, globs, flags, maxDepth)
                                    }
                                    else -> Unit
                                }
                                else -> Unit
                            }
                            val nextDepth = maxDepth[0] + 1
                            if (nextDepth <= 4) {
                                // Snapshot surviving candidate strings BEFORE consumeStmtReads removes them!
                                val foldSnapshot = HashMap<Int, String>(foldedExprByTemp.size + candidates.size)
                                foldSnapshot.putAll(foldedExprByTemp)
                                for ((k, v) in candidates) foldSnapshot[k] = v.exprStr
                                val dummyFaults = mutableListOf<String>()
                                val exprStr = when (stmt) {
                                    is IrStmt.AssignTemp -> formatAtom(fn, stmt.value, foldSnapshot)
                                    is IrStmt.EvalTemp -> formatExpr(fn, stmt.expr, foldSnapshot, dummyFaults)
                                    else -> ""
                                }
                                if (dummyFaults.isEmpty() && exprStr.isNotEmpty()) {
                                    newCand = FoldCandidate(
                                        stmtIdx = idx,
                                        exprStr = exprStr,
                                        depth = nextDepth,
                                        readLocals = locs,
                                        readGlobals = globs,
                                        readsArrayMem = flags[0],
                                        readsStructMem = flags[1],
                                        readsCellMem = flags[2],
                                        readsStrMem = flags[3],
                                    )
                                }
                            }
                        }
                    }
                }

                // Consume any active candidates referenced by this statement
                consumeStmtReads(stmt)
                // Invalidate candidates across memory/call barriers
                invalidateForStmt(stmt)
                if (newCand != null && destTid != null) {
                    candidates[destTid] = newCand
                }
            }

            // Consume any active candidates referenced by terminator
            when (val term = blk.terminator) {
                is IrTerminator.Branch -> consumeAtom(term.condition, false)
                is IrTerminator.Return -> consumeAtom(term.value, false)
                is IrTerminator.Switch -> consumeAtom(term.subject, false)
                is IrTerminator.Goto, is IrTerminator.Fault -> Unit
            }

            return BlockFoldInfo(foldedStmtIndices, foldedExprByTemp)
        }

        private fun emitFunction(fn: IrFunction, isStatic: Boolean) {
            val qual = if (isStatic) "static " else ""
            emitMappedLine("$qual${formatFunctionSignature(fn)} {", fn.span)

            val usage = analyzeUsage(fn)
            val paramNames = cParamNamesByFnId.getValue(fn.id)
            val localNames = cLocalNamesByFnId.getValue(fn.id)

            // Compute intrablock single-use pure expression folds
            val foldByBlockId = HashMap<Int, BlockFoldInfo>(fn.blocks.size * 2)
            val foldedTemps = HashSet<Int>()
            for (blk in fn.blocks) {
                val info = computeBlockFoldInfo(fn, blk, usage)
                foldByBlockId[blk.id] = info
                foldedTemps.addAll(info.foldedExprByTemp.keys)
            }

            for (p in fn.params) {
                if (p.index !in usage.usedParams) {
                    emitLine("    (void)${paramNames[p.index]};")
                }
            }

            val csrSelf = fn.callerSlotReturn
            val delegatedArrSlot = (csrSelf as? IrCallerSlotReturn.IntArraySlot)?.slotId
            val delegatedStructSlot = (csrSelf as? IrCallerSlotReturn.StructSlot)?.slotId
            if (csrSelf is IrCallerSlotReturn.IntArraySlot && csrSelf.length == 0) {
                emitLine("    (void)kotl_out_slot;")
            }

            // Declare only referenced non-delegated static frame backing buffers
            for (slot in fn.arraySlots) {
                if (slot.length > 0 && slot.slotId in usage.usedSlots && slot.slotId != delegatedArrSlot) {
                    emitLine("    int32_t arr_${slot.slotId}[${slot.length}];")
                }
            }
            for (slot in fn.structSlots) {
                if (slot.slotId in usage.usedStructSlots && slot.slotId != delegatedStructSlot) {
                    emitLine("    ${cStructById.getValue(slot.structId)} obj_${slot.slotId};")
                }
            }
            for (slot in fn.byteBufSlots) {
                if (slot.slotId in usage.usedByteBufSlots) {
                    emitLine("    uint8_t sbuf_${slot.slotId}[${maxOf(1, slot.capacityBytes)}];")
                }
            }
            for ((csId, csr) in usage.callSlotIdByStmtKey.values) {
                when (csr) {
                    is IrCallerSlotReturn.IntArraySlot -> if (csr.length > 0) {
                        emitLine("    int32_t callslot_$csId[${csr.length}];")
                    }
                    is IrCallerSlotReturn.StructSlot -> {
                        emitLine("    ${cStructById.getValue(csr.structId)} callslot_$csId;")
                    }
                }
            }

            // Declare only referenced/written locals & non-folded temps zero-initialized at function entry.
            for (local in fn.locals) {
                if (local.id in usage.readLocals || local.id in usage.writtenLocals) {
                    emitLine("    ${cType(local.type)} ${localNames[local.id]} = ${defaultZeroLiteral(local.type)};")
                }
            }
            for (t in fn.temps) {
                if (t.type === IrType.UNIT || t.type === IrType.VOID) continue
                if (t.id !in foldedTemps && (t.id in usage.readTemps || t.id in usage.writtenTemps)) {
                    emitLine("    ${cType(t.type)} t_${t.id} = ${defaultZeroLiteral(t.type)};")
                }
            }

            // Build CFG adjacency & predecessor counts for structured C11 emission
            val blockById = fn.blocks.associateBy { it.id }
            val blockPosById = HashMap<Int, Int>(fn.blocks.size * 2)
            fn.blocks.forEachIndexed { idx, b -> blockPosById[b.id] = idx }
            val succsById = HashMap<Int, List<Int>>(fn.blocks.size * 2)
            val predsById = HashMap<Int, MutableSet<Int>>(fn.blocks.size * 2)
            val predEdgeCountById = HashMap<Int, Int>(fn.blocks.size * 2)

            for (blk in fn.blocks) {
                val outList = when (val t = blk.terminator) {
                    is IrTerminator.Goto -> listOf(t.targetBlockId)
                    is IrTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                    is IrTerminator.Switch -> t.cases.map { it.second } + t.defaultBlockId
                    else -> emptyList()
                }
                val distinctOut = LinkedHashSet<Int>(outList.size * 2)
                for (target in outList) {
                    predEdgeCountById[target] = (predEdgeCountById[target] ?: 0) + 1
                    predsById.getOrPut(target) { LinkedHashSet() }.add(blk.id)
                    distinctOut += target
                }
                succsById[blk.id] = distinctOut.toList()
            }

            val fnEntries = mutableListOf<FnEmitEntry>()
            val referencedGotoTargets = HashSet<Int>()
            val emittedBlocks = HashSet<Int>(fn.blocks.size * 2)

            fun isSinglePredFrom(targetId: Int, fromId: Int): Boolean =
                (predEdgeCountById[targetId] ?: 0) == 1 && predsById[targetId]?.singleOrNull() == fromId

            fun isUniquePredBlockFrom(targetId: Int, fromId: Int): Boolean =
                predsById[targetId]?.size == 1 && predsById[targetId]?.first() == fromId

            fun emitJump(
                targetId: Int,
                fallthroughId: Int?,
                loopCtx: LoopEmitCtx?,
                isLastInLoop: Boolean,
                span: SourceSpan,
                indent: String,
            ) {
                when {
                    loopCtx != null && targetId == loopCtx.breakTarget ->
                        fnEntries += FnEmitEntry.Mapped("${indent}break;", span)
                    loopCtx != null && targetId == loopCtx.continueTarget -> {
                        if (!isLastInLoop) {
                            fnEntries += FnEmitEntry.Mapped("${indent}continue;", span)
                        }
                    }
                    targetId == fallthroughId -> Unit // elide redundant fallthrough goto!
                    else -> {
                        referencedGotoTargets += targetId
                        fnEntries += FnEmitEntry.Mapped("${indent}goto bb_$targetId;", span)
                    }
                }
            }

            fun emitBlockStatements(blk: IrBlock, indent: String) {
                val fold = foldByBlockId.getValue(blk.id)
                for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                    if (stmtIdx in fold.foldedStmtIndices) continue
                    emitStmt(fn, blk.id, stmtIdx, stmt, usage, fold.foldedExprByTemp, indent, fnEntries)
                }
            }

            fun emitSimpleInlinedBlock(
                blk: IrBlock,
                afterTargetId: Int?,
                loopCtx: LoopEmitCtx?,
                indent: String,
                inSwitchCase: Boolean = false,
            ) {
                emittedBlocks += blk.id
                emitBlockStatements(blk, indent)
                val foldMap = foldByBlockId.getValue(blk.id).foldedExprByTemp
                when (val t = blk.terminator) {
                    is IrTerminator.Return -> {
                        if (fn.returnType === IrType.UNIT || fn.returnType === IrType.VOID) {
                            fnEntries += FnEmitEntry.Mapped("${indent}return;", t.span)
                        } else {
                            val rv = formatAtom(fn, t.value!!, foldMap)
                            fnEntries += FnEmitEntry.Mapped("${indent}return $rv;", t.span)
                        }
                    }
                    is IrTerminator.Fault -> {
                        val fid = fileIdOf(t.span)
                        fnEntries += FnEmitEntry.Mapped(
                            "${indent}kotl_fault(${fid}u, ${t.span.line}u, ${t.kind.wireCode}u);",
                            t.span,
                            listOf(t.kind.name),
                        )
                    }
                    is IrTerminator.Goto -> {
                        if (inSwitchCase) {
                            if (t.targetBlockId == afterTargetId) {
                                fnEntries += FnEmitEntry.Mapped("${indent}break;", t.span)
                            } else {
                                referencedGotoTargets += t.targetBlockId
                                fnEntries += FnEmitEntry.Mapped("${indent}goto bb_${t.targetBlockId};", t.span)
                            }
                        } else if (t.targetBlockId != afterTargetId) {
                            emitJump(t.targetBlockId, afterTargetId, loopCtx, isLastInLoop = false, t.span, indent)
                        }
                    }
                    is IrTerminator.Branch -> {
                        // Supported for inlined filter-body ending in `if (cond) break;` (other target == afterTargetId)
                        val c = stripOuterParens(formatAtom(fn, t.condition, foldMap))
                        if (loopCtx != null && t.trueBlockId == loopCtx.breakTarget && t.falseBlockId == afterTargetId) {
                            fnEntries += FnEmitEntry.Mapped("${indent}if ($c) { break; }", t.span)
                        } else if (loopCtx != null && t.falseBlockId == loopCtx.breakTarget && t.trueBlockId == afterTargetId) {
                            fnEntries += FnEmitEntry.Mapped("${indent}if (!($c)) { break; }", t.span)
                        } else if (loopCtx != null && t.trueBlockId == loopCtx.continueTarget && t.falseBlockId == afterTargetId) {
                            fnEntries += FnEmitEntry.Mapped("${indent}if ($c) { continue; }", t.span)
                        } else if (loopCtx != null && t.falseBlockId == loopCtx.continueTarget && t.trueBlockId == afterTargetId) {
                            fnEntries += FnEmitEntry.Mapped("${indent}if (!($c)) { continue; }", t.span)
                        } else {
                            referencedGotoTargets += t.trueBlockId
                            referencedGotoTargets += t.falseBlockId
                            fnEntries += FnEmitEntry.Mapped(
                                "${indent}if ($c) { goto bb_${t.trueBlockId}; } else { goto bb_${t.falseBlockId}; }",
                                t.span,
                            )
                        }
                    }
                    is IrTerminator.Switch -> Unit
                }
            }

            fun canInlineSimpleTarget(
                bid: Int,
                fromId: Int,
                expectedGotoTarget: Int?,
                loopCtx: LoopEmitCtx?,
                allowedRegion: Set<Int>?,
                allowMultipleEdgesFromSamePred: Boolean = false,
            ): Boolean {
                if (bid in emittedBlocks) return false
                if (allowedRegion != null && bid !in allowedRegion) return false
                val predOk = if (allowMultipleEdgesFromSamePred) isUniquePredBlockFrom(bid, fromId) else isSinglePredFrom(bid, fromId)
                if (!predOk) return false
                val b = blockById[bid] ?: return false
                return when (val t = b.terminator) {
                    is IrTerminator.Return, is IrTerminator.Fault -> true
                    is IrTerminator.Goto ->
                        t.targetBlockId == expectedGotoTarget ||
                            (loopCtx != null && (t.targetBlockId == loopCtx.breakTarget || t.targetBlockId == loopCtx.continueTarget))
                    is IrTerminator.Branch -> loopCtx != null && (
                        (t.trueBlockId == loopCtx.breakTarget && t.falseBlockId == expectedGotoTarget) ||
                            (t.falseBlockId == loopCtx.breakTarget && t.trueBlockId == expectedGotoTarget) ||
                            (t.trueBlockId == loopCtx.continueTarget && t.falseBlockId == expectedGotoTarget) ||
                            (t.falseBlockId == loopCtx.continueTarget && t.trueBlockId == expectedGotoTarget)
                        )
                    is IrTerminator.Switch -> false
                }
            }

            fun tryCollectWhileBody(hdr: IrBlock, bodyId: Int, exitId: Int, allowedRegion: Set<Int>?): List<IrBlock>? {
                if (bodyId in emittedBlocks) return null
                if (allowedRegion != null && bodyId !in allowedRegion) return null
                if (!isSinglePredFrom(bodyId, hdr.id)) return null

                // 1. Forward reachability from bodyId without crossing hdr.id, exitId, emitted blocks, or allowedRegion.
                val fwdReach = LinkedHashSet<Int>()
                val fq = ArrayDeque<Int>()
                fwdReach += bodyId
                fq.addLast(bodyId)
                while (fq.isNotEmpty()) {
                    val u = fq.removeFirst()
                    for (v in succsById[u].orEmpty()) {
                        if (v == hdr.id || v == exitId || v in emittedBlocks) continue
                        if (allowedRegion != null && v !in allowedRegion) continue
                        if (fwdReach.add(v)) fq.addLast(v)
                    }
                }

                // 2. Natural loop: backward BFS from back-edge predecessors of hdr.id restricted to fwdReach.
                val backSources = predsById[hdr.id].orEmpty().filter { it in fwdReach }
                if (backSources.isEmpty()) return null
                val regionSet = LinkedHashSet<Int>()
                val bq = ArrayDeque<Int>()
                for (bs in backSources) {
                    if (regionSet.add(bs)) bq.addLast(bs)
                }
                while (bq.isNotEmpty()) {
                    val u = bq.removeFirst()
                    if (u == bodyId) continue
                    for (p in predsById[u].orEmpty()) {
                        if (p == hdr.id || p !in fwdReach) continue
                        if (regionSet.add(p)) bq.addLast(p)
                    }
                }
                if (bodyId !in regionSet) return null

                // 3. Verify single-entry invariant on the natural loop (only hdr -> bodyId enters regionSet).
                for (u in regionSet) {
                    for (p in predsById[u].orEmpty()) {
                        if (u == bodyId && p == hdr.id) continue
                        if (p !in regionSet) return null
                    }
                }

                // 4. Include single-block loop-exit adapters (early return, fault, or `if (...) { ... break; }`)
                // whose predecessors all lie inside regionSet so they inline cleanly inside the `while` body.
                for (u in fwdReach) {
                    if (u in regionSet) continue
                    val ub = blockById[u] ?: continue
                    val isSimpleExit = when (val t = ub.terminator) {
                        is IrTerminator.Return, is IrTerminator.Fault -> true
                        is IrTerminator.Goto -> t.targetBlockId == exitId
                        else -> false
                    }
                    if (!isSimpleExit) continue
                    val uPreds = predsById[u].orEmpty()
                    if (uPreds.isNotEmpty() && uPreds.all { it in regionSet }) {
                        regionSet += u
                    }
                }

                return regionSet.mapNotNull { blockById[it] }.sortedBy { blockPosById.getValue(it.id) }
            }

            fun nextUnemittedId(seq: List<IrBlock>, afterIdx: Int, extraConsumed: Set<Int> = emptySet()): Int? {
                for (k in (afterIdx + 1) until seq.size) {
                    val bid = seq[k].id
                    if (bid !in emittedBlocks && bid !in extraConsumed) return bid
                }
                return null
            }

            fun emitBlockSequence(
                seq: List<IrBlock>,
                indent: String,
                loopCtx: LoopEmitCtx?,
                allowedRegion: Set<Int>?,
            ) {
                for ((seqIdx, blk) in seq.withIndex()) {
                    if (blk.id in emittedBlocks) continue

                    // 1. Check structured `while` loop header!
                    val fold = foldByBlockId.getValue(blk.id)
                    val hdrAllFolded = fold.foldedStmtIndices.size == blk.statements.size
                    val term = blk.terminator
                    if (hdrAllFolded && term is IrTerminator.Branch &&
                        term.trueBlockId != term.falseBlockId &&
                        term.trueBlockId != blk.id && term.falseBlockId != blk.id
                    ) {
                        val bodyT = tryCollectWhileBody(blk, term.trueBlockId, term.falseBlockId, allowedRegion)
                        val bodyF = if (bodyT == null) tryCollectWhileBody(blk, term.falseBlockId, term.trueBlockId, allowedRegion) else null
                        val chosenBody = bodyT ?: bodyF
                        if (chosenBody != null) {
                            val exitId = if (bodyT != null) term.falseBlockId else term.trueBlockId
                            val rawCond = stripOuterParens(formatAtom(fn, term.condition, fold.foldedExprByTemp))
                            val whileCond = if (bodyT != null) rawCond else "!($rawCond)"
                            fnEntries += FnEmitEntry.Label(blk.id, sanitizeIdent(blk.label))
                            emittedBlocks += blk.id
                            fnEntries += FnEmitEntry.Mapped("${indent}while ($whileCond) {", term.span)
                            val bodySet = chosenBody.mapTo(HashSet(chosenBody.size * 2)) { it.id }
                            emitBlockSequence(
                                seq = chosenBody,
                                indent = "$indent    ",
                                loopCtx = LoopEmitCtx(continueTarget = blk.id, breakTarget = exitId),
                                allowedRegion = bodySet,
                            )
                            fnEntries += FnEmitEntry.Plain("${indent}}")
                            val fallthrough = nextUnemittedId(seq, seqIdx)
                            emitJump(exitId, fallthrough, loopCtx, isLastInLoop = (fallthrough == null && loopCtx != null), term.span, indent)
                            continue
                        }
                    }

                    // 2. Normal block entry
                    fnEntries += FnEmitEntry.Label(blk.id, sanitizeIdent(blk.label))
                    emittedBlocks += blk.id
                    emitBlockStatements(blk, indent)
                    val foldMap = fold.foldedExprByTemp

                    when (term) {
                        is IrTerminator.Goto -> {
                            val fallthrough = nextUnemittedId(seq, seqIdx)
                            emitJump(term.targetBlockId, fallthrough, loopCtx, isLastInLoop = (fallthrough == null && loopCtx != null), term.span, indent)
                        }
                        is IrTerminator.Return -> {
                            if (fn.returnType === IrType.UNIT || fn.returnType === IrType.VOID) {
                                fnEntries += FnEmitEntry.Mapped("${indent}return;", term.span)
                            } else {
                                val rv = formatAtom(fn, term.value!!, foldMap)
                                fnEntries += FnEmitEntry.Mapped("${indent}return $rv;", term.span)
                            }
                        }
                        is IrTerminator.Fault -> {
                            val fid = fileIdOf(term.span)
                            fnEntries += FnEmitEntry.Mapped(
                                "${indent}kotl_fault(${fid}u, ${term.span.line}u, ${term.kind.wireCode}u);",
                                term.span,
                                listOf(term.kind.name),
                            )
                        }
                        is IrTerminator.Switch -> {
                            val subj = formatAtom(fn, term.subject, foldMap)
                            val grouped = LinkedHashMap<Int, MutableList<Long>>()
                            for ((k, target) in term.cases) {
                                grouped.getOrPut(target) { mutableListOf() }.add(k)
                            }
                            // Detect common merge target across simple single-block case bodies
                            val candidateMerges = HashMap<Int, Int>()
                            for (target in grouped.keys) {
                                val tb = blockById[target]
                                val tbTerm = tb?.terminator
                                if (tb != null && isUniquePredBlockFrom(target, blk.id) && tbTerm is IrTerminator.Goto) {
                                    val m = tbTerm.targetBlockId
                                    candidateMerges[m] = (candidateMerges[m] ?: 0) + 1
                                }
                            }
                            val defBlk = blockById[term.defaultBlockId]
                            val defTerm = defBlk?.terminator
                            if (defBlk != null && isUniquePredBlockFrom(term.defaultBlockId, blk.id) && defTerm is IrTerminator.Goto) {
                                val m = defTerm.targetBlockId
                                candidateMerges[m] = (candidateMerges[m] ?: 0) + 1
                            } else {
                                candidateMerges[term.defaultBlockId] = (candidateMerges[term.defaultBlockId] ?: 0) + 1
                            }
                            val commonMerge = candidateMerges.maxByOrNull { it.value }?.key

                            val defaultMergedWithCase = term.defaultBlockId in grouped
                            fnEntries += FnEmitEntry.Mapped("${indent}switch ($subj) {", term.span)
                            var anyBrokeToMerge = false
                            for ((targetBid, keys) in grouped) {
                                val baseLabels = keys.joinToString(" ") { k ->
                                    "case ${formatSwitchCaseKey(k, term.subject.type)}:"
                                }
                                val caseLabels = if (defaultMergedWithCase && targetBid == term.defaultBlockId) {
                                    "$baseLabels default:"
                                } else {
                                    baseLabels
                                }
                                if (commonMerge != null && targetBid == commonMerge) {
                                    anyBrokeToMerge = true
                                    fnEntries += FnEmitEntry.Plain("$indent    $caseLabels break;")
                                } else if (canInlineSimpleTarget(targetBid, blk.id, commonMerge, loopCtx = null, allowedRegion = allowedRegion, allowMultipleEdgesFromSamePred = true)) {
                                    val tb = blockById.getValue(targetBid)
                                    val tbTerm = tb.terminator
                                    fnEntries += FnEmitEntry.Plain("$indent    $caseLabels {")
                                    emitSimpleInlinedBlock(tb, commonMerge, loopCtx = null, indent = "$indent        ", inSwitchCase = true)
                                    if (tbTerm is IrTerminator.Goto && tbTerm.targetBlockId == commonMerge) {
                                        anyBrokeToMerge = true
                                    }
                                    fnEntries += FnEmitEntry.Plain("$indent    }")
                                } else {
                                    referencedGotoTargets += targetBid
                                    fnEntries += FnEmitEntry.Mapped("$indent    $caseLabels goto bb_$targetBid;", term.span)
                                }
                            }
                            if (!defaultMergedWithCase) {
                                if (commonMerge != null && term.defaultBlockId == commonMerge) {
                                    anyBrokeToMerge = true
                                    fnEntries += FnEmitEntry.Plain("$indent    default: break;")
                                } else if (canInlineSimpleTarget(term.defaultBlockId, blk.id, commonMerge, loopCtx = null, allowedRegion = allowedRegion, allowMultipleEdgesFromSamePred = true)) {
                                    val db = blockById.getValue(term.defaultBlockId)
                                    val dbTerm = db.terminator
                                    fnEntries += FnEmitEntry.Plain("$indent    default: {")
                                    emitSimpleInlinedBlock(db, commonMerge, loopCtx = null, indent = "$indent        ", inSwitchCase = true)
                                    if (dbTerm is IrTerminator.Goto && dbTerm.targetBlockId == commonMerge) {
                                        anyBrokeToMerge = true
                                    }
                                    fnEntries += FnEmitEntry.Plain("$indent    }")
                                } else {
                                    referencedGotoTargets += term.defaultBlockId
                                    fnEntries += FnEmitEntry.Mapped("$indent    default: goto bb_${term.defaultBlockId};", term.span)
                                }
                            }
                            fnEntries += FnEmitEntry.Plain("${indent}}")
                            if (anyBrokeToMerge && commonMerge != null) {
                                val fallthrough = nextUnemittedId(seq, seqIdx)
                                emitJump(commonMerge, fallthrough, loopCtx, isLastInLoop = (fallthrough == null && loopCtx != null), term.span, indent)
                            }
                        }
                        is IrTerminator.Branch -> {
                            val cond = stripOuterParens(formatAtom(fn, term.condition, foldMap))
                            val tId = term.trueBlockId
                            val fId = term.falseBlockId
                            val fallNow = nextUnemittedId(seq, seqIdx)

                            // Pattern A: Loop early break/continue on one arm
                            if (loopCtx != null && tId == loopCtx.breakTarget && fId == fallNow) {
                                fnEntries += FnEmitEntry.Mapped("${indent}if ($cond) { break; }", term.span)
                            } else if (loopCtx != null && fId == loopCtx.breakTarget && tId == fallNow) {
                                fnEntries += FnEmitEntry.Mapped("${indent}if (!($cond)) { break; }", term.span)
                            } else if (loopCtx != null && tId == loopCtx.continueTarget && fId == fallNow) {
                                fnEntries += FnEmitEntry.Mapped("${indent}if ($cond) { continue; }", term.span)
                            } else if (loopCtx != null && fId == loopCtx.continueTarget && tId == fallNow) {
                                fnEntries += FnEmitEntry.Mapped("${indent}if (!($cond)) { continue; }", term.span)
                            } else if (canInlineSimpleTarget(tId, blk.id, fId, loopCtx, allowedRegion)) {
                                // Pattern B: One-sided `if (cond) { T }` merging at F (or returning/faulting/breaking)
                                val tb = blockById.getValue(tId)
                                fnEntries += FnEmitEntry.Mapped("${indent}if ($cond) {", term.span)
                                emitSimpleInlinedBlock(tb, fId, loopCtx, "$indent    ")
                                fnEntries += FnEmitEntry.Plain("${indent}}")
                                val fallAfter = nextUnemittedId(seq, seqIdx)
                                emitJump(fId, fallAfter, loopCtx, isLastInLoop = (fallAfter == null && loopCtx != null), term.span, indent)
                            } else if (canInlineSimpleTarget(fId, blk.id, tId, loopCtx, allowedRegion)) {
                                // Pattern C: One-sided `if (!cond) { F }` merging at T
                                val fb = blockById.getValue(fId)
                                fnEntries += FnEmitEntry.Mapped("${indent}if (!($cond)) {", term.span)
                                emitSimpleInlinedBlock(fb, tId, loopCtx, "$indent    ")
                                fnEntries += FnEmitEntry.Plain("${indent}}")
                                val fallAfter = nextUnemittedId(seq, seqIdx)
                                emitJump(tId, fallAfter, loopCtx, isLastInLoop = (fallAfter == null && loopCtx != null), term.span, indent)
                            } else {
                                // Pattern D: Simple 2-branch diamond `if (cond) { T } else { F }` sharing a merge target (or both exiting)
                                val tb = blockById[tId]
                                val fb = blockById[fId]
                                val tGoto = (tb?.terminator as? IrTerminator.Goto)?.targetBlockId
                                val fGoto = (fb?.terminator as? IrTerminator.Goto)?.targetBlockId
                                val sharedMerge = when {
                                    tGoto != null && fGoto != null && tGoto == fGoto -> tGoto
                                    tGoto != null && (fb?.terminator is IrTerminator.Return || fb?.terminator is IrTerminator.Fault) -> tGoto
                                    fGoto != null && (tb?.terminator is IrTerminator.Return || tb?.terminator is IrTerminator.Fault) -> fGoto
                                    else -> null
                                }
                                if (tId != fId && tb != null && fb != null &&
                                    canInlineSimpleTarget(tId, blk.id, sharedMerge, loopCtx, allowedRegion) &&
                                    canInlineSimpleTarget(fId, blk.id, sharedMerge, loopCtx, allowedRegion)
                                ) {
                                    fnEntries += FnEmitEntry.Mapped("${indent}if ($cond) {", term.span)
                                    emitSimpleInlinedBlock(tb, sharedMerge, loopCtx, "$indent    ")
                                    fnEntries += FnEmitEntry.Plain("${indent}} else {")
                                    emitSimpleInlinedBlock(fb, sharedMerge, loopCtx, "$indent    ")
                                    fnEntries += FnEmitEntry.Plain("${indent}}")
                                    if (sharedMerge != null) {
                                        val fallAfter = nextUnemittedId(seq, seqIdx)
                                        emitJump(sharedMerge, fallAfter, loopCtx, isLastInLoop = (fallAfter == null && loopCtx != null), term.span, indent)
                                    }
                                } else if (tId == fallNow) {
                                    // Pattern E: Fallthrough-elided branch
                                    val falseAction = when {
                                        loopCtx != null && fId == loopCtx.breakTarget -> "break;"
                                        loopCtx != null && fId == loopCtx.continueTarget -> "continue;"
                                        else -> { referencedGotoTargets += fId; "goto bb_$fId;" }
                                    }
                                    fnEntries += FnEmitEntry.Mapped("${indent}if (!($cond)) { $falseAction }", term.span)
                                } else if (fId == fallNow) {
                                    val trueAction = when {
                                        loopCtx != null && tId == loopCtx.breakTarget -> "break;"
                                        loopCtx != null && tId == loopCtx.continueTarget -> "continue;"
                                        else -> { referencedGotoTargets += tId; "goto bb_$tId;" }
                                    }
                                    fnEntries += FnEmitEntry.Mapped("${indent}if ($cond) { $trueAction }", term.span)
                                } else {
                                    val trueAction = when {
                                        loopCtx != null && tId == loopCtx.breakTarget -> "break;"
                                        loopCtx != null && tId == loopCtx.continueTarget -> "continue;"
                                        else -> { referencedGotoTargets += tId; "goto bb_$tId;" }
                                    }
                                    val falseAction = when {
                                        loopCtx != null && fId == loopCtx.breakTarget -> "break;"
                                        loopCtx != null && fId == loopCtx.continueTarget -> "continue;"
                                        else -> { referencedGotoTargets += fId; "goto bb_$fId;" }
                                    }
                                    fnEntries += FnEmitEntry.Mapped(
                                        "${indent}if ($cond) { $trueAction } else { $falseAction }",
                                        term.span,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            emitBlockSequence(fn.blocks, indent = "    ", loopCtx = null, allowedRegion = null)

            // Flush entries emitting ONLY actually referenced bb_N labels and exact fault/source map lines!
            for (entry in fnEntries) {
                when (entry) {
                    is FnEmitEntry.Label -> if (entry.blockId in referencedGotoTargets) {
                        emitLine("bb_${entry.blockId}: ; /* ${entry.safeLabel} */")
                    }
                    is FnEmitEntry.Plain -> emitLine(entry.line)
                    is FnEmitEntry.Mapped -> {
                        for (fk in entry.faultKinds) {
                            recordFaultSite(entry.span, fk)
                        }
                        emitMappedLine(entry.line, entry.span)
                    }
                }
            }

            emitLine("}")
        }

        private fun formatSwitchCaseKey(k: Long, subjectType: IrType): String = when (subjectType) {
            IrType.I32 -> formatConstAtom(IrAtom.ConstI32(k.toInt()))
            IrType.I64 -> formatConstAtom(IrAtom.ConstI64(k))
            IrType.U32 -> formatConstAtom(IrAtom.ConstU32(k.toUInt()))
            IrType.U64 -> formatConstAtom(IrAtom.ConstU64(k.toULong()))
            else -> error("Unsupported switch subject type $subjectType")
        }

        private fun emitStmt(
            fn: IrFunction,
            blkId: Int,
            stmtIdx: Int,
            stmt: IrStmt,
            usage: FunctionUsage,
            foldMap: Map<Int, String>,
            indent: String,
            out: MutableList<FnEmitEntry>,
        ) {
            val localNames = cLocalNamesByFnId.getValue(fn.id)
            when (stmt) {
                is IrStmt.EvalTemp -> {
                    val faults = mutableListOf<String>()
                    val rhs = formatExpr(fn, stmt.expr, foldMap, faults)
                    if (stmt.type === IrType.UNIT || stmt.type === IrType.VOID) {
                        out += FnEmitEntry.Mapped("${indent}$rhs;", stmt.span, faults)
                    } else {
                        val silence = if (stmt.tempId !in usage.readTemps) " (void)t_${stmt.tempId};" else ""
                        out += FnEmitEntry.Mapped("${indent}t_${stmt.tempId} = $rhs;$silence", stmt.span, faults)
                    }
                }
                is IrStmt.AssignTemp -> {
                    if (stmt.type !== IrType.UNIT && stmt.type !== IrType.VOID) {
                        val rhs = formatAtom(fn, stmt.value, foldMap)
                        val silence = if (stmt.tempId !in usage.readTemps) " (void)t_${stmt.tempId};" else ""
                        out += FnEmitEntry.Mapped("${indent}t_${stmt.tempId} = $rhs;$silence", stmt.span)
                    }
                }
                is IrStmt.StoreLocal -> {
                    val varName = localNames[stmt.localId]
                    val rhs = formatAtom(fn, stmt.value, foldMap)
                    val silence = if (stmt.localId !in usage.readLocals) " (void)$varName;" else ""
                    out += FnEmitEntry.Mapped("${indent}$varName = $rhs;$silence", stmt.span)
                }
                is IrStmt.StoreGlobal -> {
                    val gSym = cSymByGlobalId.getValue(stmt.globalId)
                    val rhs = formatAtom(fn, stmt.value, foldMap)
                    out += FnEmitEntry.Mapped("${indent}$gSym = $rhs;", stmt.span)
                }
                is IrStmt.AllocIntArray -> {
                    val silence = if (stmt.destTempId !in usage.readTemps) " (void)t_${stmt.destTempId};" else ""
                    val csr = fn.callerSlotReturn
                    val isDelegated = csr is IrCallerSlotReturn.IntArraySlot && csr.slotId == stmt.slotId
                    val ptrExpr = if (isDelegated) "kotl_out_slot" else "arr_${stmt.slotId}"
                    if (stmt.length > 0) {
                        if (!stmt.skipZeroInit) {
                            out += FnEmitEntry.Mapped("${indent}kotl_zero_i32($ptrExpr, INT32_C(${stmt.length}));", stmt.span)
                        }
                        out += FnEmitEntry.Mapped("${indent}t_${stmt.destTempId} = (kotl_i32_slice_t){ $ptrExpr, INT32_C(${stmt.length}) };$silence", stmt.span)
                    } else {
                        out += FnEmitEntry.Mapped("${indent}t_${stmt.destTempId} = (kotl_i32_slice_t){ NULL, INT32_C(0) };$silence", stmt.span)
                    }
                }
                is IrStmt.ArraySet -> {
                    val arr = formatAtom(fn, stmt.array, foldMap)
                    val idx = formatAtom(fn, stmt.index, foldMap)
                    val value = formatAtom(fn, stmt.value, foldMap)
                    if (stmt.boundsChecked) {
                        val fid = fileIdOf(stmt.span)
                        out += FnEmitEntry.Mapped(
                            "${indent}kotl_i32_array_set($arr, $idx, $value, ${fid}u, ${stmt.span.line}u);",
                            stmt.span,
                            listOf(IrFaultKind.INDEX_OUT_OF_BOUNDS.name),
                        )
                    } else {
                        out += FnEmitEntry.Mapped("${indent}($arr).data[$idx] = $value;", stmt.span)
                    }
                }
                is IrStmt.AllocStruct -> {
                    val stC = cStructById.getValue(stmt.structId)
                    val initVals = if (stmt.fieldValues.isEmpty()) "0" else stmt.fieldValues.joinToString(", ") { formatAtom(fn, it, foldMap) }
                    val silence = if (stmt.destTempId !in usage.readTemps) " (void)t_${stmt.destTempId};" else ""
                    val csr = fn.callerSlotReturn
                    val isDelegated = csr is IrCallerSlotReturn.StructSlot && csr.slotId == stmt.slotId
                    if (isDelegated) {
                        out += FnEmitEntry.Mapped("${indent}*kotl_out_slot = ($stC){ $initVals };", stmt.span)
                        out += FnEmitEntry.Mapped("${indent}t_${stmt.destTempId} = kotl_out_slot;$silence", stmt.span)
                    } else {
                        out += FnEmitEntry.Mapped("${indent}obj_${stmt.slotId} = ($stC){ $initVals };", stmt.span)
                        out += FnEmitEntry.Mapped("${indent}t_${stmt.destTempId} = &obj_${stmt.slotId};$silence", stmt.span)
                    }
                }
                is IrStmt.FieldSet -> {
                    val fieldName = cFieldNamesByStructId.getValue(stmt.structId)[stmt.fieldIndex]
                    val target = formatAtom(fn, stmt.target, foldMap)
                    val rhs = formatAtom(fn, stmt.value, foldMap)
                    out += FnEmitEntry.Mapped("${indent}(${target})->$fieldName = $rhs;", stmt.span)
                }
                is IrStmt.StoreCell -> {
                    val cell = formatAtom(fn, stmt.cell, foldMap)
                    val rhs = formatAtom(fn, stmt.value, foldMap)
                    out += FnEmitEntry.Mapped("${indent}*($cell) = $rhs;", stmt.span)
                }
                is IrStmt.FormatString -> {
                    val buf = "sbuf_${stmt.slotId}"
                    val cap = "INT32_C(${stmt.capacityBytes})"
                    val silence = if (stmt.destTempId !in usage.readTemps) " (void)t_${stmt.destTempId};" else ""
                    out += FnEmitEntry.Mapped("${indent}{ int32_t kotl_fp = INT32_C(0);", stmt.span)
                    for (part in stmt.parts) {
                        if (part is IrAtom.ConstNull) {
                            out += FnEmitEntry.Mapped("$indent  kotl_fp = kotl_fmt_null($buf, kotl_fp, $cap);", stmt.span)
                        } else {
                            val pv = formatAtom(fn, part, foldMap)
                            emitFormatPart(buf, cap, part.type, pv, stmt.span, "$indent  ", out)
                        }
                    }
                    out += FnEmitEntry.Mapped("${indent}  t_${stmt.destTempId} = (kotl_str_view_t){ $buf, kotl_fp };$silence }", stmt.span)
                }
                is IrStmt.RegisterCallback -> {
                    val sId = sanitizeIdent(stmt.slotId)
                    stmt.capturedAtoms.forEachIndexed { idx, ca ->
                        out += FnEmitEntry.Mapped("${indent}kotl_cb_${sId}_cap.h${stmt.handlerTag}.c$idx = ${formatAtom(fn, ca, foldMap)};", stmt.span)
                    }
                    out += FnEmitEntry.Mapped("${indent}kotl_cb_${sId}_tag = INT32_C(${stmt.handlerTag});", stmt.span)
                }
                is IrStmt.DispatchCallback -> {
                    val sId = sanitizeIdent(stmt.slotId)
                    val slot = callbackSlotById[stmt.slotId]
                    out += FnEmitEntry.Mapped("${indent}switch (kotl_cb_${sId}_tag) {", stmt.span)
                    if (slot != null) {
                        for (h in slot.handlers) {
                            val hSym = cSymByFnId.getValue(h.handlerFunctionId)
                            val capArgs = h.capturedParamTypes.indices.joinToString(", ") { idx -> "kotl_cb_${sId}_cap.h${h.tag}.c$idx" }
                            out += FnEmitEntry.Mapped("$indent    case INT32_C(${h.tag}): $hSym($capArgs); break;", stmt.span)
                        }
                    }
                    out += FnEmitEntry.Mapped("$indent    default: break;", stmt.span)
                    out += FnEmitEntry.Mapped("${indent}}", stmt.span)
                }
                is IrStmt.ClearCallback -> {
                    val sId = sanitizeIdent(stmt.slotId)
                    out += FnEmitEntry.Mapped("${indent}kotl_cb_${sId}_tag = INT32_C(0);", stmt.span)
                }
                is IrStmt.EnterReclaimScope,
                is IrStmt.ExitReclaimScope,
                is IrStmt.BeginBorrow,
                is IrStmt.EndBorrow,
                is IrStmt.SurrenderValue,
                -> Unit
                is IrStmt.Call -> {
                    val calleeSym = cSymByFnId.getValue(stmt.targetFunctionId)
                    val argList = stmt.args.map { formatAtom(fn, it, foldMap) }.toMutableList()
                    val csPair = usage.callSlotIdByStmtKey[blkId to stmtIdx]
                    if (csPair != null) {
                        val (csId, csr) = csPair
                        argList += when (csr) {
                            is IrCallerSlotReturn.IntArraySlot -> if (csr.length > 0) "callslot_$csId" else "NULL"
                            is IrCallerSlotReturn.StructSlot -> "&callslot_$csId"
                        }
                    }
                    val args = argList.joinToString(", ")
                    val tid = stmt.destTempId
                    if (tid != null && tid in usage.readTemps) {
                        out += FnEmitEntry.Mapped("${indent}t_$tid = $calleeSym($args);", stmt.span)
                    } else if (stmt.returnType !== IrType.UNIT && stmt.returnType !== IrType.VOID) {
                        out += FnEmitEntry.Mapped("${indent}(void)$calleeSym($args);", stmt.span)
                    } else {
                        out += FnEmitEntry.Mapped("${indent}$calleeSym($args);", stmt.span)
                    }
                }
                is IrStmt.IntrinsicCall -> {
                    val intr = intrinsicById.getValue(stmt.intrinsicId)
                    val args = stmt.args.joinToString(", ") { formatAtom(fn, it, foldMap) }
                    val tid = stmt.destTempId
                    if (tid != null && tid in usage.readTemps) {
                        out += FnEmitEntry.Mapped("${indent}t_$tid = ${intr.cSymbol}($args);", stmt.span)
                    } else if (stmt.returnType !== IrType.UNIT && stmt.returnType !== IrType.VOID) {
                        out += FnEmitEntry.Mapped("${indent}(void)${intr.cSymbol}($args);", stmt.span)
                    } else {
                        out += FnEmitEntry.Mapped("${indent}${intr.cSymbol}($args);", stmt.span)
                    }
                }
            }
        }

        private fun emitFormatPart(
            buf: String,
            cap: String,
            type: IrType,
            expr: String,
            span: SourceSpan,
            indent: String,
            out: MutableList<FnEmitEntry>,
        ) {
            when (type) {
                IrType.I32 -> out += FnEmitEntry.Mapped("${indent}kotl_fp = kotl_fmt_i32($buf, kotl_fp, $cap, $expr);", span)
                IrType.I64 -> out += FnEmitEntry.Mapped("${indent}kotl_fp = kotl_fmt_i64($buf, kotl_fp, $cap, $expr);", span)
                IrType.U32 -> out += FnEmitEntry.Mapped("${indent}kotl_fp = kotl_fmt_u32($buf, kotl_fp, $cap, $expr);", span)
                IrType.U64 -> out += FnEmitEntry.Mapped("${indent}kotl_fp = kotl_fmt_u64($buf, kotl_fp, $cap, $expr);", span)
                IrType.BOOL -> out += FnEmitEntry.Mapped("${indent}kotl_fp = kotl_fmt_bool($buf, kotl_fp, $cap, $expr);", span)
                is IrType.StrView -> out += FnEmitEntry.Mapped("${indent}kotl_fp = kotl_fmt_str($buf, kotl_fp, $cap, $expr);", span)
                is IrType.Nullable -> {
                    if (isNullPointerNiche(type)) {
                        out += FnEmitEntry.Mapped("${indent}if (($expr) == NULL) { kotl_fp = kotl_fmt_null($buf, kotl_fp, $cap); } else {", span)
                        emitFormatPart(buf, cap, type.inner, "($expr)", span, "$indent  ", out)
                        out += FnEmitEntry.Mapped("${indent}}", span)
                    } else {
                        out += FnEmitEntry.Mapped("${indent}if (!($expr).has_value) { kotl_fp = kotl_fmt_null($buf, kotl_fp, $cap); } else {", span)
                        emitFormatPart(buf, cap, type.inner, "($expr).value", span, "$indent  ", out)
                        out += FnEmitEntry.Mapped("${indent}}", span)
                    }
                }
                else -> error("Unsupported FormatString part type $type")
            }
        }

        private fun formatExpr(
            fn: IrFunction,
            expr: IrExpr,
            foldMap: Map<Int, String>,
            faultKindsOut: MutableList<String>,
        ): String = when (expr) {
            is IrExpr.Atom -> formatAtom(fn, expr.atom, foldMap)
            is IrExpr.Unary -> {
                val opd = formatAtom(fn, expr.operand, foldMap)
                when (expr.op) {
                    IrUnaryOp.NEG -> when (expr.type) {
                        IrType.I32 -> "kotl_neg_i32($opd)"
                        IrType.I64 -> "kotl_neg_i64($opd)"
                        else -> error("Unexpected NEG type ${expr.type}")
                    }
                    IrUnaryOp.NOT -> "(!($opd))"
                    IrUnaryOp.BIT_INV -> when (expr.type) {
                        IrType.I32 -> "(int32_t)(~((uint32_t)($opd)))"
                        IrType.I64 -> "(int64_t)(~((uint64_t)($opd)))"
                        IrType.U32 -> "(~($opd))"
                        IrType.U64 -> "(~($opd))"
                        else -> error("Unexpected BIT_INV type ${expr.type}")
                    }
                }
            }
            is IrExpr.Binary -> formatBinaryExpr(fn, expr, foldMap, faultKindsOut)
            is IrExpr.Cast -> formatCastExpr(fn, expr, foldMap)
            is IrExpr.ArrayLen -> "((${formatAtom(fn, expr.array, foldMap)}).len)"
            is IrExpr.ArrayGet -> {
                val arr = formatAtom(fn, expr.array, foldMap)
                val idx = formatAtom(fn, expr.index, foldMap)
                if (expr.boundsChecked) {
                    val fid = fileIdOf(expr.span)
                    faultKindsOut += IrFaultKind.INDEX_OUT_OF_BOUNDS.name
                    "kotl_i32_array_get($arr, $idx, ${fid}u, ${expr.span.line}u)"
                } else {
                    "(($arr).data[$idx])"
                }
            }
            is IrExpr.WrapNullable -> {
                val nt = IrType.Nullable(expr.innerType)
                if (isNullPointerNiche(nt)) {
                    "(${formatAtom(fn, expr.value, foldMap)})"
                } else {
                    val optC = nullableCType(nt)
                    if (expr.innerType === IrType.UNIT || expr.innerType === IrType.VOID) {
                        "(($optC){ true })"
                    } else {
                        "(($optC){ true, ${formatAtom(fn, expr.value, foldMap)} })"
                    }
                }
            }
            is IrExpr.IsNull -> {
                val nt = expr.operand.type as IrType.Nullable
                val opd = formatAtom(fn, expr.operand, foldMap)
                if (isNullPointerNiche(nt)) "(($opd) == NULL)" else "(!($opd).has_value)"
            }
            is IrExpr.UnwrapNullable -> {
                val opd = formatAtom(fn, expr.operand, foldMap)
                val nt = expr.operand.type as IrType.Nullable
                if (expr.checked) {
                    val fid = fileIdOf(expr.span)
                    faultKindsOut += IrFaultKind.NULL_POINTER.name
                    "kotl_unwrap_${nullableTag(nt.inner)}($opd, ${fid}u, ${expr.span.line}u)"
                } else if (isNullPointerNiche(nt)) {
                    "($opd)"
                } else if (nt.inner === IrType.UNIT || nt.inner === IrType.VOID) {
                    "((void)($opd))"
                } else {
                    "(($opd).value)"
                }
            }
            is IrExpr.FieldGet -> {
                val t = formatAtom(fn, expr.target, foldMap)
                if (isUnboxedScalarStruct(expr.structId)) {
                    "($t)"
                } else {
                    val fieldName = cFieldNamesByStructId.getValue(expr.structId)[expr.fieldIndex]
                    val op = if (expr.target.type is IrType.StructRef) "->" else "."
                    "((${t})${op}${fieldName})"
                }
            }
            is IrExpr.ConstructStructVal -> {
                val stC = cStructById.getValue(expr.structId)
                if (isUnboxedScalarStruct(expr.structId)) {
                    "(($stC)(${formatAtom(fn, expr.fieldValues[0], foldMap)}))"
                } else {
                    val vals = if (expr.fieldValues.isEmpty()) "0" else expr.fieldValues.joinToString(", ") { formatAtom(fn, it, foldMap) }
                    "(($stC){ $vals })"
                }
            }
            is IrExpr.AddrOfLocal -> "(&${cLocalNamesByFnId.getValue(fn.id)[expr.localId]})"
            is IrExpr.LoadCell -> "(*(${formatAtom(fn, expr.cell, foldMap)}))"
            is IrExpr.StrUtf16Len -> "kotl_str_utf16_len(${formatAtom(fn, expr.str, foldMap)})"
            is IrExpr.StrByteLen -> "((${formatAtom(fn, expr.str, foldMap)}).byte_len)"
            is IrExpr.StrEq -> {
                val eq = "kotl_str_eq(${formatAtom(fn, expr.left, foldMap)}, ${formatAtom(fn, expr.right, foldMap)})"
                if (expr.negate) "(!$eq)" else eq
            }
            is IrExpr.SliceView -> "((kotl_i32_slice_t){ (${formatAtom(fn, expr.array, foldMap)}).data, ${formatAtom(fn, expr.length, foldMap)} })"
        }

        private fun formatBinaryExpr(
            fn: IrFunction,
            expr: IrExpr.Binary,
            foldMap: Map<Int, String>,
            faultKindsOut: MutableList<String>,
        ): String {
            val l = formatAtom(fn, expr.left, foldMap)
            val r = formatAtom(fn, expr.right, foldMap)
            val lt = expr.left.type
            val fid = fileIdOf(expr.span)
            val ln = expr.span.line

            return when (expr.op) {
                IrBinaryOp.ADD -> when (lt) {
                    IrType.I32 -> "kotl_add_i32($l, $r)"
                    IrType.I64 -> "kotl_add_i64($l, $r)"
                    IrType.U32 -> "((uint32_t)($l + $r))"
                    IrType.U64 -> "((uint64_t)($l + $r))"
                    else -> error("Unexpected ADD type $lt")
                }
                IrBinaryOp.SUB -> when (lt) {
                    IrType.I32 -> "kotl_sub_i32($l, $r)"
                    IrType.I64 -> "kotl_sub_i64($l, $r)"
                    IrType.U32 -> "((uint32_t)($l - $r))"
                    IrType.U64 -> "((uint64_t)($l - $r))"
                    else -> error("Unexpected SUB type $lt")
                }
                IrBinaryOp.MUL -> when (lt) {
                    IrType.I32 -> "kotl_mul_i32($l, $r)"
                    IrType.I64 -> "kotl_mul_i64($l, $r)"
                    IrType.U32 -> "((uint32_t)($l * $r))"
                    IrType.U64 -> "((uint64_t)($l * $r))"
                    else -> error("Unexpected MUL type $lt")
                }
                IrBinaryOp.DIV -> when (classifyConstantDivisor(lt, expr.right)) {
                    ConstDivKind.DIRECT_CONST -> "(($l) / ($r))"
                    ConstDivKind.NEG_ONE -> when (lt) {
                        IrType.I32 -> "kotl_neg_i32($l)"
                        IrType.I64 -> "kotl_neg_i64($l)"
                        else -> error("Unexpected signed NEG_ONE DIV type $lt")
                    }
                    ConstDivKind.RUNTIME_HELPER -> {
                        faultKindsOut += IrFaultKind.DIV_BY_ZERO.name
                        when (lt) {
                            IrType.I32 -> "kotl_div_i32($l, $r, ${fid}u, ${ln}u)"
                            IrType.I64 -> "kotl_div_i64($l, $r, ${fid}u, ${ln}u)"
                            IrType.U32 -> "kotl_div_u32($l, $r, ${fid}u, ${ln}u)"
                            IrType.U64 -> "kotl_div_u64($l, $r, ${fid}u, ${ln}u)"
                            else -> error("Unexpected DIV type $lt")
                        }
                    }
                }
                IrBinaryOp.REM -> when (classifyConstantDivisor(lt, expr.right)) {
                    ConstDivKind.DIRECT_CONST -> "(($l) % ($r))"
                    ConstDivKind.NEG_ONE -> when (lt) {
                        IrType.I32 -> "((void)($l), INT32_C(0))"
                        IrType.I64 -> "((void)($l), INT64_C(0))"
                        else -> error("Unexpected signed NEG_ONE REM type $lt")
                    }
                    ConstDivKind.RUNTIME_HELPER -> {
                        faultKindsOut += IrFaultKind.DIV_BY_ZERO.name
                        when (lt) {
                            IrType.I32 -> "kotl_rem_i32($l, $r, ${fid}u, ${ln}u)"
                            IrType.I64 -> "kotl_rem_i64($l, $r, ${fid}u, ${ln}u)"
                            IrType.U32 -> "kotl_rem_u32($l, $r, ${fid}u, ${ln}u)"
                            IrType.U64 -> "kotl_rem_u64($l, $r, ${fid}u, ${ln}u)"
                            else -> error("Unexpected REM type $lt")
                        }
                    }
                }
                IrBinaryOp.EQ -> formatEqualityExpr(lt, l, r)
                IrBinaryOp.NE -> "(!${formatEqualityExpr(lt, l, r)})"
                IrBinaryOp.LT -> "($l < $r)"
                IrBinaryOp.LE -> "($l <= $r)"
                IrBinaryOp.GT -> "($l > $r)"
                IrBinaryOp.GE -> "($l >= $r)"
                IrBinaryOp.SHL -> when (lt) {
                    IrType.I32 -> "kotl_shl_i32($l, $r)"
                    IrType.I64 -> "kotl_shl_i64($l, $r)"
                    IrType.U32 -> "kotl_shl_u32($l, $r)"
                    IrType.U64 -> "kotl_shl_u64($l, $r)"
                    else -> error("Unexpected SHL type $lt")
                }
                IrBinaryOp.SHR -> when (lt) {
                    IrType.I32 -> "kotl_shr_i32($l, $r)"
                    IrType.I64 -> "kotl_shr_i64($l, $r)"
                    IrType.U32 -> "kotl_shr_u32($l, $r)"
                    IrType.U64 -> "kotl_shr_u64($l, $r)"
                    else -> error("Unexpected SHR type $lt")
                }
                IrBinaryOp.USHR -> when (lt) {
                    IrType.I32 -> "kotl_ushr_i32($l, $r)"
                    IrType.I64 -> "kotl_ushr_i64($l, $r)"
                    else -> error("Unexpected USHR type $lt")
                }
                IrBinaryOp.BIT_AND -> when (lt) {
                    IrType.I32 -> "(int32_t)(((uint32_t)($l)) & ((uint32_t)($r)))"
                    IrType.I64 -> "(int64_t)(((uint64_t)($l)) & ((uint64_t)($r)))"
                    IrType.U32 -> "(($l) & ($r))"
                    IrType.U64 -> "(($l) & ($r))"
                    IrType.BOOL -> "(($l) && ($r))"
                    else -> error("Unexpected BIT_AND type $lt")
                }
                IrBinaryOp.BIT_OR -> when (lt) {
                    IrType.I32 -> "(int32_t)(((uint32_t)($l)) | ((uint32_t)($r)))"
                    IrType.I64 -> "(int64_t)(((uint64_t)($l)) | ((uint64_t)($r)))"
                    IrType.U32 -> "(($l) | ($r))"
                    IrType.U64 -> "(($l) | ($r))"
                    IrType.BOOL -> "(($l) || ($r))"
                    else -> error("Unexpected BIT_OR type $lt")
                }
                IrBinaryOp.BIT_XOR -> when (lt) {
                    IrType.I32 -> "(int32_t)(((uint32_t)($l)) ^ ((uint32_t)($r)))"
                    IrType.I64 -> "(int64_t)(((uint64_t)($l)) ^ ((uint64_t)($r)))"
                    IrType.U32 -> "(($l) ^ ($r))"
                    IrType.U64 -> "(($l) ^ ($r))"
                    IrType.BOOL -> "(($l) != ($r))"
                    else -> error("Unexpected BIT_XOR type $lt")
                }
            }
        }

        private fun formatCastExpr(fn: IrFunction, expr: IrExpr.Cast, foldMap: Map<Int, String>): String {
            val v = formatAtom(fn, expr.operand, foldMap)
            val from = expr.operand.type
            val to = expr.targetType
            if (from == to) return v
            // Exact Kotlin numeric conversion semantics with zero UB:
            // Signed widening sign-extends; unsigned widening zero-extends; narrowing truncates bits via unsigned!
            return when (from to to) {
                IrType.I32 to IrType.I64 -> "((int64_t)($v))"
                IrType.I32 to IrType.U32 -> "((uint32_t)($v))"
                IrType.I32 to IrType.U64 -> "((uint64_t)((int64_t)($v)))"
                IrType.I64 to IrType.I32 -> "((int32_t)((uint32_t)((uint64_t)($v))))"
                IrType.I64 to IrType.U32 -> "((uint32_t)((uint64_t)($v)))"
                IrType.I64 to IrType.U64 -> "((uint64_t)($v))"
                IrType.U32 to IrType.I32 -> "((int32_t)($v))"
                IrType.U32 to IrType.I64 -> "((int64_t)((uint64_t)($v)))"
                IrType.U32 to IrType.U64 -> "((uint64_t)($v))"
                IrType.U64 to IrType.I32 -> "((int32_t)((uint32_t)($v)))"
                IrType.U64 to IrType.I64 -> "((int64_t)($v))"
                IrType.U64 to IrType.U32 -> "((uint32_t)($v))"
                else -> error("Unexpected cast $from -> $to")
            }
        }

        private fun formatAtom(fn: IrFunction, atom: IrAtom, foldMap: Map<Int, String> = emptyMap()): String = when (atom) {
            is IrAtom.ConstI32,
            is IrAtom.ConstI64,
            is IrAtom.ConstU32,
            is IrAtom.ConstU64,
            is IrAtom.ConstBool,
            is IrAtom.ConstUnit,
            is IrAtom.ConstNull,
            is IrAtom.ConstStr,
            -> formatConstAtom(atom)
            is IrAtom.TempRef -> foldMap[atom.tempId] ?: "t_${atom.tempId}"
            is IrAtom.ParamRef -> cParamNamesByFnId.getValue(fn.id)[atom.paramIndex]
            is IrAtom.LocalRef -> cLocalNamesByFnId.getValue(fn.id)[atom.localId]
            is IrAtom.GlobalRef -> cSymByGlobalId.getValue(atom.globalId)
        }

        private fun formatStaticConstInit(atom: IrAtom): String = when (atom) {
            is IrAtom.ConstStr -> "{ kotl_str_lit_${atom.literalId}, INT32_C(${atom.byteLen}) }"
            is IrAtom.ConstNull -> when {
                atom.innerType is IrType.StructRef -> "NULL"
                atom.innerType === IrType.UNIT || atom.innerType === IrType.VOID -> "{ false }"
                else -> "{ false, ${defaultZeroLiteral(atom.innerType)} }"
            }
            else -> formatConstAtom(atom)
        }

        // M6: ISO C11 §7.20.4 strictly requires unsigned/non-negative integer literals inside INT*_C().
        private fun formatConstAtom(atom: IrAtom): String = when (atom) {
            is IrAtom.ConstI32 -> when {
                atom.value == Int.MIN_VALUE -> "INT32_MIN"
                atom.value < 0 -> "(-INT32_C(${-atom.value}))"
                else -> "INT32_C(${atom.value})"
            }
            is IrAtom.ConstI64 -> when {
                atom.value == Long.MIN_VALUE -> "INT64_MIN"
                atom.value < 0L -> "(-INT64_C(${-atom.value}))"
                else -> "INT64_C(${atom.value})"
            }
            is IrAtom.ConstU32 -> "UINT32_C(${atom.value})"
            is IrAtom.ConstU64 -> "UINT64_C(${atom.value})"
            is IrAtom.ConstBool -> if (atom.value) "true" else "false"
            is IrAtom.ConstUnit -> "0"
            is IrAtom.ConstNull -> {
                val nt = IrType.Nullable(atom.innerType)
                val optC = nullableCType(nt)
                when {
                    isNullPointerNiche(nt) -> "(($optC)NULL)"
                    atom.innerType === IrType.UNIT || atom.innerType === IrType.VOID -> "(($optC){ false })"
                    else -> "(($optC){ false, ${defaultZeroLiteral(atom.innerType)} })"
                }
            }
            is IrAtom.ConstStr -> "((kotl_str_view_t){ kotl_str_lit_${atom.literalId}, INT32_C(${atom.byteLen}) })"
            else -> error("Not a constant atom: $atom")
        }

        private fun nullableTag(inner: IrType): String = when (inner) {
            IrType.I32 -> "i32"
            IrType.I64 -> "i64"
            IrType.U32 -> "u32"
            IrType.U64 -> "u64"
            IrType.BOOL -> "bool"
            IrType.UNIT, IrType.VOID -> "unit"
            is IrType.IntArray -> "i32slice"
            is IrType.StrView -> "strview"
            is IrType.StructVal -> "sval_${structIndexById.getValue(inner.structId)}"
            is IrType.StructRef -> "sref_${structIndexById.getValue(inner.structId)}"
            is IrType.Nullable -> "opt_${nullableTag(inner.inner)}"
            is IrType.MutCell -> "cell_${nullableTag(inner.inner)}"
        }

        private fun nullableCType(n: IrType.Nullable): String = "kotl_opt_${nullableTag(n.inner)}_t"

        private fun cType(type: IrType): String = when (type) {
            IrType.I32 -> "int32_t"
            IrType.I64 -> "int64_t"
            IrType.U32 -> "uint32_t"
            IrType.U64 -> "uint64_t"
            IrType.BOOL -> "bool"
            IrType.UNIT, IrType.VOID -> "void"
            is IrType.IntArray -> "kotl_i32_slice_t"
            is IrType.StrView -> "kotl_str_view_t"
            is IrType.StructVal -> cStructById.getValue(type.structId)
            is IrType.StructRef -> "${cStructById.getValue(type.structId)} *"
            is IrType.Nullable -> nullableCType(type)
            is IrType.MutCell -> "${cType(type.inner)} *"
        }

        private fun defaultZeroLiteral(type: IrType): String = when (type) {
            IrType.I32 -> "INT32_C(0)"
            IrType.I64 -> "INT64_C(0)"
            IrType.U32 -> "UINT32_C(0)"
            IrType.U64 -> "UINT64_C(0)"
            IrType.BOOL -> "false"
            is IrType.IntArray -> "{ NULL, INT32_C(0) }"
            is IrType.StrView -> "{ NULL, INT32_C(0) }"
            is IrType.StructVal -> {
                val def = structById[type.structId]
                when {
                    def == null || def.fields.isEmpty() -> "{ 0 }"
                    isUnboxedScalarStruct(type.structId) -> defaultZeroLiteral(def.fields[0].type)
                    else -> "{ ${def.fields.joinToString(", ") { defaultZeroLiteral(it.type) }} }"
                }
            }
            is IrType.StructRef -> "NULL"
            is IrType.Nullable -> when {
                isNullPointerNiche(type) -> "NULL"
                type.inner === IrType.UNIT || type.inner === IrType.VOID -> "{ false }"
                else -> "{ false, ${defaultZeroLiteral(type.inner)} }"
            }
            is IrType.MutCell -> "NULL"
            IrType.UNIT, IrType.VOID -> "0"
        }

        private fun recordFaultSite(span: SourceSpan, kind: String) {
            faultSites += FaultSiteRecord(
                cLine = currentCLine,
                fileId = fileIdOf(span),
                file = span.file,
                line = span.line,
                kind = kind,
            )
        }

        private fun buildSourceMapYaml(): String {
            val filesSeq = YamlVal.Seq(
                fileIdByPath.entries.map { (path, id) ->
                    YamlVal.Map.of(
                        "id" to YamlVal.Num(id.toLong()),
                        "path" to YamlVal.Str(path),
                    )
                }
            )
            val faultSeq = YamlVal.Seq(
                faultSites.map { f ->
                    YamlVal.Map.of(
                        "c_line" to YamlVal.Num(f.cLine.toLong()),
                        "file_id" to YamlVal.Num(f.fileId.toLong()),
                        "file" to YamlVal.Str(f.file),
                        "line" to YamlVal.Num(f.line.toLong()),
                        "kind" to YamlVal.Str(f.kind),
                    )
                }
            )
            val mappingSeq = YamlVal.Seq(
                sourceMapEntries.map { e ->
                    YamlVal.Map.of(
                        "c_line" to YamlVal.Num(e.cLine.toLong()),
                        "file_id" to YamlVal.Num(e.fileId.toLong()),
                        "file" to YamlVal.Str(e.file),
                        "line" to YamlVal.Num(e.line.toLong()),
                        "col" to YamlVal.Num(e.col.toLong()),
                    )
                }
            )
            val root = YamlVal.Map.of(
                "format" to YamlVal.Num(1),
                "kind" to YamlVal.Str("kotl-c11-source-map"),
                "c_file" to YamlVal.Str(cFileName),
                "files" to filesSeq,
                "fault_sites" to faultSeq,
                "line_mappings" to mappingSeq,
            )
            return Yaml12Writer.emit(root)
        }

        private fun buildSymbolManifestYaml(entryFn: IrFunction, entryCSymbol: String): String {
            val reasonById = retainedSymbols.associate { it.id to it.reason }
            val retainedFnSeq = YamlVal.Seq(
                module.functions.map { fn ->
                    YamlVal.Map.of(
                        "c_symbol" to YamlVal.Str(cSymByFnId.getValue(fn.id)),
                        "kotlin_id" to YamlVal.Str(fn.id),
                        "kotlin_name" to YamlVal.Str(fn.kotlinName),
                        "module" to YamlVal.Str(fn.moduleId),
                        "reason" to YamlVal.Str(reasonById[fn.id] ?: if (fn.isEntry) "entry root" else "retained"),
                    )
                }
            )
            val retainedGlobalSeq = YamlVal.Seq(
                module.globals.map { g ->
                    YamlVal.Map.of(
                        "c_symbol" to YamlVal.Str(cSymByGlobalId.getValue(g.id)),
                        "kotlin_id" to YamlVal.Str(g.id),
                        "kotlin_name" to YamlVal.Str(g.kotlinName),
                        "module" to YamlVal.Str(g.moduleId),
                        "reason" to YamlVal.Str(reasonById[g.id] ?: "retained"),
                    )
                }
            )
            val retainedIntrSeq = YamlVal.Seq(
                module.intrinsics.map { intr ->
                    YamlVal.Map.of(
                        "id" to YamlVal.Str(intr.id),
                        "kotlin_name" to YamlVal.Str(intr.kotlinName),
                        "c_symbol" to YamlVal.Str(intr.cSymbol),
                        "reason" to YamlVal.Str(reasonById[intr.id] ?: "retained"),
                    )
                }
            )
            val prunedSeq = YamlVal.Seq(
                prunedSymbols.map { p ->
                    YamlVal.Map.of(
                        "kind" to YamlVal.Str(p.kind.name.lowercase()),
                        "id" to YamlVal.Str(p.id),
                        "kotlin_name" to YamlVal.Str(p.kotlinName),
                        "module" to YamlVal.Str(p.moduleId),
                        "reason" to YamlVal.Str(p.reason),
                    )
                }
            )
            val root = YamlVal.Map.of(
                "format" to YamlVal.Num(1),
                "kind" to YamlVal.Str("kotl-reachable-symbol-manifest"),
                "c_file" to YamlVal.Str(cFileName),
                "no_float" to YamlVal.Bool(module.noFloat),
                "entry_c_symbol" to YamlVal.Str(entryCSymbol),
                "entry_kotlin_id" to YamlVal.Str(entryFn.id),
                "retained_functions" to retainedFnSeq,
                "retained_globals" to retainedGlobalSeq,
                "retained_intrinsics" to retainedIntrSeq,
                "pruned_symbols" to prunedSeq,
            )
            return Yaml12Writer.emit(root)
        }

        private fun stripOuterParens(expr: String): String {
            var s = expr.trim()
            while (s.length >= 2 && s.first() == '(' && s.last() == ')') {
                var depth = 0
                var wrapsWhole = true
                for (i in 0 until s.length - 1) {
                    when (s[i]) {
                        '(' -> depth++
                        ')' -> {
                            depth--
                            if (depth == 0) {
                                wrapsWhole = false
                                break
                            }
                        }
                    }
                }
                if (wrapsWhole && depth == 1) {
                    s = s.substring(1, s.length - 1).trim()
                } else {
                    break
                }
            }
            return s
        }

        private fun sanitizeIdent(raw: String): String {
            val sb = StringBuilder(raw.length)
            for (c in raw) {
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_') {
                    sb.append(c)
                } else {
                    sb.append('_')
                }
            }
            val s = sb.toString()
            return if (s.isEmpty() || s[0].isDigit()) "x_$s" else s
        }
    }
}
