package com.isycat.kotl.gradle

import com.isycat.kotl.model.MemoryExplicitnessPolicy
import com.isycat.kotl.sourceindex.ArchiveLimits
import com.isycat.kotl.sourceindex.BoundedZipReader
import com.isycat.kotl.sourceindex.CheckResultStatus
import com.isycat.kotl.sourceindex.CheckScope
import com.isycat.kotl.sourceindex.CompatibilityProfiles
import com.isycat.kotl.sourceindex.ExpectedComponentBinding
import com.isycat.kotl.sourceindex.IndexedModuleInput
import com.isycat.kotl.sourceindex.KotlManifest
import com.isycat.kotl.sourceindex.LocalIndexCache
import com.isycat.kotl.sourceindex.MANIFEST_FORMAT_VERSION_V2
import com.isycat.kotl.sourceindex.ManifestCheck
import com.isycat.kotl.sourceindex.ManifestDeclaration
import com.isycat.kotl.sourceindex.ManifestEmitter
import com.isycat.kotl.sourceindex.ManifestFunctionMemoryEffect
import com.isycat.kotl.sourceindex.ManifestHashes
import com.isycat.kotl.sourceindex.ManifestHintPolicy
import com.isycat.kotl.sourceindex.ManifestMemoryMetadata
import com.isycat.kotl.sourceindex.ManifestParameterMemoryEffect
import com.isycat.kotl.sourceindex.ManifestStatus
import com.isycat.kotl.sourceindex.ManifestValidator
import com.isycat.kotl.sourceindex.MetricsCollector
import com.isycat.kotl.sourceindex.ReachabilityVerifier
import com.isycat.kotl.sourceindex.StrictYaml12
import com.isycat.kotl.sourceindex.TolerantKotlinScanner
import com.isycat.kotl.sourceindex.VerificationMode
import com.isycat.kotl.sourceindex.YamlNode
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.LocalState
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File

/**
 * Shared helper reading a project's Kotlin source files deterministically for tasks.
 */
internal object TaskSourceLoader {
    fun loadLocalModule(
        moduleId: String,
        variant: String,
        sourceRoots: Set<File>,
        dependencies: List<String>,
        limits: ArchiveLimits,
        cache: LocalIndexCache,
        metrics: MetricsCollector,
    ): IndexedModuleInput {
        val existingDirs = sourceRoots.filter { it.isDirectory }.sortedBy { it.absolutePath }
        if (existingDirs.size == 1) {
            return cache.indexSourceDirectory(
                moduleId = moduleId,
                variant = variant,
                rootDir = existingDirs.single(),
                dependencies = dependencies,
                limits = limits,
                metrics = metrics,
            )
        }
        val allFiles = ArrayList<com.isycat.kotl.sourceindex.SourceFileEntry>()
        val allScanned = ArrayList<com.isycat.kotl.sourceindex.ScannedFile>()
        val allLicenses = ArrayList<com.isycat.kotl.sourceindex.LicenseEntry>()
        val seenPaths = HashSet<String>()
        for (dir in existingDirs) {
            val part = cache.indexSourceDirectory(
                moduleId = moduleId,
                variant = variant,
                rootDir = dir,
                dependencies = dependencies,
                limits = limits,
                metrics = metrics,
            )
            for (f in part.files) {
                if (seenPaths.add(f.path)) {
                    allFiles += f
                }
            }
            for (sf in part.scannedFiles) {
                if (allScanned.none { it.path == sf.path }) {
                    allScanned += sf
                }
            }
            allLicenses += part.licenses
        }
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val sortedFiles = allFiles.sortedWith(compareBy(cmp) { it.path })
        val sortedScanned = allScanned.sortedWith(compareBy(cmp) { it.path })
        val digest = ManifestHashes.sha256Hex(sortedFiles.joinToString("|") { "${it.path}:${it.sha256}" })
        return IndexedModuleInput(
            moduleId = moduleId,
            variant = variant,
            archiveSha256 = digest,
            sourceSets = listOf("main"),
            selectionReason = "local-project-directories",
            dependencies = dependencies,
            files = sortedFiles,
            scannedFiles = sortedScanned,
            licenses = allLicenses.distinctBy { it.path }.sortedWith(compareBy(cmp) { it.path }),
        )
    }

    fun buildArchiveLimits(
        maxCompressed: Long,
        maxExpanded: Long,
        maxRatio: Double,
        maxEntries: Int,
    ): ArchiveLimits = ArchiveLimits(
        maxCompressedBytes = maxCompressed,
        maxExpandedBytes = maxExpanded,
        maxExpansionRatio = maxRatio,
        maxEntryCount = maxEntries,
    )
}

/**
 * `indexKotlSources`: indexes project sources and resolved dependency archives using
 * [BoundedZipReader], [TolerantKotlinScanner], and [LocalIndexCache], emitting deterministic
 * `index-summary.yaml` and real telemetry `metrics.yaml`.
 */
@org.gradle.api.tasks.CacheableTask
abstract class IndexKotlSourcesTask : DefaultTask() {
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

    @get:OutputFile
    abstract val summaryFile: RegularFileProperty

    @get:OutputFile
    abstract val metricsFile: RegularFileProperty

    @TaskAction
    fun indexSources() {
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
        val (depModules, provenance) = KotlSourceResolver.resolveAndIndexDependencies(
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

        val provById = provenance.associateBy { it.component.id }
        val modulesNode = YamlNode.Sequence(
            (depModules + localMod)
                .sortedWith(compareBy(ManifestHashes.UNSIGNED_UTF8_COMPARATOR) { it.moduleId })
                .map { mod ->
                    val prov = provById[mod.moduleId]
                    YamlNode.Mapping(
                        linkedMapOf(
                            "moduleId" to YamlNode.StringValue(mod.moduleId),
                            "variant" to YamlNode.StringValue(mod.variant),
                            "archiveSha256" to YamlNode.StringValue(mod.archiveSha256),
                            "selectionReason" to YamlNode.StringValue(mod.selectionReason),
                            "resolutionMethod" to YamlNode.StringValue(prov?.sourceResolutionMethod ?: "local-project"),
                            "sidecarStatus" to YamlNode.StringValue(prov?.sidecarStatus ?: "none"),
                            "sourceSets" to YamlNode.Sequence(mod.sourceSets.map { YamlNode.StringValue(it) }),
                            "fileCount" to YamlNode.IntValue(mod.files.size.toLong()),
                            "declarationCount" to YamlNode.IntValue(mod.scannedFiles.sumOf { it.declarations.size }.toLong()),
                            "licenses" to YamlNode.Sequence(mod.licenses.map { YamlNode.StringValue(it.path) }),
                        )
                    )
                }
        )
        val summaryNode = YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "rootCoordinates" to YamlNode.StringValue(moduleCoordinates.get()),
                "modules" to modulesNode,
            )
        )
        LocalIndexCache.writeBytesAtomically(summaryFile.get().asFile, StrictYaml12.emitBytes(summaryNode))
        LocalIndexCache.writeBytesAtomically(metricsFile.get().asFile, metrics.snapshot().toYaml().toByteArray(Charsets.UTF_8))
    }
}

/**
 * `checkKotl<Profile>`: verifies application compatibility against a target profile using
 * [ReachabilityVerifier] + [LocalIndexCache], producing `report.yaml`, `approved-bundle.yaml`,
 * and `provenance-lock.yaml`.
 */
@org.gradle.api.tasks.CacheableTask
abstract class CheckKotlTask : DefaultTask() {
    @get:Input
    abstract val profileName: Property<String>

    @get:Input
    abstract val baseProfileId: Property<String>

    @get:Input
    abstract val grantedCapabilities: SetProperty<String>

    @get:Input
    abstract val verificationMode: Property<String>

    @get:Input
    @get:Optional
    abstract val entryExpression: Property<String>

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
    @get:Optional
    abstract val resolvedLimits: Property<ResolvedInterpreterLimits>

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

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gradleLockfile: RegularFileProperty

    @get:Input
    abstract val verifyManifestHints: Property<Boolean>

    @get:Input
    abstract val failOnManifestIntegrityMismatch: Property<Boolean>

    @get:Input
    abstract val maxCompressedBytes: Property<Long>

    @get:Input
    abstract val maxExpandedBytes: Property<Long>

    @get:Input
    abstract val maxExpansionRatio: Property<Double>

    @get:Input
    abstract val maxEntryCount: Property<Int>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val indexSummaryFile: RegularFileProperty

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

    @get:OutputFile
    abstract val reportFile: RegularFileProperty

    @get:OutputFile
    abstract val bundleFile: RegularFileProperty

    @get:OutputFile
    abstract val provenanceFile: RegularFileProperty

    @get:OutputFile
    abstract val metricsFile: RegularFileProperty

    @TaskAction
    fun checkCompatibility() {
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
        val (depModules, provenance) = KotlSourceResolver.resolveAndIndexDependencies(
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

        val baseProfile = CompatibilityProfiles.resolve(baseProfileId.get())
        val extraCaps = grantedCapabilities.get()
        val withCaps = if (extraCaps.isEmpty()) baseProfile else baseProfile.withGrantedCapabilities(baseProfile.allowedCapabilities + extraCaps)
        val featPolicy = resolvedFeatures.orNull
        val withFeats = if (featPolicy != null && featPolicy.hasRestrictions) {
            withCaps.withNarrowedFeatures(
                explicitAllowed = featPolicy.explicitAllowed,
                denied = featPolicy.denied,
            )
        } else {
            withCaps
        }
        val limPolicy = resolvedLimits.orNull
        val withLimits = if (limPolicy != null && !limPolicy.isEmpty()) {
            withFeats.withSandboxPolicy(limPolicy.applyTo(withFeats.sandboxPolicy))
        } else {
            withFeats
        }
        val xmmPolicy = MemoryExplicitnessPolicy.of(
            requireExplicitReclaim = requireExplicitReclaim.orNull == true,
            requireExplicitBorrow = requireExplicitBorrow.orNull == true,
            requireExplicitSurrender = requireExplicitSurrender.orNull == true,
            applyToDependencies = applyMemoryPolicyToDependencies.orNull == true,
        )
        val profile = if (xmmPolicy.anyRequired || xmmPolicy.applyToDependencies) {
            withLimits.withMemoryExplicitness(xmmPolicy)
        } else {
            withLimits
        }
        val mode = when (verificationMode.get().lowercase()) {
            "full-reference", "full" -> VerificationMode.FULL_REFERENCE
            else -> VerificationMode.SELECTIVE
        }
        val hintPolicy = ManifestHintPolicy(
            verifyHints = verifyManifestHints.get(),
            failOnIntegrityMismatch = failOnManifestIntegrityMismatch.get(),
        )

        val result = cache.verifyConsumptionCached(
            consumerModuleId = localMod.moduleId,
            modules = depModules + localMod,
            profile = profile,
            entryExpression = entryExpression.orNull,
            mode = mode,
            hintPolicy = hintPolicy,
            metrics = metrics,
        )

        val reportNode = YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "profile" to YamlNode.StringValue(profile.id),
                "profileSha256" to YamlNode.StringValue(profile.profileSha256),
                "mode" to YamlNode.StringValue(mode.name.lowercase()),
                "result" to YamlNode.StringValue(if (result.success) "passed" else "failed"),
                "graphSha256" to YamlNode.StringValue(result.graphSha256),
                "includedDeclarationCount" to YamlNode.IntValue(result.includedDeclarationIds.size.toLong()),
                "excludedDeclarationCount" to YamlNode.IntValue(result.excludedDeclarationIds.size.toLong()),
                "fullBodiesAnalyzed" to YamlNode.IntValue(result.fullBodiesAnalyzed.toLong()),
                "diagnostics" to YamlNode.Sequence(result.diagnostics.map { d ->
                    YamlNode.Mapping(
                        linkedMapOf(
                            "code" to YamlNode.StringValue(d.code),
                            "severity" to YamlNode.StringValue(d.severity.name),
                            "moduleId" to YamlNode.StringValue(d.moduleId),
                            "message" to YamlNode.StringValue(d.format()),
                        )
                    )
                }),
            )
        )
        LocalIndexCache.writeBytesAtomically(reportFile.get().asFile, StrictYaml12.emitBytes(reportNode))
        LocalIndexCache.writeBytesAtomically(metricsFile.get().asFile, metrics.snapshot().toYaml().toByteArray(Charsets.UTF_8))

        if (!result.success) {
            val details = result.diagnostics.joinToString("\n  - ") { it.format() }
            throw GradleException(
                "Kotl compatibility check failed for profile '${profile.id}':\n  - $details"
            )
        }

        val bundle = result.approvedBundle
            ?: throw GradleException("Internal error: verification succeeded without ApprovedModuleBundle")
        LocalIndexCache.writeBytesAtomically(bundleFile.get().asFile, bundle.serializeBytes())

        val provNode = YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "profile" to YamlNode.StringValue(profile.id),
                "profileSha256" to YamlNode.StringValue(profile.profileSha256),
                "graphSha256" to YamlNode.StringValue(result.graphSha256),
                "components" to YamlNode.Sequence(
                    provenance
                        .sortedWith(compareBy(ManifestHashes.UNSIGNED_UTF8_COMPARATOR) { it.component.id })
                        .map { p ->
                            val mod = depModules.firstOrNull { it.moduleId == p.component.id }
                            YamlNode.Mapping(
                                linkedMapOf(
                                    "coordinates" to YamlNode.StringValue(p.component.id),
                                    "variant" to YamlNode.StringValue(p.selectedVariant),
                                    "archiveSha256" to YamlNode.StringValue(mod?.archiveSha256.orEmpty()),
                                    "resolutionMethod" to YamlNode.StringValue(p.sourceResolutionMethod),
                                    "selectionReason" to YamlNode.StringValue(mod?.selectionReason.orEmpty()),
                                    "sidecarStatus" to YamlNode.StringValue(p.sidecarStatus),
                                    "sourceSets" to YamlNode.Sequence((mod?.sourceSets.orEmpty()).map { YamlNode.StringValue(it) }),
                                    "licenses" to YamlNode.Sequence((mod?.licenses.orEmpty()).map { YamlNode.StringValue(it.path) }),
                                )
                            )
                        }
                ),
            )
        )
        LocalIndexCache.writeBytesAtomically(provenanceFile.get().asFile, StrictYaml12.emitBytes(provNode))
    }
}

/**
 * `verifyKotlCompatibility`: runs publication verification for every declared promise in
 * `kotl.compatibility` directly against the packaged sources archive so publication fails
 * BEFORE uploading any artifact on a broken promise.
 */
@org.gradle.api.tasks.CacheableTask
abstract class VerifyKotlCompatibilityTask : DefaultTask() {
    @get:Input
    abstract val moduleCoordinates: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:Input
    abstract val promises: ListProperty<CompatibilityPromiseSpec>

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

    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val gradleLockfile: RegularFileProperty

    @get:Input
    abstract val verifyManifestHints: Property<Boolean>

    @get:Input
    abstract val failOnManifestIntegrityMismatch: Property<Boolean>

    @get:Input
    abstract val maxCompressedBytes: Property<Long>

    @get:Input
    abstract val maxExpandedBytes: Property<Long>

    @get:Input
    abstract val maxExpansionRatio: Property<Double>

    @get:Input
    abstract val maxEntryCount: Property<Int>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourcesArchiveFile: RegularFileProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val resolvedSourceFiles: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val fallbackMavenFiles: ConfigurableFileCollection

    @get:LocalState
    abstract val cacheDir: DirectoryProperty

    @get:OutputFile
    abstract val verifiedManifestFile: RegularFileProperty

    @get:OutputFile
    abstract val verificationReportFile: RegularFileProperty

    @TaskAction
    fun verifyPromises() {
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

        val coords = moduleCoordinates.get()
        val variant = variantName.get()
        val archive = sourcesArchiveFile.get().asFile
        if (!archive.isFile) {
            throw GradleException("Sources archive '${archive.name}' does not exist; cannot verify Kotl publication compatibility")
        }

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
        val readLib = BoundedZipReader.readZipFile(archive, limits)
        val scannedLib = readLib.kotlinFiles.map { entry ->
            TolerantKotlinScanner.scan(coords, entry.path, entry.text, entry.sha256)
        }
        val libMod = IndexedModuleInput(
            moduleId = coords,
            variant = variant,
            archiveSha256 = readLib.archiveSha256,
            sourceSets = readLib.sourceSets,
            selectionReason = readLib.selectionReason,
            dependencies = rootDeps,
            files = readLib.kotlinFiles,
            scannedFiles = scannedLib,
            licenses = readLib.licenseFiles,
            hasClassFilesOnly = readLib.hasClassFiles && readLib.kotlinFiles.isEmpty(),
        )

        val hintPolicy = ManifestHintPolicy(
            verifyHints = verifyManifestHints.get(),
            failOnIntegrityMismatch = failOnManifestIntegrityMismatch.get(),
        )

        val declaredPromises = promises.get()
        if (declaredPromises.isEmpty()) {
            val discovery = ReachabilityVerifier.buildDiscoveryManifest(libMod)
            LocalIndexCache.writeBytesAtomically(verifiedManifestFile.get().asFile, ManifestEmitter.emitBytes(discovery))
            val reportNode = YamlNode.Mapping(
                linkedMapOf(
                    "format" to YamlNode.IntValue(1),
                    "coordinates" to YamlNode.StringValue(coords),
                    "mode" to YamlNode.StringValue("discovery-only"),
                    "checks" to YamlNode.Sequence(emptyList()),
                )
            )
            LocalIndexCache.writeBytesAtomically(verificationReportFile.get().asFile, StrictYaml12.emitBytes(reportNode))
            return
        }

        val allChecks = ArrayList<ManifestCheck>()
        val passingManifests = ArrayList<KotlManifest>()
        val failureMessages = ArrayList<String>()
        val reportEntries = ArrayList<YamlNode>()

        val rootFeatPolicy = resolvedFeatures.orNull
        val rootXmmPolicy = MemoryExplicitnessPolicy.of(
            requireExplicitReclaim = requireExplicitReclaim.orNull == true,
            requireExplicitBorrow = requireExplicitBorrow.orNull == true,
            requireExplicitSurrender = requireExplicitSurrender.orNull == true,
            applyToDependencies = applyMemoryPolicyToDependencies.orNull == true,
        )

        for (promise in declaredPromises) {
            val baseProfile = CompatibilityProfiles.resolve(promise.profileId)
            val withCaps = if (promise.grantedCapabilities.isEmpty()) {
                baseProfile
            } else {
                baseProfile.withGrantedCapabilities(baseProfile.allowedCapabilities + promise.grantedCapabilities)
            }
            val withFeats = if (rootFeatPolicy != null && rootFeatPolicy.hasRestrictions) {
                withCaps.withNarrowedFeatures(
                    explicitAllowed = rootFeatPolicy.explicitAllowed,
                    denied = rootFeatPolicy.denied,
                )
            } else {
                withCaps
            }
            val profile = if (rootXmmPolicy.anyRequired || rootXmmPolicy.applyToDependencies) {
                withFeats.withMemoryExplicitness(rootXmmPolicy)
            } else {
                withFeats
            }
            val scope = CheckScope.fromWire(promise.scope)
            val cleanAssumptions = promise.conditionalAssumptions.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val pubResult = ReachabilityVerifier.verifyPublication(
                libraryModuleId = coords,
                modules = depModules + libMod,
                profile = profile,
                scope = scope,
                selectedRootIds = promise.selectedRootIds,
                testSnippets = promise.testSnippets,
                hintPolicy = hintPolicy,
                conditionalAssumptions = cleanAssumptions,
                resultStatus = if (cleanAssumptions.isNotEmpty()) {
                    CheckResultStatus.CONDITIONAL
                } else {
                    CheckResultStatus.PASSED
                },
            )

            reportEntries += YamlNode.Mapping(
                linkedMapOf(
                    "profile" to YamlNode.StringValue(profile.id),
                    "scope" to YamlNode.StringValue(scope.wireValue),
                    "promiseKind" to YamlNode.StringValue(promise.promiseKind),
                    "method" to YamlNode.StringValue(pubResult.method.wireValue),
                    "result" to YamlNode.StringValue(
                        when {
                            !pubResult.success -> "failed"
                            pubResult.checkRecord?.result == CheckResultStatus.CONDITIONAL -> "conditional"
                            else -> "passed"
                        }
                    ),
                    "fullBodiesAnalyzed" to YamlNode.IntValue(pubResult.fullBodiesAnalyzed.toLong()),
                )
            )

            if (!pubResult.success) {
                val diagStr = pubResult.diagnostics.joinToString("\n  - ") { it.format() }
                failureMessages += "Profile '${profile.id}' (${scope.wireValue}) failed:\n  - $diagStr"
            } else {
                pubResult.checkRecord?.let { allChecks += it }
                pubResult.manifest?.let { passingManifests += it }
            }
        }

        val reportNode = YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "coordinates" to YamlNode.StringValue(coords),
                "mode" to YamlNode.StringValue("promised"),
                "checks" to YamlNode.Sequence(reportEntries),
            )
        )
        LocalIndexCache.writeBytesAtomically(verificationReportFile.get().asFile, StrictYaml12.emitBytes(reportNode))

        if (failureMessages.isNotEmpty()) {
            throw GradleException(
                "Kotl publication compatibility verification failed for '$coords':\n" +
                    failureMessages.joinToString("\n")
            )
        }

        val mergedManifest = mergePassingManifests(passingManifests, allChecks)
        val finalized = ManifestEmitter.canonicalize(mergedManifest)
        ManifestValidator.validateInvariants(
            manifest = finalized,
            expectedBinding = ExpectedComponentBinding(
                coordinates = coords,
                variant = variant,
                archiveSha256 = readLib.archiveSha256,
                fileBytesByPath = readLib.kotlinFiles.associate { it.path to it.bytes },
            ),
        )
        LocalIndexCache.writeBytesAtomically(verifiedManifestFile.get().asFile, ManifestEmitter.emitBytes(finalized))
    }

    private fun mergePassingManifests(
        manifests: List<KotlManifest>,
        checks: List<ManifestCheck>,
    ): KotlManifest {
        val base = manifests.first()
        if (manifests.size == 1) return base.copy(checks = checks)
        val checkedDeclsById = LinkedHashMap<String, ManifestDeclaration>()
        val mergedMemoryFns = LinkedHashMap<String, ManifestFunctionMemoryEffect>()
        var hasAnyMemory = false
        for (m in manifests) {
            for (f in m.files) {
                for (d in f.declarations) {
                    if (d.status == ManifestStatus.CHECKED) {
                        checkedDeclsById[d.id] = d
                    }
                }
            }
            m.memory?.let { mem ->
                hasAnyMemory = true
                for ((fnId, eff) in mem.functions) {
                    val existing = mergedMemoryFns[fnId]
                    mergedMemoryFns[fnId] = if (existing == null) eff else mergeFunctionMemoryEffect(existing, eff)
                }
            }
        }
        val mergedFiles = base.files.map { f ->
            val decls = f.declarations.map { d -> checkedDeclsById[d.id] ?: d }
            val allChecked = decls.all { it.status == ManifestStatus.CHECKED }
            f.copy(
                status = if (allChecked) ManifestStatus.CHECKED else ManifestStatus.INDEXED,
                declarations = decls,
            )
        }
        val allFilesChecked = mergedFiles.all { it.status == ManifestStatus.CHECKED }
        val mergedMemory = if (hasAnyMemory) ManifestMemoryMetadata(mergedMemoryFns).canonicalized() else null
        val effectiveFormat = if (mergedMemory != null) MANIFEST_FORMAT_VERSION_V2 else base.format
        return base.copy(
            format = effectiveFormat,
            status = if (allFilesChecked) ManifestStatus.CHECKED else ManifestStatus.INDEXED,
            files = mergedFiles,
            checks = checks,
            memory = mergedMemory,
        )
    }

    private fun mergeFunctionMemoryEffect(
        a: ManifestFunctionMemoryEffect,
        b: ManifestFunctionMemoryEffect,
    ): ManifestFunctionMemoryEffect {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val allParams = (a.parameters.keys + b.parameters.keys).sortedWith(cmp)
        val mergedParams = LinkedHashMap<String, ManifestParameterMemoryEffect>(allParams.size)
        for (p in allParams) {
            val pa = a.parameters[p]
            val pb = b.parameters[p]
            mergedParams[p] = when {
                pa == null -> pb!!
                pb == null -> pa
                else -> ManifestParameterMemoryEffect(
                    access = if (accessRank(pb.access) > accessRank(pa.access)) pb.access else pa.access,
                    retained = pa.retained || pb.retained,
                    consumed = pa.consumed || pb.consumed,
                )
            }
        }
        return ManifestFunctionMemoryEffect(
            parameters = mergedParams,
            returnAliases = (a.returnAliases + b.returnAliases).distinct().sortedWith(cmp),
        )
    }

    private fun accessRank(access: String): Int = when (access) {
        "none" -> 0
        "read" -> 1
        "write" -> 2
        else -> -1
    }
}

/**
 * `generateKotlMetadata`: emits the finalized, schema-validated, deterministic `<artifact>-<version>-kotl.yaml`
 * sidecar strictly AFTER source archiving and publication verification (cycle-free, no self-referential digest).
 */
@org.gradle.api.tasks.CacheableTask
abstract class GenerateKotlMetadataTask : DefaultTask() {
    @get:Input
    abstract val moduleCoordinates: Property<String>

    @get:Input
    @get:Optional
    abstract val publicationCoordinates: Property<String>

    @get:Input
    abstract val variantName: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourcesArchiveFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val verifiedManifestFile: RegularFileProperty

    @get:OutputFile
    abstract val metadataFile: RegularFileProperty

    @TaskAction
    fun emitMetadata() {
        val archiveFile = sourcesArchiveFile.get().asFile
        val archiveBytes = KotlSourceResolver.readFileBounded(archiveFile, 64L * 1024L * 1024L, archiveFile.name)
        val archiveSha = ManifestHashes.sha256Hex(archiveBytes)
        val manifestFile = verifiedManifestFile.get().asFile
        val rawManifestBytes = KotlSourceResolver.readFileBounded(manifestFile, 8L * 1024L * 1024L, manifestFile.name)

        val validated = ManifestValidator.parseAndValidate(
            bytes = rawManifestBytes,
            expectedBinding = ExpectedComponentBinding(
                coordinates = moduleCoordinates.get(),
                variant = variantName.get(),
                archiveSha256 = archiveSha,
            ),
        )
        val targetCoords = publicationCoordinates.orNull?.takeIf { it.isNotBlank() } ?: moduleCoordinates.get()
        val oldCoords = validated.component.coordinates
        val rebound = if (targetCoords != oldCoords) {
            val oldPrefix = "$oldCoords#"
            val newPrefix = "$targetCoords#"
            fun rewriteCoordId(id: String): String =
                if (id.startsWith(oldPrefix)) newPrefix + id.removePrefix(oldPrefix) else id

            val rewrittenFiles = validated.files.map { f ->
                f.copy(
                    declarations = f.declarations.map { d ->
                        d.copy(
                            id = rewriteCoordId(d.id),
                            references = d.references.map(::rewriteCoordId),
                        )
                    },
                )
            }
            val rewrittenChecks = validated.checks.map { c ->
                val newRoots = c.rootIds.map(::rewriteCoordId)
                c.copy(
                    rootIds = newRoots,
                    scopeSha256 = ManifestHashes.computeScopeSha256(c.scope.wireValue, newRoots),
                )
            }
            val rewrittenMemory = validated.memory?.let { mem ->
                val newFns = LinkedHashMap<String, ManifestFunctionMemoryEffect>(mem.functions.size)
                for ((fnId, eff) in mem.functions) {
                    newFns[rewriteCoordId(fnId)] = eff
                }
                ManifestMemoryMetadata(newFns)
            }
            validated.copy(
                component = validated.component.copy(coordinates = targetCoords),
                files = rewrittenFiles,
                checks = rewrittenChecks,
                memory = rewrittenMemory,
            )
        } else {
            validated
        }
        val canonicalized = ManifestEmitter.canonicalize(rebound)
        ManifestValidator.validateInvariants(
            manifest = canonicalized,
            expectedBinding = ExpectedComponentBinding(
                coordinates = targetCoords,
                variant = variantName.get(),
                archiveSha256 = archiveSha,
            ),
        )
        val canonicalBytes = ManifestEmitter.emitBytes(canonicalized)
        LocalIndexCache.writeBytesAtomically(metadataFile.get().asFile, canonicalBytes)
    }
}

/**
 * `printKotlPolicy`: diagnostic task printing the resolved immutable versioned Kotl policy,
 * XMM explicitness configuration, embedded target limits, and field origins in strict YAML 1.2.
 */
@DisableCachingByDefault(because = "Diagnostic task that prints the resolved Kotl policy to the build log")
abstract class PrintKotlPolicyTask : DefaultTask() {
    @get:Input
    abstract val policyYaml: Property<String>

    @get:OutputFile
    @get:Optional
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun printPolicy() {
        val text = policyYaml.get()
        logger.lifecycle(text)
        outputFile.orNull?.asFile?.let { f ->
            LocalIndexCache.writeBytesAtomically(f, text.toByteArray(Charsets.UTF_8))
        }
    }
}
