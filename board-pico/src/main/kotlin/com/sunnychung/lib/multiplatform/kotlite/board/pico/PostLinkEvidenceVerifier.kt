package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrModule
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrStmt
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrTerminator
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardAccountingLedger
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.CallPathStackBreakdown
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.EmittedC11Unit
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.StorageReportWriter
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnostic
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageMath
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageOverflowException
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlan
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageRegionKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageSiteReport
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageVerificationException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

data class DmaBankRange(
    val name: String,
    val startAddr: Long,
    val sizeBytes: Long,
) {
    val endAddrExclusive: Long
        get() = StorageMath.checkedAdd(startAddr, sizeBytes, null, "DMA bank '$name'")
}

/**
 * Post-link verification policy for RP2040 (or custom board slice) memory limits, stack
 * reservations, ISR overhead, DMA bank placement, and trusted runtime bounds.
 *
 * ARMv6-M `STKALIGN`: On Cortex-M0+ hardware exception entry pushes an 8-word (32-byte) frame
 * plus up to 4 bytes of `STKALIGN` alignment padding (36 bytes raw -> aligned up to 40 bytes on
 * an 8-byte AAPCS boundary per ISR nesting level).
 */
/**
 * Evidence scope for post-link verification:
 * - [WHOLE_IMAGE_STRICT]: Every code/data symbol in the linked ELF must be accounted for in the
 *   verified Kotl IR call graph with `.stack_sizes`, zero forbidden heap symbols, zero unknown
 *   indirect targets, and zero excluded external components.
 * - [APPLICATION_ONLY]: Verified Kotl application code is strictly audited for zero heap calls,
 *   bounded storage, and `.stack_sizes`, while explicitly named external SDK/RTOS components are
 *   accounted separately under `unverifiedExternalBehavior` (NEVER extrapolated to whole-image proof!).
 */
enum class EvidenceScope(val wireValue: String) {
    WHOLE_IMAGE_STRICT("whole-image-strict"),
    APPLICATION_ONLY("application-only"),
}

data class PostLinkPolicy(
    val boardId: String = Rp2040BoardProfile.BOARD_ID,
    val targetTriple: String = Rp2040BoardProfile.TARGET_TRIPLE,
    val flashOrigin: Long = Rp2040BoardProfile.FLASH_ORIGIN,
    val flashSizeBytes: Long = Rp2040BoardProfile.FLASH_SIZE_BYTES,
    val sramOrigin: Long = Rp2040BoardProfile.SRAM_ORIGIN,
    val sramSizeBytes: Long = Rp2040BoardProfile.SRAM_SIZE_BYTES,
    val resetEntry: String = "_start",
    val globalInitEntry: String = "kotl_init_globals",
    val mainStackReservationBytes: Long = 8192L,
    val isrStackReservationBytes: Long = 0L,
    val isrEntryOverheadBytes: Long = 36L, // 32B ARMv6-M 8-word exception frame + 4B STKALIGN padding -> 40B aligned
    val maxNestedIsrDepth: Int = 1,
    val isrHandlerMaxStackBytes: Long = 0L,
    val stackAlignmentBytes: Long = 8L, // AAPCS 8-byte stack alignment
    val boardReservedRamBytes: Long = 0L,
    val trustedRuntimeFrameBounds: Map<String, Long> = emptyMap(),
    val dmaBanks: List<DmaBankRange> = listOf(
        DmaBankRange("RP2040_SRAM", Rp2040BoardProfile.SRAM_ORIGIN, Rp2040BoardProfile.SRAM_SIZE_BYTES),
    ),
    val dmaBufferSections: Set<String> = emptySet(),
    val noFloat: Boolean = Rp2040BoardProfile.NO_FLOAT,
    val forbiddenHeapSymbols: Set<String> = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
    val forbiddenNoFloatPrefixes: List<String> = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
    val excludedExternalComponents: List<String> = emptyList(),
    val excludedExternalSymbolPrefixes: Set<String> = emptySet(),
    val buildModeLabel: String = "tier1-freestanding-thumbv6m-clang-lld",
    val requireLinkerMap: Boolean = true,
    val requireElfBuildMetadata: Boolean = true,
    val evidenceScope: EvidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT,
    val expectedProfileSha256: String? = null,
    val expectedElfMachine: Int = 40,
    val unknownIndirectCallTargets: Set<String> = emptySet(),
) {
    init {
        require(flashSizeBytes >= 0L) { "flashSizeBytes must be >= 0" }
        require(sramSizeBytes >= 0L) { "sramSizeBytes must be >= 0" }
        require(resetEntry.isNotBlank()) { "resetEntry must not be blank" }
        require(globalInitEntry.isNotBlank()) { "globalInitEntry must not be blank" }
        require(mainStackReservationBytes >= 0L) { "mainStackReservationBytes must be >= 0" }
        require(isrStackReservationBytes >= 0L) { "isrStackReservationBytes must be >= 0" }
        require(isrEntryOverheadBytes >= 0L) { "isrEntryOverheadBytes must be >= 0" }
        require(maxNestedIsrDepth >= 0) { "maxNestedIsrDepth must be >= 0" }
        require(isrHandlerMaxStackBytes >= 0L) { "isrHandlerMaxStackBytes must be >= 0" }
        require(StorageMath.isPowerOfTwo(stackAlignmentBytes)) { "stackAlignmentBytes must be a power of two" }
        require(boardReservedRamBytes >= 0L) { "boardReservedRamBytes must be >= 0" }
        require(excludedExternalComponents.all { it.isNotBlank() }) {
            "excludedExternalComponents must not contain blank entries"
        }
        for (prefix in excludedExternalSymbolPrefixes) {
            require(prefix.isNotBlank()) {
                "excludedExternalSymbolPrefixes must not contain empty/blank wildcard prefixes"
            }
            require(
                !"kotl_".startsWith(prefix) &&
                    !prefix.startsWith("kotl_") &&
                    !resetEntry.startsWith(prefix) &&
                    !globalInitEntry.startsWith(prefix),
            ) {
                "excludedExternalSymbolPrefixes entry '$prefix' cannot overlap Kotl runtime/application symbols"
            }
            if (noFloat) {
                require(forbiddenNoFloatPrefixes.none { fp -> fp.startsWith(prefix) || prefix.startsWith(fp) }) {
                    "excludedExternalSymbolPrefixes entry '$prefix' cannot exempt soft-float symbols under noFloat=true"
                }
            }
        }
    }
}

data class LinkerMapSection(
    val name: String,
    val vma: Long,
    val lma: Long,
    val sizeBytes: Long,
    val alignmentBytes: Long,
)

data class PostLinkVerificationResult(
    val passed: Boolean,
    val diagnostics: List<StorageDiagnostic>,
    val elfAnalysis: ThumbV6mElfAnalysis,
    val parsedMapSections: List<LinkerMapSection>,
    val worstCaseStackPath: CallPathStackBreakdown?,
    val functionStackSizes: Map<String, Long>,
    val ledger: BoardAccountingLedger?,
    val humanReport: String,
    val yamlReport: String,
) {
    fun requireVerified(): BoardAccountingLedger {
        if (!passed || ledger == null || diagnostics.isNotEmpty()) {
            throw StorageVerificationException(diagnostics)
        }
        return ledger
    }
}

/**
 * Phase 6C Post-Link ELF32, Linker Map & `.stack_sizes` Evidence Verifier for RP2040 firmware
 * (hardened for C1, C3, H4, M3).
 */
object PostLinkEvidenceVerifier {

    private const val ET_EXEC = 2
    private const val EM_ARM = 40
    private const val SHT_NOBITS = 8
    private const val SHF_WRITE = 0x1L
    private const val SHF_ALLOC = 0x2L
    private const val SHF_EXECINSTR = 0x4L

    fun verify(
        module: IrModule,
        emittedUnit: EmittedC11Unit,
        plan: StoragePlan,
        elfPath: Path,
        mapPath: Path?,
        actualCompilerFlags: List<String>,
        budgets: StorageBudgetConfig = StorageBudgetConfig(compilerFlags = actualCompilerFlags),
        contracts: Map<String, StorageBindingContract> = StandardStorageContracts.RP2040_CORE,
        policy: PostLinkPolicy = PostLinkPolicy(),
        siteReports: List<StorageSiteReport> = emptyList(),
        callerSlotFunctions: Set<String> = emptySet(),
        kotlObjectAnalysis: ThumbV6mElfAnalysis? = null,
    ): PostLinkVerificationResult {
        // M1: Parse with expectedMachine=null so wrong e_machine emits structured KOTL-XMM-032 below instead of raw IAE.
        val elfAnalysis = ThumbV6mElfAnalyzer.analyze(elfPath, expectedMachine = null)
        val mapText = if (mapPath != null && Files.isRegularFile(mapPath)) {
            String(Files.readAllBytes(mapPath), StandardCharsets.UTF_8)
        } else null
        return verify(
            module = module,
            emittedUnit = emittedUnit,
            plan = plan,
            elfAnalysis = elfAnalysis,
            linkerMapText = mapText,
            actualCompilerFlags = actualCompilerFlags,
            budgets = budgets,
            contracts = contracts,
            policy = policy,
            siteReports = siteReports,
            callerSlotFunctions = callerSlotFunctions,
            kotlObjectAnalysis = kotlObjectAnalysis,
        )
    }

    fun verify(
        module: IrModule,
        emittedUnit: EmittedC11Unit,
        plan: StoragePlan,
        elfAnalysis: ThumbV6mElfAnalysis,
        linkerMapText: String?,
        actualCompilerFlags: List<String>,
        budgets: StorageBudgetConfig = StorageBudgetConfig(compilerFlags = actualCompilerFlags),
        contracts: Map<String, StorageBindingContract> = StandardStorageContracts.RP2040_CORE,
        policy: PostLinkPolicy = PostLinkPolicy(),
        siteReports: List<StorageSiteReport> = emptyList(),
        callerSlotFunctions: Set<String> = emptySet(),
        kotlObjectAnalysis: ThumbV6mElfAnalysis? = null,
    ): PostLinkVerificationResult {
        val diagnostics = mutableListOf<StorageDiagnostic>()

        // 0. C3: Fail closed immediately if LTO is enabled (post-LTO binary call-graph extraction is not supported in strict mode!)
        val ltoFlags = actualCompilerFlags.filter { it == "-flto" || it.startsWith("-flto=") }
        if (ltoFlags.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                span = null,
                summary = "LTO flag(s) ${ltoFlags.joinToString(", ")} are rejected in strict post-link verification mode",
                remediationHint = "Disable -flto (compile with -ffunction-sections -fdata-sections -fstack-size-section) so post-link .stack_sizes and call graph remain verifiable.",
            )
        }

        // 0b. Enforce strict evidence-scope contract (WHOLE_IMAGE_STRICT vs APPLICATION_ONLY)
        if (policy.evidenceScope == EvidenceScope.WHOLE_IMAGE_STRICT &&
            (policy.excludedExternalComponents.isNotEmpty() || policy.excludedExternalSymbolPrefixes.isNotEmpty())
        ) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "Cannot claim WHOLE_IMAGE_STRICT evidence scope while excluding external component(s): ${policy.excludedExternalComponents.ifEmpty { policy.excludedExternalSymbolPrefixes.sorted() }.joinToString(", ")}",
                remediationHint = "Either switch to EvidenceScope.APPLICATION_ONLY (reporting excluded SDK/RTOS components separately) or verify all symbols in the whole image.",
            )
        }
        if (policy.evidenceScope == EvidenceScope.APPLICATION_ONLY && policy.excludedExternalComponents.isEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "EvidenceScope.APPLICATION_ONLY must explicitly name excludedExternalComponents rather than silently omitting external code",
                remediationHint = "List every external SDK/RTOS component excluded from whole-image verification in policy.excludedExternalComponents.",
            )
        }
        if (policy.unknownIndirectCallTargets.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE,
                span = null,
                summary = "Unresolved indirect call target(s) in scope block qualification: ${policy.unknownIndirectCallTargets.sorted().joinToString(", ")}",
                remediationHint = "Replace open function pointers with bounded Kotl callback slots or statically resolved targets.",
            )
        }

        // 1. Run independent StoragePlanValidator forwarding callerSlotFunctions (C1, M3)
        val validation = StoragePlanValidator.validate(
            module = module,
            plan = plan,
            budgets = budgets,
            contracts = contracts,
            compilerFlags = actualCompilerFlags,
            callerSlotFunctions = callerSlotFunctions,
        )
        for (d in validation.diagnostics) {
            if (d.code in setOf(
                    StorageDiagnosticCodes.PLAN_FINGERPRINT_MISMATCH,
                    StorageDiagnosticCodes.IR_FINGERPRINT_MISMATCH,
                    StorageDiagnosticCodes.PROFILE_OR_CONTRACTS_MISMATCH,
                    StorageDiagnosticCodes.COMPILER_FLAGS_MISMATCH,
                )
            ) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                    span = d.span,
                    summary = "Post-link stale/corrupted plan (${d.code}): ${d.summary}",
                    originDetail = d.originDetail,
                    retentionDetail = d.retentionDetail,
                    callPath = d.callPath,
                    remediationHint = d.remediationHint ?: "Re-run StorageAnalyzer and StoragePlanValidator with the exact active build flags.",
                )
            } else {
                diagnostics += d
            }
        }

        // 2. C3: Verify cryptographic ELF-to-Plan binding via non-allocatable `.note.kotl.build`!
        val expectedIrFp = StorageFingerprints.irFingerprintSha256(module)
        val expectedFlagsFp = StorageFingerprints.compilerFlagsFingerprint(actualCompilerFlags)
        val expectedCSrcFp = StorageFingerprints.sha256Hex(emittedUnit.cSource)

        if (policy.requireElfBuildMetadata) {
            val meta = elfAnalysis.kotlBuildMetadata
            if (meta == null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                    span = null,
                    summary = "Linked ELF is missing cryptographic '.note.kotl.build' metadata section (cannot prove ELF matches StoragePlan or build flags)",
                    remediationHint = "Build through PicoFirmwareBuilder with KEEP(*(.note.kotl.build*)) so ELF binaries are bound to IR, C source, and exact flags.",
                )
            } else {
                if (meta.isAllocatable) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                        span = null,
                        summary = "'.note.kotl.build' section must be non-allocatable (SHF_ALLOC == 0) so it adds 0 loadable Flash/RAM bytes",
                    )
                }
                if (meta.irSha256 != expectedIrFp || meta.irSha256 != plan.irFingerprintSha256) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                        span = null,
                        summary = "ELF '.note.kotl.build' IR SHA-256 does not match StoragePlan / IrModule (ELF was built from a different program!)",
                        originDetail = "elf.ir=${meta.irSha256}, plan.ir=${plan.irFingerprintSha256}, actual.ir=$expectedIrFp",
                        remediationHint = "Rebuild the ELF binary from the verified IrModule and StoragePlan.",
                    )
                }
                if (meta.flagsSha256 != expectedFlagsFp) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                        span = null,
                        summary = "ELF '.note.kotl.build' compiler flags SHA-256 does not match active compiler flags (stale ELF compiled with different flags!)",
                        originDetail = "elf.flags=${meta.flagsSha256}, actual.flags=$expectedFlagsFp",
                        remediationHint = "Recompile the ELF binary with the exact active compiler flags before post-link verification.",
                    )
                }
                if (meta.cSourceSha256 != expectedCSrcFp) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                        span = null,
                        summary = "ELF '.note.kotl.build' C source SHA-256 does not match emitted C11 unit",
                        originDetail = "elf.c=${meta.cSourceSha256}, emitted.c=$expectedCSrcFp",
                        remediationHint = "Recompile the ELF from the freshly emitted C source.",
                    )
                }
                if (policy.expectedProfileSha256 != null &&
                    meta.profileSha256 != policy.expectedProfileSha256
                ) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                        span = null,
                        summary = "ELF '.note.kotl.build' target profile SHA-256 does not match active board target profile (stale or unprofiled ELF!)",
                        originDetail = "elf.profile=${meta.profileSha256 ?: "<missing>"}, active.profile=${policy.expectedProfileSha256}",
                        remediationHint = "Rebuild the ELF against the active BoardTargetDefinition profile.",
                    )
                }
                val expectedContractsFp = StorageFingerprints.contractsFingerprint(contracts)
                if (meta.contractsSha256 != null && meta.contractsSha256 != expectedContractsFp) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_STALE_PLAN,
                        span = null,
                        summary = "ELF '.note.kotl.build' runtime contracts SHA-256 does not match active StorageBindingContracts (stale ELF!)",
                        originDetail = "elf.contracts=${meta.contractsSha256}, active.contracts=$expectedContractsFp",
                        remediationHint = "Rebuild the ELF against the updated runtime binding contracts.",
                    )
                }
            }
        }

        // 3. C3: Require & parse real ld.lld --Map and cross-check every SHF_ALLOC section!
        val parsedMapSections = if (linkerMapText != null) {
            parseLldLinkerMap(linkerMapText)
        } else {
            emptyList()
        }
        if (policy.requireLinkerMap) {
            if (linkerMapText == null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                    span = null,
                    summary = "Missing required linker --Map file for strict post-link placement verification",
                    remediationHint = "Pass the ld.lld --Map=<file> generated during linking.",
                )
            } else if (parsedMapSections.isEmpty()) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                    span = null,
                    summary = "Linker --Map file contained no parseable output section records",
                    remediationHint = "Ensure ld.lld --Map=<file> is generated during linking.",
                )
            }
        }

        // 4. Verify ELF32 ABI, entry address, zero undefined symbols, zero forbidden symbols (including newlib/SDK allocators!)
        val flashEnd = try {
            StorageMath.checkedAdd(policy.flashOrigin, policy.flashSizeBytes, null, "flash region end")
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
            Long.MAX_VALUE
        }
        val sramEnd = try {
            StorageMath.checkedAdd(policy.sramOrigin, policy.sramSizeBytes, null, "SRAM region end")
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
            Long.MAX_VALUE
        }

        if (elfAnalysis.elfType != ET_EXEC) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "Expected linked ET_EXEC (2) ELF32 executable, got e_type=${elfAnalysis.elfType}",
            )
        }
        if (elfAnalysis.machine != policy.expectedElfMachine) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "Expected ELF machine ${policy.expectedElfMachine}, got e_machine=${elfAnalysis.machine}",
            )
        }
        if (elfAnalysis.entryAddress < policy.flashOrigin || elfAnalysis.entryAddress >= flashEnd) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "ELF entry address 0x${elfAnalysis.entryAddress.toString(16)} is outside Flash [0x${policy.flashOrigin.toString(16)}..0x${flashEnd.toString(16)})",
            )
        }
        if (elfAnalysis.undefinedSymbols.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "Linked ELF has ${elfAnalysis.undefinedSymbols.size} undefined symbol(s): ${elfAnalysis.undefinedSymbols.joinToString(", ") { it.name }}",
                remediationHint = "All firmware symbols must be resolved cleanly at link time.",
            )
        }
        // 5. C1 + C3: Derive linked C call graph DIRECTLY from IrModule + emittedUnit BEFORE symbol exclusion
        // so NO Kotl-reachable symbol can EVER be exempted by APPLICATION_ONLY prefixes!
        val execSectionIndices = elfAnalysis.sections
            .filter { (it.flags and SHF_ALLOC) != 0L && (it.flags and SHF_EXECINSTR) != 0L }
            .map { it.index }
            .toSet()

        val definedFuncNames = elfAnalysis.definedSymbols
            .filter { it.isFunction && it.name.isNotEmpty() && !it.name.startsWith("$") }
            .map { it.name }
            .toSet()

        // Also detect executable non-mapping STT_NOTYPE symbols (e.g. assembly thunks) excluding $t/$d/$a and linker `__*` markers!
        val execNotypeSymbols = elfAnalysis.definedSymbols
            .filter {
                it.type == 0 &&
                    it.sectionIndex in execSectionIndices &&
                    it.name.isNotEmpty() &&
                    !it.name.startsWith("$") &&
                    !it.name.startsWith("__") &&
                    !it.name.startsWith(".") &&
                    it.name != "kotl_rp2040_vectors" &&
                    !it.name.endsWith("_vectors")
            }
            .map { it.name }
            .toSet()

        val cCallGraph = buildLinkedCCallGraphDirectlyFromIr(
            module = module,
            emittedUnit = emittedUnit,
            contracts = contracts,
            definedFuncNames = definedFuncNames,
            resetEntry = policy.resetEntry,
            globalInitEntry = policy.globalInitEntry,
        )

        // Compute exact verified reachable C symbol set from resetEntry
        val verifiedReachableCSymbols = LinkedHashSet<String>()
        val cgBfs = ArrayDeque<String>()
        verifiedReachableCSymbols += policy.resetEntry
        cgBfs.addLast(policy.resetEntry)
        while (cgBfs.isNotEmpty()) {
            val u = cgBfs.removeFirst()
            for (v in cCallGraph[u].orEmpty()) {
                if (verifiedReachableCSymbols.add(v)) cgBfs.addLast(v)
            }
        }

        val kotlEmittedSymbols = emittedUnit.cSymbolByFunctionId.values.toSet() + policy.globalInitEntry
        val protectedSymbols = verifiedReachableCSymbols +
            kotlEmittedSymbols +
            emittedUnit.emittedHelperSymbols +
            setOf(policy.resetEntry, policy.globalInitEntry, emittedUnit.entryCSymbol)

        fun isExcludedExternalSymbol(symName: String): Boolean =
            policy.evidenceScope == EvidenceScope.APPLICATION_ONLY &&
                symName !in protectedSymbols &&
                !symName.startsWith("kotl_") &&
                policy.excludedExternalSymbolPrefixes.any { prefix -> symName.startsWith(prefix) }

        val forbiddenPrefixes = if (policy.noFloat) policy.forbiddenNoFloatPrefixes else emptyList()
        val forbiddenAll = elfAnalysis.findForbiddenSymbols(
            exactNames = policy.forbiddenHeapSymbols,
            prefixes = forbiddenPrefixes,
        )
        val excludedExternalForbidden = forbiddenAll.filter(::isExcludedExternalSymbol)
        val forbidden = forbiddenAll.filterNot(::isExcludedExternalSymbol)
        if (forbidden.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                span = null,
                summary = "Linked ELF contains forbidden heap/allocator/float symbol(s) in ${policy.evidenceScope.wireValue} scope: ${forbidden.joinToString(", ")}",
                remediationHint = "Remove allocator, stdio, and software floating-point dependencies from the strict profile build.",
            )
        }
        // C1: If Kotl object file (.o) is supplied, ALWAYS forbid any direct forbidden reference from Kotl code even in APPLICATION_ONLY!
        if (kotlObjectAnalysis != null) {
            val objForbidden = kotlObjectAnalysis.findForbiddenSymbols(
                exactNames = policy.forbiddenHeapSymbols,
                prefixes = forbiddenPrefixes,
            )
            if (objForbidden.isNotEmpty()) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                    span = null,
                    summary = "Compiled Kotl object contains direct forbidden heap/allocator/float symbol(s): ${objForbidden.joinToString(", ")}",
                    remediationHint = "Application Kotl code must never directly reference heap allocators, stdio, or soft-float helpers.",
                )
            }
        }

        // C3: Reject ANY unmapped `.stack_sizes` entry (`!sf.resolvedSymbol`)!
        val unmappedStackEntries = elfAnalysis.stackFrames.filter { !it.resolvedSymbol }
        if (unmappedStackEntries.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE,
                span = null,
                summary = "Unmapped .stack_sizes record(s) cannot be resolved to verified symbols: ${unmappedStackEntries.joinToString(", ") { "${it.functionName}(${it.stackBytes}B)" }}",
                remediationHint = "Ensure symbol tables are unstripped and every .stack_sizes entry maps to a verified symbol.",
            )
        }

        // C3: Reject ANY defined STT_FUNC or executable STT_NOTYPE symbol in ELF NOT accounted for in the verified call graph
        // (except symbols explicitly named under APPLICATION_ONLY excludedExternalSymbolPrefixes, reported separately!).
        val excludedExternalFunctions = (definedFuncNames + execNotypeSymbols)
            .filter { it !in verifiedReachableCSymbols && isExcludedExternalSymbol(it) }
            .sorted()
        val unaccountedFuncs = (definedFuncNames + execNotypeSymbols)
            .filter {
                it !in verifiedReachableCSymbols &&
                    it !in policy.trustedRuntimeFrameBounds &&
                    !isExcludedExternalSymbol(it)
            }
            .sorted()
        if (unaccountedFuncs.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE,
                span = null,
                summary = "Linked ELF contains function/code symbol(s) absent from the verified IR call graph: ${unaccountedFuncs.joinToString(", ")}",
                remediationHint = "Audit compiler-cloned functions (.constprop/.cold), uninlined helpers, or unexpected runtime/SDK code symbols.",
            )
        }

        // 6. Verify complete `.stack_sizes` coverage for EVERY in-scope function symbol!
        val stackBySymbol = LinkedHashMap<String, Long>()
        for (sf in elfAnalysis.stackFrames) {
            if (!sf.resolvedSymbol) continue
            val prev = stackBySymbol[sf.functionName]
            stackBySymbol[sf.functionName] = if (prev == null) sf.stackBytes else maxOf(prev, sf.stackBytes)
        }

        val requiredRootSymbols = linkedSetOf(policy.resetEntry, emittedUnit.entryCSymbol)
        val missingStackSymbols = LinkedHashSet<String>()

        for (rootSym in requiredRootSymbols) {
            if (rootSym !in definedFuncNames) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_ELF_OR_SYMBOL_VIOLATION,
                    span = null,
                    summary = "Required entry symbol '$rootSym' missing from linked ELF symbol table",
                )
            } else if (rootSym !in stackBySymbol) {
                if (rootSym in kotlEmittedSymbols || rootSym !in policy.trustedRuntimeFrameBounds) {
                    missingStackSymbols += rootSym
                }
            }
        }
        for (fnSym in definedFuncNames) {
            if (isExcludedExternalSymbol(fnSym)) continue
            if (fnSym !in stackBySymbol) {
                val isKotlFn = fnSym in kotlEmittedSymbols || fnSym.startsWith("kotl_fn_") || fnSym == emittedUnit.entryCSymbol
                if (isKotlFn || fnSym !in policy.trustedRuntimeFrameBounds) {
                    missingStackSymbols += fnSym
                }
            }
        }

        if (elfAnalysis.stackFrames.isEmpty() || missingStackSymbols.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE,
                span = null,
                summary = "Missing post-link .stack_sizes evidence for reachable function(s): ${
                    missingStackSymbols.sorted().ifEmpty { listOf("<entire .stack_sizes section missing>") }.joinToString(", ")
                }",
                remediationHint = "Compile all C units with -fstack-size-section and keep .stack_sizes in the linker script.",
            )
        }

        val effectiveStackBySym = LinkedHashMap<String, Long>()
        for ((k, v) in policy.trustedRuntimeFrameBounds) {
            if (k !in kotlEmittedSymbols) effectiveStackBySym[k] = v
        }
        effectiveStackBySym.putAll(stackBySymbol)

        // 7. Compute exact post-link peak call-graph stack (H4: fail closed on cycles, include ARMv6-M STKALIGN!)
        var worstStackPath: CallPathStackBreakdown? = null
        var mainStackPeakBytes = 0L
        var isrStackPeakBytes = 0L

        if (missingStackSymbols.isEmpty() && elfAnalysis.stackFrames.isNotEmpty() && policy.resetEntry in effectiveStackBySym) {
            try {
                val worstPath = computeWorstCaseStackPath(
                    root = policy.resetEntry,
                    cCallGraph = cCallGraph,
                    definedFuncNames = definedFuncNames,
                    stackBySym = effectiveStackBySym,
                    stackAlign = policy.stackAlignmentBytes,
                    diagnostics = diagnostics,
                )

                val perIsrRaw = StorageMath.checkedAdd(
                    policy.isrEntryOverheadBytes,
                    policy.isrHandlerMaxStackBytes,
                    null,
                    "ISR frame + STKALIGN",
                )
                val perIsrAligned = if (perIsrRaw == 0L) 0L else StorageMath.checkedAlignUp(
                    perIsrRaw,
                    policy.stackAlignmentBytes,
                    null,
                    "ISR frame alignment",
                )
                val totalIsrOverhead = StorageMath.checkedMul(
                    perIsrAligned,
                    policy.maxNestedIsrDepth.toLong(),
                    null,
                    "nested ISR overhead",
                )

                if (policy.isrStackReservationBytes > 0L) {
                    mainStackPeakBytes = worstPath.alignedFrameBytes
                    isrStackPeakBytes = totalIsrOverhead
                    worstStackPath = worstPath.copy(
                        isrOverheadBytes = 0L,
                        totalPeakBytes = mainStackPeakBytes,
                    )
                    if (mainStackPeakBytes > policy.mainStackReservationBytes) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_STACK_BUDGET_EXCEEDED,
                            span = null,
                            summary = "Post-link peak main stack ($mainStackPeakBytes B) exceeds mainStackReservationBytes (${policy.mainStackReservationBytes} B) by ${mainStackPeakBytes - policy.mainStackReservationBytes} byte(s)",
                            callPath = worstPath.path,
                            remediationHint = "Increase mainStackReservationBytes or reduce frame allocations along the worst-case call path.",
                        )
                    }
                    if (isrStackPeakBytes > policy.isrStackReservationBytes) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_STACK_BUDGET_EXCEEDED,
                            span = null,
                            summary = "Post-link peak ISR stack ($isrStackPeakBytes B) exceeds isrStackReservationBytes (${policy.isrStackReservationBytes} B) by ${isrStackPeakBytes - policy.isrStackReservationBytes} byte(s)",
                            remediationHint = "Increase isrStackReservationBytes or reduce nested ISR depth/handler frame size.",
                        )
                    }
                } else {
                    mainStackPeakBytes = StorageMath.checkedAdd(
                        worstPath.alignedFrameBytes,
                        totalIsrOverhead,
                        null,
                        "main stack + ISR STKALIGN overhead",
                    )
                    isrStackPeakBytes = 0L
                    worstStackPath = worstPath.copy(
                        isrOverheadBytes = totalIsrOverhead,
                        totalPeakBytes = mainStackPeakBytes,
                    )
                    if (mainStackPeakBytes > policy.mainStackReservationBytes) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_STACK_BUDGET_EXCEEDED,
                            span = null,
                            summary = "Post-link peak main stack including ISR/STKALIGN overhead ($mainStackPeakBytes B) exceeds mainStackReservationBytes (${policy.mainStackReservationBytes} B) by ${mainStackPeakBytes - policy.mainStackReservationBytes} byte(s)",
                            callPath = worstPath.path,
                            remediationHint = "Increase mainStackReservationBytes or shrink local frame buffers along the worst-case call path.",
                        )
                    }
                }
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic
            }
        }

        // 8. H4 + C3 + M3: Verify ALL SHF_ALLOC sections, alignment power-of-2, map cross-check, DMA banks, and highest RAM VMA end!
        if (elfAnalysis.unrecognizedAllocSections.isNotEmpty()) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                span = null,
                summary = "Linked ELF contains unrecognized SHF_ALLOC section(s): ${elfAnalysis.unrecognizedAllocSections.joinToString(", ") { "${it.name}(type=${it.type},size=${it.size})" }}",
                remediationHint = "All allocatable sections must be explicitly classified in the board accounting ledger.",
            )
        }

        val mapBySectionName = parsedMapSections.associateBy { it.name }
        var maxRamVmaEnd = policy.sramOrigin

        try {
            for (sec in elfAnalysis.sections) {
                if ((sec.flags and SHF_ALLOC) == 0L || sec.size == 0L) continue
                // M3: Validate addrAlign is 0 or power of 2
                if (sec.addrAlign != 0L && !StorageMath.isPowerOfTwo(sec.addrAlign)) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                        span = null,
                        summary = "ELF section '${sec.name}' has invalid non-power-of-two sh_addralign=${sec.addrAlign}",
                    )
                } else if (sec.addrAlign > 1L && (sec.addr % sec.addrAlign) != 0L) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                        span = null,
                        summary = "ELF section '${sec.name}' VMA 0x${sec.addr.toString(16)} is not aligned to ${sec.addrAlign} bytes",
                    )
                }

                val secEnd = StorageMath.checkedAdd(sec.addr, sec.size, null, "ELF section '${sec.name}' end")
                val isRamSection = sec.type == SHT_NOBITS || (sec.flags and SHF_WRITE) != 0L
                if (isRamSection) {
                    if (sec.addr < policy.sramOrigin || secEnd > sramEnd) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                            span = null,
                            summary = "RAM section '${sec.name}' [0x${sec.addr.toString(16)}..0x${secEnd.toString(16)}) exceeds SRAM [0x${policy.sramOrigin.toString(16)}..0x${sramEnd.toString(16)})",
                        )
                    }
                    if (secEnd > maxRamVmaEnd) maxRamVmaEnd = secEnd
                } else {
                    if (sec.addr < policy.flashOrigin || secEnd > flashEnd) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                            span = null,
                            summary = "Flash section '${sec.name}' [0x${sec.addr.toString(16)}..0x${secEnd.toString(16)}) exceeds Flash [0x${policy.flashOrigin.toString(16)}..0x${flashEnd.toString(16)})",
                        )
                    }
                }

                // C3: Cross-check against ld.lld --Map when map is present!
                if (parsedMapSections.isNotEmpty()) {
                    val ms = mapBySectionName[sec.name]
                    if (ms == null) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                            span = null,
                            summary = "ELF allocatable section '${sec.name}' missing from ld.lld --Map file",
                        )
                    } else {
                        if (ms.vma != sec.addr || ms.sizeBytes != sec.size) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                                span = null,
                                summary = "Linker map mismatch for section '${sec.name}': map=(vma=0x${ms.vma.toString(16)}, size=${ms.sizeBytes}) vs ELF=(vma=0x${sec.addr.toString(16)}, size=${sec.size})",
                            )
                        }
                        if (isRamSection && sec.type != SHT_NOBITS) {
                            val lmaEnd = StorageMath.checkedAdd(ms.lma, ms.sizeBytes, null, "map LMA end '${sec.name}'")
                            if (ms.lma < policy.flashOrigin || lmaEnd > flashEnd) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                                    span = null,
                                    summary = "Linker map section '${sec.name}' LMA [0x${ms.lma.toString(16)}..0x${lmaEnd.toString(16)}) exceeds Flash",
                                )
                            }
                        }
                    }
                }

                if (sec.name in policy.dmaBufferSections) {
                    val fitsDma = policy.dmaBanks.any { bank ->
                        sec.addr >= bank.startAddr && secEnd <= bank.endAddrExclusive
                    }
                    if (!fitsDma) {
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                            span = null,
                            summary = "DMA buffer section '${sec.name}' [0x${sec.addr.toString(16)}..0x${secEnd.toString(16)}) falls outside allowed DMA-accessible memory banks",
                            remediationHint = "Place DMA buffers inside a linker section mapped to an RP2040 DMA-accessible SRAM bank.",
                        )
                    }
                }
            }

            // Verify PT_LOAD segments LMA strictly in Flash using checked arithmetic
            for (seg in elfAnalysis.loadSegments) {
                if (seg.fileSize == 0L) continue
                val pEnd = StorageMath.checkedAdd(seg.paddr, seg.fileSize, null, "PT_LOAD paddr end")
                if (seg.paddr < policy.flashOrigin || pEnd > flashEnd) {
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                        span = null,
                        summary = "PT_LOAD segment LMA [0x${seg.paddr.toString(16)}..0x${pEnd.toString(16)}) exceeds Flash [0x${policy.flashOrigin.toString(16)}..0x${flashEnd.toString(16)})",
                    )
                }
            }
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
        }

        // 9. Single-assignment BoardAccountingLedger + actual highest RAM VMA collision check (H4)
        var ledger: BoardAccountingLedger? = null
        try {
            val textBytes = elfAnalysis.textBytes
            val rodataBytes = elfAnalysis.rodataBytes
            val dataInitFlashBytes = elfAnalysis.dataBytes
            val totalFlashBytes = StorageMath.checkedAdd(
                StorageMath.checkedAdd(textBytes, rodataBytes, null, "flash text+rodata"),
                dataInitFlashBytes,
                null,
                "total flash",
            )
            if (totalFlashBytes > policy.flashSizeBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                    span = null,
                    summary = "Total Flash usage ($totalFlashBytes B) exceeds flashSizeBytes (${policy.flashSizeBytes} B) by ${totalFlashBytes - policy.flashSizeBytes} byte(s)",
                )
            }

            val staticDataRamBytes = elfAnalysis.dataBytes
            val zeroedBssRamBytes = elfAnalysis.bssBytes
            val dedicatedScratchBytes = plan.regions
                .filter { it.kind == StorageRegionKind.ITERATION_SCRATCH && !it.inFunctionFrame }
                .fold(0L) { acc, r -> StorageMath.checkedAdd(acc, r.sizeBytes, null, "dedicated scratch") }

            var totalRamReserved = StorageMath.checkedAdd(staticDataRamBytes, zeroedBssRamBytes, null, "RAM static+bss")
            totalRamReserved = StorageMath.checkedAdd(totalRamReserved, dedicatedScratchBytes, null, "RAM + dedicated scratch")
            totalRamReserved = StorageMath.checkedAdd(totalRamReserved, policy.mainStackReservationBytes, null, "RAM + main stack")
            totalRamReserved = StorageMath.checkedAdd(totalRamReserved, policy.isrStackReservationBytes, null, "RAM + ISR stack")
            totalRamReserved = StorageMath.checkedAdd(totalRamReserved, policy.boardReservedRamBytes, null, "RAM + board reserved")

            // H4: Also check actual highest RAM VMA end (catching inter-section alignment gaps / stack collisions!)
            val highestStaticRamSpan = maxRamVmaEnd - policy.sramOrigin
            var physicalRamFootprint = StorageMath.checkedAdd(highestStaticRamSpan, dedicatedScratchBytes, null, "physical RAM + scratch")
            physicalRamFootprint = StorageMath.checkedAdd(physicalRamFootprint, policy.mainStackReservationBytes, null, "physical RAM + main stack")
            physicalRamFootprint = StorageMath.checkedAdd(physicalRamFootprint, policy.isrStackReservationBytes, null, "physical RAM + ISR stack")
            physicalRamFootprint = StorageMath.checkedAdd(physicalRamFootprint, policy.boardReservedRamBytes, null, "physical RAM + board reserved")

            val effectiveRamUsed = maxOf(totalRamReserved, physicalRamFootprint)
            if (effectiveRamUsed > policy.sramSizeBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_REGION_OR_ALIGNMENT_VIOLATION,
                    span = null,
                    summary = "Total reserved RAM ($effectiveRamUsed B; logical=$totalRamReserved B, VMA-span=$physicalRamFootprint B) exceeds sramSizeBytes (${policy.sramSizeBytes} B) by ${effectiveRamUsed - policy.sramSizeBytes} byte(s)",
                    remediationHint = "Reduce static data, alignment gaps, dedicated scratch, or stack reservations to fit within SRAM.",
                )
            }

            val verifiedScope = buildList {
                add("Kotl IR storage plan v${plan.planVersion} (${plan.allocations.size} site(s), plan_sha256=${plan.planFingerprintSha256.take(16)})")
                add("Independent StoragePlanValidator passed for exact IR, profile, contracts & compiler flags")
                add("Cryptographic '.note.kotl.build' ELF binding verified (0 loadable bytes)")
                add("Post-link ELF32 .stack_sizes peak main stack=${mainStackPeakBytes}B / reserved=${policy.mainStackReservationBytes}B (${effectiveStackBySym.size} function frame(s))")
                add("Single-assignment Flash=${totalFlashBytes}B/${policy.flashSizeBytes}B and RAM=${totalRamReserved}B/${policy.sramSizeBytes}B (frame scratch not double-counted)")
            }
            val trustedScope = buildList {
                add("Reviewed StorageBindingContracts (${contracts.size} bindings, contracts_sha256=${plan.contractsFingerprint.take(16)})")
                add("Linker script memory map (${policy.boardId}: Flash=${policy.flashSizeBytes}B @ 0x${policy.flashOrigin.toString(16)}, SRAM=${policy.sramSizeBytes}B @ 0x${policy.sramOrigin.toString(16)})")
                add("Target ISR+alignment frame assumption (${policy.isrEntryOverheadBytes}B entry + ${policy.isrHandlerMaxStackBytes}B handler x depth ${policy.maxNestedIsrDepth}, align=${policy.stackAlignmentBytes}B)")
                add("Indirect-call freedom relies on Kotl IR/C11 direct-call lowering and reviewed runtime contracts (binary disassembly of external objects not performed)")
                if (policy.trustedRuntimeFrameBounds.isNotEmpty()) {
                    add("Explicitly trusted runtime frame bounds: ${policy.trustedRuntimeFrameBounds.keys.sorted().joinToString(", ")}")
                }
            }
            val unverifiedScope = buildList {
                add("Evidence scope '${policy.evidenceScope.wireValue}' (${if (policy.evidenceScope == EvidenceScope.APPLICATION_ONLY) "application-only proof does NOT certify whole-image/SDK leak freedom" else "strict whole-image Tier 1 ELF symbol/stack accounting"})")
                add("Build mode '${policy.buildModeLabel}'")
                add("Physical ${policy.boardId} hardware execution & electrical timing (pending_hardware)")
                for (ext in policy.excludedExternalComponents) {
                    add("Excluded external component: $ext")
                }
                if (excludedExternalFunctions.isNotEmpty()) {
                    add("Excluded external function symbol(s): ${excludedExternalFunctions.joinToString(", ")}")
                }
                if (excludedExternalForbidden.isNotEmpty()) {
                    add("External SDK/RTOS allocator/stdio symbol(s) excluded from application-only scope: ${excludedExternalForbidden.joinToString(", ")}")
                }
            }

            ledger = BoardAccountingLedger(
                boardId = policy.boardId,
                targetTriple = policy.targetTriple,
                textBytes = textBytes,
                rodataBytes = rodataBytes,
                dataInitFlashBytes = dataInitFlashBytes,
                totalFlashBytes = totalFlashBytes,
                flashCapacityBytes = policy.flashSizeBytes,
                flashHeadroomBytes = policy.flashSizeBytes - totalFlashBytes,
                staticDataRamBytes = staticDataRamBytes,
                zeroedBssRamBytes = zeroedBssRamBytes,
                dedicatedScratchBytes = dedicatedScratchBytes,
                mainStackPeakBytes = mainStackPeakBytes,
                mainStackReservedBytes = policy.mainStackReservationBytes,
                isrStackPeakBytes = isrStackPeakBytes,
                isrStackReservedBytes = policy.isrStackReservationBytes,
                boardReservedRamBytes = policy.boardReservedRamBytes,
                totalRamReservedBytes = totalRamReserved,
                ramCapacityBytes = policy.sramSizeBytes,
                ramHeadroomBytes = policy.sramSizeBytes - totalRamReserved,
                verifiedKotlStorage = verifiedScope,
                trustedIntegrationAssumptions = trustedScope,
                unverifiedExternalBehavior = unverifiedScope,
                evidenceScope = policy.evidenceScope.wireValue,
            )
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
        }

        val passed = diagnostics.isEmpty()
        val humanReport = StorageReportWriter.formatHumanReport(
            title = "Kotl Phase 6 Post-Link Evidence Verification (${policy.boardId})",
            passed = passed,
            plan = plan,
            siteReports = siteReports,
            diagnostics = diagnostics,
            ledger = ledger,
            worstStackPath = worstStackPath,
            functionStackSizes = effectiveStackBySym,
        )
        val yamlReport = StorageReportWriter.emitYamlReport(
            passed = passed,
            plan = plan,
            siteReports = siteReports,
            diagnostics = diagnostics,
            ledger = ledger,
            worstStackPath = worstStackPath,
            functionStackSizes = effectiveStackBySym,
        )

        return PostLinkVerificationResult(
            passed = passed,
            diagnostics = diagnostics,
            elfAnalysis = elfAnalysis,
            parsedMapSections = parsedMapSections,
            worstCaseStackPath = worstStackPath,
            functionStackSizes = effectiveStackBySym,
            ledger = ledger,
            humanReport = humanReport,
            yamlReport = yamlReport,
        )
    }

    fun parseLldLinkerMap(mapText: String): List<LinkerMapSection> {
        val result = mutableListOf<LinkerMapSection>()
        val regex = Regex("""^\s*([0-9a-fA-F]+)\s+([0-9a-fA-F]+)\s+([0-9a-fA-F]+)\s+(\d+)\s+(\.[A-Za-z0-9_.\-]+)\s*$""")
        for (rawLine in mapText.lineSequence()) {
            val m = regex.matchEntire(rawLine) ?: continue
            val vma = m.groupValues[1].toLongOrNull(16) ?: continue
            val lma = m.groupValues[2].toLongOrNull(16) ?: continue
            val size = m.groupValues[3].toLongOrNull(16) ?: continue
            val align = m.groupValues[4].toLongOrNull() ?: 1L
            val name = m.groupValues[5]
            result += LinkerMapSection(
                name = name,
                vma = vma,
                lma = lma,
                sizeBytes = size,
                alignmentBytes = align,
            )
        }
        return result
    }

    /**
     * C1: Derive the linked C call graph directly from verified [IrModule] + [EmittedC11Unit]
     * (never trusting self-declared `plan.callGraphEdges`!).
     */
    private fun buildLinkedCCallGraphDirectlyFromIr(
        module: IrModule,
        emittedUnit: EmittedC11Unit,
        contracts: Map<String, StorageBindingContract>,
        definedFuncNames: Set<String>,
        resetEntry: String,
        globalInitEntry: String,
    ): Map<String, Set<String>> {
        val adj = LinkedHashMap<String, MutableSet<String>>()
        fun addEdge(from: String, to: String) {
            adj.getOrPut(from) { LinkedHashSet() }.add(to)
        }

        addEdge(resetEntry, globalInitEntry)
        addEdge(resetEntry, emittedUnit.entryCSymbol)

        val fnById = module.functions.associateBy { it.id }
        val intrinsicCSymById = module.intrinsics.associate { it.id to it.cSymbol }
        val callbackSlotById = module.callbackSlots.associateBy { it.slotId }
        val reachableFns = LinkedHashSet<String>()
        val q = ArrayDeque<String>()

        fun enqueue(fid: String) {
            if (fid in fnById && reachableFns.add(fid)) q.addLast(fid)
        }
        enqueue(module.entryFunctionId)
        for (g in module.globals) {
            val initId = g.initFunctionId ?: continue
            val initSym = emittedUnit.cSymbolByFunctionId[initId]
            if (initSym != null) addEdge(globalInitEntry, initSym)
            enqueue(initId)
        }

        while (q.isNotEmpty()) {
            val fid = q.removeFirst()
            val fn = fnById.getValue(fid)
            val callerSym = emittedUnit.cSymbolByFunctionId[fid] ?: continue
            val blockById = fn.blocks.associateBy { it.id }
            val visitedBlocks = LinkedHashSet<Int>()
            val bq = ArrayDeque<Int>()
            if (fn.blocks.isNotEmpty()) {
                visitedBlocks += fn.blocks.first().id
                bq.addLast(fn.blocks.first().id)
            }
            while (bq.isNotEmpty()) {
                val bid = bq.removeFirst()
                val blk = blockById[bid] ?: continue
                for (stmt in blk.statements) {
                    when (stmt) {
                        is IrStmt.Call -> {
                            val calleeSym = emittedUnit.cSymbolByFunctionId[stmt.targetFunctionId]
                            if (calleeSym != null) addEdge(callerSym, calleeSym)
                            enqueue(stmt.targetFunctionId)
                        }
                        is IrStmt.DispatchCallback -> {
                            val cbSlot = callbackSlotById[stmt.slotId]
                            if (cbSlot != null) {
                                for (h in cbSlot.handlers) {
                                    val hSym = emittedUnit.cSymbolByFunctionId[h.handlerFunctionId]
                                    if (hSym != null) addEdge(callerSym, hSym)
                                    enqueue(h.handlerFunctionId)
                                }
                            }
                        }
                        is IrStmt.IntrinsicCall -> {
                            val contract = contracts[stmt.intrinsicId]
                            val intrSym = contract?.cSymbol ?: intrinsicCSymById[stmt.intrinsicId]
                            if (intrSym != null) {
                                addEdge(callerSym, intrSym)
                                if (contract?.mayFault == true && "kotl_fault" in definedFuncNames) {
                                    addEdge(intrSym, "kotl_fault")
                                }
                                // M4: Tier 2 kotl_board_read_adc delegates to kotl_board_adc_read(0)
                                if (intrSym == "kotl_board_read_adc" && "kotl_board_adc_read" in definedFuncNames) {
                                    addEdge("kotl_board_read_adc", "kotl_board_adc_read")
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                when (val t = blk.terminator) {
                    is IrTerminator.Goto -> if (t.targetBlockId in blockById && visitedBlocks.add(t.targetBlockId)) bq.addLast(t.targetBlockId)
                    is IrTerminator.Branch -> {
                        if (t.trueBlockId in blockById && visitedBlocks.add(t.trueBlockId)) bq.addLast(t.trueBlockId)
                        if (t.falseBlockId in blockById && visitedBlocks.add(t.falseBlockId)) bq.addLast(t.falseBlockId)
                    }
                    is IrTerminator.Switch -> {
                        for ((_, targetId) in t.cases) {
                            if (targetId in blockById && visitedBlocks.add(targetId)) bq.addLast(targetId)
                        }
                        if (t.defaultBlockId in blockById && visitedBlocks.add(t.defaultBlockId)) bq.addLast(t.defaultBlockId)
                    }
                    else -> Unit
                }
            }
        }

        if (emittedUnit.faultSites.isNotEmpty() && "kotl_fault" in definedFuncNames) {
            for (fnSym in emittedUnit.cSymbolByFunctionId.values) {
                addEdge(fnSym, "kotl_fault")
            }
        }
        // H4: Account strictly for exact emittedHelperSymbols (NO open prefix wildcard!) and wire
        // exact helperCallEdges (e.g., kotl_fmt_i64 -> kotl_fmt_u64, faulting helpers -> kotl_fault)!
        for (helperSym in emittedUnit.emittedHelperSymbols) {
            if (helperSym in definedFuncNames) {
                for (fnSym in emittedUnit.cSymbolByFunctionId.values) {
                    if (fnSym != helperSym) addEdge(fnSym, helperSym)
                }
            }
        }
        for ((fromHelper, targets) in emittedUnit.helperCallEdges) {
            if (fromHelper in definedFuncNames) {
                for (toSym in targets) {
                    if (toSym in definedFuncNames) addEdge(fromHelper, toSym)
                }
            }
        }
        return adj
    }

    /**
     * H4: Computes worst-case stack path over the linked call graph; FAILS CLOSED on any cycle!
     */
    private fun computeWorstCaseStackPath(
        root: String,
        cCallGraph: Map<String, Set<String>>,
        definedFuncNames: Set<String>,
        stackBySym: Map<String, Long>,
        stackAlign: Long,
        diagnostics: MutableList<StorageDiagnostic>,
    ): CallPathStackBreakdown {
        val memo = HashMap<String, CallPathStackBreakdown>()

        fun dfs(sym: String, visiting: MutableSet<String>, pathStack: MutableList<String>): CallPathStackBreakdown {
            memo[sym]?.let { return it }
            if (!visiting.add(sym)) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE,
                    span = null,
                    summary = "Post-link call-graph cycle detected involving '$sym': ${(pathStack + sym).joinToString(" -> ")}",
                    callPath = pathStack + sym,
                    remediationHint = "Recursive call graphs cannot be certified with a finite post-link stack bound.",
                )
                return CallPathStackBreakdown(listOf(sym), 0L, 0L, 0L, 0L)
            }

            pathStack += sym
            val isPresent = sym in definedFuncNames
            val ownRaw = if (isPresent) stackBySym[sym] ?: 0L else 0L
            val ownAligned = if (ownRaw == 0L) 0L else StorageMath.checkedAlignUp(ownRaw, stackAlign, null, "stack align '$sym'")

            var bestChild: CallPathStackBreakdown? = null
            for (callee in cCallGraph[sym].orEmpty()) {
                val cand = dfs(callee, visiting, pathStack)
                if (bestChild == null || cand.alignedFrameBytes > bestChild.alignedFrameBytes) {
                    bestChild = cand
                }
            }
            pathStack.removeAt(pathStack.lastIndex)
            visiting.remove(sym)

            val pathPrefix = if (isPresent) listOf(sym) else emptyList()
            val res = if (bestChild == null) {
                CallPathStackBreakdown(
                    path = pathPrefix,
                    rawFrameBytes = ownRaw,
                    alignedFrameBytes = ownAligned,
                    isrOverheadBytes = 0L,
                    totalPeakBytes = ownAligned,
                )
            } else {
                val totalRaw = StorageMath.checkedAdd(ownRaw, bestChild.rawFrameBytes, null, "raw stack path")
                val totalAligned = StorageMath.checkedAdd(ownAligned, bestChild.alignedFrameBytes, null, "aligned stack path")
                CallPathStackBreakdown(
                    path = pathPrefix + bestChild.path,
                    rawFrameBytes = totalRaw,
                    alignedFrameBytes = totalAligned,
                    isrOverheadBytes = 0L,
                    totalPeakBytes = totalAligned,
                )
            }
            memo[sym] = res
            return res
        }

        return dfs(root, mutableSetOf(), mutableListOf())
    }
}
