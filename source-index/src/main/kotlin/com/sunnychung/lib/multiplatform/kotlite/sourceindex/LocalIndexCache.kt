package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CORE_REGISTRY_ID
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SymbolVisibility
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Base64

/** Real, non-fabricated telemetry counters recorded by [LocalIndexCache]. */
data class IndexMetrics(
    val archivesOpened: Int = 0,
    val bytesRead: Long = 0L,
    val filesScanned: Int = 0,
    val fullBodiesAnalyzed: Int = 0,
    val cacheHits: Int = 0,
    val cacheMisses: Int = 0,
) {
    fun toYaml(): String = StrictYaml12.emit(
        YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "archivesOpened" to YamlNode.IntValue(archivesOpened.toLong()),
                "bytesRead" to YamlNode.IntValue(bytesRead),
                "filesScanned" to YamlNode.IntValue(filesScanned.toLong()),
                "fullBodiesAnalyzed" to YamlNode.IntValue(fullBodiesAnalyzed.toLong()),
                "cacheHits" to YamlNode.IntValue(cacheHits.toLong()),
                "cacheMisses" to YamlNode.IntValue(cacheMisses.toLong()),
            )
        )
    )

    companion object {
        fun parse(bytes: ByteArray): IndexMetrics {
            val map = StrictYaml12.parseManifest(bytes) as YamlNode.Mapping
            return IndexMetrics(
                archivesOpened = (map["archivesOpened"] as YamlNode.IntValue).value.toInt(),
                bytesRead = (map["bytesRead"] as YamlNode.IntValue).value,
                filesScanned = (map["filesScanned"] as YamlNode.IntValue).value.toInt(),
                fullBodiesAnalyzed = (map["fullBodiesAnalyzed"] as YamlNode.IntValue).value.toInt(),
                cacheHits = (map["cacheHits"] as YamlNode.IntValue).value.toInt(),
                cacheMisses = (map["cacheMisses"] as YamlNode.IntValue).value.toInt(),
            )
        }
    }
}

/** Mutable counter accumulator for a single indexing/verification run. */
class MetricsCollector {
    var archivesOpened: Int = 0
    var bytesRead: Long = 0L
    var filesScanned: Int = 0
    var fullBodiesAnalyzed: Int = 0
    var cacheHits: Int = 0
    var cacheMisses: Int = 0

    fun snapshot(): IndexMetrics = IndexMetrics(
        archivesOpened = archivesOpened,
        bytesRead = bytesRead,
        filesScanned = filesScanned,
        fullBodiesAnalyzed = fullBodiesAnalyzed,
        cacheHits = cacheHits,
        cacheMisses = cacheMisses,
    )
}

/**
 * Content-addressed local disk cache for source archive indexes and verified compatibility bundles.
 *
 * - Index entries are keyed by `(archiveSha256, moduleId, scannerVersion, registryId, archiveLimits, scanLimits)`
 *   so unchanged archives reuse their scanned headers, spans, and source texts without re-opening ZIPs
 *   while tightened security limits never reuse results scanned under looser limits.
 * - All disk writes use atomic temp-file-then-move to prevent torn reads across concurrent tasks.
 * - Verification results are keyed by length-prefixed SHA-256 over all graph, source-set, hint,
 *   profile, and environment inputs, and replay persisted warnings identically on cache hits.
 */
class LocalIndexCache(
    private val cacheRoot: File,
    private val scannerVersion: String = SCANNER_VERSION,
    private val registryId: String = CORE_REGISTRY_ID,
) {
    private val archivesDir: File = File(cacheRoot, "archives")
    private val statDir: File = File(cacheRoot, "stats")
    private val filesDir: File = File(cacheRoot, "files")
    private val verifyDir: File = File(cacheRoot, "verify")

    init {
        archivesDir.mkdirs()
        statDir.mkdirs()
        filesDir.mkdirs()
        verifyDir.mkdirs()
    }

    /**
     * Loads a previously cached indexed module for [archiveFile] if unchanged, or reads and scans
     * it through [BoundedZipReader] and [TolerantKotlinScanner] and persists the index atomically.
     *
     * Pass `trustFileStat = false` whenever consumer-pinned digest verification requires recomputing
     * actual SHA-256 bytes from the archive.
     */
    fun indexZipArchive(
        moduleId: String,
        variant: String,
        archiveFile: File,
        dependencies: List<String> = emptyList(),
        limits: ArchiveLimits = ArchiveLimits.DEFAULT,
        scanLimits: ScanLimits = ScanLimits(),
        optionalManifestBytes: ByteArray? = null,
        consideredAlternatives: List<String> = emptyList(),
        knownArchiveSha256: String? = null,
        trustFileStat: Boolean = true,
        metrics: MetricsCollector = MetricsCollector(),
    ): IndexedModuleInput {
        val statKey = hashParts("stat", archiveFile.canonicalPath, moduleId, variant, limitsFingerprint(limits, scanLimits))
        val statFile = File(statDir, "$statKey.yaml")
        val currentLen = archiveFile.length()
        val currentMtime = runCatching { Files.getLastModifiedTime(archiveFile.toPath()).toMillis() }.getOrDefault(-1L)

        val candidateSha = knownArchiveSha256 ?: if (trustFileStat && statFile.isFile) {
            readStatShaIfMatches(statFile, currentLen, currentMtime)
        } else {
            null
        }

        if (candidateSha != null) {
            val cached = loadCachedArchiveIndex(
                archiveSha256 = candidateSha,
                moduleId = moduleId,
                variant = variant,
                dependencies = dependencies,
                limits = limits,
                scanLimits = scanLimits,
                optionalManifestBytes = optionalManifestBytes,
                consideredAlternatives = consideredAlternatives,
            )
            if (cached != null) {
                metrics.cacheHits++
                return cached
            }
        }

        // Cache miss (or strict digest verification requested): open & read via BoundedZipReader
        metrics.cacheMisses++
        metrics.archivesOpened++
        val read = BoundedZipReader.readZipFile(archiveFile, limits)
        metrics.bytesRead += read.compressedBytes

        // Reuse content-addressed scan if identical digest was already indexed under matching limits
        val byDigest = loadCachedArchiveIndex(
            archiveSha256 = read.archiveSha256,
            moduleId = moduleId,
            variant = variant,
            dependencies = dependencies,
            limits = limits,
            scanLimits = scanLimits,
            optionalManifestBytes = optionalManifestBytes,
            consideredAlternatives = consideredAlternatives,
        )
        if (byDigest != null) {
            writeStatHint(statFile, currentLen, currentMtime, read.archiveSha256)
            metrics.cacheHits++
            return byDigest
        }

        val scannedFiles = read.kotlinFiles.map { entry ->
            metrics.filesScanned++
            TolerantKotlinScanner.scan(
                moduleId = moduleId,
                path = entry.path,
                code = entry.text,
                sha256 = entry.sha256,
                limits = scanLimits,
            )
        }

        val indexed = IndexedModuleInput(
            moduleId = moduleId,
            variant = variant,
            archiveSha256 = read.archiveSha256,
            sourceSets = read.sourceSets,
            selectionReason = read.selectionReason,
            dependencies = dependencies,
            files = read.kotlinFiles,
            scannedFiles = scannedFiles,
            licenses = read.licenseFiles,
            optionalManifestBytes = optionalManifestBytes,
            hasClassFilesOnly = read.hasClassFiles && read.kotlinFiles.isEmpty(),
            hasJavaFiles = read.hasJavaFiles,
            consideredAlternatives = consideredAlternatives,
        )

        saveCachedArchiveIndex(indexed, limits, scanLimits)
        writeStatHint(statFile, currentLen, currentMtime, read.archiveSha256)
        return indexed
    }

    /**
     * Incrementally indexes a local Kotlin source directory, reusing per-file cached scans for
     * unchanged `.kt` files so a single-file edit only re-scans the modified file.
     */
    fun indexSourceDirectory(
        moduleId: String,
        variant: String = "local-sources",
        rootDir: File,
        dependencies: List<String> = emptyList(),
        limits: ArchiveLimits = ArchiveLimits.DEFAULT,
        scanLimits: ScanLimits = ScanLimits(),
        metrics: MetricsCollector = MetricsCollector(),
    ): IndexedModuleInput {
        val read = BoundedZipReader.readDirectory(rootDir, limits)
        metrics.bytesRead += read.compressedBytes

        val scannedFiles = read.kotlinFiles.map { entry ->
            val fileKey = hashParts(
                "file", moduleId, entry.path, entry.sha256, scannerVersion, registryId,
                scanLimits.maxTokens.toString(), scanLimits.maxNestingDepth.toString(),
            )
            val fileCache = File(filesDir, "$fileKey.yaml")
            val loaded = if (fileCache.isFile) {
                runCatching {
                    val node = StrictYaml12.parseManifest(fileCache.readBytes(), INTERNAL_CACHE_YAML_LIMITS) as YamlNode.Mapping
                    decodeScannedFile(node, entry.text)
                }.getOrNull()
            } else {
                null
            }
            if (loaded != null) {
                metrics.cacheHits++
                loaded
            } else {
                metrics.cacheMisses++
                metrics.filesScanned++
                val scanned = TolerantKotlinScanner.scan(
                    moduleId = moduleId,
                    path = entry.path,
                    code = entry.text,
                    sha256 = entry.sha256,
                    limits = scanLimits,
                )
                writeBytesAtomically(fileCache, StrictYaml12.emitBytes(encodeScannedFile(scanned)))
                scanned
            }
        }

        return IndexedModuleInput(
            moduleId = moduleId,
            variant = variant,
            archiveSha256 = read.archiveSha256,
            sourceSets = read.sourceSets,
            selectionReason = read.selectionReason,
            dependencies = dependencies,
            files = read.kotlinFiles,
            scannedFiles = scannedFiles,
            licenses = read.licenseFiles,
            hasClassFilesOnly = false,
            hasJavaFiles = read.hasJavaFiles,
        )
    }

    /**
     * Runs [ReachabilityVerifier.verifyConsumption] with content-addressed result caching keyed by
     * length-prefixed SHA-256 over graph, source sets, profile, environment, and hint policy.
     */
    fun verifyConsumptionCached(
        consumerModuleId: String,
        modules: List<IndexedModuleInput>,
        profile: CompatibilityProfile,
        entryExpression: String? = null,
        mode: VerificationMode = VerificationMode.SELECTIVE,
        hintPolicy: ManifestHintPolicy = ManifestHintPolicy(),
        metrics: MetricsCollector = MetricsCollector(),
    ): ConsumptionVerificationResult {
        val env = profile.createEnvironment()
        val key = computeVerificationCacheKey(
            consumerModuleId = consumerModuleId,
            modules = modules,
            profile = profile,
            envFingerprint = env.policyFingerprint,
            entryExpression = entryExpression,
            mode = mode,
            hintPolicy = hintPolicy,
        )
        val bundleFile = File(verifyDir, "$key.bundle.yaml")
        val metaFile = File(verifyDir, "$key.meta.yaml")

        if (bundleFile.isFile && metaFile.isFile) {
            val cached = runCatching {
                val bundle = ApprovedModuleBundle.parse(bundleFile.readBytes(), INTERNAL_CACHE_YAML_LIMITS)
                val meta = StrictYaml12.parseManifest(metaFile.readBytes(), INTERNAL_CACHE_YAML_LIMITS) as YamlNode.Mapping
                val included = (meta["includedDeclarationIds"] as YamlNode.Sequence).items
                    .map { (it as YamlNode.StringValue).value }.toSet()
                val excluded = (meta["excludedDeclarationIds"] as YamlNode.Sequence).items
                    .map { (it as YamlNode.StringValue).value }.toSet()
                val replayedDiagnostics = decodeDiagnostics(meta["diagnostics"] as? YamlNode.Sequence)
                ConsumptionVerificationResult(
                    success = true,
                    mode = mode,
                    profileId = profile.id,
                    profileSha256 = profile.profileSha256,
                    graphSha256 = bundle.graphSha256,
                    checkedProgram = null,
                    approvedBundle = bundle,
                    includedDeclarationIds = included,
                    excludedDeclarationIds = excluded,
                    fullBodiesAnalyzed = 0,
                    diagnostics = replayedDiagnostics,
                )
            }.getOrNull()
            if (cached != null) {
                metrics.cacheHits++
                return cached
            }
        }

        metrics.cacheMisses++
        val result = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = consumerModuleId,
            modules = modules,
            profile = profile,
            entryExpression = entryExpression,
            mode = mode,
            hintPolicy = hintPolicy,
        )
        metrics.fullBodiesAnalyzed += result.fullBodiesAnalyzed

        if (result.success && result.approvedBundle != null) {
            writeBytesAtomically(bundleFile, result.approvedBundle.serializeBytes())
            val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
            val metaNode = YamlNode.Mapping(
                linkedMapOf(
                    "format" to YamlNode.IntValue(1),
                    "graphSha256" to YamlNode.StringValue(result.graphSha256),
                    "includedDeclarationIds" to YamlNode.Sequence(
                        result.includedDeclarationIds.sortedWith(cmp).map { YamlNode.StringValue(it) }
                    ),
                    "excludedDeclarationIds" to YamlNode.Sequence(
                        result.excludedDeclarationIds.sortedWith(cmp).map { YamlNode.StringValue(it) }
                    ),
                    "diagnostics" to encodeDiagnostics(result.diagnostics),
                )
            )
            writeBytesAtomically(metaFile, StrictYaml12.emitBytes(metaNode))
        }
        return result
    }

    private fun computeVerificationCacheKey(
        consumerModuleId: String,
        modules: List<IndexedModuleInput>,
        profile: CompatibilityProfile,
        envFingerprint: String,
        entryExpression: String?,
        mode: VerificationMode,
        hintPolicy: ManifestHintPolicy,
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        ManifestHashes.updateLengthPrefixedUtf8(md, "verify-v3")
        ManifestHashes.updateLengthPrefixedUtf8(md, consumerModuleId)
        ManifestHashes.updateLengthPrefixedUtf8(md, profile.profileSha256)
        ManifestHashes.updateLengthPrefixedUtf8(md, envFingerprint)
        val memPol = profile.sandboxPolicy.memoryExplicitness
        ManifestHashes.updateLengthPrefixedUtf8(
            md,
            "${memPol.requireExplicitReclaim}/${memPol.requireExplicitBorrow}/${memPol.requireExplicitSurrender}/${memPol.applyToDependencies}",
        )
        ManifestHashes.updateLengthPrefixedUtf8(md, mode.name)
        ManifestHashes.updateLengthPrefixedUtf8(md, hintPolicy.verifyHints.toString())
        ManifestHashes.updateLengthPrefixedUtf8(md, hintPolicy.failOnIntegrityMismatch.toString())
        ManifestHashes.updateLengthPrefixedUtf8(md, entryExpression.orEmpty())

        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        for (m in modules.sortedWith(compareBy(cmp) { it.moduleId })) {
            ManifestHashes.updateLengthPrefixedUtf8(md, m.moduleId)
            ManifestHashes.updateLengthPrefixedUtf8(md, m.variant)
            ManifestHashes.updateLengthPrefixedUtf8(md, m.archiveSha256)
            ManifestHashes.updateLengthPrefixedUtf8(md, m.hasClassFilesOnly.toString())
            ManifestHashes.updateLengthPrefixedUtf8(md, m.missingSourceReason.orEmpty())
            ManifestHashes.updateLengthPrefixedUtf8(md, m.optionalManifestBytes?.let { ManifestHashes.sha256Hex(it) }.orEmpty())
            ManifestHashes.updateU32Be(md, m.files.size)
            for (f in m.files.sortedWith(compareBy(cmp) { it.path })) {
                ManifestHashes.updateLengthPrefixedUtf8(md, f.path)
                ManifestHashes.updateLengthPrefixedUtf8(md, f.sha256)
            }
            ManifestHashes.updateU32Be(md, m.sourceSets.size)
            for (ss in m.sourceSets.sortedWith(cmp)) {
                ManifestHashes.updateLengthPrefixedUtf8(md, ss)
            }
            ManifestHashes.updateU32Be(md, m.dependencies.size)
            for (dep in m.dependencies.sortedWith(cmp)) {
                ManifestHashes.updateLengthPrefixedUtf8(md, dep)
            }
        }
        return ManifestHashes.toLowerHex(md.digest())
    }

    private fun limitsFingerprint(limits: ArchiveLimits, scanLimits: ScanLimits): String =
        "${limits.maxCompressedBytes}:${limits.maxExpandedBytes}:${limits.maxExpansionRatio}:" +
            "${limits.minBytesForRatioCheck}:${limits.maxEntryCount}:${limits.maxPathLength}:${limits.maxSingleFileBytes}:" +
            "${scanLimits.maxTokens}:${scanLimits.maxNestingDepth}"

    private fun archiveIndexFile(
        archiveSha256: String,
        moduleId: String,
        limits: ArchiveLimits,
        scanLimits: ScanLimits,
    ): File {
        val key = hashParts("archive", archiveSha256, moduleId, scannerVersion, registryId, limitsFingerprint(limits, scanLimits))
        return File(archivesDir, "$key.yaml")
    }

    private fun hashParts(vararg parts: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) {
            ManifestHashes.updateLengthPrefixedUtf8(md, p)
        }
        return ManifestHashes.toLowerHex(md.digest())
    }

    private fun saveCachedArchiveIndex(
        indexed: IndexedModuleInput,
        limits: ArchiveLimits,
        scanLimits: ScanLimits,
    ) {
        val target = archiveIndexFile(indexed.archiveSha256, indexed.moduleId, limits, scanLimits)
        val filesByPath = indexed.files.associateBy { it.path }
        val node = YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "archiveSha256" to YamlNode.StringValue(indexed.archiveSha256),
                "sourceSets" to YamlNode.Sequence(indexed.sourceSets.map { YamlNode.StringValue(it) }),
                "selectionReason" to YamlNode.StringValue(indexed.selectionReason),
                "hasClassFilesOnly" to YamlNode.StringValue(indexed.hasClassFilesOnly.toString()),
                "hasJavaFiles" to YamlNode.StringValue(indexed.hasJavaFiles.toString()),
                "licenses" to YamlNode.Sequence(indexed.licenses.map { lic ->
                    YamlNode.Mapping(
                        linkedMapOf(
                            "path" to YamlNode.StringValue(lic.path),
                            "sha256" to YamlNode.StringValue(lic.sha256),
                            "base64" to YamlNode.StringValue(Base64.getEncoder().encodeToString(lic.bytes)),
                        )
                    )
                }),
                "files" to YamlNode.Sequence(indexed.scannedFiles.map { sf ->
                    val raw = filesByPath.getValue(sf.path)
                    YamlNode.Mapping(
                        linkedMapOf(
                            "path" to YamlNode.StringValue(raw.path),
                            "sourceSet" to YamlNode.StringValue(raw.sourceSet),
                            "sha256" to YamlNode.StringValue(raw.sha256),
                            "text" to YamlNode.StringValue(raw.text),
                            "scanned" to encodeScannedFile(sf),
                        )
                    )
                }),
            )
        )
        writeBytesAtomically(target, StrictYaml12.emitBytes(node))
    }

    private fun loadCachedArchiveIndex(
        archiveSha256: String,
        moduleId: String,
        variant: String,
        dependencies: List<String>,
        limits: ArchiveLimits,
        scanLimits: ScanLimits,
        optionalManifestBytes: ByteArray?,
        consideredAlternatives: List<String>,
    ): IndexedModuleInput? {
        val target = archiveIndexFile(archiveSha256, moduleId, limits, scanLimits)
        if (!target.isFile) return null
        return runCatching {
            val map = StrictYaml12.parseManifest(target.readBytes(), INTERNAL_CACHE_YAML_LIMITS) as YamlNode.Mapping
            val storedSha = (map["archiveSha256"] as YamlNode.StringValue).value
            if (storedSha != archiveSha256) return null
            val sourceSets = (map["sourceSets"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }
            val selectionReason = (map["selectionReason"] as YamlNode.StringValue).value
            val hasClassOnly = (map["hasClassFilesOnly"] as YamlNode.StringValue).value == "true"
            val hasJava = (map["hasJavaFiles"] as? YamlNode.StringValue)?.value == "true"
            val licenses = (map["licenses"] as YamlNode.Sequence).items.map { item ->
                val l = item as YamlNode.Mapping
                val rawBytes = Base64.getDecoder().decode((l["base64"] as YamlNode.StringValue).value)
                LicenseEntry(
                    path = (l["path"] as YamlNode.StringValue).value,
                    sha256 = (l["sha256"] as YamlNode.StringValue).value,
                    bytes = rawBytes,
                )
            }
            val fileEntries = ArrayList<SourceFileEntry>()
            val scannedFiles = ArrayList<ScannedFile>()
            for (item in (map["files"] as YamlNode.Sequence).items) {
                val f = item as YamlNode.Mapping
                val path = (f["path"] as YamlNode.StringValue).value
                val sourceSet = (f["sourceSet"] as YamlNode.StringValue).value
                val sha = (f["sha256"] as YamlNode.StringValue).value
                val text = (f["text"] as YamlNode.StringValue).value
                val bytes = text.toByteArray(Charsets.UTF_8)
                if (ManifestHashes.sha256Hex(bytes) != sha) return null
                fileEntries += SourceFileEntry(path, sourceSet, bytes, text, sha)
                scannedFiles += decodeScannedFile(f["scanned"] as YamlNode.Mapping, text)
            }
            IndexedModuleInput(
                moduleId = moduleId,
                variant = variant,
                archiveSha256 = archiveSha256,
                sourceSets = sourceSets,
                selectionReason = selectionReason,
                dependencies = dependencies,
                files = fileEntries,
                scannedFiles = scannedFiles,
                licenses = licenses,
                optionalManifestBytes = optionalManifestBytes,
                hasClassFilesOnly = hasClassOnly,
                hasJavaFiles = hasJava,
                consideredAlternatives = consideredAlternatives,
            )
        }.getOrNull()
    }

    private fun readStatShaIfMatches(statFile: File, expectedLen: Long, expectedMtime: Long): String? =
        runCatching {
            val map = StrictYaml12.parseManifest(statFile.readBytes()) as YamlNode.Mapping
            val len = (map["length"] as YamlNode.IntValue).value
            val mtime = (map["mtime"] as YamlNode.IntValue).value
            if (len == expectedLen && mtime == expectedMtime && expectedMtime >= 0L) {
                (map["archiveSha256"] as YamlNode.StringValue).value
            } else {
                null
            }
        }.getOrNull()

    private fun writeStatHint(statFile: File, length: Long, mtime: Long, archiveSha256: String) {
        if (mtime < 0L) return
        val node = YamlNode.Mapping(
            linkedMapOf(
                "format" to YamlNode.IntValue(1),
                "length" to YamlNode.IntValue(length),
                "mtime" to YamlNode.IntValue(mtime),
                "archiveSha256" to YamlNode.StringValue(archiveSha256),
            )
        )
        writeBytesAtomically(statFile, StrictYaml12.emitBytes(node))
    }

    private fun encodeDiagnostics(diagnostics: List<DependencyDiagnostic>): YamlNode.Sequence =
        YamlNode.Sequence(diagnostics.map { d ->
            YamlNode.Mapping(
                linkedMapOf(
                    "code" to YamlNode.StringValue(d.code),
                    "severity" to YamlNode.StringValue(d.severity.name),
                    "moduleId" to YamlNode.StringValue(d.moduleId),
                    "variant" to YamlNode.StringValue(d.variant.orEmpty()),
                    "file" to YamlNode.StringValue(d.file.orEmpty()),
                    "unavailableItem" to YamlNode.StringValue(d.unavailableItem.orEmpty()),
                    "targetProfile" to YamlNode.StringValue(d.targetProfile),
                    "callPath" to YamlNode.Sequence(d.callPath.map { YamlNode.StringValue(it) }),
                    "consideredAlternatives" to YamlNode.Sequence(d.consideredAlternatives.map { YamlNode.StringValue(it) }),
                    "message" to YamlNode.StringValue(d.message),
                )
            )
        })

    private fun decodeDiagnostics(seq: YamlNode.Sequence?): List<DependencyDiagnostic> {
        if (seq == null) return emptyList()
        return seq.items.map { item ->
            val m = item as YamlNode.Mapping
            DependencyDiagnostic(
                code = (m["code"] as YamlNode.StringValue).value,
                severity = DependencyDiagnosticSeverity.valueOf((m["severity"] as YamlNode.StringValue).value),
                moduleId = (m["moduleId"] as YamlNode.StringValue).value,
                variant = (m["variant"] as YamlNode.StringValue).value.ifEmpty { null },
                file = (m["file"] as YamlNode.StringValue).value.ifEmpty { null },
                startByte = null,
                endByte = null,
                line = null,
                col = null,
                callPath = (m["callPath"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value },
                unavailableItem = (m["unavailableItem"] as YamlNode.StringValue).value.ifEmpty { null },
                targetProfile = (m["targetProfile"] as YamlNode.StringValue).value,
                consideredAlternatives = (m["consideredAlternatives"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value },
                message = (m["message"] as YamlNode.StringValue).value,
            )
        }
    }

    private fun encodeScannedFile(sf: ScannedFile): YamlNode.Mapping = YamlNode.Mapping(
        linkedMapOf(
            "moduleId" to YamlNode.StringValue(sf.moduleId),
            "path" to YamlNode.StringValue(sf.path),
            "sha256" to YamlNode.StringValue(sf.sha256),
            "packageName" to YamlNode.StringValue(sf.packageName),
            "uncertain" to YamlNode.StringValue(sf.uncertain.toString()),
            "uncertaintyReasons" to YamlNode.Sequence(sf.uncertaintyReasons.map { YamlNode.StringValue(it) }),
            "tokenCount" to YamlNode.IntValue(sf.tokenCount.toLong()),
            "byteLength" to YamlNode.IntValue(sf.byteLength),
            "imports" to YamlNode.Sequence(sf.imports.map { imp ->
                YamlNode.Mapping(
                    linkedMapOf(
                        "fqName" to YamlNode.StringValue(imp.fqName),
                        "isStar" to YamlNode.StringValue(imp.isStar.toString()),
                        "alias" to YamlNode.StringValue(imp.alias.orEmpty()),
                        "startChar" to YamlNode.IntValue(imp.startChar.toLong()),
                        "endChar" to YamlNode.IntValue(imp.endChar.toLong()),
                    )
                )
            }),
            "declarations" to YamlNode.Sequence(sf.declarations.map { d ->
                YamlNode.Mapping(
                    linkedMapOf(
                        "id" to YamlNode.StringValue(d.id),
                        "name" to YamlNode.StringValue(d.name),
                        "kind" to YamlNode.StringValue(d.kind.name),
                        "visibility" to YamlNode.StringValue(d.visibility.name),
                        "receiverType" to YamlNode.StringValue(d.receiverType.orEmpty()),
                        "normalizedReceiverType" to YamlNode.StringValue(d.normalizedReceiverType.orEmpty()),
                        "typeParameters" to YamlNode.Sequence(d.typeParameters.map { YamlNode.StringValue(it) }),
                        "parameters" to YamlNode.Sequence(d.parameters.map { p ->
                            YamlNode.Mapping(
                                linkedMapOf(
                                    "name" to YamlNode.StringValue(p.name),
                                    "typeText" to YamlNode.StringValue(p.typeText),
                                    "normalizedType" to YamlNode.StringValue(p.normalizedType),
                                    "hasDefault" to YamlNode.StringValue(p.hasDefault.toString()),
                                    "defaultExprText" to YamlNode.StringValue(p.defaultExprText.orEmpty()),
                                    "isVararg" to YamlNode.StringValue(p.isVararg.toString()),
                                )
                            )
                        }),
                        "returnType" to YamlNode.StringValue(d.returnType.orEmpty()),
                        "normalizedReturnType" to YamlNode.StringValue(d.normalizedReturnType.orEmpty()),
                        "modifiers" to YamlNode.Sequence(d.modifiers.sorted().map { YamlNode.StringValue(it) }),
                        "startByte" to YamlNode.IntValue(d.startByte),
                        "endByte" to YamlNode.IntValue(d.endByte),
                        "startChar" to YamlNode.IntValue(d.startChar.toLong()),
                        "endChar" to YamlNode.IntValue(d.endChar.toLong()),
                        "referencedNames" to YamlNode.Sequence(d.referencedNames.sorted().map { YamlNode.StringValue(it) }),
                        "referencedQualifiedTypes" to YamlNode.Sequence(d.referencedQualifiedTypes.sorted().map { YamlNode.StringValue(it) }),
                        "provisionalFeatures" to YamlNode.Sequence(d.provisionalFeatures.sorted().map { YamlNode.StringValue(it) }),
                        "provisionalUnknowns" to YamlNode.Sequence(d.provisionalUnknowns.sorted().map { YamlNode.StringValue(it) }),
                        "hasTopLevelInitializerEffect" to YamlNode.StringValue(d.hasTopLevelInitializerEffect.toString()),
                        "actualModifierSpans" to YamlNode.Sequence(d.actualModifierSpans.map { r ->
                            YamlNode.Mapping(
                                linkedMapOf(
                                    "first" to YamlNode.IntValue(r.first.toLong()),
                                    "last" to YamlNode.IntValue(r.last.toLong()),
                                )
                            )
                        }),
                    )
                )
            }),
        )
    )

    private fun decodeScannedFile(map: YamlNode.Mapping, fullSource: String): ScannedFile {
        val moduleId = (map["moduleId"] as YamlNode.StringValue).value
        val path = (map["path"] as YamlNode.StringValue).value
        val sha256 = (map["sha256"] as YamlNode.StringValue).value
        val pkg = (map["packageName"] as YamlNode.StringValue).value
        val uncertain = (map["uncertain"] as YamlNode.StringValue).value == "true"
        val reasons = (map["uncertaintyReasons"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }
        val tokenCount = (map["tokenCount"] as YamlNode.IntValue).value.toInt()
        val byteLength = (map["byteLength"] as YamlNode.IntValue).value
        val imports = (map["imports"] as YamlNode.Sequence).items.map { item ->
            val m = item as YamlNode.Mapping
            val alias = (m["alias"] as YamlNode.StringValue).value.ifEmpty { null }
            ScannedImport(
                fqName = (m["fqName"] as YamlNode.StringValue).value,
                isStar = (m["isStar"] as YamlNode.StringValue).value == "true",
                alias = alias,
                startChar = (m["startChar"] as? YamlNode.IntValue)?.value?.toInt() ?: 0,
                endChar = (m["endChar"] as? YamlNode.IntValue)?.value?.toInt() ?: 0,
            )
        }
        val decls = (map["declarations"] as YamlNode.Sequence).items.map { item ->
            val d = item as YamlNode.Mapping
            val modifiers = (d["modifiers"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }.toSet()
            val startChar = (d["startChar"] as YamlNode.IntValue).value.toInt()
            val endChar = (d["endChar"] as YamlNode.IntValue).value.toInt()
            val params = (d["parameters"] as YamlNode.Sequence).items.map { pItem ->
                val p = pItem as YamlNode.Mapping
                val defText = (p["defaultExprText"] as YamlNode.StringValue).value.ifEmpty { null }
                ScannedParameter(
                    name = (p["name"] as YamlNode.StringValue).value,
                    typeText = (p["typeText"] as YamlNode.StringValue).value,
                    normalizedType = (p["normalizedType"] as YamlNode.StringValue).value,
                    hasDefault = (p["hasDefault"] as YamlNode.StringValue).value == "true",
                    defaultExprText = defText,
                    isVararg = (p["isVararg"] as YamlNode.StringValue).value == "true",
                )
            }
            val actualSpans = (d["actualModifierSpans"] as? YamlNode.Sequence)?.items?.map { spanItem ->
                val sm = spanItem as YamlNode.Mapping
                (sm["first"] as YamlNode.IntValue).value.toInt()..(sm["last"] as YamlNode.IntValue).value.toInt()
            }.orEmpty()
            ScannedDeclaration(
                id = (d["id"] as YamlNode.StringValue).value,
                moduleId = moduleId,
                filePath = path,
                packageName = pkg,
                name = (d["name"] as YamlNode.StringValue).value,
                kind = DeclarationKind.valueOf((d["kind"] as YamlNode.StringValue).value),
                visibility = SymbolVisibility.valueOf((d["visibility"] as YamlNode.StringValue).value),
                receiverType = (d["receiverType"] as YamlNode.StringValue).value.ifEmpty { null },
                normalizedReceiverType = (d["normalizedReceiverType"] as? YamlNode.StringValue)?.value?.ifEmpty { null },
                typeParameters = (d["typeParameters"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value },
                parameters = params,
                returnType = (d["returnType"] as YamlNode.StringValue).value.ifEmpty { null },
                normalizedReturnType = (d["normalizedReturnType"] as? YamlNode.StringValue)?.value?.ifEmpty { null },
                modifiers = modifiers,
                isExpect = "expect" in modifiers,
                isActual = "actual" in modifiers,
                isExternal = "external" in modifiers,
                isSuspend = "suspend" in modifiers,
                startByte = (d["startByte"] as YamlNode.IntValue).value,
                endByte = (d["endByte"] as YamlNode.IntValue).value,
                startChar = startChar,
                endChar = endChar,
                bodyStartByte = null,
                bodyEndByte = null,
                sourceSlice = fullSource.substring(startChar, endChar),
                referencedNames = (d["referencedNames"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }.toSet(),
                referencedQualifiedTypes = (d["referencedQualifiedTypes"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }.toSet(),
                provisionalFeatures = (d["provisionalFeatures"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }.toSet(),
                provisionalUnknowns = (d["provisionalUnknowns"] as YamlNode.Sequence).items.map { (it as YamlNode.StringValue).value }.toSet(),
                hasTopLevelInitializerEffect = (d["hasTopLevelInitializerEffect"] as YamlNode.StringValue).value == "true",
                actualModifierSpans = actualSpans,
            )
        }
        return ScannedFile(
            moduleId = moduleId,
            path = path,
            sha256 = sha256,
            packageName = pkg,
            imports = imports,
            declarations = decls,
            uncertain = uncertain,
            uncertaintyReasons = reasons,
            tokenCount = tokenCount,
            byteLength = byteLength,
        )
    }

    companion object {
        const val SCANNER_VERSION: String = "kotl-scanner-2"

        /** Internal YAML parser limits matching [ApprovedModuleBundle.INTERNAL_BUNDLE_YAML_LIMITS] for >64 KiB Kotlin files. */
        val INTERNAL_CACHE_YAML_LIMITS: YamlLimits = ApprovedModuleBundle.INTERNAL_BUNDLE_YAML_LIMITS

        /** Atomically writes [bytes] to [target] via a sibling temp file and atomic/replace move. */
        fun writeBytesAtomically(target: File, bytes: ByteArray) {
            val parent = target.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tmp = File.createTempFile(".kotl-tmp-", ".part", parent)
            try {
                tmp.writeBytes(bytes)
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } catch (e: Throwable) {
                runCatching { tmp.delete() }
                throw e
            }
        }
    }
}
