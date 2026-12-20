package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CompatibilityProfiles
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.DocsType
import org.gradle.api.attributes.Usage
import org.gradle.api.file.FileCollection
import org.gradle.api.provider.Provider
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

/**
 * Gradle plugin (`com.isycat.kotl`) providing automatic Kotlin source dependency indexing,
 * demand-driven compatibility verification, pre-publication promise verification, and
 * reproducible Kotl YAML manifest publication.
 *
 * Configuration-cache safe: no `Project` capture inside task actions or serialized providers,
 * lazy `FileCollection` wiring preserving `builtBy` task dependencies for generated sources,
 * all task outputs under `project.layout.buildDirectory`, and zero repository resolution during
 * project configuration.
 */
class KotlGradlePlugin : Plugin<Project> {

    override fun apply(project: Project) {
        project.pluginManager.apply(LifecycleBasePlugin::class.java)

        val objects = project.objects
        val extension = project.extensions.create("kotl", KotlExtension::class.java)

        val defaultSrcDirs = listOf("src/main/kotlin", "src/commonMain/kotlin")
            .map { project.layout.projectDirectory.dir(it).asFile }

        // Declarable dependency bucket for Kotl dependencies (never mutates unrelated JVM/KMP configs)
        val kotlImplementation = project.configurations.create("kotlImplementation") { cfg ->
            cfg.description = "Kotl source dependencies verified against Kotl compatibility profiles."
            cfg.isCanBeResolved = false
            cfg.isCanBeConsumed = false
        }

        // Resolvable Kotl dependency graph (separate from JVM compile/runtime classpaths)
        val kotlResolvable = createResolvableConfiguration(project, "kotlResolvable", kotlImplementation)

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

        // Ensure standard sources archive tasks (if present) are also deterministic/reproducible
        val standardSourceArchiveNames = setOf("jvmSourcesJar", "kotlinSourcesJar", "sourcesJar")
        project.tasks.withType(AbstractArchiveTask::class.java)
            .matching { it.name in standardSourceArchiveNames }
            .configureEach {
                it.isPreserveFileTimestamps = false
                it.isReproducibleFileOrder = true
            }

        val cacheDirProvider = project.layout.buildDirectory.dir("kotl/cache")
        val views = createArtifactViews(project, kotlResolvable)

        val indexKotlSources = project.tasks.register("indexKotlSources", IndexKotlSourcesTask::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Indexes local and resolved Kotlin source dependencies into the content-addressed local cache."
            task.variantName.set(extension.variantName)
            task.graphSnapshot.set(views.graphProvider)
            task.jvmSourcesMap.set(views.jvmSourcesMapProvider)
            task.genericSourcesMap.set(views.genericSourcesMapProvider)
            task.projectSourcesMap.set(views.projectSourcesMapProvider)
            task.sidecarViewMap.set(views.sidecarMapProvider)
            task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
            task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
            task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
            task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
            task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
            task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
            task.resolvedSourceFiles.from(views.allArtifactFiles)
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
            task.graphSnapshot.set(views.graphProvider)
            task.jvmSourcesMap.set(views.jvmSourcesMapProvider)
            task.genericSourcesMap.set(views.genericSourcesMapProvider)
            task.projectSourcesMap.set(views.projectSourcesMapProvider)
            task.sidecarViewMap.set(views.sidecarMapProvider)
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

        // Opt-in RP2040 embedded firmware build & verification task (not attached to default JVM check)
        val buildKotlRp2040 = project.tasks.register("buildKotlRp2040", BuildKotlRp2040Task::class.java) { task ->
            task.group = KOTL_TASK_GROUP
            task.description = "Builds and verifies RP2040 (Raspberry Pi Pico) firmware, storage plan, and Tier 1 post-link evidence."
            task.variantName.set(extension.variantName)
            task.graphSnapshot.set(views.graphProvider)
            task.jvmSourcesMap.set(views.jvmSourcesMapProvider)
            task.genericSourcesMap.set(views.genericSourcesMapProvider)
            task.projectSourcesMap.set(views.projectSourcesMapProvider)
            task.sidecarViewMap.set(views.sidecarMapProvider)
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
            task.entryFunction.set(extension.embedded.rp2040.entryFunction)
            task.evidenceScope.set(extension.embedded.rp2040.evidenceScope)
            task.excludedExternalComponents.set(extension.embedded.rp2040.excludedExternalComponents)
            task.excludedExternalSymbolPrefixes.set(extension.embedded.rp2040.excludedExternalSymbolPrefixes)
            task.requireTier1PostLink.set(extension.embedded.rp2040.requireTier1PostLink)
            task.outputDir.set(project.layout.buildDirectory.dir("kotl/rp2040"))
        }

        // Strictly standalone opt-in flashing task: NEVER wired into assemble, build, check, test,
        // jar, buildKotlRp2040, verifyKotlCompatibility, generateKotlMetadata, or any publish* task.
        project.tasks.register("flashKotlPico", FlashKotlPicoTask::class.java) { task ->
            task.group = KOTL_FLASHING_TASK_GROUP
            task.description = "Opt-in standalone task that validates and flashes a built RP2040 UF2 image to an explicit BOOTSEL volume."
            task.uf2FilePath.set(extension.embedded.rp2040.uf2File.map { it.asFile.absolutePath })
            task.mountDirectoryPath.set(extension.embedded.rp2040.mountDirectory.map { it.asFile.absolutePath })
            task.dryRun.set(extension.embedded.rp2040.dryRun)
            task.receiptFile.set(project.layout.buildDirectory.file("kotl/rp2040-flash/flash-receipt.yaml"))
        }

        // Expose optional consumable-only GMM variant for Kotl metadata sidecars (never affects ordinary JVM consumers)
        project.configurations.create("kotlMetadataElements") { cfg ->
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

        val checkTaskProviders = LinkedHashMap<String, TaskProvider<CheckKotlTask>>()
        extension.profiles.all { spec ->
            val taskName = "checkKotl${toPascalCase(spec.name)}"
            val safeDir = spec.name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val checkTask = project.tasks.register(taskName, CheckKotlTask::class.java) { task ->
                task.group = KOTL_TASK_GROUP
                task.description = "Verifies Kotl source compatibility against profile '${spec.name}'."
                task.profileName.set(spec.name)
                task.baseProfileId.set(spec.baseProfile)
                task.grantedCapabilities.set(spec.grantedCapabilities)
                task.verificationMode.set(spec.verificationMode)
                task.entryExpression.set(spec.entryExpression)
                task.variantName.set(extension.variantName)
                task.graphSnapshot.set(views.graphProvider)
                task.jvmSourcesMap.set(views.jvmSourcesMapProvider)
                task.genericSourcesMap.set(views.genericSourcesMapProvider)
                task.projectSourcesMap.set(views.projectSourcesMapProvider)
                task.sidecarViewMap.set(views.sidecarMapProvider)
                task.trustedArchiveDigests.set(extension.sourceVerification.trustedArchiveDigests)
                task.requireLockOrDigests.set(extension.sourceVerification.requireLockOrDigests)
                task.verifyManifestHints.set(extension.sourceVerification.verifyManifestHints)
                task.failOnManifestIntegrityMismatch.set(extension.sourceVerification.failOnManifestIntegrityMismatch)
                task.maxCompressedBytes.set(extension.sourceVerification.maxCompressedBytes)
                task.maxExpandedBytes.set(extension.sourceVerification.maxExpandedBytes)
                task.maxExpansionRatio.set(extension.sourceVerification.maxExpansionRatio)
                task.maxEntryCount.set(extension.sourceVerification.maxEntryCount)
                task.indexSummaryFile.set(indexKotlSources.flatMap { it.summaryFile })
                task.resolvedSourceFiles.from(views.allArtifactFiles)
                task.cacheDir.set(cacheDirProvider)
                task.reportFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/report.yaml"))
                task.bundleFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/approved-bundle.yaml"))
                task.provenanceFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/provenance-lock.yaml"))
                task.metricsFile.set(project.layout.buildDirectory.file("kotl/checks/$safeDir/metrics.yaml"))
            }
            checkTaskProviders[spec.name] = checkTask
        }

        // Gate Maven publish tasks on verifyKotlCompatibility (sidecar attachment finalized in afterEvaluate for multi-pub safety)
        project.plugins.withId("maven-publish") {
            project.tasks.withType(PublishToMavenRepository::class.java).configureEach { pubTask ->
                pubTask.dependsOn(verifyKotlCompatibility)
            }
            project.tasks.withType(PublishToMavenLocal::class.java).configureEach { pubTask ->
                pubTask.dependsOn(verifyKotlCompatibility)
            }
        }

        // Finalize configuration-time values into plain CC-safe task inputs (zero eager FileCollection resolution!)
        project.afterEvaluate {
            val grp = project.group.toString().ifEmpty { "unspecified" }
            val ver = project.version.toString().ifEmpty { "unspecified" }
            val coords = extension.coordinates.orNull?.takeIf { it.isNotBlank() } ?: "$grp:${project.name}:$ver"
            val mavenRepoUrls = project.repositories
                .withType(MavenArtifactRepository::class.java)
                .map { it.url.toString() }
            val isOffline = project.gradle.startParameter.isOffline
            val lockfile = File(project.projectDir, "gradle.lockfile")

            // Preserve lazy FileCollection & builtBy task dependencies for generated Kotlin source tasks!
            val effectiveSources: FileCollection = if (extension.sourceDirectories.from.isNotEmpty()) {
                extension.sourceDirectories
            } else {
                project.files(defaultSrcDirs.filter { it.isDirectory })
            }

            // Lazy FileCollection tracking file:// Maven fallback sources/sidecars for UP-TO-DATE invalidation
            val fallbackMavenInputs: Provider<List<File>> = views.graphProvider.map { graph ->
                KotlSourceResolver.computeFileRepoFallbackInputs(graph, mavenRepoUrls)
            }

            if (extension.includeStandardImplementation.get()) {
                project.configurations.findByName("implementation")?.let { implCfg ->
                    kotlResolvable.extendsFrom(implCfg)
                }
            }

            val hadExplicitProfiles = extension.profiles.isNotEmpty()
            if (!hadExplicitProfiles) {
                extension.profiles.create(CompatibilityProfiles.SANDBOX_V1_ID)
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

            indexKotlSources.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                if (lockfile.isFile) task.gradleLockfile.set(lockfile)
                task.fallbackMavenFiles.from(fallbackMavenInputs)
                task.projectSourceDirectories.from(effectiveSources)
            }

            verifyKotlCompatibility.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                if (lockfile.isFile) task.gradleLockfile.set(lockfile)
                task.fallbackMavenFiles.from(fallbackMavenInputs)
                task.sourcesArchiveFile.set(sourcesArchiveFileProvider)
            }

            generateKotlMetadata.configure { task ->
                task.moduleCoordinates.set(coords)
                task.sourcesArchiveFile.set(sourcesArchiveFileProvider)
                task.metadataFile.set(project.layout.buildDirectory.file("kotl/metadata/${project.name}-$ver-kotl.yaml"))
            }

            buildKotlRp2040.configure { task ->
                task.moduleCoordinates.set(coords)
                task.mavenRepoUrls.set(mavenRepoUrls)
                task.offlineMode.set(isOffline)
                if (lockfile.isFile) task.gradleLockfile.set(lockfile)
                task.fallbackMavenFiles.from(fallbackMavenInputs)
                task.projectSourceDirectories.from(effectiveSources)
            }

            for ((_, checkTask) in checkTaskProviders) {
                checkTask.configure { task ->
                    task.moduleCoordinates.set(coords)
                    task.mavenRepoUrls.set(mavenRepoUrls)
                    task.offlineMode.set(isOffline)
                    if (lockfile.isFile) task.gradleLockfile.set(lockfile)
                    task.fallbackMavenFiles.from(fallbackMavenInputs)
                    task.projectSourceDirectories.from(effectiveSources)
                }
            }

            // Expose local project source directories lazily on kotlProjectSourcesElements (supporting generated sources)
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

            // Attach kotl.yaml sidecar selectively to matching Maven publications (avoiding multi-pub pollution)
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
                    for (pub in selectedPubs) {
                        pub.artifact(generateKotlMetadata.flatMap { it.metadataFile }) { art ->
                            art.classifier = "kotl"
                            art.extension = "yaml"
                            art.builtBy(generateKotlMetadata)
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
                    for ((_, tp) in checkTaskProviders) {
                        it.dependsOn(tp)
                    }
                }
            }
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
                attrs.attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
                attrs.attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category::class.java, Category.LIBRARY))
            }
            // Built-in Kotlin standard library APIs resolve to Kotl's own AllStdLibModules, never host classpath JARs
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib"))
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-common"))
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-jdk7"))
            cfg.exclude(mapOf("group" to "org.jetbrains.kotlin", "module" to "kotlin-stdlib-jdk8"))
            cfg.exclude(mapOf("group" to "org.jetbrains", "module" to "annotations"))
        }
    }

    private data class ArtifactViewsBundle(
        val graphProvider: Provider<ResolvedGraphSnapshot>,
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
            jvmSourcesView.files,
            genericSourcesView.files,
            projectSourcesView.files,
            sidecarView.files,
        )

        return ArtifactViewsBundle(
            graphProvider = graphProvider,
            jvmSourcesMapProvider = jvmSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it, jvmSourcesView.artifacts.failures)
            },
            genericSourcesMapProvider = genericSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it, genericSourcesView.artifacts.failures)
            },
            projectSourcesMapProvider = projectSourcesView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it, projectSourcesView.artifacts.failures)
            },
            sidecarMapProvider = sidecarView.artifacts.resolvedArtifacts.map {
                KotlSourceResolver.captureArtifactMap(it, sidecarView.artifacts.failures)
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
