package com.isycat.kotl.gradle

import com.isycat.kotl.sourceindex.ArchiveLimits
import com.isycat.kotl.sourceindex.BoundedZipReader
import com.isycat.kotl.sourceindex.IndexedModuleInput
import com.isycat.kotl.sourceindex.LocalIndexCache
import com.isycat.kotl.sourceindex.ManifestHashes
import com.isycat.kotl.sourceindex.MetricsCollector
import com.isycat.kotl.sourceindex.YamlLimits
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.artifacts.result.UnresolvedDependencyResult
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.Serializable
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipFile

/** Configuration-cache-safe snapshot of a single Gradle-selected component in the dependency graph. */
data class ResolvedComponentSnapshot(
    val id: String,
    val group: String,
    val name: String,
    val version: String,
    val isProject: Boolean,
    val projectPath: String?,
    val variantName: String,
    val attributes: Map<String, String>,
    val capabilities: List<String>,
    val dependencyIds: List<String>,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** Configuration-cache-safe record of a failed dependency resolution in Gradle's graph. */
data class UnresolvedDependencySnapshot(
    val requested: String,
    val failureMessage: String,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** Configuration-cache-safe snapshot of the entire Gradle-resolved dependency graph. */
data class ResolvedGraphSnapshot(
    val rootId: String,
    val components: List<ResolvedComponentSnapshot>,
    val unresolvedDependencies: List<UnresolvedDependencySnapshot>,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * Configuration-cache-safe map of component ID -> resolved artifact paths and non-missing failures
 * (keyed strictly by [ComponentIdentifier], never filename order).
 */
data class ResolvedArtifactMapSnapshot(
    val filesByComponentId: Map<String, List<String>>,
    val variantsByComponentId: Map<String, String>,
    val transportFailures: List<String> = emptyList(),
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** Resolved source artifact(s) + optional sidecar details for a single component. */
data class ResolvedComponentSources(
    val component: ResolvedComponentSnapshot,
    val sourceFiles: List<File>,
    val isDirectory: Boolean,
    val sourceResolutionMethod: String,
    val selectedVariant: String,
    val sidecarBytes: ByteArray?,
    val sidecarStatus: String,
    val missingReason: String?,
    val consideredAlternatives: List<String>,
) {
    val sourceFile: File? get() = sourceFiles.firstOrNull()
}

/**
 * Configuration-cache-safe dependency graph capture and hardened source/sidecar lookup utilities.
 *
 * Enforces:
 * - Strict coordinate validation (`^[A-Za-z0-9._-]+$`, no `.`/`..` traversal) and `file://` repo confinement.
 * - No HTTP redirects (`instanceFollowRedirects = false`), rejecting 3xx explicitly.
 * - Streaming byte ceilings on every HTTP download and local/GMM/sibling sidecar read.
 * - Atomic download caching strictly inside `cacheDir/downloads/...` (zero OS temp leaks, works `--offline`).
 * - Rejection of ambiguous multi-artifact ties on external components and non-missing view transport failures.
 * - Exact Gradle lockfile coordinate verification under `requireLockOrDigests`.
 */
object KotlSourceResolver {
    const val KOTL_PROJECT_SOURCES_DOCS_TYPE: String = "kotl-project-sources"
    const val KOTL_SOURCES_DOCS_TYPE: String = "kotl-sources"
    const val KOTL_MANIFEST_DOCS_TYPE: String = "kotl-manifest"
    const val KOTL_SOURCE_GRAPH_USAGE: String = "kotl-source-graph"

    private val SAFE_COORD_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
    private const val MAX_LOCKFILE_BYTES: Long = 8L * 1024L * 1024L

    private val BUILTIN_STDLIB_MODULES = setOf(
        "org.jetbrains.kotlin:kotlin-stdlib",
        "org.jetbrains.kotlin:kotlin-stdlib-common",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk7",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk8",
        "org.jetbrains:annotations",
    )

    fun componentKey(id: ComponentIdentifier): String = when (id) {
        is ModuleComponentIdentifier -> "${id.group}:${id.module}:${id.version}"
        is ProjectComponentIdentifier -> id.projectPath
        else -> id.displayName
    }

    fun isBuiltinStdlibCoordinate(group: String, name: String): Boolean =
        "$group:$name" in BUILTIN_STDLIB_MODULES

    /**
     * Strictly validates a Maven coordinate component (`group`, `artifact`, or `version`) against
     * path-traversal, URL-injection, and control-character attacks.
     */
    internal fun validateCoordinateComponent(value: String, label: String, isGroup: Boolean = false) {
        if (value.isEmpty() || value == "." || value == ".." || !SAFE_COORD_SEGMENT_REGEX.matches(value)) {
            throw GradleException("Invalid or unsafe Maven $label coordinate '$value'")
        }
        if (value.contains("..")) {
            throw GradleException("Unsafe '..' sequence in Maven $label coordinate '$value'")
        }
        if (isGroup) {
            if (value.startsWith(".") || value.endsWith(".")) {
                throw GradleException("Invalid leading/trailing '.' in Maven group coordinate '$value'")
            }
            for (seg in value.split('.')) {
                if (seg.isEmpty() || seg == "." || seg == "..") {
                    throw GradleException("Unsafe Maven group segment in '$value'")
                }
            }
        }
    }

    /**
     * Resolves a safe relative path inside a `file://` Maven repository root, verifying canonical
     * path confinement strictly within `repoRoot`.
     */
    internal fun resolveSafeFileRepoArtifact(
        repoUri: URI,
        group: String,
        artifact: String,
        version: String,
        classifier: String,
        extension: String,
    ): File {
        validateCoordinateComponent(group, "group", isGroup = true)
        validateCoordinateComponent(artifact, "artifact")
        validateCoordinateComponent(version, "version")
        validateCoordinateComponent(classifier, "classifier")
        validateCoordinateComponent(extension, "extension")

        val repoRoot = File(repoUri).canonicalFile
        val relPath = "${group.replace('.', '/')}/$artifact/$version/$artifact-$version-$classifier.$extension"
        val candidate = File(repoRoot, relPath).canonicalFile
        val rootPrefix = repoRoot.path.trimEnd(File.separatorChar) + File.separatorChar
        if (!candidate.path.startsWith(rootPrefix)) {
            throw GradleException(
                "Resolved Maven artifact path '${candidate.path}' escapes repository root '${repoRoot.path}'"
            )
        }
        return candidate
    }

    /**
     * Parses a `gradle.lockfile` and returns the exact set of locked `group:artifact:version` coordinates.
     * When [requiredConfiguration] is specified and the lockfile entry declares configuration names on the RHS,
     * only coordinates locked for [requiredConfiguration] (or `compileClasspath`/`runtimeClasspath` fallback
     * when legacy lockfiles omit `kotlResolvable`) are returned.
     */
    internal fun parseGradleLockfileCoordinates(
        lockfile: File,
        requiredConfiguration: String? = null,
    ): Set<String> {
        if (!lockfile.isFile) return emptySet()
        val bytes = readFileBounded(lockfile, MAX_LOCKFILE_BYTES, lockfile.name)
        val locked = LinkedHashSet<String>()
        for (rawLine in bytes.toString(Charsets.UTF_8).lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("empty=")) continue
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val coord = line.substring(0, eqIdx).trim()
            val configsRaw = line.substring(eqIdx + 1).trim()
            val parts = coord.split(':')
            if (parts.size == 3 && parts.all { it.isNotEmpty() }) {
                if (requiredConfiguration != null && configsRaw.isNotEmpty()) {
                    val configs = configsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    val acceptable = setOf(requiredConfiguration, "kotlResolvable", "compileClasspath", "runtimeClasspath")
                    if (configs.isNotEmpty() && configs.none { it in acceptable }) {
                        continue
                    }
                }
                locked += coord
            }
        }
        return locked
    }

    /** Computes candidate `file://` Maven source & sidecar files for `@InputFiles` tracking. */
    internal fun computeFileRepoFallbackInputs(
        graph: ResolvedGraphSnapshot,
        mavenRepoUrls: List<String>,
    ): List<File> {
        val out = ArrayList<File>()
        val fileRepoUris = mavenRepoUrls.mapNotNull { raw ->
            runCatching { URI(raw.trimEnd('/')) }.getOrNull()?.takeIf { it.scheme.equals("file", ignoreCase = true) }
        }
        if (fileRepoUris.isEmpty()) return out
        for (comp in graph.components) {
            if (comp.isProject || comp.id == graph.rootId) continue
            if (comp.group.isEmpty() || comp.name.isEmpty() || comp.version.isEmpty()) continue
            val safe = runCatching {
                validateCoordinateComponent(comp.group, "group", isGroup = true)
                validateCoordinateComponent(comp.name, "artifact")
                validateCoordinateComponent(comp.version, "version")
            }.isSuccess
            if (!safe) continue
            for (repoUri in fileRepoUris) {
                val src = resolveSafeFileRepoArtifact(repoUri, comp.group, comp.name, comp.version, "sources", "jar")
                if (src.isFile) out += src
                val sidecar = resolveSafeFileRepoArtifact(repoUri, comp.group, comp.name, comp.version, "kotl", "yaml")
                if (sidecar.isFile) out += sidecar
            }
        }
        return out.distinct().sortedBy { it.path }
    }

    /** Captures a plain [Serializable] snapshot from Gradle's [ResolvedComponentResult] root. */
    fun captureGraphSnapshot(root: ResolvedComponentResult): ResolvedGraphSnapshot {
        val visited = LinkedHashMap<String, ResolvedComponentSnapshot>()
        val unresolved = ArrayList<UnresolvedDependencySnapshot>()

        fun walk(comp: ResolvedComponentResult, isRoot: Boolean) {
            val key = componentKey(comp.id)
            if (key in visited) return
            val mv = comp.moduleVersion
            val group = mv?.group.orEmpty()
            val name = mv?.name.orEmpty()
            val version = mv?.version.orEmpty()
            if (!isRoot && comp.id is ModuleComponentIdentifier && isBuiltinStdlibCoordinate(group, name)) {
                return
            }

            val depIds = LinkedHashSet<String>()
            val resolvedChildren = ArrayList<ResolvedComponentResult>()
            for (dep in comp.dependencies) {
                when (dep) {
                    is ResolvedDependencyResult -> {
                        val selected = dep.selected
                        val selMv = selected.moduleVersion
                        if (selected.id is ModuleComponentIdentifier &&
                            selMv != null &&
                            isBuiltinStdlibCoordinate(selMv.group, selMv.name)
                        ) {
                            continue
                        }
                        val selKey = componentKey(selected.id)
                        if (selKey != key) {
                            depIds += selKey
                            resolvedChildren += selected
                        }
                    }
                    is UnresolvedDependencyResult -> {
                        unresolved += UnresolvedDependencySnapshot(
                            requested = dep.attempted.displayName,
                            failureMessage = dep.failure.message ?: dep.failure.toString(),
                        )
                    }
                }
            }

            val primaryVariant = comp.variants.firstOrNull()
            val attrs = LinkedHashMap<String, String>()
            primaryVariant?.attributes?.keySet()?.sortedBy { it.name }?.forEach { attrKey ->
                attrs[attrKey.name] = primaryVariant.attributes.getAttribute(attrKey)?.toString().orEmpty()
            }
            val caps = primaryVariant?.capabilities
                ?.map { "${it.group}:${it.name}:${it.version}" }
                ?.sorted()
                .orEmpty()

            val projId = comp.id as? ProjectComponentIdentifier
            visited[key] = ResolvedComponentSnapshot(
                id = key,
                group = group,
                name = name,
                version = version,
                isProject = projId != null,
                projectPath = projId?.projectPath,
                variantName = primaryVariant?.displayName ?: "default",
                attributes = attrs,
                capabilities = caps,
                dependencyIds = depIds.toList(),
            )
            for (child in resolvedChildren) {
                walk(child, isRoot = false)
            }
        }

        walk(root, isRoot = true)
        return ResolvedGraphSnapshot(
            rootId = componentKey(root.id),
            components = visited.values.toList(),
            unresolvedDependencies = unresolved,
        )
    }

    /** Captures resolved artifacts strictly keyed by [ComponentIdentifier] and surfaces transport/verification errors. */
    fun captureArtifactMap(
        artifacts: Set<ResolvedArtifactResult>,
        failures: Collection<Throwable> = emptyList(),
    ): ResolvedArtifactMapSnapshot {
        val byComp = LinkedHashMap<String, MutableList<String>>()
        val variantByComp = LinkedHashMap<String, String>()
        for (art in artifacts) {
            val key = componentKey(art.id.componentIdentifier)
            byComp.getOrPut(key) { ArrayList() }.add(art.file.absolutePath)
            variantByComp.putIfAbsent(key, art.variant.displayName)
        }
        val transportErrors = failures
            .filter { !isBenignMissingVariantOrArtifact(it) }
            .map { it.message ?: it.toString() }
            .distinct()
        return ResolvedArtifactMapSnapshot(
            filesByComponentId = byComp.mapValues { it.value.distinct().sorted() },
            variantsByComponentId = variantByComp,
            transportFailures = transportErrors,
        )
    }

    private fun isBenignMissingVariantOrArtifact(failure: Throwable): Boolean {
        var cur: Throwable? = failure
        while (cur != null) {
            val cls = cur::class.java.simpleName
            val msg = cur.message.orEmpty()
            if (cls.contains("NotFound", ignoreCase = true) ||
                cls.contains("NoMatchingVariant", ignoreCase = true) ||
                cls.contains("VariantSelection", ignoreCase = true) ||
                (cls.contains("ArtifactResolveException", ignoreCase = true) && msg.contains("Could not find", ignoreCase = true)) ||
                msg.contains("No variants of", ignoreCase = true) ||
                msg.contains("No variants exist", ignoreCase = true) ||
                msg.contains("No matching variant", ignoreCase = true) ||
                msg.contains("Unable to find a variant", ignoreCase = true) ||
                msg.contains("Could not find", ignoreCase = true)
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    /**
     * Resolves concrete source artifacts and optional `kotl.yaml` sidecars for every non-root
     * component in [graph], enforcing digest pinning, lockfile coordinate membership, and strict bounds.
     */
    fun resolveAndIndexDependencies(
        graph: ResolvedGraphSnapshot,
        jvmSourcesMap: ResolvedArtifactMapSnapshot,
        genericSourcesMap: ResolvedArtifactMapSnapshot,
        projectSourcesMap: ResolvedArtifactMapSnapshot,
        sidecarViewMap: ResolvedArtifactMapSnapshot,
        mavenRepoUrls: List<String>,
        offlineMode: Boolean,
        trustedArchiveDigests: Map<String, String>,
        requireLockOrDigests: Boolean,
        lockedCoordinates: Set<String>,
        archiveLimits: ArchiveLimits,
        cacheDir: File,
        cache: LocalIndexCache,
        metrics: MetricsCollector,
        kotlSourcesMap: ResolvedArtifactMapSnapshot = ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
        kmpCommonSourcesMap: ResolvedArtifactMapSnapshot = ResolvedArtifactMapSnapshot(emptyMap(), emptyMap()),
        localSubstitutions: Map<String, String> = emptyMap(),
        gradleVerificationEnabled: Boolean = false,
    ): Pair<List<IndexedModuleInput>, List<ResolvedComponentSources>> {
        if (graph.unresolvedDependencies.isNotEmpty()) {
            val detail = graph.unresolvedDependencies.joinToString("; ") { "${it.requested}: ${it.failureMessage}" }
            throw GradleException("Kotl dependency resolution failed: $detail")
        }
        val viewErrors = kotlSourcesMap.transportFailures +
            kmpCommonSourcesMap.transportFailures +
            jvmSourcesMap.transportFailures +
            genericSourcesMap.transportFailures +
            projectSourcesMap.transportFailures +
            sidecarViewMap.transportFailures
        if (viewErrors.isNotEmpty()) {
            throw GradleException("Kotl artifact view transport/verification failure: ${viewErrors.distinct().joinToString("; ")}")
        }

        val indexedModules = ArrayList<IndexedModuleInput>()
        val provenanceRecords = ArrayList<ResolvedComponentSources>()
        val matchedSubstitutionKeys = HashSet<String>()

        for (comp in graph.components) {
            if (comp.id == graph.rootId) continue

            val subMatch = if (!comp.isProject) resolveLocalSubstitutionDir(comp, localSubstitutions) else null
            if (subMatch != null) {
                matchedSubstitutionKeys += subMatch.first
            }
            if (!comp.isProject && subMatch == null && requireLockOrDigests && comp.id !in lockedCoordinates && comp.id !in trustedArchiveDigests) {
                throw GradleException(
                    "Kotl source verification policy requires either a gradle.lockfile locking '${comp.id}' or " +
                        "an explicit trustedArchiveDigests entry for '${comp.id}'"
                )
            }

            val resolved = locateComponentSource(
                comp = comp,
                kotlSourcesMap = kotlSourcesMap,
                kmpCommonSourcesMap = kmpCommonSourcesMap,
                jvmSourcesMap = jvmSourcesMap,
                genericSourcesMap = genericSourcesMap,
                projectSourcesMap = projectSourcesMap,
                sidecarViewMap = sidecarViewMap,
                mavenRepoUrls = mavenRepoUrls,
                offlineMode = offlineMode,
                archiveLimits = archiveLimits,
                cacheDir = cacheDir,
                localSubstitutions = localSubstitutions,
                trustedArchiveDigests = trustedArchiveDigests,
                gradleVerificationEnabled = gradleVerificationEnabled,
            )
            provenanceRecords += resolved

            if (resolved.sourceFiles.isEmpty()) {
                indexedModules += IndexedModuleInput(
                    moduleId = comp.id,
                    variant = resolved.selectedVariant,
                    archiveSha256 = "0".repeat(64),
                    sourceSets = emptyList(),
                    selectionReason = resolved.sourceResolutionMethod,
                    dependencies = comp.dependencyIds,
                    files = emptyList(),
                    scannedFiles = emptyList(),
                    optionalManifestBytes = resolved.sidecarBytes,
                    missingSourceReason = resolved.missingReason ?: "No Kotlin source artifact available",
                    hasClassFilesOnly = true,
                    consideredAlternatives = resolved.consideredAlternatives,
                )
                continue
            }

            val indexed = if (resolved.isDirectory) {
                TaskSourceLoader.loadLocalModule(
                    moduleId = comp.id,
                    variant = resolved.selectedVariant,
                    sourceRoots = resolved.sourceFiles.toSet(),
                    dependencies = comp.dependencyIds,
                    limits = archiveLimits,
                    cache = cache,
                    metrics = metrics,
                ).copy(
                    optionalManifestBytes = resolved.sidecarBytes,
                    consideredAlternatives = resolved.consideredAlternatives,
                )
            } else {
                // Disable file-stat shortcut whenever a consumer-pinned digest requires live SHA-256 verification
                val pinnedDigestExists = comp.id in trustedArchiveDigests
                cache.indexZipArchive(
                    moduleId = comp.id,
                    variant = resolved.selectedVariant,
                    archiveFile = resolved.sourceFiles.single(),
                    dependencies = comp.dependencyIds,
                    limits = archiveLimits,
                    optionalManifestBytes = resolved.sidecarBytes,
                    consideredAlternatives = resolved.consideredAlternatives,
                    trustFileStat = !pinnedDigestExists,
                    metrics = metrics,
                )
            }

            // Enforce consumer-pinned trusted archive digest (NEVER downgraded!)
            val expectedDigest = trustedArchiveDigests[comp.id]
            if (expectedDigest != null && indexed.archiveSha256 != expectedDigest.lowercase()) {
                throw GradleException(
                    "Trusted archive SHA-256 mismatch for '${comp.id}': " +
                        "expected '${expectedDigest.lowercase()}', actual '${indexed.archiveSha256}' " +
                        "(integrity violation — refusing silent fallback)"
                )
            }

            val finalIndexed = if (indexed.files.isEmpty()) {
                indexed.copy(
                    missingSourceReason = when {
                        indexed.hasJavaFiles -> "Source archive contains Java (.java) sources and no Kotlin (.kt) sources"
                        indexed.hasClassFilesOnly -> "Source archive contains compiled .class files and no .kt sources (binary execution forbidden)"
                        else -> "Source archive contains no .kt source files"
                    },
                )
            } else {
                indexed
            }

            indexedModules += finalIndexed
        }

        // M1: Fail closed if a configured consumer local substitution matched no external dependency (catches typos!)
        if (localSubstitutions.isNotEmpty()) {
            val unmatched = localSubstitutions.keys.filter { it !in matchedSubstitutionKeys }.sorted()
            if (unmatched.isNotEmpty()) {
                throw GradleException(
                    "Configured Kotl local substitution(s) did not match any resolved external dependency: " +
                        unmatched.joinToString(", ")
                )
            }
        }

        return indexedModules to provenanceRecords
    }

    private fun selectSingleExternalFile(
        paths: List<String>,
        componentId: String,
        kind: String,
    ): File? {
        val existing = paths.map { File(it) }.filter { it.isFile }.distinctBy { it.canonicalPath }
        if (existing.size > 1) {
            throw GradleException(
                "Ambiguous multiple $kind artifacts resolved for '$componentId': " +
                    existing.joinToString(", ") { it.name }
            )
        }
        return existing.singleOrNull()
    }

    private fun resolveLocalSubstitutionDir(
        comp: ResolvedComponentSnapshot,
        localSubstitutions: Map<String, String>,
    ): Pair<String, File>? {
        if (localSubstitutions.isEmpty()) return null
        val gaKey = "${comp.group}:${comp.name}"
        val matchedKey = when {
            comp.id in localSubstitutions -> comp.id
            gaKey in localSubstitutions -> gaKey
            else -> return null
        }
        val path = localSubstitutions.getValue(matchedKey)
        val dir = File(path)
        val nioPath = dir.toPath()
        if (!Files.isDirectory(nioPath, LinkOption.NOFOLLOW_LINKS)) {
            throw GradleException(
                "Configured Kotl local substitution for '${comp.id}' points to missing, symlink, or non-directory path '$path'"
            )
        }
        return matchedKey to dir.canonicalFile
    }

    /**
     * Zero-decompression Central Directory scan classifying whether a ZIP archive provides
     * `kotlMain` or KMP `commonMain`/`kotlin-project-structure-metadata.json` (M2: never unpacks
     * entry payloads during variant selection, preserving warm-build zero-decompression guarantees).
     */
    private fun peekZipVariantClassification(
        file: File,
        variantLabel: String?,
        archiveLimits: ArchiveLimits,
    ): Pair<Boolean, String> {
        val normVar = normalizeVariantLabel(variantLabel)
        if (normVar == "kotl-sources" || normVar == "common-sources") {
            return true to normVar
        }
        if (file.length() > archiveLimits.maxCompressedBytes) {
            return false to normVar
        }
        var hasKotlMain = false
        var hasCommonOrMeta = false
        var count = 0
        try {
            ZipFile(file).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    if (++count > archiveLimits.maxEntryCount) break
                    val name = entries.nextElement().name
                    if (name == "META-INF/kotlin-project-structure-metadata.json" ||
                        name.startsWith("commonMain/") ||
                        name.startsWith("src/commonMain/")
                    ) {
                        hasCommonOrMeta = true
                    } else if (name.startsWith("kotlMain/") || name.startsWith("src/kotlMain/")) {
                        hasKotlMain = true
                    }
                    if (hasKotlMain) break
                }
            }
        } catch (_: Exception) {
            // Corrupt ZIPs will fail closed immediately when cache.indexZipArchive runs BoundedZipReader
            return false to normVar
        }
        return when {
            hasKotlMain -> true to "kotl-sources"
            hasCommonOrMeta -> true to "common-sources"
            else -> false to normVar
        }
    }

    /**
     * Selects a single archive from [paths], resolving multi-archive KMP views deterministically
     * when one archive uniquely supplies `kotlMain` or KMP `commonMain`/structure metadata, while
     * rejecting genuine ambiguous ties fail-closed.
     */
    private fun selectPreferredGenericSource(
        paths: List<String>,
        componentId: String,
        variantLabel: String?,
        archiveLimits: ArchiveLimits,
        alternatives: MutableList<String>,
    ): Pair<File, String>? {
        val existing = paths.map { File(it) }.filter { it.isFile }.distinctBy { it.canonicalPath }
        if (existing.isEmpty()) return null
        if (existing.size == 1) {
            val single = existing.single()
            val (isKmp, normVar) = peekZipVariantClassification(single, variantLabel, archiveLimits)
            return single to if (isKmp) normVar else normalizeVariantLabel(variantLabel)
        }

        val kotlMatches = ArrayList<File>()
        val commonMatches = ArrayList<File>()
        for (f in existing) {
            val probe = BoundedZipReader.readZipFile(f, archiveLimits)
            when {
                "kotlMain" in probe.sourceSets -> kotlMatches += f
                probe.hasKmpStructureMetadata || "commonMain" in probe.sourceSets -> commonMatches += f
            }
        }
        if (kotlMatches.size == 1) {
            val chosen = kotlMatches.single()
            existing.filter { it != chosen }.forEach { alternatives += "generic-sources-skipped:${it.name}" }
            return chosen to "kotl-sources"
        }
        if (kotlMatches.isEmpty() && commonMatches.size == 1) {
            val chosen = commonMatches.single()
            existing.filter { it != chosen }.forEach { alternatives += "generic-sources-skipped:${it.name}" }
            return chosen to "common-sources"
        }
        throw GradleException(
            "Ambiguous multiple sources artifacts resolved for '$componentId': " +
                existing.joinToString(", ") { it.name }
        )
    }

    private fun locateComponentSource(
        comp: ResolvedComponentSnapshot,
        kotlSourcesMap: ResolvedArtifactMapSnapshot,
        kmpCommonSourcesMap: ResolvedArtifactMapSnapshot,
        jvmSourcesMap: ResolvedArtifactMapSnapshot,
        genericSourcesMap: ResolvedArtifactMapSnapshot,
        projectSourcesMap: ResolvedArtifactMapSnapshot,
        sidecarViewMap: ResolvedArtifactMapSnapshot,
        mavenRepoUrls: List<String>,
        offlineMode: Boolean,
        archiveLimits: ArchiveLimits,
        cacheDir: File,
        localSubstitutions: Map<String, String>,
        trustedArchiveDigests: Map<String, String>,
        gradleVerificationEnabled: Boolean,
    ): ResolvedComponentSources {
        val alternatives = ArrayList<String>()

        // 0. Consumer-pinned local directory substitution (explicitly recorded in provenance)
        if (!comp.isProject) {
            val subMatch = resolveLocalSubstitutionDir(comp, localSubstitutions)
            if (subMatch != null) {
                alternatives += "external-coordinate-overridden:${comp.id}"
                return ResolvedComponentSources(
                    component = comp,
                    sourceFiles = listOf(subMatch.second),
                    isDirectory = true,
                    sourceResolutionMethod = "consumer-local-substitution",
                    selectedVariant = "local-substitution",
                    sidecarBytes = null,
                    sidecarStatus = "not-applicable-local-substitution",
                    missingReason = null,
                    consideredAlternatives = alternatives,
                )
            }
        }

        // 1. Local project dependency (supports multiple Kotlin source directories!)
        if (comp.isProject) {
            val projDirs = projectSourcesMap.filesByComponentId[comp.id].orEmpty()
                .map { File(it) }
                .filter { it.isDirectory }
                .distinctBy { it.canonicalPath }
            if (projDirs.isNotEmpty()) {
                return ResolvedComponentSources(
                    component = comp,
                    sourceFiles = projDirs,
                    isDirectory = true,
                    sourceResolutionMethod = "local-project-kotl-sources-variant",
                    selectedVariant = projectSourcesMap.variantsByComponentId[comp.id] ?: "kotlProjectSourcesElements",
                    sidecarBytes = null,
                    sidecarStatus = "not-applicable-local-project",
                    missingReason = null,
                    consideredAlternatives = alternatives,
                )
            }
            val projJar = selectSingleExternalFile(kotlSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "local-project kotl sources")
                ?: selectSingleExternalFile(kmpCommonSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "local-project KMP common sources")
                ?: selectSingleExternalFile(genericSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "local-project sources")
                ?: selectSingleExternalFile(jvmSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "local-project sources")
            if (projJar != null) {
                return ResolvedComponentSources(
                    component = comp,
                    sourceFiles = listOf(projJar),
                    isDirectory = false,
                    sourceResolutionMethod = "local-project-sources-jar",
                    selectedVariant = kotlSourcesMap.variantsByComponentId[comp.id]
                        ?: kmpCommonSourcesMap.variantsByComponentId[comp.id]
                        ?: genericSourcesMap.variantsByComponentId[comp.id]
                        ?: jvmSourcesMap.variantsByComponentId[comp.id]
                        ?: "sourcesElements",
                    sidecarBytes = null,
                    sidecarStatus = "not-applicable-local-project",
                    missingReason = null,
                    consideredAlternatives = alternatives,
                )
            }
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = emptyList(),
                isDirectory = false,
                sourceResolutionMethod = "local-project-missing-sources",
                selectedVariant = comp.variantName,
                sidecarBytes = null,
                sidecarStatus = "absent",
                missingReason = "Local project '${comp.id}' exposes neither kotlProjectSourcesElements nor sourcesElements",
                consideredAlternatives = alternatives,
            )
        }

        // Validate external coordinates strictly before any path construction or lookup
        validateCoordinateComponent(comp.group, "group", isGroup = true)
        validateCoordinateComponent(comp.name, "artifact")
        validateCoordinateComponent(comp.version, "version")

        val allowRawMavenFallback = !gradleVerificationEnabled || comp.id in trustedArchiveDigests

        // 2. Explicit Kotl source variant (DocsType = kotl-sources) — highest external priority (Source Deps §1.3)
        val explicitKotlSrc = selectSingleExternalFile(kotlSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "Kotl sources")
        if (explicitKotlSrc != null) {
            val (sidecarBytes, sidecarStatus) = locateOptionalSidecar(comp, sidecarViewMap, mavenRepoUrls, offlineMode, explicitKotlSrc, cacheDir, allowRawMavenFallback)
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = listOf(explicitKotlSrc),
                isDirectory = false,
                sourceResolutionMethod = "gradle-artifact-view-kotl-sources",
                selectedVariant = "kotl-sources",
                sidecarBytes = sidecarBytes,
                sidecarStatus = sidecarStatus,
                missingReason = null,
                consideredAlternatives = alternatives,
            )
        }
        alternatives += "gradle-artifact-view-kotl-sources:absent"

        // 3a. Dedicated KMP metadata/common sources view (DocsType.SOURCES + Usage = kotlin-metadata) —
        // avoids AmbiguousVariantSelectionException on real multi-target KMP publications (H1)!
        val kmpCommonSrc = selectSingleExternalFile(kmpCommonSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "KMP common sources")
        if (kmpCommonSrc != null) {
            if (jvmSourcesMap.filesByComponentId[comp.id].orEmpty().isNotEmpty()) {
                alternatives += "gradle-artifact-view-jvm-sources:deprioritized-for-kmp-common"
            }
            val (sidecarBytes, sidecarStatus) = locateOptionalSidecar(comp, sidecarViewMap, mavenRepoUrls, offlineMode, kmpCommonSrc, cacheDir, allowRawMavenFallback)
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = listOf(kmpCommonSrc),
                isDirectory = false,
                sourceResolutionMethod = "gradle-artifact-view-kmp-common-sources",
                selectedVariant = "common-sources",
                sidecarBytes = sidecarBytes,
                sidecarStatus = sidecarStatus,
                missingReason = null,
                consideredAlternatives = alternatives,
            )
        }

        // 3b. Generic DocsType.SOURCES view when archive provides kotlMain or KMP commonMain/structure metadata
        val genericPicked = selectPreferredGenericSource(
            paths = genericSourcesMap.filesByComponentId[comp.id].orEmpty(),
            componentId = comp.id,
            variantLabel = genericSourcesMap.variantsByComponentId[comp.id],
            archiveLimits = archiveLimits,
            alternatives = alternatives,
        )
        if (genericPicked != null && (genericPicked.second == "kotl-sources" || genericPicked.second == "common-sources")) {
            val (srcFile, normVariant) = genericPicked
            if (jvmSourcesMap.filesByComponentId[comp.id].orEmpty().isNotEmpty()) {
                alternatives += "gradle-artifact-view-jvm-sources:deprioritized-for-kmp-common"
            }
            val (sidecarBytes, sidecarStatus) = locateOptionalSidecar(comp, sidecarViewMap, mavenRepoUrls, offlineMode, srcFile, cacheDir, allowRawMavenFallback)
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = listOf(srcFile),
                isDirectory = false,
                sourceResolutionMethod = "gradle-artifact-view-kmp-common-sources",
                selectedVariant = normVariant,
                sidecarBytes = sidecarBytes,
                sidecarStatus = sidecarStatus,
                missingReason = null,
                consideredAlternatives = alternatives,
            )
        }

        // 4. Ordinary Kotlin/JVM DocsType.SOURCES variant (withVariantReselection)
        val jvmSrc = selectSingleExternalFile(jvmSourcesMap.filesByComponentId[comp.id].orEmpty(), comp.id, "JVM sources")
        if (jvmSrc != null) {
            val (_, jvmNormVar) = peekZipVariantClassification(jvmSrc, jvmSourcesMap.variantsByComponentId[comp.id], archiveLimits)
            val (sidecarBytes, sidecarStatus) = locateOptionalSidecar(comp, sidecarViewMap, mavenRepoUrls, offlineMode, jvmSrc, cacheDir, allowRawMavenFallback)
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = listOf(jvmSrc),
                isDirectory = false,
                sourceResolutionMethod = "gradle-artifact-view-sources",
                selectedVariant = jvmNormVar,
                sidecarBytes = sidecarBytes,
                sidecarStatus = sidecarStatus,
                missingReason = null,
                consideredAlternatives = alternatives,
            )
        }
        alternatives += "gradle-artifact-view-jvm-sources:absent"

        // 4b. Non-KMP generic DocsType.SOURCES artifact (when JVM usage variant was absent)
        if (genericPicked != null) {
            val (srcFile, normVariant) = genericPicked
            val (sidecarBytes, sidecarStatus) = locateOptionalSidecar(comp, sidecarViewMap, mavenRepoUrls, offlineMode, srcFile, cacheDir, allowRawMavenFallback)
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = listOf(srcFile),
                isDirectory = false,
                sourceResolutionMethod = "gradle-artifact-view-generic-sources",
                selectedVariant = normVariant,
                sidecarBytes = sidecarBytes,
                sidecarStatus = sidecarStatus,
                missingReason = null,
                consideredAlternatives = alternatives,
            )
        }
        alternatives += "gradle-artifact-view-generic-sources:absent"

        // 5. Explicit non-transitive Maven `sources` classifier fallback pinned to exact selected group:name:version.
        // C4: Never bypass Gradle verification-metadata.xml via raw HTTP/file fetch unless pinned in trustedArchiveDigests!
        if (!allowRawMavenFallback) {
            throw GradleException(
                "Gradle dependency verification (gradle/verification-metadata.xml) is enabled, and no verified sources " +
                    "variant was resolved by Gradle for '${comp.id}'. Refusing raw Maven fallback without an explicit " +
                    "kotl.sourceVerification.trustDigest(\"${comp.id}\", \"<sha256>\") pin."
            )
        }
        val fallbackSources = fetchPinnedMavenArtifact(
            group = comp.group,
            artifact = comp.name,
            version = comp.version,
            classifier = "sources",
            extension = "jar",
            mavenRepoUrls = mavenRepoUrls,
            offlineMode = offlineMode,
            optional = false,
            maxBytes = archiveLimits.maxCompressedBytes,
            cacheDir = cacheDir,
        )
        val (sidecarBytes, sidecarStatus) = locateOptionalSidecar(comp, sidecarViewMap, mavenRepoUrls, offlineMode, fallbackSources, cacheDir, allowRawMavenFallback)
        if (fallbackSources != null) {
            val (_, fallbackVariant) = peekZipVariantClassification(fallbackSources, "jvm-sources", archiveLimits)
            return ResolvedComponentSources(
                component = comp,
                sourceFiles = listOf(fallbackSources),
                isDirectory = false,
                sourceResolutionMethod = "maven-classifier-sources-fallback",
                selectedVariant = fallbackVariant,
                sidecarBytes = sidecarBytes,
                sidecarStatus = sidecarStatus,
                missingReason = null,
                consideredAlternatives = alternatives,
            )
        }
        alternatives += "maven-classifier-sources-fallback:absent"

        return ResolvedComponentSources(
            component = comp,
            sourceFiles = emptyList(),
            isDirectory = false,
            sourceResolutionMethod = "missing-source",
            selectedVariant = comp.variantName,
            sidecarBytes = sidecarBytes,
            sidecarStatus = sidecarStatus,
            missingReason = "No sources variant or Maven '-sources.jar' found for exact selected version '${comp.id}'",
            consideredAlternatives = alternatives,
        )
    }

    private fun locateOptionalSidecar(
        comp: ResolvedComponentSnapshot,
        sidecarViewMap: ResolvedArtifactMapSnapshot,
        mavenRepoUrls: List<String>,
        offlineMode: Boolean,
        resolvedSourcesFile: File?,
        cacheDir: File,
        allowRawMavenFallback: Boolean,
    ): Pair<ByteArray?, String> {
        val sidecarLimit = YamlLimits.DEFAULT.maxBytes.toLong()
        val gmmSidecar = selectSingleExternalFile(sidecarViewMap.filesByComponentId[comp.id].orEmpty(), comp.id, "Kotl manifest sidecar")
        if (gmmSidecar != null) {
            return readFileBounded(gmmSidecar, sidecarLimit, gmmSidecar.name) to "gmm-kotl-manifest-variant"
        }
        if (!allowRawMavenFallback) {
            return null to "optional-sidecar-skipped-under-gradle-verification"
        }
        val mavenSidecar = fetchPinnedMavenArtifact(
            group = comp.group,
            artifact = comp.name,
            version = comp.version,
            classifier = "kotl",
            extension = "yaml",
            mavenRepoUrls = mavenRepoUrls,
            offlineMode = offlineMode,
            optional = true,
            maxBytes = sidecarLimit,
            cacheDir = cacheDir,
        )
        if (mavenSidecar != null) {
            return readFileBounded(mavenSidecar, sidecarLimit, mavenSidecar.name) to "maven-classifier-kotl-yaml"
        }
        // Fallback for settings-level file-backed Maven repos: check exact sibling `<artifact>-<version>-kotl.yaml`
        val sibling = resolvedSourcesFile?.parentFile?.let { File(it, "${comp.name}-${comp.version}-kotl.yaml") }
        if (sibling != null && sibling.isFile) {
            return readFileBounded(sibling, sidecarLimit, sibling.name) to "maven-sibling-kotl-yaml"
        }
        return null to "optional-sidecar-absent"
    }

    /**
     * Explicit, non-transitive pinned coordinate lookup `<groupPath>/<artifact>/<version>/<artifact>-<version>-<classifier>.<ext>`
     * against configured Maven repositories.
     *
     * - Strictly validates coordinates & confines `file://` lookups inside the repo root.
     * - Disables HTTP redirects (`instanceFollowRedirects = false`) and rejects 3xx responses.
     * - Enforces streaming byte limit [maxBytes] during download.
     * - Persists HTTP downloads atomically inside `cacheDir/downloads/...` (zero OS temp leaks, supports `--offline`).
     */
    internal fun fetchPinnedMavenArtifact(
        group: String,
        artifact: String,
        version: String,
        classifier: String,
        extension: String,
        mavenRepoUrls: List<String>,
        offlineMode: Boolean,
        optional: Boolean,
        maxBytes: Long,
        cacheDir: File,
    ): File? {
        validateCoordinateComponent(group, "group", isGroup = true)
        validateCoordinateComponent(artifact, "artifact")
        validateCoordinateComponent(version, "version")
        validateCoordinateComponent(classifier, "classifier")
        validateCoordinateComponent(extension, "extension")

        val relPath = "${group.replace('.', '/')}/$artifact/$version/$artifact-$version-$classifier.$extension"
        val downloadsRoot = File(cacheDir, "downloads")

        for (repoUrl in mavenRepoUrls) {
            val base = repoUrl.trimEnd('/')
            val repoUri = runCatching { URI(base) }.getOrNull() ?: continue
            when (repoUri.scheme?.lowercase()) {
                "file" -> {
                    val file = resolveSafeFileRepoArtifact(repoUri, group, artifact, version, classifier, extension)
                    if (file.isFile) {
                        if (file.length() > maxBytes) {
                            throw GradleException(
                                "Maven artifact '${file.name}' size ${file.length()} bytes exceeds limit $maxBytes"
                            )
                        }
                        return file
                    }
                }
                "http", "https" -> {
                    val cacheKey = ManifestHashes.sha256Hex("$base|$group|$artifact|$version|$classifier|$extension")
                    val cachedFile = File(File(downloadsRoot, cacheKey), "$artifact-$version-$classifier.$extension")
                    if (cachedFile.isFile) {
                        if (cachedFile.length() > maxBytes) {
                            throw GradleException(
                                "Cached artifact '${cachedFile.name}' size ${cachedFile.length()} bytes exceeds limit $maxBytes"
                            )
                        }
                        return cachedFile
                    }
                    if (offlineMode) continue

                    val artifactUri = URI("$base/$relPath")
                    val conn = (artifactUri.toURL().openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        connectTimeout = 5_000
                        readTimeout = 10_000
                    }
                    try {
                        val status = conn.responseCode
                        when {
                            status == 200 -> {
                                val contentLen = conn.contentLengthLong
                                if (contentLen > maxBytes) {
                                    throw GradleException(
                                        "Remote artifact '$group:$artifact:$version:$classifier@$extension' " +
                                            "Content-Length $contentLen exceeds limit $maxBytes"
                                    )
                                }
                                val bytes = readStreamBounded(
                                    conn.inputStream,
                                    maxBytes,
                                    "$group:$artifact:$version:$classifier@$extension",
                                )
                                LocalIndexCache.writeBytesAtomically(cachedFile, bytes)
                                return cachedFile
                            }
                            status == 404 -> {
                                // Explicitly absent in this repository; try next repo
                            }
                            status in 300..399 -> {
                                throw GradleException(
                                    "HTTP redirect (status $status) is forbidden while fetching " +
                                        "'$group:$artifact:$version:$classifier@$extension' from '$base'"
                                )
                            }
                            else -> {
                                throw GradleException(
                                    "Repository failure (HTTP $status) while fetching " +
                                        "${if (optional) "optional" else "required"} artifact '$group:$artifact:$version:$classifier@$extension' from '$base'"
                                )
                            }
                        }
                    } catch (_: FileNotFoundException) {
                        // Absent
                    } catch (e: GradleException) {
                        throw e
                    } catch (e: Exception) {
                        throw GradleException(
                            "Repository I/O failure while fetching '$group:$artifact:$version:$classifier@$extension' from '$base': ${e.message}",
                            e,
                        )
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        }
        return null
    }

    internal fun readFileBounded(file: File, maxBytes: Long, label: String): ByteArray {
        val len = file.length()
        if (len > maxBytes) {
            throw GradleException("File '$label' size $len bytes exceeds limit $maxBytes")
        }
        return readStreamBounded(file.inputStream(), maxBytes, label)
    }

    internal fun readStreamBounded(stream: InputStream, maxBytes: Long, label: String): ByteArray {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw GradleException("Input '$label' exceeds maximum allowed size of $maxBytes bytes")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    internal fun normalizeVariantLabel(gradleVariant: String?): String {
        if (gradleVariant.isNullOrBlank()) return "jvm-sources"
        val lower = gradleVariant.lowercase()
        return when {
            "kotl" in lower && "source" in lower -> "kotl-sources"
            ("common" in lower || "metadata" in lower) && "source" in lower -> "common-sources"
            gradleVariant.equals("sourcesElements", ignoreCase = true) ||
                ("jvm" in lower && "source" in lower) -> "jvm-sources"
            else -> gradleVariant
        }
    }
}
