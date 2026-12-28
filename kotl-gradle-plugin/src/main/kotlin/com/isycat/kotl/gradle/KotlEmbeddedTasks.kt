package com.isycat.kotl.gradle

import com.isycat.kotl.board.esp32.Esp32C3BoardProfile
import com.isycat.kotl.board.esp32.Esp32C6BoardProfile
import com.isycat.kotl.board.esp32.Esp32ComponentBuilder
import com.isycat.kotl.board.esp32.EspIdfTaskStackBudget
import com.isycat.kotl.board.mcus.KeyboardMcuFirmwareBuilder
import com.isycat.kotl.board.mcus.KeyboardMcuProfiles
import com.isycat.kotl.board.pico.BoardTargetDefinition
import com.isycat.kotl.board.pico.EvidenceScope
import com.isycat.kotl.board.pico.PicoFirmwareBuilder
import com.isycat.kotl.board.pico.PostLinkEvidenceVerifier
import com.isycat.kotl.board.pico.Rp2040BoardProfile
import com.isycat.kotl.board.pico.Rp2350ArmBoardProfile
import com.isycat.kotl.board.pico.Rp2350RiscvBoardProfile
import com.isycat.kotl.compiler.IntrinsicContract
import com.isycat.kotl.compiler.IntrinsicDeclarations
import com.isycat.kotl.compiler.IrType
import com.isycat.kotl.compiler.embedded.StorageReportWriter
import com.isycat.kotl.compiler.embedded.ToolchainDiscovery
import com.isycat.kotl.compiler.embedded.Yaml12Writer
import com.isycat.kotl.compiler.embedded.YamlVal
import com.isycat.kotl.compiler.storage.StorageAnalyzer
import com.isycat.kotl.compiler.storage.StoragePlanValidator
import com.isycat.kotl.compiler.storage.StorageVerificationException
import com.isycat.kotl.model.MemoryExplicitnessPolicy
import com.isycat.kotl.sourceindex.CompatibilityProfiles
import com.isycat.kotl.sourceindex.IndexedModuleInput
import com.isycat.kotl.sourceindex.LocalIndexCache
import com.isycat.kotl.sourceindex.ManifestHashes
import com.isycat.kotl.sourceindex.ManifestHintPolicy
import com.isycat.kotl.sourceindex.MetricsCollector
import com.isycat.kotl.sourceindex.ReachabilityVerifier
import com.isycat.kotl.sourceindex.SourceFileEntry
import com.isycat.kotl.sourceindex.TolerantKotlinScanner
import com.isycat.kotl.sourceindex.VerificationMode
import com.isycat.kotl.tooling.v1.ModuleUnit
import com.isycat.kotl.tooling.v1.SourceUnit
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.LocalState
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Locale

/**
 * `buildKotlRp2040`: opt-in configuration-cache-safe task that resolves locked/pinned Kotlin
 * source dependencies, selectively prunes unreachable library code, builds RP2040 firmware via
 * [PicoFirmwareBuilder], verifies storage and post-link evidence, and emits deterministic
 * LF-only YAML 1.2 qualification reports.
 */
@CacheableTask
abstract class BuildKotlRp2040Task : DefaultTask() {
    @get:Input
    @get:Optional
    abstract val targetProfileKind: Property<String>

    @get:Input
    @get:Optional
    abstract val toolchainFingerprint: Property<String>

    @get:Input
    @get:Optional
    abstract val stackBytesLimit: Property<Long>

    @get:Input
    @get:Optional
    abstract val applicationRamBytesLimit: Property<Long>

    @get:Input
    @get:Optional
    abstract val allowRecursion: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowExceptions: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowFloatingPoint: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitReclaim: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitBorrow: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitSurrender: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val applyMemoryPolicyToDependencies: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val resolvedFeatures: Property<ResolvedFeaturePolicy>

    @get:Input
    abstract val moduleCoordinates: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:Input
    abstract val graphSnapshot: Property<ResolvedGraphSnapshot>

    @get:Internal
    abstract val kotlSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val kmpCommonSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val jvmSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val genericSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val projectSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val sidecarViewMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val localSubstitutions: MapProperty<String, String>

    @get:Input
    @get:Optional
    abstract val substitutedCoordinates: SetProperty<String>

    @get:Input
    @get:Optional
    abstract val gradleVerificationEnabled: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val resolvableConfigurationName: Property<String>

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val substitutionDirectories: ConfigurableFileCollection

    @get:Input
    abstract val mavenRepoUrls: ListProperty<String>

    @get:Input
    abstract val offlineMode: Property<Boolean>

    @get:Input
    abstract val trustedArchiveDigests: MapProperty<String, String>

    @get:Input
    abstract val requireLockOrDigests: Property<Boolean>

    @get:Input
    abstract val verifyManifestHints: Property<Boolean>

    @get:Input
    abstract val failOnManifestIntegrityMismatch: Property<Boolean>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gradleLockfile: RegularFileProperty

    @get:Input
    abstract val maxCompressedBytes: Property<Long>

    @get:Input
    abstract val maxExpandedBytes: Property<Long>

    @get:Input
    abstract val maxExpansionRatio: Property<Double>

    @get:Input
    abstract val maxEntryCount: Property<Int>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val resolvedSourceFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fallbackMavenFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectSourceDirectories: ConfigurableFileCollection

    @get:LocalState
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val entryFunction: Property<String>

    @get:Input
    abstract val evidenceScope: Property<String>

    @get:Input
    abstract val excludedExternalComponents: ListProperty<String>

    @get:Input
    abstract val excludedExternalSymbolPrefixes: SetProperty<String>

    @get:Input
    abstract val requireTier1PostLink: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun buildRp2040Firmware() {
        val limits = TaskSourceLoader.buildArchiveLimits(
            maxCompressedBytes.get(),
            maxExpandedBytes.get(),
            maxExpansionRatio.get(),
            maxEntryCount.get(),
        )
        val cacheRoot = cacheDir.get().asFile
        val cache = LocalIndexCache(cacheRoot)
        val metrics = MetricsCollector()
        val lockedCoords = gradleLockfile.orNull?.asFile?.let {
            KotlSourceResolver.parseGradleLockfileCoordinates(it, resolvableConfigurationName.orNull)
        }.orEmpty()

        val graph = graphSnapshot.get()
        val (depModules, _) = KotlSourceResolver.resolveAndIndexDependencies(
            graph = graph,
            kotlSourcesMap = kotlSourcesMap.orNull ?: ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
            kmpCommonSourcesMap = kmpCommonSourcesMap.orNull ?: ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
            jvmSourcesMap = jvmSourcesMap.get(),
            genericSourcesMap = genericSourcesMap.get(),
            projectSourcesMap = projectSourcesMap.get(),
            sidecarViewMap = sidecarViewMap.get(),
            mavenRepoUrls = mavenRepoUrls.get(),
            offlineMode = offlineMode.get(),
            trustedArchiveDigests = trustedArchiveDigests.get(),
            requireLockOrDigests = requireLockOrDigests.get(),
            lockedCoordinates = lockedCoords,
            archiveLimits = limits,
            cacheDir = cacheRoot,
            cache = cache,
            metrics = metrics,
            localSubstitutions = localSubstitutions.orNull.orEmpty(),
            gradleVerificationEnabled = gradleVerificationEnabled.orNull == true,
        )

        val rootDeps = graph.components.firstOrNull { it.id == graph.rootId }?.dependencyIds.orEmpty()
        val localMod = TaskSourceLoader.loadLocalModule(
            moduleId = moduleCoordinates.get(),
            variant = variantName.get(),
            sourceRoots = projectSourceDirectories.files,
            dependencies = rootDeps,
            limits = limits,
            cache = cache,
            metrics = metrics,
        )
        val profileKind = targetProfileKind.orNull?.lowercase(Locale.ROOT) ?: "rp2040"
        val isRp2040 = profileKind == "rp2040"
        val baseProfile = when (profileKind) {
            "rp2040" -> Rp2040BoardProfile.DEFINITION
            "rp2350-arm", "rp2350" -> Rp2350ArmBoardProfile.DEFINITION
            "rp2350-riscv" -> Rp2350RiscvBoardProfile.DEFINITION
            else -> throw GradleException("Unknown Pico targetProfileKind '${targetProfileKind.orNull}' (expected rp2040, rp2350-arm, or rp2350-riscv)")
        }
        val chipLabel = baseProfile.chip
        val evidenceFileName = if (isRp2040) {
            "rp2040-qualification-evidence.yaml"
        } else {
            "${baseProfile.boardId}-qualification-evidence.yaml"
        }
        val evidenceKind = if (isRp2040) {
            "kotl-rp2040-qualification-evidence"
        } else {
            "kotl-${baseProfile.boardId}-qualification-evidence"
        }

        // H5: Enforce embedded feature policy fail-closed before compiling
        if (allowFloatingPoint.orNull == true && baseProfile.noFloat) {
            throw GradleException(
                "Configured features.floatingPoint = true is forbidden on no-float embedded target '${baseProfile.boardId}' ($chipLabel); " +
                    "floating-point arithmetic is disabled on strict no-float targets."
            )
        }
        if (allowRecursion.orNull == true) {
            throw GradleException(
                "Configured features.recursion = true is forbidden on strict bounded-stack embedded target '${baseProfile.boardId}' ($chipLabel); " +
                    "Phase 6 bounded-stack verification forbids unbounded recursion (use 'tailrec' for verified constant-stack loops)."
            )
        }
        if (allowExceptions.orNull == true) {
            throw GradleException(
                "Configured features.exceptions = true is forbidden on strict bounded-stack embedded target '${baseProfile.boardId}' ($chipLabel); " +
                    "Phase 6 bounded-stack verification forbids unwound exceptions and dynamic exception objects."
            )
        }

        if (localMod.files.isEmpty()) {
            throw GradleException(
                "No Kotlin source files found for $chipLabel build of '${moduleCoordinates.get()}'"
            )
        }

        val customStack = stackBytesLimit.orNull
        if (customStack != null && (customStack <= 0L || customStack > baseProfile.mainStackReservationBytes)) {
            throw GradleException(
                "Configured limits.stackBytes ($customStack B) must be in 1..${baseProfile.mainStackReservationBytes} B for ${baseProfile.boardId}"
            )
        }
        val usableSram = baseProfile.sramSizeBytes - baseProfile.boardReservedRamBytes
        val customAppRam = applicationRamBytesLimit.orNull
        if (customAppRam != null && (customAppRam <= 0L || customAppRam > usableSram)) {
            throw GradleException(
                "Configured limits.applicationRamBytes ($customAppRam B) must be in 1..$usableSram B for ${baseProfile.boardId}"
            )
        }
        val profile = baseProfile.copy(
            mainStackReservationBytes = customStack ?: baseProfile.mainStackReservationBytes,
            boardReservedRamBytes = if (customAppRam != null) {
                baseProfile.sramSizeBytes - customAppRam
            } else {
                baseProfile.boardReservedRamBytes
            },
        )
        val parsedScope = parseEvidenceScope(evidenceScope.get(), chipLabel)
        val extComponents = excludedExternalComponents.get()
        val extPrefixes = excludedExternalSymbolPrefixes.get()

        // H2: Validate PostLinkPolicy scope invariants up front (fail closed before building!)
        val postLinkPolicy = try {
            profile.toPostLinkPolicy(
                evidenceScope = parsedScope,
                excludedExternalComponents = extComponents,
                excludedExternalSymbolPrefixes = extPrefixes,
            )
        } catch (e: IllegalArgumentException) {
            throw GradleException("Invalid $chipLabel post-link policy: ${e.message}", e)
        }
        if (parsedScope == EvidenceScope.APPLICATION_ONLY && extComponents.isEmpty()) {
            throw GradleException(
                "$chipLabel evidenceScope 'application-only' requires non-empty excludedExternalComponents"
            )
        }
        if (parsedScope == EvidenceScope.WHOLE_IMAGE_STRICT &&
            (extComponents.isNotEmpty() || extPrefixes.isNotEmpty())
        ) {
            throw GradleException(
                "$chipLabel evidenceScope 'whole-image-strict' forbids excludedExternalComponents / excludedExternalSymbolPrefixes"
            )
        }

        val hintPolicy = ManifestHintPolicy(
            verifyHints = verifyManifestHints.get(),
            failOnIntegrityMismatch = failOnManifestIntegrityMismatch.get(),
        )
        val modules = EmbeddedModulePreparer.prepareEmbeddedModules(
            localMod = localMod,
            depModules = depModules,
            profile = profile,
            hintPolicy = hintPolicy,
            resolvedFeatures = resolvedFeatures.orNull,
        )

        val outDirFile = outputDir.get().asFile
        if (outDirFile.exists()) {
            outDirFile.listFiles()?.forEach { it.deleteRecursively() }
        }
        outDirFile.mkdirs()

        val xmmPolicy = MemoryExplicitnessPolicy.of(
            requireExplicitReclaim = requireExplicitReclaim.orNull == true,
            requireExplicitBorrow = requireExplicitBorrow.orNull == true,
            requireExplicitSurrender = requireExplicitSurrender.orNull == true,
            applyToDependencies = applyMemoryPolicyToDependencies.orNull == true,
        )

        val fw = try {
            PicoFirmwareBuilder.build(
                modules = modules,
                outputDir = outDirFile.toPath(),
                entryFunctionName = entryFunction.get(),
                profile = profile,
                memoryExplicitness = xmmPolicy,
            )
        } catch (e: RuntimeException) {
            throw GradleException("$chipLabel firmware build failed: ${e.message}", e)
        }

        fun purgeUnverifiedArtifacts() {
            // M2: Never leave unverified binaries or build reports claiming verified status on failure!
            listOf(
                "kotl_app.elf",
                "kotl_app.o",
                "kotl_app.map",
                "kotl_pico_runtime.o",
                "pico-build-report.yaml",
                evidenceFileName,
            ).forEach { File(outDirFile, it).delete() }
        }

        val compiledIr = fw.compiledIr
            ?: throw GradleException("Internal error: PicoFirmwareBuilder did not return CompiledIrResult")
        val baseBudgets = profile.toStorageBudgetConfig(fw.actualClangFlags).copy(memoryExplicitness = xmmPolicy)
        val budgets = if (customAppRam != null) {
            baseBudgets.copy(
                maxStaticRamBytes = minOf(baseBudgets.maxStaticRamBytes, customAppRam),
                maxTotalRamBytes = minOf(baseBudgets.maxTotalRamBytes, customAppRam),
            )
        } else {
            baseBudgets
        }

        val storageRes = StorageAnalyzer.analyze(
            module = compiledIr.module,
            budgets = budgets,
            contracts = profile.storageContracts,
            compilerFlags = fw.actualClangFlags,
            callerSlotFunctions = compiledIr.module.callerSlotFunctionIds,
        )
        LocalIndexCache.writeBytesAtomically(
            File(outDirFile, "storage-report.yaml"),
            StorageReportWriter.emitYamlReport(storageRes).toByteArray(Charsets.UTF_8),
        )
        val plan = try {
            storageRes.requirePassed()
        } catch (e: StorageVerificationException) {
            purgeUnverifiedArtifacts()
            throw GradleException("$chipLabel storage analysis failed:\n${e.message}", e)
        }

        val validationRes = StoragePlanValidator.validate(
            module = compiledIr.module,
            plan = plan,
            budgets = budgets,
            contracts = profile.storageContracts,
            compilerFlags = fw.actualClangFlags,
            callerSlotFunctions = compiledIr.module.callerSlotFunctionIds,
        )
        try {
            validationRes.requireValid()
        } catch (e: StorageVerificationException) {
            purgeUnverifiedArtifacts()
            throw GradleException("$chipLabel storage plan validation failed:\n${e.message}", e)
        }

        val tier1 = fw.tier1
        if (tier1 == null && requireTier1PostLink.get()) {
            purgeUnverifiedArtifacts()
            val targetDslName = if (isRp2040) "rp2040" else "rp2350"
            throw GradleException(
                "$chipLabel strict qualification requires Tier 1 Clang + ld.lld post-link verification, " +
                    "but no Clang/ld.lld toolchain was discovered on this host. " +
                    "(Set kotl.embedded.$targetDslName.requireTier1PostLink.set(false) only for non-qualifying C emission.)"
            )
        }
        var tier1Verified = false
        if (tier1 != null) {
            val postLink = PostLinkEvidenceVerifier.verify(
                module = compiledIr.module,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = tier1.kotlElfPath,
                mapPath = tier1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = profile.storageContracts,
                policy = postLinkPolicy,
                siteReports = storageRes.siteReports,
                callerSlotFunctions = compiledIr.module.callerSlotFunctionIds,
                kotlObjectAnalysis = tier1.kotlObjectAnalysis,
            )
            LocalIndexCache.writeBytesAtomically(
                File(outDirFile, "post-link-report.yaml"),
                postLink.yamlReport.toByteArray(Charsets.UTF_8),
            )
            try {
                postLink.requireVerified()
            } catch (e: StorageVerificationException) {
                purgeUnverifiedArtifacts()
                throw GradleException("$chipLabel post-link verification failed:\n${e.message}", e)
            }
            tier1Verified = true
        }

        // L2: Emit deterministic LF-only qualification evidence without local paths, timestamps,
        // or transient CLI flags so clean online and --offline builds stay byte-identical.
        val pinningPolicy = if (requireLockOrDigests.get()) "locked-or-digest-pinned" else "standard"
        val evidenceNode = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str(evidenceKind),
            "board_id" to YamlVal.Str(profile.boardId),
            "profile_sha256" to YamlVal.Str(profile.profileSha256),
            "contracts_sha256" to YamlVal.Str(plan.contractsFingerprint),
            "ir_sha256" to YamlVal.Str(plan.irFingerprintSha256),
            "storage_plan_sha256" to YamlVal.Str(plan.planFingerprintSha256),
            "compiler_flags_sha256" to YamlVal.Str(plan.compilerFlagsFingerprint),
            "evidence_scope" to YamlVal.Str(parsedScope.wireValue),
            "dependency_pinning_policy" to YamlVal.Str(pinningPolicy),
            "tier1_verified" to YamlVal.Bool(tier1Verified),
            "tier2_status" to YamlVal.Str(fw.tier2.status),
        )
        LocalIndexCache.writeBytesAtomically(
            File(outDirFile, evidenceFileName),
            Yaml12Writer.emitBytes(evidenceNode),
        )
    }

    private fun parseEvidenceScope(raw: String, chipLabel: String): EvidenceScope = when (raw.trim().lowercase(Locale.ROOT)) {
        EvidenceScope.WHOLE_IMAGE_STRICT.wireValue -> EvidenceScope.WHOLE_IMAGE_STRICT
        EvidenceScope.APPLICATION_ONLY.wireValue -> EvidenceScope.APPLICATION_ONLY
        else -> throw GradleException(
            "Unsupported $chipLabel evidenceScope '$raw'; expected '${EvidenceScope.WHOLE_IMAGE_STRICT.wireValue}' " +
                "or '${EvidenceScope.APPLICATION_ONLY.wireValue}'"
        )
    }
}

/**
 * Shared embedded dependency preparation enforcing [ReachabilityVerifier.verifyConsumption] and
 * [ManifestHintPolicy] across RP2040, RP2350, ESP32-C3, and ESP32-C6 targets.
 */
internal object EmbeddedModulePreparer {
    private const val BOARD_STUB_MODULE_ID: String = ":kotl-embedded-board-stubs"

    fun prepareEmbeddedModules(
        localMod: IndexedModuleInput,
        depModules: List<IndexedModuleInput>,
        profile: BoardTargetDefinition,
        hintPolicy: ManifestHintPolicy,
        resolvedFeatures: ResolvedFeaturePolicy? = null,
    ): List<ModuleUnit> {
        val hasCustomFeaturePolicy = resolvedFeatures != null && resolvedFeatures.hasRestrictions
        if (depModules.isEmpty() && !hasCustomFeaturePolicy) {
            return listOf(
                ModuleUnit(
                    moduleId = localMod.moduleId,
                    sources = localMod.files.map { f -> SourceUnit(path = f.path, code = f.text, sha256 = f.sha256) },
                    dependencies = emptyList(),
                )
            )
        }

        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val orderedInputs = depModules.sortedWith(compareBy(cmp) { it.moduleId }) + localMod
        // M3: Track consumer-local declarations per package (not unreachable dependency decls)
        val localDeclaredByPkg = LinkedHashMap<String, MutableSet<String>>()
        for (sf in localMod.scannedFiles) {
            val declSet = localDeclaredByPkg.getOrPut(sf.packageName) { LinkedHashSet() }
            for (d in sf.declarations) declSet += d.name
        }
        val referencedByPkg = LinkedHashMap<String, MutableSet<String>>()
        for (mod in orderedInputs) {
            for (sf in mod.scannedFiles) {
                val refSet = referencedByPkg.getOrPut(sf.packageName) { LinkedHashSet() }
                for (d in sf.declarations) refSet += d.referencedNames
            }
        }

        val stubEntries = ArrayList<SourceFileEntry>()
        val stubPackages = LinkedHashSet<String>()
        var stubIndex = 0
        var emittedToIntArrayStub = false
        for (pkg in referencedByPkg.keys.sortedWith(cmp)) {
            val refs = referencedByPkg.getValue(pkg)
            val existingLocalDecls = localDeclaredByPkg[pkg].orEmpty()
            val lines = ArrayList<String>()
            if (pkg.isNotEmpty()) {
                lines += "package $pkg"
            }
            var hasStub = false
            for (intr in profile.allowedIntrinsics) {
                if (intr.kotlinName in refs && intr.kotlinName !in existingLocalDecls) {
                    lines += renderIntrinsicStub(intr)
                    hasStub = true
                }
            }
            if ("registerHandler" in refs && "registerHandler" !in existingLocalDecls) {
                lines += "fun registerHandler(handler: () -> Unit) {}"
                hasStub = true
            }
            if ("dispatchHandler" in refs && "dispatchHandler" !in existingLocalDecls) {
                lines += "fun dispatchHandler() {}"
                hasStub = true
            }
            if ("clearHandler" in refs && "clearHandler" !in existingLocalDecls) {
                lines += "fun clearHandler() {}"
                hasStub = true
            }
            // M3: Emit extension stubs once in the primary referencing package to avoid wildcard ambiguity
            if (!emittedToIntArrayStub && "toIntArray" in refs && "toIntArray" !in existingLocalDecls) {
                lines += "fun Sequence<Int>.toIntArray(): IntArray = IntArray(0)"
                lines += "fun List<Int>.toIntArray(): IntArray = IntArray(0)"
                emittedToIntArrayStub = true
                hasStub = true
            }
            if (hasStub) {
                stubPackages += pkg
                val code = lines.joinToString("\n") + "\n"
                val bytes = code.toByteArray(Charsets.UTF_8)
                stubEntries += SourceFileEntry(
                    path = "kotl_embedded_stubs/BoardStubs${stubIndex++}.kt",
                    sourceSet = "main",
                    bytes = bytes,
                    text = code,
                    sha256 = ManifestHashes.sha256Hex(bytes),
                )
            }
        }

        val modulesForVerification: List<IndexedModuleInput> = if (stubEntries.isEmpty()) {
            orderedInputs
        } else {
            val scannedStubs = stubEntries.map { e ->
                TolerantKotlinScanner.scan(BOARD_STUB_MODULE_ID, e.path, e.text, e.sha256)
            }
            val stubArchiveSha = ManifestHashes.sha256Hex(stubEntries.joinToString("|") { "${it.path}:${it.sha256}" })
            val stubModule = IndexedModuleInput(
                moduleId = BOARD_STUB_MODULE_ID,
                variant = "${profile.boardId}-board-stubs",
                archiveSha256 = stubArchiveSha,
                sourceSets = listOf("main"),
                selectionReason = "${profile.boardId}-board-intrinsics",
                dependencies = emptyList(),
                files = stubEntries,
                scannedFiles = scannedStubs,
            )
            val augmentedInputs = orderedInputs.map { mod ->
                val needsStub = mod.moduleId == localMod.moduleId ||
                    mod.scannedFiles.any { it.packageName in stubPackages }
                if (needsStub && BOARD_STUB_MODULE_ID !in mod.dependencies) {
                    mod.copy(dependencies = mod.dependencies + BOARD_STUB_MODULE_ID)
                } else {
                    mod
                }
            }
            listOf(stubModule) + augmentedInputs
        }

        val effectiveProfile = if (hasCustomFeaturePolicy) {
            CompatibilityProfiles.SANDBOX_V1.withNarrowedFeatures(
                explicitAllowed = resolvedFeatures.explicitAllowed,
                denied = resolvedFeatures.denied,
            )
        } else {
            CompatibilityProfiles.SANDBOX_V1
        }
        val verification = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = localMod.moduleId,
            modules = modulesForVerification,
            profile = effectiveProfile,
            mode = VerificationMode.SELECTIVE,
            hintPolicy = hintPolicy,
        )
        val approvedBundle = verification.approvedBundle
        if (!verification.success || approvedBundle == null) {
            val details = verification.diagnostics.joinToString("\n  - ") { it.format() }
            throw GradleException(
                "${profile.chip} selective dependency verification failed for '${localMod.moduleId}':\n  - $details"
            )
        }
        return approvedBundle.toModuleUnits()
            .filter { it.moduleId != BOARD_STUB_MODULE_ID }
            .map { unit -> unit.copy(dependencies = unit.dependencies.filter { it != BOARD_STUB_MODULE_ID }) }
    }

    private fun renderIntrinsicStub(contract: IntrinsicContract): String {
        val params = contract.paramNames.zip(contract.paramTypes).joinToString(", ") { (name, type) ->
            "$name: ${IntrinsicDeclarations.kotlinTypeName(type)}"
        }
        val retSuffix = when (val ret = contract.returnType) {
            IrType.UNIT, IrType.VOID -> " {}"
            IrType.I32 -> ": Int = 0"
            IrType.I64 -> ": Long = 0L"
            IrType.U32 -> ": UInt = 0u"
            IrType.U64 -> ": ULong = 0uL"
            IrType.BOOL -> ": Boolean = false"
            is IrType.StrView -> ": String = \"\""
            is IrType.IntArray -> ": IntArray = IntArray(0)"
            is IrType.Nullable -> ": ${IntrinsicDeclarations.kotlinTypeName(ret)} = null"
            else -> " {}"
        }
        return "fun ${contract.kotlinName}($params)$retSuffix"
    }
}

/**
 * `flashKotlPico`: strictly standalone, opt-in explicit Gradle task for flashing a built Tier 2
 * RP2040 UF2 firmware image onto an explicitly configured, verified BOOTSEL volume.
 *
 * Hardened against symlink escapes, unsafe filenames, unbounded reads, wrong-MCU UF2 family IDs,
 * and spoofed/missing `INFO_UF2.TXT` volumes. NEVER wired as a dependency or finalizer of
 * `assemble`, `build`, `check`, `test`, `jar`, `buildKotlRp2040`, `verifyKotlCompatibility`,
 * `generateKotlMetadata`, or any `publish*` task.
 */
@DisableCachingByDefault(because = "Flashes a UF2 image to an external hardware BOOTSEL mount")
abstract class FlashKotlPicoTask : DefaultTask() {
    @get:Input
    @get:Optional
    abstract val uf2FilePath: Property<String>

    @get:Input
    @get:Optional
    abstract val mountDirectoryPath: Property<String>

    @get:Input
    abstract val dryRun: Property<Boolean>

    @get:OutputFile
    abstract val receiptFile: RegularFileProperty

    init {
        outputs.upToDateWhen { false }
    }

    @TaskAction
    fun flashPico() {
        val rawUf2Path = uf2FilePath.orNull?.takeIf { it.isNotBlank() }
            ?: throw GradleException(
                "RP2040 Tier 2 UF2 firmware path is unset. Build the Tier 2 Pico SDK UF2 firmware first before running flashKotlPico."
            )
        val uf2Path = Path.of(rawUf2Path)
        if (!Files.exists(uf2Path, LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(uf2Path) ||
            !Files.isRegularFile(uf2Path, LinkOption.NOFOLLOW_LINKS)
        ) {
            throw GradleException(
                "RP2040 Tier 2 UF2 firmware file is missing or not a regular non-symlink file (${uf2Path}). " +
                    "Build the Tier 2 Pico SDK UF2 firmware first before running flashKotlPico."
            )
        }

        val uf2Name = uf2Path.fileName?.toString().orEmpty()
        if (!SAFE_UF2_FILENAME.matches(uf2Name) ||
            uf2Name.equals("INFO_UF2.TXT", ignoreCase = true) ||
            uf2Name.equals("INDEX.HTM", ignoreCase = true)
        ) {
            throw GradleException(
                "Refusing to flash unsafe UF2 filename '$uf2Name': filename must match ^[A-Za-z0-9._-]+\\.uf2\$."
            )
        }

        val uf2Bytes = readBoundedNoFollow(uf2Path, MAX_UF2_BYTES, "UF2 firmware '$uf2Name'")
        validateRp2040Uf2Blocks(uf2Name, uf2Bytes)

        val rawMountPath = mountDirectoryPath.orNull?.takeIf { it.isNotBlank() }
            ?: throw GradleException(
                "Refusing to flash: kotl.embedded.rp2040.mountDirectory is not configured. " +
                    "Set an explicit RP2040 BOOTSEL volume directory containing INFO_UF2.TXT."
            )
        val mountPath = Path.of(rawMountPath)
        if (Files.isSymbolicLink(mountPath) || !Files.isDirectory(mountPath, LinkOption.NOFOLLOW_LINKS)) {
            throw GradleException(
                "Refusing to flash: configured BOOTSEL mountDirectory '$mountPath' " +
                    "does not exist, is a symlink, or is not a directory."
            )
        }
        val realMountPath = mountPath.toRealPath(LinkOption.NOFOLLOW_LINKS)

        val infoUf2Path = realMountPath.resolve("INFO_UF2.TXT")
        if (Files.isSymbolicLink(infoUf2Path) || !Files.isRegularFile(infoUf2Path, LinkOption.NOFOLLOW_LINKS)) {
            throw GradleException(
                "Refusing to write to unverified directory '$realMountPath': " +
                    "missing regular non-symlink INFO_UF2.TXT identifying an RP2040 BOOTSEL volume."
            )
        }
        val infoContent = readBoundedNoFollow(infoUf2Path, MAX_INFO_UF2_BYTES, "INFO_UF2.TXT")
            .toString(Charsets.UTF_8)
        if (!isValidRp2040BootselInfo(infoContent)) {
            throw GradleException(
                "Refusing to write to unverified directory '$realMountPath': " +
                    "INFO_UF2.TXT must contain 'UF2 Bootloader' and a 'Board-ID:' line identifying 'RPI-RP2'."
            )
        }

        val targetPath = realMountPath.resolve(uf2Name).normalize()
        if (targetPath.parent != realMountPath) {
            throw GradleException("Refusing to flash: resolved target path '$targetPath' escapes BOOTSEL mount '$realMountPath'.")
        }
        if (Files.isSymbolicLink(targetPath) ||
            (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS))
        ) {
            throw GradleException(
                "Refusing to flash: destination '$targetPath' is a symlink or non-regular file."
            )
        }

        val uf2Sha256 = ManifestHashes.sha256Hex(uf2Bytes)
        val isDryRun = dryRun.get()
        val action = if (isDryRun) {
            "dry-run-validated"
        } else {
            Files.newOutputStream(
                targetPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
            ).use { out ->
                out.write(uf2Bytes)
            }
            "flashed"
        }

        val receiptNode = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-rp2040-flash-receipt"),
            "board_id" to YamlVal.Str(Rp2040BoardProfile.BOARD_ID),
            "action" to YamlVal.Str(action),
            "dry_run" to YamlVal.Bool(isDryRun),
            "uf2_file_name" to YamlVal.Str(uf2Name),
            "uf2_size_bytes" to YamlVal.Num(uf2Bytes.size.toLong()),
            "uf2_sha256" to YamlVal.Str(uf2Sha256),
            "bootsel_verified" to YamlVal.Bool(true),
        )
        LocalIndexCache.writeBytesAtomically(receiptFile.get().asFile, Yaml12Writer.emitBytes(receiptNode))
    }

    private fun readBoundedNoFollow(path: Path, maxBytes: Long, label: String): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n.toLong()
                if (total > maxBytes) {
                    throw GradleException("Refusing to read $label: size exceeds $maxBytes byte safety limit.")
                }
                baos.write(buf, 0, n)
            }
        }
        return baos.toByteArray()
    }

    private fun validateRp2040Uf2Blocks(name: String, bytes: ByteArray) {
        if (bytes.size < UF2_BLOCK_BYTES || bytes.size % UF2_BLOCK_BYTES != 0) {
            throw GradleException(
                "File '$name' (${bytes.size} bytes) is not a valid UF2 image: size must be a positive multiple of $UF2_BLOCK_BYTES bytes."
            )
        }
        val totalBlocks = bytes.size / UF2_BLOCK_BYTES
        val seenBlockIndices = HashSet<Int>(totalBlocks)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalBlocks) {
            val off = i * UF2_BLOCK_BYTES
            val magic0 = buf.getInt(off)
            val magic1 = buf.getInt(off + 4)
            val flags = buf.getInt(off + 8)
            val payloadSize = buf.getInt(off + 16)
            val blockNo = buf.getInt(off + 20)
            val numBlocks = buf.getInt(off + 24)
            val familyId = buf.getInt(off + 28)
            val magicEnd = buf.getInt(off + 508)

            if (magic0 != UF2_MAGIC_START0 || magic1 != UF2_MAGIC_START1 || magicEnd != UF2_MAGIC_END) {
                throw GradleException(
                    "UF2 block $i in '$name' failed magic check (expected 0x0A324655 / 0x9E5D5157 / 0x0AB16F30)."
                )
            }
            if (payloadSize < 0 || payloadSize > UF2_MAX_PAYLOAD_BYTES) {
                throw GradleException(
                    "UF2 block $i in '$name' has invalid payloadSize=$payloadSize (must be in 0..$UF2_MAX_PAYLOAD_BYTES)."
                )
            }
            if (numBlocks != totalBlocks) {
                throw GradleException(
                    "UF2 block $i in '$name' declares numBlocks=$numBlocks but file contains $totalBlocks block(s)."
                )
            }
            if (blockNo !in 0 until totalBlocks || !seenBlockIndices.add(blockNo)) {
                throw GradleException(
                    "UF2 block $i in '$name' has invalid or duplicate blockNo=$blockNo (expected unique index in 0 until $totalBlocks)."
                )
            }
            if ((flags and UF2_FLAG_FAMILY_ID_PRESENT) != 0 && familyId != RP2040_UF2_FAMILY_ID) {
                throw GradleException(
                    "UF2 block $i in '$name' targets familyID=0x${familyId.toUInt().toString(16)} " +
                        "instead of RP2040 (0x${RP2040_UF2_FAMILY_ID.toUInt().toString(16)}); refusing to flash wrong-MCU firmware."
                )
            }
        }
    }

    private fun isValidRp2040BootselInfo(content: String): Boolean {
        val lines = content.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val hasBootloaderHeader = lines.any { it.startsWith("UF2 Bootloader", ignoreCase = true) }
        val hasRp2040BoardId = lines.any { line ->
            line.startsWith("Board-ID:", ignoreCase = true) &&
                line.substringAfter(':').trim().contains("RPI-RP2", ignoreCase = true)
        }
        return hasBootloaderHeader && hasRp2040BoardId
    }

    companion object {
        private const val UF2_BLOCK_BYTES: Int = 512
        private const val UF2_MAX_PAYLOAD_BYTES: Int = 476
        private const val MAX_UF2_BYTES: Long = 16L * 1024L * 1024L
        private const val MAX_INFO_UF2_BYTES: Long = 64L * 1024L
        private const val UF2_MAGIC_START0: Int = 0x0A324655
        private const val UF2_MAGIC_START1: Int = 0x9E5D5157.toInt()
        private const val UF2_MAGIC_END: Int = 0x0AB16F30
        private const val UF2_FLAG_FAMILY_ID_PRESENT: Int = 0x00002000
        private const val RP2040_UF2_FAMILY_ID: Int = 0xE48BFF56.toInt()
        private val SAFE_UF2_FILENAME: Regex = Regex("^[A-Za-z0-9._-]+\\.[uU][fF]2$")
    }
}

/**
 * `buildKotlEsp32C3` / `buildKotlEsp32C6`: opt-in configuration-cache-safe task building an
 * ESP-IDF v5.3.2 Kotl component and verifying RISC-V post-link evidence strictly under
 * [EvidenceScope.APPLICATION_ONLY].
 */
@CacheableTask
abstract class BuildKotlEsp32Task : DefaultTask() {
    @get:Input
    abstract val chipKind: Property<String>

    @get:Input
    @get:Optional
    abstract val toolchainFingerprint: Property<String>

    @get:Input
    abstract val moduleCoordinates: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:Input
    abstract val graphSnapshot: Property<ResolvedGraphSnapshot>

    @get:Internal
    abstract val kotlSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val kmpCommonSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val jvmSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val genericSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val projectSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val sidecarViewMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val localSubstitutions: MapProperty<String, String>

    @get:Input
    @get:Optional
    abstract val substitutedCoordinates: SetProperty<String>

    @get:Input
    @get:Optional
    abstract val gradleVerificationEnabled: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val resolvableConfigurationName: Property<String>

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val substitutionDirectories: ConfigurableFileCollection

    @get:Input
    abstract val mavenRepoUrls: ListProperty<String>

    @get:Input
    abstract val offlineMode: Property<Boolean>

    @get:Input
    abstract val trustedArchiveDigests: MapProperty<String, String>

    @get:Input
    abstract val requireLockOrDigests: Property<Boolean>

    @get:Input
    abstract val verifyManifestHints: Property<Boolean>

    @get:Input
    abstract val failOnManifestIntegrityMismatch: Property<Boolean>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gradleLockfile: RegularFileProperty

    @get:Input
    abstract val maxCompressedBytes: Property<Long>

    @get:Input
    abstract val maxExpandedBytes: Property<Long>

    @get:Input
    abstract val maxExpansionRatio: Property<Double>

    @get:Input
    abstract val maxEntryCount: Property<Int>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val resolvedSourceFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fallbackMavenFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectSourceDirectories: ConfigurableFileCollection

    @get:LocalState
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val entryFunction: Property<String>

    @get:Input
    abstract val boundedQueueCapacity: Property<Int>

    @get:Input
    abstract val taskPriority: Property<Int>

    @get:Input
    abstract val requireTier1PostLink: Property<Boolean>

    @get:Input
    abstract val emitStandaloneIdfProject: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val stackBytesLimit: Property<Long>

    @get:Input
    @get:Optional
    abstract val applicationRamBytesLimit: Property<Long>

    @get:Input
    @get:Optional
    abstract val requireExplicitReclaim: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitBorrow: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitSurrender: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val applyMemoryPolicyToDependencies: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowRecursion: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowExceptions: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowFloatingPoint: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val resolvedFeatures: Property<ResolvedFeaturePolicy>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun buildEsp32Component() {
        val limits = TaskSourceLoader.buildArchiveLimits(
            maxCompressedBytes.get(),
            maxExpandedBytes.get(),
            maxExpansionRatio.get(),
            maxEntryCount.get(),
        )
        val cacheRoot = cacheDir.get().asFile
        val cache = LocalIndexCache(cacheRoot)
        val metrics = MetricsCollector()
        val lockedCoords = gradleLockfile.orNull?.asFile?.let {
            KotlSourceResolver.parseGradleLockfileCoordinates(it, resolvableConfigurationName.orNull)
        }.orEmpty()
        val graph = graphSnapshot.get()
        val (depModules, _) = KotlSourceResolver.resolveAndIndexDependencies(
            graph = graph,
            kotlSourcesMap = kotlSourcesMap.orNull ?: ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
            kmpCommonSourcesMap = kmpCommonSourcesMap.orNull ?: ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
            jvmSourcesMap = jvmSourcesMap.get(),
            genericSourcesMap = genericSourcesMap.get(),
            projectSourcesMap = projectSourcesMap.get(),
            sidecarViewMap = sidecarViewMap.get(),
            mavenRepoUrls = mavenRepoUrls.get(),
            offlineMode = offlineMode.get(),
            trustedArchiveDigests = trustedArchiveDigests.get(),
            requireLockOrDigests = requireLockOrDigests.get(),
            lockedCoordinates = lockedCoords,
            archiveLimits = limits,
            cacheDir = cacheRoot,
            cache = cache,
            metrics = metrics,
            localSubstitutions = localSubstitutions.orNull.orEmpty(),
            gradleVerificationEnabled = gradleVerificationEnabled.orNull == true,
        )
        val rootDeps = graph.components.firstOrNull { it.id == graph.rootId }?.dependencyIds.orEmpty()
        val localMod = TaskSourceLoader.loadLocalModule(
            moduleId = moduleCoordinates.get(),
            variant = variantName.get(),
            sourceRoots = projectSourceDirectories.files,
            dependencies = rootDeps,
            limits = limits,
            cache = cache,
            metrics = metrics,
        )
        if (localMod.files.isEmpty()) {
            throw GradleException("No Kotlin source files found for ${chipKind.get()} build of '${moduleCoordinates.get()}'")
        }
        val baseProfile = when (chipKind.get().lowercase(Locale.ROOT)) {
            "esp32c3", "esp32-c3" -> Esp32C3BoardProfile.DEFINITION
            "esp32c6", "esp32-c6" -> Esp32C6BoardProfile.DEFINITION
            else -> throw GradleException("Unsupported ESP32 chipKind '${chipKind.get()}' (expected esp32c3 or esp32c6)")
        }
        if (allowFloatingPoint.orNull == true && baseProfile.noFloat) {
            throw GradleException(
                "Configured features.floatingPoint = true is forbidden on no-float embedded target '${baseProfile.boardId}' (${baseProfile.chip})."
            )
        }
        if (allowRecursion.orNull == true) {
            throw GradleException(
                "Configured features.recursion = true is forbidden on strict bounded-stack embedded target '${baseProfile.boardId}' (${baseProfile.chip})."
            )
        }
        if (allowExceptions.orNull == true) {
            throw GradleException(
                "Configured features.exceptions = true is forbidden on strict bounded-stack embedded target '${baseProfile.boardId}' (${baseProfile.chip})."
            )
        }
        val usableSram = baseProfile.sramSizeBytes - baseProfile.boardReservedRamBytes
        val customStack = stackBytesLimit.orNull
        if (customStack != null && (
                customStack <= 0L ||
                    customStack < EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES ||
                    customStack > usableSram ||
                    (customStack % baseProfile.stackAlignmentBytes) != 0L
                )
        ) {
            throw GradleException(
                "Configured limits.stackBytes ($customStack B) must be ${baseProfile.stackAlignmentBytes}-byte aligned " +
                    "and in ${EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES}..$usableSram B for ${baseProfile.boardId}"
            )
        }
        val customAppRam = applicationRamBytesLimit.orNull
        if (customAppRam != null && (customAppRam <= 0L || customAppRam > usableSram)) {
            throw GradleException(
                "Configured limits.applicationRamBytes ($customAppRam B) must be in 1..$usableSram B for ${baseProfile.boardId}"
            )
        }
        val profile = baseProfile.copy(
            mainStackReservationBytes = customStack ?: baseProfile.mainStackReservationBytes,
            boardReservedRamBytes = if (customAppRam != null) {
                baseProfile.sramSizeBytes - customAppRam
            } else {
                baseProfile.boardReservedRamBytes
            },
        )
        val hintPolicy = ManifestHintPolicy(
            verifyHints = verifyManifestHints.get(),
            failOnIntegrityMismatch = failOnManifestIntegrityMismatch.get(),
        )
        val modules = EmbeddedModulePreparer.prepareEmbeddedModules(
            localMod = localMod,
            depModules = depModules,
            profile = profile,
            hintPolicy = hintPolicy,
            resolvedFeatures = resolvedFeatures.orNull,
        )
        val outDirFile = outputDir.get().asFile
        if (outDirFile.exists()) {
            outDirFile.listFiles()?.forEach { it.deleteRecursively() }
        }
        outDirFile.mkdirs()
        val xmmPolicy = MemoryExplicitnessPolicy.of(
            requireExplicitReclaim = requireExplicitReclaim.orNull == true,
            requireExplicitBorrow = requireExplicitBorrow.orNull == true,
            requireExplicitSurrender = requireExplicitSurrender.orNull == true,
            applyToDependencies = applyMemoryPolicyToDependencies.orNull == true,
        )
        try {
            Esp32ComponentBuilder.build(
                modules = modules,
                outputDir = outDirFile.toPath(),
                entryFunctionName = entryFunction.get(),
                toolchains = ToolchainDiscovery.discover(),
                taskPriority = taskPriority.get(),
                boundedQueueCapacity = boundedQueueCapacity.get(),
                configuredTaskStackBytes = customStack,
                requireTier1PostLink = requireTier1PostLink.get(),
                profile = profile,
                emitStandaloneIdfProject = emitStandaloneIdfProject.get(),
                memoryExplicitness = xmmPolicy,
            )
        } catch (e: RuntimeException) {
            throw GradleException("${profile.chip} component build failed: ${e.message}", e)
        }
    }
}

/**
 * `buildKotlDropCtrlV1`, `buildKotlDropCtrlV2`, `buildKotlGmmkProRev1`, `buildKotlGmmkProRev2`,
 * `buildKotlAk820Pro`, `buildKotlAk820ProRadio`: opt-in configuration-cache-safe bare-metal
 * firmware build & verification tasks for all 6 Drop CTRL / dittoKEYS `:board-mcus` targets.
 */
@CacheableTask
abstract class BuildKotlKeyboardMcuTask : DefaultTask() {
    @get:Input
    abstract val targetKey: Property<String>

    @get:Input
    @get:Optional
    abstract val toolchainFingerprint: Property<String>

    @get:Input
    @get:Optional
    abstract val stackBytesLimit: Property<Long>

    @get:Input
    @get:Optional
    abstract val applicationRamBytesLimit: Property<Long>

    @get:Input
    @get:Optional
    abstract val allowRecursion: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowExceptions: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val allowFloatingPoint: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val resolvedFeatures: Property<ResolvedFeaturePolicy>

    @get:Input
    @get:Optional
    abstract val requireExplicitReclaim: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitBorrow: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val requireExplicitSurrender: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val applyMemoryPolicyToDependencies: Property<Boolean>

    @get:Input
    abstract val moduleCoordinates: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:Input
    abstract val graphSnapshot: Property<ResolvedGraphSnapshot>

    @get:Internal
    abstract val kotlSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val kmpCommonSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val jvmSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val genericSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val projectSourcesMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val sidecarViewMap: Property<ResolvedArtifactMapSnapshot>

    @get:Internal
    abstract val localSubstitutions: MapProperty<String, String>

    @get:Input
    @get:Optional
    abstract val substitutedCoordinates: SetProperty<String>

    @get:Input
    @get:Optional
    abstract val gradleVerificationEnabled: Property<Boolean>

    @get:Input
    @get:Optional
    abstract val resolvableConfigurationName: Property<String>

    @get:InputFiles
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val substitutionDirectories: ConfigurableFileCollection

    @get:Input
    abstract val mavenRepoUrls: ListProperty<String>

    @get:Input
    abstract val offlineMode: Property<Boolean>

    @get:Input
    abstract val trustedArchiveDigests: MapProperty<String, String>

    @get:Input
    abstract val requireLockOrDigests: Property<Boolean>

    @get:Input
    abstract val verifyManifestHints: Property<Boolean>

    @get:Input
    abstract val failOnManifestIntegrityMismatch: Property<Boolean>

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gradleLockfile: RegularFileProperty

    @get:Input
    abstract val maxCompressedBytes: Property<Long>

    @get:Input
    abstract val maxExpandedBytes: Property<Long>

    @get:Input
    abstract val maxExpansionRatio: Property<Double>

    @get:Input
    abstract val maxEntryCount: Property<Int>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val resolvedSourceFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fallbackMavenFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val projectSourceDirectories: ConfigurableFileCollection

    @get:LocalState
    abstract val cacheDir: DirectoryProperty

    @get:Input
    abstract val entryFunction: Property<String>

    @get:Input
    abstract val evidenceScope: Property<String>

    @get:Input
    abstract val excludedExternalComponents: ListProperty<String>

    @get:Input
    abstract val excludedExternalSymbolPrefixes: SetProperty<String>

    @get:Input
    abstract val requireTier1PostLink: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun buildKeyboardMcuFirmware() {
        val baseTarget = try {
            KeyboardMcuProfiles.resolveByKey(targetKey.get())
        } catch (e: IllegalArgumentException) {
            throw GradleException(e.message ?: "Unknown keyboard MCU target", e)
        }
        val baseDef = baseTarget.definition
        val chipLabel = baseDef.chip

        if (allowFloatingPoint.orNull == true && baseDef.noFloat) {
            throw GradleException(
                "Configured features.floatingPoint = true is forbidden on no-float embedded target '${baseDef.boardId}' ($chipLabel)."
            )
        }
        if (allowRecursion.orNull == true) {
            throw GradleException(
                "Configured features.recursion = true is forbidden on strict bounded-stack embedded target '${baseDef.boardId}' ($chipLabel)."
            )
        }
        if (allowExceptions.orNull == true) {
            throw GradleException(
                "Configured features.exceptions = true is forbidden on strict bounded-stack embedded target '${baseDef.boardId}' ($chipLabel)."
            )
        }

        val customStack = stackBytesLimit.orNull
        if (customStack != null && (customStack <= 0L || customStack > baseDef.mainStackReservationBytes)) {
            throw GradleException(
                "Configured limits.stackBytes ($customStack B) must be in 1..${baseDef.mainStackReservationBytes} B for ${baseDef.boardId}"
            )
        }
        val usableSram = baseDef.sramSizeBytes - baseDef.boardReservedRamBytes
        val customAppRam = applicationRamBytesLimit.orNull
        if (customAppRam != null && (customAppRam <= 0L || customAppRam > usableSram)) {
            throw GradleException(
                "Configured limits.applicationRamBytes ($customAppRam B) must be in 1..$usableSram B for ${baseDef.boardId}"
            )
        }
        val narrowedDef = baseDef.copy(
            mainStackReservationBytes = customStack ?: baseDef.mainStackReservationBytes,
            boardReservedRamBytes = if (customAppRam != null) {
                baseDef.sramSizeBytes - customAppRam
            } else {
                baseDef.boardReservedRamBytes
            },
        )
        val narrowedTarget = baseTarget.copy(definition = narrowedDef)

        val parsedScope = when (evidenceScope.get().trim().lowercase(Locale.ROOT)) {
            EvidenceScope.WHOLE_IMAGE_STRICT.wireValue -> EvidenceScope.WHOLE_IMAGE_STRICT
            EvidenceScope.APPLICATION_ONLY.wireValue -> EvidenceScope.APPLICATION_ONLY
            else -> throw GradleException(
                "Unsupported $chipLabel evidenceScope '${evidenceScope.get()}'; expected 'whole-image-strict' or 'application-only'"
            )
        }
        val extComponents = excludedExternalComponents.get()
        val extPrefixes = excludedExternalSymbolPrefixes.get()
        if (parsedScope == EvidenceScope.APPLICATION_ONLY && extComponents.isEmpty()) {
            throw GradleException("$chipLabel evidenceScope 'application-only' requires non-empty excludedExternalComponents")
        }
        if (parsedScope == EvidenceScope.WHOLE_IMAGE_STRICT && (extComponents.isNotEmpty() || extPrefixes.isNotEmpty())) {
            throw GradleException("$chipLabel evidenceScope 'whole-image-strict' forbids excludedExternalComponents / excludedExternalSymbolPrefixes")
        }

        val limits = TaskSourceLoader.buildArchiveLimits(
            maxCompressedBytes.get(),
            maxExpandedBytes.get(),
            maxExpansionRatio.get(),
            maxEntryCount.get(),
        )
        val cacheRoot = cacheDir.get().asFile
        val cache = LocalIndexCache(cacheRoot)
        val metrics = MetricsCollector()
        val lockedCoords = gradleLockfile.orNull?.asFile?.let {
            KotlSourceResolver.parseGradleLockfileCoordinates(it, resolvableConfigurationName.orNull)
        }.orEmpty()
        val graph = graphSnapshot.get()
        val (depModules, _) = KotlSourceResolver.resolveAndIndexDependencies(
            graph = graph,
            kotlSourcesMap = kotlSourcesMap.orNull ?: ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
            kmpCommonSourcesMap = kmpCommonSourcesMap.orNull ?: ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
            jvmSourcesMap = jvmSourcesMap.get(),
            genericSourcesMap = genericSourcesMap.get(),
            projectSourcesMap = projectSourcesMap.get(),
            sidecarViewMap = sidecarViewMap.get(),
            mavenRepoUrls = mavenRepoUrls.get(),
            offlineMode = offlineMode.get(),
            trustedArchiveDigests = trustedArchiveDigests.get(),
            requireLockOrDigests = requireLockOrDigests.get(),
            lockedCoordinates = lockedCoords,
            archiveLimits = limits,
            cacheDir = cacheRoot,
            cache = cache,
            metrics = metrics,
            localSubstitutions = localSubstitutions.orNull.orEmpty(),
            gradleVerificationEnabled = gradleVerificationEnabled.orNull == true,
        )
        val rootDeps = graph.components.firstOrNull { it.id == graph.rootId }?.dependencyIds.orEmpty()
        val localMod = TaskSourceLoader.loadLocalModule(
            moduleId = moduleCoordinates.get(),
            variant = variantName.get(),
            sourceRoots = projectSourceDirectories.files,
            dependencies = rootDeps,
            limits = limits,
            cache = cache,
            metrics = metrics,
        )
        if (localMod.files.isEmpty()) {
            throw GradleException("No Kotlin source files found for $chipLabel build of '${moduleCoordinates.get()}'")
        }

        val hintPolicy = ManifestHintPolicy(
            verifyHints = verifyManifestHints.get(),
            failOnIntegrityMismatch = failOnManifestIntegrityMismatch.get(),
        )
        val modules = EmbeddedModulePreparer.prepareEmbeddedModules(
            localMod = localMod,
            depModules = depModules,
            profile = narrowedDef,
            hintPolicy = hintPolicy,
            resolvedFeatures = resolvedFeatures.orNull,
        )

        val outDirFile = outputDir.get().asFile
        if (outDirFile.exists()) {
            outDirFile.listFiles()?.forEach { it.deleteRecursively() }
        }
        outDirFile.mkdirs()

        val xmmPolicy = MemoryExplicitnessPolicy.of(
            requireExplicitReclaim = requireExplicitReclaim.orNull == true,
            requireExplicitBorrow = requireExplicitBorrow.orNull == true,
            requireExplicitSurrender = requireExplicitSurrender.orNull == true,
            applyToDependencies = applyMemoryPolicyToDependencies.orNull == true,
        )

        val result = try {
            KeyboardMcuFirmwareBuilder.buildApplication(
                target = narrowedTarget,
                outputDir = outDirFile.toPath(),
                modules = modules,
                entryFunctionName = entryFunction.get(),
                memoryExplicitness = xmmPolicy,
                evidenceScope = parsedScope,
                excludedExternalComponents = extComponents,
                excludedExternalSymbolPrefixes = extPrefixes,
                requireTier1PostLink = requireTier1PostLink.get(),
                toolchains = ToolchainDiscovery.discover(),
            )
        } catch (t: Throwable) {
            listOf(
                "kotl_app.elf",
                "kotl_app.o",
                "kotl_app_rt.o",
                "kotl_app.map",
                "${narrowedDef.boardId}.bin",
                "${narrowedDef.boardId}.uf2",
                "${narrowedDef.boardId}-qualification-evidence.yaml",
            ).forEach { File(outDirFile, it).delete() }
            if (t is GradleException) throw t
            throw GradleException("$chipLabel firmware build failed: ${t.message}", t)
        }

        val pinningPolicy = if (requireLockOrDigests.get()) "locked-or-digest-pinned" else "standard"
        val plan = result.storagePlan
        val evidenceNode = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-${narrowedDef.boardId}-qualification-evidence"),
            "board_id" to YamlVal.Str(narrowedDef.boardId),
            "chip" to YamlVal.Str(narrowedDef.chip),
            "reference_board" to YamlVal.Str(narrowedTarget.referenceBoard),
            "bootloader" to YamlVal.Str(narrowedTarget.bootloader.bootloaderName),
            "profile_sha256" to YamlVal.Str(narrowedDef.profileSha256),
            "contracts_sha256" to YamlVal.Str(plan.contractsFingerprint),
            "ir_sha256" to YamlVal.Str(plan.irFingerprintSha256),
            "storage_plan_sha256" to YamlVal.Str(plan.planFingerprintSha256),
            "compiler_flags_sha256" to YamlVal.Str(plan.compilerFlagsFingerprint),
            "evidence_scope" to YamlVal.Str(parsedScope.wireValue),
            "dependency_pinning_policy" to YamlVal.Str(pinningPolicy),
            "tier1_verified" to YamlVal.Bool(result.tier1Verified),
            "bootloader_verified" to YamlVal.Bool(result.bootloaderCheck?.passed == true),
            "uf2_emitted" to YamlVal.Bool(result.uf2Path != null),
        )
        LocalIndexCache.writeBytesAtomically(
            File(outDirFile, "${narrowedDef.boardId}-qualification-evidence.yaml"),
            Yaml12Writer.emitBytes(evidenceNode),
        )
    }
}
