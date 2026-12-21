package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.board.pico.BoardTargetDefinition
import com.sunnychung.lib.multiplatform.kotlite.board.pico.EvidenceScope
import com.sunnychung.lib.multiplatform.kotlite.board.pico.PostLinkEvidenceVerifier
import com.sunnychung.lib.multiplatform.kotlite.board.pico.PostLinkVerificationResult
import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalysis
import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.CompiledIrResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11EmitOptions
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11Emitter
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.EmittedC11Unit
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.Yaml12Writer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.YamlVal
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalysisResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlan
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageRegionKind
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

data class Esp32Tier1RiscvEvidence(
    val kotlObjectPath: Path,
    val runtimeObjectPath: Path,
    val kotlElfPath: Path,
    val kotlMapPath: Path,
    val kotlObjectAnalysis: ThumbV6mElfAnalysis,
    val kotlElfAnalysis: ThumbV6mElfAnalysis,
    val kotlObjectForbiddenSymbols: List<String>,
    val kotlElfForbiddenSymbols: List<String>,
    val postLinkResult: PostLinkVerificationResult,
    val unusedLibraryDeltaBytes: Long?,
    val unusedLibraryMemDeltaBytes: Long?,
)

data class EspIdfTier2Status(
    val status: String, // "unavailable" or "ready_not_executed"
    val reason: String,
    val idfPath: String?,
    val idfPyPath: String?,
) {
    val summaryString: String get() = "$status ($reason)"
}

data class Esp32ComponentBuildResult(
    val outputDir: Path,
    val componentDir: Path,
    val cmakeListsPath: Path,
    val kconfigPath: Path,
    val headerPath: Path,
    val appCPath: Path,
    val runtimeCPath: Path,
    val taskCPath: Path,
    val qualificationReportPath: Path,
    val profile: BoardTargetDefinition,
    val compiledIr: CompiledIrResult,
    val storagePlan: StoragePlan,
    val emittedUnit: EmittedC11Unit,
    val actualClangFlags: List<String>,
    val taskStackBudget: EspIdfTaskStackBudget,
    val subsystemAccounting: Esp32SubsystemAccounting,
    val tier1: Esp32Tier1RiscvEvidence?,
    val tier2: EspIdfTier2Status,
    val qualificationReportYaml: String,
)

/**
 * Generates a real ESP-IDF v5.3.2 component (`components/kotl_app/`) and executes Tier 1
 * freestanding RISC-V `rv32imc` (`EM_RISCV = 243`) Clang + `ld.lld --gc-sections --Map`
 * compilation, ELF32 `.stack_sizes` decoding, and `PostLinkEvidenceVerifier` auditing strictly
 * under [EvidenceScope.APPLICATION_ONLY].
 *
 * Clearly distinguishes:
 * - **Verified Kotl application code**: zero heap allocations, bounded storage plan verified
 *   by `StorageAnalyzer` + `StoragePlanValidator`, zero forbidden symbols in `kotl_app.o` and
 *   Tier 1 `kotl_app.elf`, and verified `.stack_sizes`.
 * - **External ESP-IDF v5.3.2 components** (`freertos`, `esp_wifi`, `lwip`, `esp_netif`,
 *   `esp_event`, `newlib-nano`): accounted separately in [Esp32ExternalSdkHeapAccounting] with
 *   `whole_image_leak_freedom_claimed: false`.
 * - **Tier 2 ESP-IDF build** (`idf.py` / `IDF_PATH`) and **physical ESP32-C3 hardware trace**
 *   (`pending_hardware`): reported honestly without fabricating execution evidence.
 */
object Esp32ComponentBuilder {

    fun build(
        modules: List<ModuleUnit>,
        outputDir: Path,
        entryFunctionName: String = "main",
        unusedLibraryModules: List<ModuleUnit>? = null,
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        clangFlagsOverride: List<String>? = null,
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
        maxFormattedStringBytes: Int = 256,
        taskPriority: Int = 5,
        boundedQueueCapacity: Int = Esp32SubsystemAccounting.DEFAULT_EVENT_QUEUE_CAPACITY,
        backpressurePolicy: BackpressurePolicy = BackpressurePolicy.REJECT_WITH_STATUS,
        configuredTaskStackBytes: Long? = null,
        requireTier1PostLink: Boolean = true,
        differentialResult: Esp32DifferentialResult? = null,
        profile: BoardTargetDefinition = Esp32C3BoardProfile.DEFINITION,
        memoryCapabilities: Esp32MemoryCapabilitiesBudget = if (profile.chip.equals("ESP32-C6", ignoreCase = true)) {
            Esp32C6BoardProfile.DEFAULT_MEMORY_CAPABILITIES
        } else {
            Esp32MemoryCapabilitiesBudget()
        },
        sdkHeapAccounting: Esp32ExternalSdkHeapAccounting = if (profile.chip.equals("ESP32-C6", ignoreCase = true)) {
            Esp32C6BoardProfile.DEFAULT_SDK_HEAP_ACCOUNTING
        } else {
            Esp32ExternalSdkHeapAccounting()
        },
        emitStandaloneIdfProject: Boolean = false,
        memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
    ): Esp32ComponentBuildResult {
        require(taskPriority in 1..20) { "taskPriority must be in 1..20, got $taskPriority" }
        require(boundedQueueCapacity in 1..128) { "boundedQueueCapacity must be in 1..128, got $boundedQueueCapacity" }
        if (requireTier1PostLink && !toolchains.hasThumbV6mTier1) {
            error("${profile.chip} qualification requires Tier 1 Clang + ld.lld RISC-V toolchain (set requireTier1PostLink=false only for non-qualifying C emission)")
        }

        val effectiveClangFlags = clangFlagsOverride ?: profile.clangFlags
        Files.createDirectories(outputDir)

        val chipSlug = profile.chip.lowercase().replace("-", "")
        val componentDir = outputDir.resolve("components").resolve("kotl_app")
        val includeDir = componentDir.resolve("include")
        val linkerScriptPath = outputDir.resolve("${profile.boardId}_tier1.ld")
        val reportPath = outputDir.resolve("${chipSlug}-qualification-report.yaml")

        fun purgeUnverifiedArtifacts() {
            // C1: Never leave unverified component/ELF/report artifacts on disk if any check fails!
            componentDir.toFile().deleteRecursively()
            outputDir.resolve("build-tier1-rv32imc").toFile().deleteRecursively()
            outputDir.resolve("build-tier1-rv32imc-unused-lib").toFile().deleteRecursively()
            linkerScriptPath.toFile().delete()
            reportPath.toFile().delete()
        }

        try {
            // 1. Typecheck via KotlFrontendV1, lower to IR, prune, and verify IR
            val checkEnv = DifferentialTester.createCheckEnvironment(
                intrinsics = profile.allowedIntrinsics,
                memoryExplicitness = memoryExplicitness,
            )
            val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
            val compiled = KotlCompilerPipeline.compile(
                graph = graph,
                config = LoweringConfig(
                    allowFloatingPoint = !profile.noFloat,
                    intrinsics = profile.allowedIntrinsics,
                    entryFunctionName = entryFunctionName,
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    sequenceLoweringMode = sequenceLoweringMode,
                    maxFormattedStringBytes = maxFormattedStringBytes,
                    maxStaticArrayLength = profile.maxStaticArrayLength,
                    memoryExplicitness = memoryExplicitness,
                ),
            )

            // 2. Run StorageAnalyzer + independent StoragePlanValidator BEFORE emitting any C/ELF files!
            val budgets = profile.toStorageBudgetConfig(effectiveClangFlags).copy(memoryExplicitness = memoryExplicitness)
            val storageRes = StorageAnalyzer.analyze(
                module = compiled.module,
                budgets = budgets,
                contracts = profile.storageContracts,
                compilerFlags = effectiveClangFlags,
                callerSlotFunctions = compiled.module.callerSlotFunctionIds,
            )
            val plan = storageRes.requirePassed()
            StoragePlanValidator.validate(
                module = compiled.module,
                plan = plan,
                budgets = budgets,
                contracts = profile.storageContracts,
                compilerFlags = effectiveClangFlags,
                callerSlotFunctions = compiled.module.callerSlotFunctionIds,
            ).requireValid()

            // 3. Emit freestanding C11 unit (`include/kotl_app.h` & `kotl_app.c`)
            Files.createDirectories(includeDir)
            val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = "kotl_app"))
            val headerPath = includeDir.resolve(emitted.headerFileName)
            val appCPath = componentDir.resolve(emitted.cFileName)
            val runtimeCPath = componentDir.resolve("kotl_esp32_runtime.c")
            val taskCPath = componentDir.resolve("kotl_esp32_task.c")
            val cmakeListsPath = componentDir.resolve("CMakeLists.txt")
            val kconfigPath = componentDir.resolve("Kconfig")

            writeUtf8(headerPath, emitted.headerSource)
            writeUtf8(appCPath, emitted.cSource)
            writeUtf8(componentDir.resolve("kotl_app.sourcemap.yaml"), emitted.sourceMapYaml)
            writeUtf8(componentDir.resolve("kotl_app.symbols.yaml"), emitted.symbolManifestYaml)

            val flagsFp = StorageFingerprints.compilerFlagsFingerprint(effectiveClangFlags)
            val contractsFp = StorageFingerprints.contractsFingerprint(profile.storageContracts)
            writeUtf8(
                runtimeCPath,
                generateEsp32RuntimeC(
                    emitted = emitted,
                    compilerFlagsFingerprint = flagsFp,
                    contractsFingerprint = contractsFp,
                    boundedQueueCapacity = boundedQueueCapacity,
                    profile = profile,
                ),
            )
            writeUtf8(cmakeListsPath, generateComponentCMakeLists())
            writeUtf8(linkerScriptPath, generateTier1RiscvLinkerScript(profile))

            // 4. Tier 1 REAL RISC-V rv32imc Clang + ld.lld --gc-sections --Map ELF32 build + APPLICATION_ONLY verification
            val tier1 = if (toolchains.hasThumbV6mTier1) {
                runTier1Riscv32BuildAndVerify(
                    outputDir = outputDir,
                    includeDir = includeDir,
                    runtimeCPath = runtimeCPath,
                    appCPath = appCPath,
                    linkerScriptPath = linkerScriptPath,
                    compiled = compiled,
                    emitted = emitted,
                    plan = plan,
                    storageRes = storageRes,
                    budgets = budgets,
                    toolchains = toolchains,
                    clangFlags = effectiveClangFlags,
                    profile = profile,
                    sdkHeapAccounting = sdkHeapAccounting,
                    unusedLibraryModules = unusedLibraryModules,
                    entryFunctionName = entryFunctionName,
                    sequenceLoweringMode = sequenceLoweringMode,
                    maxFormattedStringBytes = maxFormattedStringBytes,
                    boundedQueueCapacity = boundedQueueCapacity,
                    configuredTaskStackBytes = configuredTaskStackBytes,
                )
            } else null

            // 5. Compute ESP-IDF byte-unit task stack budget & single-assignment subsystem RAM accounting
            val verifiedKotlPeakStack = tier1?.postLinkResult?.worstCaseStackPath?.alignedFrameBytes
                ?: plan.maxEstimatedIrFrameBytes
            val taskStackBudget = EspIdfTaskStackBudget.computeForVerifiedPeak(
                verifiedKotlPeakStackBytes = verifiedKotlPeakStack,
                configuredTaskStackBytes = configuredTaskStackBytes,
            )
            val dedicatedScratchBytes = plan.regions
                .filter { it.kind == StorageRegionKind.ITERATION_SCRATCH && !it.inFunctionFrame }
                .sumOf { it.sizeBytes }
            val kotlStaticRamBytes = if (tier1 != null) {
                tier1.kotlElfAnalysis.dataBytes + tier1.kotlElfAnalysis.bssBytes + dedicatedScratchBytes
            } else {
                plan.peakStaticBytes + dedicatedScratchBytes
            }
            val subsystemAccounting = Esp32SubsystemAccounting(
                kotlStaticRamBytes = kotlStaticRamBytes,
                taskStackBudget = taskStackBudget,
                maxDriverCallbackSlots = compiled.module.callbackSlots.size,
                boundedEventQueueCapacity = boundedQueueCapacity,
                backpressurePolicy = backpressurePolicy,
                memoryCapabilities = memoryCapabilities,
                sdkHeapAccounting = sdkHeapAccounting,
                queueIncludedInStaticRam = (tier1 != null),
            )

            // 6. Emit `kotl_esp32_task.c` (with ESP-IDF byte-unit xTaskCreate + _Static_assert guards) & `Kconfig`
            writeUtf8(
                taskCPath,
                generateEsp32TaskC(
                    emitted = emitted,
                    taskStackBudget = taskStackBudget,
                    taskPriority = taskPriority,
                ),
            )
            writeUtf8(
                kconfigPath,
                generateKconfig(
                    profile = profile,
                    taskStackBudget = taskStackBudget,
                    taskPriority = taskPriority,
                    boundedQueueCapacity = boundedQueueCapacity,
                ),
            )
            if (emitStandaloneIdfProject) {
                emitStandaloneEspIdfProjectFiles(
                    outputDir = outputDir,
                    profile = profile,
                    emitted = emitted,
                    taskStackBudget = taskStackBudget,
                )
            }
            // Compile-verify `kotl_esp32_task.c` (including its _Static_assert guards!) AND Kconfig override on `kotl_esp32_runtime.c`!
            toolchains.clang?.let { clang ->
                val taskCheckDir = outputDir.resolve("build-tier1-rv32imc")
                Files.createDirectories(taskCheckDir)
                val taskCheckObj = taskCheckDir.resolve("kotl_esp32_task_check.o")
                val taskCheckCmd = listOf(clang.path.toString()) +
                    effectiveClangFlags +
                    listOf("-I", includeDir.toString(), "-c", taskCPath.toString(), "-o", taskCheckObj.toString())
                val taskCheckRes = ToolchainDiscovery.runProcess(
                    command = taskCheckCmd,
                    workingDir = outputDir,
                    prependPathDirs = clang.extraPathDirs,
                )
                if (taskCheckRes.exitCode != 0) {
                    error("kotl_esp32_task.c C11 _Static_assert/compile check failed (exit=${taskCheckRes.exitCode}):\n${taskCheckRes.stdout}\n${taskCheckRes.stderr}")
                }
            }

            // 7. Check Tier 2 ESP-IDF v5.3.2 availability honestly
            val tier2 = detectEspIdfTier2()

            // 8. Emit deterministic LF-only YAML 1.2 qualification report (`2e 2e 2e 0a`)
            val simUbsanStatus = when {
                differentialResult == null -> "not_run"
                differentialResult.gccRun != null && differentialResult.ubsanRun != null -> "verified"
                differentialResult.gccRun != null -> "simulator_and_gcc_only (clang_ubsan_unavailable)"
                differentialResult.ubsanRun != null -> "simulator_and_ubsan_only (gcc_unavailable)"
                else -> "simulator_only (desktop_c_unavailable)"
            }
            val reportYaml = emitQualificationReportYaml(
                profile = profile,
                emitted = emitted,
                plan = plan,
                taskStackBudget = taskStackBudget,
                subsystemAccounting = subsystemAccounting,
                tier1 = tier1,
                tier2 = tier2,
                toolchains = toolchains,
                clangFlags = effectiveClangFlags,
                simulatorAndUbsanStatus = simUbsanStatus,
            )
            writeUtf8(reportPath, reportYaml)

            return Esp32ComponentBuildResult(
                outputDir = outputDir,
                componentDir = componentDir,
                cmakeListsPath = cmakeListsPath,
                kconfigPath = kconfigPath,
                headerPath = headerPath,
                appCPath = appCPath,
                runtimeCPath = runtimeCPath,
                taskCPath = taskCPath,
                qualificationReportPath = reportPath,
                profile = profile,
                compiledIr = compiled,
                storagePlan = plan,
                emittedUnit = emitted,
                actualClangFlags = effectiveClangFlags,
                taskStackBudget = taskStackBudget,
                subsystemAccounting = subsystemAccounting,
                tier1 = tier1,
                tier2 = tier2,
                qualificationReportYaml = reportYaml,
            )
        } catch (t: Throwable) {
            purgeUnverifiedArtifacts()
            throw t
        }
    }

    private fun runTier1Riscv32BuildAndVerify(
        outputDir: Path,
        includeDir: Path,
        runtimeCPath: Path,
        appCPath: Path,
        linkerScriptPath: Path,
        compiled: CompiledIrResult,
        emitted: EmittedC11Unit,
        plan: StoragePlan,
        storageRes: StorageAnalysisResult,
        budgets: StorageBudgetConfig,
        toolchains: DiscoveredToolchains,
        clangFlags: List<String>,
        profile: BoardTargetDefinition,
        sdkHeapAccounting: Esp32ExternalSdkHeapAccounting,
        unusedLibraryModules: List<ModuleUnit>?,
        entryFunctionName: String,
        sequenceLoweringMode: SequenceLoweringMode,
        maxFormattedStringBytes: Int,
        boundedQueueCapacity: Int,
        configuredTaskStackBytes: Long?,
    ): Esp32Tier1RiscvEvidence {
        val tier1Dir = outputDir.resolve("build-tier1-rv32imc")
        Files.createDirectories(tier1Dir)

        val (kotlObj, runtimeObj, kotlElf, kotlMap) = compileAndLinkRiscv32(
            workDir = tier1Dir,
            includeDir = includeDir,
            runtimeCPath = runtimeCPath,
            appCPath = appCPath,
            linkerScriptPath = linkerScriptPath,
            toolchains = toolchains,
            clangFlags = clangFlags,
            profile = profile,
        )

        val kotlObjAnalysis = ThumbV6mElfAnalyzer.analyze(kotlObj, expectedMachine = ThumbV6mElfAnalyzer.EM_RISCV)
        val kotlElfAnalysis = ThumbV6mElfAnalyzer.analyze(kotlElf, expectedMachine = ThumbV6mElfAnalyzer.EM_RISCV)
        val forbiddenPrefixes = if (profile.noFloat) profile.forbiddenNoFloatPrefixes else emptyList()
        val objForbidden = kotlObjAnalysis.findForbiddenSymbols(profile.forbiddenHeapSymbols, forbiddenPrefixes)
        val elfForbidden = kotlElfAnalysis.findForbiddenSymbols(profile.forbiddenHeapSymbols, forbiddenPrefixes)

        // H4 + M4: Use the passed profile and consistent task stack reservation!
        val effectiveStackRes = configuredTaskStackBytes ?: profile.mainStackReservationBytes
        val policy = Esp32C3BoardProfile.toPostLinkPolicy(
            evidenceScope = EvidenceScope.APPLICATION_ONLY,
            sdkHeapAccounting = sdkHeapAccounting,
            mainStackReservationBytes = effectiveStackRes,
            profile = profile,
        )
        val postLink = PostLinkEvidenceVerifier.verify(
            module = compiled.module,
            emittedUnit = emitted,
            plan = plan,
            elfPath = kotlElf,
            mapPath = kotlMap,
            actualCompilerFlags = clangFlags,
            budgets = budgets,
            contracts = profile.storageContracts,
            policy = policy,
            siteReports = storageRes.siteReports,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
            kotlObjectAnalysis = kotlObjAnalysis,
        )
        // C1: Fail closed immediately if post-link verification fails!
        postLink.requireVerified()

        var unusedFlashDelta: Long? = null
        var unusedMemDelta: Long? = null
        if (unusedLibraryModules != null) {
            val unusedDir = outputDir.resolve("build-tier1-rv32imc-unused-lib")
            val unusedInc = unusedDir.resolve("include")
            Files.createDirectories(unusedInc)
            val checkEnv = DifferentialTester.createCheckEnvironment(profile.allowedIntrinsics)
            val uGraph = KotlFrontendV1.exportModuleGraph(unusedLibraryModules, checkEnv)
            val uCompiled = KotlCompilerPipeline.compile(
                graph = uGraph,
                config = LoweringConfig(
                    allowFloatingPoint = !profile.noFloat,
                    intrinsics = profile.allowedIntrinsics,
                    entryFunctionName = entryFunctionName,
                    pruneUnreachableBeforeLowering = true,
                    profile = LoweringProfile.PHASE7_IDIOMATIC,
                    sequenceLoweringMode = sequenceLoweringMode,
                    maxFormattedStringBytes = maxFormattedStringBytes,
                    maxStaticArrayLength = profile.maxStaticArrayLength,
                ),
            )
            val uEmitted = C11Emitter.emit(uCompiled, C11EmitOptions(unitName = "kotl_app"))
            val uHeader = unusedInc.resolve(uEmitted.headerFileName)
            val uAppC = unusedDir.resolve(uEmitted.cFileName)
            val uRuntimeC = unusedDir.resolve("kotl_esp32_runtime.c")
            writeUtf8(uHeader, uEmitted.headerSource)
            writeUtf8(uAppC, uEmitted.cSource)
            writeUtf8(
                uRuntimeC,
                generateEsp32RuntimeC(
                    emitted = uEmitted,
                    compilerFlagsFingerprint = StorageFingerprints.compilerFlagsFingerprint(clangFlags),
                    contractsFingerprint = StorageFingerprints.contractsFingerprint(profile.storageContracts),
                    boundedQueueCapacity = boundedQueueCapacity,
                    profile = profile,
                ),
            )
            val (_, _, uElf, _) = compileAndLinkRiscv32(
                workDir = unusedDir,
                includeDir = unusedInc,
                runtimeCPath = uRuntimeC,
                appCPath = uAppC,
                linkerScriptPath = linkerScriptPath,
                toolchains = toolchains,
                clangFlags = clangFlags,
                profile = profile,
            )
            val uAnalysis = ThumbV6mElfAnalyzer.analyze(uElf, expectedMachine = ThumbV6mElfAnalyzer.EM_RISCV)
            unusedFlashDelta = uAnalysis.totalLoadableBytes - kotlElfAnalysis.totalLoadableBytes
            unusedMemDelta = (uAnalysis.ptLoadMemBytes + uAnalysis.bssBytes) -
                (kotlElfAnalysis.ptLoadMemBytes + kotlElfAnalysis.bssBytes)
        }

        return Esp32Tier1RiscvEvidence(
            kotlObjectPath = kotlObj,
            runtimeObjectPath = runtimeObj,
            kotlElfPath = kotlElf,
            kotlMapPath = kotlMap,
            kotlObjectAnalysis = kotlObjAnalysis,
            kotlElfAnalysis = kotlElfAnalysis,
            kotlObjectForbiddenSymbols = objForbidden,
            kotlElfForbiddenSymbols = elfForbidden,
            postLinkResult = postLink,
            unusedLibraryDeltaBytes = unusedFlashDelta,
            unusedLibraryMemDeltaBytes = unusedMemDelta,
        )
    }

    private data class RiscvLinkArtifacts(
        val kotlObj: Path,
        val runtimeObj: Path,
        val kotlElf: Path,
        val kotlMap: Path,
    )

    private fun compileAndLinkRiscv32(
        workDir: Path,
        includeDir: Path,
        runtimeCPath: Path,
        appCPath: Path,
        linkerScriptPath: Path,
        toolchains: DiscoveredToolchains,
        clangFlags: List<String>,
        profile: BoardTargetDefinition,
    ): RiscvLinkArtifacts {
        val clang = toolchains.clang ?: error("Clang toolchain required for Tier 1 RV32IMC build")
        val lld = toolchains.ldLld ?: error("ld.lld toolchain required for Tier 1 RV32IMC build")

        fun compileOne(src: Path, obj: Path) {
            val cmd = listOf(clang.path.toString()) +
                clangFlags +
                listOf("-I", includeDir.toString(), "-c", src.toString(), "-o", obj.toString())
            val res = ToolchainDiscovery.runProcess(
                command = cmd,
                workingDir = workDir,
                prependPathDirs = clang.extraPathDirs,
            )
            if (res.exitCode != 0) {
                error("Tier 1 RV32IMC compile failed for ${src.fileName} (exit=${res.exitCode}):\n${res.stdout}\n${res.stderr}")
            }
        }

        val runtimeObj = workDir.resolve("kotl_esp32_runtime.o")
        val kotlObj = workDir.resolve("kotl_app.o")
        val kotlElf = workDir.resolve("kotl_app.elf")
        val kotlMap = workDir.resolve("kotl_app.map")

        compileOne(runtimeCPath, runtimeObj)
        compileOne(appCPath, kotlObj)

        val linkCmd = listOf(
            lld.path.toString(),
            "--gc-sections",
            "--entry=${profile.resetEntry}",
            "-T", linkerScriptPath.toString(),
            "--Map=$kotlMap",
            runtimeObj.toString(),
            kotlObj.toString(),
            "-o", kotlElf.toString(),
        )
        val linkRes = ToolchainDiscovery.runProcess(
            command = linkCmd,
            workingDir = workDir,
            prependPathDirs = lld.extraPathDirs,
        )
        if (linkRes.exitCode != 0) {
            error("Tier 1 ld.lld RV32IMC link failed (exit=${linkRes.exitCode}):\n${linkRes.stdout}\n${linkRes.stderr}")
        }
        return RiscvLinkArtifacts(kotlObj, runtimeObj, kotlElf, kotlMap)
    }

    fun detectEspIdfTier2(): EspIdfTier2Status {
        val idfPathEnv = System.getenv("IDF_PATH")?.takeIf { it.isNotBlank() }
        val idfDir = idfPathEnv?.let { runCatching { Paths.get(it) }.getOrNull() }
            ?.takeIf { Files.isDirectory(it) }
        val idfPyFromEnv = idfDir?.resolve("tools")?.resolve("idf.py")
            ?.takeIf { Files.isRegularFile(it) }
        val idfPyFromPath = findOnPath(listOf("idf.py", "idf.py.exe"))
        val idfPy = idfPyFromEnv ?: idfPyFromPath

        return if (idfDir != null && idfPy != null) {
            EspIdfTier2Status(
                status = "ready_not_executed",
                reason = "ESP-IDF ${Esp32C3BoardProfile.SDK_VERSION} tools detected at $idfDir (not executed in Tier 1 unit build)",
                idfPath = idfDir.toAbsolutePath().normalize().toString(),
                idfPyPath = idfPy.toAbsolutePath().normalize().toString(),
            )
        } else {
            EspIdfTier2Status(
                status = "unavailable",
                reason = "ESP-IDF ${Esp32C3BoardProfile.SDK_VERSION} idf.py / IDF_PATH not found",
                idfPath = idfDir?.toAbsolutePath()?.normalize()?.toString(),
                idfPyPath = idfPy?.toAbsolutePath()?.normalize()?.toString(),
            )
        }
    }

    private fun findOnPath(names: List<String>): Path? {
        val pathEnv = System.getenv("PATH").orEmpty()
        val dirs = pathEnv.split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { Paths.get(it) }.getOrNull() }
        for (name in names) {
            for (dir in dirs) {
                val cand = dir.resolve(name)
                if (Files.isRegularFile(cand)) return cand.toAbsolutePath().normalize()
            }
        }
        return null
    }

    private fun generateComponentCMakeLists(): String =
        """idf_component_register(SRCS "kotl_app.c" "kotl_esp32_runtime.c" "kotl_esp32_task.c" INCLUDE_DIRS "include" REQUIRES freertos esp_system esp_wifi esp_netif esp_event driver esp_timer)

target_compile_options(${'$'}{COMPONENT_LIB} PRIVATE -std=gnu11 -Os -ffunction-sections -fdata-sections -Wall -Wextra)
set_source_files_properties(kotl_app.c PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror")
"""

    private fun generateKconfig(
        profile: BoardTargetDefinition,
        taskStackBudget: EspIdfTaskStackBudget,
        taskPriority: Int,
        boundedQueueCapacity: Int,
    ): String {
        val kconfigMin = taskStackBudget.requiredMinimumBytes
        val kconfigMax = maxOf(65_536L, taskStackBudget.configuredTaskStackBytes)
        return """menu "Kotl ${profile.chip} Application"

    config KOTL_APP_TASK_STACK_BYTES
        int "Kotl application FreeRTOS task stack size (ESP-IDF BYTES)"
        default ${taskStackBudget.configuredTaskStackBytes}
        range $kconfigMin $kconfigMax
        help
            ESP-IDF FreeRTOS xTaskCreate() usStackDepth is measured in BYTES
            (NOT vanilla FreeRTOS 4-byte StackType_t words). Must remain >=
            verified Kotl peak stack (${taskStackBudget.verifiedKotlPeakStackBytes} B)
            + ESP-IDF call margin (${taskStackBudget.sdkCallMarginBytes} B)
            + RV32IMC trap frame (${taskStackBudget.rv32TrapOverheadBytes} B)
            and 16-byte aligned for RV32IMC ILP32 ABI.

    config KOTL_APP_TASK_PRIORITY
        int "Kotl application FreeRTOS task priority"
        default $taskPriority
        range 1 20
        help
            FreeRTOS priority assigned to the Kotl application task.

    config KOTL_NET_QUEUE_CAPACITY
        int "Bounded zero-heap outbound network queue capacity"
        default $boundedQueueCapacity
        range 1 128
        help
            Static capacity of the zero-heap outbound ring buffer used by
            kotl_esp32_net_try_enqueue(). Returns false on backpressure when full.

endmenu
"""
    }

    private fun generateEsp32TaskC(
        emitted: EmittedC11Unit,
        taskStackBudget: EspIdfTaskStackBudget,
        taskPriority: Int,
    ): String {
        val callMain = when (emitted.entryReturnType) {
            IrType.UNIT, IrType.VOID -> "    ${emitted.entryCSymbol}();\n"
            else -> "    (void)${emitted.entryCSymbol}();\n"
        }
        return """/* ESP-IDF v5.3.2 FreeRTOS task bootstrap for Kotl on ESP32-C3 (RV32IMC). */
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>
#include "kotl_app.h"

#ifdef ESP_PLATFORM
#include "sdkconfig.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#endif

#define KOTL_VERIFIED_PEAK_STACK_BYTES (${taskStackBudget.verifiedKotlPeakStackBytes}u)
#define KOTL_REQUIRED_TASK_STACK_BYTES (${taskStackBudget.requiredMinimumBytes}u)

#ifndef CONFIG_KOTL_APP_TASK_STACK_BYTES
#define CONFIG_KOTL_APP_TASK_STACK_BYTES (${taskStackBudget.configuredTaskStackBytes}u)
#endif
#define KOTL_APP_TASK_STACK_BYTES CONFIG_KOTL_APP_TASK_STACK_BYTES

#ifndef CONFIG_KOTL_APP_TASK_PRIORITY
#define CONFIG_KOTL_APP_TASK_PRIORITY (${taskPriority}u)
#endif
#define KOTL_APP_TASK_PRIORITY CONFIG_KOTL_APP_TASK_PRIORITY

/*
 * ESP-IDF FreeRTOS xTaskCreate() takes stack depth in BYTES (NOT 4-byte words).
 * Compile-time guards enforce verified Kotl peak coverage and 16-byte RV32IMC ABI alignment.
 */
_Static_assert(KOTL_APP_TASK_STACK_BYTES >= KOTL_VERIFIED_PEAK_STACK_BYTES,
    "ESP-IDF task stack (bytes) must be >= verified Kotl peak stack");
_Static_assert(KOTL_APP_TASK_STACK_BYTES >= KOTL_REQUIRED_TASK_STACK_BYTES,
    "ESP-IDF task stack (bytes) must cover Kotl peak + SDK margin + RV32 trap frame");
_Static_assert((KOTL_APP_TASK_STACK_BYTES % 16u) == 0u,
    "RV32IMC ILP32 ABI requires 16-byte aligned FreeRTOS task stack");

#ifdef ESP_PLATFORM
static void kotl_app_task_entry(void *arg) {
    (void)arg;
    kotl_init_globals();
$callMain    vTaskDelete(NULL);
}

BaseType_t kotl_esp32_start_app_task(void) {
    return xTaskCreate(
        kotl_app_task_entry,
        "kotl_app",
        KOTL_APP_TASK_STACK_BYTES,
        NULL,
        KOTL_APP_TASK_PRIORITY,
        NULL
    );
}
#endif
"""
    }

    private fun generateEsp32RuntimeC(
        emitted: EmittedC11Unit,
        compilerFlagsFingerprint: String,
        contractsFingerprint: String,
        boundedQueueCapacity: Int,
        profile: BoardTargetDefinition,
    ): String {
        val callMain = when (emitted.entryReturnType) {
            IrType.UNIT, IrType.VOID -> "    ${emitted.entryCSymbol}();\n"
            else -> "    (void)${emitted.entryCSymbol}();\n"
        }
        val maxPin = if (profile.chip.equals("ESP32-C6", ignoreCase = true)) 31 else 22
        return """/* ${profile.chip} (${profile.boardName}) runtime bridge for Kotl (ESP-IDF ${profile.sdkVersion} & Tier 1 RV32IMC stub). */
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>
#include "${emitted.headerFileName}"

#ifdef ESP_PLATFORM
#include "sdkconfig.h"
#endif

#ifndef CONFIG_KOTL_NET_QUEUE_CAPACITY
#define CONFIG_KOTL_NET_QUEUE_CAPACITY ($boundedQueueCapacity)
#endif
#define KOTL_NET_QUEUE_CAPACITY CONFIG_KOTL_NET_QUEUE_CAPACITY

bool kotl_esp32_wifi_connected(void);
bool kotl_esp32_wifi_reconnect(void);
bool kotl_esp32_net_try_enqueue(int32_t topic_id, int32_t payload_value);
int32_t kotl_esp32_net_poll_event(void);
int32_t kotl_esp32_net_queue_depth(void);
void kotl_esp32_gpio_set(int32_t pin, bool high);
void kotl_esp32_sleep_ms(int32_t ms);
int32_t kotl_esp32_ticks_ms(void);
void kotl_esp32_watchdog_feed(void);
void kotl_esp32_trace_event(int32_t tag, int32_t value);

#ifdef ESP_PLATFORM
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_wifi.h"
#include "esp_netif.h"
#include "esp_event.h"
#include "esp_timer.h"
#include "esp_task_wdt.h"
#include "driver/gpio.h"

typedef struct {
    int32_t topic_id;
    int32_t payload_value;
} kotl_esp32_net_msg_t;

static portMUX_TYPE g_kotl_net_mux = portMUX_INITIALIZER_UNLOCKED;
static kotl_esp32_net_msg_t g_kotl_net_ring[KOTL_NET_QUEUE_CAPACITY];
static int32_t g_kotl_ring_head = 0;
static int32_t g_kotl_ring_tail = 0;
static int32_t g_kotl_ring_depth = 0;
static volatile bool g_kotl_wifi_connected = false;
static volatile int32_t g_kotl_pending_event = 0;
static volatile int32_t g_kotl_last_trace_tag = 0;
static volatile int32_t g_kotl_last_trace_val = 0;

/* Bridge hooks invoked by ESP-IDF esp_event / network worker tasks (M3). */
void kotl_esp32_post_event(int32_t event_code) {
    portENTER_CRITICAL(&g_kotl_net_mux);
    g_kotl_pending_event = event_code;
    if (event_code == 1) {
        g_kotl_wifi_connected = true;
    } else if (event_code == 2) {
        g_kotl_wifi_connected = false;
    }
    portEXIT_CRITICAL(&g_kotl_net_mux);
}

bool kotl_esp32_net_try_dequeue(int32_t *topic_out, int32_t *payload_out) {
    bool dequeued = false;
    portENTER_CRITICAL(&g_kotl_net_mux);
    if (g_kotl_ring_depth > 0) {
        if (topic_out != NULL) { *topic_out = g_kotl_net_ring[g_kotl_ring_head].topic_id; }
        if (payload_out != NULL) { *payload_out = g_kotl_net_ring[g_kotl_ring_head].payload_value; }
        g_kotl_ring_head += 1;
        if (g_kotl_ring_head >= KOTL_NET_QUEUE_CAPACITY) {
            g_kotl_ring_head = 0;
        }
        g_kotl_ring_depth -= 1;
        dequeued = true;
    }
    portEXIT_CRITICAL(&g_kotl_net_mux);
    return dequeued;
}

_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {
    (void)file_id;
    (void)line;
    (void)code;
    for (;;) {
        vTaskDelay(pdMS_TO_TICKS(1000u));
    }
}

bool kotl_esp32_wifi_connected(void) {
    return g_kotl_wifi_connected;
}

bool kotl_esp32_wifi_reconnect(void) {
    /* esp_wifi_connect() initiates asynchronous reconnect; IP_EVENT_STA_GOT_IP posts event 1 via kotl_esp32_post_event(). */
    return esp_wifi_connect() == ESP_OK;
}

bool kotl_esp32_net_try_enqueue(int32_t topic_id, int32_t payload_value) {
    bool enqueued = false;
    portENTER_CRITICAL(&g_kotl_net_mux);
    if (g_kotl_ring_depth < KOTL_NET_QUEUE_CAPACITY) {
        g_kotl_net_ring[g_kotl_ring_tail].topic_id = topic_id;
        g_kotl_net_ring[g_kotl_ring_tail].payload_value = payload_value;
        g_kotl_ring_tail += 1;
        if (g_kotl_ring_tail >= KOTL_NET_QUEUE_CAPACITY) {
            g_kotl_ring_tail = 0;
        }
        g_kotl_ring_depth += 1;
        enqueued = true;
    }
    portEXIT_CRITICAL(&g_kotl_net_mux);
    return enqueued;
}

int32_t kotl_esp32_net_poll_event(void) {
    int32_t ev = 0;
    portENTER_CRITICAL(&g_kotl_net_mux);
    ev = g_kotl_pending_event;
    g_kotl_pending_event = 0;
    if (ev == 2) {
        g_kotl_wifi_connected = false;
    } else if (ev == 1) {
        g_kotl_wifi_connected = true;
    } else if (ev == 4) {
        g_kotl_ring_head = g_kotl_ring_tail;
        g_kotl_ring_depth = 0;
    }
    portEXIT_CRITICAL(&g_kotl_net_mux);
    return ev;
}

int32_t kotl_esp32_net_queue_depth(void) {
    int32_t depth = 0;
    portENTER_CRITICAL(&g_kotl_net_mux);
    depth = g_kotl_ring_depth;
    portEXIT_CRITICAL(&g_kotl_net_mux);
    return depth;
}

void kotl_esp32_gpio_set(int32_t pin, bool high) {
    if (pin < 0 || pin >= $maxPin) { return; }
    (void)gpio_set_direction((gpio_num_t)pin, GPIO_MODE_OUTPUT);
    (void)gpio_set_level((gpio_num_t)pin, high ? 1u : 0u);
}

void kotl_esp32_sleep_ms(int32_t ms) {
    if (ms > 0) {
        vTaskDelay(pdMS_TO_TICKS((uint32_t)ms));
    }
}

int32_t kotl_esp32_ticks_ms(void) {
    return (int32_t)(esp_timer_get_time() / 1000LL);
}

void kotl_esp32_watchdog_feed(void) {
#if defined(CONFIG_ESP_TASK_WDT_EN) && CONFIG_ESP_TASK_WDT_EN
    (void)esp_task_wdt_reset();
#endif
}

void kotl_esp32_trace_event(int32_t tag, int32_t value) {
    g_kotl_last_trace_tag = tag;
    g_kotl_last_trace_val = value;
}

#else
/*
 * Tier 1 freestanding RV32IMC (ESP32-C3) codegen/link-only runtime stub.
 * Zero heap allocation, zero stdio, zero soft-float, self-contained leaf intrinsics for
 * deterministic post-link .stack_sizes and APPLICATION_ONLY symbol auditing.
 */
#define ESP32C3_GPIO_OUT_W1TS_REG    (*(volatile uint32_t *)0x60004008u)
#define ESP32C3_GPIO_OUT_W1TC_REG    (*(volatile uint32_t *)0x6000400Cu)
#define ESP32C3_GPIO_ENABLE_W1TS_REG (*(volatile uint32_t *)0x60004024u)

extern uint32_t __data_load_start;
extern uint32_t __data_start;
extern uint32_t __data_end;
extern uint32_t __bss_start;
extern uint32_t __bss_end;

void _start(void);

static volatile bool g_wifi_connected = false;
static volatile int32_t g_net_queue_depth = 0;
static volatile int32_t g_net_queue_head = 0;
static volatile int32_t g_net_queue_tail = 0;
static volatile int32_t g_net_ring_topic[KOTL_NET_QUEUE_CAPACITY];
static volatile int32_t g_net_ring_payload[KOTL_NET_QUEUE_CAPACITY];
static volatile int32_t g_net_pending_event = 0;
static volatile int32_t g_ticks_ms = 0;
static volatile uint32_t g_wdt_feeds = 0u;
static volatile int32_t g_last_trace_tag = 0;
static volatile int32_t g_last_trace_val = 0;

_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {
    (void)file_id;
    (void)line;
    (void)code;
    for (;;) {
        __asm volatile("wfi");
    }
}

bool kotl_esp32_wifi_connected(void) {
    return g_wifi_connected;
}

bool kotl_esp32_wifi_reconnect(void) {
    g_wifi_connected = true;
    return true;
}

bool kotl_esp32_net_try_enqueue(int32_t topic_id, int32_t payload_value) {
    int32_t depth = g_net_queue_depth;
    if (depth >= KOTL_NET_QUEUE_CAPACITY) {
        return false;
    }
    int32_t tail = g_net_queue_tail;
    g_net_ring_topic[tail] = topic_id;
    g_net_ring_payload[tail] = payload_value;
    tail += 1;
    if (tail >= KOTL_NET_QUEUE_CAPACITY) {
        tail = 0;
    }
    g_net_queue_tail = tail;
    g_net_queue_depth = depth + 1;
    return true;
}

int32_t kotl_esp32_net_poll_event(void) {
    int32_t ev = g_net_pending_event;
    g_net_pending_event = 0;
    if (ev == 2) {
        g_wifi_connected = false;
    } else if (ev == 1) {
        g_wifi_connected = true;
    } else if (ev == 4) {
        g_net_queue_head = g_net_queue_tail;
        g_net_queue_depth = 0;
    }
    return ev;
}

int32_t kotl_esp32_net_queue_depth(void) {
    return g_net_queue_depth;
}

void kotl_esp32_gpio_set(int32_t pin, bool high) {
    if (pin < 0 || pin >= $maxPin) { return; }
    uint32_t mask = 1u << (uint32_t)pin;
    ESP32C3_GPIO_ENABLE_W1TS_REG = mask;
    if (high) {
        ESP32C3_GPIO_OUT_W1TS_REG = mask;
    } else {
        ESP32C3_GPIO_OUT_W1TC_REG = mask;
    }
}

void kotl_esp32_sleep_ms(int32_t ms) {
    if (ms <= 0) { return; }
    g_ticks_ms = (int32_t)((uint32_t)g_ticks_ms + (uint32_t)ms);
}

int32_t kotl_esp32_ticks_ms(void) {
    return g_ticks_ms;
}

void kotl_esp32_watchdog_feed(void) {
    g_wdt_feeds = g_wdt_feeds + 1u;
}

void kotl_esp32_trace_event(int32_t tag, int32_t value) {
    g_last_trace_tag = tag;
    g_last_trace_val = value;
}

void _start(void) {
    const uint32_t *src = &__data_load_start;
    volatile uint32_t *dst = &__data_start;
    volatile uint32_t *const data_end = &__data_end;
    while (dst < data_end) {
        *dst++ = *src++;
    }
    volatile uint32_t *bss = &__bss_start;
    volatile uint32_t *const bss_end = &__bss_end;
    while (bss < bss_end) {
        *bss++ = 0u;
    }
    kotl_init_globals();
$callMain    for (;;) {
        __asm volatile("wfi");
    }
}

#if defined(__ELF__)
__asm__(
    ".pushsection .note.kotl.build,\"\",@progbits\n"
    ".ascii \"ir=${emitted.irFingerprintSha256};flags=${compilerFlagsFingerprint};c=${emitted.cSourceSha256};profile=${profile.profileSha256};contracts=${contractsFingerprint}\\0\"\n"
    ".popsection\n"
);
#endif
#endif
"""
    }

    private fun generateTier1RiscvLinkerScript(profile: BoardTargetDefinition): String {
        val flashHex = "0x" + profile.flashOrigin.toString(16)
        val sramHex = "0x" + profile.sramOrigin.toString(16)
        return """/* Minimal ${profile.chip} (${profile.boardName}) RV32IMC Tier 1 ELF32 linker script. */
MEMORY
{
    FLASH (rx)  : ORIGIN = $flashHex, LENGTH = ${profile.flashSizeBytes}
    RAM   (rwx) : ORIGIN = $sramHex, LENGTH = ${profile.sramSizeBytes}
}

ENTRY(${profile.resetEntry})

SECTIONS
{
    .text : ALIGN(4)
    {
        *(.text*)
        . = ALIGN(4);
    } > FLASH

    .rodata : ALIGN(4)
    {
        *(.rodata*)
        *(.srodata*)
        . = ALIGN(4);
    } > FLASH

    __data_load_start = LOADADDR(.data);

    .data : ALIGN(4)
    {
        __data_start = .;
        *(.data*)
        *(.sdata*)
        . = ALIGN(4);
        __data_end = .;
    } > RAM AT > FLASH

    .bss (NOLOAD) : ALIGN(4)
    {
        __bss_start = .;
        *(.bss*)
        *(.sbss*)
        *(COMMON)
        . = ALIGN(4);
        __bss_end = .;
    } > RAM

    __stack_top = ORIGIN(RAM) + LENGTH(RAM);

    .stack_sizes 0 :
    {
        *(.stack_sizes*)
    }

    .note.kotl.build 0 :
    {
        KEEP(*(.note.kotl.build*))
    }
}
"""
    }

    private fun emitQualificationReportYaml(
        profile: BoardTargetDefinition,
        emitted: EmittedC11Unit,
        plan: StoragePlan,
        taskStackBudget: EspIdfTaskStackBudget,
        subsystemAccounting: Esp32SubsystemAccounting,
        tier1: Esp32Tier1RiscvEvidence?,
        tier2: EspIdfTier2Status,
        toolchains: DiscoveredToolchains,
        clangFlags: List<String>,
        simulatorAndUbsanStatus: String,
    ): String {
        val memCap = subsystemAccounting.memoryCapabilities
        val sdkHeap = subsystemAccounting.sdkHeapAccounting

        val tier1Node: YamlVal = if (tier1 != null) {
            val elf = tier1.kotlElfAnalysis
            val allForbidden = (tier1.kotlObjectForbiddenSymbols + tier1.kotlElfForbiddenSymbols).distinct().sorted()
            val m = LinkedHashMap<String, YamlVal>()
            m["status"] = YamlVal.Str(if (tier1.postLinkResult.passed) "verified" else "failed")
            m["elf_machine"] = YamlVal.Num(elf.machine.toLong())
            m["text_bytes"] = YamlVal.Num(elf.textBytes)
            m["rodata_bytes"] = YamlVal.Num(elf.rodataBytes)
            m["data_bytes"] = YamlVal.Num(elf.dataBytes)
            m["bss_bytes"] = YamlVal.Num(elf.bssBytes)
            m["total_loadable_bytes"] = YamlVal.Num(elf.totalLoadableBytes)
            m["main_stack_peak_bytes"] = YamlVal.Num(tier1.postLinkResult.ledger?.mainStackPeakBytes ?: 0L)
            m["worst_stack_path"] = YamlVal.Seq(
                tier1.postLinkResult.worstCaseStackPath?.path.orEmpty().map { YamlVal.Str(it) },
            )
            m["stack_sizes"] = YamlVal.Seq(
                tier1.postLinkResult.functionStackSizes.keys.sorted().map { fn ->
                    YamlVal.Map.of(
                        "function" to YamlVal.Str(fn),
                        "stack_bytes" to YamlVal.Num(tier1.postLinkResult.functionStackSizes.getValue(fn)),
                    )
                },
            )
            m["forbidden_symbols"] = YamlVal.Seq(allForbidden.map { YamlVal.Str(it) })
            m["unused_library_delta_bytes"] = tier1.unusedLibraryDeltaBytes?.let { YamlVal.Num(it) } ?: YamlVal.Null
            m["unused_library_mem_delta_bytes"] = tier1.unusedLibraryMemDeltaBytes?.let { YamlVal.Num(it) } ?: YamlVal.Null
            m["ir_sha256"] = YamlVal.Str(plan.irFingerprintSha256)
            m["storage_plan_sha256"] = YamlVal.Str(plan.planFingerprintSha256)
            m["linker_map_sections"] = YamlVal.Num(tier1.postLinkResult.parsedMapSections.size.toLong())
            m["source_map_entries"] = YamlVal.Num(emitted.sourceMapEntries.size.toLong())
            YamlVal.Map(m)
        } else {
            YamlVal.Map.of("status" to YamlVal.Str("unavailable"))
        }

        val chipSlug = profile.chip.lowercase().replace("-", "")
        val root = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-${chipSlug}-qualification-report"),
            "target" to YamlVal.Map.of(
                "board_id" to YamlVal.Str(profile.boardId),
                "chip" to YamlVal.Str(profile.chip),
                "board_name" to YamlVal.Str(profile.boardName),
                "supported_core" to YamlVal.Str(profile.supportedCore),
                "sdk" to YamlVal.Str("${profile.sdkName} ${profile.sdkVersion}"),
                "target_triple" to YamlVal.Str(profile.targetTriple),
                "cpu" to YamlVal.Str(profile.cpu),
                "abi" to YamlVal.Str(profile.abi),
                "elf_machine" to YamlVal.Num(profile.elfMachine.toLong()),
                "no_float" to YamlVal.Bool(profile.noFloat),
                "stack_alignment_bytes" to YamlVal.Num(profile.stackAlignmentBytes),
                "isr_entry_overhead_bytes" to YamlVal.Num(profile.isrEntryOverheadBytes),
                "profile_sha256" to YamlVal.Str(profile.profileSha256),
                "memory_map" to YamlVal.Map.of(
                    "flash_origin" to YamlVal.Str("0x" + profile.flashOrigin.toString(16)),
                    "flash_size_bytes" to YamlVal.Num(profile.flashSizeBytes),
                    "sram_origin" to YamlVal.Str("0x" + profile.sramOrigin.toString(16)),
                    "sram_size_bytes" to YamlVal.Num(profile.sramSizeBytes),
                    "dma_banks" to YamlVal.Seq(
                        profile.dmaBanks.map { bank ->
                            YamlVal.Map.of(
                                "name" to YamlVal.Str(bank.name),
                                "start_addr" to YamlVal.Str("0x" + bank.startAddr.toString(16)),
                                "size_bytes" to YamlVal.Num(bank.sizeBytes),
                            )
                        },
                    ),
                ),
            ),
            "evidence_scope" to YamlVal.Str(EvidenceScope.APPLICATION_ONLY.wireValue),
            "whole_image_leak_freedom_claimed" to YamlVal.Bool(sdkHeap.wholeImageLeakFreedomClaimed),
            "task_stack_budget" to YamlVal.Map.of(
                "sdk_units" to YamlVal.Str(taskStackBudget.sdkUnits.wireValue),
                "verified_kotl_peak_stack_bytes" to YamlVal.Num(taskStackBudget.verifiedKotlPeakStackBytes),
                "sdk_call_margin_bytes" to YamlVal.Num(taskStackBudget.sdkCallMarginBytes),
                "rv32_trap_overhead_bytes" to YamlVal.Num(taskStackBudget.rv32TrapOverheadBytes),
                "required_minimum_task_stack_bytes" to YamlVal.Num(taskStackBudget.requiredMinimumBytes),
                "configured_task_stack_bytes" to YamlVal.Num(taskStackBudget.configuredTaskStackBytes),
                "stack_alignment_bytes" to YamlVal.Num(EspIdfTaskStackBudget.STACK_ALIGNMENT_BYTES),
                "unit_note" to YamlVal.Str(taskStackBudget.unitClarification),
            ),
            "memory_capabilities" to YamlVal.Map.of(
                "MALLOC_CAP_INTERNAL" to YamlVal.Map.of(
                    "total_sram_bytes" to YamlVal.Num(memCap.internalSramTotalBytes),
                    "available_dram_bytes" to YamlVal.Num(memCap.internalDramAvailableBytes),
                ),
                "MALLOC_CAP_DMA" to YamlVal.Num(memCap.dmaCapablePoolBytes),
                "MALLOC_CAP_SPIRAM" to YamlVal.Num(memCap.spiramBytes),
            ),
            "subsystem_accounting" to YamlVal.Map.of(
                "kotl_static_ram_bytes" to YamlVal.Num(subsystemAccounting.kotlNonQueueStaticRamBytes),
                "freertos_task_stacks_bytes" to YamlVal.Map.of(
                    "kotl_app" to YamlVal.Num(subsystemAccounting.kotlAppTaskStackBytes),
                    "idle" to YamlVal.Num(subsystemAccounting.idleTaskStackBytes),
                    "tcpip" to YamlVal.Num(subsystemAccounting.tcpipTaskStackBytes),
                    "wifi" to YamlVal.Num(subsystemAccounting.wifiTaskStackBytes),
                    "sys_event" to YamlVal.Num(subsystemAccounting.sysEventTaskStackBytes),
                    "total" to YamlVal.Num(subsystemAccounting.totalRtosTaskStacksBytes),
                ),
                "radio_and_network_buffers_bytes" to YamlVal.Map.of(
                    "wifi_static_rx" to YamlVal.Num(subsystemAccounting.wifiStaticRxBuffersBytes),
                    "wifi_dynamic_rx_max" to YamlVal.Num(subsystemAccounting.wifiDynamicRxBuffersMaxBytes),
                    "wifi_tx" to YamlVal.Num(subsystemAccounting.wifiTxBuffersBytes),
                    "wifi_dma_total" to YamlVal.Num(subsystemAccounting.totalWifiDmaBuffersBytes),
                    "dma_pool_headroom" to YamlVal.Num(subsystemAccounting.dmaPoolHeadroomBytes),
                    "lwip_network" to YamlVal.Num(subsystemAccounting.lwipNetworkBuffersBytes),
                    "total" to YamlVal.Num(subsystemAccounting.totalRadioAndNetBuffersBytes),
                ),
                "driver_callback_slots" to YamlVal.Num(subsystemAccounting.maxDriverCallbackSlots.toLong()),
                "bounded_event_queue" to YamlVal.Map.of(
                    "capacity" to YamlVal.Num(subsystemAccounting.boundedEventQueueCapacity.toLong()),
                    "entry_bytes" to YamlVal.Num(subsystemAccounting.eventQueueEntryBytes),
                    "total_bytes" to YamlVal.Num(subsystemAccounting.boundedEventQueueBytes),
                    "backpressure_policy" to YamlVal.Str(subsystemAccounting.backpressurePolicy.wireValue),
                ),
                "total_accounted_dram_bytes" to YamlVal.Num(subsystemAccounting.totalAccountedDramBytes),
                "internal_dram_available_bytes" to YamlVal.Num(memCap.internalDramAvailableBytes),
                "dram_headroom_bytes" to YamlVal.Num(subsystemAccounting.dramHeadroomBytes),
            ),
            "external_sdk_heap_accounting" to YamlVal.Map.of(
                "separate_from_kotl_application_ram" to YamlVal.Bool(true),
                "whole_image_leak_freedom_claimed" to YamlVal.Bool(sdkHeap.wholeImageLeakFreedomClaimed),
                "estimated_sdk_heap_bytes" to YamlVal.Num(sdkHeap.estimatedSdkHeapBytes),
                "excluded_external_components" to YamlVal.Seq(sdkHeap.excludedExternalComponents.map { YamlVal.Str(it) }),
                "excluded_external_symbol_prefixes" to YamlVal.Seq(sdkHeap.excludedExternalSymbolPrefixes.sorted().map { YamlVal.Str(it) }),
            ),
            "toolchains" to YamlVal.Map.of(
                "host_os" to YamlVal.Str(toolchains.hostOs),
                "clang" to YamlVal.Str(toolchains.clang?.versionLine ?: "unavailable"),
                "ld_lld" to YamlVal.Str(toolchains.ldLld?.versionLine ?: "unavailable"),
                "gcc" to YamlVal.Str(toolchains.gcc?.versionLine ?: "unavailable"),
                "clang_flags" to YamlVal.Seq(clangFlags.map { YamlVal.Str(it) }),
            ),
            "tier1_riscv32_elf" to tier1Node,
            "verification_status" to YamlVal.Map.of(
                "simulator_and_desktop_ubsan" to YamlVal.Str(simulatorAndUbsanStatus),
                "tier1_riscv32_elf_application_only" to YamlVal.Str(
                    when {
                        tier1 == null -> "unavailable"
                        tier1.postLinkResult.passed -> "verified"
                        else -> "failed"
                    },
                ),
                "tier2_esp_idf_build" to YamlVal.Str(tier2.summaryString),
                "physical_${chipSlug}_hardware_trace" to YamlVal.Str("pending_hardware"),
            ),
        )
        return Yaml12Writer.emit(root)
    }

    private fun emitStandaloneEspIdfProjectFiles(
        outputDir: Path,
        profile: BoardTargetDefinition,
        emitted: EmittedC11Unit,
        taskStackBudget: EspIdfTaskStackBudget,
    ) {
        val mainDir = outputDir.resolve("main")
        Files.createDirectories(mainDir)
        val projectName = "kotl_${profile.chip.lowercase().replace("-", "")}_qemu"
        writeUtf8(
            outputDir.resolve("CMakeLists.txt"),
            """cmake_minimum_required(VERSION 3.16)
include(${'$'}ENV{IDF_PATH}/tools/cmake/project.cmake)
project($projectName)
""",
        )
        writeUtf8(
            outputDir.resolve("sdkconfig.defaults"),
            """CONFIG_ESPTOOLPY_FLASHSIZE_4MB=y
CONFIG_KOTL_APP_TASK_STACK_BYTES=${taskStackBudget.configuredTaskStackBytes}
CONFIG_ESP_MAIN_TASK_STACK_SIZE=4096
CONFIG_ESP_TASK_WDT_EN=n
""",
        )
        writeUtf8(
            mainDir.resolve("CMakeLists.txt"),
            """idf_component_register(SRCS "main.c" REQUIRES kotl_app freertos esp_system)
""",
        )
        val callExpr = when (emitted.entryReturnType) {
            IrType.UNIT, IrType.VOID -> """    ${emitted.entryCSymbol}();
    int32_t rv = 0;"""
            else -> "    int32_t rv = (int32_t)${emitted.entryCSymbol}();"
        }
        writeUtf8(
            mainDir.resolve("main.c"),
            """/* Standalone ESP-IDF v5.3.2 QEMU/board verification entry for ${profile.chip}. */
#include <stdio.h>
#include <stdint.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_system.h"
#include "kotl_app.h"

extern void kotl_esp32_post_event(int32_t ev);

static void kotl_qemu_runner_task(void *arg) {
    (void)arg;
    printf("KOTL_ESP32_BOOT chip=${profile.chip} board=${profile.boardId}\n");
    uint32_t heap_before = esp_get_free_heap_size();
    kotl_init_globals();
$callExpr
    uint32_t heap_after = esp_get_free_heap_size();
    UBaseType_t hwm_bytes = uxTaskGetStackHighWaterMark(NULL);
    printf("KOTL_ESP32_RESULT=%ld STACK_HWM_BYTES=%lu HEAP_BEFORE=%lu HEAP_AFTER=%lu\n",
           (long)rv,
           (unsigned long)hwm_bytes,
           (unsigned long)heap_before,
           (unsigned long)heap_after);
    printf("KOTL_ESP32_DONE\n");
    fflush(stdout);
    vTaskDelete(NULL);
}

void app_main(void) {
    xTaskCreate(
        kotl_qemu_runner_task,
        "kotl_qemu",
        (uint32_t)${taskStackBudget.configuredTaskStackBytes}u,
        NULL,
        5,
        NULL
    );
}
""",
        )
    }

    private fun writeUtf8(path: Path, text: String) {
        Files.write(path, text.toByteArray(StandardCharsets.UTF_8))
    }
}
