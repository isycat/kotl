package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.CompiledIrResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBinaryOp
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrBlock
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFaultKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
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

        private val cSymByFnId = LinkedHashMap<String, String>()
        private val cSymByGlobalId = LinkedHashMap<String, String>()
        private val fileIdByPath = LinkedHashMap<String, Int>()
        private val sourceMapEntries = mutableListOf<SourceMapEntry>()
        private val faultSites = mutableListOf<FaultSiteRecord>()

        private val usesIntArray: Boolean = detectIntArrayUse()
        private val usedHelpers: Set<String> = detectUsedHelpers()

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
        }

        private fun collectFileIds() {
            val files = sortedSetOf<String>()
            for (g in module.globals) files += g.span.file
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

        private fun detectIntArrayUse(): Boolean = module.functions.any { fn ->
            fn.arraySlots.isNotEmpty() ||
                fn.params.any { it.type is IrType.IntArray } ||
                fn.locals.any { it.type is IrType.IntArray } ||
                fn.temps.any { it.type is IrType.IntArray }
        }

        private fun detectUsedHelpers(): Set<String> {
            val helpers = LinkedHashSet<String>()
            for (fn in module.functions) {
                for (blk in fn.blocks) {
                    for (stmt in blk.statements) {
                        when (stmt) {
                            is IrStmt.AllocIntArray -> if (stmt.length > 0) helpers += "kotl_zero_i32"
                            is IrStmt.ArraySet -> helpers += "kotl_i32_array_set"
                            is IrStmt.EvalTemp -> when (val e = stmt.expr) {
                                is IrExpr.ArrayGet -> helpers += "kotl_i32_array_get"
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

        private fun buildHeader(entryFn: IrFunction, entryCSymbol: String): String {
            val sb = StringBuilder(1024)
            sb.append("/* Generated by Kotl Phase 5 freestanding C11 backend (experimental prototype). */\n")
            sb.append("#ifndef ").append(headerGuard).append('\n')
            sb.append("#define ").append(headerGuard).append("\n\n")
            sb.append("#include <stdint.h>\n")
            sb.append("#include <stdbool.h>\n")
            sb.append("#include <stddef.h>\n\n")
            sb.append("enum {\n")
            sb.append("    KOTL_FAULT_DIV_BY_ZERO = 1,\n")
            sb.append("    KOTL_FAULT_INDEX_OUT_OF_BOUNDS = 2,\n")
            sb.append("    KOTL_FAULT_UNREACHABLE = 3\n")
            sb.append("};\n\n")
            sb.append("_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code);\n\n")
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
            emitLine("/* Generated by Kotl Phase 5 freestanding C11 backend (no-float=${module.noFloat}). */")
            emitLine("#include <stdint.h>")
            emitLine("#include <stdbool.h>")
            emitLine("#include <stddef.h>")
            if (options.emitHeader) {
                emitLine("#include \"$headerFileName\"")
            } else {
                emitLine("enum { KOTL_FAULT_DIV_BY_ZERO = 1, KOTL_FAULT_INDEX_OUT_OF_BOUNDS = 2, KOTL_FAULT_UNREACHABLE = 3 };")
                emitLine("_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code);")
                for (intr in module.intrinsics) {
                    emitLine("${formatIntrinsicDecl(intr)};")
                }
            }
            emitLine()

            emitHelpers()

            // Globals
            val hasAnyNonConstGlobalInit = module.globals.any { it.initFunctionId != null }
            if (module.globals.isNotEmpty()) {
                emitLine("/* Reachable globals */")
                for (g in module.globals) {
                    val cName = cSymByGlobalId.getValue(g.id)
                    // H5: If any global runs a non-constant initializer, defer mutable `var` constant
                    // initializations into `kotl_init_globals()` in topological source order so earlier
                    // initializers mutating later `var` globals match `:interpreter` exactly!
                    val deferToInitFn = hasAnyNonConstGlobalInit && g.isMutable && g.constantInit != null
                    val initStr = if (deferToInitFn) {
                        defaultZeroLiteral(g.type)
                    } else {
                        g.constantInit?.let { formatConstAtom(it) } ?: defaultZeroLiteral(g.type)
                    }
                    emitMappedLine("static ${cType(g.type)} $cName = $initStr;", g.span)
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

        private fun emitHelpers() {
            if (usedHelpers.isEmpty() && !usesIntArray) return
            emitLine("/* UB-free fixed-width helpers (strictly demand-emitted) */")
            if ("kotl_add_i32" in usedHelpers) emitLine("static inline int32_t kotl_add_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a + (uint32_t)b); }")
            if ("kotl_sub_i32" in usedHelpers) emitLine("static inline int32_t kotl_sub_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a - (uint32_t)b); }")
            if ("kotl_mul_i32" in usedHelpers) emitLine("static inline int32_t kotl_mul_i32(int32_t a, int32_t b) { return (int32_t)((uint32_t)a * (uint32_t)b); }")
            if ("kotl_neg_i32" in usedHelpers) emitLine("static inline int32_t kotl_neg_i32(int32_t a) { return (int32_t)(0u - (uint32_t)a); }")
            if ("kotl_add_i64" in usedHelpers) emitLine("static inline int64_t kotl_add_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a + (uint64_t)b); }")
            if ("kotl_sub_i64" in usedHelpers) emitLine("static inline int64_t kotl_sub_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a - (uint64_t)b); }")
            if ("kotl_mul_i64" in usedHelpers) emitLine("static inline int64_t kotl_mul_i64(int64_t a, int64_t b) { return (int64_t)((uint64_t)a * (uint64_t)b); }")
            if ("kotl_neg_i64" in usedHelpers) emitLine("static inline int64_t kotl_neg_i64(int64_t a) { return (int64_t)(0ull - (uint64_t)a); }")

            if ("kotl_div_i32" in usedHelpers) {
                emitLine("static inline int32_t kotl_div_i32(int32_t a, int32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT32_MIN && b == -1) { return INT32_MIN; }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_i32" in usedHelpers) {
                emitLine("static inline int32_t kotl_rem_i32(int32_t a, int32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT32_MIN && b == -1) { return 0; }")
                emitLine("    return a % b;")
                emitLine("}")
            }
            if ("kotl_div_i64" in usedHelpers) {
                emitLine("static inline int64_t kotl_div_i64(int64_t a, int64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT64_MIN && b == -1) { return INT64_MIN; }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_i64" in usedHelpers) {
                emitLine("static inline int64_t kotl_rem_i64(int64_t a, int64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    if (a == INT64_MIN && b == -1) { return 0; }")
                emitLine("    return a % b;")
                emitLine("}")
            }
            if ("kotl_div_u32" in usedHelpers) {
                emitLine("static inline uint32_t kotl_div_u32(uint32_t a, uint32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0u) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_u32" in usedHelpers) {
                emitLine("static inline uint32_t kotl_rem_u32(uint32_t a, uint32_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0u) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a % b;")
                emitLine("}")
            }
            if ("kotl_div_u64" in usedHelpers) {
                emitLine("static inline uint64_t kotl_div_u64(uint64_t a, uint64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0ull) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a / b;")
                emitLine("}")
            }
            if ("kotl_rem_u64" in usedHelpers) {
                emitLine("static inline uint64_t kotl_rem_u64(uint64_t a, uint64_t b, uint32_t fid, uint32_t ln) {")
                emitLine("    if (b == 0ull) { kotl_fault(fid, ln, KOTL_FAULT_DIV_BY_ZERO); }")
                emitLine("    return a % b;")
                emitLine("}")
            }

            if ("kotl_shl_i32" in usedHelpers) {
                emitLine("static inline int32_t kotl_shl_i32(int32_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    return (int32_t)(((uint32_t)a) << s);")
                emitLine("}")
            }
            if ("kotl_ushr_i32" in usedHelpers) {
                emitLine("static inline int32_t kotl_ushr_i32(int32_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    return (int32_t)(((uint32_t)a) >> s);")
                emitLine("}")
            }
            if ("kotl_shr_i32" in usedHelpers) {
                emitLine("static inline int32_t kotl_shr_i32(int32_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 31u;")
                emitLine("    uint32_t ua = (uint32_t)a;")
                emitLine("    if (s == 0u) { return a; }")
                emitLine("    if (a < 0) { return (int32_t)((ua >> s) | (~0u << (32u - s))); }")
                emitLine("    return (int32_t)(ua >> s);")
                emitLine("}")
            }
            if ("kotl_shl_i64" in usedHelpers) {
                emitLine("static inline int64_t kotl_shl_i64(int64_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    return (int64_t)(((uint64_t)a) << s);")
                emitLine("}")
            }
            if ("kotl_ushr_i64" in usedHelpers) {
                emitLine("static inline int64_t kotl_ushr_i64(int64_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    return (int64_t)(((uint64_t)a) >> s);")
                emitLine("}")
            }
            if ("kotl_shr_i64" in usedHelpers) {
                emitLine("static inline int64_t kotl_shr_i64(int64_t a, int32_t b) {")
                emitLine("    uint32_t s = ((uint32_t)b) & 63u;")
                emitLine("    uint64_t ua = (uint64_t)a;")
                emitLine("    if (s == 0u) { return a; }")
                emitLine("    if (a < 0) { return (int64_t)((ua >> s) | (~0ull << (64u - s))); }")
                emitLine("    return (int64_t)(ua >> s);")
                emitLine("}")
            }
            if ("kotl_shl_u32" in usedHelpers) emitLine("static inline uint32_t kotl_shl_u32(uint32_t a, int32_t b) { return a << (((uint32_t)b) & 31u); }")
            if ("kotl_shr_u32" in usedHelpers) emitLine("static inline uint32_t kotl_shr_u32(uint32_t a, int32_t b) { return a >> (((uint32_t)b) & 31u); }")
            if ("kotl_shl_u64" in usedHelpers) emitLine("static inline uint64_t kotl_shl_u64(uint64_t a, int32_t b) { return a << (((uint32_t)b) & 63u); }")
            if ("kotl_shr_u64" in usedHelpers) emitLine("static inline uint64_t kotl_shr_u64(uint64_t a, int32_t b) { return a >> (((uint32_t)b) & 63u); }")

            if (usesIntArray) {
                emitLine("typedef struct {")
                emitLine("    int32_t *data;")
                emitLine("    int32_t len;")
                emitLine("} kotl_i32_slice_t;")
                if ("kotl_zero_i32" in usedHelpers) {
                    emitLine("static inline void kotl_zero_i32(int32_t *dst, int32_t count) {")
                    emitLine("    volatile int32_t *p = dst;")
                    emitLine("    for (int32_t i = 0; i < count; ++i) { p[i] = 0; }")
                    emitLine("}")
                }
                if ("kotl_i32_array_get" in usedHelpers) {
                    emitLine("static inline int32_t kotl_i32_array_get(kotl_i32_slice_t arr, int32_t idx, uint32_t fid, uint32_t ln) {")
                    emitLine("    if (idx < 0 || idx >= arr.len) { kotl_fault(fid, ln, KOTL_FAULT_INDEX_OUT_OF_BOUNDS); }")
                    emitLine("    return arr.data[idx];")
                    emitLine("}")
                }
                if ("kotl_i32_array_set" in usedHelpers) {
                    emitLine("static inline void kotl_i32_array_set(kotl_i32_slice_t arr, int32_t idx, int32_t val, uint32_t fid, uint32_t ln) {")
                    emitLine("    if (idx < 0 || idx >= arr.len) { kotl_fault(fid, ln, KOTL_FAULT_INDEX_OUT_OF_BOUNDS); }")
                    emitLine("    arr.data[idx] = val;")
                    emitLine("}")
                }
            }
            emitLine()
        }

        private fun formatFunctionSignature(fn: IrFunction): String {
            val cName = cSymByFnId.getValue(fn.id)
            val ret = cType(fn.returnType)
            val params = if (fn.params.isEmpty()) {
                "void"
            } else {
                fn.params.joinToString(", ") { p ->
                    "${cType(p.type)} p_${p.index}_${sanitizeIdent(p.name)}"
                }
            }
            return "$ret $cName($params)"
        }

        private data class FunctionUsage(
            val usedParams: Set<Int>,
            val readLocals: Set<Int>,
            val writtenLocals: Set<Int>,
            val readTemps: Set<Int>,
            val writtenTemps: Set<Int>,
            val usedSlots: Set<Int>,
        )

        private fun analyzeUsage(fn: IrFunction): FunctionUsage {
            val usedParams = HashSet<Int>()
            val readLocals = HashSet<Int>()
            val writtenLocals = HashSet<Int>()
            val readTemps = HashSet<Int>()
            val writtenTemps = HashSet<Int>()
            val usedSlots = HashSet<Int>()

            fun scanRead(a: IrAtom?) {
                when (a) {
                    is IrAtom.ParamRef -> usedParams += a.paramIndex
                    is IrAtom.LocalRef -> readLocals += a.localId
                    is IrAtom.TempRef -> readTemps += a.tempId
                    else -> Unit
                }
            }

            for (blk in fn.blocks) {
                for (stmt in blk.statements) {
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
                        is IrStmt.Call -> stmt.args.forEach(::scanRead)
                        is IrStmt.IntrinsicCall -> stmt.args.forEach(::scanRead)
                    }
                }
                when (val t = blk.terminator) {
                    is IrTerminator.Branch -> scanRead(t.condition)
                    is IrTerminator.Return -> scanRead(t.value)
                    is IrTerminator.Goto, is IrTerminator.Fault -> Unit
                }
            }
            // Only treat Call/IntrinsicCall destTempId as written if it is actually read!
            for (blk in fn.blocks) {
                for (stmt in blk.statements) {
                    if (stmt is IrStmt.Call && stmt.destTempId != null && stmt.destTempId in readTemps) {
                        writtenTemps += stmt.destTempId!!
                    }
                    if (stmt is IrStmt.IntrinsicCall && stmt.destTempId != null && stmt.destTempId in readTemps) {
                        writtenTemps += stmt.destTempId!!
                    }
                }
            }
            return FunctionUsage(usedParams, readLocals, writtenLocals, readTemps, writtenTemps, usedSlots)
        }

        private fun emitFunction(fn: IrFunction, isStatic: Boolean) {
            val qual = if (isStatic) "static " else ""
            emitMappedLine("$qual${formatFunctionSignature(fn)} {", fn.span)

            // H1: Analyze exact variable/temp/slot usage so zero unused or unused-but-set warnings occur under -Werror.
            val usage = analyzeUsage(fn)
            for (p in fn.params) {
                if (p.index !in usage.usedParams) {
                    emitLine("    (void)p_${p.index}_${sanitizeIdent(p.name)};")
                }
            }

            // Declare only referenced static frame backing buffers (skipping zero-length arrays for ISO C11).
            for (slot in fn.arraySlots) {
                if (slot.length > 0 && slot.slotId in usage.usedSlots) {
                    emitLine("    int32_t arr_${slot.slotId}[${slot.length}];")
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

            // Only emit labels for blocks actually targeted by a `goto` (zero -Wunused-label warnings!).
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
                // L2: Sanitize block label so no `*/`, `\r`, or `\n` can ever escape the C comment.
                val safeLabel = sanitizeIdent(blk.label)
                emitLine("bb_${blk.id}: ; /* $safeLabel */")
            }
            for (stmt in blk.statements) {
                emitStmt(fn, stmt, usage)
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

        private fun emitStmt(fn: IrFunction, stmt: IrStmt, usage: FunctionUsage) {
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
                    if (stmt.length > 0) {
                        emitMappedLine("    kotl_zero_i32(arr_${stmt.slotId}, INT32_C(${stmt.length}));", stmt.span)
                        emitMappedLine("    t_${stmt.destTempId} = (kotl_i32_slice_t){ arr_${stmt.slotId}, INT32_C(${stmt.length}) };$silence", stmt.span)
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
                is IrStmt.Call -> {
                    val calleeSym = cSymByFnId.getValue(stmt.targetFunctionId)
                    val args = stmt.args.joinToString(", ") { formatAtom(fn, it) }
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
                IrBinaryOp.EQ -> "($l == $r)"
                IrBinaryOp.NE -> "($l != $r)"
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
            else -> error("Not a constant atom: $atom")
        }

        private fun cType(type: IrType): String = when (type) {
            IrType.I32 -> "int32_t"
            IrType.I64 -> "int64_t"
            IrType.U32 -> "uint32_t"
            IrType.U64 -> "uint64_t"
            IrType.BOOL -> "bool"
            IrType.UNIT, IrType.VOID -> "void"
            is IrType.IntArray -> "kotl_i32_slice_t"
        }

        private fun defaultZeroLiteral(type: IrType): String = when (type) {
            IrType.I32 -> "INT32_C(0)"
            IrType.I64 -> "INT64_C(0)"
            IrType.U32 -> "UINT32_C(0)"
            IrType.U64 -> "UINT64_C(0)"
            IrType.BOOL -> "false"
            is IrType.IntArray -> "{ NULL, INT32_C(0) }"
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
