package com.isycat.kotl.gradle

import com.isycat.kotl.board.esp32.Esp32C3BoardProfile
import com.isycat.kotl.board.esp32.Esp32C6BoardProfile
import com.isycat.kotl.board.esp32.EspIdfTaskStackBudget
import com.isycat.kotl.board.mcus.KeyboardMcuProfiles
import com.isycat.kotl.board.pico.Rp2040BoardProfile
import com.isycat.kotl.board.pico.Rp2350ArmBoardProfile
import com.isycat.kotl.board.pico.Rp2350RiscvBoardProfile
import com.isycat.kotl.compiler.embedded.ToolchainDiscovery
import com.isycat.kotl.compiler.embedded.Yaml12Writer
import com.isycat.kotl.compiler.embedded.YamlVal
import com.isycat.kotl.model.MemoryExplicitnessPolicy
import com.isycat.kotl.sourceindex.CompatibilityProfiles
import org.gradle.api.GradleException
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.attributes.AttributeCompatibilityRule
import org.gradle.api.attributes.AttributeDisambiguationRule
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.CompatibilityCheckDetails
import org.gradle.api.attributes.DocsType
import org.gradle.api.attributes.MultipleCandidatesDetails
import org.gradle.api.attributes.Usage
import org.gradle.api.component.AdhocComponentWithVariants
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.api.publish.maven.tasks.PublishToMavenLocal
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.bundling.AbstractArchiveTask
import org.gradle.api.tasks.bundling.Zip
import org.gradle.language.base.plugins.LifecycleBasePlugin
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Attribute compatibility rule scoped strictly to Kotl's private [KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE]
 * consumer attribute so Kotl can resolve explicit `kotl-sources`, pure KMP `kotlin-metadata`,
 * `kotlin-api`, and ordinary JVM `java-runtime`/`java-api` libraries without touching unrelated
 * Java or Kotlin compilations.
 */
open class KotlUsageCompatibilityRule @Inject constructor() : AttributeCompatibilityRule<Usage> {
    override fun execute(details: CompatibilityCheckDetails<Usage>) {
        if (details.consumerValue?.name != KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE) return
        val producer = details.producerValue?.name ?: return
        if (producer in COMPATIBLE_PRODUCER_USAGES) {
            details.compatible()
        }
    }

    companion object {
        private val COMPATIBLE_PRODUCER_USAGES: Set<String> = setOf(
            KotlSourceResolver.KOTL_SOURCES_DOCS_TYPE,
            KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE,
            "kotlin-metadata",
            Usage.JAVA_RUNTIME,
            "kotlin-api",
            Usage.JAVA_API,
        )
    }
}

/**
 * Attribute disambiguation rule scoped strictly to [KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE],
 * preferring explicit Kotl sources -> Kotl project library -> KMP metadata (`commonMain`) -> JVM runtime.
 */
open class KotlUsageDisambiguationRule @Inject constructor() : AttributeDisambiguationRule<Usage> {
    override fun execute(details: MultipleCandidatesDetails<Usage>) {
        if (details.consumerValue?.name != KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE) return
        val best = details.candidateValues
            .minByOrNull { rank(it.name) }
            ?: return
        if (rank(best.name) < Int.MAX_VALUE) {
            details.closestMatch(best)
        }
    }

    private fun rank(name: String): Int = when (name) {
        KotlSourceResolver.KOTL_SOURCES_DOCS_TYPE -> 0
        KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE -> 1
        "kotlin-metadata" -> 2
        Usage.JAVA_RUNTIME -> 3
        "kotlin-api" -> 4
        Usage.JAVA_API -> 5
        else -> Int.MAX_VALUE
    }
}

/**
 * Dedicated Kotl-only application plugin (`com.isycat.kotl.application`) matching Design §6:
 * applies [KotlGradlePlugin] and exposes standard `api` and `implementation` declarable buckets
 * directly connected to Kotl's dependency graphs.
 */
class KotlApplicationGradlePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.apply(KotlGradlePlugin::class.java)
        val kotlApi = project.configurations.getByName("kotlApi")
        val kotlImplementation = project.configurations.getByName("kotlImplementation")

        val apiCfg = project.configurations.findByName("api") ?: project.configurations.create("api") { cfg ->
            cfg.description = "Transitive Kotl application API source dependencies."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = false
        }
        val implCfg = project.configurations.findByName("implementation") ?: project.configurations.create("implementation") { cfg ->
            cfg.description = "Kotl application source dependencies."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = false
            cfg.extendsFrom(apiCfg)
        }
        kotlApi.extendsFrom(apiCfg)
        kotlImplementation.extendsFrom(implCfg)
    }
}

/**
 * Gradle plugin (`com.isycat.kotl`) providing automatic Kotlin source dependency indexing,
 * per-target resolvable dependency graphs (common / interpreted / embedded / per-board),
 * full `core-1` language feature & limit policy narrowing, build-time zero-YAML Kotlin bundle
 * codegen, pre-publication promise verification, reproducible Kotl YAML manifest publication,
 * and verified embedded firmware builds across all 10 board targets (RP2040, RP2350, ESP32-C3,
 * ESP32-C6, and all 6 Drop CTRL / dittoKEYS `:board-mcus` targets).
 */
class KotlGradlePlugin : Plugin<Project> {

    override fun apply(project: Project) {
        project.pluginManager.apply(LifecycleBasePlugin::class.java)

        val objects = project.objects
        val extension = project.extensions.create("kotl", KotlExtension::class.java)

        project.dependencies.attributesSchema.attribute(Usage.USAGE_ATTRIBUTE) { strategy ->
            strategy.compatibilityRules.add(KotlUsageCompatibilityRule::class.java)
            strategy.disambiguationRules.add(KotlUsageDisambiguationRule::class.java)
        }

        val defaultSrcDirs = listOf("src/main/kotlin", "src/commonMain/kotlin")
            .map { project.layout.projectDirectory.dir(it).asFile }

        // Declarable dependency buckets for Kotl dependencies (shared / common / interpreted / embedded)
        val kotlCommonApi = createDeclarableConfiguration(
            project,
            "kotlCommonApi",
            "Transitive portable common Kotl API source dependencies.",
        )
        val kotlCommonImplementation = createDeclarableConfiguration(
            project,
            "kotlCommonImplementation",
            "Portable common Kotl source dependencies shared across interpreted and embedded targets.",
            kotlCommonApi,
        )
        val kotlApi = createDeclarableConfiguration(
            project,
            "kotlApi",
            "Transitive Kotl API source dependencies exposed to downstream consumers.",
            kotlCommonApi,
        )
        val kotlImplementation = createDeclarableConfiguration(
            project,
            "kotlImplementation",
            "Kotl source dependencies verified against Kotl compatibility profiles and embedded targets.",
            kotlApi,
            kotlCommonImplementation,
        )
        val kotlInterpretedImplementation = createDeclarableConfiguration(
            project,
            "kotlInterpretedImplementation",
            "Kotl source dependencies scoped to interpreted profiles (JVM/Wasm/Native).",
            kotlImplementation,
        )
        val kotlEmbeddedImplementation = createDeclarableConfiguration(
            project,
            "kotlEmbeddedImplementation",
            "Kotl source dependencies scoped to embedded firmware targets.",
            kotlImplementation,
        )

        fun registerBoardViews(boardCamel: String, description: String): ArtifactViewsBundle {
            val decl = createDeclarableConfiguration(
                project,
                "kotl${boardCamel}Implementation",
                "Kotl source dependencies scoped to $description.",
                kotlEmbeddedImplementation,
            )
            val resolvable = createResolvableConfiguration(project, "kotl${boardCamel}Resolvable", decl)
            return createArtifactViews(project, resolvable)
        }

        val rp2040Views = registerBoardViews("Rp2040", "RP2040 (Raspberry Pi Pico)")
        val rp2350Views = registerBoardViews("Rp2350", "RP2350 (Raspberry Pi Pico 2)")
        val esp32c3Views = registerBoardViews("Esp32c3", "ESP32-C3 (ESP-IDF)")
        val esp32c6Views = registerBoardViews("Esp32c6", "ESP32-C6 (ESP-IDF)")
        val dropCtrlV1Views = registerBoardViews("DropCtrlV1", "Drop CTRL v1 (ATSAMD51J18A)")
        val dropCtrlV2Views = registerBoardViews("DropCtrlV2", "Drop CTRL v2 (STM32F303)")
        val gmmkProRev1Views = registerBoardViews("GmmkProRev1", "GMMK Pro Rev1 (STM32F303xC)")
        val gmmkProRev2Views = registerBoardViews("GmmkProRev2", "GMMK Pro Rev2 (WB32F3G71)")
        val ak820ProViews = registerBoardViews("Ak820Pro", "AK820 Pro main (SN32F290)")
        val ak820ProRadioViews = registerBoardViews("Ak820ProRadio", "AK820 Pro radio (CH582F)")

        // Base resolvable Kotl dependency graph (used by indexKotlSources & verifyKotlCompatibility)
        val kotlResolvable = createResolvableConfiguration(project, "kotlResolvable", kotlImplementation)

        // Consumable-only library variant so pure Kotl sibling projects (`project(":lib")`) resolve cleanly.
        // H2: Disabled in afterEvaluate when a mixed JVM/KMP sibling already exposes runtimeElements and has no kotl deps.
        val kotlSourceLibraryElements = project.configurations.create("kotlSourceLibraryElements") { cfg ->
            cfg.description = "Consumable-only Kotl source library dependency graph for sibling projects."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = true
            cfg.extendsFrom(kotlImplementation)
            cfg.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
                attrs.attribute(
                    Usage.USAGE_ATTRIBUTE,
                    objects.named(Usage::class.java, KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE),
                )
            }
        }

        // Consumable-only local project sources variant so project(":lib") resolves without JAR execution
        val kotlProjectSourcesElements = project.configurations.create("kotlProjectSourcesElements") { cfg ->
            cfg.description = "Consumable-only local Kotlin source directories for sibling Kotl projects."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = true
            cfg.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(
                    DocsType.DOCS_TYPE_ATTRIBUTE,
                    objects.named(DocsType::class.java, KotlSourceResolver.KOTL_PROJECT_SOURCES_DOCS_TYPE),
                )
            }
        }

        // Reproducible Kotl sources archive task (used if the project has no existing sourcesJar task)
        val kotlSourcesJar = project.tasks.register("kotlSourcesJar", Zip::class.java) { zip ->
            zip.group = KOTL_TASK_GROUP
            zip.description = "Packages deterministic Kotlin source files for Kotl verification and metadata."
            zip.isPreserveFileTimestamps = false
            zip.isReproducibleFileOrder = true
            zip.archiveBaseName.set(project.name)
            zip.archiveClassifier.set("sources")
            zip.archiveExtension.set("jar")
            zip.destinationDirectory.set(project.layout.buildDirectory.dir("kotl/sources"))
        }

        // Explicit consumable-only Kotl sources variant (DocsType = kotl-sources); artifact wired in afterEvaluate (M4)
        val kotlSourcesElements = project.configurations.create("kotlSourcesElements") { cfg ->
            cfg.description = "Consumable-only explicit Kotl source archive variant (kotl-sources)."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = true
            cfg.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(
                    DocsType.DOCS_TYPE_ATTRIBUTE,
                    objects.named(DocsType::class.java, KotlSourceResolver.KOTL_SOURCES_DOCS_TYPE),
                )
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
        }

        // Ensure standard sources archive tasks (if present) are also deterministic/reproducible
        val standardSourceArchiveNames = setOf("jvmSourcesJar", "kotlinSourcesJar", "sourcesJar")
        project.tasks.withType(AbstractArchiveTask::class.java)
            .matching { it.name in standardSourceArchiveNames }
            .configureEach {
                it.isPreserveFileTimestamps = false
                it.isReproducibleFileOrder = true
            }

        val cacheDirProvider = project.layout.buildDirectory.dir("kotl/cache")
        val baseViews = createArtifactViews(project, kotlResolvable)
        val substitutedCoordKeysProvider = extension.substitutions.localDirectories.map { it.keys }

        val indexKotlSources = project.tasks.register("indexKotlSources", IndexKotlSourcesTask::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Indexes local and resolved Kotlin source dependencies into the content-addressed local cache."
            task.variantName.set(extension.variantName)
            task.graphSnapshot.set(baseViews.graphProvider)
            task.kotlSourcesMap.set(baseViews.kotlSourcesMapProvider)
            task.kmpCommonSourcesMap.set(baseViews.kmpCommonSourcesMapProvider)
            task.jvmSourcesMap.set(baseViews.jvmSourcesMapProvider)
            task.genericSourcesMap.set(baseViews.genericSourcesMapProvider)
            task.projectSourcesMap.set(baseViews.projectSourcesMapProvider)
            task.sidecarViewMap.set(baseViews.sidecarMapProvider)
            task.localSubstitutions.set(extension.substitutions.localDirectories)
            task.substitutedCoordinates.set(substitutedCoordKeysProvider)
            task.resolvableConfigurationName.set(baseViews.configurationName)
            task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
            task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
            task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
            task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
            task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
            task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
            task.resolvedSourceFiles.from(baseViews.allArtifactFiles)
            task.cacheDir.set(cacheDirProvider)
            task.summaryFile.set(project.layout.buildDirectory.file("kotl/index/index-summary.yaml"))
            task.metricsFile.set(project.layout.buildDirectory.file("kotl/index/metrics.yaml"))
        }

        val verifyKotlCompatibility = project.tasks.register("verifyKotlCompatibility", VerifyKotlCompatibilityTask::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Verifies all declared Kotl publication compatibility promises before publishing."
            task.dependsOn(indexKotlSources)
            task.variantName.set(extension.variantName)
            task.promises.set(extension.compatibility.promises)
            task.graphSnapshot.set(baseViews.graphProvider)
            task.kotlSourcesMap.set(baseViews.kotlSourcesMapProvider)
            task.kmpCommonSourcesMap.set(baseViews.kmpCommonSourcesMapProvider)
            task.jvmSourcesMap.set(baseViews.jvmSourcesMapProvider)
            task.genericSourcesMap.set(baseViews.genericSourcesMapProvider)
            task.projectSourcesMap.set(baseViews.projectSourcesMapProvider)
            task.sidecarViewMap.set(baseViews.sidecarMapProvider)
            task.localSubstitutions.set(extension.substitutions.localDirectories)
            task.substitutedCoordinates.set(substitutedCoordKeysProvider)
            task.resolvableConfigurationName.set(baseViews.configurationName)
            task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
            task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
            task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
            task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
            task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
            task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
            task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
            task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
            task.resolvedSourceFiles.from(baseViews.allArtifactFiles)
            task.cacheDir.set(cacheDirProvider)
            task.verifiedManifestFile.set(
                project.layout.buildDirectory.file("kotl/publication-verification/verified-manifest.yaml")
            )
            task.verificationReportFile.set(
                project.layout.buildDirectory.file("kotl/publication-verification/verification-report.yaml")
            )
        }

        val generateKotlMetadata = project.tasks.register("generateKotlMetadata", GenerateKotlMetadataTask::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Emits the finalized, validated Kotl YAML compatibility manifest sidecar."
            task.variantName.set(extension.variantName)
            task.verifiedManifestFile.set(verifyKotlCompatibility.flatMap { it.verifiedManifestFile })
        }

        val toolchainFingerprintProvider = project.providers.of(KotlToolchainFingerprintValueSource::class.java) {}

        val buildKotlRp2040 = project.tasks.register("buildKotlRp2040", BuildKotlRp2040Task::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Builds and verifies RP2040 (Raspberry Pi Pico) firmware, storage plan, and Tier 1 post-link evidence."
            task.targetProfileKind.set("rp2040")
            task.toolchainFingerprint.set(toolchainFingerprintProvider)
            task.variantName.set(extension.variantName)
            task.graphSnapshot.set(rp2040Views.graphProvider)
            task.kotlSourcesMap.set(rp2040Views.kotlSourcesMapProvider)
            task.kmpCommonSourcesMap.set(rp2040Views.kmpCommonSourcesMapProvider)
            task.jvmSourcesMap.set(rp2040Views.jvmSourcesMapProvider)
            task.genericSourcesMap.set(rp2040Views.genericSourcesMapProvider)
            task.projectSourcesMap.set(rp2040Views.projectSourcesMapProvider)
            task.sidecarViewMap.set(rp2040Views.sidecarMapProvider)
            task.localSubstitutions.set(extension.substitutions.localDirectories)
            task.substitutedCoordinates.set(substitutedCoordKeysProvider)
            task.resolvableConfigurationName.set(rp2040Views.configurationName)
            task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
            task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
            task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
            task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
            task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
            task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
            task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
            task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
            task.resolvedSourceFiles.from(rp2040Views.allArtifactFiles)
            task.cacheDir.set(cacheDirProvider)
            task.entryFunction.set(extension.embedded.rp2040.entryFunction)
            task.evidenceScope.set(extension.embedded.rp2040.evidenceScope)
            task.excludedExternalComponents.set(extension.embedded.rp2040.excludedExternalComponents)
            task.excludedExternalSymbolPrefixes.set(extension.embedded.rp2040.excludedExternalSymbolPrefixes)
            task.requireTier1PostLink.set(extension.embedded.rp2040.requireTier1PostLink)
            task.outputDir.set(project.layout.buildDirectory.dir("kotl/rp2040"))
        }

        val buildKotlRp2350 = project.tasks.register("buildKotlRp2350", BuildKotlRp2040Task::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Builds and verifies RP2350 (Pico 2 Arm Cortex-M33 or RISC-V Hazard3) firmware and post-link evidence."
            task.targetProfileKind.set(
                extension.embedded.rp2350.core.map { core ->
                    when (core.lowercase(Locale.ROOT)) {
                        "riscv", "hazard3", "rp2350-riscv" -> "rp2350-riscv"
                        else -> "rp2350-arm"
                    }
                }
            )
            task.toolchainFingerprint.set(toolchainFingerprintProvider)
            task.variantName.set(extension.variantName)
            task.graphSnapshot.set(rp2350Views.graphProvider)
            task.kotlSourcesMap.set(rp2350Views.kotlSourcesMapProvider)
            task.kmpCommonSourcesMap.set(rp2350Views.kmpCommonSourcesMapProvider)
            task.jvmSourcesMap.set(rp2350Views.jvmSourcesMapProvider)
            task.genericSourcesMap.set(rp2350Views.genericSourcesMapProvider)
            task.projectSourcesMap.set(rp2350Views.projectSourcesMapProvider)
            task.sidecarViewMap.set(rp2350Views.sidecarMapProvider)
            task.localSubstitutions.set(extension.substitutions.localDirectories)
            task.substitutedCoordinates.set(substitutedCoordKeysProvider)
            task.resolvableConfigurationName.set(rp2350Views.configurationName)
            task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
            task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
            task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
            task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
            task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
            task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
            task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
            task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
            task.resolvedSourceFiles.from(rp2350Views.allArtifactFiles)
            task.cacheDir.set(cacheDirProvider)
            task.entryFunction.set(extension.embedded.rp2350.entryFunction)
            task.evidenceScope.set(extension.embedded.rp2350.evidenceScope)
            task.excludedExternalComponents.set(extension.embedded.rp2350.excludedExternalComponents)
            task.excludedExternalSymbolPrefixes.set(extension.embedded.rp2350.excludedExternalSymbolPrefixes)
            task.requireTier1PostLink.set(extension.embedded.rp2350.requireTier1PostLink)
            task.outputDir.set(project.layout.buildDirectory.dir("kotl/rp2350"))
        }

        fun registerEsp32BuildTask(
            taskName: String,
            chipKind: String,
            spec: KotlEsp32Spec,
            views: ArtifactViewsBundle,
        ): TaskProvider<BuildKotlEsp32Task> =
            project.tasks.register(taskName, BuildKotlEsp32Task::class.java) { task ->
                task.group = KOTL_TASK_GROUP
                task.description = "Builds and verifies $chipKind (ESP-IDF v5.3.2) application-only component and RISC-V post-link evidence."
                task.chipKind.set(chipKind)
                task.toolchainFingerprint.set(toolchainFingerprintProvider)
                task.variantName.set(extension.variantName)
                task.graphSnapshot.set(views.graphProvider)
                task.kotlSourcesMap.set(views.kotlSourcesMapProvider)
                task.kmpCommonSourcesMap.set(views.kmpCommonSourcesMapProvider)
                task.jvmSourcesMap.set(views.jvmSourcesMapProvider)
                task.genericSourcesMap.set(views.genericSourcesMapProvider)
                task.projectSourcesMap.set(views.projectSourcesMapProvider)
                task.sidecarViewMap.set(views.sidecarMapProvider)
                task.localSubstitutions.set(extension.substitutions.localDirectories)
                task.substitutedCoordinates.set(substitutedCoordKeysProvider)
                task.resolvableConfigurationName.set(views.configurationName)
                task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
                task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
                task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
                task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
                task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
                task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
                task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
                task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
                task.resolvedSourceFiles.from(views.allArtifactFiles)
                task.cacheDir.set(cacheDirProvider)
                task.entryFunction.set(spec.entryFunction)
                task.boundedQueueCapacity.set(spec.boundedQueueCapacity)
                task.taskPriority.set(spec.taskPriority)
                task.requireTier1PostLink.set(spec.requireTier1PostLink)
                task.emitStandaloneIdfProject.set(spec.emitStandaloneIdfProject)
                task.outputDir.set(project.layout.buildDirectory.dir("kotl/$chipKind"))
            }

        val buildKotlEsp32C3 = registerEsp32BuildTask("buildKotlEsp32C3", "esp32c3", extension.embedded.esp32c3, esp32c3Views)
        val buildKotlEsp32C6 = registerEsp32BuildTask("buildKotlEsp32C6", "esp32c6", extension.embedded.esp32c6, esp32c6Views)

        data class KeyboardMcuRegistration(
            val dslKey: String,
            val taskName: String,
            val outDirName: String,
            val label: String,
            val spec: KotlKeyboardMcuSpec,
            val views: ArtifactViewsBundle,
            val task: TaskProvider<BuildKotlKeyboardMcuTask>,
        )

        fun registerKeyboardMcuTask(
            dslKey: String,
            taskName: String,
            outDirName: String,
            label: String,
            spec: KotlKeyboardMcuSpec,
            views: ArtifactViewsBundle,
        ): KeyboardMcuRegistration {
            val taskProvider = project.tasks.register(taskName, BuildKotlKeyboardMcuTask::class.java) { task ->
                task.group = KOTL_TASK_GROUP
                task.description = "Builds and verifies $label bare-metal firmware, storage plan, post-link evidence, and bootloader image."
                task.targetKey.set(dslKey)
                task.toolchainFingerprint.set(toolchainFingerprintProvider)
                task.variantName.set(extension.variantName)
                task.graphSnapshot.set(views.graphProvider)
                task.kotlSourcesMap.set(views.kotlSourcesMapProvider)
                task.kmpCommonSourcesMap.set(views.kmpCommonSourcesMapProvider)
                task.jvmSourcesMap.set(views.jvmSourcesMapProvider)
                task.genericSourcesMap.set(views.genericSourcesMapProvider)
                task.projectSourcesMap.set(views.projectSourcesMapProvider)
                task.sidecarViewMap.set(views.sidecarMapProvider)
                task.localSubstitutions.set(extension.substitutions.localDirectories)
                task.substitutedCoordinates.set(substitutedCoordKeysProvider)
                task.resolvableConfigurationName.set(views.configurationName)
                task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
                task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
                task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
                task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
                task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
                task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
                task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
                task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
                task.resolvedSourceFiles.from(views.allArtifactFiles)
                task.cacheDir.set(cacheDirProvider)
                task.entryFunction.set(spec.entryFunction)
                task.evidenceScope.set(spec.evidenceScope)
                task.excludedExternalComponents.set(spec.excludedExternalComponents)
                task.excludedExternalSymbolPrefixes.set(spec.excludedExternalSymbolPrefixes)
                task.requireTier1PostLink.set(spec.requireTier1PostLink)
                task.outputDir.set(project.layout.buildDirectory.dir("kotl/$outDirName"))
            }
            return KeyboardMcuRegistration(dslKey, taskName, outDirName, label, spec, views, taskProvider)
        }

        val keyboardMcuRegs = listOf(
            registerKeyboardMcuTask("dropCtrlV1", "buildKotlDropCtrlV1", "drop-ctrl-v1", "Drop CTRL v1 (ATSAMD51J18A)", extension.embedded.dropCtrlV1, dropCtrlV1Views),
            registerKeyboardMcuTask("dropCtrlV2", "buildKotlDropCtrlV2", "drop-ctrl-v2", "Drop CTRL v2 (STM32F303 + TinyUF2)", extension.embedded.dropCtrlV2, dropCtrlV2Views),
            registerKeyboardMcuTask("gmmkProRev1", "buildKotlGmmkProRev1", "gmmk-pro-rev1", "GMMK Pro Rev1 (STM32F303xC)", extension.embedded.gmmkProRev1, gmmkProRev1Views),
            registerKeyboardMcuTask("gmmkProRev2", "buildKotlGmmkProRev2", "gmmk-pro-rev2", "GMMK Pro Rev2 (WB32F3G71)", extension.embedded.gmmkProRev2, gmmkProRev2Views),
            registerKeyboardMcuTask("ak820Pro", "buildKotlAk820Pro", "ak820-pro", "AK820 Pro main (SN32F290)", extension.embedded.ak820Pro, ak820ProViews),
            registerKeyboardMcuTask("ak820ProRadio", "buildKotlAk820ProRadio", "ak820-pro-radio", "AK820 Pro radio (CH582F RV32IMAC)", extension.embedded.ak820ProRadio, ak820ProRadioViews),
        )

        val printKotlPolicy = project.tasks.register("printKotlPolicy", PrintKotlPolicyTask::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Prints the resolved immutable Kotl policy, feature/limit narrowing, XMM settings, origins, and all embedded target budgets."
            task.outputFile.set(project.layout.buildDirectory.file("kotl/resolved-policy.yaml"))
        }

        project.tasks.register("flashKotlPico", FlashKotlPicoTask::class.java) { task ->
            task.group = KOTL_FLASHING_TASK_GROUP
            task.description = "Opt-in standalone task that validates and flashes a built RP2040 UF2 image to an explicit BOOTSEL volume."
            task.uf2FilePath.set(extension.embedded.rp2040.uf2File.map { it.asFile.absolutePath })
            task.mountDirectoryPath.set(extension.embedded.rp2040.mountDirectory.map { it.asFile.absolutePath })
            task.dryRun.set(extension.embedded.rp2040.dryRun)
            task.receiptFile.set(project.layout.buildDirectory.file("kotl/rp2040-flash/flash-receipt.yaml"))
        }

        val kotlMetadataElements = project.configurations.create("kotlMetadataElements") { cfg ->
            cfg.description = "Consumable-only Kotl compatibility manifest sidecar."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = true
            cfg.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(
                    DocsType.DOCS_TYPE_ATTRIBUTE,
                    objects.named(DocsType::class.java, KotlSourceResolver.KOTL_MANIFEST_DOCS_TYPE),
                )
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
            cfg.outgoing.artifact(generateKotlMetadata.flatMap { it.metadataFile }) { art ->
                art.classifier = "kotl"
                art.extension = "yaml"
                art.builtBy(generateKotlMetadata)
            }
        }

        data class ProfileTaskPair(
            val spec: KotlProfileSpec,
            val safeDir: String,
            val pascal: String,
            val views: ArtifactViewsBundle,
            val checkTask: TaskProvider<CheckKotlTask>,
            val bundleTask: TaskProvider<GenerateKotlBundleTask>,
        )

        val profileTasks = LinkedHashMap<String, ProfileTaskPair>()
        val seenProfileSafeDirs = HashSet<String>()
        val seenProfilePascals = HashSet<String>()

        extension.profiles.all { spec ->
            // H4: Reject '.', '..', path separators, and colliding safeDirs / task names immediately!
            KotlPolicyResolver.validateProfileName(spec.name)
            val pascal = toPascalCase(spec.name)
            val safeDir = spec.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            if (!seenProfileSafeDirs.add(safeDir)) {
                throw GradleException("Duplicate Kotl profile output directory '$safeDir' for profile '${spec.name}'")
            }
            if (!seenProfilePascals.add(pascal)) {
                throw GradleException("Colliding Kotl profile task suffix '$pascal' for profile '${spec.name}'")
            }

            val profileDeclName = "kotl${pascal}Implementation"
            val profileDecl = project.configurations.findByName(profileDeclName)
                ?: createDeclarableConfiguration(
                    project,
                    profileDeclName,
                    "Kotl source dependencies scoped to interpreted profile '${spec.name}'.",
                    kotlInterpretedImplementation,
                )
            val profileResolvableName = "kotl${pascal}Resolvable"
            val profileResolvable = project.configurations.findByName(profileResolvableName)
                ?: createResolvableConfiguration(project, profileResolvableName, profileDecl)
            val profileViews = createArtifactViews(project, profileResolvable)

            val checkTask = project.tasks.register("checkKotl$pascal", CheckKotlTask::class.java) { task ->
                task.group = KOTL_TASK_GROUP
                task.description = "Verifies Kotl source compatibility against profile '${spec.name}'."
                task.profileName.set(spec.name)
                task.baseProfileId.set(spec.baseProfile)
                task.grantedCapabilities.set(spec.grantedCapabilities)
                task.verificationMode.set(spec.verificationMode)
                task.entryExpression.set(spec.entryExpression)
                task.variantName.set(extension.variantName)
                task.graphSnapshot.set(profileViews.graphProvider)
                task.kotlSourcesMap.set(profileViews.kotlSourcesMapProvider)
                task.kmpCommonSourcesMap.set(profileViews.kmpCommonSourcesMapProvider)
                task.jvmSourcesMap.set(profileViews.jvmSourcesMapProvider)
                task.genericSourcesMap.set(profileViews.genericSourcesMapProvider)
                task.projectSourcesMap.set(profileViews.projectSourcesMapProvider)
                task.sidecarViewMap.set(profileViews.sidecarMapProvider)
                task.localSubstitutions.set(extension.substitutions.localDirectories)
                task.substitutedCoordinates.set(substitutedCoordKeysProvider)
                task.resolvableConfigurationName.set(profileViews.configurationName)
                task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
                task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
                task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
                task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
                task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
                task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
                task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
                task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
                task.indexSummaryFile.set(indexKotlSources.flatMap { it.summaryFile })
                task.resolvedSourceFiles.from(profileViews.allArtifactFiles)
                task.cacheDir.set(cacheDirProvider)
                task.reportFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/report.yaml"))
                task.bundleFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/approved-bundle.yaml"))
                task.provenanceFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/provenance-lock.yaml"))
                task.metricsFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/metrics.yaml"))
            }

            val bundleTask = project.tasks.register("generateKotlBundle$pascal", GenerateKotlBundleTask::class.java) { task ->
                task.group = KOTL_TASK_GROUP
                task.description = "Generates build-time zero-YAML Kotlin module bundle for profile '${spec.name}'."
                task.bundleFile.set(checkTask.flatMap { it.bundleFile })
                task.generatedPackage.set(spec.generatedPackage)
                task.generatedClassName.set(spec.generatedClassName)
                task.outputDir.set(project.layout.buildDirectory.dir("generated/kotl/bundle/$safeDir"))
            }

            profileTasks[spec.name] = ProfileTaskPair(spec, safeDir, pascal, profileViews, checkTask, bundleTask)
        }

        // Finalize configuration-time values into plain CC-safe task inputs & validate all policies fail-closed!
        project.afterEvaluate {
            val grp = project.group.toString().ifEmpty { "unspecified" }
            val ver = project.version.toString().ifEmpty { "unspecified" }
            val coords = extension.coordinates.orNull?.takeIf { it.isNotBlank() } ?: "$grp:${project.name}:$ver"
            val mavenRepoUrls = project.repositories
                .withType(MavenArtifactRepository::class.java)
                .map { it.url.toString() }
            val isOffline = project.gradle.startParameter.isOffline
            val lockfileRegular = project.layout.projectDirectory.file("gradle.lockfile")
            val lockfilePresent = project.providers.fileContents(lockfileRegular).asBytes.isPresent
            val gradleVerificationRegular = project.rootProject.layout.projectDirectory.file("gradle/verification-metadata.xml")
            val gradleVerificationEnabled = project.providers.fileContents(gradleVerificationRegular).asBytes.isPresent

            val effectiveSources: FileCollection = if (extension.sourceDirectories.from.isNotEmpty()) {
                extension.sourceDirectories
            } else {
                project.files(defaultSrcDirs).filter { it.isDirectory }
            }

            fun fallbackMavenProvider(views: ArtifactViewsBundle): Provider<List<File>> =
                views.graphProvider.map { graph ->
                    KotlSourceResolver.computeFileRepoFallbackInputs(graph, mavenRepoUrls)
                }

            val subDirs: FileCollection = project.files(
                extension.substitutions.localDirectories.map { m -> m.values.map { File(it) } }
            )

            if (extension.includeStandardImplementation.get()) {
                project.configurations.findByName("implementation")?.let { implCfg ->
                    kotlImplementation.extendsFrom(implCfg)
                }
            }

            // H2: In mixed JVM/KMP sibling projects that expose standard runtimeElements/metadataApiElements
            // and declare no Kotl-specific dependencies, disable kotlSourceLibraryElements consumption so
            // consumers don't lose the sibling's standard api/implementation transitive dependencies!
            val hasStandardLibraryVariant = listOf("runtimeElements", "jvmRuntimeElements", "metadataApiElements")
                .any { cfgName -> project.configurations.findByName(cfgName)?.isCanBeConsumed == true }
            if (hasStandardLibraryVariant &&
                kotlImplementation.allDependencies.isEmpty() &&
                !extension.includeStandardImplementation.get()
            ) {
                kotlSourceLibraryElements.isCanBeConsumed = false
            }

            val hadExplicitProfiles = extension.profiles.isNotEmpty()
            if (!hadExplicitProfiles) {
                // C3: Implicit fallback sandbox-v1 profile NEVER auto-wires generated code into Kotlin main/commonMain!
                extension.profiles.create(CompatibilityProfiles.SANDBOX_V1_ID) { fallback ->
                    fallback.generateBundle.convention(false)
                    fallback.autoWireSourceSet.convention(false)
                }
            }

            // Validate top-level policies immediately at configuration time (Design §3)
            val rootFeatures = KotlPolicyResolver.resolveFeatures(listOf("kotl" to extension.features))
            val rootLimits = KotlPolicyResolver.resolveInterpreterLimits(listOf("kotl" to extension.limits))
            val rootMemory = KotlPolicyResolver.resolveMemoryPolicy(listOf("kotl" to extension.memory))

            // M5: Validate compatibility promises at configuration time (unknown profileId, duplicate promises)
            val seenPromises = HashSet<String>()
            for (promise in extension.compatibility.promises.get()) {
                try {
                    CompatibilityProfiles.resolve(promise.profileId)
                } catch (e: IllegalArgumentException) {
                    throw GradleException("Invalid kotl.compatibility promise: ${e.message}", e)
                }
                val dupKey = "${promise.profileId}|${promise.scope}|${promise.selectedRootIds.sorted().joinToString(",")}"
                if (!seenPromises.add(dupKey)) {
                    throw GradleException(
                        "Duplicate kotl.compatibility promise for profile '${promise.profileId}' (scope='${promise.scope}')"
                    )
                }
            }

            kotlSourcesJar.configure { zip ->
                zip.archiveVersion.set(ver)
                zip.from(effectiveSources)
            }

            val existingSourcesTaskName = listOf("jvmSourcesJar", "kotlinSourcesJar", "sourcesJar")
                .firstOrNull { project.tasks.names.contains(it) }
            val sourcesArchiveFileProvider = if (existingSourcesTaskName != null) {
                project.tasks.named(existingSourcesTaskName, AbstractArchiveTask::class.java).flatMap { it.archiveFile }
            } else {
                kotlSourcesJar.flatMap { it.archiveFile }
            }

            // M4: Bind kotlSourcesElements to the exact same sources archive hashed by verifyKotlCompatibility / generateKotlMetadata!
            kotlSourcesElements.outgoing.artifact(sourcesArchiveFileProvider) { art ->
                art.classifier = "sources"
                art.extension = "jar"
            }

            val baseFallback = fallbackMavenProvider(baseViews)
            indexKotlSources.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                task.fallbackMavenFiles.from(baseFallback)
                task.substitutionDirectories.from(subDirs)
                task.projectSourceDirectories.from(effectiveSources)
            }

            verifyKotlCompatibility.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                task.fallbackMavenFiles.from(baseFallback)
                task.substitutionDirectories.from(subDirs)
                task.sourcesArchiveFile.set(sourcesArchiveFileProvider)
                // H6a: Forward root feature & XMM memory policies to publication verification!
                task.resolvedFeatures.set(rootFeatures)
                task.requireExplicitReclaim.set(rootMemory.requireExplicitReclaim)
                task.requireExplicitBorrow.set(rootMemory.requireExplicitBorrow)
                task.requireExplicitSurrender.set(rootMemory.requireExplicitSurrender)
                task.applyMemoryPolicyToDependencies.set(rootMemory.applyToDependencies)
            }

            generateKotlMetadata.configure { task ->
                task.moduleCoordinates.set(coords)
                task.sourcesArchiveFile.set(sourcesArchiveFileProvider)
                task.metadataFile.set(project.layout.buildDirectory.file("kotl/metadata/${project.name}-$ver-kotl.yaml"))
            }

            // Resolve and validate ALL 10 embedded targets at configuration time (H7b/c)!
            val rp2040Limits = KotlPolicyResolver.resolveEmbeddedLimits(
                listOf("kotl.embedded" to extension.embedded.limits, "kotl.embedded.rp2040" to extension.embedded.rp2040.limits)
            )
            val rp2040Feats = KotlPolicyResolver.resolveFeatures(
                listOf("kotl" to extension.features, "kotl.embedded" to extension.embedded.features, "kotl.embedded.rp2040" to extension.embedded.rp2040.features)
            )
            val rp2040Mem = KotlPolicyResolver.resolveMemoryPolicy(
                listOf("kotl" to extension.memory, "kotl.embedded" to extension.embedded.memory, "kotl.embedded.rp2040" to extension.embedded.rp2040.memory)
            )
            KotlPolicyResolver.validateEmbeddedTargetConfig(
                dslOrigin = "kotl.embedded.rp2040",
                baseDef = Rp2040BoardProfile.DEFINITION,
                limits = rp2040Limits,
                features = rp2040Feats,
                evidenceScope = extension.embedded.rp2040.evidenceScope.get(),
                excludedExternalComponents = extension.embedded.rp2040.excludedExternalComponents.get(),
                excludedExternalSymbolPrefixes = extension.embedded.rp2040.excludedExternalSymbolPrefixes.get(),
            )
            buildKotlRp2040.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                task.fallbackMavenFiles.from(fallbackMavenProvider(rp2040Views))
                task.substitutionDirectories.from(subDirs)
                task.projectSourceDirectories.from(effectiveSources)
                rp2040Limits.stackBytes?.let { task.stackBytesLimit.set(it) }
                rp2040Limits.applicationRamBytes?.let { task.applicationRamBytesLimit.set(it) }
                task.allowRecursion.set(rp2040Feats.allowRecursion ?: false)
                task.allowExceptions.set(rp2040Feats.allowExceptions ?: false)
                task.allowFloatingPoint.set(rp2040Feats.allowFloatingPoint ?: false)
                task.resolvedFeatures.set(rp2040Feats)
                task.requireExplicitReclaim.set(rp2040Mem.requireExplicitReclaim)
                task.requireExplicitBorrow.set(rp2040Mem.requireExplicitBorrow)
                task.requireExplicitSurrender.set(rp2040Mem.requireExplicitSurrender)
                task.applyMemoryPolicyToDependencies.set(rp2040Mem.applyToDependencies)
            }

            val rp2350Limits = KotlPolicyResolver.resolveEmbeddedLimits(
                listOf("kotl.embedded" to extension.embedded.limits, "kotl.embedded.rp2350" to extension.embedded.rp2350.limits)
            )
            val rp2350Feats = KotlPolicyResolver.resolveFeatures(
                listOf("kotl" to extension.features, "kotl.embedded" to extension.embedded.features, "kotl.embedded.rp2350" to extension.embedded.rp2350.features)
            )
            val rp2350Mem = KotlPolicyResolver.resolveMemoryPolicy(
                listOf("kotl" to extension.memory, "kotl.embedded" to extension.embedded.memory, "kotl.embedded.rp2350" to extension.embedded.rp2350.memory)
            )
            val rp2350Def = when (extension.embedded.rp2350.core.get().lowercase(Locale.ROOT)) {
                "riscv", "hazard3", "rp2350-riscv" -> Rp2350RiscvBoardProfile.DEFINITION
                else -> Rp2350ArmBoardProfile.DEFINITION
            }
            KotlPolicyResolver.validateEmbeddedTargetConfig(
                dslOrigin = "kotl.embedded.rp2350",
                baseDef = rp2350Def,
                limits = rp2350Limits,
                features = rp2350Feats,
                evidenceScope = extension.embedded.rp2350.evidenceScope.get(),
                excludedExternalComponents = extension.embedded.rp2350.excludedExternalComponents.get(),
                excludedExternalSymbolPrefixes = extension.embedded.rp2350.excludedExternalSymbolPrefixes.get(),
            )
            buildKotlRp2350.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                task.fallbackMavenFiles.from(fallbackMavenProvider(rp2350Views))
                task.substitutionDirectories.from(subDirs)
                task.projectSourceDirectories.from(effectiveSources)
                rp2350Limits.stackBytes?.let { task.stackBytesLimit.set(it) }
                rp2350Limits.applicationRamBytes?.let { task.applicationRamBytesLimit.set(it) }
                task.allowRecursion.set(rp2350Feats.allowRecursion ?: false)
                task.allowExceptions.set(rp2350Feats.allowExceptions ?: false)
                task.allowFloatingPoint.set(rp2350Feats.allowFloatingPoint ?: false)
                task.resolvedFeatures.set(rp2350Feats)
                task.requireExplicitReclaim.set(rp2350Mem.requireExplicitReclaim)
                task.requireExplicitBorrow.set(rp2350Mem.requireExplicitBorrow)
                task.requireExplicitSurrender.set(rp2350Mem.requireExplicitSurrender)
                task.applyMemoryPolicyToDependencies.set(rp2350Mem.applyToDependencies)
            }

            fun configureEsp32(
                chipName: String,
                spec: KotlEsp32Spec,
                views: ArtifactViewsBundle,
                taskProvider: TaskProvider<BuildKotlEsp32Task>,
            ): Triple<ResolvedEmbeddedLimits, ResolvedFeaturePolicy, MemoryExplicitnessPolicy> {
                val lim = KotlPolicyResolver.resolveEmbeddedLimits(
                    listOf("kotl.embedded" to extension.embedded.limits, "kotl.embedded.$chipName" to spec.limits)
                )
                val feats = KotlPolicyResolver.resolveFeatures(
                    listOf("kotl" to extension.features, "kotl.embedded" to extension.embedded.features, "kotl.embedded.$chipName" to spec.features)
                )
                val mem = KotlPolicyResolver.resolveMemoryPolicy(
                    listOf("kotl" to extension.memory, "kotl.embedded" to extension.embedded.memory, "kotl.embedded.$chipName" to spec.memory)
                )
                val espDef = if (chipName == "esp32c3") Esp32C3BoardProfile.DEFINITION else Esp32C6BoardProfile.DEFINITION
                KotlPolicyResolver.validateEmbeddedTargetConfig(
                    dslOrigin = "kotl.embedded.$chipName",
                    baseDef = espDef,
                    limits = lim,
                    features = feats,
                    minStackBytes = EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES,
                )
                taskProvider.configure { task ->
                    task.moduleCoordinates.set(coords)
                    task.mavenRepoUrls.set(mavenRepoUrls)
                    task.offlineMode.set(isOffline)
                    task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                    if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                    task.fallbackMavenFiles.from(fallbackMavenProvider(views))
                    task.substitutionDirectories.from(subDirs)
                    task.projectSourceDirectories.from(effectiveSources)
                    lim.stackBytes?.let { task.stackBytesLimit.set(it) }
                    lim.applicationRamBytes?.let { task.applicationRamBytesLimit.set(it) }
                    task.allowRecursion.set(feats.allowRecursion ?: false)
                    task.allowExceptions.set(feats.allowExceptions ?: false)
                    task.allowFloatingPoint.set(feats.allowFloatingPoint ?: false)
                    task.resolvedFeatures.set(feats)
                    task.requireExplicitReclaim.set(mem.requireExplicitReclaim)
                    task.requireExplicitBorrow.set(mem.requireExplicitBorrow)
                    task.requireExplicitSurrender.set(mem.requireExplicitSurrender)
                    task.applyMemoryPolicyToDependencies.set(mem.applyToDependencies)
                }
                return Triple(lim, feats, mem)
            }

            val (esp32c3Limits, esp32c3Feats, esp32c3Mem) = configureEsp32("esp32c3", extension.embedded.esp32c3, esp32c3Views, buildKotlEsp32C3)
            val (esp32c6Limits, esp32c6Feats, esp32c6Mem) = configureEsp32("esp32c6", extension.embedded.esp32c6, esp32c6Views, buildKotlEsp32C6)

            val resolvedKeyboardMcus = LinkedHashMap<String, Triple<ResolvedEmbeddedLimits, ResolvedFeaturePolicy, MemoryExplicitnessPolicy>>()
            for (reg in keyboardMcuRegs) {
                val lim = KotlPolicyResolver.resolveEmbeddedLimits(
                    listOf("kotl.embedded" to extension.embedded.limits, "kotl.embedded.${reg.dslKey}" to reg.spec.limits)
                )
                val feats = KotlPolicyResolver.resolveFeatures(
                    listOf("kotl" to extension.features, "kotl.embedded" to extension.embedded.features, "kotl.embedded.${reg.dslKey}" to reg.spec.features)
                )
                val mem = KotlPolicyResolver.resolveMemoryPolicy(
                    listOf("kotl" to extension.memory, "kotl.embedded" to extension.embedded.memory, "kotl.embedded.${reg.dslKey}" to reg.spec.memory)
                )
                val baseDef = KeyboardMcuProfiles.resolveByKey(reg.dslKey).definition
                KotlPolicyResolver.validateEmbeddedTargetConfig(
                    dslOrigin = "kotl.embedded.${reg.dslKey}",
                    baseDef = baseDef,
                    limits = lim,
                    features = feats,
                    evidenceScope = reg.spec.evidenceScope.get(),
                    excludedExternalComponents = reg.spec.excludedExternalComponents.get(),
                    excludedExternalSymbolPrefixes = reg.spec.excludedExternalSymbolPrefixes.get(),
                )
                resolvedKeyboardMcus[reg.dslKey] = Triple(lim, feats, mem)
                reg.task.configure { task ->
                    task.moduleCoordinates.set(coords)
                    task.mavenRepoUrls.set(mavenRepoUrls)
                    task.offlineMode.set(isOffline)
                    task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                    if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                    task.fallbackMavenFiles.from(fallbackMavenProvider(reg.views))
                    task.substitutionDirectories.from(subDirs)
                    task.projectSourceDirectories.from(effectiveSources)
                    lim.stackBytes?.let { task.stackBytesLimit.set(it) }
                    lim.applicationRamBytes?.let { task.applicationRamBytesLimit.set(it) }
                    task.allowRecursion.set(feats.allowRecursion ?: false)
                    task.allowExceptions.set(feats.allowExceptions ?: false)
                    task.allowFloatingPoint.set(feats.allowFloatingPoint ?: false)
                    task.resolvedFeatures.set(feats)
                    task.requireExplicitReclaim.set(mem.requireExplicitReclaim)
                    task.requireExplicitBorrow.set(mem.requireExplicitBorrow)
                    task.requireExplicitSurrender.set(mem.requireExplicitSurrender)
                    task.applyMemoryPolicyToDependencies.set(mem.applyToDependencies)
                }
            }

            // Configure every interpreted profile task + zero-YAML bundle codegen & auto-wiring!
            data class ResolvedProfileSummary(
                val effectiveProfile: com.isycat.kotl.sourceindex.CompatibilityProfile,
                val features: ResolvedFeaturePolicy,
                val limits: ResolvedInterpreterLimits,
                val memory: MemoryExplicitnessPolicy,
            )

            val resolvedProfiles = LinkedHashMap<String, ResolvedProfileSummary>()
            val seenGeneratedFqns = HashSet<String>()
            for ((name, pair) in profileTasks) {
                val spec = pair.spec
                val baseProfile = try {
                    CompatibilityProfiles.resolve(spec.baseProfile.get())
                } catch (e: IllegalArgumentException) {
                    throw GradleException("Invalid baseProfile for kotl.profile('$name'): ${e.message}", e)
                }
                val pFeats = KotlPolicyResolver.resolveFeatures(
                    listOf("kotl" to extension.features, "kotl.profile($name)" to spec.features)
                )
                val pLimits = KotlPolicyResolver.resolveInterpreterLimits(
                    listOf("kotl" to extension.limits, "kotl.profile($name)" to spec.limits)
                )
                val pMem = KotlPolicyResolver.resolveMemoryPolicy(
                    listOf("kotl" to extension.memory, "kotl.profile($name)" to spec.memory)
                )
                val extraCaps = spec.grantedCapabilities.get()
                val withCaps = if (extraCaps.isEmpty()) baseProfile else baseProfile.withGrantedCapabilities(baseProfile.allowedCapabilities + extraCaps)
                val withFeats = if (pFeats.hasRestrictions) {
                    withCaps.withNarrowedFeatures(pFeats.explicitAllowed, pFeats.denied)
                } else {
                    withCaps
                }
                val withLimits = if (!pLimits.isEmpty()) {
                    withFeats.withSandboxPolicy(pLimits.applyTo(withFeats.sandboxPolicy))
                } else {
                    withFeats
                }
                val effectiveProfile = if (pMem.anyRequired || pMem.applyToDependencies) {
                    withLimits.withMemoryExplicitness(pMem)
                } else {
                    withLimits
                }
                resolvedProfiles[name] = ResolvedProfileSummary(effectiveProfile, pFeats, pLimits, pMem)

                if (spec.generateBundle.get()) {
                    val pkg = spec.generatedPackage.get()
                    val cls = spec.generatedClassName.get()
                    KotlPolicyResolver.validateKotlinPackage(pkg, "profile('$name').generatedPackage")
                    KotlPolicyResolver.validateKotlinClassName(cls, "profile('$name').generatedClassName")
                    if (!seenGeneratedFqns.add("$pkg.$cls")) {
                        throw GradleException(
                            "Duplicate generated Kotl bundle class '$pkg.$cls' across profiles (conflict on profile '$name')"
                        )
                    }
                }

                pair.checkTask.configure { task ->
                    task.moduleCoordinates.set(coords)
                    task.mavenRepoUrls.set(mavenRepoUrls)
                    task.offlineMode.set(isOffline)
                    task.gradleVerificationEnabled.set(gradleVerificationEnabled)
                    if (lockfilePresent) task.gradleLockfile.set(lockfileRegular)
                    task.fallbackMavenFiles.from(fallbackMavenProvider(pair.views))
                    task.substitutionDirectories.from(subDirs)
                    task.projectSourceDirectories.from(effectiveSources)
                    task.resolvedFeatures.set(pFeats)
                    task.resolvedLimits.set(pLimits)
                    task.requireExplicitReclaim.set(pMem.requireExplicitReclaim)
                    task.requireExplicitBorrow.set(pMem.requireExplicitBorrow)
                    task.requireExplicitSurrender.set(pMem.requireExplicitSurrender)
                    task.applyMemoryPolicyToDependencies.set(pMem.applyToDependencies)
                }

                // H3: Wire resolved allowedFeatures into GenerateKotlBundleTask so runtime entryExpression enforces policy!
                pair.bundleTask.configure { task ->
                    task.allowedFeatures.set(effectiveProfile.allowedFeatures)
                    task.enforceAllowedFeatures.set(pFeats.hasRestrictions || spec.baseProfile.get() != CompatibilityProfiles.SANDBOX_V1_ID)
                }

                // C3: Only auto-wire generated Kotlin code when the user explicitly declared profiles!
                if (hadExplicitProfiles && spec.generateBundle.get() && spec.autoWireSourceSet.get()) {
                    wireBundleIntoKotlinSourceSet(project, spec.targetSourceSet.orNull, pair.bundleTask)
                }
            }

            // Build resolved immutable policy YAML for printKotlPolicy (H7d: accurate effective values + origins!)
            printKotlPolicy.configure { task ->
                fun memoryYaml(mem: MemoryExplicitnessPolicy): YamlVal.Map = YamlVal.Map.of(
                    "require_explicit_reclaim" to YamlVal.Bool(mem.requireExplicitReclaim),
                    "require_explicit_borrow" to YamlVal.Bool(mem.requireExplicitBorrow),
                    "require_explicit_surrender" to YamlVal.Bool(mem.requireExplicitSurrender),
                    "apply_to_dependencies" to YamlVal.Bool(mem.applyToDependencies),
                )

                fun originsYaml(origins: Map<String, String>): YamlVal.Map =
                    YamlVal.Map(
                        origins.entries.sortedBy { it.key }
                            .associateTo(LinkedHashMap()) { (k, v) -> k to YamlVal.Str(v) }
                    )

                fun embLimitsYaml(lim: ResolvedEmbeddedLimits): YamlVal.Map = YamlVal.Map.of(
                    "stack_bytes" to (lim.stackBytes?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "application_ram_bytes" to (lim.applicationRamBytes?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "origins" to originsYaml(lim.origins),
                )

                fun interpLimitsYaml(lim: ResolvedInterpreterLimits): YamlVal.Map = YamlVal.Map.of(
                    "steps" to (lim.steps?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "host_work_units" to (lim.hostWorkUnits?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "call_depth" to (lim.callDepth?.let { YamlVal.Num(it.toLong()) } ?: YamlVal.Null),
                    "allocation_bytes" to (lim.allocationBytes?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "max_collection_length" to (lim.maxCollectionLength?.let { YamlVal.Num(it.toLong()) } ?: YamlVal.Null),
                    "output_bytes" to (lim.outputBytes?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "timeout_millis" to (lim.timeoutMillis?.let { YamlVal.Num(it) } ?: YamlVal.Null),
                    "origins" to originsYaml(lim.origins),
                )

                fun effectiveProfileLimitsYaml(
                    policy: com.isycat.kotl.model.SandboxPolicy,
                    origins: Map<String, String>,
                ): YamlVal.Map = YamlVal.Map.of(
                    "trust_mode" to YamlVal.Str(policy.trustMode.name),
                    "steps" to YamlVal.Num(policy.steps),
                    "host_work_units" to YamlVal.Num(policy.hostWorkUnits),
                    "call_depth" to YamlVal.Num(policy.callDepth.toLong()),
                    "allocation_bytes" to YamlVal.Num(policy.allocationBytes),
                    "max_collection_length" to YamlVal.Num(policy.maxCollectionLength.toLong()),
                    "output_bytes" to YamlVal.Num(policy.outputBytes),
                    "timeout_millis" to YamlVal.Num(policy.timeoutMillis),
                    "origins" to originsYaml(origins),
                )

                fun featuresYaml(feats: ResolvedFeaturePolicy, effectiveAllowedSet: Set<String>? = null): YamlVal.Map {
                    val rec = effectiveAllowedSet?.let { "calls.recursion" in it } ?: (feats.allowRecursion ?: false)
                    val exc = effectiveAllowedSet?.let { "syntax.try-catch" in it } ?: (feats.allowExceptions ?: false)
                    val flt = effectiveAllowedSet?.let { "types.float" in it || "types.double" in it } ?: (feats.allowFloatingPoint ?: false)
                    return YamlVal.Map.of(
                        "recursion" to YamlVal.Bool(rec),
                        "exceptions" to YamlVal.Bool(exc),
                        "floating_point" to YamlVal.Bool(flt),
                        "allowed" to (
                            feats.explicitAllowed?.let { set -> YamlVal.Seq(set.sorted().map { YamlVal.Str(it) }) }
                                ?: YamlVal.Null
                            ),
                        "denied" to YamlVal.Seq(feats.denied.sorted().map { YamlVal.Str(it) }),
                        "origins" to originsYaml(feats.origins),
                    )
                }

                val profilesMap = LinkedHashMap<String, YamlVal>()
                for (spec in extension.profiles.sortedBy { it.name }) {
                    val sum = resolvedProfiles.getValue(spec.name)
                    profilesMap[spec.name] = YamlVal.Map.of(
                        "base_profile" to YamlVal.Str(spec.baseProfile.get()),
                        "resolved_profile_id" to YamlVal.Str(sum.effectiveProfile.id),
                        "profile_sha256" to YamlVal.Str(sum.effectiveProfile.profileSha256),
                        "verification_mode" to YamlVal.Str(spec.verificationMode.get()),
                        "granted_capabilities" to YamlVal.Seq(spec.grantedCapabilities.get().sorted().map { YamlVal.Str(it) }),
                        "features" to featuresYaml(sum.features, sum.effectiveProfile.allowedFeatures),
                        "limits" to effectiveProfileLimitsYaml(sum.effectiveProfile.sandboxPolicy, sum.limits.origins),
                        "memory" to memoryYaml(sum.memory),
                        "bundle_codegen" to YamlVal.Map.of(
                            "enabled" to YamlVal.Bool(spec.generateBundle.get()),
                            "package" to YamlVal.Str(spec.generatedPackage.get()),
                            "object" to YamlVal.Str(spec.generatedClassName.get()),
                        ),
                    )
                }

                val sharedEmbMem = KotlPolicyResolver.resolveMemoryPolicy(
                    listOf("kotl" to extension.memory, "kotl.embedded" to extension.embedded.memory)
                )
                val policyEntries = linkedMapOf<String, YamlVal>(
                    "format" to YamlVal.Num(1),
                    "kind" to YamlVal.Str("kotl-resolved-policy"),
                    "coordinates" to YamlVal.Str(coords),
                    "variant" to YamlVal.Str(extension.variantName.get()),
                    "features" to featuresYaml(rootFeatures),
                    "limits" to interpLimitsYaml(rootLimits),
                    "memory" to memoryYaml(rootMemory),
                    "embedded_memory" to memoryYaml(sharedEmbMem),
                    "substitutions" to YamlVal.Seq(extension.substitutions.localDirectories.get().keys.sorted().map { YamlVal.Str(it) }),
                    "profiles" to YamlVal.Map(profilesMap),
                    "rp2040" to YamlVal.Map.of(
                        "entry" to YamlVal.Str(extension.embedded.rp2040.entryFunction.get()),
                        "evidence_scope" to YamlVal.Str(extension.embedded.rp2040.evidenceScope.get()),
                        "limits" to embLimitsYaml(rp2040Limits),
                        "features" to featuresYaml(rp2040Feats),
                        "memory" to memoryYaml(rp2040Mem),
                    ),
                    "rp2350" to YamlVal.Map.of(
                        "entry" to YamlVal.Str(extension.embedded.rp2350.entryFunction.get()),
                        "core" to YamlVal.Str(extension.embedded.rp2350.core.get()),
                        "evidence_scope" to YamlVal.Str(extension.embedded.rp2350.evidenceScope.get()),
                        "limits" to embLimitsYaml(rp2350Limits),
                        "features" to featuresYaml(rp2350Feats),
                        "memory" to memoryYaml(rp2350Mem),
                    ),
                    "esp32c3" to YamlVal.Map.of(
                        "entry" to YamlVal.Str(extension.embedded.esp32c3.entryFunction.get()),
                        "evidence_scope" to YamlVal.Str("application-only"),
                        "bounded_queue_capacity" to YamlVal.Num(extension.embedded.esp32c3.boundedQueueCapacity.get().toLong()),
                        "limits" to embLimitsYaml(esp32c3Limits),
                        "features" to featuresYaml(esp32c3Feats),
                        "memory" to memoryYaml(esp32c3Mem),
                    ),
                    "esp32c6" to YamlVal.Map.of(
                        "entry" to YamlVal.Str(extension.embedded.esp32c6.entryFunction.get()),
                        "evidence_scope" to YamlVal.Str("application-only"),
                        "bounded_queue_capacity" to YamlVal.Num(extension.embedded.esp32c6.boundedQueueCapacity.get().toLong()),
                        "limits" to embLimitsYaml(esp32c6Limits),
                        "features" to featuresYaml(esp32c6Feats),
                        "memory" to memoryYaml(esp32c6Mem),
                    ),
                )
                for (reg in keyboardMcuRegs) {
                    val (lim, feats, mem) = resolvedKeyboardMcus.getValue(reg.dslKey)
                    policyEntries[reg.outDirName.replace('-', '_')] = YamlVal.Map.of(
                        "entry" to YamlVal.Str(reg.spec.entryFunction.get()),
                        "evidence_scope" to YamlVal.Str(reg.spec.evidenceScope.get()),
                        "limits" to embLimitsYaml(lim),
                        "features" to featuresYaml(feats),
                        "memory" to memoryYaml(mem),
                    )
                }
                task.policyYaml.set(Yaml12Writer.emit(YamlVal.Map(policyEntries)))
            }

            // Expose local project source directories lazily on kotlProjectSourcesElements
            if (extension.sourceDirectories.from.isNotEmpty()) {
                for (raw in extension.sourceDirectories.from) {
                    kotlProjectSourcesElements.outgoing.artifact(raw)
                }
            } else {
                for (d in defaultSrcDirs) {
                    if (d.isDirectory) {
                        kotlProjectSourcesElements.outgoing.artifact(d)
                    }
                }
            }

            // Attach kotl.yaml sidecar selectively to matching Maven publications
            project.plugins.withId("maven-publish") {
                val allowedPubs = extension.compatibility.publicationNames.get()
                project.extensions.configure(PublishingExtension::class.java) { publishing ->
                    val allMavenPubs = publishing.publications.withType(MavenPublication::class.java).toList()
                    val selectedPubs = when {
                        allowedPubs.isNotEmpty() -> allMavenPubs.filter { it.name in allowedPubs }
                        allMavenPubs.size <= 1 -> allMavenPubs
                        else -> allMavenPubs.filter { pub ->
                            pub.name.equals("jvm", ignoreCase = true) ||
                                pub.name.equals("maven", ignoreCase = true) ||
                                pub.name.equals("mavenJava", ignoreCase = true)
                        }
                    }
                    val selectedPubNames = selectedPubs.map { it.name }.toSet()
                    project.tasks.withType(PublishToMavenRepository::class.java).configureEach { pubTask ->
                        if (allowedPubs.isEmpty() || pubTask.publication?.name in selectedPubNames) {
                            pubTask.dependsOn(verifyKotlCompatibility)
                        }
                    }
                    project.tasks.withType(PublishToMavenLocal::class.java).configureEach { pubTask ->
                        if (allowedPubs.isEmpty() || pubTask.publication?.name in selectedPubNames) {
                            pubTask.dependsOn(verifyKotlCompatibility)
                        }
                    }
                    val attachViaComponentVariant = allowedPubs.isEmpty() &&
                        selectedPubs.size == 1 &&
                        allMavenPubs.size == 1 &&
                        selectedPubs.single().let { pub ->
                            val pubCoords = "${pub.groupId?.takeIf { it.isNotBlank() } ?: grp}:" +
                                "${pub.artifactId?.takeIf { it.isNotBlank() } ?: project.name}:" +
                                "${pub.version?.takeIf { it.isNotBlank() } ?: ver}"
                            pubCoords == coords
                        }
                    if (attachViaComponentVariant) {
                        project.components.withType(AdhocComponentWithVariants::class.java).configureEach { component ->
                            component.addVariantsFromConfiguration(kotlMetadataElements) { details ->
                                details.mapToOptional()
                            }
                            component.addVariantsFromConfiguration(kotlSourcesElements) { details ->
                                details.mapToOptional()
                            }
                        }
                    }
                    for (pub in selectedPubs) {
                        val alreadyHasSidecar = pub.artifacts.any { it.classifier == "kotl" && it.extension == "yaml" }
                        if (alreadyHasSidecar) continue
                        val pubGroup = pub.groupId?.takeIf { it.isNotBlank() } ?: grp
                        val pubArtifact = pub.artifactId?.takeIf { it.isNotBlank() } ?: project.name
                        val pubVersion = pub.version?.takeIf { it.isNotBlank() } ?: ver
                        val pubCoords = "$pubGroup:$pubArtifact:$pubVersion"
                        val metaTaskProvider = if (pubCoords == coords && selectedPubs.size == 1) {
                            generateKotlMetadata
                        } else {
                            val pubTaskName = "generateKotlMetadata${toPascalCase(pub.name)}"
                            project.tasks.register(pubTaskName, GenerateKotlMetadataTask::class.java) { task ->
                                task.group = KOTL_TASK_GROUP
                                task.description = "Emits finalized Kotl YAML manifest sidecar bound to publication '${pub.name}' ($pubCoords)."
                                task.moduleCoordinates.set(coords)
                                task.publicationCoordinates.set(pubCoords)
                                task.variantName.set(extension.variantName)
                                task.sourcesArchiveFile.set(sourcesArchiveFileProvider)
                                task.verifiedManifestFile.set(verifyKotlCompatibility.flatMap { it.verifiedManifestFile })
                                task.metadataFile.set(
                                    project.layout.buildDirectory.file("kotl/metadata/${pub.name}/${pubArtifact}-${pubVersion}-kotl.yaml")
                                )
                            }
                        }
                        pub.artifact(metaTaskProvider.flatMap { it.metadataFile }) { art ->
                            art.classifier = "kotl"
                            art.extension = "yaml"
                            art.builtBy(metaTaskProvider)
                        }
                    }
                }
            }

            val checkLifecycle = project.tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME)
            if (extension.compatibility.promises.get().isNotEmpty()) {
                checkLifecycle.configure { it.dependsOn(verifyKotlCompatibility) }
            }
            if (hadExplicitProfiles) {
                checkLifecycle.configure {
                    for ((_, pair) in profileTasks) {
                        it.dependsOn(pair.checkTask)
                        if (pair.spec.generateBundle.get()) {
                            it.dependsOn(pair.bundleTask)
                        }
                    }
                }
            }
        }
    }

    /**
     * Auto-wires [GenerateKotlBundleTask.outputDir] into the host Kotlin JVM or KMP project's
     * source set (`commonMain` for KMP, `main` for Kotlin/JVM, or [explicitSourceSet]) using
     * live `configureEach` so intermediate KMP hierarchy source sets created later still wire
     * cleanly, and fails in `projectsEvaluated` if an explicit [explicitSourceSet] does not exist (M3).
     */
    private fun wireBundleIntoKotlinSourceSet(
        project: Project,
        explicitSourceSet: String?,
        bundleTask: TaskProvider<GenerateKotlBundleTask>,
    ) {
        val kotlinExt = project.extensions.findByName("kotlin")
        if (kotlinExt == null) {
            if (!explicitSourceSet.isNullOrBlank()) {
                throw GradleException(
                    "Configured targetSourceSet = '$explicitSourceSet', but no Kotlin plugin extension ('kotlin') is applied"
                )
            }
            return
        }
        val sourceSetsObj = runCatching {
            kotlinExt.javaClass.getMethod("getSourceSets").invoke(kotlinExt)
        }.getOrNull() as? NamedDomainObjectContainer<*> ?: return

        val matched = AtomicBoolean(false)
        val outDirProvider = bundleTask.flatMap { it.outputDir }

        fun attachToSourceSet(ss: Any) {
            val kotlinSrcDirSet = ss.javaClass.getMethod("getKotlin").invoke(ss)
            val srcDirMethod = kotlinSrcDirSet?.javaClass?.methods?.firstOrNull { m ->
                m.name == "srcDir" && m.parameterCount == 1
            }
            srcDirMethod?.invoke(kotlinSrcDirSet, outDirProvider)
        }

        if (!explicitSourceSet.isNullOrBlank()) {
            sourceSetsObj.matching { ss ->
                runCatching { ss.javaClass.getMethod("getName").invoke(ss) as? String }.getOrNull() == explicitSourceSet
            }.configureEach { ss ->
                if (matched.compareAndSet(false, true)) {
                    attachToSourceSet(ss)
                }
            }
            project.gradle.projectsEvaluated {
                if (!matched.get()) {
                    throw GradleException(
                        "Configured Kotl targetSourceSet '$explicitSourceSet' was not found in project '${project.path}' Kotlin sourceSets"
                    )
                }
            }
        } else {
            val targetName = listOf("commonMain", "main").firstOrNull { sourceSetsObj.findByName(it) != null } ?: return
            sourceSetsObj.named(targetName).configure { ss ->
                attachToSourceSet(ss)
            }
        }
    }

    private fun createDeclarableConfiguration(
        project: Project,
        name: String,
        description: String,
        vararg parents: Configuration,
    ): Configuration = project.configurations.create(name) { cfg ->
        cfg.description = description
        cfg.isCanBeResolved = false
        cfg.isCanBeConsumed = false
        if (parents.isNotEmpty()) {
            cfg.extendsFrom(*parents)
        }
    }

    private fun createResolvableConfiguration(
        project: Project,
        name: String,
        parent: Configuration,
    ): Configuration {
        val objects = project.objects
        return project.configurations.create(name) { cfg ->
            cfg.description = "Resolvable Kotl source dependency graph."
            cfg.isCanBeResolved = true
            cfg.isCanBeConsumed = false
            cfg.extendsFrom(parent)
            cfg.attributes { attrs ->
                attrs.attribute(
                    Usage.USAGE_ATTRIBUTE,
                    objects.named(Usage::class.java, KotlSourceResolver.KOTL_SOURCE_GRAPH_USAGE),
                )
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
            }
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib"))
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-common"))
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-jdk7"))
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-jdk8"))
            cfg.exclude(mapOf("group" to "org.jetbrains", "module" to "annotations"))
        }
    }

    private data class ArtifactViewsBundle(
        val configurationName: String,
        val graphProvider: Provider<ResolvedGraphSnapshot>,
        val kotlSourcesMapProvider: Provider<ResolvedArtifactMapSnapshot>,
        val kmpCommonSourcesMapProvider: Provider<ResolvedArtifactMapSnapshot>,
        val jvmSourcesMapProvider: Provider<ResolvedArtifactMapSnapshot>,
        val genericSourcesMapProvider: Provider<ResolvedArtifactMapSnapshot>,
        val projectSourcesMapProvider: Provider<ResolvedArtifactMapSnapshot>,
        val sidecarMapProvider: Provider<ResolvedArtifactMapSnapshot>,
        val allArtifactFiles: FileCollection,
    )

    private fun createArtifactViews(project: Project, resolvable: Configuration): ArtifactViewsBundle {
        val objects = project.objects
        val graphProvider = resolvable.incoming.resolutionResult.rootComponent.map { root ->
            KotlSourceResolver.captureGraphSnapshot(root)
        }

        val kotlSourcesView = resolvable.incoming.artifactView { view ->
            view.lenient(true)
            view.withVariantReselection()
            view.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(
                    DocsType.DOCS_TYPE_ATTRIBUTE,
                    objects.named(DocsType::class.java, KotlSourceResolver.KOTL_SOURCES_DOCS_TYPE),
                )
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
        }

        // H1: Dedicated KMP metadata/common sources view avoids AmbiguousVariantSelectionException on multi-target KMP libs!
        val kmpCommonSourcesView = resolvable.incoming.artifactView { view ->
            view.lenient(true)
            view.withVariantReselection()
            view.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(DocsType.DOCS_TYPE_ATTRIBUTE, objects.named(DocsType::class.java, DocsType.SOURCES))
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
                attrs.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, "kotlin-metadata"))
            }
        }

        val jvmSourcesView = resolvable.incoming.artifactView { view ->
            view.lenient(true)
            view.withVariantReselection()
            view.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(DocsType.DOCS_TYPE_ATTRIBUTE, objects.named(DocsType::class.java, DocsType.SOURCES))
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
                attrs.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
            }
        }

        val genericSourcesView = resolvable.incoming.artifactView { view ->
            view.lenient(true)
            view.withVariantReselection()
            view.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(DocsType.DOCS_TYPE_ATTRIBUTE, objects.named(DocsType::class.java, DocsType.SOURCES))
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
        }

        val projectSourcesView = resolvable.incoming.artifactView { view ->
            view.lenient(true)
            view.withVariantReselection()
            view.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(
                    DocsType.DOCS_TYPE_ATTRIBUTE,
                    objects.named(DocsType::class.java, KotlSourceResolver.KOTL_PROJECT_SOURCES_DOCS_TYPE),
                )
            }
        }

        val sidecarView = resolvable.incoming.artifactView { view ->
            view.lenient(true)
            view.withVariantReselection()
            view.attributes { attrs ->
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.DOCUMENTATION))
                attrs.attribute(
                    DocsType.DOCS_TYPE_ATTRIBUTE,
                    objects.named(DocsType::class.java, KotlSourceResolver.KOTL_MANIFEST_DOCS_TYPE),
                )
                attrs.attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling::class.java, Bundling.EXTERNAL))
            }
        }

        val allFiles = project.files(
            kotlSourcesView.files,
            kmpCommonSourcesView.files,
            jvmSourcesView.files,
            genericSourcesView.files,
            projectSourcesView.files,
            sidecarView.files,
        )

        return ArtifactViewsBundle(
            configurationName = resolvable.name,
            graphProvider = graphProvider,
            kotlSourcesMapProvider = kotlSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it)
            },
            kmpCommonSourcesMapProvider = kmpCommonSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it)
            },
            jvmSourcesMapProvider = jvmSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it)
            },
            genericSourcesMapProvider = genericSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it)
            },
            projectSourcesMapProvider = projectSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it)
            },
            sidecarMapProvider = sidecarView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it)
            },
            allArtifactFiles = allFiles,
        )
    }

    private fun toPascalCase(raw: String): String =
        raw.split(Regex("[^a-zA-Z0-9]+"))
            .filter { it.isNotEmpty() }
            .joinToString("") { part ->
                part.replaceFirstChar { ch -> ch.titlecase(Locale.ROOT) }
            }

    companion object {
        const val KOTL_TASK_GROUP: String = "kotl"
        const val KOTL_FLASHING_TASK_GROUP: String = "kotl flashing"
    }
}

/** Configuration-cache-safe ValueSource fingerprinting installed Clang + ld.lld versions for embedded task caching. */
abstract class KotlToolchainFingerprintValueSource : ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String {
        val tc = ToolchainDiscovery.discover()
        return "${tc.hostOs}|clang=${tc.clang?.versionLine ?: "none"}|lld=${tc.ldLld?.versionLine ?: "none"}"
    }
}
