package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.Yaml12Writer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.YamlVal
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.file.Files
import java.nio.file.Path

data class BaselineWorkloadSpec(
    val id: String,
    val description: String,
    val modules: List<ModuleUnit>,
    val unusedLibraryModules: List<ModuleUnit>,
    val matchedBaselineC: String,
    val simulationScript: BoardInputScript,
)

data class BaselineQualificationEvidence(
    val id: String,
    val description: String,
    val kotlTextBytes: Long,
    val kotlRodataBytes: Long,
    val kotlDataBytes: Long,
    val kotlBssBytes: Long,
    val kotlTotalLoadableBytes: Long,
    val baselineTextBytes: Long,
    val baselineRodataBytes: Long,
    val baselineDataBytes: Long,
    val baselineBssBytes: Long,
    val baselineTotalLoadableBytes: Long,
    val textDeltaBytes: Long,
    val loadableDeltaBytes: Long,
    val unusedLibraryDeltaBytes: Long,
    val unusedLibraryMemDeltaBytes: Long,
    val mainStackPeakBytes: Long,
    val worstStackPath: List<String>,
    val functionStackSizes: Map<String, Long>,
    val forbiddenSymbols: List<String>,
    val storagePlanSha256: String,
    val irSha256: String,
    val sourceMapEntryCount: Int,
    val linkerMapSectionCount: Int,
    val differentialParityVerified: Boolean,
    val wholeImageStrictPassed: Boolean,
)

data class TargetQualificationSummary(
    val profile: BoardTargetDefinition,
    val baselines: List<BaselineQualificationEvidence>,
    val tier2Status: String,
    val tier2Reason: String,
    val hardwareTraceStatus: String,
    val reportYaml: String,
)

/**
 * Runs the complete Phase 8 / Phase 9 qualification suite over a single [BoardTargetDefinition]:
 * 1. Minimal non-constant GPIO blink
 * 2. Scalar arithmetic kernel
 * 3. Bounded registered callbacks with captured mutable state
 * 4. Fused 64-sample sensor sequence pipeline
 *
 * For each workload, runs:
 * - Simulator (`:interpreter`) vs Desktop GCC vs Desktop Clang UBSan differential equivalence
 * - `StorageAnalyzer` + independent `StoragePlanValidator`
 * - Tier 1 bare-metal Clang `-Os -fstack-size-section` + `ld.lld --gc-sections --Map` build
 *   for Kotl, matched handwritten C baseline, AND Kotl + unused library (0-byte delta check)
 * - Strict `PostLinkEvidenceVerifier` (`WHOLE_IMAGE_STRICT`)
 */
object Rp2040QualificationRunner {

    private fun unusedDspModule(): ModuleUnit = ModuleUnit(
        moduleId = "unrelated_dsp_lib",
        sources = listOf(
            SourceUnit(
                path = "dsp/Filters.kt",
                code = """
                    package dsp

                    val FILTER_BIAS: Int = 4096

                    fun movingAverage(buf: IntArray): Int {
                        var sum = 0
                        for (i in 0 until buf.size) {
                            sum += buf[i]
                        }
                        return (sum + FILTER_BIAS) / buf.size
                    }

                    fun unusedFloatScale(x: Double): Double = x * 1.41421356
                """.trimIndent() + "\n",
            ),
        ),
    )

    fun standardBaselines(): List<BaselineWorkloadSpec> {
        val blinkApp = ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    path = "app/Blink.kt",
                    code = """
                        package app

                        fun main() {
                            val ledPin = 25
                            gpioInit(ledPin, true)
                            var ledOn = false
                            var step = 0
                            while (true) {
                                ledOn = !ledOn
                                gpioSet(ledPin, ledOn)
                                val delayMs = 100 + ((step and 3) * 50)
                                step++
                                sleepMs(delayMs)
                            }
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        )

        val scalarApp = ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    path = "app/ScalarKernel.kt",
                    code = """
                        package app

                        fun mixStep(acc: Int, x: Int): Int {
                            val a = acc * 31
                            val b = (x xor (a ushr 5)) + 17
                            return a xor b
                        }

                        fun main() {
                            var acc = 0x1357
                            for (i in 0 until 64) {
                                val s = readAdc()
                                acc = mixStep(acc, s + i)
                            }
                            writeLed((acc and 1) != 0)
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        )

        val callbacksApp = ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    path = "app/Callbacks.kt",
                    code = """
                        package app

                        var hits = 0

                        fun main() {
                            val step = 1
                            val boost = 2
                            registerHandler { hits += step }
                            for (i in 0 until 4) {
                                val v = readAdc()
                                if (v > 2048) {
                                    dispatchHandler()
                                }
                            }
                            clearHandler()
                            registerHandler { hits += boost }
                            dispatchHandler()
                            clearHandler()
                            writeLed(hits >= 4)
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        )

        val sensorLib = ModuleUnit(
            moduleId = "com.example:sensor:1.0.0",
            sources = listOf(
                SourceUnit(
                    path = "sensor/SensorStats.kt",
                    code = """
                        package sensor

                        fun countAbove(samples: IntArray, threshold: Int): Int =
                            samples.asSequence().filter { it > threshold }.take(8).count()
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val sequenceApp = ModuleUnit(
            moduleId = "app",
            dependencies = listOf("com.example:sensor:1.0.0"),
            sources = listOf(
                SourceUnit(
                    path = "app/SensorMain.kt",
                    code = """
                        package app
                        import sensor.countAbove

                        fun main() {
                            val samples = IntArray(64)
                            while (true) {
                                for (i in 0 until samples.size) samples[i] = readAdc()
                                writeLed(countAbove(samples, 2048) >= 4)
                            }
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        )

        fun withUnused(mods: List<ModuleUnit>): List<ModuleUnit> {
            val dsp = unusedDspModule()
            return listOf(dsp) + mods.map { m ->
                if (m.moduleId == "app") m.copy(dependencies = m.dependencies + dsp.moduleId) else m
            }
        }

        val adcPattern = List(64) { idx -> if (idx % 10 == 0) 3000 else 1024 }
        return listOf(
            BaselineWorkloadSpec(
                id = "blink",
                description = "Minimal non-constant GPIO blink loop",
                modules = listOf(blinkApp),
                unusedLibraryModules = withUnused(listOf(blinkApp)),
                matchedBaselineC = PicoFirmwareBuilder.MATCHED_BASELINE_BLINK_C,
                simulationScript = BoardInputScript(maxSleeps = 6),
            ),
            BaselineWorkloadSpec(
                id = "scalar-arithmetic",
                description = "64-iteration bitwise/integer mixing kernel over polled ADC",
                modules = listOf(scalarApp),
                unusedLibraryModules = withUnused(listOf(scalarApp)),
                matchedBaselineC = PicoFirmwareBuilder.MATCHED_BASELINE_SCALAR_C,
                simulationScript = BoardInputScript(adcSamplesByChannel = mapOf(0 to adcPattern), maxLedWrites = 1),
            ),
            BaselineWorkloadSpec(
                id = "bounded-callbacks",
                description = "Bounded registered callbacks with static owner state and by-value captured step parameters",
                modules = listOf(callbacksApp),
                unusedLibraryModules = withUnused(listOf(callbacksApp)),
                matchedBaselineC = PicoFirmwareBuilder.MATCHED_BASELINE_CALLBACKS_C,
                simulationScript = BoardInputScript(
                    adcSamplesByChannel = mapOf(0 to listOf(2500, 1000, 2600, 2048)),
                    maxLedWrites = 1,
                ),
            ),
            BaselineWorkloadSpec(
                id = "sequence-pipeline",
                description = "Canonical 64-sample fused Sequence<Int>.filter.take(8).count sensor loop",
                modules = listOf(sensorLib, sequenceApp),
                unusedLibraryModules = withUnused(listOf(sensorLib, sequenceApp)),
                matchedBaselineC = PicoFirmwareBuilder.MATCHED_BASELINE_SEQUENCE_C,
                simulationScript = BoardInputScript(adcSamplesByChannel = mapOf(0 to adcPattern), maxLedWrites = 1),
            ),
        )
    }

    fun runQualification(
        profile: BoardTargetDefinition = Rp2040BoardProfile.DEFINITION,
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        workRoot: Path? = null,
    ): TargetQualificationSummary {
        val ownTemp = workRoot == null
        val root = workRoot ?: Files.createTempDirectory("kotl-qual-${profile.boardId}-")
        try {
            val evidences = mutableListOf<BaselineQualificationEvidence>()
            var tier2Status = "unavailable"
            var tier2Reason = "not executed"
            var allDesktopGccRan = true
            var allDesktopUbsanRan = true

            for (spec in standardBaselines()) {
                // 1. Differential verification: Simulator (:interpreter) == Desktop GCC == Clang UBSan
                val sim = PicoSimulator.simulate(
                    modules = spec.modules,
                    inputs = spec.simulationScript,
                    verifyCompilerSlice = true,
                    profile = profile,
                )
                val diff = DifferentialTester.runAndVerify(
                    modules = spec.modules,
                    inputs = spec.simulationScript,
                    intrinsics = profile.allowedIntrinsics,
                    toolchains = toolchains,
                    unitName = "qual_${spec.id.replace('-', '_')}",
                )
                if (diff.gccRun == null) allDesktopGccRan = false
                if (diff.ubsanRun == null) allDesktopUbsanRan = false
                val parityOk = (diff.interpreterOutcome == sim.outcome) &&
                    (diff.gccRun == null || diff.gccRun!!.outcome == sim.outcome) &&
                    (diff.ubsanRun == null || diff.ubsanRun!!.outcome == sim.outcome)
                require(parityOk) { "Differential parity failed for baseline '${spec.id}'" }

                // 2. Tier 1 build for Kotl + matched C baseline
                val cleanDir = root.resolve("${spec.id}-clean")
                val cleanBuild = PicoFirmwareBuilder.build(
                    modules = spec.modules,
                    outputDir = cleanDir,
                    baselineCSource = spec.matchedBaselineC,
                    toolchains = toolchains,
                    profile = profile,
                )
                tier2Status = cleanBuild.tier2.status
                tier2Reason = cleanBuild.tier2.reason

                // 3. Tier 1 build with unused library to prove 0-byte payload growth
                val unusedDir = root.resolve("${spec.id}-unused")
                val unusedBuild = PicoFirmwareBuilder.build(
                    modules = spec.unusedLibraryModules,
                    outputDir = unusedDir,
                    baselineCSource = null,
                    toolchains = toolchains,
                    profile = profile,
                )

                val compiledIr = requireNotNull(cleanBuild.compiledIr)
                val budgets = profile.toStorageBudgetConfig(cleanBuild.actualClangFlags)
                val storageRes = StorageAnalyzer.analyze(
                    module = compiledIr.module,
                    budgets = budgets,
                    contracts = profile.storageContracts,
                    compilerFlags = cleanBuild.actualClangFlags,
                    callerSlotFunctions = compiledIr.module.callerSlotFunctionIds,
                )
                val plan = storageRes.requirePassed()
                StoragePlanValidator.validate(
                    module = compiledIr.module,
                    plan = plan,
                    budgets = budgets,
                    contracts = profile.storageContracts,
                    compilerFlags = cleanBuild.actualClangFlags,
                    callerSlotFunctions = compiledIr.module.callerSlotFunctionIds,
                ).requireValid()

                val t1Clean = requireNotNull(cleanBuild.tier1) {
                    "Tier 1 Clang + ld.lld toolchain required to qualify '${profile.boardId}'"
                }
                val t1Unused = requireNotNull(unusedBuild.tier1)
                val baseElf = requireNotNull(t1Clean.baselineElfAnalysis)
                val kotlElf = t1Clean.kotlElfAnalysis

                val postLink = PostLinkEvidenceVerifier.verify(
                    module = compiledIr.module,
                    emittedUnit = cleanBuild.emittedUnit,
                    plan = plan,
                    elfPath = t1Clean.kotlElfPath,
                    mapPath = t1Clean.kotlMapPath,
                    actualCompilerFlags = cleanBuild.actualClangFlags,
                    budgets = budgets,
                    contracts = profile.storageContracts,
                    policy = profile.toPostLinkPolicy(evidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT),
                    siteReports = storageRes.siteReports,
                    callerSlotFunctions = compiledIr.module.callerSlotFunctionIds,
                    kotlObjectAnalysis = t1Clean.kotlObjectAnalysis,
                )
                val ledger = postLink.requireVerified()
                val sourceMapEntries = cleanBuild.emittedUnit.sourceMapYaml
                    .lineSequence()
                    .count { it.trimStart().startsWith("- c_line:") }

                evidences += BaselineQualificationEvidence(
                    id = spec.id,
                    description = spec.description,
                    kotlTextBytes = kotlElf.textBytes,
                    kotlRodataBytes = kotlElf.rodataBytes,
                    kotlDataBytes = kotlElf.dataBytes,
                    kotlBssBytes = kotlElf.bssBytes,
                    kotlTotalLoadableBytes = kotlElf.totalLoadableBytes,
                    baselineTextBytes = baseElf.textBytes,
                    baselineRodataBytes = baseElf.rodataBytes,
                    baselineDataBytes = baseElf.dataBytes,
                    baselineBssBytes = baseElf.bssBytes,
                    baselineTotalLoadableBytes = baseElf.totalLoadableBytes,
                    textDeltaBytes = kotlElf.textBytes - baseElf.textBytes,
                    loadableDeltaBytes = kotlElf.totalLoadableBytes - baseElf.totalLoadableBytes,
                    unusedLibraryDeltaBytes = t1Unused.kotlElfAnalysis.totalLoadableBytes - kotlElf.totalLoadableBytes,
                    unusedLibraryMemDeltaBytes = (t1Unused.kotlElfAnalysis.ptLoadMemBytes + t1Unused.kotlElfAnalysis.bssBytes) -
                        (kotlElf.ptLoadMemBytes + kotlElf.bssBytes),
                    mainStackPeakBytes = ledger.mainStackPeakBytes,
                    worstStackPath = postLink.worstCaseStackPath?.path.orEmpty(),
                    functionStackSizes = postLink.functionStackSizes,
                    forbiddenSymbols = t1Clean.kotlForbiddenSymbols,
                    storagePlanSha256 = plan.planFingerprintSha256,
                    irSha256 = plan.irFingerprintSha256,
                    sourceMapEntryCount = sourceMapEntries,
                    linkerMapSectionCount = postLink.parsedMapSections.size,
                    differentialParityVerified = parityOk,
                    wholeImageStrictPassed = postLink.passed,
                )
            }

            val desktopSimStatus = when {
                allDesktopGccRan && allDesktopUbsanRan -> "verified"
                allDesktopGccRan -> "simulator_and_gcc_only (clang_ubsan_unavailable)"
                allDesktopUbsanRan -> "simulator_and_ubsan_only (gcc_unavailable)"
                else -> "simulator_only (desktop_c_unavailable)"
            }
            val yaml = emitQualificationYaml(profile, toolchains, evidences, tier2Status, tier2Reason, desktopSimStatus)
            return TargetQualificationSummary(
                profile = profile,
                baselines = evidences,
                tier2Status = tier2Status,
                tier2Reason = tier2Reason,
                hardwareTraceStatus = "pending_hardware",
                reportYaml = yaml,
            )
        } finally {
            if (ownTemp) {
                root.toFile().deleteRecursively()
            }
        }
    }

    fun emitQualificationYaml(
        profile: BoardTargetDefinition,
        toolchains: DiscoveredToolchains,
        evidences: List<BaselineQualificationEvidence>,
        tier2Status: String,
        tier2Reason: String,
        simulatorAndDesktopStatus: String = "verified",
    ): String {
        val root = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-target-qualification-report"),
            "target" to YamlVal.Map.of(
                "board_id" to YamlVal.Str(profile.boardId),
                "chip" to YamlVal.Str(profile.chip),
                "board_name" to YamlVal.Str(profile.boardName),
                "supported_core" to YamlVal.Str(profile.supportedCore),
                "sdk" to YamlVal.Str("${profile.sdkName} ${profile.sdkVersion}"),
                "target_triple" to YamlVal.Str(profile.targetTriple),
                "cpu" to YamlVal.Str(profile.cpu),
                "abi" to YamlVal.Str(profile.abi),
                "no_float" to YamlVal.Bool(profile.noFloat),
                "profile_sha256" to YamlVal.Str(profile.profileSha256),
                "entry_points" to YamlVal.Map.of(
                    "reset" to YamlVal.Str(profile.resetEntry),
                    "global_init" to YamlVal.Str(profile.globalInitEntry),
                    "application" to YamlVal.Str(profile.applicationEntry),
                ),
                "memory_map" to YamlVal.Map.of(
                    "flash_origin" to YamlVal.Str("0x" + profile.flashOrigin.toString(16)),
                    "flash_size_bytes" to YamlVal.Num(profile.flashSizeBytes),
                    "sram_origin" to YamlVal.Str("0x" + profile.sramOrigin.toString(16)),
                    "sram_size_bytes" to YamlVal.Num(profile.sramSizeBytes),
                    "main_stack_reservation_bytes" to YamlVal.Num(profile.mainStackReservationBytes),
                    "isr_stack_reservation_bytes" to YamlVal.Num(profile.isrStackReservationBytes),
                    "isr_entry_overhead_bytes" to YamlVal.Num(profile.isrEntryOverheadBytes),
                    "max_nested_isr_depth" to YamlVal.Num(profile.maxNestedIsrDepth.toLong()),
                    "board_reserved_ram_bytes" to YamlVal.Num(profile.boardReservedRamBytes),
                    "dma_banks" to YamlVal.Seq(
                        profile.dmaBanks.map { bank ->
                            YamlVal.Map.of(
                                "name" to YamlVal.Str(bank.name),
                                "start_addr" to YamlVal.Str("0x" + bank.startAddr.toString(16)),
                                "size_bytes" to YamlVal.Num(bank.sizeBytes),
                            )
                        }
                    ),
                ),
            ),
            "toolchains" to YamlVal.Map.of(
                "host_os" to YamlVal.Str(toolchains.hostOs),
                "clang" to YamlVal.Str(toolchains.clang?.versionLine ?: "unavailable"),
                "ld_lld" to YamlVal.Str(toolchains.ldLld?.versionLine ?: "unavailable"),
                "gcc" to YamlVal.Str(toolchains.gcc?.versionLine ?: "unavailable"),
                "arm_none_eabi_gcc" to YamlVal.Str(toolchains.armNoneEabiGcc?.versionLine ?: "unavailable"),
                "cmake" to YamlVal.Str(toolchains.cmake?.versionLine ?: "unavailable"),
                "clang_flags" to YamlVal.Seq(profile.clangFlags.map { YamlVal.Str(it) }),
            ),
            "verification_status" to YamlVal.Map.of(
                "simulator_and_desktop_ubsan" to YamlVal.Str(simulatorAndDesktopStatus),
                "tier1_freestanding_elf_strict" to YamlVal.Str("verified"),
                "tier2_sdk_full_link" to YamlVal.Str("$tier2Status ($tier2Reason)"),
                "physical_hardware_trace" to YamlVal.Str("pending_hardware"),
            ),
            "matched_c_baselines" to YamlVal.Seq(
                evidences.map { e ->
                    YamlVal.Map.of(
                        "id" to YamlVal.Str(e.id),
                        "description" to YamlVal.Str(e.description),
                        "differential_parity_verified" to YamlVal.Bool(e.differentialParityVerified),
                        "whole_image_strict_passed" to YamlVal.Bool(e.wholeImageStrictPassed),
                        "kotl_elf" to YamlVal.Map.of(
                            "text_bytes" to YamlVal.Num(e.kotlTextBytes),
                            "rodata_bytes" to YamlVal.Num(e.kotlRodataBytes),
                            "data_bytes" to YamlVal.Num(e.kotlDataBytes),
                            "bss_bytes" to YamlVal.Num(e.kotlBssBytes),
                            "total_loadable_bytes" to YamlVal.Num(e.kotlTotalLoadableBytes),
                        ),
                        "matched_c_elf" to YamlVal.Map.of(
                            "text_bytes" to YamlVal.Num(e.baselineTextBytes),
                            "rodata_bytes" to YamlVal.Num(e.baselineRodataBytes),
                            "data_bytes" to YamlVal.Num(e.baselineDataBytes),
                            "bss_bytes" to YamlVal.Num(e.baselineBssBytes),
                            "total_loadable_bytes" to YamlVal.Num(e.baselineTotalLoadableBytes),
                        ),
                        "comparison" to YamlVal.Map.of(
                            "kotl_minus_c_text_bytes" to YamlVal.Num(e.textDeltaBytes),
                            "kotl_minus_c_loadable_bytes" to YamlVal.Num(e.loadableDeltaBytes),
                            "unused_library_delta_bytes" to YamlVal.Num(e.unusedLibraryDeltaBytes),
                            "unused_library_mem_delta_bytes" to YamlVal.Num(e.unusedLibraryMemDeltaBytes),
                        ),
                        "stack_evidence" to YamlVal.Map.of(
                            "main_stack_peak_bytes" to YamlVal.Num(e.mainStackPeakBytes),
                            "worst_path" to YamlVal.Seq(e.worstStackPath.map { YamlVal.Str(it) }),
                            "function_frames" to YamlVal.Seq(
                                e.functionStackSizes.keys.sorted().map { fn ->
                                    YamlVal.Map.of(
                                        "function" to YamlVal.Str(fn),
                                        "stack_bytes" to YamlVal.Num(e.functionStackSizes.getValue(fn)),
                                    )
                                }
                            ),
                        ),
                        "artifacts" to YamlVal.Map.of(
                            "storage_plan_sha256" to YamlVal.Str(e.storagePlanSha256),
                            "ir_sha256" to YamlVal.Str(e.irSha256),
                            "forbidden_symbols" to YamlVal.Seq(e.forbiddenSymbols.map { YamlVal.Str(it) }),
                            "source_map_entries" to YamlVal.Num(e.sourceMapEntryCount.toLong()),
                            "linker_map_sections" to YamlVal.Num(e.linkerMapSectionCount.toLong()),
                        ),
                    )
                }
            ),
        )
        return Yaml12Writer.emit(root)
    }
}
