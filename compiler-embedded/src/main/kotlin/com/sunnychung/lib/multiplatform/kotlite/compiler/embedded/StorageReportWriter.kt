package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalysisResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnostic
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlan
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageSiteReport

/**
 * Exact post-link worst-case stack breakdown along a single call path.
 */
data class CallPathStackBreakdown(
    val path: List<String>,
    val rawFrameBytes: Long,
    val alignedFrameBytes: Long,
    val isrOverheadBytes: Long,
    val totalPeakBytes: Long,
)

/**
 * Single-assignment per-region board memory accounting ledger (design spec §8 & §9).
 *
 * Every byte in Flash and RAM is assigned to exactly one category; frame-resident scratch
 * already included in post-link `.stack_sizes` is NEVER double-counted in [dedicatedScratchBytes].
 *
 * Separately labels the three release evidence scopes (spec line 458):
 * - [verifiedKotlStorage]
 * - [trustedIntegrationAssumptions]
 * - [unverifiedExternalBehavior]
 */
data class BoardAccountingLedger(
    val boardId: String,
    val targetTriple: String,
    // Flash accounting (bytes)
    val textBytes: Long,
    val rodataBytes: Long,
    val dataInitFlashBytes: Long,
    val totalFlashBytes: Long,
    val flashCapacityBytes: Long,
    val flashHeadroomBytes: Long,
    // RAM accounting (bytes)
    val staticDataRamBytes: Long,
    val zeroedBssRamBytes: Long,
    val dedicatedScratchBytes: Long,
    val mainStackPeakBytes: Long,
    val mainStackReservedBytes: Long,
    val isrStackPeakBytes: Long,
    val isrStackReservedBytes: Long,
    val boardReservedRamBytes: Long,
    val totalRamReservedBytes: Long,
    val ramCapacityBytes: Long,
    val ramHeadroomBytes: Long,
    // Three required separate evidence scope labels
    val verifiedKotlStorage: List<String>,
    val trustedIntegrationAssumptions: List<String>,
    val unverifiedExternalBehavior: List<String>,
    val evidenceScope: String = "whole-image-strict",
)

/**
 * Produces both concise human-readable storage reports and strict LF-only YAML 1.2 machine
 * reports (`---\n` ... `\n...\n`, final 4 bytes `2e 2e 2e 0a`) for Phase 6 storage analysis,
 * independent plan validation, and post-link board evidence.
 */
object StorageReportWriter {

    fun formatHumanReport(
        title: String,
        passed: Boolean,
        plan: StoragePlan?,
        siteReports: List<StorageSiteReport>,
        diagnostics: List<StorageDiagnostic>,
        ledger: BoardAccountingLedger? = null,
        worstStackPath: CallPathStackBreakdown? = null,
        functionStackSizes: Map<String, Long> = emptyMap(),
    ): String {
        val sb = StringBuilder(2048)
        sb.append("=== ").append(title).append(" ===\n")
        sb.append("Status: ").append(if (passed) "VERIFIED" else "REJECTED").append('\n')

        if (plan != null) {
            sb.append("Plan version: ").append(plan.planVersion).append('\n')
            sb.append("Obligations verified: ").append(plan.obligationsVerified).append('\n')
            sb.append("Fingerprints:\n")
            sb.append("  plan_sha256:      ").append(plan.planFingerprintSha256).append('\n')
            sb.append("  ir_sha256:        ").append(plan.irFingerprintSha256).append('\n')
            sb.append("  profile_sha256:   ").append(plan.targetProfileSha256).append('\n')
            sb.append("  flags_sha256:     ").append(plan.compilerFlagsFingerprint).append('\n')
            sb.append("  contracts_sha256: ").append(plan.contractsFingerprint).append('\n')
            sb.append("IR Storage Peaks:\n")
            sb.append("  peak_static_bytes:          ").append(plan.peakStaticBytes).append('\n')
            sb.append("  peak_scratch_bytes:         ").append(plan.peakScratchBytes).append('\n')
            sb.append("  max_estimated_ir_frame:     ").append(plan.maxEstimatedIrFrameBytes).append('\n')
        }

        if (siteReports.isNotEmpty()) {
            sb.append("Per-Site Storage Reports (").append(siteReports.size).append("):\n")
            for (r in siteReports) {
                val o = r.origin
                val p = r.planned
                val loc = "${o.span.file}:${o.span.line}"
                sb.append("  - ").append(o.siteId).append(" @ ").append(loc)
                    .append(" scope=").append(o.scope.name)
                    .append(" bytes=").append(o.totalBytes)
                    .append(" align=").append(o.alignmentBytes)
                if (p != null) {
                    sb.append(" region=").append(p.region)
                        .append(" offset=").append(p.offsetBytes)
                        .append(" live=[").append(p.liveStartPoint).append("..").append(p.liveEndPoint).append(']')
                    if (p.reusableSlotGroup != null) {
                        sb.append(" reuse_group=").append(p.reusableSlotGroup)
                    }
                }
                sb.append('\n')
                sb.append("      safe_access: ").append(if (r.obligations.safeAccess.satisfied) "PASS" else "FAIL")
                    .append(" (").append(r.obligations.safeAccess.evidence).append(")\n")
                sb.append("      reclamation: ").append(if (r.obligations.reclamation.satisfied) "PASS" else "FAIL")
                    .append(" (").append(r.obligations.reclamation.evidence).append(")\n")
                sb.append("      capacity:    ").append(if (r.obligations.capacity.satisfied) "PASS" else "FAIL")
                    .append(" (").append(r.obligations.capacity.evidence).append(")\n")
            }
        }

        if (worstStackPath != null) {
            sb.append("Post-Link Call-Graph Peak Stack:\n")
            sb.append("  worst_path:    ").append(worstStackPath.path.joinToString(" -> ")).append('\n')
            sb.append("  raw_frames:    ").append(worstStackPath.rawFrameBytes).append(" B\n")
            sb.append("  aligned_stack: ").append(worstStackPath.alignedFrameBytes).append(" B\n")
            sb.append("  isr_overhead:  ").append(worstStackPath.isrOverheadBytes).append(" B\n")
            sb.append("  total_peak:    ").append(worstStackPath.totalPeakBytes).append(" B\n")
        }

        if (functionStackSizes.isNotEmpty()) {
            sb.append("Measured Function Stack Sizes (.stack_sizes):\n")
            for (k in functionStackSizes.keys.sorted()) {
                sb.append("  - ").append(k).append(": ").append(functionStackSizes.getValue(k)).append(" B\n")
            }
        }

        if (ledger != null) {
            sb.append("Board Accounting Ledger (").append(ledger.boardId).append(", ").append(ledger.targetTriple).append(", scope=").append(ledger.evidenceScope).append("):\n")
            sb.append("  Flash:\n")
            sb.append("    text_bytes:            ").append(ledger.textBytes).append('\n')
            sb.append("    rodata_bytes:          ").append(ledger.rodataBytes).append('\n')
            sb.append("    data_init_flash_bytes: ").append(ledger.dataInitFlashBytes).append('\n')
            sb.append("    total_flash_bytes:     ").append(ledger.totalFlashBytes).append(" / ").append(ledger.flashCapacityBytes).append('\n')
            sb.append("    flash_headroom_bytes:  ").append(ledger.flashHeadroomBytes).append('\n')
            sb.append("  RAM:\n")
            sb.append("    static_data_ram_bytes:   ").append(ledger.staticDataRamBytes).append('\n')
            sb.append("    zeroed_bss_ram_bytes:    ").append(ledger.zeroedBssRamBytes).append('\n')
            sb.append("    dedicated_scratch_bytes: ").append(ledger.dedicatedScratchBytes).append('\n')
            sb.append("    main_stack_peak_bytes:   ").append(ledger.mainStackPeakBytes).append(" (reserved ").append(ledger.mainStackReservedBytes).append(")\n")
            sb.append("    isr_stack_peak_bytes:    ").append(ledger.isrStackPeakBytes).append(" (reserved ").append(ledger.isrStackReservedBytes).append(")\n")
            sb.append("    board_reserved_ram:      ").append(ledger.boardReservedRamBytes).append('\n')
            sb.append("    total_ram_reserved:      ").append(ledger.totalRamReservedBytes).append(" / ").append(ledger.ramCapacityBytes).append('\n')
            sb.append("    ram_headroom_bytes:      ").append(ledger.ramHeadroomBytes).append('\n')
            sb.append("  Evidence Scopes:\n")
            sb.append("    verified_kotl_storage: ").append(ledger.verifiedKotlStorage.joinToString("; ")).append('\n')
            sb.append("    trusted_integration_assumptions: ").append(ledger.trustedIntegrationAssumptions.joinToString("; ")).append('\n')
            sb.append("    unverified_external_behavior: ").append(ledger.unverifiedExternalBehavior.joinToString("; ")).append('\n')
        }

        if (diagnostics.isNotEmpty()) {
            sb.append("Diagnostics (").append(diagnostics.size).append("):\n")
            for (d in diagnostics) {
                sb.append(d.format()).append('\n')
            }
        }
        return sb.toString()
    }

    fun formatHumanReport(
        title: String,
        result: StorageAnalysisResult,
    ): String = formatHumanReport(
        title = title,
        passed = result.passed,
        plan = result.plan,
        siteReports = result.siteReports,
        diagnostics = result.diagnostics,
    )

    fun emitYamlReport(
        passed: Boolean,
        plan: StoragePlan?,
        siteReports: List<StorageSiteReport>,
        diagnostics: List<StorageDiagnostic>,
        ledger: BoardAccountingLedger? = null,
        worstStackPath: CallPathStackBreakdown? = null,
        functionStackSizes: Map<String, Long> = emptyMap(),
    ): String {
        val root = LinkedHashMap<String, YamlVal>()
        root["format"] = YamlVal.Num(1)
        root["kind"] = YamlVal.Str("kotl-storage-verification-report")
        root["status"] = YamlVal.Str(if (passed) "verified" else "rejected")

        if (plan != null) {
            root["plan_version"] = YamlVal.Num(plan.planVersion.toLong())
            root["obligations_verified"] = YamlVal.Bool(plan.obligationsVerified)
            root["fingerprints"] = YamlVal.Map.of(
                "plan_sha256" to YamlVal.Str(plan.planFingerprintSha256),
                "ir_sha256" to YamlVal.Str(plan.irFingerprintSha256),
                "target_profile_sha256" to YamlVal.Str(plan.targetProfileSha256),
                "compiler_flags_sha256" to YamlVal.Str(plan.compilerFlagsFingerprint),
                "contracts_sha256" to YamlVal.Str(plan.contractsFingerprint),
            )
            root["ir_peaks"] = YamlVal.Map.of(
                "peak_static_bytes" to YamlVal.Num(plan.peakStaticBytes),
                "peak_scratch_bytes" to YamlVal.Num(plan.peakScratchBytes),
                "max_estimated_ir_frame_bytes" to YamlVal.Num(plan.maxEstimatedIrFrameBytes),
            )
            root["regions"] = YamlVal.Seq(
                plan.regions.map { r ->
                    YamlVal.Map.of(
                        "name" to YamlVal.Str(r.name),
                        "kind" to YamlVal.Str(r.kind.name),
                        "owner_function_id" to (r.ownerFunctionId?.let { YamlVal.Str(it) } ?: YamlVal.Null),
                        "size_bytes" to YamlVal.Num(r.sizeBytes),
                        "alignment_bytes" to YamlVal.Num(r.alignmentBytes),
                        "capacity_limit_bytes" to YamlVal.Num(r.capacityLimitBytes),
                        "in_function_frame" to YamlVal.Bool(r.inFunctionFrame),
                    )
                }
            )
            root["allocations"] = YamlVal.Seq(
                plan.allocations.map { a ->
                    YamlVal.Map.of(
                        "site_id" to YamlVal.Str(a.siteId),
                        "scope" to YamlVal.Str(a.scope.name),
                        "region" to YamlVal.Str(a.region),
                        "offset_bytes" to YamlVal.Num(a.offsetBytes),
                        "size_bytes" to YamlVal.Num(a.sizeBytes),
                        "alignment_bytes" to YamlVal.Num(a.alignmentBytes),
                        "live_start_point" to YamlVal.Num(a.liveStartPoint.toLong()),
                        "live_end_point" to YamlVal.Num(a.liveEndPoint.toLong()),
                        "reusable_slot_group" to (a.reusableSlotGroup?.let { YamlVal.Str(it) } ?: YamlVal.Null),
                        "owner_function_id" to YamlVal.Str(a.ownerFunctionId),
                        "zero_initialized_on_reuse" to YamlVal.Bool(a.zeroInitializedOnReuse),
                        "in_function_frame" to YamlVal.Bool(a.inFunctionFrame),
                        "file" to YamlVal.Str(a.span.file),
                        "line" to YamlVal.Num(a.span.line.toLong()),
                    )
                }
            )
            root["call_graph_edges"] = YamlVal.Seq(
                plan.callGraphEdges.map { e ->
                    YamlVal.Map.of(
                        "caller_id" to YamlVal.Str(e.callerId),
                        "callee_id" to YamlVal.Str(e.calleeId),
                        "is_intrinsic" to YamlVal.Bool(e.isIntrinsic),
                        "in_loop" to YamlVal.Bool(e.inLoop),
                        "file" to YamlVal.Str(e.callSiteSpan.file),
                        "line" to YamlVal.Num(e.callSiteSpan.line.toLong()),
                    )
                }
            )
        } else {
            root["plan_version"] = YamlVal.Null
            root["obligations_verified"] = YamlVal.Bool(false)
        }

        root["sites"] = YamlVal.Seq(
            siteReports.map { r ->
                val o = r.origin
                YamlVal.Map.of(
                    "site_id" to YamlVal.Str(o.siteId),
                    "function_id" to YamlVal.Str(o.functionId),
                    "file" to YamlVal.Str(o.span.file),
                    "line" to YamlVal.Num(o.span.line.toLong()),
                    "scope" to YamlVal.Str(o.scope.name),
                    "element_count" to YamlVal.Num(o.elementCount),
                    "element_size_bytes" to YamlVal.Num(o.elementSizeBytes),
                    "transitive_payload_bytes" to YamlVal.Num(o.transitivePayloadBytes),
                    "alignment_bytes" to YamlVal.Num(o.alignmentBytes),
                    "total_bytes" to YamlVal.Num(o.totalBytes),
                    "obligations" to YamlVal.Map.of(
                        "safe_access" to YamlVal.Bool(r.obligations.safeAccess.satisfied),
                        "reclamation" to YamlVal.Bool(r.obligations.reclamation.satisfied),
                        "capacity" to YamlVal.Bool(r.obligations.capacity.satisfied),
                    ),
                )
            }
        )

        if (worstStackPath != null) {
            root["post_link_peak_stack"] = YamlVal.Map.of(
                "worst_path" to YamlVal.Seq(worstStackPath.path.map { YamlVal.Str(it) }),
                "raw_frame_bytes" to YamlVal.Num(worstStackPath.rawFrameBytes),
                "aligned_frame_bytes" to YamlVal.Num(worstStackPath.alignedFrameBytes),
                "isr_overhead_bytes" to YamlVal.Num(worstStackPath.isrOverheadBytes),
                "total_peak_bytes" to YamlVal.Num(worstStackPath.totalPeakBytes),
            )
        }

        if (functionStackSizes.isNotEmpty()) {
            root["measured_stack_sizes"] = YamlVal.Seq(
                functionStackSizes.keys.sorted().map { fn ->
                    YamlVal.Map.of(
                        "function" to YamlVal.Str(fn),
                        "stack_bytes" to YamlVal.Num(functionStackSizes.getValue(fn)),
                    )
                }
            )
        }

        if (ledger != null) {
            root["board_accounting_ledger"] = YamlVal.Map.of(
                "board_id" to YamlVal.Str(ledger.boardId),
                "target_triple" to YamlVal.Str(ledger.targetTriple),
                "evidence_scope" to YamlVal.Str(ledger.evidenceScope),
                "flash" to YamlVal.Map.of(
                    "text_bytes" to YamlVal.Num(ledger.textBytes),
                    "rodata_bytes" to YamlVal.Num(ledger.rodataBytes),
                    "data_init_flash_bytes" to YamlVal.Num(ledger.dataInitFlashBytes),
                    "total_flash_bytes" to YamlVal.Num(ledger.totalFlashBytes),
                    "flash_capacity_bytes" to YamlVal.Num(ledger.flashCapacityBytes),
                    "flash_headroom_bytes" to YamlVal.Num(ledger.flashHeadroomBytes),
                ),
                "ram" to YamlVal.Map.of(
                    "static_data_ram_bytes" to YamlVal.Num(ledger.staticDataRamBytes),
                    "zeroed_bss_ram_bytes" to YamlVal.Num(ledger.zeroedBssRamBytes),
                    "dedicated_scratch_bytes" to YamlVal.Num(ledger.dedicatedScratchBytes),
                    "main_stack_peak_bytes" to YamlVal.Num(ledger.mainStackPeakBytes),
                    "main_stack_reserved_bytes" to YamlVal.Num(ledger.mainStackReservedBytes),
                    "isr_stack_peak_bytes" to YamlVal.Num(ledger.isrStackPeakBytes),
                    "isr_stack_reserved_bytes" to YamlVal.Num(ledger.isrStackReservedBytes),
                    "board_reserved_ram_bytes" to YamlVal.Num(ledger.boardReservedRamBytes),
                    "total_ram_reserved_bytes" to YamlVal.Num(ledger.totalRamReservedBytes),
                    "ram_capacity_bytes" to YamlVal.Num(ledger.ramCapacityBytes),
                    "ram_headroom_bytes" to YamlVal.Num(ledger.ramHeadroomBytes),
                ),
                "evidence_scopes" to YamlVal.Map.of(
                    "verified_kotl_storage" to YamlVal.Seq(ledger.verifiedKotlStorage.map { YamlVal.Str(it) }),
                    "trusted_integration_assumptions" to YamlVal.Seq(ledger.trustedIntegrationAssumptions.map { YamlVal.Str(it) }),
                    "unverified_external_behavior" to YamlVal.Seq(ledger.unverifiedExternalBehavior.map { YamlVal.Str(it) }),
                ),
            )
        }

        root["diagnostics"] = YamlVal.Seq(
            diagnostics.map { d ->
                YamlVal.Map.of(
                    "code" to YamlVal.Str(d.code),
                    "file" to (d.span?.file?.let { YamlVal.Str(it) } ?: YamlVal.Null),
                    "line" to (d.span?.line?.let { YamlVal.Num(it.toLong()) } ?: YamlVal.Null),
                    "summary" to YamlVal.Str(d.summary),
                    "origin_detail" to (d.originDetail?.let { YamlVal.Str(it) } ?: YamlVal.Null),
                    "retention_detail" to (d.retentionDetail?.let { YamlVal.Str(it) } ?: YamlVal.Null),
                    "call_path" to YamlVal.Seq(d.callPath.map { YamlVal.Str(it) }),
                    "remediation_hint" to (d.remediationHint?.let { YamlVal.Str(it) } ?: YamlVal.Null),
                )
            }
        )

        return Yaml12Writer.emit(YamlVal.Map(root))
    }

    fun emitYamlReport(result: StorageAnalysisResult): String = emitYamlReport(
        passed = result.passed,
        plan = result.plan,
        siteReports = result.siteReports,
        diagnostics = result.diagnostics,
    )
}
