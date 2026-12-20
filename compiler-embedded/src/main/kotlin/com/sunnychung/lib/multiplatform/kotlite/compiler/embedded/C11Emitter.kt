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
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal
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
 * - Checked division/remainder trapping on `0` and handling `INT_MIN / -1` without UB/SIGFPE.
 * - Exact Kotlin shift masking (`& 31` / `& 63`) and arithmetic sign-extending right shift via unsigned ops.
 * - Bounds-checked `IntArray` reads/writes trapping via `kotl_fault(file_id, line, code)`.
 * - Re-zeroed static `IntArray` frame slots on every allocation statement (including loop iterations).
 */
object C11Emitter {

    fun emit(
        compiled: CompiledIrResult,
        options: C11EmitOptions = C11EmitOptions(),
    ): EmittedC11Unit = emit(
        module = compiled.module,
        retainedSymbols = compiled.retainedSymbols,
        prunedSymbols = compiled.prunedSymbols,
        options = options,
    )

    fun emit(
        module: IrModule,
        retainedSymbols: List<IrSymbolDecision> = emptyList(),
        prunedSymbols: List<IrSymbolDecision> = emptyList(),
        options: C11EmitOptions = C11EmitOptions(),
    ): EmittedC11Unit {
        IrVerifier.verify(module)
        return Session(module, retainedSymbols, prunedSymbols, options).emit()
    }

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
        private val globalById = module.globals.associateBy { it.id }
        private val intrinsicById = module.intrinsics.associateBy { it.id }
        private val structById = module.structs.associateBy { it.id }
        private val callbackSlotById = module.callbackSlots.associateBy { it.slotId }

        private val cSymByFnId = LinkedHashMap<String, String>()
        private val cSymByGlobalId = LinkedHashMap<String, String>()
        private val cStructById = LinkedHashMap<String, String>()
        private val structIndexById = LinkedHashMap<String, Int>()
        private val fileIdByPath = LinkedHashMap<String, Int>()
        private val sourceMapEntries = mutableListOf<SourceMapEntry>()
        private val faultSites = mutableListOf<FaultSiteRecord>()

        private val usesIntArray: Boolean = detectIntArrayUse()
        private val usesStrView: Boolean = detectStrViewUse()
        private val usedNullableTypes: List<IrType.Nullable> = collectUsedNullableTypes()
        private val usedCheckedUnwrapTypes: Set<IrType.Nullable> = collectCheckedUnwrapTypes()
        private val usedStructEqIds: Set<String> = collectStructValEqIds()
        private val usedNullableEqTypes: Set<IrType.Nullable> = collectNullableEqTypes()
        private val usedHelpers: Set<String> = detectUsedHelpers()
        private val emittedHelperSymbols = LinkedHashSet<String>()
        private val helperCallEdges = LinkedHashMap<String, MutableSet<String>>()

        private val cOut = StringBuilder(4096)
        private var currentCLine = 1

        fun emit(): EmittedC11Unit {
            assignSymbols()
            collectFileIds()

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
                sIdx++
            }
        }

        private fun collectFileIds() {
            val files = sortedSetOf<String>()
            for (g in module.globals) files += g.span.file
            for (s in module.structs) files += s.span.file
            for (cb in module.callbackSlots) files += cb.span.file
            for (fn in module.functions) {
                files += fn.span.file
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) files += stmt.span.file
                    files += blk.terminator.span.file
                }
            }
            var nextId = 1
            for (f in files) {
                fileIdByPath[f] = nextId++
            }
        }

        private fun fileIdOf(span: SourceSpan): Int = fileIdByPath[span.file] ?: 0

        private fun visitAllModuleTypes(visitor: (IrType) -> Unit) {
            fun walk(t: IrType) {
                visitor(t)
                when (t) {
                    is IrType.Nullable -> walk(t.inner)
                    is IrType.MutCell -> walk(t.inner)
                    else -> Unit
                }
            }
            for (s in module.structs) for (f in s.fields) walk(f.type)
            for (g in module.globals) walk(g.type)
            for (intr in module.intrinsics) {
                intr.paramTypes.forEach(::walk)
                walk(intr.returnType)
            }
            for (cb in module.callbackSlots) {
                for (h in cb.handlers) h.capturedParamTypes.forEach(::walk)
            }
            for (fn in module.functions) {
                walk(fn.returnType)
                fn.params.forEach { walk(it.type) }
                fn.locals.forEach { walk(it.type) }
                fn.temps.forEach { walk(it.type) }
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        when (stmt) {
                            is IrStmt.EvalTemp -> {
                                walk(stmt.type)
                                walk(stmt.expr.type)
                            }
                            is IrStmt.AssignTemp -> walk(stmt.type)
                            is IrStmt.Call -> walk(stmt.returnType)
                            is IrStmt.IntrinsicCall -> walk(stmt.returnType)
                            else -> Unit
                        }
                    }
                }
            }
        }

        private fun detectIntArrayUse(): Boolean {
            var found = module.functions.any { it.arraySlots.isNotEmpty() }
            if (!found) {
                visitAllModuleTypes { if (it is IrType.IntArray) found = true }
            }
            return found
        }

        private fun detectStrViewUse(): Boolean {
            var found = module.stringLiterals.isNotEmpty() || module.functions.any { it.byteBufSlots.isNotEmpty() }
            if (!found) {
                visitAllModuleTypes { if (it is IrType.StrView) found = true }
            }
            return found
        }

        private fun canonicalNullableType(n: IrType.Nullable): IrType.Nullable =
            IrType.Nullable(normalizeInnerType(n.inner))

        private fun normalizeInnerType(t: IrType): IrType = when (t) {
            is IrType.IntArray -> IrType.IntArray(null)
            is IrType.StrView -> IrType.StrView(null)
            is IrType.Nullable -> IrType.Nullable(normalizeInnerType(t.inner))
            is IrType.MutCell -> IrType.MutCell(normalizeInnerType(t.inner))
            else -> t
        }

        private fun collectUsedNullableTypes(): List<IrType.Nullable> {
            val ordered = LinkedHashSet<IrType.Nullable>()
            fun register(n: IrType.Nullable) {
                val c = canonicalNullableType(n)
                val inner = c.inner
                if (inner is IrType.Nullable) register(inner)
                ordered += c
            }
            visitAllModuleTypes { t ->
                if (t is IrType.Nullable) register(t)
            }
            return ordered.toList()
        }

        private fun collectCheckedUnwrapTypes(): Set<IrType.Nullable> {
            val out = LinkedHashSet<IrType.Nullable>()
            for (fn in module.functions) {
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        if (stmt is IrStmt.EvalTemp) {
                            val e = stmt.expr
                            if (e is IrExpr.UnwrapNullable && e.checked) {
                                val opT = e.operand.type
                                if (opT is IrType.Nullable) out += canonicalNullableType(opT)
                            }
                        }
                    }
                }
            }
            return out
        }

        private fun collectStructValEqIds(): Set<String> {
            val out = LinkedHashSet<String>()
            for (fn in module.functions) {
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        if (stmt is IrStmt.EvalTemp) {
                            val e = stmt.expr
                            if (e is IrExpr.Binary && (e.op == IrBinaryOp.EQ || e.op == IrBinaryOp.NE)) {
                                val lt = e.left.type
                                if (lt is IrType.StructVal) out += lt.structId
                            }
                        }
                    }
                }
            }
            return out
        }

        private fun collectNullableEqTypes(): Set<IrType.Nullable> {
            val out = LinkedHashSet<IrType.Nullable>()
            for (fn in module.functions) {
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        if (stmt is IrStmt.EvalTemp) {
                            val e = stmt.expr
                            if (e is IrExpr.Binary && (e.op == IrBinaryOp.EQ || e.op == IrBinaryOp.NE)) {
                                val lt = e.left.type
                                if (lt is IrType.Nullable) out += canonicalNullableType(lt)
                            }
                        }
                    }
                }
            }
            return out
        }

        private fun detectUsedHelpers(): Set<String> {
            val helpers = LinkedHashSet<String>()
            fun registerFmtType(t: IrType) {
                when (t) {
                    IrType.I32 -> { helpers += "kotl_fmt_i32"; helpers += "kotl_fmt_u32" }
                    IrType.I64 -> { helpers += "kotl_fmt_i64"; helpers += "kotl_fmt_u64" }
                    IrType.U32 -> helpers += "kotl_fmt_u32"
                    IrType.U64 -> helpers += "kotl_fmt_u64"
                    IrType.BOOL -> helpers += "kotl_fmt_bool"
                    is IrType.StrView -> helpers += "kotl_fmt_str"
                    is IrType.Nullable -> {
                        helpers += "kotl_fmt_null"
                        registerFmtType(t.inner)
                    }
                    else -> helpers += "kotl_fmt_str"
                }
            }
            for (fn in module.functions) {
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        when (stmt) {
                            is IrStmt.AllocIntArray -> if (stmt.length > 0) helpers += "kotl_zero_i32"
                            is IrStmt.ArraySet -> helpers += "kotl_i32_array_set"
                            is IrStmt.FormatString -> {
                                for (p in stmt.parts) registerFmtType(p.type)
                            }
                            is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                                is IrExpr.ArrayGet -> helpers += "kotl_i32_array_get"
                                is IrExpr.StrUtf16Len -> helpers += "kotl_str_utf16_len"
                                is IrExpr.StrEq -> helpers += "kotl_str_eq"
                                is IrExpr.Unary -> if (e.op == IrUnaryOp.NEG) {
                                    when (e.type) {
                                        IrType.I32 -> helpers += "kotl_neg_i32"
                                        IrType.I64 -> helpers += "kotl_neg_i64"
                                        else -> Unit
                                    }
                                }
                                is IrExpr.Binary -> {
                                    val lt = e.left.type
                                    when (e.op) {
                                        IrBinaryOp.ADD -> if (lt === IrType.I32) helpers += "kotl_add_i32" else if (lt === IrType.I64) helpers += "kotl_add_i64"
                                        IrBinaryOp.SUB -> if (lt === IrType.I32) helpers += "kotl_sub_i32" else if (lt === IrType.I64) helpers += "kotl_sub_i64"
                                        IrBinaryOp.MUL -> if (lt === IrType.I32) helpers += "kotl_mul_i32" else if (lt === IrType.I64) helpers += "kotl_mul_i64"
                                        IrBinaryOp.DIV -> helpers += when (lt) {
                                            IrType.I32 -> "kotl_div_i32"
                                            IrType.I64 -> "kotl_div_i64"
                                            IrType.U32 -> "kotl_div_u32"
                                            IrType.U64 -> "kotl_div_u64"
                                            else -> ""
                                        }
                                        IrBinaryOp.REM -> helpers += when (lt) {
                                            IrType.I32 -> "kotl_rem_i32"
                                            IrType.I64 -> "kotl_rem_i64"
                                            IrType.U32 -> "kotl_rem_u32"
                                            IrType.U64 -> "kotl_rem_u64"
                                            else -> ""
                                        }
                                        IrBinaryOp.SHL -> helpers += when (lt) {
                                            IrType.I32 -> "kotl_shl_i32"
                                            IrType.I64 -> "kotl_shl_i64"
                                            IrType.U32 -> "kotl_shl_u32"
                                            IrType.U64 -> "kotl_shl_u64"
                                            else -> ""
                                        }
                                        IrBinaryOp.SHR -> helpers += when (lt) {
                                            IrType.I32 -> "kotl_shr_i32"
                                            IrType.I64 -> "kotl_shr_i64"
                                            IrType.U32 -> "kotl_shr_u32"
                                            IrType.U64 -> "kotl_shr_u64"
                                            else -> ""
                                        }
                                        IrBinaryOp.USHR -> helpers += when (lt) {
                                            IrType.I32 -> "kotl_ushr_i32"
                                            IrType.I64 -> "kotl_ushr_i64"
                                            else -> ""
                                        }
                                        else -> Unit
                                    }
                                }
                                else -> Unit
                            }
                            else -> Unit
                        }
                    }
                }
            }
            if (usedNullableEqTypes.any { it.inner is IrType.StrView } ||
                usedStructEqIds.any { sid -> structById[sid]?.fields?.any { it.type is IrType.StrView } == true }
            ) {
                helpers += "kotl_str_eq"
            }
            helpers.remove("")
            return helpers
        }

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
            if (structs.isNotEmpty()) {
                for (s in structs) {
                    val cTag = cStructById.getValue(s.id).removeSuffix("_t")
                    sb.append("typedef struct $cTag ${cStructById.getValue(s.id)};\n")
                }
                sb.append('\n')
            }
            // H1: Interleave Nullable typedef emission inside topological struct order so `Inner?` is
            // defined immediately after `struct Inner` and BEFORE any `struct Outer { Inner? a; }`!
            val emittedNullables = HashSet<IrType.Nullable>()
            val definedStructIds = HashSet<String>()
            fun referencedStructValIds(t: IrType): Set<String> = when (t) {
                is IrType.StructVal -> setOf(t.structId)
                is IrType.Nullable -> referencedStructValIds(t.inner)
                else -> emptySet()
            }
            fun emitNullableTypedef(n: IrType.Nullable) {
                val cn = canonicalNullableType(n)
                if (!emittedNullables.add(cn)) return
                val cName = nullableCType(cn)
                if (cn.inner === IrType.UNIT || cn.inner === IrType.VOID) {
                    sb.append("typedef struct { bool has_value; } $cName;\n")
                } else {
                    sb.append("typedef struct { bool has_value; ${cType(cn.inner)} value; } $cName;\n")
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
            if (structs.isNotEmpty()) {
                for (s in structs) {
                    val cTag = cStructById.getValue(s.id).removeSuffix("_t")
                    sb.append("struct $cTag {\n")
                    if (s.fields.isEmpty()) {
                        sb.append("    uint8_t _empty;\n")
                    } else {
                        for (f in s.fields) {
                            sb.append("    ${cType(f.type)} f_${f.index}_${sanitizeIdent(f.name)};\n")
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
            // Emit any remaining nullables (safety net)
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
            emitLine("#else")
            emitLine("#define KOTL_MAYBE_UNUSED")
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

            // Immutable .rodata UTF-8 string literals (zero heap)
            if (module.stringLiterals.isNotEmpty()) {
                emitLine("/* Immutable .rodata UTF-8 string literals */")
                for (lit in module.stringLiterals) {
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
            is IrType.StructVal -> listOf("kotl_eq_struct_${structIndexById.getValue(type.structId)}")
            is IrType.Nullable -> listOf("kotl_eq_opt_${nullableTag(type.inner)}")
            else -> emptyList()
        }

        private fun emitHelpers() {
            val needAny = usedHelpers.isNotEmpty() ||
                usedCheckedUnwrapTypes.isNotEmpty() ||
                usedStructEqIds.isNotEmpty() ||
                usedNullableEqTypes.isNotEmpty()
            if (!needAny) return
            emitLine("/* UB-free fixed-width helpers (strictly demand-emitted) */")
            if ("kotl_add_i32" in usedHelpers) { registerHelper("kotl_add_i32"); emitLine("static inline int32_t kotl_add_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a + (uint32_t)b); }") }
            if ("kotl_sub_i32" in usedHelpers) { registerHelper("kotl_sub_i32"); emitLine("static inline int32_t kotl_sub_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a - (uint32_t)b); }") }
            if ("kotl_mul_i32" in usedHelpers) { registerHelper("kotl_mul_i32"); emitLine("static inline int32_t kotl_mul_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a * (uint32_t)b); }") }
            if ("kotl_neg_i32" in usedHelpers) { registerHelper("kotl_neg_i32"); emitLine("static inline int32_t kotl_neg_i32(int32_t a) { return (int32_t)(0u - (uint32_t)a); }") }
            if ("kotl_add_i64" in usedHelpers) { registerHelper("kotl_add_i64"); emitLine("static inline int64_t kotl_add_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a + (uint64_t)b); }") }
            if ("kotl_sub_i64" in usedHelpers) { registerHelper("kotl_sub_i64"); emitLine("static inline int64_t kotl_sub_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a - (uint64_t)b); }") }
            if ("kotl_mul_i64" in usedHelpers) { registerHelper("kotl_mul_i64"); emitLine("static inline int64_t kotl_mul_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a * (uint64_t)b); }") }
            if ("kotl_neg_i64" in usedHelpers) { registerHelper("kotl_neg_i64"); emitLine("static inline int64_t kotl_neg_i64(int64_t a) { return (int64_t)(0ull - (uint64_t)a); }") }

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
                emitLine("static inline int32_t kotl_shl_i32(int32_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    return (int32_t)(((uint32_t)a) << s);")
                emitLine("}")
            }
            if ("kotl_ushr_i32" in usedHelpers) {
                registerHelper("kotl_ushr_i32")
                emitLine("static inline int32_t kotl_ushr_i32(int32_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    return (int32_t)(((uint32_t)a) >> s);")
                emitLine("}")
            }
            if ("kotl_shr_i32" in usedHelpers) {
                registerHelper("kotl_shr_i32")
                emitLine("static inline int32_t kotl_shr_i32(int32_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    uint32_t ua = (uint32_t)a;")
                emitLine("    if (s == 0u) { return a; }")
                emitLine("    if (a < 0) { return (int32_t)((ua >> s) | (~0u << (32u - s))); }")
                emitLine("    return (int32_t)(ua >> s);")
                emitLine("}")
            }
            if ("kotl_shl_i64" in usedHelpers) {
                registerHelper("kotl_shl_i64")
                emitLine("static inline int64_t kotl_shl_i64(int64_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    return (int64_t)(((uint64_t)a) << s);")
                emitLine("}")
            }
            if ("kotl_ushr_i64" in usedHelpers) {
                registerHelper("kotl_ushr_i64")
                emitLine("static inline int64_t kotl_ushr_i64(int64_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    return (int64_t)(((uint64_t)a) >> s);")
                emitLine("}")
            }
            if ("kotl_shr_i64" in usedHelpers) {
                registerHelper("kotl_shr_i64")
                emitLine("static inline int64_t kotl_shr_i64(int64_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    uint64_t ua = (uint64_t)a;")
                emitLine("    if (s == 0u) { return a; }")
                emitLine("    if (a < 0) { return (int64_t)((ua >> s) | (~0ull << (64u - s))); }")
                emitLine("    return (int64_t)(ua >> s);")
                emitLine("}")
            }
            if ("kotl_shl_u32" in usedHelpers) { registerHelper("kotl_shl_u32"); emitLine("static inline uint32_t kotl_shl_u32(uint32_t a, int32_t b) { return a << (((uint32_t)b) & 31u); }") }
            if ("kotl_shr_u32" in usedHelpers) { registerHelper("kotl_shr_u32"); emitLine("static inline uint32_t kotl_shr_u32(uint32_t a, int32_t b) { return a >> (((uint32_t)b) & 31u); }") }
            if ("kotl_shl_u64" in usedHelpers) { registerHelper("kotl_shl_u64"); emitLine("static inline uint64_t kotl_shl_u64(uint64_t a, int32_t b) { return a << (((uint32_t)b) & 63u); }") }
            if ("kotl_shr_u64" in usedHelpers) { registerHelper("kotl_shr_u64"); emitLine("static inline uint64_t kotl_shr_u64(uint64_t a, int32_t b) { return a >> (((uint32_t)b) & 63u); }") }

            if (usesIntArray) {
                if ("kotl_zero_i32" in usedHelpers) {
                    registerHelper("kotl_zero_i32")
                    emitLine("static inline void kotl_zero_i32(int32_t *dst, int32_t count) {")
                    emitLine("    volatile int32_t *p = dst;")
                    emitLine("    for (int32_t i = 0; i < count; ++i) { p[i] = 0; }")
                    emitLine("}")
                }
                if ("kotl_i32_array_get" in usedHelpers) {
                    registerHelper("kotl_i32_array_get", listOf("kotl_fault"))
                    emitLine("static inline int32_t kotl_i32_array_get(kotl_i32_slice_t arr, int32_t idx, uint32_t fid, uint32_t ln) {")
                    emitLine("    if (idx < 0 || idx >= arr.len) { kotl_fault(fid, ln, KOTL_FAULT_INDEX_OUT_OF_BOUNDS); }")
                    emitLine("    return arr.data[idx];")
                    emitLine("}")
                }
                if ("kotl_i32_array_set" in usedHelpers) {
                    registerHelper("kotl_i32_array_set", listOf("kotl_fault"))
                    emitLine("static inline void kotl_i32_array_set(kotl_i32_slice_t arr, int32_t idx, int32_t val, uint32_t fid, uint32_t ln) {")
                    emitLine("    if (idx < 0 || idx >= arr.len) { kotl_fault(fid, ln, KOTL_FAULT_INDEX_OUT_OF_BOUNDS); }")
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
                registerHelper("kotl_fmt_u64")
                emitLine("static inline int32_t kotl_fmt_u64(uint8_t *dst, int32_t pos, int32_t cap, uint64_t v) {")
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
                emitLine("    const uint8_t t_str[4] = { 't', 'r', 'u', 'e' };")
                emitLine("    const uint8_t f_str[5] = { 'f', 'a', 'l', 's', 'e' };")
                emitLine("    const uint8_t *src = v ? t_str : f_str;")
                emitLine("    int32_t len = v ? INT32_C(4) : INT32_C(5);")
                emitLine("    for (int32_t i = INT32_C(0); i < len && pos < cap; ++i) { dst[pos++] = src[i]; }")
                emitLine("    return pos;")
                emitLine("}")
            }
            if ("kotl_fmt_null" in usedHelpers) {
                registerHelper("kotl_fmt_null")
                emitLine("static inline int32_t kotl_fmt_null(uint8_t *dst, int32_t pos, int32_t cap) {")
                emitLine("    const uint8_t n_str[4] = { 'n', 'u', 'l', 'l' };")
                emitLine("    for (int32_t i = INT32_C(0); i < INT32_C(4) && pos < cap; ++i) { dst[pos++] = n_str[i]; }")
                emitLine("    return pos;")
                emitLine("}")
            }
            for (n in usedCheckedUnwrapTypes) {
                val tag = nullableTag(n.inner)
                val optC = nullableCType(n)
                registerHelper("kotl_unwrap_$tag", listOf("kotl_fault"))
                if (n.inner === IrType.UNIT || n.inner === IrType.VOID) {
                    emitLine("static inline void kotl_unwrap_$tag($optC opt, uint32_t fid, uint32_t ln) {")
                    emitLine("    if (!opt.has_value) { kotl_fault(fid, ln, KOTL_FAULT_NULL_POINTER); }")
                    emitLine("}")
                } else {
                    emitLine("static inline ${cType(n.inner)} kotl_unwrap_$tag($optC opt, uint32_t fid, uint32_t ln) {")
                    emitLine("    if (!opt.has_value) { kotl_fault(fid, ln, KOTL_FAULT_NULL_POINTER); }")
                    emitLine("    return opt.value;")
                    emitLine("}")
                }
            }
            for (sid in usedStructEqIds) {
                val def = structById.getValue(sid)
                val stC = cStructById.getValue(sid)
                val idx = structIndexById.getValue(sid)
                val hName = "kotl_eq_struct_$idx"
                registerHelper(hName, def.fields.flatMap { collectEqCallsForType(it.type) })
                emitLine("static inline bool $hName($stC a, $stC b) {")
                if (def.fields.isEmpty()) {
                    emitLine("    (void)a; (void)b; return true;")
                } else {
                    val checks = def.fields.joinToString(" && ") { f ->
                        val fname = "f_${f.index}_${sanitizeIdent(f.name)}"
                        formatEqualityExpr(f.type, "a.$fname", "b.$fname")
                    }
                    emitLine("    return $checks;")
                }
                emitLine("}")
            }
            for (n in usedNullableEqTypes) {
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
            }
            emitLine()
        }

        private fun formatEqualityExpr(type: IrType, l: String, r: String): String = when (type) {
            is IrType.StrView -> "kotl_str_eq($l, $r)"
            is IrType.StructVal -> "kotl_eq_struct_${structIndexById.getValue(type.structId)}($l, $r)"
            is IrType.Nullable -> "kotl_eq_opt_${nullableTag(type.inner)}($l, $r)"
            is IrType.IntArray -> "(($l.data == $r.data) && ($l.len == $r.len))"
            else -> "($l == $r)"
        }

        private fun formatFunctionSignature(fn: IrFunction): String {
            val cName = cSymByFnId.getValue(fn.id)
            val ret = cType(fn.returnType)
            val paramDecls = fn.params.map { p ->
                "${cType(p.type)} p_${p.index}_${sanitizeIdent(p.name)}"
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
            var nextCallSlotId = 0

            fun scanRead(a: IrAtom?) {
                when (a) {
                    is IrAtom.ParamRef -> usedParams += a.paramIndex
                    is IrAtom.LocalRef -> readLocals += a.localId
                    is IrAtom.TempRef -> readTemps += a.tempId
                    else -> Unit
                }
            }

            for (blk in fn.blocks) {
                for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                    when (stmt) {
                        is IrStmt.EvalTemp -> {
                            writtenTemps += stmt.tempId
                            when (val e = stmt.expr) {
                                is IrExpr.Atom -> scanRead(e.atom)
                                is IrExpr.Unary -> scanRead(e.operand)
                                is IrExpr.Binary -> { scanRead(e.left); scanRead(e.right) }
                                is IrExpr.Cast -> scanRead(e.operand)
                                is IrExpr.ArrayLen -> scanRead(e.array)
                                is IrExpr.ArrayGet -> { scanRead(e.array); scanRead(e.index) }
                                is IrExpr.WrapNullable -> scanRead(e.value)
                                is IrExpr.IsNull -> scanRead(e.operand)
                                is IrExpr.UnwrapNullable -> scanRead(e.operand)
                                is IrExpr.FieldGet -> scanRead(e.target)
                                is IrExpr.ConstructStructVal -> e.fieldValues.forEach(::scanRead)
                                is IrExpr.AddrOfLocal -> {
                                    readLocals += e.localId
                                    writtenLocals += e.localId
                                }
                                is IrExpr.LoadCell -> scanRead(e.cell)
                                is IrExpr.StrUtf16Len -> scanRead(e.str)
                                is IrExpr.StrByteLen -> scanRead(e.str)
                                is IrExpr.StrEq -> { scanRead(e.left); scanRead(e.right) }
                                is IrExpr.SliceView -> { scanRead(e.array); scanRead(e.length) }
                            }
                        }
                        is IrStmt.AssignTemp -> {
                            writtenTemps += stmt.tempId
                            scanRead(stmt.value)
                        }
                        is IrStmt.StoreLocal -> {
                            writtenLocals += stmt.localId
                            scanRead(stmt.value)
                        }
                        is IrStmt.StoreGlobal -> scanRead(stmt.value)
                        is IrStmt.AllocIntArray -> {
                            usedSlots += stmt.slotId
                            writtenTemps += stmt.destTempId
                        }
                        is IrStmt.ArraySet -> { scanRead(stmt.array); scanRead(stmt.index); scanRead(stmt.value) }
                        is IrStmt.AllocStruct -> {
                            usedStructSlots += stmt.slotId
                            writtenTemps += stmt.destTempId
                            stmt.fieldValues.forEach(::scanRead)
                        }
                        is IrStmt.FieldSet -> { scanRead(stmt.target); scanRead(stmt.value) }
                        is IrStmt.StoreCell -> { scanRead(stmt.cell); scanRead(stmt.value) }
                        is IrStmt.FormatString -> {
                            usedByteBufSlots += stmt.slotId
                            writtenTemps += stmt.destTempId
                            stmt.parts.forEach(::scanRead)
                        }
                        is IrStmt.RegisterCallback -> stmt.capturedAtoms.forEach(::scanRead)
                        is IrStmt.DispatchCallback, is IrStmt.ClearCallback -> Unit
                        is IrStmt.Call -> {
                            stmt.args.forEach(::scanRead)
                            val callee = fnById[stmt.targetFunctionId]
                            val csr = callee?.callerSlotReturn
                            if (csr != null) {
                                callSlotIdByStmtKey[blk.id to stmtIdx] = nextCallSlotId++ to csr
                            }
                        }
                        is IrStmt.IntrinsicCall -> stmt.args.forEach(::scanRead)
                    }
                }
                when (val t = blk.terminator) {
                    is IrTerminator.Branch -> scanRead(t.condition)
                    is IrTerminator.Return -> scanRead(t.value)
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
            )
        }

        private fun emitFunction(fn: IrFunction, isStatic: Boolean) {
            val qual = if (isStatic) "static " else ""
            emitMappedLine("$qual${formatFunctionSignature(fn)} {", fn.span)

            val usage = analyzeUsage(fn)
            for (p in fn.params) {
                if (p.index !in usage.usedParams) {
                    emitLine("    (void)p_${p.index}_${sanitizeIdent(p.name)};")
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

            // Declare only referenced/written locals & temps zero-initialized at function entry.
            for (local in fn.locals) {
                if (local.id in usage.readLocals || local.id in usage.writtenLocals) {
                    emitLine("    ${cType(local.type)} lv_${local.id}_${sanitizeIdent(local.name)} = ${defaultZeroLiteral(local.type)};")
                }
            }
            for (t in fn.temps) {
                if (t.id in usage.readTemps || t.id in usage.writtenTemps) {
                    emitLine("    ${cType(t.type)} t_${t.id} = ${defaultZeroLiteral(t.type)};")
                }
            }

            val targetedBlockIds = HashSet<Int>()
            for (blk in fn.blocks) {
                when (val term = blk.terminator) {
                    is IrTerminator.Goto -> targetedBlockIds += term.targetBlockId
                    is IrTerminator.Branch -> {
                        targetedBlockIds += term.trueBlockId
                        targetedBlockIds += term.falseBlockId
                    }
                    is IrTerminator.Return, is IrTerminator.Fault -> Unit
                }
            }

            for (blk in fn.blocks) {
                emitBlock(fn, blk, emitLabel = blk.id in targetedBlockIds, usage = usage)
            }

            emitLine("}")
        }

        private fun emitBlock(fn: IrFunction, blk: IrBlock, emitLabel: Boolean, usage: FunctionUsage) {
            if (emitLabel) {
                val safeLabel = sanitizeIdent(blk.label)
                emitLine("bb_${blk.id}: ; /* $safeLabel */")
            }
            for ((stmtIdx, stmt) in blk.statements.withIndex()) {
                emitStmt(fn, blk.id, stmtIdx, stmt, usage)
            }
            when (val term = blk.terminator) {
                is IrTerminator.Goto -> {
                    emitMappedLine("    goto bb_${term.targetBlockId};", term.span)
                }
                is IrTerminator.Branch -> {
                    val cond = formatAtom(fn, term.condition)
                    emitMappedLine(
                        "    if ($cond) { goto bb_${term.trueBlockId}; } else { goto bb_${term.falseBlockId}; }",
                        term.span,
                    )
                }
                is IrTerminator.Return -> {
                    if (fn.returnType === IrType.UNIT || fn.returnType === IrType.VOID) {
                        emitMappedLine("    return;", term.span)
                    } else {
                        val rv = formatAtom(fn, term.value!!)
                        emitMappedLine("    return $rv;", term.span)
                    }
                }
                is IrTerminator.Fault -> {
                    val fid = fileIdOf(term.span)
                    recordFaultSite(term.span, term.kind.name)
                    emitMappedLine(
                        "    kotl_fault(${fid}u, ${term.span.line}u, ${term.kind.wireCode}u);",
                        term.span,
                    )
                }
            }
        }

        private fun emitStmt(fn: IrFunction, blkId: Int, stmtIdx: Int, stmt: IrStmt, usage: FunctionUsage) {
            when (stmt) {
                is IrStmt.EvalTemp -> {
                    val rhs = formatExpr(fn, stmt.expr)
                    val silence = if (stmt.tempId !in usage.readTemps) " (void)t_${stmt.tempId};" else ""
                    emitMappedLine("    t_${stmt.tempId} = $rhs;$silence", stmt.span)
                }
                is IrStmt.AssignTemp -> {
                    val rhs = formatAtom(fn, stmt.value)
                    val silence = if (stmt.tempId !in usage.readTemps) " (void)t_${stmt.tempId};" else ""
                    emitMappedLine("    t_${stmt.tempId} = $rhs;$silence", stmt.span)
                }
                is IrStmt.StoreLocal -> {
                    val local = fn.locals[stmt.localId]
                    val varName = "lv_${local.id}_${sanitizeIdent(local.name)}"
                    val rhs = formatAtom(fn, stmt.value)
                    val silence = if (local.id !in usage.readLocals) " (void)$varName;" else ""
                    emitMappedLine("    $varName = $rhs;$silence", stmt.span)
                }
                is IrStmt.StoreGlobal -> {
                    val gSym = cSymByGlobalId.getValue(stmt.globalId)
                    val rhs = formatAtom(fn, stmt.value)
                    emitMappedLine("    $gSym = $rhs;", stmt.span)
                }
                is IrStmt.AllocIntArray -> {
                    val silence = if (stmt.destTempId !in usage.readTemps) " (void)t_${stmt.destTempId};" else ""
                    val csr = fn.callerSlotReturn
                    val isDelegated = csr is IrCallerSlotReturn.IntArraySlot && csr.slotId == stmt.slotId
                    val ptrExpr = if (isDelegated) "kotl_out_slot" else "arr_${stmt.slotId}"
                    if (stmt.length > 0) {
                        emitMappedLine("    kotl_zero_i32($ptrExpr, INT32_C(${stmt.length}));", stmt.span)
                        emitMappedLine("    t_${stmt.destTempId} = (kotl_i32_slice_t){ $ptrExpr, INT32_C(${stmt.length}) };$silence", stmt.span)
                    } else {
                        emitMappedLine("    t_${stmt.destTempId} = (kotl_i32_slice_t){ NULL, INT32_C(0) };$silence", stmt.span)
                    }
                }
                is IrStmt.ArraySet -> {
                    val fid = fileIdOf(stmt.span)
                    recordFaultSite(stmt.span, IrFaultKind.INDEX_OUT_OF_BOUNDS.name)
                    val arr = formatAtom(fn, stmt.array)
                    val idx = formatAtom(fn, stmt.index)
                    val value = formatAtom(fn, stmt.value)
                    emitMappedLine(
                        "    kotl_i32_array_set($arr, $idx, $value, ${fid}u, ${stmt.span.line}u);",
                        stmt.span,
                    )
                }
                is IrStmt.AllocStruct -> {
                    val stC = cStructById.getValue(stmt.structId)
                    val initVals = if (stmt.fieldValues.isEmpty()) "0" else stmt.fieldValues.joinToString(", ") { formatAtom(fn, it) }
                    val silence = if (stmt.destTempId !in usage.readTemps) " (void)t_${stmt.destTempId};" else ""
                    val csr = fn.callerSlotReturn
                    val isDelegated = csr is IrCallerSlotReturn.StructSlot && csr.slotId == stmt.slotId
                    if (isDelegated) {
                        emitMappedLine("    *kotl_out_slot = ($stC){ $initVals };", stmt.span)
                        emitMappedLine("    t_${stmt.destTempId} = kotl_out_slot;$silence", stmt.span)
                    } else {
                        emitMappedLine("    obj_${stmt.slotId} = ($stC){ $initVals };", stmt.span)
                        emitMappedLine("    t_${stmt.destTempId} = &obj_${stmt.slotId};$silence", stmt.span)
                    }
                }
                is IrStmt.FieldSet -> {
                    val def = structById.getValue(stmt.structId)
                    val field = def.fields[stmt.fieldIndex]
                    val target = formatAtom(fn, stmt.target)
                    val rhs = formatAtom(fn, stmt.value)
                    emitMappedLine("    ${target}->f_${field.index}_${sanitizeIdent(field.name)} = $rhs;", stmt.span)
                }
                is IrStmt.StoreCell -> {
                    val cell = formatAtom(fn, stmt.cell)
                    val rhs = formatAtom(fn, stmt.value)
                    emitMappedLine("    *($cell) = $rhs;", stmt.span)
                }
                is IrStmt.FormatString -> {
                    val buf = "sbuf_${stmt.slotId}"
                    val cap = "INT32_C(${stmt.capacityBytes})"
                    val silence = if (stmt.destTempId !in usage.readTemps) " (void)t_${stmt.destTempId};" else ""
                    emitMappedLine("    { int32_t kotl_fp = INT32_C(0);", stmt.span)
                    for (part in stmt.parts) {
                        val pv = formatAtom(fn, part)
                        emitFormatPart(buf, cap, part.type, pv, stmt.span)
                    }
                    emitMappedLine("      t_${stmt.destTempId} = (kotl_str_view_t){ $buf, kotl_fp };$silence }", stmt.span)
                }
                is IrStmt.RegisterCallback -> {
                    val sId = sanitizeIdent(stmt.slotId)
                    stmt.capturedAtoms.forEachIndexed { idx, ca ->
                        emitMappedLine("    kotl_cb_${sId}_cap.h${stmt.handlerTag}.c$idx = ${formatAtom(fn, ca)};", stmt.span)
                    }
                    emitMappedLine("    kotl_cb_${sId}_tag = INT32_C(${stmt.handlerTag});", stmt.span)
                }
                is IrStmt.DispatchCallback -> {
                    val sId = sanitizeIdent(stmt.slotId)
                    val slot = callbackSlotById[stmt.slotId]
                    emitMappedLine("    switch (kotl_cb_${sId}_tag) {", stmt.span)
                    if (slot != null) {
                        for (h in slot.handlers) {
                            val hSym = cSymByFnId.getValue(h.handlerFunctionId)
                            val capArgs = h.capturedParamTypes.indices.joinToString(", ") { idx -> "kotl_cb_${sId}_cap.h${h.tag}.c$idx" }
                            emitMappedLine("        case INT32_C(${h.tag}): $hSym($capArgs); break;", stmt.span)
                        }
                    }
                    emitMappedLine("        default: break;", stmt.span)
                    emitMappedLine("    }", stmt.span)
                }
                is IrStmt.ClearCallback -> {
                    val sId = sanitizeIdent(stmt.slotId)
                    emitMappedLine("    kotl_cb_${sId}_tag = INT32_C(0);", stmt.span)
                }
                is IrStmt.Call -> {
                    val calleeSym = cSymByFnId.getValue(stmt.targetFunctionId)
                    val argList = stmt.args.map { formatAtom(fn, it) }.toMutableList()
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
                        emitMappedLine("    t_$tid = $calleeSym($args);", stmt.span)
                    } else if (stmt.returnType !== IrType.UNIT && stmt.returnType !== IrType.VOID) {
                        emitMappedLine("    (void)$calleeSym($args);", stmt.span)
                    } else {
                        emitMappedLine("    $calleeSym($args);", stmt.span)
                    }
                }
                is IrStmt.IntrinsicCall -> {
                    val intr = intrinsicById.getValue(stmt.intrinsicId)
                    val args = stmt.args.joinToString(", ") { formatAtom(fn, it) }
                    val tid = stmt.destTempId
                    if (tid != null && tid in usage.readTemps) {
                        emitMappedLine("    t_$tid = ${intr.cSymbol}($args);", stmt.span)
                    } else if (stmt.returnType !== IrType.UNIT && stmt.returnType !== IrType.VOID) {
                        emitMappedLine("    (void)${intr.cSymbol}($args);", stmt.span)
                    } else {
                        emitMappedLine("    ${intr.cSymbol}($args);", stmt.span)
                    }
                }
            }
        }

        private fun emitFormatPart(buf: String, cap: String, type: IrType, expr: String, span: SourceSpan) {
            when (type) {
                IrType.I32 -> emitMappedLine("      kotl_fp = kotl_fmt_i32($buf, kotl_fp, $cap, $expr);", span)
                IrType.I64 -> emitMappedLine("      kotl_fp = kotl_fmt_i64($buf, kotl_fp, $cap, $expr);", span)
                IrType.U32 -> emitMappedLine("      kotl_fp = kotl_fmt_u32($buf, kotl_fp, $cap, $expr);", span)
                IrType.U64 -> emitMappedLine("      kotl_fp = kotl_fmt_u64($buf, kotl_fp, $cap, $expr);", span)
                IrType.BOOL -> emitMappedLine("      kotl_fp = kotl_fmt_bool($buf, kotl_fp, $cap, $expr);", span)
                is IrType.StrView -> emitMappedLine("      kotl_fp = kotl_fmt_str($buf, kotl_fp, $cap, $expr);", span)
                is IrType.Nullable -> {
                    emitMappedLine("      if (!($expr).has_value) { kotl_fp = kotl_fmt_null($buf, kotl_fp, $cap); } else {", span)
                    emitFormatPart(buf, cap, type.inner, "($expr).value", span)
                    emitMappedLine("      }", span)
                }
                else -> error("Unsupported FormatString part type $type")
            }
        }

        private fun formatExpr(fn: IrFunction, expr: IrExpr): String = when (expr) {
            is IrExpr.Atom -> formatAtom(fn, expr.atom)
            is IrExpr.Unary -> {
                val opd = formatAtom(fn, expr.operand)
                when (expr.op) {
                    IrUnaryOp.NEG -> when (expr.type) {
                        IrType.I32 -> "kotl_neg_i32($opd)"
                        IrType.I64 -> "kotl_neg_i64($opd)"
                        else -> error("Unexpected NEG type ${expr.type}")
                    }
                    IrUnaryOp.NOT -> "(!$opd)"
                    IrUnaryOp.BIT_INV -> when (expr.type) {
                        IrType.I32 -> "(int32_t)(~((uint32_t)$opd))"
                        IrType.I64 -> "(int64_t)(~((uint64_t)$opd))"
                        IrType.U32 -> "(~$opd)"
                        IrType.U64 -> "(~$opd)"
                        else -> error("Unexpected BIT_INV type ${expr.type}")
                    }
                }
            }
            is IrExpr.Binary -> formatBinaryExpr(fn, expr)
            is IrExpr.Cast -> formatCastExpr(fn, expr)
            is IrExpr.ArrayLen -> "(${formatAtom(fn, expr.array)}.len)"
            is IrExpr.ArrayGet -> {
                val fid = fileIdOf(expr.span)
                recordFaultSite(expr.span, IrFaultKind.INDEX_OUT_OF_BOUNDS.name)
                "kotl_i32_array_get(${formatAtom(fn, expr.array)}, ${formatAtom(fn, expr.index)}, ${fid}u, ${expr.span.line}u)"
            }
            is IrExpr.WrapNullable -> {
                val optC = nullableCType(IrType.Nullable(expr.innerType))
                if (expr.innerType === IrType.UNIT || expr.innerType === IrType.VOID) {
                    "(($optC){ true })"
                } else {
                    "(($optC){ true, ${formatAtom(fn, expr.value)} })"
                }
            }
            is IrExpr.IsNull -> "(!(${formatAtom(fn, expr.operand)}.has_value))"
            is IrExpr.UnwrapNullable -> {
                val opd = formatAtom(fn, expr.operand)
                val nt = expr.operand.type as IrType.Nullable
                if (expr.checked) {
                    val fid = fileIdOf(expr.span)
                    recordFaultSite(expr.span, IrFaultKind.NULL_POINTER.name)
                    "kotl_unwrap_${nullableTag(nt.inner)}($opd, ${fid}u, ${expr.span.line}u)"
                } else {
                    "($opd.value)"
                }
            }
            is IrExpr.FieldGet -> {
                val def = structById.getValue(expr.structId)
                val f = def.fields[expr.fieldIndex]
                val t = formatAtom(fn, expr.target)
                val op = if (expr.target.type is IrType.StructRef) "->" else "."
                "(${t}${op}f_${f.index}_${sanitizeIdent(f.name)})"
            }
            is IrExpr.ConstructStructVal -> {
                val stC = cStructById.getValue(expr.structId)
                val vals = if (expr.fieldValues.isEmpty()) "0" else expr.fieldValues.joinToString(", ") { formatAtom(fn, it) }
                "(($stC){ $vals })"
            }
            is IrExpr.AddrOfLocal -> {
                val l = fn.locals[expr.localId]
                "(&lv_${l.id}_${sanitizeIdent(l.name)})"
            }
            is IrExpr.LoadCell -> "(*(${formatAtom(fn, expr.cell)}))"
            is IrExpr.StrUtf16Len -> "kotl_str_utf16_len(${formatAtom(fn, expr.str)})"
            is IrExpr.StrByteLen -> "(${formatAtom(fn, expr.str)}.byte_len)"
            is IrExpr.StrEq -> {
                val eq = "kotl_str_eq(${formatAtom(fn, expr.left)}, ${formatAtom(fn, expr.right)})"
                if (expr.negate) "(!$eq)" else eq
            }
            is IrExpr.SliceView -> "((kotl_i32_slice_t){ ${formatAtom(fn, expr.array)}.data, ${formatAtom(fn, expr.length)} })"
        }

        private fun formatBinaryExpr(fn: IrFunction, expr: IrExpr.Binary): String {
            val l = formatAtom(fn, expr.left)
            val r = formatAtom(fn, expr.right)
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
                IrBinaryOp.DIV -> {
                    recordFaultSite(expr.span, IrFaultKind.DIV_BY_ZERO.name)
                    when (lt) {
                        IrType.I32 -> "kotl_div_i32($l, $r, ${fid}u, ${ln}u)"
                        IrType.I64 -> "kotl_div_i64($l, $r, ${fid}u, ${ln}u)"
                        IrType.U32 -> "kotl_div_u32($l, $r, ${fid}u, ${ln}u)"
                        IrType.U64 -> "kotl_div_u64($l, $r, ${fid}u, ${ln}u)"
                        else -> error("Unexpected DIV type $lt")
                    }
                }
                IrBinaryOp.REM -> {
                    recordFaultSite(expr.span, IrFaultKind.DIV_BY_ZERO.name)
                    when (lt) {
                        IrType.I32 -> "kotl_rem_i32($l, $r, ${fid}u, ${ln}u)"
                        IrType.I64 -> "kotl_rem_i64($l, $r, ${fid}u, ${ln}u)"
                        IrType.U32 -> "kotl_rem_u32($l, $r, ${fid}u, ${ln}u)"
                        IrType.U64 -> "kotl_rem_u64($l, $r, ${fid}u, ${ln}u)"
                        else -> error("Unexpected REM type $lt")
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
                    IrType.I32 -> "(int32_t)(((uint32_t)$l) & ((uint32_t)$r))"
                    IrType.I64 -> "(int64_t)(((uint64_t)$l) & ((uint64_t)$r))"
                    IrType.U32 -> "($l & $r)"
                    IrType.U64 -> "($l & $r)"
                    IrType.BOOL -> "(($l) && ($r))"
                    else -> error("Unexpected BIT_AND type $lt")
                }
                IrBinaryOp.BIT_OR -> when (lt) {
                    IrType.I32 -> "(int32_t)(((uint32_t)$l) | ((uint32_t)$r))"
                    IrType.I64 -> "(int64_t)(((uint64_t)$l) | ((uint64_t)$r))"
                    IrType.U32 -> "($l | $r)"
                    IrType.U64 -> "($l | $r)"
                    IrType.BOOL -> "(($l) || ($r))"
                    else -> error("Unexpected BIT_OR type $lt")
                }
                IrBinaryOp.BIT_XOR -> when (lt) {
                    IrType.I32 -> "(int32_t)(((uint32_t)$l) ^ ((uint32_t)$r))"
                    IrType.I64 -> "(int64_t)(((uint64_t)$l) ^ ((uint64_t)$r))"
                    IrType.U32 -> "($l ^ $r)"
                    IrType.U64 -> "($l ^ $r)"
                    IrType.BOOL -> "(($l) != ($r))"
                    else -> error("Unexpected BIT_XOR type $lt")
                }
            }
        }

        private fun formatCastExpr(fn: IrFunction, expr: IrExpr.Cast): String {
            val v = formatAtom(fn, expr.operand)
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

        private fun formatAtom(fn: IrFunction, atom: IrAtom): String = when (atom) {
            is IrAtom.ConstI32,
            is IrAtom.ConstI64,
            is IrAtom.ConstU32,
            is IrAtom.ConstU64,
            is IrAtom.ConstBool,
            is IrAtom.ConstUnit,
            is IrAtom.ConstNull,
            is IrAtom.ConstStr,
            -> formatConstAtom(atom)
            is IrAtom.TempRef -> "t_${atom.tempId}"
            is IrAtom.ParamRef -> {
                val p = fn.params[atom.paramIndex]
                "p_${p.index}_${sanitizeIdent(p.name)}"
            }
            is IrAtom.LocalRef -> {
                val l = fn.locals[atom.localId]
                "lv_${l.id}_${sanitizeIdent(l.name)}"
            }
            is IrAtom.GlobalRef -> cSymByGlobalId.getValue(atom.globalId)
        }

        private fun formatStaticConstInit(atom: IrAtom): String = when (atom) {
            is IrAtom.ConstStr -> "{ kotl_str_lit_${atom.literalId}, INT32_C(${atom.byteLen}) }"
            is IrAtom.ConstNull -> if (atom.innerType === IrType.UNIT || atom.innerType === IrType.VOID) {
                "{ false }"
            } else {
                "{ false, ${defaultZeroLiteral(atom.innerType)} }"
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
                val optC = nullableCType(IrType.Nullable(atom.innerType))
                if (atom.innerType === IrType.UNIT || atom.innerType === IrType.VOID) {
                    "(($optC){ false })"
                } else {
                    "(($optC){ false, ${defaultZeroLiteral(atom.innerType)} })"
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
                if (def == null || def.fields.isEmpty()) "{ 0 }"
                else "{ ${def.fields.joinToString(", ") { defaultZeroLiteral(it.type) }} }"
            }
            is IrType.StructRef -> "NULL"
            is IrType.Nullable -> if (type.inner === IrType.UNIT || type.inner === IrType.VOID) {
                "{ false }"
            } else {
                "{ false, ${defaultZeroLiteral(type.inner)} }"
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
