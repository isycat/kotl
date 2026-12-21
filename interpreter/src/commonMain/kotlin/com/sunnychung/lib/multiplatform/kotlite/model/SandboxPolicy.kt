package com.sunnychung.lib.multiplatform.kotlite.model

import kotlin.math.min

/** Whether an environment enforces default sandbox containment or runs under explicit host trust. */
enum class TrustMode {
    SANDBOXED,
    TRUSTED,
}

/** Input budgets enforced before and during lexing, parsing, and semantic analysis. */
class FrontendLimits private constructor(
    val maxSourceBytes: Int,
    val maxTokens: Int,
    val maxNestingDepth: Int,
    val maxDeclarations: Int,
    val maxAstNodes: Int,
    val maxAnalysisWork: Long,
) {
    val isUnlimited: Boolean =
        maxSourceBytes == Int.MAX_VALUE &&
            maxTokens == Int.MAX_VALUE &&
            maxNestingDepth == Int.MAX_VALUE &&
            maxDeclarations == Int.MAX_VALUE &&
            maxAstNodes == Int.MAX_VALUE &&
            maxAnalysisWork == Long.MAX_VALUE

    class Builder internal constructor(base: FrontendLimits) {
        var maxSourceBytes: Int = base.maxSourceBytes
        var maxTokens: Int = base.maxTokens
        var maxNestingDepth: Int = base.maxNestingDepth
        var maxDeclarations: Int = base.maxDeclarations
        var maxAstNodes: Int = base.maxAstNodes
        var maxAnalysisWork: Long = base.maxAnalysisWork
    }

    fun narrow(block: Builder.() -> Unit): FrontendLimits {
        val b = Builder(this).apply(block)
        require(b.maxSourceBytes > 0) { "maxSourceBytes must be positive" }
        require(b.maxTokens > 0) { "maxTokens must be positive" }
        require(b.maxNestingDepth > 0) { "maxNestingDepth must be positive" }
        require(b.maxDeclarations > 0) { "maxDeclarations must be positive" }
        require(b.maxAstNodes > 0) { "maxAstNodes must be positive" }
        require(b.maxAnalysisWork > 0) { "maxAnalysisWork must be positive" }
        return FrontendLimits(
            maxSourceBytes = min(maxSourceBytes, b.maxSourceBytes),
            maxTokens = min(maxTokens, b.maxTokens),
            maxNestingDepth = min(maxNestingDepth, b.maxNestingDepth),
            maxDeclarations = min(maxDeclarations, b.maxDeclarations),
            maxAstNodes = min(maxAstNodes, b.maxAstNodes),
            maxAnalysisWork = min(maxAnalysisWork, b.maxAnalysisWork),
        )
    }

    fun narrowFrom(other: FrontendLimits): FrontendLimits =
        if (this === other) this else FrontendLimits(
            maxSourceBytes = min(maxSourceBytes, other.maxSourceBytes),
            maxTokens = min(maxTokens, other.maxTokens),
            maxNestingDepth = min(maxNestingDepth, other.maxNestingDepth),
            maxDeclarations = min(maxDeclarations, other.maxDeclarations),
            maxAstNodes = min(maxAstNodes, other.maxAstNodes),
            maxAnalysisWork = min(maxAnalysisWork, other.maxAnalysisWork),
        )

    internal fun canonicalString(): String =
        "$maxSourceBytes/$maxTokens/$maxNestingDepth/$maxDeclarations/$maxAstNodes/$maxAnalysisWork"

    override fun equals(other: Any?): Boolean = other is FrontendLimits &&
        maxSourceBytes == other.maxSourceBytes &&
        maxTokens == other.maxTokens &&
        maxNestingDepth == other.maxNestingDepth &&
        maxDeclarations == other.maxDeclarations &&
        maxAstNodes == other.maxAstNodes &&
        maxAnalysisWork == other.maxAnalysisWork

    override fun hashCode(): Int {
        var result = maxSourceBytes
        result = 31 * result + maxTokens
        result = 31 * result + maxNestingDepth
        result = 31 * result + maxDeclarations
        result = 31 * result + maxAstNodes
        result = 31 * result + maxAnalysisWork.hashCode()
        return result
    }

    companion object {
        fun defaults(): FrontendLimits = FrontendLimits(
            maxSourceBytes = 262_144,
            maxTokens = 65_536,
            maxNestingDepth = 64,
            maxDeclarations = 1_024,
            maxAstNodes = 65_536,
            maxAnalysisWork = 200_000L,
        )

        fun unlimited(): FrontendLimits = FrontendLimits(
            maxSourceBytes = Int.MAX_VALUE,
            maxTokens = Int.MAX_VALUE,
            maxNestingDepth = Int.MAX_VALUE,
            maxDeclarations = Int.MAX_VALUE,
            maxAstNodes = Int.MAX_VALUE,
            maxAnalysisWork = Long.MAX_VALUE,
        )
    }
}

/** Host-level cache and concurrent-check admission caps. */
class HostAdmissionLimits private constructor(
    val maxConcurrentChecks: Int,
    val maxCacheBytes: Long,
    val maxCachedEntries: Int,
) {
    class Builder internal constructor(base: HostAdmissionLimits) {
        var maxConcurrentChecks: Int = base.maxConcurrentChecks
        var maxCacheBytes: Long = base.maxCacheBytes
        var maxCachedEntries: Int = base.maxCachedEntries
    }

    fun narrow(block: Builder.() -> Unit): HostAdmissionLimits {
        val b = Builder(this).apply(block)
        require(b.maxConcurrentChecks > 0) { "maxConcurrentChecks must be positive" }
        require(b.maxCacheBytes >= 0) { "maxCacheBytes must be non-negative" }
        require(b.maxCachedEntries >= 0) { "maxCachedEntries must be non-negative" }
        return HostAdmissionLimits(
            maxConcurrentChecks = min(maxConcurrentChecks, b.maxConcurrentChecks),
            maxCacheBytes = min(maxCacheBytes, b.maxCacheBytes),
            maxCachedEntries = min(maxCachedEntries, b.maxCachedEntries),
        )
    }

    fun narrowFrom(other: HostAdmissionLimits): HostAdmissionLimits =
        if (this === other) this else HostAdmissionLimits(
            maxConcurrentChecks = min(maxConcurrentChecks, other.maxConcurrentChecks),
            maxCacheBytes = min(maxCacheBytes, other.maxCacheBytes),
            maxCachedEntries = min(maxCachedEntries, other.maxCachedEntries),
        )

    internal fun canonicalString(): String = "$maxConcurrentChecks/$maxCacheBytes/$maxCachedEntries"

    override fun equals(other: Any?): Boolean = other is HostAdmissionLimits &&
        maxConcurrentChecks == other.maxConcurrentChecks &&
        maxCacheBytes == other.maxCacheBytes &&
        maxCachedEntries == other.maxCachedEntries

    override fun hashCode(): Int {
        var result = maxConcurrentChecks
        result = 31 * result + maxCacheBytes.hashCode()
        result = 31 * result + maxCachedEntries
        return result
    }

    companion object {
        fun defaults(): HostAdmissionLimits = HostAdmissionLimits(
            maxConcurrentChecks = 4,
            maxCacheBytes = 32L * 1024L * 1024L,
            maxCachedEntries = 256,
        )
    }
}

/**
 * Independent, monotonically narrowable XMM explicitness policy governing when `reclaim`,
 * `borrow`, and `surrender` must be written explicitly in source code.
 *
 * All flags default to `false` so ordinary Kotl scripts require no explicit memory syntax
 * while remaining fully subject to mandatory safety verification.
 */
class MemoryExplicitnessPolicy private constructor(
    val requireExplicitReclaim: Boolean,
    val requireExplicitBorrow: Boolean,
    val requireExplicitSurrender: Boolean,
    val applyToDependencies: Boolean,
) {
    val anyRequired: Boolean
        get() = requireExplicitReclaim || requireExplicitBorrow || requireExplicitSurrender

    class Builder internal constructor(base: MemoryExplicitnessPolicy) {
        var requireExplicitReclaim: Boolean = base.requireExplicitReclaim
        var requireExplicitBorrow: Boolean = base.requireExplicitBorrow
        var requireExplicitSurrender: Boolean = base.requireExplicitSurrender
        var applyToDependencies: Boolean = base.applyToDependencies
    }

    /** Monotonically narrows policy: once enabled, an explicitness requirement can never be weakened. */
    fun narrow(block: Builder.() -> Unit): MemoryExplicitnessPolicy {
        val b = Builder(this).apply(block)
        return MemoryExplicitnessPolicy(
            requireExplicitReclaim = requireExplicitReclaim || b.requireExplicitReclaim,
            requireExplicitBorrow = requireExplicitBorrow || b.requireExplicitBorrow,
            requireExplicitSurrender = requireExplicitSurrender || b.requireExplicitSurrender,
            applyToDependencies = applyToDependencies || b.applyToDependencies,
        )
    }

    fun narrowFrom(other: MemoryExplicitnessPolicy): MemoryExplicitnessPolicy =
        if (this === other) this else MemoryExplicitnessPolicy(
            requireExplicitReclaim = requireExplicitReclaim || other.requireExplicitReclaim,
            requireExplicitBorrow = requireExplicitBorrow || other.requireExplicitBorrow,
            requireExplicitSurrender = requireExplicitSurrender || other.requireExplicitSurrender,
            applyToDependencies = applyToDependencies || other.applyToDependencies,
        )

    internal fun isNoWiderThan(base: MemoryExplicitnessPolicy): Boolean =
        (requireExplicitReclaim || !base.requireExplicitReclaim) &&
            (requireExplicitBorrow || !base.requireExplicitBorrow) &&
            (requireExplicitSurrender || !base.requireExplicitSurrender) &&
            (applyToDependencies || !base.applyToDependencies)

    internal fun canonicalString(): String =
        "$requireExplicitReclaim/$requireExplicitBorrow/$requireExplicitSurrender/$applyToDependencies"

    fun toCompilerFlags(): List<String> = buildList {
        if (requireExplicitReclaim) add(FLAG_REQUIRE_EXPLICIT_RECLAIM)
        if (requireExplicitBorrow) add(FLAG_REQUIRE_EXPLICIT_BORROW)
        if (requireExplicitSurrender) add(FLAG_REQUIRE_EXPLICIT_SURRENDER)
    }

    override fun equals(other: Any?): Boolean = other is MemoryExplicitnessPolicy &&
        requireExplicitReclaim == other.requireExplicitReclaim &&
        requireExplicitBorrow == other.requireExplicitBorrow &&
        requireExplicitSurrender == other.requireExplicitSurrender &&
        applyToDependencies == other.applyToDependencies

    override fun hashCode(): Int {
        var r = requireExplicitReclaim.hashCode()
        r = 31 * r + requireExplicitBorrow.hashCode()
        r = 31 * r + requireExplicitSurrender.hashCode()
        r = 31 * r + applyToDependencies.hashCode()
        return r
    }

    override fun toString(): String =
        "MemoryExplicitnessPolicy(reclaim=$requireExplicitReclaim, borrow=$requireExplicitBorrow, " +
            "surrender=$requireExplicitSurrender, deps=$applyToDependencies)"

    companion object {
        const val FLAG_REQUIRE_EXPLICIT_RECLAIM: String = "-Xkotl-require-explicit-reclaim"
        const val FLAG_REQUIRE_EXPLICIT_BORROW: String = "-Xkotl-require-explicit-borrow"
        const val FLAG_REQUIRE_EXPLICIT_SURRENDER: String = "-Xkotl-require-explicit-surrender"
        const val FLAG_REQUIRE_EXPLICIT_MEMORY: String = "-Xkotl-require-explicit-memory"

        val DEFAULT: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy(
            requireExplicitReclaim = false,
            requireExplicitBorrow = false,
            requireExplicitSurrender = false,
            applyToDependencies = false,
        )

        val STRICT_ALL: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy(
            requireExplicitReclaim = true,
            requireExplicitBorrow = true,
            requireExplicitSurrender = true,
            applyToDependencies = false,
        )

        fun of(
            requireExplicitReclaim: Boolean = false,
            requireExplicitBorrow: Boolean = false,
            requireExplicitSurrender: Boolean = false,
            applyToDependencies: Boolean = false,
        ): MemoryExplicitnessPolicy =
            if (!requireExplicitReclaim && !requireExplicitBorrow && !requireExplicitSurrender && !applyToDependencies) {
                DEFAULT
            } else {
                MemoryExplicitnessPolicy(
                    requireExplicitReclaim = requireExplicitReclaim,
                    requireExplicitBorrow = requireExplicitBorrow,
                    requireExplicitSurrender = requireExplicitSurrender,
                    applyToDependencies = applyToDependencies,
                )
            }

        /** Parses `-Xkotl-require-explicit-*` compiler flags deterministically. */
        fun fromCompilerFlags(flags: Iterable<String>): MemoryExplicitnessPolicy {
            var reclaim = false
            var borrow = false
            var surrender = false
            for (flag in flags) {
                when (flag.trim()) {
                    FLAG_REQUIRE_EXPLICIT_RECLAIM -> reclaim = true
                    FLAG_REQUIRE_EXPLICIT_BORROW -> borrow = true
                    FLAG_REQUIRE_EXPLICIT_SURRENDER -> surrender = true
                    FLAG_REQUIRE_EXPLICIT_MEMORY -> {
                        reclaim = true
                        borrow = true
                        surrender = true
                    }
                }
            }
            return of(
                requireExplicitReclaim = reclaim,
                requireExplicitBorrow = borrow,
                requireExplicitSurrender = surrender,
            )
        }
    }
}

/**
 * Versioned, immutable sandbox and resource policy for Kotl environments.
 *
 * Callers start from [defaults] (finite sandboxed preset) or [trusted] (explicitly unlimited host preset)
 * and may only narrow limits and capabilities via [narrow] or [narrowFrom].
 */
class SandboxPolicy private constructor(
    val version: Int,
    val trustMode: TrustMode,
    val steps: Long,
    val hostWorkUnits: Long,
    val callDepth: Int,
    val evaluatorDepth: Int,
    val allocationBytes: Long,
    val maxCollectionLength: Int,
    val outputBytes: Long,
    val timeoutMillis: Long,
    val frontendLimits: FrontendLimits,
    val admissionLimits: HostAdmissionLimits,
    val allowUnsafeRegex: Boolean,
    val allowAmbientRandom: Boolean,
    val allowUninterruptibleBindings: Boolean,
    val sanitizeHostExceptions: Boolean,
    val memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
) {
    /** Fast check used on hot paths when every runtime meter is unlimited and no deadline is set. */
    val isRuntimeUnlimited: Boolean =
        steps == Long.MAX_VALUE &&
            hostWorkUnits == Long.MAX_VALUE &&
            callDepth == Int.MAX_VALUE &&
            evaluatorDepth == Int.MAX_VALUE &&
            allocationBytes == Long.MAX_VALUE &&
            maxCollectionLength == Int.MAX_VALUE &&
            outputBytes == Long.MAX_VALUE &&
            timeoutMillis == Long.MAX_VALUE

    private var cachedFingerprint: String? = null

    /** Canonical fingerprint uniquely identifying this policy's authority and resource bounds. */
    val fingerprint: String
        get() = cachedFingerprint ?: computeFingerprint(
            "$version|$trustMode|$steps|$hostWorkUnits|$callDepth|$evaluatorDepth|$allocationBytes|$maxCollectionLength|$outputBytes|$timeoutMillis|${frontendLimits.canonicalString()}|${admissionLimits.canonicalString()}|$allowUnsafeRegex|$allowAmbientRandom|$allowUninterruptibleBindings|$sanitizeHostExceptions|${memoryExplicitness.canonicalString()}"
        ).also { cachedFingerprint = it }

    class Builder internal constructor(base: SandboxPolicy) {
        var trustMode: TrustMode = base.trustMode
        var steps: Long = base.steps
        var hostWorkUnits: Long = base.hostWorkUnits
        var callDepth: Int = base.callDepth
        var evaluatorDepth: Int = base.evaluatorDepth
        var allocationBytes: Long = base.allocationBytes
        var maxCollectionLength: Int = base.maxCollectionLength
        var outputBytes: Long = base.outputBytes
        var timeoutMillis: Long = base.timeoutMillis
        var frontendLimits: FrontendLimits = base.frontendLimits
        var admissionLimits: HostAdmissionLimits = base.admissionLimits
        var allowUnsafeRegex: Boolean = base.allowUnsafeRegex
        var allowAmbientRandom: Boolean = base.allowAmbientRandom
        var allowUninterruptibleBindings: Boolean = base.allowUninterruptibleBindings
        var sanitizeHostExceptions: Boolean = base.sanitizeHostExceptions
        var memoryExplicitness: MemoryExplicitnessPolicy = base.memoryExplicitness

        fun frontend(block: FrontendLimits.Builder.() -> Unit) {
            frontendLimits = frontendLimits.narrow(block)
        }

        fun admission(block: HostAdmissionLimits.Builder.() -> Unit) {
            admissionLimits = admissionLimits.narrow(block)
        }

        fun memory(block: MemoryExplicitnessPolicy.Builder.() -> Unit) {
            memoryExplicitness = memoryExplicitness.narrow(block)
        }
    }

    /** Returns a policy at least as restrictive as this one; requests to widen any field are ignored/clamped. */
    fun narrow(block: Builder.() -> Unit): SandboxPolicy {
        val b = Builder(this).apply(block)
        require(b.steps >= 0) { "steps must be non-negative" }
        require(b.hostWorkUnits >= 0) { "hostWorkUnits must be non-negative" }
        require(b.callDepth >= 0) { "callDepth must be non-negative" }
        require(b.evaluatorDepth > 0) { "evaluatorDepth must be positive" }
        require(b.allocationBytes >= 0) { "allocationBytes must be non-negative" }
        require(b.maxCollectionLength >= 0) { "maxCollectionLength must be non-negative" }
        require(b.outputBytes >= 0) { "outputBytes must be non-negative" }
        require(b.timeoutMillis > 0) { "timeoutMillis must be positive" }

        val effectiveMode = if (trustMode == TrustMode.SANDBOXED || b.trustMode == TrustMode.SANDBOXED) {
            TrustMode.SANDBOXED
        } else {
            TrustMode.TRUSTED
        }
        val base = if (trustMode == TrustMode.TRUSTED && effectiveMode == TrustMode.SANDBOXED) {
            defaults()
        } else {
            this
        }
        return SandboxPolicy(
            version = CURRENT_VERSION,
            trustMode = effectiveMode,
            steps = min(min(steps, base.steps), b.steps),
            hostWorkUnits = min(min(hostWorkUnits, base.hostWorkUnits), b.hostWorkUnits),
            callDepth = clampCallDepth(effectiveMode, min(min(callDepth, base.callDepth), b.callDepth)),
            evaluatorDepth = min(min(evaluatorDepth, base.evaluatorDepth), b.evaluatorDepth),
            allocationBytes = min(min(allocationBytes, base.allocationBytes), b.allocationBytes),
            maxCollectionLength = min(min(maxCollectionLength, base.maxCollectionLength), b.maxCollectionLength),
            outputBytes = min(min(outputBytes, base.outputBytes), b.outputBytes),
            timeoutMillis = min(min(timeoutMillis, base.timeoutMillis), b.timeoutMillis),
            frontendLimits = frontendLimits.narrowFrom(base.frontendLimits).narrowFrom(b.frontendLimits),
            admissionLimits = admissionLimits.narrowFrom(base.admissionLimits).narrowFrom(b.admissionLimits),
            allowUnsafeRegex = allowUnsafeRegex && base.allowUnsafeRegex && b.allowUnsafeRegex,
            allowAmbientRandom = allowAmbientRandom && base.allowAmbientRandom && b.allowAmbientRandom,
            allowUninterruptibleBindings = allowUninterruptibleBindings && base.allowUninterruptibleBindings && b.allowUninterruptibleBindings,
            sanitizeHostExceptions = sanitizeHostExceptions || base.sanitizeHostExceptions || b.sanitizeHostExceptions,
            memoryExplicitness = memoryExplicitness.narrowFrom(base.memoryExplicitness).narrowFrom(b.memoryExplicitness),
        )
    }

    /** Intersects this policy with [other], producing a policy no wider than either input. */
    fun narrowFrom(other: SandboxPolicy): SandboxPolicy {
        if (this === other) return this
        val effectiveMode = if (trustMode == TrustMode.SANDBOXED || other.trustMode == TrustMode.SANDBOXED) {
            TrustMode.SANDBOXED
        } else {
            TrustMode.TRUSTED
        }
        return SandboxPolicy(
            version = CURRENT_VERSION,
            trustMode = effectiveMode,
            steps = min(steps, other.steps),
            hostWorkUnits = min(hostWorkUnits, other.hostWorkUnits),
            callDepth = clampCallDepth(effectiveMode, min(callDepth, other.callDepth)),
            evaluatorDepth = min(evaluatorDepth, other.evaluatorDepth),
            allocationBytes = min(allocationBytes, other.allocationBytes),
            maxCollectionLength = min(maxCollectionLength, other.maxCollectionLength),
            outputBytes = min(outputBytes, other.outputBytes),
            timeoutMillis = min(timeoutMillis, other.timeoutMillis),
            frontendLimits = frontendLimits.narrowFrom(other.frontendLimits),
            admissionLimits = admissionLimits.narrowFrom(other.admissionLimits),
            allowUnsafeRegex = allowUnsafeRegex && other.allowUnsafeRegex,
            allowAmbientRandom = allowAmbientRandom && other.allowAmbientRandom,
            allowUninterruptibleBindings = allowUninterruptibleBindings && other.allowUninterruptibleBindings,
            sanitizeHostExceptions = sanitizeHostExceptions || other.sanitizeHostExceptions,
            memoryExplicitness = memoryExplicitness.narrowFrom(other.memoryExplicitness),
        )
    }

    /** True iff every bound and capability in this policy is at least as restrictive as [base]. */
    internal fun isNoWiderThan(base: SandboxPolicy): Boolean {
        if (this === base) return true
        if (base.trustMode == TrustMode.SANDBOXED && trustMode != TrustMode.SANDBOXED) return false
        return steps <= base.steps &&
            hostWorkUnits <= base.hostWorkUnits &&
            callDepth <= base.callDepth &&
            evaluatorDepth <= base.evaluatorDepth &&
            allocationBytes <= base.allocationBytes &&
            maxCollectionLength <= base.maxCollectionLength &&
            outputBytes <= base.outputBytes &&
            timeoutMillis <= base.timeoutMillis &&
            frontendLimits.maxSourceBytes <= base.frontendLimits.maxSourceBytes &&
            frontendLimits.maxTokens <= base.frontendLimits.maxTokens &&
            frontendLimits.maxNestingDepth <= base.frontendLimits.maxNestingDepth &&
            frontendLimits.maxDeclarations <= base.frontendLimits.maxDeclarations &&
            frontendLimits.maxAstNodes <= base.frontendLimits.maxAstNodes &&
            frontendLimits.maxAnalysisWork <= base.frontendLimits.maxAnalysisWork &&
            admissionLimits.maxConcurrentChecks <= base.admissionLimits.maxConcurrentChecks &&
            admissionLimits.maxCacheBytes <= base.admissionLimits.maxCacheBytes &&
            admissionLimits.maxCachedEntries <= base.admissionLimits.maxCachedEntries &&
            (!allowUnsafeRegex || base.allowUnsafeRegex) &&
            (!allowAmbientRandom || base.allowAmbientRandom) &&
            (!allowUninterruptibleBindings || base.allowUninterruptibleBindings) &&
            (sanitizeHostExceptions || !base.sanitizeHostExceptions) &&
            memoryExplicitness.isNoWiderThan(base.memoryExplicitness)
    }

    /** Legacy [ExecutionLimits] view matching this policy's step and call-depth ceilings. */
    fun toExecutionLimits(): ExecutionLimits = ExecutionLimits(steps = steps, callDepth = callDepth)

    /** Whether a binding carrying [contract] is permitted under this policy. */
    fun permits(contract: BindingContract?): Boolean {
        if (contract == null) return true
        if (contract.id.startsWith("stdlib.regex")) {
            if (!allowUnsafeRegex) return false
            if (BindingEffect.NON_DETERMINISTIC in contract.effects && !allowAmbientRandom) return false
            return true
        }
        if (trustMode == TrustMode.SANDBOXED && contract.sandboxDisposition == SandboxDisposition.DENIED) return false
        if ((!contract.interruptible || BindingEffect.UNINTERRUPTIBLE in contract.effects) && !allowUninterruptibleBindings) {
            return false
        }
        if (BindingEffect.NON_DETERMINISTIC in contract.effects && !allowAmbientRandom) {
            return false
        }
        return true
    }

    override fun equals(other: Any?): Boolean = other is SandboxPolicy &&
        version == other.version &&
        trustMode == other.trustMode &&
        steps == other.steps &&
        hostWorkUnits == other.hostWorkUnits &&
        callDepth == other.callDepth &&
        evaluatorDepth == other.evaluatorDepth &&
        allocationBytes == other.allocationBytes &&
        maxCollectionLength == other.maxCollectionLength &&
        outputBytes == other.outputBytes &&
        timeoutMillis == other.timeoutMillis &&
        frontendLimits == other.frontendLimits &&
        admissionLimits == other.admissionLimits &&
        allowUnsafeRegex == other.allowUnsafeRegex &&
        allowAmbientRandom == other.allowAmbientRandom &&
        allowUninterruptibleBindings == other.allowUninterruptibleBindings &&
        sanitizeHostExceptions == other.sanitizeHostExceptions &&
        memoryExplicitness == other.memoryExplicitness

    override fun hashCode(): Int {
        var r = version
        r = 31 * r + trustMode.hashCode()
        r = 31 * r + steps.hashCode()
        r = 31 * r + hostWorkUnits.hashCode()
        r = 31 * r + callDepth
        r = 31 * r + evaluatorDepth
        r = 31 * r + allocationBytes.hashCode()
        r = 31 * r + maxCollectionLength
        r = 31 * r + outputBytes.hashCode()
        r = 31 * r + timeoutMillis.hashCode()
        r = 31 * r + frontendLimits.hashCode()
        r = 31 * r + admissionLimits.hashCode()
        r = 31 * r + allowUnsafeRegex.hashCode()
        r = 31 * r + allowAmbientRandom.hashCode()
        r = 31 * r + allowUninterruptibleBindings.hashCode()
        r = 31 * r + sanitizeHostExceptions.hashCode()
        r = 31 * r + memoryExplicitness.hashCode()
        return r
    }

    override fun toString(): String = "SandboxPolicy(v=$version,$trustMode)"

    companion object {
        const val CURRENT_VERSION: Int = 1

        /** Default finite sandbox policy safe for untrusted scripts across JVM, Wasm, and Native hosts. */
        fun defaults(): SandboxPolicy = SandboxPolicy(
            version = CURRENT_VERSION,
            trustMode = TrustMode.SANDBOXED,
            steps = 1_000_000L,
            hostWorkUnits = 1_000_000L,
            callDepth = platformSafeDefaultCallDepth(),
            evaluatorDepth = 256,
            allocationBytes = 16L * 1024L * 1024L,
            maxCollectionLength = 262_144,
            outputBytes = 65_536L,
            timeoutMillis = 5_000L,
            frontendLimits = FrontendLimits.defaults(),
            admissionLimits = HostAdmissionLimits.defaults(),
            allowUnsafeRegex = false,
            allowAmbientRandom = false,
            allowUninterruptibleBindings = false,
            sanitizeHostExceptions = true,
        )

        /** Explicitly trusted host policy with unlimited meters (for trusted host scripts and legacy migration). */
        fun trusted(): SandboxPolicy = SandboxPolicy(
            version = CURRENT_VERSION,
            trustMode = TrustMode.TRUSTED,
            steps = Long.MAX_VALUE,
            hostWorkUnits = Long.MAX_VALUE,
            callDepth = Int.MAX_VALUE,
            evaluatorDepth = Int.MAX_VALUE,
            allocationBytes = Long.MAX_VALUE,
            maxCollectionLength = Int.MAX_VALUE,
            outputBytes = Long.MAX_VALUE,
            timeoutMillis = Long.MAX_VALUE,
            frontendLimits = FrontendLimits.unlimited(),
            admissionLimits = HostAdmissionLimits.defaults(),
            allowUnsafeRegex = true,
            allowAmbientRandom = true,
            allowUninterruptibleBindings = true,
            sanitizeHostExceptions = false,
        )

        /** Compatibility adapter intersecting legacy [ExecutionLimits] with [base] (defaults to [trusted]). */
        fun fromLimits(limits: ExecutionLimits, base: SandboxPolicy = trusted()): SandboxPolicy {
            if (limits == ExecutionLimits.NONE && base.trustMode == TrustMode.TRUSTED) return base
            require(limits.steps >= 0 && limits.callDepth >= 0) { "limits must be non-negative" }
            return SandboxPolicy(
                version = CURRENT_VERSION,
                trustMode = base.trustMode,
                steps = min(base.steps, limits.steps),
                hostWorkUnits = base.hostWorkUnits,
                callDepth = clampCallDepth(base.trustMode, min(base.callDepth, limits.callDepth)),
                evaluatorDepth = base.evaluatorDepth,
                allocationBytes = base.allocationBytes,
                maxCollectionLength = base.maxCollectionLength,
                outputBytes = base.outputBytes,
                timeoutMillis = base.timeoutMillis,
                frontendLimits = base.frontendLimits,
                admissionLimits = base.admissionLimits,
                allowUnsafeRegex = base.allowUnsafeRegex,
                allowAmbientRandom = base.allowAmbientRandom,
                allowUninterruptibleBindings = base.allowUninterruptibleBindings,
                sanitizeHostExceptions = base.sanitizeHostExceptions,
                memoryExplicitness = base.memoryExplicitness,
            )
        }

        private fun clampCallDepth(mode: TrustMode, depth: Int): Int =
            if (mode == TrustMode.SANDBOXED) min(depth, platformSafeMaxCallDepth()) else depth

        /** Maximum call depth verified safe on the current runtime platform. */
        fun platformMaxSafeCallDepth(): Int = platformSafeMaxCallDepth()

        /** Default sandboxed call depth selected for the current runtime platform. */
        fun platformDefaultSafeCallDepth(): Int = platformSafeDefaultCallDepth()
    }
}

/** Deterministic 128-bit hex fingerprint (dual-seed FNV-1a) with zero external dependencies. */
internal fun computeFingerprint(text: String): String {
    var h1 = -3750763034362895579L // 0xcbf29ce484222325
    var h2 = 0x100000001b3L * 0x517cc1b727220a95L
    for (i in 0 until text.length) {
        val c = text[i].code.toLong()
        h1 = (h1 xor c) * 1099511628211L
        h2 = (h2 xor (c + (i.toLong() shl 16))) * -7046029254386353131L
    }
    return toHex64(h1) + toHex64(h2)
}

private fun toHex64(value: Long): String {
    val digits = "0123456789abcdef"
    val out = CharArray(16)
    var v = value
    for (i in 15 downTo 0) {
        out[i] = digits[(v and 0xfL).toInt()]
        v = v ushr 4
    }
    return out.concatToString()
}
