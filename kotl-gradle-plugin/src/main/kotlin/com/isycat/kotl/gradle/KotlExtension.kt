package com.isycat.kotl.gradle

import org.gradle.api.Action
import org.gradle.api.GradleException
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
import java.io.File
import java.io.Serializable
import javax.inject.Inject

/**
 * Explicit memory-management (XMM) policy configuration (`kotl { memory { ... } }`,
 * `kotl { embedded { memory { ... } } }`, and `kotl { profile("...") { memory { ... } } }`).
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

    /** Convenience shorthand equivalent to `-Xkotl-require-explicit-memory`. */
    fun requireExplicitMemory(enabled: Boolean = true) {
        requireExplicitReclaim.set(enabled)
        requireExplicitBorrow.set(enabled)
        requireExplicitSurrender.set(enabled)
    }
}

/**
 * Full `core-1` language feature policy DSL (`features { allow("types.uint"); deny("syntax.try-catch"); ... }`).
 *
 * Unset properties inherit from the enclosing parent scope (`kotl.features` -> `embedded.features` /
 * `profile.features` -> `<board>.features`). Unknown feature IDs and widening attempts fail at
 * Gradle configuration time.
 */
abstract class KotlFeaturesSpec @Inject constructor() {
    /** Optional explicit allowlist of `core-1` feature IDs (monotonically intersected with parent). */
    abstract val allowed: SetProperty<String>

    /** Explicit denylist of `core-1` feature IDs (monotonically unioned with parent). */
    abstract val denied: SetProperty<String>

    // Ergonomic toggles for high-impact feature groups (unset = inherit from parent/target)
    abstract val recursion: Property<Boolean>
    abstract val exceptions: Property<Boolean>
    abstract val floatingPoint: Property<Boolean>
    abstract val unsigned: Property<Boolean>
    abstract val generics: Property<Boolean>
    abstract val lambdas: Property<Boolean>
    abstract val delegation: Property<Boolean>
    abstract val nullable: Property<Boolean>
    abstract val strings: Property<Boolean>
    abstract val arrays: Property<Boolean>
    abstract val classes: Property<Boolean>

    init {
        allowed.convention(emptySet())
        denied.convention(emptySet())
    }

    /** Restricts permitted non-baseline features to the specified `core-1` IDs (validated immediately). */
    fun allow(vararg featureIds: String) {
        for (id in featureIds) {
            KotlPolicyResolver.validateFeatureId(id, "features.allow")
            allowed.add(id)
        }
    }

    /** Denies the specified `core-1` non-baseline feature IDs (validated immediately). */
    fun deny(vararg featureIds: String) {
        for (id in featureIds) {
            KotlPolicyResolver.validateFeatureId(id, "features.deny", allowBaseline = false)
            denied.add(id)
        }
    }
}

/** Embedded language feature policy (full [KotlFeaturesSpec] surface; backward-compatible subtype). */
abstract class KotlEmbeddedFeaturesSpec @Inject constructor() : KotlFeaturesSpec()

/**
 * Interpreter/sandbox resource limits DSL (`limits { steps = 500_000; callDepth = 48; ... }`).
 *
 * Distinguishes:
 * - **inherit** (property unset)
 * - **finite** (positive value; monotonically narrowed via `min` against parent)
 * - **explicitly unlimited** (`unlimitedSteps()`, `unlimitedCallDepth()`, `unlimited()`, etc.)
 *
 * Negative or zero values are rejected at Gradle configuration time.
 */
abstract class KotlInterpreterLimitsSpec @Inject constructor() {
    abstract val steps: Property<Long>
    abstract val hostWorkUnits: Property<Long>
    abstract val callDepth: Property<Int>
    abstract val allocationBytes: Property<Long>
    abstract val maxCollectionLength: Property<Int>
    abstract val outputBytes: Property<Long>
    abstract val timeoutMillis: Property<Long>

    fun unlimitedSteps() {
        steps.set(Long.MAX_VALUE)
    }

    fun unlimitedHostWorkUnits() {
        hostWorkUnits.set(Long.MAX_VALUE)
    }

    fun unlimitedCallDepth() {
        callDepth.set(Int.MAX_VALUE)
    }

    fun unlimitedAllocationBytes() {
        allocationBytes.set(Long.MAX_VALUE)
    }

    fun unlimitedCollectionLength() {
        maxCollectionLength.set(Int.MAX_VALUE)
    }

    fun unlimitedOutputBytes() {
        outputBytes.set(Long.MAX_VALUE)
    }

    fun unlimitedTimeout() {
        timeoutMillis.set(Long.MAX_VALUE)
    }

    /** Marks all interpreter limit fields in this scope as explicitly unlimited (still bounded by any parent ceiling). */
    fun unlimited() {
        unlimitedSteps()
        unlimitedHostWorkUnits()
        unlimitedCallDepth()
        unlimitedAllocationBytes()
        unlimitedCollectionLength()
        unlimitedOutputBytes()
        unlimitedTimeout()
    }
}

/** Embedded resource limits override (`limits { stackBytes = ...; applicationRamBytes = ... }`). */
abstract class KotlEmbeddedLimitsSpec @Inject constructor() {
    /** Optional narrowed stack budget in bytes (must be positive and <= target chip stack reservation & applicationRamBytes). */
    abstract val stackBytes: Property<Long>

    /** Optional narrowed application RAM budget in bytes (must be positive and <= target chip usable SRAM). */
    abstract val applicationRamBytes: Property<Long>
}

/**
 * Consumer-pinned local source directory substitutions (`kotl { substitutions { substitute("group:artifact", dir) } }`).
 *
 * Overrides an external Maven coordinate with a reviewed local directory while recording the
 * substitution explicitly in `provenance-lock.yaml` and `index-summary.yaml` (Source Deps §1.3).
 */
abstract class KotlSubstitutionsSpec @Inject constructor() {
    /** Map from `"group:artifact"` or `"group:artifact:version"` to absolute local source directory path. */
    abstract val localDirectories: MapProperty<String, String>

    init {
        localDirectories.convention(emptyMap())
    }

    fun substitute(coordinates: String, directory: File) {
        val trimmed = coordinates.trim()
        val parts = trimmed.split(':')
        if (parts.size !in 2..3 || parts.any { it.isBlank() }) {
            throw GradleException(
                "Invalid Kotl substitution coordinate '$coordinates' (expected 'group:artifact' or 'group:artifact:version')"
            )
        }
        KotlSourceResolver.validateCoordinateComponent(parts[0], "group", isGroup = true)
        KotlSourceResolver.validateCoordinateComponent(parts[1], "artifact")
        if (parts.size == 3) {
            KotlSourceResolver.validateCoordinateComponent(parts[2], "version")
        }
        localDirectories.put(trimmed, directory.toPath().toAbsolutePath().normalize().toString())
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

    /** Whether `generateKotlBundle<Profile>` emits zero-YAML Kotlin code (default `true`). */
    abstract val generateBundle: Property<Boolean>

    /** Package name of the generated Kotlin bundle object (default `"com.isycat.kotl.generated"`). */
    abstract val generatedPackage: Property<String>

    /** Object name of the generated Kotlin bundle (default `"Kotl<Profile>Modules"`). */
    abstract val generatedClassName: Property<String>

    /** Whether to automatically wire generated bundle sources into Kotlin/KMP `commonMain` or `main` (default `true`). */
    abstract val autoWireSourceSet: Property<Boolean>

    /** Optional explicit Kotlin source set name (e.g. `"commonMain"`, `"main"`, `"jvmMain"`) to wire generated sources into. */
    abstract val targetSourceSet: Property<String>

    /** Language feature allow/deny policy narrowed monotonically from `kotl.features`. */
    val features: KotlFeaturesSpec = objects.newInstance(KotlFeaturesSpec::class.java)

    /** Interpreter resource ceilings narrowed monotonically from `kotl.limits`. */
    val limits: KotlInterpreterLimitsSpec = objects.newInstance(KotlInterpreterLimitsSpec::class.java)

    /** Optional XMM explicitness policy applied during profile verification. */
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    fun features(action: Action<KotlFeaturesSpec>) = action.execute(features)
    fun features(configure: KotlFeaturesSpec.() -> Unit) = features.configure()

    fun limits(action: Action<KotlInterpreterLimitsSpec>) = action.execute(limits)
    fun limits(configure: KotlInterpreterLimitsSpec.() -> Unit) = limits.configure()

    fun memory(action: Action<KotlMemoryPolicySpec>) = action.execute(memory)
    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) = memory.configure()

    init {
        baseProfile.convention(profileName)
        grantedCapabilities.convention(emptySet())
        verificationMode.convention("selective")
        generateBundle.convention(true)
        generatedPackage.convention("com.isycat.kotl.generated")
        generatedClassName.convention(
            "Kotl" + profileName.split(Regex("[^a-zA-Z0-9]+"))
                .filter { it.isNotEmpty() }
                .joinToString("") { part -> part.replaceFirstChar { it.uppercaseChar() } } + "Modules"
        )
        autoWireSourceSet.convention(true)
    }
}

/** Single publication compatibility promise inside `kotl { compatibility { ... } }`. */
data class CompatibilityPromiseSpec(
    val profileId: String,
    val scope: String, // "public-api" or "selected-api"
    val selectedRootIds: List<String> = emptyList(),
    val grantedCapabilities: Set<String> = emptySet(),
    val testSnippets: List<String> = emptyList(),
    val conditionalAssumptions: List<String> = emptyList(),
    val promiseKind: String = "interpreter", // "interpreter", "common", "embedded", "selected-api"
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** Builder for customizing a single publication compatibility promise. */
class CompatibilityPromiseBuilder(
    private val profileId: String,
    private val scope: String,
    private val promiseKind: String = "interpreter",
    initialRoots: List<String> = emptyList(),
    initialAssumptions: List<String> = emptyList(),
) {
    val selectedRootIds: MutableList<String> = initialRoots.toMutableList()
    val grantedCapabilities: MutableSet<String> = LinkedHashSet()
    val testSnippets: MutableList<String> = ArrayList()
    val conditionalAssumptions: MutableList<String> = initialAssumptions.toMutableList()

    fun testSnippet(expression: String) {
        testSnippets += expression
    }

    fun grantCapability(capability: String) {
        grantedCapabilities += capability
    }

    /** Records an explicit conditional requirement (e.g. binding contract or input bound) per Source Deps §6.4. */
    fun assumption(note: String) {
        val trimmed = note.trim()
        if (trimmed.isEmpty()) {
            throw GradleException("Compatibility promise assumption must not be blank")
        }
        conditionalAssumptions += trimmed
    }

    /** Records a required device/host binding name as a conditional publication assumption. */
    fun requireBinding(bindingName: String) {
        val trimmed = bindingName.trim()
        if (trimmed.isEmpty()) {
            throw GradleException("Compatibility promise requireBinding name must not be blank")
        }
        conditionalAssumptions += "binding:$trimmed"
    }

    /** Records a required caller-supplied input bound as a conditional publication assumption. */
    fun requireInputBound(boundDescription: String) {
        val trimmed = boundDescription.trim()
        if (trimmed.isEmpty()) {
            throw GradleException("Compatibility promise requireInputBound description must not be blank")
        }
        conditionalAssumptions += "input-bound:$trimmed"
    }

    internal fun build(): CompatibilityPromiseSpec = CompatibilityPromiseSpec(
        profileId = profileId,
        scope = scope,
        selectedRootIds = selectedRootIds.toList(),
        grantedCapabilities = grantedCapabilities.toSet(),
        testSnippets = testSnippets.toList(),
        conditionalAssumptions = conditionalAssumptions.distinct(),
        promiseKind = promiseKind,
    )
}

/** Publication compatibility declaration block: `kotl { compatibility { interpreter("sandbox-v1"); common(); embedded() } }`. */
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

    /** Declares a whole-library (`public-api`) interpreter compatibility promise for [profileId]. */
    fun interpreter(profileId: String) {
        promises.add(CompatibilityPromiseSpec(profileId = profileId, scope = "public-api", promiseKind = "interpreter"))
    }

    /** Declares a whole-library (`public-api`) interpreter compatibility promise for [profileId] with custom options. */
    fun interpreter(profileId: String, action: Action<CompatibilityPromiseBuilder>) {
        val builder = CompatibilityPromiseBuilder(profileId, "public-api", "interpreter")
        action.execute(builder)
        promises.add(builder.build())
    }

    /** Kotlin DSL overload for [interpreter]. */
    fun interpreter(profileId: String, configure: CompatibilityPromiseBuilder.() -> Unit) {
        val builder = CompatibilityPromiseBuilder(profileId, "public-api", "interpreter").apply(configure)
        promises.add(builder.build())
    }

    /** Declares a portable common-Kotlin (`common-v1`) whole-library compatibility promise. */
    fun common(profileId: String = "common-v1") {
        promises.add(CompatibilityPromiseSpec(profileId = profileId, scope = "public-api", promiseKind = "common"))
    }

    /** Declares a portable common-Kotlin compatibility promise with custom options. */
    fun common(profileId: String = "common-v1", action: Action<CompatibilityPromiseBuilder>) {
        val builder = CompatibilityPromiseBuilder(profileId, "public-api", "common")
        action.execute(builder)
        promises.add(builder.build())
    }

    /** Kotlin DSL overload for [common]. */
    fun common(profileId: String = "common-v1", configure: CompatibilityPromiseBuilder.() -> Unit) {
        val builder = CompatibilityPromiseBuilder(profileId, "public-api", "common").apply(configure)
        promises.add(builder.build())
    }

    /**
     * Declares an embedded-compatible library promise (Source Deps §6.4): verifies against the strict
     * no-float/no-exception embedded profile and records conditional final-link storage verification
     * assumptions in the published manifest.
     */
    fun embedded(profileId: String = "embedded-strict-v1") {
        promises.add(
            CompatibilityPromiseSpec(
                profileId = profileId,
                scope = "public-api",
                conditionalAssumptions = listOf("requires-final-link-storage-and-stack-verification"),
                promiseKind = "embedded",
            )
        )
    }

    /** Declares an embedded-compatible library promise with explicit conditional assumptions/bindings. */
    fun embedded(profileId: String = "embedded-strict-v1", action: Action<CompatibilityPromiseBuilder>) {
        val builder = CompatibilityPromiseBuilder(
            profileId = profileId,
            scope = "public-api",
            promiseKind = "embedded",
            initialAssumptions = listOf("requires-final-link-storage-and-stack-verification"),
        )
        action.execute(builder)
        promises.add(builder.build())
    }

    /** Kotlin DSL overload for [embedded]. */
    fun embedded(profileId: String = "embedded-strict-v1", configure: CompatibilityPromiseBuilder.() -> Unit) {
        val builder = CompatibilityPromiseBuilder(
            profileId = profileId,
            scope = "public-api",
            promiseKind = "embedded",
            initialAssumptions = listOf("requires-final-link-storage-and-stack-verification"),
        ).apply(configure)
        promises.add(builder.build())
    }

    /** Declares a narrow (`selected-api`) compatibility promise covering explicit [rootIds]. */
    fun selectedApi(profileId: String, rootIds: List<String>) {
        promises.add(
            CompatibilityPromiseSpec(
                profileId = profileId,
                scope = "selected-api",
                selectedRootIds = rootIds,
                promiseKind = "selected-api",
            )
        )
    }

    /** Declares a narrow (`selected-api`) compatibility promise with custom options. */
    fun selectedApi(
        profileId: String,
        rootIds: List<String>,
        action: Action<CompatibilityPromiseBuilder>,
    ) {
        val builder = CompatibilityPromiseBuilder(profileId, "selected-api", "selected-api", rootIds)
        action.execute(builder)
        promises.add(builder.build())
    }

    /** Kotlin DSL overload for [selectedApi]. */
    fun selectedApi(
        profileId: String,
        rootIds: List<String>,
        configure: CompatibilityPromiseBuilder.() -> Unit,
    ) {
        val builder = CompatibilityPromiseBuilder(profileId, "selected-api", "selected-api", rootIds).apply(configure)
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
        boundedQueueCapacity.convention(16)
        taskPriority.convention(5)
        requireTier1PostLink.convention(true)
        emitStandaloneIdfProject.convention(false)
    }
}

/** Bare-metal keyboard/controller MCU target settings (`:board-mcus` — Drop CTRL v1/v2 & dittoKEYS boards). */
abstract class KotlKeyboardMcuSpec @Inject constructor(objects: ObjectFactory) {
    /** Kotlin entry function name lowered as `kotl_main` (default `"main"`). */
    abstract val entryFunction: Property<String>

    /** Post-link evidence scope: `"whole-image-strict"` (default) or `"application-only"`. */
    abstract val evidenceScope: Property<String>

    abstract val excludedExternalComponents: ListProperty<String>
    abstract val excludedExternalSymbolPrefixes: SetProperty<String>

    /** When true (default), fails closed if Tier 1 Clang + ld.lld post-link & bootloader verification cannot run. */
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
        evidenceScope.convention("whole-image-strict")
        excludedExternalComponents.convention(emptyList())
        excludedExternalSymbolPrefixes.convention(emptySet())
        requireTier1PostLink.convention(true)
    }
}

/** Embedded board target container inside `kotl { embedded { ... } }`. */
abstract class KotlEmbeddedSpec @Inject constructor(objects: ObjectFactory) {
    /** Shared embedded limits inherited & monotonically narrowed by all board targets. */
    val limits: KotlEmbeddedLimitsSpec = objects.newInstance(KotlEmbeddedLimitsSpec::class.java)

    /** Shared embedded feature policy inherited & monotonically narrowed by all board targets. */
    val features: KotlEmbeddedFeaturesSpec = objects.newInstance(KotlEmbeddedFeaturesSpec::class.java)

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

    /** Drop CTRL v1 (Microchip ATSAMD51J18A, Cortex-M4) bare-metal target (`kotl { embedded { dropCtrlV1 { ... } } }`). */
    val dropCtrlV1: KotlKeyboardMcuSpec = objects.newInstance(KotlKeyboardMcuSpec::class.java)

    /** Drop CTRL v2 (STM32F303, Cortex-M4 + TinyUF2) bare-metal target (`kotl { embedded { dropCtrlV2 { ... } } }`). */
    val dropCtrlV2: KotlKeyboardMcuSpec = objects.newInstance(KotlKeyboardMcuSpec::class.java)

    /** GMMK Pro Rev1 (STM32F303xC, Cortex-M4) bare-metal target (`kotl { embedded { gmmkProRev1 { ... } } }`). */
    val gmmkProRev1: KotlKeyboardMcuSpec = objects.newInstance(KotlKeyboardMcuSpec::class.java)

    /** GMMK Pro Rev2 (WB32F3G71, Cortex-M3) bare-metal target (`kotl { embedded { gmmkProRev2 { ... } } }`). */
    val gmmkProRev2: KotlKeyboardMcuSpec = objects.newInstance(KotlKeyboardMcuSpec::class.java)

    /** Ajazz AK820 Pro main MCU (SN32F290, Cortex-M0) bare-metal target (`kotl { embedded { ak820Pro { ... } } }`). */
    val ak820Pro: KotlKeyboardMcuSpec = objects.newInstance(KotlKeyboardMcuSpec::class.java)

    /** Ajazz AK820 Pro radio MCU (CH582F, RISC-V RV32IMAC) bare-metal target (`kotl { embedded { ak820ProRadio { ... } } }`). */
    val ak820ProRadio: KotlKeyboardMcuSpec = objects.newInstance(KotlKeyboardMcuSpec::class.java)

    fun limits(action: Action<KotlEmbeddedLimitsSpec>) = action.execute(limits)
    fun limits(configure: KotlEmbeddedLimitsSpec.() -> Unit) = limits.configure()

    fun features(action: Action<KotlEmbeddedFeaturesSpec>) = action.execute(features)
    fun features(configure: KotlEmbeddedFeaturesSpec.() -> Unit) = features.configure()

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

    fun dropCtrlV1(action: Action<KotlKeyboardMcuSpec>) = action.execute(dropCtrlV1)
    fun dropCtrlV1(configure: KotlKeyboardMcuSpec.() -> Unit) = dropCtrlV1.configure()

    fun dropCtrlV2(action: Action<KotlKeyboardMcuSpec>) = action.execute(dropCtrlV2)
    fun dropCtrlV2(configure: KotlKeyboardMcuSpec.() -> Unit) = dropCtrlV2.configure()

    fun gmmkProRev1(action: Action<KotlKeyboardMcuSpec>) = action.execute(gmmkProRev1)
    fun gmmkProRev1(configure: KotlKeyboardMcuSpec.() -> Unit) = gmmkProRev1.configure()

    fun gmmkProRev2(action: Action<KotlKeyboardMcuSpec>) = action.execute(gmmkProRev2)
    fun gmmkProRev2(configure: KotlKeyboardMcuSpec.() -> Unit) = gmmkProRev2.configure()

    fun ak820Pro(action: Action<KotlKeyboardMcuSpec>) = action.execute(ak820Pro)
    fun ak820Pro(configure: KotlKeyboardMcuSpec.() -> Unit) = ak820Pro.configure()

    fun ak820ProRadio(action: Action<KotlKeyboardMcuSpec>) = action.execute(ak820ProRadio)
    fun ak820ProRadio(configure: KotlKeyboardMcuSpec.() -> Unit) = ak820ProRadio.configure()
}

/** Root Gradle extension registered as `kotl` by [KotlGradlePlugin]. */
abstract class KotlExtension @Inject constructor(objects: ObjectFactory) {
    /** Local Kotlin source directories belonging to this project. */
    abstract val sourceDirectories: ConfigurableFileCollection

    /** Publication variant name recorded in emitted `kotl.yaml` manifests (default `"jvm-sources"`). */
    abstract val variantName: Property<String>

    /** Optional override of module coordinates (defaults to `"$group:$name:$version"`). */
    abstract val coordinates: Property<String>

    /** Whether to also include non-stdlib dependencies from standard `implementation` configuration (default `false` in mixed projects, `true` in Kotl-only projects). */
    abstract val includeStandardImplementation: Property<Boolean>

    /** Top-level language feature policy inherited & monotonically narrowed by all profiles and embedded targets. */
    val features: KotlFeaturesSpec = objects.newInstance(KotlFeaturesSpec::class.java)

    /** Top-level interpreter resource limits inherited & monotonically narrowed by all profiles. */
    val limits: KotlInterpreterLimitsSpec = objects.newInstance(KotlInterpreterLimitsSpec::class.java)

    /** Top-level XMM memory explicitness policy inherited & monotonically narrowed by all profiles and embedded targets. */
    val memory: KotlMemoryPolicySpec = objects.newInstance(KotlMemoryPolicySpec::class.java)

    /** Consumer-pinned local directory substitutions recorded in provenance reports. */
    val substitutions: KotlSubstitutionsSpec = objects.newInstance(KotlSubstitutionsSpec::class.java)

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

    fun features(action: Action<KotlFeaturesSpec>) = action.execute(features)
    fun features(configure: KotlFeaturesSpec.() -> Unit) = features.configure()

    fun limits(action: Action<KotlInterpreterLimitsSpec>) = action.execute(limits)
    fun limits(configure: KotlInterpreterLimitsSpec.() -> Unit) = limits.configure()

    fun memory(action: Action<KotlMemoryPolicySpec>) = action.execute(memory)
    fun memory(configure: KotlMemoryPolicySpec.() -> Unit) = memory.configure()

    fun substitutions(action: Action<KotlSubstitutionsSpec>) = action.execute(substitutions)
    fun substitutions(configure: KotlSubstitutionsSpec.() -> Unit) = substitutions.configure()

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
