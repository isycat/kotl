package com.isycat.kotl.gradle

import com.isycat.kotl.board.pico.BoardTargetDefinition
import com.isycat.kotl.board.pico.EvidenceScope
import com.isycat.kotl.model.MemoryExplicitnessPolicy
import com.isycat.kotl.model.SandboxPolicy
import com.isycat.kotl.tooling.v1.FeatureBitSet
import com.isycat.kotl.tooling.v1.FeatureRegistry
import com.isycat.kotl.tooling.v1.KotlFrontendV1
import org.gradle.api.GradleException
import java.io.Serializable
import java.util.Locale

/**
 * Immutable, configuration-cache-safe resolved feature policy produced by monotonically narrowing
 * `kotl.features` -> `embedded.features` / `profile.features` -> `<target>.features`.
 *
 * [explicitAllowed] is nullable by design:
 * - `null` = no explicit allowlist configured (inherit all features of the base profile minus [denied]).
 * - `emptySet()` = explicitly restricted to zero non-baseline features (baseline-only; NEVER fails open!).
 */
data class ResolvedFeaturePolicy(
    val explicitAllowed: Set<String>?,
    val denied: Set<String>,
    val allowRecursion: Boolean?,
    val allowExceptions: Boolean?,
    val allowFloatingPoint: Boolean?,
    val origins: Map<String, String>,
) : Serializable {
    val hasRestrictions: Boolean
        get() = explicitAllowed != null || denied.isNotEmpty()

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * Immutable, configuration-cache-safe resolved interpreter resource limits produced by
 * monotonically narrowing `kotl.limits` -> `profile.limits` (`min` per field; child cannot widen parent).
 */
data class ResolvedInterpreterLimits(
    val steps: Long?,
    val hostWorkUnits: Long?,
    val callDepth: Int?,
    val allocationBytes: Long?,
    val maxCollectionLength: Int?,
    val outputBytes: Long?,
    val timeoutMillis: Long?,
    val origins: Map<String, String>,
) : Serializable {
    fun isEmpty(): Boolean =
        steps == null &&
            hostWorkUnits == null &&
            callDepth == null &&
            allocationBytes == null &&
            maxCollectionLength == null &&
            outputBytes == null &&
            timeoutMillis == null

    fun applyTo(base: SandboxPolicy): SandboxPolicy {
        if (isEmpty()) return base
        return base.narrow {
            this@ResolvedInterpreterLimits.steps?.let { steps = it }
            this@ResolvedInterpreterLimits.hostWorkUnits?.let { hostWorkUnits = it }
            this@ResolvedInterpreterLimits.callDepth?.let { callDepth = it }
            this@ResolvedInterpreterLimits.allocationBytes?.let { allocationBytes = it }
            this@ResolvedInterpreterLimits.maxCollectionLength?.let { maxCollectionLength = it }
            this@ResolvedInterpreterLimits.outputBytes?.let { outputBytes = it }
            this@ResolvedInterpreterLimits.timeoutMillis?.let { timeoutMillis = it }
        }
    }

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * Immutable, configuration-cache-safe resolved embedded memory limits (`stackBytes`, `applicationRamBytes`).
 */
data class ResolvedEmbeddedLimits(
    val stackBytes: Long?,
    val applicationRamBytes: Long?,
    val origins: Map<String, String>,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * Configuration-time policy validator and monotonic narrowing resolver implementing Design §3:
 * - Rejects unknown `core-1` feature IDs, denying baseline features, transitive `implies`
 *   allow/deny conflicts, child widening attempts (for features, limits, and XMM memory flags),
 *   negative/zero limits, misaligned/conflicting embedded stack/RAM limits, and unsafe identifiers.
 */
internal object KotlPolicyResolver {

    val UNSIGNED_FEATURES: Set<String> = setOf(
        "types.ubyte",
        "types.ushort",
        "types.uint",
        "types.ulong",
        "types.unsigned-array",
    )
    val FLOAT_FEATURES: Set<String> = setOf("types.float", "types.double")
    val EXCEPTION_FEATURES: Set<String> = setOf("syntax.try-catch")
    val RECURSION_FEATURES: Set<String> = setOf("calls.recursion")
    val LAMBDA_FEATURES: Set<String> = setOf("calls.lambda", "calls.capturing-lambda", "types.function-types")
    val NULLABLE_FEATURES: Set<String> = setOf("types.nullable", "checks.null-assertion")
    val STRING_FEATURES: Set<String> = setOf("types.string", "syntax.string-template")
    val ARRAY_FEATURES: Set<String> = setOf(
        "types.array",
        "types.primitive-array",
        "types.int-array",
        "types.byte-array",
        "types.unsigned-array",
    )
    val CLASS_FEATURES: Set<String> = setOf(
        "syntax.class",
        "syntax.data-class",
        "syntax.sealed-class",
        "syntax.enum-class",
        "syntax.value-class",
        "syntax.secondary-constructor",
    )

    private val KOTLIN_HARD_KEYWORDS: Set<String> = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if",
        "in", "interface", "is", "null", "object", "package", "return", "super", "this",
        "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
    )

    private val IDENT_SEGMENT_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    fun validateFeatureId(
        featureId: String,
        context: String,
        allowBaseline: Boolean = true,
        registry: FeatureRegistry = KotlFrontendV1.coreFeatureRegistry,
    ) {
        val desc = registry.descriptor(featureId)
            ?: throw GradleException(
                "Unknown Kotl feature ID '$featureId' in $context (registry '${registry.id}'). " +
                    "Valid feature IDs include: ${registry.descriptors.filter { !it.baseline }.take(10).joinToString(", ") { it.id }}, ..."
            )
        if (!allowBaseline && desc.baseline) {
            throw GradleException(
                "Cannot deny baseline language feature '$featureId' in $context; baseline features are always available"
            )
        }
    }

    fun validateKotlinPackage(pkg: String, context: String) {
        if (pkg.isBlank()) {
            throw GradleException("Kotl $context package name must not be blank")
        }
        val segments = pkg.split('.')
        for (seg in segments) {
            if (!IDENT_SEGMENT_REGEX.matches(seg) || seg in KOTLIN_HARD_KEYWORDS || seg.all { it == '_' }) {
                throw GradleException("Invalid Kotlin package segment '$seg' in $context ('$pkg')")
            }
        }
    }

    fun validateKotlinClassName(name: String, context: String) {
        if (!IDENT_SEGMENT_REGEX.matches(name) || name in KOTLIN_HARD_KEYWORDS || name.all { it == '_' }) {
            throw GradleException("Invalid Kotlin object/class name '$name' in $context")
        }
    }

    fun validateProfileName(profileName: String) {
        val trimmed = profileName.trim()
        if (trimmed.isEmpty() || trimmed == "." || trimmed == ".." || '/' in trimmed || '\\' in trimmed) {
            throw GradleException(
                "Invalid Kotl profile name '$profileName': must be non-empty and must not be '.', '..', or contain path separators"
            )
        }
        val pascal = profileName.split(Regex("[^a-zA-Z0-9]+")).filter { it.isNotEmpty() }.joinToString("")
        if (pascal.isEmpty()) {
            throw GradleException("Invalid Kotl profile name '$profileName': must contain at least one ASCII alphanumeric character")
        }
    }

    /**
     * Resolves a chain of `(originName, KotlFeaturesSpec)` from parent to child with strict
     * configuration-time validation, reverse-implication closure on denials, and monotonic narrowing.
     */
    fun resolveFeatures(
        chain: List<Pair<String, KotlFeaturesSpec>>,
        registry: FeatureRegistry = KotlFrontendV1.coreFeatureRegistry,
    ): ResolvedFeaturePolicy {
        var effectiveAllowed: Set<String>? = null
        val effectiveDenied = LinkedHashSet<String>()
        var effRecursion: Boolean? = null
        var effExceptions: Boolean? = null
        var effFloatingPoint: Boolean? = null
        val origins = LinkedHashMap<String, String>()

        fun expandDeniedWithReverseImplies(deniedSet: Set<String>): Set<String> {
            if (deniedSet.isEmpty()) return emptySet()
            val deniedBits = registry.compact(deniedSet, includeBaseline = false)
            val expanded = LinkedHashSet<String>(deniedSet)
            for (desc in registry.descriptors) {
                if (desc.baseline) continue
                val implied = registry.compact(listOf(desc.id), includeBaseline = false)
                if ((implied intersect deniedBits).isNotEmpty()) {
                    expanded += desc.id
                }
            }
            return expanded
        }

        for ((origin, spec) in chain) {
            val allowedRaw = spec.allowed.get()
            val deniedRaw = spec.denied.get()
            for (fid in allowedRaw) validateFeatureId(fid, "$origin.features.allowed", allowBaseline = true, registry = registry)
            for (fid in deniedRaw) validateFeatureId(fid, "$origin.features.denied", allowBaseline = false, registry = registry)

            val localDenied = LinkedHashSet<String>(deniedRaw)
            val localExplicitTrue = LinkedHashSet<String>()

            fun applyToggle(name: String, value: Boolean?, featureIds: Set<String>) {
                if (value == null) return
                if (!value) {
                    localDenied += featureIds
                    origins["feature.$name"] = "$origin (denied)"
                } else {
                    localExplicitTrue += featureIds
                    origins.putIfAbsent("feature.$name", "$origin (requested)")
                }
            }

            applyToggle("recursion", spec.recursion.orNull, RECURSION_FEATURES)
            applyToggle("exceptions", spec.exceptions.orNull, EXCEPTION_FEATURES)
            applyToggle("floatingPoint", spec.floatingPoint.orNull, FLOAT_FEATURES)
            applyToggle("unsigned", spec.unsigned.orNull, UNSIGNED_FEATURES)
            applyToggle("generics", spec.generics.orNull, setOf("types.generics"))
            applyToggle("lambdas", spec.lambdas.orNull, LAMBDA_FEATURES)
            applyToggle("delegation", spec.delegation.orNull, setOf("syntax.delegation"))
            applyToggle("nullable", spec.nullable.orNull, NULLABLE_FEATURES)
            applyToggle("strings", spec.strings.orNull, STRING_FEATURES)
            applyToggle("arrays", spec.arrays.orNull, ARRAY_FEATURES)
            applyToggle("classes", spec.classes.orNull, CLASS_FEATURES)

            val localRequested = allowedRaw + localExplicitTrue
            // Reject intra-spec conflict including transitive `implies` closure (e.g. allow(capturing-lambda) + deny(lambda))
            if (localRequested.isNotEmpty() && localDenied.isNotEmpty()) {
                val reqBits = registry.compact(localRequested, includeBaseline = false)
                val denBits = registry.compact(localDenied, includeBaseline = false)
                val conflictBits = reqBits intersect denBits
                if (conflictBits.isNotEmpty()) {
                    throw GradleException(
                        "Conflicting feature policy in $origin.features: features both allowed (directly or via implies) and denied: " +
                            conflictBits.toSortedIds(registry).joinToString(", ")
                    )
                }
            }

            // Reject child widening parent:
            // 1. Child cannot re-enable any feature denied (directly or via reverse-implies) by parent.
            val parentDeniedExpanded = expandDeniedWithReverseImplies(effectiveDenied)
            if (localRequested.isNotEmpty() && parentDeniedExpanded.isNotEmpty()) {
                val reqBits = registry.compact(localRequested, includeBaseline = false)
                val parentDenBits = registry.compact(parentDeniedExpanded, includeBaseline = false)
                val widening = reqBits intersect parentDenBits
                if (widening.isNotEmpty()) {
                    throw GradleException(
                        "Policy widening violation in $origin.features: child cannot re-enable features denied by parent: " +
                            widening.toSortedIds(registry).joinToString(", ")
                    )
                }
            }
            // 2. Child boolean toggle=true cannot re-enable a feature excluded by parent's explicit allowlist!
            if (effectiveAllowed != null && localExplicitTrue.isNotEmpty()) {
                val outsideParent = localExplicitTrue.filter { it !in effectiveAllowed }
                if (outsideParent.isNotEmpty()) {
                    throw GradleException(
                        "Policy widening violation in $origin.features: child cannot enable features outside parent allowlist: " +
                            outsideParent.sorted().joinToString(", ")
                    )
                }
            }

            if (effectiveAllowed != null && allowedRaw.isNotEmpty()) {
                effectiveAllowed = effectiveAllowed.intersect(allowedRaw)
                origins["features.allowed"] = "$origin (intersected)"
            } else if (allowedRaw.isNotEmpty()) {
                effectiveAllowed = allowedRaw.toSet()
                origins["features.allowed"] = origin
            }

            effectiveDenied += localDenied
            if (localDenied.isNotEmpty()) {
                origins["features.denied"] = origin
            }

            fun narrowToggle(label: String, parentVal: Boolean?, childVal: Boolean?): Boolean? {
                if (childVal == null) return parentVal
                if (parentVal == false && childVal == true) {
                    throw GradleException(
                        "Policy widening violation in $origin.features.$label: parent disabled '$label', child cannot re-enable it"
                    )
                }
                return if (parentVal == false || !childVal) false else true
            }
            effRecursion = narrowToggle("recursion", effRecursion, spec.recursion.orNull)
            effExceptions = narrowToggle("exceptions", effExceptions, spec.exceptions.orNull)
            effFloatingPoint = narrowToggle("floatingPoint", effFloatingPoint, spec.floatingPoint.orNull)
        }

        val finalDenied = expandDeniedWithReverseImplies(effectiveDenied)
        val finalAllowed: Set<String>? = effectiveAllowed?.let { allowedSet ->
            allowedSet.filter { fid ->
                fid !in finalDenied &&
                    (finalDenied.isEmpty() || (registry.compact(listOf(fid), false) intersect registry.compact(finalDenied, false)).isEmpty())
            }.sorted().toSet()
        }
        return ResolvedFeaturePolicy(
            explicitAllowed = finalAllowed,
            denied = finalDenied.sorted().toSet(),
            allowRecursion = effRecursion,
            allowExceptions = effExceptions,
            allowFloatingPoint = effFloatingPoint,
            origins = origins,
        )
    }

    /**
     * Validates an embedded board target's resolved limits, features, and evidence scope
     * **at Gradle configuration time** (Design §3: fail fast before any task runs!).
     */
    fun validateEmbeddedTargetConfig(
        dslOrigin: String,
        baseDef: BoardTargetDefinition,
        limits: ResolvedEmbeddedLimits,
        features: ResolvedFeaturePolicy,
        evidenceScope: String? = null,
        excludedExternalComponents: List<String> = emptyList(),
        excludedExternalSymbolPrefixes: Set<String> = emptySet(),
        minStackBytes: Long = 1L,
    ) {
        // Feature prohibitions on strict no-float / bounded-stack embedded targets (including via allow(...))
        val allowed = features.explicitAllowed.orEmpty()
        if (baseDef.noFloat && (features.allowFloatingPoint == true || "types.float" in allowed || "types.double" in allowed)) {
            throw GradleException(
                "Configured $dslOrigin features.floatingPoint = true is forbidden on no-float embedded target '${baseDef.boardId}' (${baseDef.chip})."
            )
        }
        if (features.allowRecursion == true || "calls.recursion" in allowed) {
            throw GradleException(
                "Configured $dslOrigin features.recursion = true is forbidden on strict bounded-stack embedded target '${baseDef.boardId}' (${baseDef.chip})."
            )
        }
        if (features.allowExceptions == true || "syntax.try-catch" in allowed) {
            throw GradleException(
                "Configured $dslOrigin features.exceptions = true is forbidden on strict bounded-stack embedded target '${baseDef.boardId}' (${baseDef.chip})."
            )
        }

        // Stack & application RAM limits against chip reservations + alignment + sublimit consistency
        val usableSram = baseDef.sramSizeBytes - baseDef.boardReservedRamBytes
        val maxStackCeiling = if (baseDef.allowWholeImageStrict) baseDef.mainStackReservationBytes else usableSram
        val customStack = limits.stackBytes
        if (customStack != null) {
            if (customStack < minStackBytes || customStack > maxStackCeiling) {
                throw GradleException(
                    "Configured $dslOrigin.limits.stackBytes ($customStack B) must be in $minStackBytes..$maxStackCeiling B for ${baseDef.boardId}"
                )
            }
            if (baseDef.stackAlignmentBytes > 0L && (customStack % baseDef.stackAlignmentBytes) != 0L) {
                throw GradleException(
                    "Configured $dslOrigin.limits.stackBytes ($customStack B) must be ${baseDef.stackAlignmentBytes}-byte aligned for ${baseDef.boardId}"
                )
            }
        }
        val customAppRam = limits.applicationRamBytes
        if (customAppRam != null && (customAppRam <= 0L || customAppRam > usableSram)) {
            throw GradleException(
                "Configured $dslOrigin.limits.applicationRamBytes ($customAppRam B) must be in 1..$usableSram B for ${baseDef.boardId}"
            )
        }
        val effectiveStack = customStack ?: baseDef.mainStackReservationBytes
        val effectiveAppRam = customAppRam ?: usableSram
        if (effectiveStack > effectiveAppRam) {
            throw GradleException(
                "Conflicting $dslOrigin memory limits: effective stackBytes ($effectiveStack B) exceeds effective applicationRamBytes ($effectiveAppRam B) for ${baseDef.boardId}."
            )
        }

        if (evidenceScope != null) {
            val parsedScope = when (evidenceScope.trim().lowercase(Locale.ROOT)) {
                EvidenceScope.WHOLE_IMAGE_STRICT.wireValue -> EvidenceScope.WHOLE_IMAGE_STRICT
                EvidenceScope.APPLICATION_ONLY.wireValue -> EvidenceScope.APPLICATION_ONLY
                else -> throw GradleException(
                    "Unsupported $dslOrigin.evidenceScope '$evidenceScope'; expected 'whole-image-strict' or 'application-only'"
                )
            }
            if (parsedScope == EvidenceScope.WHOLE_IMAGE_STRICT && !baseDef.allowWholeImageStrict) {
                throw GradleException(
                    "Target '${baseDef.boardId}' forbids evidenceScope 'whole-image-strict'"
                )
            }
            if (parsedScope == EvidenceScope.APPLICATION_ONLY && excludedExternalComponents.isEmpty()) {
                throw GradleException(
                    "$dslOrigin evidenceScope 'application-only' requires non-empty excludedExternalComponents"
                )
            }
            if (parsedScope == EvidenceScope.WHOLE_IMAGE_STRICT &&
                (excludedExternalComponents.isNotEmpty() || excludedExternalSymbolPrefixes.isNotEmpty())
            ) {
                throw GradleException(
                    "$dslOrigin evidenceScope 'whole-image-strict' forbids excludedExternalComponents / excludedExternalSymbolPrefixes"
                )
            }
        }
    }

    /**
     * Resolves a chain of `(originName, KotlInterpreterLimitsSpec)` with config-time positive
     * validation and monotonic `min` narrowing (child can never widen parent).
     */
    fun resolveInterpreterLimits(
        chain: List<Pair<String, KotlInterpreterLimitsSpec>>,
    ): ResolvedInterpreterLimits {
        var steps: Long? = null
        var hostWorkUnits: Long? = null
        var callDepth: Int? = null
        var allocationBytes: Long? = null
        var maxCollectionLength: Int? = null
        var outputBytes: Long? = null
        var timeoutMillis: Long? = null
        val origins = LinkedHashMap<String, String>()

        fun narrowLong(field: String, origin: String, current: Long?, candidate: Long?): Long? {
            if (candidate == null) return current
            if (candidate <= 0L) {
                throw GradleException(
                    "Invalid Kotl limit $origin.limits.$field = $candidate: must be positive (or use unlimited() for explicit unlimited)"
                )
            }
            return when {
                current == null -> {
                    origins["limits.$field"] = origin
                    candidate
                }
                candidate < current -> {
                    origins["limits.$field"] = "$origin (narrowed)"
                    candidate
                }
                else -> current
            }
        }

        fun narrowInt(field: String, origin: String, current: Int?, candidate: Int?): Int? {
            if (candidate == null) return current
            if (candidate <= 0) {
                throw GradleException(
                    "Invalid Kotl limit $origin.limits.$field = $candidate: must be positive (or use unlimited() for explicit unlimited)"
                )
            }
            return when {
                current == null -> {
                    origins["limits.$field"] = origin
                    candidate
                }
                candidate < current -> {
                    origins["limits.$field"] = "$origin (narrowed)"
                    candidate
                }
                else -> current
            }
        }

        for ((origin, spec) in chain) {
            steps = narrowLong("steps", origin, steps, spec.steps.orNull)
            hostWorkUnits = narrowLong("hostWorkUnits", origin, hostWorkUnits, spec.hostWorkUnits.orNull)
            callDepth = narrowInt("callDepth", origin, callDepth, spec.callDepth.orNull)
            allocationBytes = narrowLong("allocationBytes", origin, allocationBytes, spec.allocationBytes.orNull)
            maxCollectionLength = narrowInt("maxCollectionLength", origin, maxCollectionLength, spec.maxCollectionLength.orNull)
            outputBytes = narrowLong("outputBytes", origin, outputBytes, spec.outputBytes.orNull)
            timeoutMillis = narrowLong("timeoutMillis", origin, timeoutMillis, spec.timeoutMillis.orNull)
        }

        return ResolvedInterpreterLimits(
            steps = steps,
            hostWorkUnits = hostWorkUnits,
            callDepth = callDepth,
            allocationBytes = allocationBytes,
            maxCollectionLength = maxCollectionLength,
            outputBytes = outputBytes,
            timeoutMillis = timeoutMillis,
            origins = origins,
        )
    }

    /**
     * Resolves a chain of `(originName, KotlEmbeddedLimitsSpec)` with positive validation,
     * monotonic `min` narrowing, and sublimit consistency (`stackBytes <= applicationRamBytes`).
     */
    fun resolveEmbeddedLimits(
        chain: List<Pair<String, KotlEmbeddedLimitsSpec>>,
    ): ResolvedEmbeddedLimits {
        var stackBytes: Long? = null
        var appRamBytes: Long? = null
        val origins = LinkedHashMap<String, String>()

        fun narrowLong(field: String, origin: String, current: Long?, candidate: Long?): Long? {
            if (candidate == null) return current
            if (candidate <= 0L) {
                throw GradleException("Invalid embedded limit $origin.limits.$field = $candidate: must be positive")
            }
            return when {
                current == null -> {
                    origins["limits.$field"] = origin
                    candidate
                }
                candidate < current -> {
                    origins["limits.$field"] = "$origin (narrowed)"
                    candidate
                }
                else -> current
            }
        }

        for ((origin, spec) in chain) {
            stackBytes = narrowLong("stackBytes", origin, stackBytes, spec.stackBytes.orNull)
            appRamBytes = narrowLong("applicationRamBytes", origin, appRamBytes, spec.applicationRamBytes.orNull)
        }

        if (stackBytes != null && appRamBytes != null && stackBytes > appRamBytes) {
            throw GradleException(
                "Conflicting embedded memory limits: stackBytes ($stackBytes B) exceeds applicationRamBytes ($appRamBytes B); " +
                    "applicationRamBytes includes the application stack allotment (Design §3)."
            )
        }

        return ResolvedEmbeddedLimits(
            stackBytes = stackBytes,
            applicationRamBytes = appRamBytes,
            origins = origins,
        )
    }

    /**
     * Monotonically merges XMM explicitness policies across a `(originName, spec)` chain:
     * unset (`null`) inherits from parent; explicit `false` under a parent's `true` throws
     * a configuration-time policy widening error!
     */
    fun resolveMemoryPolicy(chain: List<Pair<String, KotlMemoryPolicySpec>>): MemoryExplicitnessPolicy {
        var reclaim = false
        var borrow = false
        var surrender = false
        var deps = false

        fun mergeFlag(origin: String, flagName: String, current: Boolean, candidate: Boolean?): Boolean {
            if (candidate == null) return current
            if (current && !candidate) {
                throw GradleException(
                    "Policy widening violation in $origin.memory.$flagName: parent enabled '$flagName', child cannot disable it"
                )
            }
            return current || candidate
        }

        for ((origin, spec) in chain) {
            reclaim = mergeFlag(origin, "requireExplicitReclaim", reclaim, spec.requireExplicitReclaim.orNull)
            borrow = mergeFlag(origin, "requireExplicitBorrow", borrow, spec.requireExplicitBorrow.orNull)
            surrender = mergeFlag(origin, "requireExplicitSurrender", surrender, spec.requireExplicitSurrender.orNull)
            deps = mergeFlag(origin, "applyToDependencies", deps, spec.applyToDependencies.orNull)
        }
        return MemoryExplicitnessPolicy.of(
            requireExplicitReclaim = reclaim,
            requireExplicitBorrow = borrow,
            requireExplicitSurrender = surrender,
            applyToDependencies = deps,
        )
    }
}
