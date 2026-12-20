package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit

/** Single verified source unit stored inside an [ApprovedModuleBundle]. */
data class BundledSource(
    val path: String,
    val sha256: String,
    val code: String,
)

/** License provenance record stored inside an [ApprovedModuleBundle]. */
data class BundledLicense(
    val path: String,
    val sha256: String,
)

/** Verified module entry stored inside an [ApprovedModuleBundle]. */
data class BundledModule(
    val moduleId: String,
    val variant: String,
    val archiveSha256: String,
    val sourceSets: List<String>,
    val selectionReason: String,
    val dependencies: List<String>,
    val licenses: List<BundledLicense>,
    val sources: List<BundledSource>,
)

/**
 * Self-contained, verified offline module bundle emitted after successful Kotl compatibility
 * verification.
 *
 * Host applications can load an [ApprovedModuleBundle] and run it directly via
 * [createInterpreter] with zero Gradle, zero dependency resolver, zero classloader, and zero
 * network/repository access at runtime.
 */
data class ApprovedModuleBundle(
    val format: Int = 1,
    val profileId: String,
    val profileSha256: String,
    val environmentFingerprint: String,
    val graphSha256: String,
    val modules: List<BundledModule>,
) {
    /** Converts the bundle to immutable [ModuleUnit] records for [KotlFrontendV1]. */
    fun toModuleUnits(): List<ModuleUnit> = modules.map { mod ->
        ModuleUnit(
            moduleId = mod.moduleId,
            sources = mod.sources.map { src ->
                SourceUnit(path = src.path, code = src.code, sha256 = src.sha256)
            },
            dependencies = mod.dependencies,
        )
    }

    /**
     * Instantiates an in-memory [Interpreter] directly from this verified bundle after confirming:
     * 1. [profile.profileSha256] matches [profileSha256],
     * 2. the constructed [ExecutionEnvironment]'s `policyFingerprint` matches [environmentFingerprint],
     * 3. [graphSha256] matches the bundle's recorded module/environment inputs,
     * 4. `KotlFrontendV1.checkModules` succeeds and enforces [profile]'s allowed features,
     *    allowed capabilities, and zero unknowns (including for [entryExpression]).
     *
     * Never touches Gradle, the network, or any classloader.
     */
    fun createInterpreter(
        profile: CompatibilityProfile,
        entryExpression: String? = null,
        literals: Map<Int, Number> = emptyMap(),
        outputSink: (String) -> Unit = {},
    ): Interpreter {
        if (profile.profileSha256 != profileSha256) {
            throw ManifestIntegrityException(
                "ApprovedModuleBundle profile digest '$profileSha256' does not match target profile " +
                    "'${profile.id}' ('${profile.profileSha256}')"
            )
        }
        val env = profile.createEnvironment(outputSink)
        if (env.policyFingerprint != environmentFingerprint) {
            throw ManifestIntegrityException(
                "ApprovedModuleBundle environmentFingerprint '$environmentFingerprint' does not match " +
                    "target profile '${profile.id}' environment ('${env.policyFingerprint}')"
            )
        }
        verifyGraphSha256(profile, env.policyFingerprint)

        val moduleUnits = toModuleUnits()
        val checkedView = KotlFrontendV1.checkModules(
            modules = moduleUnits,
            environment = env,
            entryExpression = entryExpression,
        )
        val policyErrors = ReachabilityVerifier.checkProgramAgainstProfile(
            checkedView = checkedView,
            orderedModules = emptyList(),
            callPaths = emptyMap(),
            profile = profile,
        )
        if (policyErrors.isNotEmpty()) {
            throw ManifestIntegrityException(
                "ApprovedModuleBundle violates profile '${profile.id}': " +
                    policyErrors.joinToString("; ") { it.format() }
            )
        }

        return KotlFrontendV1.createModuleInterpreter(
            modules = moduleUnits,
            environment = env,
            entryExpression = entryExpression,
            literals = literals,
        )
    }

    private fun verifyGraphSha256(profile: CompatibilityProfile, envFingerprint: String) {
        if (!ManifestHashes.isValidSha256Hex(graphSha256)) {
            throw ManifestIntegrityException("ApprovedModuleBundle has invalid graphSha256 '$graphSha256'")
        }
        val records = buildList {
            for (mod in modules) {
                add(GraphInputRecord("module-source", mod.moduleId, mod.variant, mod.archiveSha256))
            }
            add(
                GraphInputRecord(
                    kind = "environment",
                    id = profile.id,
                    variant = profile.registryId,
                    sha256 = ManifestHashes.sha256Hex(envFingerprint),
                )
            )
        }
        val validHashes = VerificationMode.entries.map { mode ->
            val scopeSha = ManifestHashes.computeScopeSha256(
                scope = "consumption:${mode.name.lowercase()}",
                rootIds = modules.map { it.moduleId },
            )
            ManifestHashes.computeGraphSha256(
                compiler = DEFAULT_PRODUCER_COMPILER,
                language = DEFAULT_PRODUCER_LANGUAGE,
                registry = profile.registryId,
                profileSha256 = profile.profileSha256,
                scopeSha256 = scopeSha,
                records = records,
            )
        }
        if (graphSha256 !in validHashes) {
            throw ManifestIntegrityException(
                "ApprovedModuleBundle graphSha256 '$graphSha256' does not match bundled module/environment inputs"
            )
        }
    }

    /** Serializes this bundle as strictly terminated LF-only YAML 1.2 (`---\n` ... `\n...\n`). */
    fun serialize(): String = StrictYaml12.emit(toYamlNode())

    /** Serializes this bundle as exact UTF-8 bytes ending with `2e 2e 2e 0a`. */
    fun serializeBytes(): ByteArray = StrictYaml12.emitBytes(toYamlNode())

    private fun toYamlNode(): YamlNode.Mapping = YamlNode.Mapping(
        linkedMapOf(
            "format" to YamlNode.IntValue(format.toLong()),
            "profileId" to YamlNode.StringValue(profileId),
            "profileSha256" to YamlNode.StringValue(profileSha256),
            "environmentFingerprint" to YamlNode.StringValue(environmentFingerprint),
            "graphSha256" to YamlNode.StringValue(graphSha256),
            "modules" to YamlNode.Sequence(modules.map { mod ->
                YamlNode.Mapping(
                    linkedMapOf(
                        "moduleId" to YamlNode.StringValue(mod.moduleId),
                        "variant" to YamlNode.StringValue(mod.variant),
                        "archiveSha256" to YamlNode.StringValue(mod.archiveSha256),
                        "sourceSets" to YamlNode.Sequence(mod.sourceSets.map { YamlNode.StringValue(it) }),
                        "selectionReason" to YamlNode.StringValue(mod.selectionReason),
                        "dependencies" to YamlNode.Sequence(mod.dependencies.map { YamlNode.StringValue(it) }),
                        "licenses" to YamlNode.Sequence(mod.licenses.map { lic ->
                            YamlNode.Mapping(
                                linkedMapOf(
                                    "path" to YamlNode.StringValue(lic.path),
                                    "sha256" to YamlNode.StringValue(lic.sha256),
                                )
                            )
                        }),
                        "sources" to YamlNode.Sequence(mod.sources.map { src ->
                            YamlNode.Mapping(
                                linkedMapOf(
                                    "path" to YamlNode.StringValue(src.path),
                                    "sha256" to YamlNode.StringValue(src.sha256),
                                    "code" to YamlNode.StringValue(src.code),
                                )
                            )
                        }),
                    )
                )
            }),
        )
    )

    companion object {
        /** Elevated internal YAML limits allowing valid Kotlin source files up to [ArchiveLimits.DEFAULT.maxSingleFileBytes]. */
        val INTERNAL_BUNDLE_YAML_LIMITS: YamlLimits = YamlLimits(
            maxBytes = 64 * 1024 * 1024,
            maxDepth = 32,
            maxNodes = 500_000,
            maxScalarBytes = ArchiveLimits.DEFAULT.maxSingleFileBytes.toInt(),
        )

        /** Parses and verifies the integrity of every bundled source's SHA-256 digest. */
        fun parse(bytes: ByteArray, limits: YamlLimits = INTERNAL_BUNDLE_YAML_LIMITS): ApprovedModuleBundle {
            val root = StrictYaml12.parseManifest(bytes, limits) as? YamlNode.Mapping
                ?: throw ManifestValidationException(listOf("ApprovedModuleBundle root must be a mapping"))
            val format = root.reqInt("format").toInt()
            if (format != 1) {
                throw ManifestValidationException(listOf("Unsupported ApprovedModuleBundle format $format"))
            }
            val modules = root.reqSeq("modules").map { item ->
                val m = item as? YamlNode.Mapping
                    ?: throw ManifestValidationException(listOf("Bundle module entry must be a mapping"))
                val sources = m.reqSeq("sources").map { srcItem ->
                    val s = srcItem as? YamlNode.Mapping
                        ?: throw ManifestValidationException(listOf("Bundle source entry must be a mapping"))
                    val path = s.reqStr("path")
                    val sha = s.reqStr("sha256")
                    val code = s.reqStr("code")
                    val actualSha = ManifestHashes.sha256Hex(code)
                    if (actualSha != sha) {
                        throw ManifestIntegrityException(
                            "ApprovedModuleBundle source '$path' sha256 mismatch: expected '$sha', actual '$actualSha'"
                        )
                    }
                    BundledSource(path = path, sha256 = sha, code = code)
                }
                val licenses = m.reqSeq("licenses").map { licItem ->
                    val l = licItem as? YamlNode.Mapping
                        ?: throw ManifestValidationException(listOf("Bundle license entry must be a mapping"))
                    BundledLicense(path = l.reqStr("path"), sha256 = l.reqStr("sha256"))
                }
                BundledModule(
                    moduleId = m.reqStr("moduleId"),
                    variant = m.reqStr("variant"),
                    archiveSha256 = m.reqStr("archiveSha256"),
                    sourceSets = m.reqStrList("sourceSets"),
                    selectionReason = m.reqStr("selectionReason"),
                    dependencies = m.reqStrList("dependencies"),
                    licenses = licenses,
                    sources = sources,
                )
            }
            return ApprovedModuleBundle(
                format = format,
                profileId = root.reqStr("profileId"),
                profileSha256 = root.reqStr("profileSha256"),
                environmentFingerprint = root.reqStr("environmentFingerprint"),
                graphSha256 = root.reqStr("graphSha256"),
                modules = modules,
            )
        }

        fun parse(text: String, limits: YamlLimits = INTERNAL_BUNDLE_YAML_LIMITS): ApprovedModuleBundle =
            parse(text.toByteArray(Charsets.UTF_8), limits)

        private fun YamlNode.Mapping.reqStr(key: String): String =
            (this[key] as? YamlNode.StringValue)?.value
                ?: throw ManifestValidationException(listOf("Missing string field '$key' in ApprovedModuleBundle"))

        private fun YamlNode.Mapping.reqInt(key: String): Long =
            (this[key] as? YamlNode.IntValue)?.value
                ?: throw ManifestValidationException(listOf("Missing integer field '$key' in ApprovedModuleBundle"))

        private fun YamlNode.Mapping.reqSeq(key: String): List<YamlNode> =
            (this[key] as? YamlNode.Sequence)?.items
                ?: throw ManifestValidationException(listOf("Missing sequence field '$key' in ApprovedModuleBundle"))

        private fun YamlNode.Mapping.reqStrList(key: String): List<String> =
            reqSeq(key).map {
                (it as? YamlNode.StringValue)?.value
                    ?: throw ManifestValidationException(listOf("Non-string element in '$key'"))
            }
    }
}
