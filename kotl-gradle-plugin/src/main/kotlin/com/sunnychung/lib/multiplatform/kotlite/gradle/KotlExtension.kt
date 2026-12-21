package com.sunnychung.lib.multiplatform.kotlite.gradle

import org.gradle.api.Action
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.ProjectLayout
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import java.io.Serializable
import javax.inject.Inject

/**
 * Explicit memory-management (XMM) policy configuration (`kotl { embedded { memory { ... } } }`
 * and `kotl { profile("...") { memory { ... } } }`).
 *
 * All flags default to `false` (ordinary Kotl programs require no explicit memory syntax by default).
 * Enabling any flag enforces deterministic explicit intent diagnostics (`KOTL-XMM-101..103`).
 */
abstract class KotlMemoryPolicySpec @Inject constructor() {
    /** Equivalent to `-Xkotl-require-explicit-reclaim`. */
    abstract val requireExplicitReclaim: Property<Boolean>

    /** Equivalent to `-Xkotl-require-explicit-borrow`. */
    abstract val requireExplicitBorrow: Property<Boolean>

    /** Equivalent to `-Xkotl-require-explicit-surrender`. */
    abstract val requireExplicitSurrender: Property<Boolean>

    /** Apply explicitness checks to external dependency sources (mandatory safety checks ALWAYS apply). */
    abstract val applyToDependencies: Property<Boolean>

    init {
        requireExplicitReclaim.convention(false)
        requireExplicitBorrow.convention(false)
        requireExplicitSurrender.convention(false)
        applyToDependencies.convention(false)
    }

    /** Convenience shorthand equivalent to `-Xkotl-require-explicit-memory`. */
    fun requireExplicitMemory(enabled: Boolean = true) {
        requireExplicitReclaim.set(enabled)
        requireExplicitBorrow.set(enabled)
        requireExplicitSurrender.set(enabled)
    }
}

/** Embedded resource limits override (`limits { stackBytes = ...; applicationRamBytes = ... }`). */
abstract class KotlEmbeddedLimitsSpec @Inject constructor() {
    /** Optional narrowed stack budget in bytes (must be positive and <= target chip stack reservation). */
    abstract val stackBytes: Property<Long>

    /** Optional narrowed application RAM budget in bytes (must be positive and <= target chip usable SRAM). */
    abstract val applicationRamBytes: Property<Long>
}

/** Embedded language feature policy (`features { recursion = false; exceptions = false; floatingPoint = false }`). */
abstract class KotlEmbeddedFeaturesSpec @Inject constructor() {
    abstract val recursion: Property<Boolean>
    abstract val exceptions: Property<Boolean>
    abstract val floatingPoint: Property<Boolean>

    init {
        recursion.convention(false)
        exceptions.convention(false)
        floatingPoint.convention(false)
    }
}

/** Consumer/application verification profile configuration inside `kotl { profile("...") { ... } }`. */
abstract class KotlProfileSpec @Inject constructor(
    private val profileName: String,
    objects: ObjectFactory,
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

    /** Optional XMM explicitness policy applied during profile verification. */
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    fun memory(action: Action<KotlMemoryPolicySpec>) {
        action.execute(memory)
    }

    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) {
        memory.configure()
    }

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

/** RP2040 (Raspberry Pi Pico) embedded target settings inside `kotl { embedded { rp2040 { ... } } }`. */
abstract class KotlRp2040Spec @Inject constructor(layout: ProjectLayout, objects: ObjectFactory) {
    /** Kotlin entry function name lowered as `kotl_main` (default `"main"`). */
    abstract val entryFunction: Property<String>

    /** Post-link evidence scope: `"whole-image-strict"` (default) or `"application-only"`. */
    abstract val evidenceScope: Property<String>

    /** Explicitly named external SDK/RTOS components excluded when `evidenceScope = "application-only"`. */
    abstract val excludedExternalComponents: ListProperty<String>

    /** Explicit non-Kotl symbol prefixes belonging to [excludedExternalComponents] under `"application-only"`. */
    abstract val excludedExternalSymbolPrefixes: SetProperty<String>

    /** When true (default), `buildKotlRp2040` fails closed if Tier 1 Clang+lld post-link verification cannot run. */
    abstract val requireTier1PostLink: Property<Boolean>

    /** Path to a built Tier 2 Pico SDK UF2 binary for opt-in `flashKotlPico`. */
    abstract val uf2File: RegularFileProperty

    /** Explicit RP2040 BOOTSEL volume directory path for opt-in `flashKotlPico` (must contain `INFO_UF2.TXT`). */
    abstract val mountDirectory: DirectoryProperty

    /** When true, `flashKotlPico` validates the UF2 and BOOTSEL volume without copying any file. */
    abstract val dryRun: Property<Boolean>

    val limits: KotlEmbeddedLimitsSpec = objects.newInstance(KotlEmbeddedLimitsSpec::class.java)
    val features: KotlEmbeddedFeaturesSpec = objects.newInstance(KotlEmbeddedFeaturesSpec::class.java)
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    fun limits(action: Action<KotlEmbeddedLimitsSpec>) = action.execute(limits)
    fun limits(configure: KotlEmbeddedLimitsSpec.() -> Unit) = limits.configure()
    fun features(action: Action<KotlEmbeddedFeaturesSpec>) = action.execute(features)
    fun features(configure: KotlEmbeddedFeaturesSpec.() -> Unit) = features.configure()
    fun memory(action: Action<KotlMemoryPolicySpec>) = action.execute(memory)
    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) = memory.configure()

    init {
        entryFunction.convention("main")
        evidenceScope.convention("whole-image-strict")
        excludedExternalComponents.convention(emptyList())
        excludedExternalSymbolPrefixes.convention(emptySet())
        requireTier1PostLink.convention(true)
        uf2File.convention(layout.buildDirectory.file("kotl/rp2040/build-tier2/kotl_app.uf2"))
        dryRun.convention(false)
    }
}

/** RP2350 (Raspberry Pi Pico 2 — Arm Cortex-M33 or RISC-V Hazard3) embedded target settings. */
abstract class KotlRp2350Spec @Inject constructor(objects: ObjectFactory) {
    /** Kotlin entry function name lowered as `kotl_main` (default `"main"`). */
    abstract val entryFunction: Property<String>

    /** Core selection: `"arm"` (Cortex-M33, default) or `"riscv"` (Hazard3 RV32IMAC). */
    abstract val core: Property<String>

    /** Post-link evidence scope: `"whole-image-strict"` (default) or `"application-only"`. */
    abstract val evidenceScope: Property<String>

    abstract val excludedExternalComponents: ListProperty<String>
    abstract val excludedExternalSymbolPrefixes: SetProperty<String>
    abstract val requireTier1PostLink: Property<Boolean>

    val limits: KotlEmbeddedLimitsSpec = objects.newInstance(KotlEmbeddedLimitsSpec::class.java)
    val features: KotlEmbeddedFeaturesSpec = objects.newInstance(KotlEmbeddedFeaturesSpec::class.java)
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    fun limits(action: Action<KotlEmbeddedLimitsSpec>) = action.execute(limits)
    fun limits(configure: KotlEmbeddedLimitsSpec.() -> Unit) = limits.configure()
    fun features(action: Action<KotlEmbeddedFeaturesSpec>) = action.execute(features)
    fun features(configure: KotlEmbeddedFeaturesSpec.() -> Unit) = features.configure()
    fun memory(action: Action<KotlMemoryPolicySpec>) = action.execute(memory)
    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) = memory.configure()

    init {
        entryFunction.convention("main")
        core.convention("arm")
        evidenceScope.convention("whole-image-strict")
        excludedExternalComponents.convention(emptyList())
        excludedExternalSymbolPrefixes.convention(emptySet())
        requireTier1PostLink.convention(true)
    }
}

/** ESP32-C3 / ESP32-C6 (ESP-IDF v5.3.2) embedded component settings (strictly `application-only`). */
abstract class KotlEsp32Spec @Inject constructor(objects: ObjectFactory) {
    abstract val entryFunction: Property<String>
    abstract val boundedQueueCapacity: Property<Int>
    abstract val taskPriority: Property<Int>
    abstract val requireTier1PostLink: Property<Boolean>
    abstract val emitStandaloneIdfProject: Property<Boolean>

    val limits: KotlEmbeddedLimitsSpec = objects.newInstance(KotlEmbeddedLimitsSpec::class.java)
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    fun limits(action: Action<KotlEmbeddedLimitsSpec>) = action.execute(limits)
    fun limits(configure: KotlEmbeddedLimitsSpec.() -> Unit) = limits.configure()
    fun memory(action: Action<KotlMemoryPolicySpec>) = action.execute(memory)
    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) = memory.configure()

    init {
        entryFunction.convention("main")
        boundedQueueCapacity.convention(16)
        taskPriority.convention(5)
        requireTier1PostLink.convention(true)
        emitStandaloneIdfProject.convention(false)
    }
}

/** Embedded board target container inside `kotl { embedded { ... } }`. */
abstract class KotlEmbeddedSpec @Inject constructor(objects: ObjectFactory) {
    /** Global XMM explicitness policy defaults inherited by embedded targets (`kotl { embedded { memory { ... } } }`). */
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    /** Raspberry Pi Pico (RP2040) target configuration (`kotl { embedded { rp2040 { ... } } }`). */
    val rp2040: KotlRp2040Spec = objects.newInstance(KotlRp2040Spec::class.java)

    /** Raspberry Pi Pico 2 (RP2350 Arm / RISC-V) target configuration (`kotl { embedded { rp2350 { ... } } }`). */
    val rp2350: KotlRp2350Spec = objects.newInstance(KotlRp2350Spec::class.java)

    /** Espressif ESP32-C3 (ESP-IDF v5.3.2) component configuration (`kotl { embedded { esp32c3 { ... } } }`). */
    val esp32c3: KotlEsp32Spec = objects.newInstance(KotlEsp32Spec::class.java)

    /** Espressif ESP32-C6 (ESP-IDF v5.3.2) component configuration (`kotl { embedded { esp32c6 { ... } } }`). */
    val esp32c6: KotlEsp32Spec = objects.newInstance(KotlEsp32Spec::class.java)

    fun memory(action: Action<KotlMemoryPolicySpec>) = action.execute(memory)
    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) = memory.configure()

    fun rp2040(action: Action<KotlRp2040Spec>) = action.execute(rp2040)
    fun rp2040(configure: KotlRp2040Spec.() -> Unit) = rp2040.configure()

    fun rp2350(action: Action<KotlRp2350Spec>) = action.execute(rp2350)
    fun rp2350(configure: KotlRp2350Spec.() -> Unit) = rp2350.configure()

    fun esp32c3(action: Action<KotlEsp32Spec>) = action.execute(esp32c3)
    fun esp32c3(configure: KotlEsp32Spec.() -> Unit) = esp32c3.configure()

    fun esp32c6(action: Action<KotlEsp32Spec>) = action.execute(esp32c6)
    fun esp32c6(configure: KotlEsp32Spec.() -> Unit) = esp32c6.configure()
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

    /** Embedded native board targets (`kotl { embedded { rp2040 { ... } } }`). */
    val embedded: KotlEmbeddedSpec = objects.newInstance(KotlEmbeddedSpec::class.java)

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

    fun embedded(action: Action<KotlEmbeddedSpec>) {
        action.execute(embedded)
    }

    fun embedded(configure: KotlEmbeddedSpec.() -> Unit) {
        embedded.configure()
    }
}
