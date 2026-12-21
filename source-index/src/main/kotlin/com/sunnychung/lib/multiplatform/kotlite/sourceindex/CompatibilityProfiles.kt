package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.TrustMode
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CORE_REGISTRY_ID
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FeatureBitSet
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FeatureRegistry
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1

/**
 * Versioned target compatibility profile defining allowed language features, allowed capabilities,
 * and the exact sandboxed [ExecutionEnvironment] surface used for verification and execution.
 */
class CompatibilityProfile(
    val id: String,
    val registryId: String = CORE_REGISTRY_ID,
    allowedFeatures: Set<String>,
    allowedCapabilities: Set<String> = emptySet(),
    val sandboxPolicy: SandboxPolicy = SandboxPolicy.defaults(),
    val includeStdlib: Boolean = true,
    allowedApiIds: Set<String>? = null,
) {
    val allowedFeatures: Set<String> =
        allowedFeatures.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR).toSet()

    val allowedCapabilities: Set<String> =
        allowedCapabilities.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR).toSet()

    /** Optional explicit API allowlist (null = all APIs exposed by [createEnvironment] are permitted). */
    val allowedApiIds: Set<String>? =
        allowedApiIds?.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR)?.toSet()

    /** Deterministic canonical YAML representation hashed to produce [profileSha256]. */
    val canonicalYaml: String by lazy {
        val entries = linkedMapOf<String, YamlNode>(
            "format" to YamlNode.IntValue(1),
            "id" to YamlNode.StringValue(id),
            "registry" to YamlNode.StringValue(registryId),
            "trustMode" to YamlNode.StringValue(sandboxPolicy.trustMode.name),
            "includeStdlib" to YamlNode.StringValue(includeStdlib.toString()),
            "policyFingerprint" to YamlNode.StringValue(sandboxPolicy.fingerprint),
            "allowedFeatures" to YamlNode.Sequence(this.allowedFeatures.map { YamlNode.StringValue(it) }),
            "allowedCapabilities" to YamlNode.Sequence(this.allowedCapabilities.map { YamlNode.StringValue(it) }),
        )
        if (this.allowedApiIds != null) {
            entries["allowedApiIds"] = YamlNode.Sequence(this.allowedApiIds.map { YamlNode.StringValue(it) })
        }
        StrictYaml12.emit(YamlNode.Mapping(entries))
    }

    /** Exact SHA-256 hex digest of [canonicalYaml]. */
    val profileSha256: String by lazy { ManifestHashes.sha256Hex(canonicalYaml) }

    /** Creates a fresh frozen [ExecutionEnvironment] matching this profile. */
    fun createEnvironment(outputSink: (String) -> Unit = {}): ExecutionEnvironment {
        return if (sandboxPolicy.trustMode == TrustMode.SANDBOXED) {
            ExecutionEnvironment.sandboxed(policy = sandboxPolicy) {
                if (includeStdlib) {
                    install(AllStdLibModules(outputSink))
                }
            }
        } else {
            ExecutionEnvironment.trusted(policy = sandboxPolicy) {
                if (includeStdlib) {
                    install(AllStdLibModules(outputSink))
                }
            }
        }
    }

    /** Computes the [FeatureBitSet] of allowed features in [registry]. */
    fun allowedFeatureBitSet(registry: FeatureRegistry = KotlFrontendV1.coreFeatureRegistry): FeatureBitSet =
        registry.compact(allowedFeatures, includeBaseline = false)

    /** Returns a copy of this profile narrowed or updated with explicit [capabilities] grants. */
    fun withGrantedCapabilities(capabilities: Set<String>): CompatibilityProfile =
        CompatibilityProfile(
            id = if (capabilities == allowedCapabilities) id else "$id+caps",
            registryId = registryId,
            allowedFeatures = allowedFeatures,
            allowedCapabilities = capabilities,
            sandboxPolicy = sandboxPolicy,
            includeStdlib = includeStdlib,
            allowedApiIds = allowedApiIds,
        )

    /**
     * Returns a copy of this profile whose [sandboxPolicy] is monotonically narrowed with
     * [policy], deterministically updating `policyFingerprint` and [profileSha256].
     */
    fun withMemoryExplicitness(policy: MemoryExplicitnessPolicy): CompatibilityProfile {
        val narrowedPolicy = sandboxPolicy.narrow {
            memoryExplicitness = memoryExplicitness.narrowFrom(policy)
        }
        if (narrowedPolicy == sandboxPolicy) return this
        val eff = narrowedPolicy.memoryExplicitness
        val suffix = buildString {
            if (eff.requireExplicitReclaim) append('r')
            if (eff.requireExplicitBorrow) append('b')
            if (eff.requireExplicitSurrender) append('s')
            if (eff.applyToDependencies) append('d')
        }
        val baseId = id.substringBefore("+xmm-")
        val newId = if (suffix.isEmpty()) baseId else "$baseId+xmm-$suffix"
        return CompatibilityProfile(
            id = newId,
            registryId = registryId,
            allowedFeatures = allowedFeatures,
            allowedCapabilities = allowedCapabilities,
            sandboxPolicy = narrowedPolicy,
            includeStdlib = includeStdlib,
            allowedApiIds = allowedApiIds,
        )
    }

    override fun toString(): String = "CompatibilityProfile(id=$id, sha256=${profileSha256.take(12)})"
}

/** Registry of built-in versioned Kotl compatibility profiles. */
object CompatibilityProfiles {
    const val SANDBOX_V1_ID: String = "sandbox-v1"
    const val SANDBOX_IO_V1_ID: String = "sandbox-io-v1"
    const val BASELINE_PURE_V1_ID: String = "baseline-pure-v1"

    private val allCoreNonBaselineFeatures: Set<String> by lazy {
        KotlFrontendV1.coreFeatureRegistry.descriptors
            .filter { !it.baseline }
            .map { it.id }
            .toSet()
    }

    /**
     * Standard pure sandboxed interpreter profile (`sandbox-v1`):
     * finite sandbox limits, reviewed stdlib surface, zero ambient I/O capabilities.
     */
    val SANDBOX_V1: CompatibilityProfile by lazy {
        CompatibilityProfile(
            id = SANDBOX_V1_ID,
            registryId = CORE_REGISTRY_ID,
            allowedFeatures = allCoreNonBaselineFeatures,
            allowedCapabilities = emptySet(),
            sandboxPolicy = SandboxPolicy.defaults(),
            includeStdlib = true,
        )
    }

    /**
     * Sandboxed interpreter profile explicitly granting metered `WRITE_OUTPUT` (e.g. `println`).
     */
    val SANDBOX_IO_V1: CompatibilityProfile by lazy {
        CompatibilityProfile(
            id = SANDBOX_IO_V1_ID,
            registryId = CORE_REGISTRY_ID,
            allowedFeatures = allCoreNonBaselineFeatures,
            allowedCapabilities = setOf("WRITE_OUTPUT"),
            sandboxPolicy = SandboxPolicy.defaults(),
            includeStdlib = true,
        )
    }

    /**
     * Minimal baseline profile permitting only baseline Int/Boolean/control-flow/functions and
     * packages/imports — useful for testing feature-set restriction diagnostics.
     */
    val BASELINE_PURE_V1: CompatibilityProfile by lazy {
        CompatibilityProfile(
            id = BASELINE_PURE_V1_ID,
            registryId = CORE_REGISTRY_ID,
            allowedFeatures = setOf("syntax.packages-imports", "syntax.visibility"),
            allowedCapabilities = emptySet(),
            sandboxPolicy = SandboxPolicy.defaults(),
            includeStdlib = true,
        )
    }

    private val builtIns: Map<String, CompatibilityProfile> by lazy {
        mapOf(
            SANDBOX_V1_ID to SANDBOX_V1,
            SANDBOX_IO_V1_ID to SANDBOX_IO_V1,
            BASELINE_PURE_V1_ID to BASELINE_PURE_V1,
        )
    }

    fun resolve(profileId: String): CompatibilityProfile =
        builtIns[profileId]
            ?: throw IllegalArgumentException(
                "Unknown Kotl compatibility profile '$profileId'. Available profiles: ${builtIns.keys.sorted().joinToString(", ")}"
            )

    fun allBuiltInIds(): List<String> = builtIns.keys.sorted()
}
