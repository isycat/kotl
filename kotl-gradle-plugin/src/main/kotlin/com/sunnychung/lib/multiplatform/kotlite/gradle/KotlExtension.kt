package com.sunnychung.lib.multiplatform.kotlite.gradle

import org.gradle.api.Action
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import java.io.Serializable
import javax.inject.Inject

/** Consumer/application verification profile configuration inside `kotl { profile("...") { ... } }`. */
abstract class KotlProfileSpec @Inject constructor(
    private val profileName: String,
) : Named {
    override fun getName(): String = profileName

    /** Base compatibility profile ID (defaults to this spec's name, e.g. `"sandbox-v1"`). */
    abstract val baseProfile: Property<String>

    /** Optional capability grants explicitly authorized for this profile (empty by default). */
    abstract val grantedCapabilities: SetProperty<String>

    /** Verification mode: `"selective"` (default) or `"full-reference"`. */
    abstract val verificationMode: Property<String>

    /** Optional entry expression checked alongside project modules. */
    abstract val entryExpression: Property<String>

    init {
        baseProfile.convention(profileName)
        grantedCapabilities.convention(emptySet())
        verificationMode.convention("selective")
    }
}

/** Single publication compatibility promise inside `kotl { compatibility { ... } }`. */
data class CompatibilityPromiseSpec(
    val profileId: String,
    val scope: String, // "public-api" or "selected-api"
    val selectedRootIds: List<String> = emptyList(),
    val grantedCapabilities: Set<String> = emptySet(),
    val testSnippets: List<String> = emptyList(),
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** Builder for customizing a single publication compatibility promise. */
class CompatibilityPromiseBuilder(
    private val profileId: String,
    private val scope: String,
    initialRoots: List<String> = emptyList(),
) {
    val selectedRootIds: MutableList<String> = initialRoots.toMutableList()
    val grantedCapabilities: MutableSet<String> = LinkedHashSet()
    val testSnippets: MutableList<String> = ArrayList()

    fun testSnippet(expression: String) {
        testSnippets += expression
    }

    fun grantCapability(capability: String) {
        grantedCapabilities += capability
    }

    internal fun build(): CompatibilityPromiseSpec = CompatibilityPromiseSpec(
        profileId = profileId,
        scope = scope,
        selectedRootIds = selectedRootIds.toList(),
        grantedCapabilities = grantedCapabilities.toSet(),
        testSnippets = testSnippets.toList(),
    )
}

/** Publication compatibility declaration block: `kotl { compatibility { interpreter("sandbox-v1") } }`. */
abstract class KotlCompatibilitySpec @Inject constructor() {
    abstract val promises: ListProperty<CompatibilityPromiseSpec>

    /**
     * Optional allowlist of Maven publication names that receive the generated `kotl.yaml` sidecar.
     * When empty, attaches to the sole publication in single-publication builds or JVM-matching
     * publications (`jvm`, `maven`, `mavenJava`) in multi-publication builds.
     */
    abstract val publicationNames: SetProperty<String>

    init {
        promises.convention(emptyList())
        publicationNames.convention(emptySet())
    }

    /** Declares a whole-library (`public-api`) compatibility promise for [profileId]. */
    fun interpreter(profileId: String) {
        promises.add(CompatibilityPromiseSpec(profileId = profileId, scope = "public-api"))
    }

    /** Declares a whole-library (`public-api`) compatibility promise for [profileId] with custom options. */
    fun interpreter(profileId: String, action: Action<CompatibilityPromiseBuilder>) {
        val builder = CompatibilityPromiseBuilder(profileId, "public-api")
        action.execute(builder)
        promises.add(builder.build())
    }

    /** Kotlin DSL overload for [interpreter]. */
    fun interpreter(profileId: String, configure: CompatibilityPromiseBuilder.() -> Unit) {
        val builder = CompatibilityPromiseBuilder(profileId, "public-api").apply(configure)
        promises.add(builder.build())
    }

    /** Declares a narrow (`selected-api`) compatibility promise covering explicit [rootIds]. */
    fun selectedApi(profileId: String, rootIds: List<String>) {
        promises.add(CompatibilityPromiseSpec(profileId = profileId, scope = "selected-api", selectedRootIds = rootIds))
    }

    /** Declares a narrow (`selected-api`) compatibility promise with custom options. */
    fun selectedApi(
        profileId: String,
        rootIds: List<String>,
        action: Action<CompatibilityPromiseBuilder>,
    ) {
        val builder = CompatibilityPromiseBuilder(profileId, "selected-api", rootIds)
        action.execute(builder)
        promises.add(builder.build())
    }

    /** Kotlin DSL overload for [selectedApi]. */
    fun selectedApi(
        profileId: String,
        rootIds: List<String>,
        configure: CompatibilityPromiseBuilder.() -> Unit,
    ) {
        val builder = CompatibilityPromiseBuilder(profileId, "selected-api", rootIds).apply(configure)
        promises.add(builder.build())
    }
}

/** Source verification, digest pinning, and archive ceiling settings inside `kotl { sourceVerification { ... } }`. */
abstract class KotlSourceVerificationSpec @Inject constructor() {
    /** When true, requires either a Gradle lockfile (`gradle.lockfile`) or explicit [trustedArchiveDigests] for every external dependency. */
    abstract val requireLockOrDigests: Property<Boolean>

    /** Consumer-controlled SHA-256 digests keyed by `"group:artifact:version"`. Mismatch fails hard. */
    abstract val trustedArchiveDigests: MapProperty<String, String>

    /** When true, validates optional published `kotl.yaml` sidecars against the resolved archive. */
    abstract val verifyManifestHints: Property<Boolean>

    /** When true (default), archive/file digest mismatch in a manifest sidecar fails hard rather than downgrading. */
    abstract val failOnManifestIntegrityMismatch: Property<Boolean>

    /** Archive safety ceilings. */
    abstract val maxCompressedBytes: Property<Long>
    abstract val maxExpandedBytes: Property<Long>
    abstract val maxExpansionRatio: Property<Double>
    abstract val maxEntryCount: Property<Int>

    init {
        requireLockOrDigests.convention(false)
        trustedArchiveDigests.convention(emptyMap())
        verifyManifestHints.convention(true)
        failOnManifestIntegrityMismatch.convention(true)
        maxCompressedBytes.convention(32L * 1024L * 1024L)
        maxExpandedBytes.convention(128L * 1024L * 1024L)
        maxExpansionRatio.convention(100.0)
        maxEntryCount.convention(20_000)
    }

    fun trustDigest(coordinates: String, sha256: String) {
        trustedArchiveDigests.put(coordinates, sha256)
    }
}

/** Root Gradle extension registered as `kotl` by [KotlGradlePlugin]. */
abstract class KotlExtension @Inject constructor(objects: ObjectFactory) {
    /** Local Kotlin source directories belonging to this project. */
    abstract val sourceDirectories: ConfigurableFileCollection

    /** Publication variant name recorded in emitted `kotl.yaml` manifests (default `"jvm-sources"`). */
    abstract val variantName: Property<String>

    /** Optional override of module coordinates (defaults to `"$group:$name:$version"`). */
    abstract val coordinates: Property<String>

    /** Whether to also include non-stdlib dependencies from standard `implementation` configuration (default `false`). */
    abstract val includeStandardImplementation: Property<Boolean>

    /** Named consumer verification profiles (`kotl { profile("sandbox-v1") { ... } }`). */
    val profiles: NamedDomainObjectContainer<KotlProfileSpec> =
        objects.domainObjectContainer(KotlProfileSpec::class.java)

    /** Publication compatibility promises (`kotl { compatibility { interpreter("sandbox-v1") } }`). */
    val compatibility: KotlCompatibilitySpec = objects.newInstance(KotlCompatibilitySpec::class.java)

    /** Source verification & digest pinning policy (`kotl { sourceVerification { ... } }`). */
    val sourceVerification: KotlSourceVerificationSpec = objects.newInstance(KotlSourceVerificationSpec::class.java)

    init {
        variantName.convention("jvm-sources")
        includeStandardImplementation.convention(false)
    }

    fun profile(name: String, action: Action<KotlProfileSpec>) {
        val existing = profiles.findByName(name)
        if (existing != null) {
            action.execute(existing)
        } else {
            profiles.create(name, action)
        }
    }

    fun profile(name: String, configure: KotlProfileSpec.() -> Unit = {}) {
        val existing = profiles.findByName(name)
        if (existing != null) {
            existing.configure()
        } else {
            profiles.create(name) { it.configure() }
        }
    }

    fun compatibility(action: Action<KotlCompatibilitySpec>) {
        action.execute(compatibility)
    }

    fun compatibility(configure: KotlCompatibilitySpec.() -> Unit) {
        compatibility.configure()
    }

    fun sourceVerification(action: Action<KotlSourceVerificationSpec>) {
        action.execute(sourceVerification)
    }

    fun sourceVerification(configure: KotlSourceVerificationSpec.() -> Unit) {
        sourceVerification.configure()
    }
}
