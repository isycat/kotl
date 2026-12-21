package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrAtom
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrCallerSlotReturn
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrExpr
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFunction
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrGlobal
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStructDef
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Canonical Phase 6 storage and memory verification diagnostic codes (`KOTL-XMM-*`).
 *
 * Every diagnostic emitted by the storage analyzer, alias/effect engine, independent plan
 * validator, and post-link evidence verifier MUST use a code from this namespace.
 */
object StorageDiagnosticCodes {
    const val OPAQUE_OR_UNRESOLVED_CALL = "KOTL-XMM-001"
    const val UNMODELED_NATIVE_BINDING = "KOTL-XMM-002"
    const val UNPROVEN_RECURSION = "KOTL-XMM-003"
    const val ESCAPING_STORAGE_REFERENCE = "KOTL-XMM-004"
    const val UNBOUNDED_ALLOCATION = "KOTL-XMM-005"
    const val OVERWRITTEN_CALLBACK_RETENTION = "KOTL-XMM-006"
    const val CROSS_LIFETIME_REFERENCE_CYCLE = "KOTL-XMM-007"
    const val FORGOTTEN_REPLACEABLE_SLOT = "KOTL-XMM-008"
    const val NESTED_UNBOUNDED_PAYLOAD = "KOTL-XMM-009"
    const val STORAGE_ARITHMETIC_OVERFLOW = "KOTL-XMM-010"
    const val ANALYSIS_LIMIT_EXCEEDED = "KOTL-XMM-011"
    const val STORAGE_CAPACITY_EXCEEDED = "KOTL-XMM-012"
    const val ALIAS_OR_RETENTION_CONTRACT_VIOLATION = "KOTL-XMM-013"
    const val STRING_OUTPUT_CAPACITY_EXCEEDED = "KOTL-XMM-014"

    // Independent plan validator codes (6C)
    const val PLAN_FINGERPRINT_MISMATCH = "KOTL-XMM-020"
    const val IR_FINGERPRINT_MISMATCH = "KOTL-XMM-021"
    const val PROFILE_OR_CONTRACTS_MISMATCH = "KOTL-XMM-022"
    const val COMPILER_FLAGS_MISMATCH = "KOTL-XMM-023"
    const val INVALID_OR_OVERLAPPING_SLOT = "KOTL-XMM-024"
    const val VALIDATOR_OBLIGATION_VIOLATION = "KOTL-XMM-025"

    // Post-link ELF / stack / linker map verifier codes (6C)
    const val POST_LINK_STALE_PLAN = "KOTL-XMM-030"
    const val POST_LINK_MISSING_STACK_EVIDENCE = "KOTL-XMM-031"
    const val POST_LINK_ELF_OR_SYMBOL_VIOLATION = "KOTL-XMM-032"
    const val POST_LINK_STACK_BUDGET_EXCEEDED = "KOTL-XMM-033"
    const val POST_LINK_REGION_OR_ALIGNMENT_VIOLATION = "KOTL-XMM-034"

    // XMM explicitness policy & IR-level lifetime/borrow verification codes (Layer 2)
    const val EXPLICIT_SURRENDER_REQUIRED = "KOTL-XMM-101"
    const val EXPLICIT_RECLAIM_REQUIRED = "KOTL-XMM-102"
    const val EXPLICIT_BORROW_REQUIRED = "KOTL-XMM-103"
    const val RECLAIM_SCOPE_ESCAPE = "KOTL-XMM-201"
    const val BORROW_SCOPE_ESCAPE = "KOTL-XMM-202"
    const val SURRENDER_OF_BORROWED = "KOTL-XMM-203"
    const val INVALIDATION_OF_BORROWED = "KOTL-XMM-204"
    const val USE_AFTER_SURRENDER = "KOTL-XMM-206"
    const val SURRENDER_WITH_LIVE_ALIAS = "KOTL-XMM-207"
}

/**
 * Structured Phase 6 storage verification diagnostic (`KOTL-XMM-*`) preserving counterexample
 * origin, retention chain, call path, and actionable remediation guidance.
 */
data class StorageDiagnostic(
    val code: String,
    val span: SourceSpan?,
    val summary: String,
    val originDetail: String? = null,
    val retentionDetail: String? = null,
    val callPath: List<String> = emptyList(),
    val remediationHint: String? = null,
    val siteId: String? = null,
) {
    init {
        require(code.startsWith("KOTL-XMM-")) {
            "All Phase 6 storage diagnostics must use the KOTL-XMM-* namespace, got '$code'"
        }
    }

    /**
     * Renders the diagnostic in the design specification counterexample format:
     * ```text
     * KOTL-XMM-004  readings.kt:17  pending.add(frame)
     *   frame comes from ByteArray(128) at readings.kt:14
     *   pending survives the next iteration through Controller.pending
     *   call path: main -> poll -> enqueue
     *   Use a bounded array with an explicit full case, or consume the frame before the next poll.
     * ```
     */
    fun format(): String {
        val sb = StringBuilder(256)
        val loc = span?.let { "${it.file}:${it.line}" } ?: "<ir>"
        sb.append(code).append("  ").append(loc).append("  ").append(summary)
        if (!originDetail.isNullOrBlank()) {
            sb.append("\n  ").append(originDetail)
        }
        if (!retentionDetail.isNullOrBlank()) {
            sb.append("\n  ").append(retentionDetail)
        }
        if (callPath.isNotEmpty()) {
            sb.append("\n  call path: ").append(callPath.joinToString(" -> "))
        }
        if (!remediationHint.isNullOrBlank()) {
            sb.append("\n  ").append(remediationHint)
        }
        return sb.toString()
    }

    override fun toString(): String = format()
}

class StorageOverflowException(
    val diagnostic: StorageDiagnostic,
) : RuntimeException(diagnostic.format())

class StorageVerificationException(
    val diagnostics: List<StorageDiagnostic>,
) : RuntimeException(
    "Kotl storage verification failed with ${diagnostics.size} error(s):\n" +
        diagnostics.joinToString("\n\n") { it.format() }
)

/**
 * Overflow-safe checked `Long` arithmetic for storage sizes, element strides, offsets, and
 * alignment rounding. Any overflow or invalid non-power-of-two alignment fails closed with
 * `KOTL-XMM-010`.
 */
object StorageMath {

    fun checkedAdd(a: Long, b: Long, span: SourceSpan? = null, context: String = "storage size"): Long {
        if (a < 0L || b < 0L) {
            throw StorageOverflowException(
                StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
                    span = span,
                    summary = "Negative operand in $context addition ($a + $b)",
                    remediationHint = "Ensure all storage counts, offsets, and payload sizes are non-negative.",
                )
            )
        }
        if (a > Long.MAX_VALUE - b) {
            throw StorageOverflowException(
                StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
                    span = span,
                    summary = "Checked Long overflow in $context addition ($a + $b)",
                    remediationHint = "Reduce element count or nested payload size to fit within bounded 64-bit byte arithmetic.",
                )
            )
        }
        return a + b
    }

    fun checkedMul(a: Long, b: Long, span: SourceSpan? = null, context: String = "storage size"): Long {
        if (a < 0L || b < 0L) {
            throw StorageOverflowException(
                StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
                    span = span,
                    summary = "Negative operand in $context multiplication ($a * $b)",
                    remediationHint = "Ensure element count and element byte stride are non-negative.",
                )
            )
        }
        if (a == 0L || b == 0L) return 0L
        if (a > Long.MAX_VALUE / b) {
            throw StorageOverflowException(
                StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
                    span = span,
                    summary = "Checked Long overflow in $context multiplication ($a * $b)",
                    remediationHint = "Bound array/container element count and per-element payload bytes so total size cannot overflow.",
                )
            )
        }
        return a * b
    }

    fun isPowerOfTwo(value: Long): Boolean = value > 0L && (value and (value - 1L)) == 0L

    fun checkedAlignUp(
        value: Long,
        alignment: Long,
        span: SourceSpan? = null,
        context: String = "storage alignment",
    ): Long {
        if (value < 0L || !isPowerOfTwo(alignment)) {
            throw StorageOverflowException(
                StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
                    span = span,
                    summary = "Invalid alignment parameters in $context (value=$value, alignment=$alignment)",
                    remediationHint = "Alignment must be a positive power of two and value must be non-negative.",
                )
            )
        }
        val mask = alignment - 1L
        val sum = checkedAdd(value, mask, span, context)
        return sum and mask.inv()
    }
}

/**
 * Storage lifetime/placement scopes admitted by the Phase 6 strict profile.
 */
enum class StorageScopeKind {
    LOCAL_FRAME,
    CALLER_SLOT,
    ENCLOSED_OBJECT,
    STATIC_STARTUP,
    ITERATION_SCRATCH,
}

/**
 * Logical storage regions planned before lowering/linking.
 */
enum class StorageRegionKind {
    STATIC_DATA,
    LOCAL_FRAME,
    ITERATION_SCRATCH,
    CALLER_SLOT,
    ENCLOSED_STORAGE,
}

/**
 * Three explicit, separately tracked Phase 6 verification obligations (design spec §8).
 */
data class SafeAccessObligation(
    val siteId: String,
    val satisfied: Boolean,
    val evidence: String,
    val violationCode: String? = null,
)

data class ReclamationObligation(
    val siteId: String,
    val satisfied: Boolean,
    val reclamationKind: String,
    val evidence: String,
    val violationCode: String? = null,
)

data class CapacityObligation(
    val siteId: String,
    val region: StorageRegionKind,
    val requiredBytes: Long,
    val budgetBytes: Long,
    val satisfied: Boolean,
    val evidence: String,
    val violationCode: String? = null,
)

data class SiteObligations(
    val safeAccess: SafeAccessObligation,
    val reclamation: ReclamationObligation,
    val capacity: CapacityObligation,
) {
    val allSatisfied: Boolean
        get() = safeAccess.satisfied && reclamation.satisfied && capacity.satisfied
}

/**
 * Provenance and checked byte accounting for a single allocation origin.
 */
data class AllocationOrigin(
    val siteId: String,
    val functionId: String,
    val blockId: Int?,
    val stmtIndex: Int?,
    val span: SourceSpan,
    val scope: StorageScopeKind,
    val elementCount: Long,
    val elementSizeBytes: Long,
    val headerBytes: Long = 0L,
    val transitivePayloadBytes: Long = 0L,
    val alignmentBytes: Long = 4L,
    val totalBytes: Long,
    val zeroInitializedOnReuse: Boolean = false,
    val inFunctionFrame: Boolean = true,
    val description: String = "",
)

/**
 * Parameter ownership/access mode declared in a [StorageBindingContract].
 */
enum class ParamAccessMode {
    READ,
    WRITE,
    RETAIN,
    PINNED_DMA,
}

/**
 * Versioned storage & effect contract for a native or board binding.
 *
 * Unknown, unmodeled (`modeled = false`), or unbounded native heap allocating
 * (`allocatesNativeHeap = true` without an explicit bound or forbidden under strict mode)
 * bindings MUST fail closed with `KOTL-XMM-002`.
 */
data class StorageBindingContract(
    val bindingId: String,
    val contractVersion: Int = 1,
    val cSymbol: String,
    val paramModes: List<ParamAccessMode>,
    val retainedParamIndices: Set<Int> = emptySet(),
    val maxPendingOperations: Int = 0,
    val requiresCompletionProof: Boolean = false,
    val allocatesNativeHeap: Boolean = false,
    val modeled: Boolean = true,
    val stackBytes: Long = 0L,
    val reentrant: Boolean = false,
    val mayFault: Boolean = false,
    val outputMaxBytes: Long? = null,
    val description: String = "",
) {
    init {
        require(contractVersion >= 1) { "contractVersion must be >= 1 for '$bindingId'" }
        require(maxPendingOperations >= 0) { "maxPendingOperations must be >= 0 for '$bindingId'" }
        require(stackBytes >= 0L) { "stackBytes must be >= 0 for '$bindingId'" }
        require(retainedParamIndices.all { it in paramModes.indices }) {
            "retainedParamIndices $retainedParamIndices out of range for paramModes size ${paramModes.size} on '$bindingId'"
        }
    }
}

/**
 * Reviewed versioned contracts for all standard RP2040/host intrinsics.
 */
object StandardStorageContracts {

    val GPIO_INIT = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.GPIO_INIT.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.GPIO_INIT.cSymbol,
        paramModes = listOf(ParamAccessMode.READ, ParamAccessMode.READ),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        description = "Synchronous GPIO direction setup; no retained references or heap allocation.",
    )
    val GPIO_SET = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.GPIO_SET.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.GPIO_SET.cSymbol,
        paramModes = listOf(ParamAccessMode.READ, ParamAccessMode.READ),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        description = "Synchronous GPIO write; no retained references or heap allocation.",
    )
    val GPIO_GET = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.GPIO_GET.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.GPIO_GET.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 1L,
        description = "Synchronous GPIO read; returns scalar Boolean.",
    )
    val ADC_READ = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.ADC_READ.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.ADC_READ.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        stackBytes = 24L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 4L,
        description = "Synchronous 12-bit ADC sample read; returns scalar Int.",
    )
    val READ_ADC = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.READ_ADC.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.READ_ADC.cSymbol,
        paramModes = emptyList(),
        stackBytes = 24L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 4L,
        description = "Synchronous 12-bit RP2040 ADC channel-0 sample read; returns scalar Int.",
    )
    val WRITE_LED = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.WRITE_LED.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.WRITE_LED.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        description = "Synchronous RP2040 onboard LED (GPIO 25) write; no retained references.",
    )
    val WRITE_LOG = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.WRITE_LOG.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.WRITE_LOG.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        stackBytes = 32L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 64L,
        description = "Synchronous bounded UTF-8 log output; rejects strings exceeding outputMaxBytes (KOTL-XMM-014).",
    )
    val DMA_SEND_STRING = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.DMA_SEND_STRING.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.DMA_SEND_STRING.cSymbol,
        paramModes = listOf(ParamAccessMode.PINNED_DMA),
        retainedParamIndices = setOf(0),
        maxPendingOperations = 1,
        requiresCompletionProof = true,
        stackBytes = 24L,
        reentrant = false,
        mayFault = false,
        description = "Asynchronous DMA string transmit retaining pointer; rejects local formatted string buffers (KOTL-XMM-004/013).",
    )
    val SLEEP_MS = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.SLEEP_MS.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.SLEEP_MS.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        description = "Synchronous busy/timer sleep; no retained references.",
    )
    val TICKS_MS = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.TICKS_MS.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.TICKS_MS.cSymbol,
        paramModes = emptyList(),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 4L,
        description = "Synchronous monotonic timer read; returns scalar Int.",
    )
    val WATCHDOG_ENABLE = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.WATCHDOG_ENABLE.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.WATCHDOG_ENABLE.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        stackBytes = 16L,
        reentrant = false,
        mayFault = true,
        description = "Arm hardware watchdog timer; no retained references or heap allocation.",
    )
    val WATCHDOG_FEED = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.WATCHDOG_FEED.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.WATCHDOG_FEED.cSymbol,
        paramModes = emptyList(),
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        description = "Feed/reset hardware watchdog timer; no retained references or heap allocation.",
    )
    val TRACE_EVENT = StorageBindingContract(
        bindingId = StandardBoardIntrinsics.TRACE_EVENT.id,
        contractVersion = 1,
        cSymbol = StandardBoardIntrinsics.TRACE_EVENT.cSymbol,
        paramModes = listOf(ParamAccessMode.READ, ParamAccessMode.READ),
        stackBytes = 32L,
        reentrant = false,
        mayFault = false,
        description = "Deterministic host trace event sink; scalar arguments only.",
    )

    val ALL: Map<String, StorageBindingContract> = linkedMapOf(
        GPIO_INIT.bindingId to GPIO_INIT,
        GPIO_SET.bindingId to GPIO_SET,
        GPIO_GET.bindingId to GPIO_GET,
        ADC_READ.bindingId to ADC_READ,
        READ_ADC.bindingId to READ_ADC,
        WRITE_LED.bindingId to WRITE_LED,
        WRITE_LOG.bindingId to WRITE_LOG,
        DMA_SEND_STRING.bindingId to DMA_SEND_STRING,
        SLEEP_MS.bindingId to SLEEP_MS,
        TICKS_MS.bindingId to TICKS_MS,
        WATCHDOG_ENABLE.bindingId to WATCHDOG_ENABLE,
        WATCHDOG_FEED.bindingId to WATCHDOG_FEED,
        TRACE_EVENT.bindingId to TRACE_EVENT,
    )

    val RP2040_CORE: Map<String, StorageBindingContract> = linkedMapOf(
        GPIO_INIT.bindingId to GPIO_INIT,
        GPIO_SET.bindingId to GPIO_SET,
        GPIO_GET.bindingId to GPIO_GET,
        ADC_READ.bindingId to ADC_READ,
        READ_ADC.bindingId to READ_ADC,
        WRITE_LED.bindingId to WRITE_LED,
        WRITE_LOG.bindingId to WRITE_LOG,
        SLEEP_MS.bindingId to SLEEP_MS,
        TICKS_MS.bindingId to TICKS_MS,
        WATCHDOG_ENABLE.bindingId to WATCHDOG_ENABLE,
        WATCHDOG_FEED.bindingId to WATCHDOG_FEED,
    )
}

/**
 * Target ABI & budget configuration for storage planning and validation.
 */
data class StorageBudgetConfig(
    val maxStaticRamBytes: Long = 264L * 1024L,
    val maxScratchBytes: Long = 64L * 1024L,
    val maxStackBytes: Long = 8L * 1024L,
    val maxTotalRamBytes: Long = 264L * 1024L,
    val maxStaticArrayLength: Int = 16_384,
    val maxContextsPerFunction: Int = 16,
    val maxFixpointIterations: Int = 64,
    val targetProfileId: String = "rp2040-pico-ilp32",
    val pointerSizeBytes: Long = 4L,
    val pointerAlignmentBytes: Long = 4L,
    val compilerFlags: List<String> = emptyList(),
    val memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
) {
    init {
        require(maxStaticRamBytes >= 0L) { "maxStaticRamBytes must be >= 0" }
        require(maxScratchBytes >= 0L) { "maxScratchBytes must be >= 0" }
        require(maxStackBytes >= 0L) { "maxStackBytes must be >= 0" }
        require(maxTotalRamBytes >= 0L) { "maxTotalRamBytes must be >= 0" }
        require(maxStaticArrayLength >= 0) { "maxStaticArrayLength must be >= 0" }
        require(maxContextsPerFunction >= 1) { "maxContextsPerFunction must be >= 1" }
        require(maxFixpointIterations >= 1) { "maxFixpointIterations must be >= 1" }
        require(StorageMath.isPowerOfTwo(pointerAlignmentBytes)) {
            "pointerAlignmentBytes must be a power of two"
        }
    }
}

data class AbiTypeLayout(
    val sizeBytes: Long,
    val alignmentBytes: Long,
)

object StorageAbi {
    fun layoutOf(
        type: IrType,
        pointerSizeBytes: Long = 4L,
        pointerAlignmentBytes: Long = 4L,
        structById: Map<String, IrStructDef> = emptyMap(),
    ): AbiTypeLayout = layoutOfInternal(type, pointerSizeBytes, pointerAlignmentBytes, structById, emptySet())

    private fun layoutOfInternal(
        type: IrType,
        pointerSizeBytes: Long,
        pointerAlignmentBytes: Long,
        structById: Map<String, IrStructDef>,
        visitingStructs: Set<String>,
    ): AbiTypeLayout = when (type) {
        IrType.I32, IrType.U32 -> AbiTypeLayout(4L, 4L)
        IrType.I64, IrType.U64 -> AbiTypeLayout(8L, 8L)
        IrType.BOOL -> AbiTypeLayout(1L, 1L)
        IrType.UNIT, IrType.VOID -> AbiTypeLayout(0L, 1L)
        is IrType.IntArray -> {
            // `kotl_i32_slice_t { int32_t *data; int32_t len; }`
            val align = maxOf(pointerAlignmentBytes, 4L)
            val rawSize = StorageMath.checkedAdd(pointerSizeBytes, 4L, null, "IntArray slice header")
            AbiTypeLayout(
                sizeBytes = StorageMath.checkedAlignUp(rawSize, align, null, "IntArray slice header"),
                alignmentBytes = align,
            )
        }
        is IrType.StrView -> {
            // `kotl_str_view_t { const uint8_t *data; int32_t byte_len; }`
            val align = maxOf(pointerAlignmentBytes, 4L)
            val rawSize = StorageMath.checkedAdd(pointerSizeBytes, 4L, null, "StrView header")
            AbiTypeLayout(
                sizeBytes = StorageMath.checkedAlignUp(rawSize, align, null, "StrView header"),
                alignmentBytes = align,
            )
        }
        is IrType.StructRef, is IrType.MutCell -> AbiTypeLayout(pointerSizeBytes, pointerAlignmentBytes)
        is IrType.StructVal -> {
            val def = structById[type.structId]
            if (def == null || def.fields.isEmpty() || type.structId in visitingStructs) {
                AbiTypeLayout(1L, 1L)
            } else {
                val nextVisit = visitingStructs + type.structId
                var cursor = 0L
                var maxAlign = 1L
                for (f in def.fields) {
                    val fl = layoutOfInternal(f.type, pointerSizeBytes, pointerAlignmentBytes, structById, nextVisit)
                    if (fl.sizeBytes > 0L) {
                        cursor = StorageMath.checkedAlignUp(cursor, fl.alignmentBytes, f.span, "struct '${def.kotlinName}' field '${f.name}'")
                        cursor = StorageMath.checkedAdd(cursor, fl.sizeBytes, f.span, "struct '${def.kotlinName}' field '${f.name}'")
                        maxAlign = maxOf(maxAlign, fl.alignmentBytes)
                    }
                }
                if (cursor == 0L) {
                    AbiTypeLayout(1L, 1L)
                } else {
                    AbiTypeLayout(
                        sizeBytes = StorageMath.checkedAlignUp(cursor, maxAlign, def.span, "struct '${def.kotlinName}' tail padding"),
                        alignmentBytes = maxAlign,
                    )
                }
            }
        }
        is IrType.Nullable -> {
            if (type.inner is IrType.StructRef) {
                // Null-pointer niche: `kotl_struct_N_t *` with NULL representing Kotlin null.
                AbiTypeLayout(pointerSizeBytes, pointerAlignmentBytes)
            } else {
                // `struct { bool has_value; T value; }`
                val innerLay = layoutOfInternal(type.inner, pointerSizeBytes, pointerAlignmentBytes, structById, visitingStructs)
                if (innerLay.sizeBytes == 0L) {
                    AbiTypeLayout(1L, 1L)
                } else {
                    val align = maxOf(1L, innerLay.alignmentBytes)
                    val valOffset = StorageMath.checkedAlignUp(1L, align, null, "Nullable value offset")
                    val rawSize = StorageMath.checkedAdd(valOffset, innerLay.sizeBytes, null, "Nullable size")
                    AbiTypeLayout(
                        sizeBytes = StorageMath.checkedAlignUp(rawSize, align, null, "Nullable tail padding"),
                        alignmentBytes = align,
                    )
                }
            }
        }
    }
}

data class PlannedRegion(
    val name: String,
    val kind: StorageRegionKind,
    val ownerFunctionId: String?,
    val sizeBytes: Long,
    val alignmentBytes: Long,
    val capacityLimitBytes: Long,
    val inFunctionFrame: Boolean,
)

data class PlannedAllocation(
    val siteId: String,
    val scope: StorageScopeKind,
    val region: String,
    val regionKind: StorageRegionKind,
    val offsetBytes: Long,
    val sizeBytes: Long,
    val alignmentBytes: Long,
    val liveStartPoint: Int,
    val liveEndPoint: Int,
    val reusableSlotGroup: String?,
    val ownerFunctionId: String,
    val span: SourceSpan,
    val zeroInitializedOnReuse: Boolean = false,
    val inFunctionFrame: Boolean = true,
)

data class CallGraphEdge(
    val callerId: String,
    val calleeId: String,
    val isIntrinsic: Boolean,
    val callSiteSpan: SourceSpan,
    val inLoop: Boolean,
)

/**
 * Context-sensitive function storage summary produced by fixed-point analysis.
 */
data class FunctionStorageSummary(
    val functionId: String,
    val kotlinName: String,
    val contextCount: Int,
    val returnAliasOrigins: Set<String>,
    val retainedParamIndices: Set<Int>,
    val writtenLocations: Set<String>,
    val capturedCells: Set<String>,
    val allocationSiteIds: List<String>,
    val callbackMultiplicity: Map<String, Int>,
    val acquiredResources: Set<String>,
    val releasedResources: Set<String>,
    val ownFrameBytes: Long,
    val peakScratchBytes: Long,
    val transitiveFrameBytes: Long,
    val outputMaxBytes: Long?,
    val hasFailureEdges: Boolean,
    val usesCallerResultSlot: Boolean,
)

/**
 * Per-site storage audit record emitted for human and YAML reporting.
 */
data class StorageSiteReport(
    val origin: AllocationOrigin,
    val planned: PlannedAllocation?,
    val obligations: SiteObligations,
    val note: String = "",
)

/**
 * Immutable, cryptographically fingerprinted Phase 6 storage plan.
 *
 * Any modification to allocations, offsets, sizes, IR, target profile, binding contracts, or
 * compiler flags breaks [planFingerprintSha256] or one of the four bound input fingerprints and
 * fails closed in [StoragePlanValidator] and `PostLinkEvidenceVerifier`.
 */
data class StoragePlan(
    val planVersion: Int = 1,
    val irFingerprintSha256: String,
    val targetProfileSha256: String,
    val compilerFlagsFingerprint: String,
    val contractsFingerprint: String,
    val regions: List<PlannedRegion>,
    val allocations: List<PlannedAllocation>,
    val functionSummaries: Map<String, FunctionStorageSummary>,
    val callGraphEdges: List<CallGraphEdge>,
    val peakStaticBytes: Long,
    val peakScratchBytes: Long,
    val maxEstimatedIrFrameBytes: Long,
    val obligationsVerified: Boolean,
    val planFingerprintSha256: String,
)

data class StorageAnalysisResult(
    val passed: Boolean,
    val plan: StoragePlan?,
    val siteReports: List<StorageSiteReport>,
    val diagnostics: List<StorageDiagnostic>,
) {
    fun requirePassed(): StoragePlan {
        if (!passed || plan == null || diagnostics.isNotEmpty()) {
            throw StorageVerificationException(
                diagnostics.ifEmpty {
                    listOf(
                        StorageDiagnostic(
                            code = StorageDiagnosticCodes.VALIDATOR_OBLIGATION_VIOLATION,
                            span = null,
                            summary = "Storage verification did not produce a verified plan",
                        )
                    )
                }
            )
        }
        return plan
    }
}

/**
 * Injective, length-prefixed binary SHA-256 encoder guaranteeing zero delimiter collisions
 * across arbitrary string, null, span, and collection fields.
 */
class CanonicalHashBuilder(domainTag: String) {
    private val md: MessageDigest = MessageDigest.getInstance("SHA-256")
    private val buf = ByteArray(4096)
    private var pos = 0

    init {
        writeString(domainTag)
    }

    private fun flush() {
        if (pos > 0) {
            md.update(buf, 0, pos)
            pos = 0
        }
    }

    private fun ensure(n: Int) {
        if (pos + n > buf.size) {
            flush()
        }
    }

    fun writeByte(b: Int) {
        ensure(1)
        buf[pos++] = b.toByte()
    }

    fun writeBool(v: Boolean) {
        writeByte(if (v) 1 else 0)
    }

    fun writeInt(v: Int) {
        ensure(4)
        buf[pos++] = (v ushr 24).toByte()
        buf[pos++] = (v ushr 16).toByte()
        buf[pos++] = (v ushr 8).toByte()
        buf[pos++] = v.toByte()
    }

    fun writeLong(v: Long) {
        ensure(8)
        buf[pos++] = (v ushr 56).toByte()
        buf[pos++] = (v ushr 48).toByte()
        buf[pos++] = (v ushr 40).toByte()
        buf[pos++] = (v ushr 32).toByte()
        buf[pos++] = (v ushr 24).toByte()
        buf[pos++] = (v ushr 16).toByte()
        buf[pos++] = (v ushr 8).toByte()
        buf[pos++] = v.toByte()
    }

    fun writeBytes(bytes: ByteArray, offset: Int = 0, len: Int = bytes.size) {
        if (len <= 0) return
        if (len >= buf.size) {
            flush()
            md.update(bytes, offset, len)
            return
        }
        ensure(len)
        System.arraycopy(bytes, offset, buf, pos, len)
        pos += len
    }

    fun writeNullableLong(v: Long?) {
        if (v == null) {
            writeByte(0)
        } else {
            writeByte(1)
            writeLong(v)
        }
    }

    fun writeNullableInt(v: Int?) {
        if (v == null) {
            writeByte(0)
        } else {
            writeByte(1)
            writeInt(v)
        }
    }

    fun writeString(s: String) {
        val len = s.length
        var isAscii = true
        for (i in 0 until len) {
            if (s[i].code >= 0x80) {
                isAscii = false
                break
            }
        }
        if (isAscii) {
            writeInt(len)
            var i = 0
            while (i < len) {
                val space = buf.size - pos
                if (space == 0) {
                    flush()
                    continue
                }
                val chunk = minOf(len - i, space)
                for (k in 0 until chunk) {
                    buf[pos++] = s[i + k].code.toByte()
                }
                i += chunk
            }
        } else {
            val bytes = s.toByteArray(StandardCharsets.UTF_8)
            writeInt(bytes.size)
            writeBytes(bytes)
        }
    }

    fun writeNullableString(s: String?) {
        if (s == null) {
            writeByte(0)
        } else {
            writeByte(1)
            writeString(s)
        }
    }

    fun writeSpan(span: SourceSpan?) {
        if (span == null) {
            writeByte(0)
        } else {
            writeByte(1)
            writeString(span.file)
            writeInt(span.line)
            writeInt(span.col)
            writeInt(span.startOffset)
            writeInt(span.endOffset)
        }
    }

    fun writeStringList(list: List<String>) {
        writeInt(list.size)
        for (item in list) writeString(item)
    }

    fun digestHex(): String {
        flush()
        val digest = md.digest()
        val hex = CharArray(digest.size * 2)
        val chars = "0123456789abcdef"
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            hex[i * 2] = chars[b ushr 4]
            hex[i * 2 + 1] = chars[b and 0x0F]
        }
        return String(hex)
    }
}

/**
 * Deterministic canonical SHA-256 fingerprinting over IR, target profile, flags, binding contracts,
 * and complete [StoragePlan] contents using injective length-prefixed binary framing.
 */
object StorageFingerprints {

    fun sha256Hex(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(text.toByteArray(StandardCharsets.UTF_8))
        val hex = CharArray(digest.size * 2)
        val chars = "0123456789abcdef"
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            hex[i * 2] = chars[b ushr 4]
            hex[i * 2 + 1] = chars[b and 0x0F]
        }
        return String(hex)
    }

    fun compilerFlagsFingerprint(flags: List<String>): String {
        val h = CanonicalHashBuilder("kotl.flags.v2")
        h.writeStringList(flags)
        return h.digestHex()
    }

    fun targetProfileSha256(budgets: StorageBudgetConfig): String {
        val h = CanonicalHashBuilder("kotl.profile.v2")
        h.writeString(budgets.targetProfileId)
        h.writeLong(budgets.pointerSizeBytes)
        h.writeLong(budgets.pointerAlignmentBytes)
        h.writeLong(budgets.maxStaticRamBytes)
        h.writeLong(budgets.maxScratchBytes)
        h.writeLong(budgets.maxStackBytes)
        h.writeLong(budgets.maxTotalRamBytes)
        h.writeInt(budgets.maxStaticArrayLength)
        h.writeInt(budgets.maxContextsPerFunction)
        h.writeInt(budgets.maxFixpointIterations)
        h.writeBool(budgets.memoryExplicitness.requireExplicitReclaim)
        h.writeBool(budgets.memoryExplicitness.requireExplicitBorrow)
        h.writeBool(budgets.memoryExplicitness.requireExplicitSurrender)
        h.writeBool(budgets.memoryExplicitness.applyToDependencies)
        return h.digestHex()
    }

    fun budgetFingerprint(budgets: StorageBudgetConfig): String = targetProfileSha256(budgets)

    fun contractsFingerprint(contracts: Map<String, StorageBindingContract>): String {
        val h = CanonicalHashBuilder("kotl.contracts.v2")
        val keys = contracts.keys.sorted()
        h.writeInt(keys.size)
        for (id in keys) {
            val c = contracts.getValue(id)
            h.writeString(id)
            h.writeString(c.bindingId)
            h.writeInt(c.contractVersion)
            h.writeString(c.cSymbol)
            h.writeInt(c.paramModes.size)
            for (pm in c.paramModes) h.writeString(pm.name)
            val retained = c.retainedParamIndices.sorted()
            h.writeInt(retained.size)
            for (rp in retained) h.writeInt(rp)
            h.writeInt(c.maxPendingOperations)
            h.writeBool(c.requiresCompletionProof)
            h.writeBool(c.allocatesNativeHeap)
            h.writeBool(c.modeled)
            h.writeLong(c.stackBytes)
            h.writeBool(c.reentrant)
            h.writeBool(c.mayFault)
            h.writeNullableLong(c.outputMaxBytes)
            h.writeString(c.description)
        }
        return h.digestHex()
    }

    fun irFingerprintSha256(module: IrModule): String {
        val h = CanonicalHashBuilder("kotl.ir.v2")
        h.writeString(module.entryFunctionId)
        h.writeBool(module.noFloat)
        h.writeInt(module.globals.size)
        for (g in module.globals) encodeGlobal(h, g)
        h.writeInt(module.intrinsics.size)
        for (intr in module.intrinsics) encodeIntrinsic(h, intr)
        h.writeInt(module.structs.size)
        for (s in module.structs) {
            h.writeString(s.id)
            h.writeString(s.kotlinName)
            h.writeString(s.fqn)
            h.writeString(s.moduleId)
            h.writeBool(s.isData)
            h.writeBool(s.hasMutableFields)
            h.writeInt(s.fields.size)
            for (f in s.fields) {
                h.writeInt(f.index)
                h.writeString(f.name)
                h.writeString(f.refName)
                encodeType(h, f.type)
                h.writeBool(f.isMutable)
                h.writeSpan(f.span)
            }
            h.writeSpan(s.span)
        }
        h.writeInt(module.stringLiterals.size)
        for (lit in module.stringLiterals) {
            h.writeInt(lit.id)
            h.writeInt(lit.utf8Bytes.size)
            for (b in lit.utf8Bytes) h.writeByte(b.toInt() and 0xFF)
        }
        h.writeInt(module.callbackSlots.size)
        for (cb in module.callbackSlots) {
            h.writeString(cb.slotId)
            h.writeInt(cb.maxRegistrations)
            h.writeInt(cb.handlers.size)
            for (eh in cb.handlers) {
                h.writeInt(eh.tag)
                h.writeString(eh.handlerFunctionId)
                h.writeInt(eh.capturedParamTypes.size)
                for (pt in eh.capturedParamTypes) encodeType(h, pt)
                h.writeSpan(eh.span)
            }
            h.writeSpan(cb.span)
        }
        h.writeStringList(module.callerSlotFunctionIds.sorted())
        h.writeInt(module.functions.size)
        for (fn in module.functions) encodeFunction(h, fn)
        return h.digestHex()
    }

    fun computePlanFingerprint(plan: StoragePlan): String = computePlanFingerprint(
        planVersion = plan.planVersion,
        irFingerprintSha256 = plan.irFingerprintSha256,
        targetProfileSha256 = plan.targetProfileSha256,
        compilerFlagsFingerprint = plan.compilerFlagsFingerprint,
        contractsFingerprint = plan.contractsFingerprint,
        regions = plan.regions,
        allocations = plan.allocations,
        functionSummaries = plan.functionSummaries,
        callGraphEdges = plan.callGraphEdges,
        peakStaticBytes = plan.peakStaticBytes,
        peakScratchBytes = plan.peakScratchBytes,
        maxEstimatedIrFrameBytes = plan.maxEstimatedIrFrameBytes,
        obligationsVerified = plan.obligationsVerified,
    )

    fun computePlanFingerprint(
        planVersion: Int,
        irFingerprintSha256: String,
        targetProfileSha256: String,
        compilerFlagsFingerprint: String,
        contractsFingerprint: String,
        regions: List<PlannedRegion>,
        allocations: List<PlannedAllocation>,
        functionSummaries: Map<String, FunctionStorageSummary>,
        callGraphEdges: List<CallGraphEdge>,
        peakStaticBytes: Long,
        peakScratchBytes: Long,
        maxEstimatedIrFrameBytes: Long,
        obligationsVerified: Boolean,
    ): String {
        val h = CanonicalHashBuilder("kotl.storage-plan.v2")
        h.writeInt(planVersion)
        h.writeString(irFingerprintSha256)
        h.writeString(targetProfileSha256)
        h.writeString(compilerFlagsFingerprint)
        h.writeString(contractsFingerprint)
        h.writeLong(peakStaticBytes)
        h.writeLong(peakScratchBytes)
        h.writeLong(maxEstimatedIrFrameBytes)
        h.writeBool(obligationsVerified)

        h.writeInt(regions.size)
        for (r in regions) {
            h.writeString(r.name)
            h.writeString(r.kind.name)
            h.writeNullableString(r.ownerFunctionId)
            h.writeLong(r.sizeBytes)
            h.writeLong(r.alignmentBytes)
            h.writeLong(r.capacityLimitBytes)
            h.writeBool(r.inFunctionFrame)
        }

        h.writeInt(allocations.size)
        for (a in allocations) {
            h.writeString(a.siteId)
            h.writeString(a.scope.name)
            h.writeString(a.region)
            h.writeString(a.regionKind.name)
            h.writeLong(a.offsetBytes)
            h.writeLong(a.sizeBytes)
            h.writeLong(a.alignmentBytes)
            h.writeInt(a.liveStartPoint)
            h.writeInt(a.liveEndPoint)
            h.writeNullableString(a.reusableSlotGroup)
            h.writeString(a.ownerFunctionId)
            h.writeSpan(a.span)
            h.writeBool(a.zeroInitializedOnReuse)
            h.writeBool(a.inFunctionFrame)
        }

        val sumKeys = functionSummaries.keys.sorted()
        h.writeInt(sumKeys.size)
        for (k in sumKeys) {
            val s = functionSummaries.getValue(k)
            h.writeString(k)
            h.writeString(s.functionId)
            h.writeString(s.kotlinName)
            h.writeInt(s.contextCount)
            h.writeStringList(s.returnAliasOrigins.sorted())
            val rpList = s.retainedParamIndices.sorted()
            h.writeInt(rpList.size)
            for (rp in rpList) h.writeInt(rp)
            h.writeStringList(s.writtenLocations.sorted())
            h.writeStringList(s.capturedCells.sorted())
            h.writeStringList(s.allocationSiteIds)
            val cbEntries = s.callbackMultiplicity.entries.sortedBy { it.key }
            h.writeInt(cbEntries.size)
            for ((ck, cv) in cbEntries) {
                h.writeString(ck)
                h.writeInt(cv)
            }
            h.writeStringList(s.acquiredResources.sorted())
            h.writeStringList(s.releasedResources.sorted())
            h.writeLong(s.ownFrameBytes)
            h.writeLong(s.peakScratchBytes)
            h.writeLong(s.transitiveFrameBytes)
            h.writeNullableLong(s.outputMaxBytes)
            h.writeBool(s.hasFailureEdges)
            h.writeBool(s.usesCallerResultSlot)
        }

        h.writeInt(callGraphEdges.size)
        for (e in callGraphEdges) {
            h.writeString(e.callerId)
            h.writeString(e.calleeId)
            h.writeBool(e.isIntrinsic)
            h.writeBool(e.inLoop)
            h.writeSpan(e.callSiteSpan)
        }
        return h.digestHex()
    }

    private fun encodeType(h: CanonicalHashBuilder, t: IrType) {
        when (t) {
            IrType.I32 -> h.writeByte(1)
            IrType.I64 -> h.writeByte(2)
            IrType.U32 -> h.writeByte(3)
            IrType.U64 -> h.writeByte(4)
            IrType.BOOL -> h.writeByte(5)
            IrType.UNIT -> h.writeByte(6)
            IrType.VOID -> h.writeByte(7)
            is IrType.IntArray -> {
                h.writeByte(8)
                h.writeNullableInt(t.fixedLength)
            }
            is IrType.StructVal -> {
                h.writeByte(9)
                h.writeString(t.structId)
            }
            is IrType.StructRef -> {
                h.writeByte(10)
                h.writeString(t.structId)
            }
            is IrType.Nullable -> {
                h.writeByte(11)
                encodeType(h, t.inner)
            }
            is IrType.StrView -> {
                h.writeByte(12)
                h.writeNullableInt(t.maxByteLength)
            }
            is IrType.MutCell -> {
                h.writeByte(13)
                encodeType(h, t.inner)
            }
        }
    }

    private fun encodeGlobal(h: CanonicalHashBuilder, g: IrGlobal) {
        h.writeString(g.id)
        h.writeString(g.kotlinName)
        h.writeString(g.moduleId)
        h.writeString(g.packageName)
        encodeType(h, g.type)
        h.writeBool(g.isMutable)
        encodeAtom(h, g.constantInit)
        h.writeNullableString(g.initFunctionId)
        h.writeSpan(g.span)
    }

    private fun encodeIntrinsic(h: CanonicalHashBuilder, intr: IntrinsicContract) {
        h.writeString(intr.id)
        h.writeString(intr.kotlinName)
        h.writeString(intr.cSymbol)
        h.writeInt(intr.paramTypes.size)
        for (pt in intr.paramTypes) encodeType(h, pt)
        h.writeStringList(intr.paramNames)
        encodeType(h, intr.returnType)
        h.writeBool(intr.hasSideEffects)
        h.writeString(intr.description)
    }

    private fun encodeFunction(h: CanonicalHashBuilder, fn: IrFunction) {
        h.writeString(fn.id)
        h.writeString(fn.kotlinName)
        h.writeString(fn.moduleId)
        h.writeString(fn.packageName)
        h.writeBool(fn.isEntry)
        h.writeBool(fn.isSyntheticInitializer)
        encodeType(h, fn.returnType)
        h.writeSpan(fn.span)

        h.writeInt(fn.params.size)
        for (p in fn.params) {
            h.writeInt(p.index)
            h.writeString(p.name)
            h.writeString(p.refName)
            encodeType(h, p.type)
            h.writeSpan(p.span)
        }
        h.writeInt(fn.locals.size)
        for (l in fn.locals) {
            h.writeInt(l.id)
            h.writeString(l.name)
            h.writeString(l.refName)
            encodeType(h, l.type)
            h.writeBool(l.isMutable)
            h.writeBool(l.isCapturedCell)
            h.writeSpan(l.span)
        }
        h.writeInt(fn.temps.size)
        for (t in fn.temps) {
            h.writeInt(t.id)
            encodeType(h, t.type)
        }
        h.writeInt(fn.arraySlots.size)
        for (slot in fn.arraySlots) {
            h.writeInt(slot.slotId)
            h.writeInt(slot.length)
            h.writeSpan(slot.span)
        }
        h.writeInt(fn.structSlots.size)
        for (slot in fn.structSlots) {
            h.writeInt(slot.slotId)
            h.writeString(slot.structId)
            h.writeSpan(slot.span)
        }
        h.writeInt(fn.byteBufSlots.size)
        for (slot in fn.byteBufSlots) {
            h.writeInt(slot.slotId)
            h.writeInt(slot.capacityBytes)
            h.writeSpan(slot.span)
        }
        when (val csr = fn.callerSlotReturn) {
            null -> h.writeByte(0)
            is IrCallerSlotReturn.IntArraySlot -> {
                h.writeByte(1)
                h.writeInt(csr.slotId)
                h.writeInt(csr.length)
            }
            is IrCallerSlotReturn.StructSlot -> {
                h.writeByte(2)
                h.writeInt(csr.slotId)
                h.writeString(csr.structId)
            }
        }
        h.writeInt(fn.blocks.size)
        for (b in fn.blocks) {
            h.writeInt(b.id)
            h.writeString(b.label)
            h.writeInt(b.statements.size)
            for (s in b.statements) encodeStmt(h, s)
            encodeTerminator(h, b.terminator)
        }
    }

    private fun encodeAtom(h: CanonicalHashBuilder, atom: IrAtom?) {
        if (atom == null) {
            h.writeByte(0)
            return
        }
        when (atom) {
            is IrAtom.ConstI32 -> { h.writeByte(1); h.writeInt(atom.value) }
            is IrAtom.ConstI64 -> { h.writeByte(2); h.writeLong(atom.value) }
            is IrAtom.ConstU32 -> { h.writeByte(3); h.writeInt(atom.value.toInt()) }
            is IrAtom.ConstU64 -> { h.writeByte(4); h.writeLong(atom.value.toLong()) }
            is IrAtom.ConstBool -> { h.writeByte(5); h.writeBool(atom.value) }
            IrAtom.ConstUnit -> h.writeByte(6)
            is IrAtom.TempRef -> { h.writeByte(7); h.writeInt(atom.tempId); encodeType(h, atom.type) }
            is IrAtom.ParamRef -> { h.writeByte(8); h.writeInt(atom.paramIndex); h.writeString(atom.name); encodeType(h, atom.type) }
            is IrAtom.LocalRef -> { h.writeByte(9); h.writeInt(atom.localId); h.writeString(atom.name); encodeType(h, atom.type) }
            is IrAtom.GlobalRef -> { h.writeByte(10); h.writeString(atom.globalId); encodeType(h, atom.type) }
            is IrAtom.ConstNull -> { h.writeByte(11); encodeType(h, atom.innerType) }
            is IrAtom.ConstStr -> { h.writeByte(12); h.writeInt(atom.literalId); h.writeInt(atom.byteLen) }
        }
    }

    private fun encodeExpr(h: CanonicalHashBuilder, e: IrExpr) {
        h.writeSpan(e.span)
        when (e) {
            is IrExpr.Atom -> { h.writeByte(1); encodeAtom(h, e.atom) }
            is IrExpr.Unary -> { h.writeByte(2); h.writeString(e.op.name); encodeAtom(h, e.operand); encodeType(h, e.type) }
            is IrExpr.Binary -> { h.writeByte(3); h.writeString(e.op.name); encodeAtom(h, e.left); encodeAtom(h, e.right); encodeType(h, e.type) }
            is IrExpr.Cast -> { h.writeByte(4); encodeAtom(h, e.operand); encodeType(h, e.targetType) }
            is IrExpr.ArrayLen -> { h.writeByte(5); encodeAtom(h, e.array) }
            is IrExpr.ArrayGet -> { h.writeByte(6); encodeAtom(h, e.array); encodeAtom(h, e.index); h.writeBool(e.boundsChecked) }
            is IrExpr.WrapNullable -> { h.writeByte(7); encodeAtom(h, e.value); encodeType(h, e.innerType) }
            is IrExpr.IsNull -> { h.writeByte(8); encodeAtom(h, e.operand) }
            is IrExpr.UnwrapNullable -> { h.writeByte(9); encodeAtom(h, e.operand); h.writeBool(e.checked) }
            is IrExpr.FieldGet -> { h.writeByte(10); encodeAtom(h, e.target); h.writeString(e.structId); h.writeInt(e.fieldIndex); encodeType(h, e.type) }
            is IrExpr.ConstructStructVal -> {
                h.writeByte(11)
                h.writeString(e.structId)
                h.writeInt(e.fieldValues.size)
                for (fv in e.fieldValues) encodeAtom(h, fv)
            }
            is IrExpr.AddrOfLocal -> { h.writeByte(12); h.writeInt(e.localId); encodeType(h, e.innerType) }
            is IrExpr.LoadCell -> { h.writeByte(13); encodeAtom(h, e.cell) }
            is IrExpr.StrUtf16Len -> { h.writeByte(14); encodeAtom(h, e.str) }
            is IrExpr.StrEq -> { h.writeByte(15); encodeAtom(h, e.left); encodeAtom(h, e.right); h.writeBool(e.negate) }
            is IrExpr.SliceView -> { h.writeByte(16); encodeAtom(h, e.array); encodeAtom(h, e.length); h.writeNullableInt(e.maxLength) }
            is IrExpr.StrByteLen -> { h.writeByte(17); encodeAtom(h, e.str) }
        }
    }

    private fun encodeStmt(h: CanonicalHashBuilder, s: IrStmt) {
        h.writeSpan(s.span)
        when (s) {
            is IrStmt.EvalTemp -> { h.writeByte(1); h.writeInt(s.tempId); encodeType(h, s.type); encodeExpr(h, s.expr) }
            is IrStmt.AssignTemp -> { h.writeByte(2); h.writeInt(s.tempId); encodeType(h, s.type); encodeAtom(h, s.value) }
            is IrStmt.StoreLocal -> { h.writeByte(3); h.writeInt(s.localId); encodeAtom(h, s.value) }
            is IrStmt.StoreGlobal -> { h.writeByte(4); h.writeString(s.globalId); encodeAtom(h, s.value) }
            is IrStmt.AllocIntArray -> { h.writeByte(5); h.writeInt(s.slotId); h.writeInt(s.length); h.writeInt(s.destTempId); h.writeBool(s.skipZeroInit) }
            is IrStmt.ArraySet -> { h.writeByte(6); encodeAtom(h, s.array); encodeAtom(h, s.index); encodeAtom(h, s.value); h.writeBool(s.boundsChecked) }
            is IrStmt.Call -> {
                h.writeByte(7)
                h.writeString(s.targetFunctionId)
                h.writeInt(s.args.size)
                for (a in s.args) encodeAtom(h, a)
                h.writeNullableInt(s.destTempId)
                encodeType(h, s.returnType)
            }
            is IrStmt.IntrinsicCall -> {
                h.writeByte(8)
                h.writeString(s.intrinsicId)
                h.writeInt(s.args.size)
                for (a in s.args) encodeAtom(h, a)
                h.writeNullableInt(s.destTempId)
                encodeType(h, s.returnType)
            }
            is IrStmt.AllocStruct -> {
                h.writeByte(9)
                h.writeInt(s.slotId)
                h.writeString(s.structId)
                h.writeInt(s.fieldValues.size)
                for (fv in s.fieldValues) encodeAtom(h, fv)
                h.writeInt(s.destTempId)
            }
            is IrStmt.FieldSet -> {
                h.writeByte(10)
                encodeAtom(h, s.target)
                h.writeString(s.structId)
                h.writeInt(s.fieldIndex)
                encodeAtom(h, s.value)
            }
            is IrStmt.StoreCell -> {
                h.writeByte(11)
                encodeAtom(h, s.cell)
                encodeAtom(h, s.value)
            }
            is IrStmt.FormatString -> {
                h.writeByte(12)
                h.writeInt(s.slotId)
                h.writeInt(s.capacityBytes)
                h.writeInt(s.parts.size)
                for (p in s.parts) encodeAtom(h, p)
                h.writeInt(s.destTempId)
            }
            is IrStmt.RegisterCallback -> {
                h.writeByte(13)
                h.writeString(s.slotId)
                h.writeInt(s.handlerTag)
                h.writeString(s.handlerFunctionId)
                h.writeInt(s.capturedAtoms.size)
                for (ca in s.capturedAtoms) encodeAtom(h, ca)
                h.writeInt(s.capturedLocalIds.size)
                for (cl in s.capturedLocalIds) h.writeInt(cl)
            }
            is IrStmt.DispatchCallback -> {
                h.writeByte(14)
                h.writeString(s.slotId)
            }
            is IrStmt.ClearCallback -> {
                h.writeByte(15)
                h.writeString(s.slotId)
            }
            is IrStmt.EnterReclaimScope -> {
                h.writeByte(16)
                h.writeInt(s.scopeId)
            }
            is IrStmt.ExitReclaimScope -> {
                h.writeByte(17)
                h.writeInt(s.scopeId)
            }
            is IrStmt.BeginBorrow -> {
                h.writeByte(18)
                h.writeInt(s.borrowId)
                encodeAtom(h, s.target)
            }
            is IrStmt.EndBorrow -> {
                h.writeByte(19)
                h.writeInt(s.borrowId)
            }
            is IrStmt.SurrenderValue -> {
                h.writeByte(20)
                encodeAtom(h, s.target)
            }
        }
    }

    private fun encodeTerminator(h: CanonicalHashBuilder, t: IrTerminator) {
        h.writeSpan(t.span)
        when (t) {
            is IrTerminator.Goto -> { h.writeByte(1); h.writeInt(t.targetBlockId) }
            is IrTerminator.Branch -> { h.writeByte(2); encodeAtom(h, t.condition); h.writeInt(t.trueBlockId); h.writeInt(t.falseBlockId) }
            is IrTerminator.Return -> { h.writeByte(3); encodeAtom(h, t.value) }
            is IrTerminator.Fault -> { h.writeByte(4); h.writeString(t.kind.name); h.writeString(t.detail) }
            is IrTerminator.Switch -> {
                h.writeByte(5)
                encodeAtom(h, t.subject)
                h.writeInt(t.cases.size)
                for ((k, target) in t.cases) {
                    h.writeLong(k)
                    h.writeInt(target)
                }
                h.writeInt(t.defaultBlockId)
            }
        }
    }
}
