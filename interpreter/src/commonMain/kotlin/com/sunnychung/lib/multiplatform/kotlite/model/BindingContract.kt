package com.sunnychung.lib.multiplatform.kotlite.model

/** Declared side-effect categories for a host-provided or standard-library binding. */
enum class BindingEffect {
    PURE,
    READ_INPUT,
    WRITE_OUTPUT,
    MUTATE_HOST_STATE,
    NON_DETERMINISTIC,
    UNINTERRUPTIBLE,
}

/** Default admission policy for a binding inside a sandboxed environment. */
enum class SandboxDisposition {
    ALLOWED,
    METERED,
    DENIED,
}

/**
 * Versioned contract attached to a host or standard-library binding so the sandbox policy can
 * accept, meter, or refuse it deterministically and include it in environment fingerprints.
 */
data class BindingContract(
    val id: String,
    val version: Int = 1,
    val effects: Set<BindingEffect> = setOf(BindingEffect.PURE),
    val interruptible: Boolean = true,
    val retainsArguments: Boolean = false,
    val sandboxDisposition: SandboxDisposition = SandboxDisposition.ALLOWED,
) {
    internal fun canonicalString(): String =
        "$id@$version:${effects.map { it.name }.sorted().joinToString(",")}:$interruptible:$retainsArguments:${sandboxDisposition.name}"
}

enum class PolicyDiagnosticKind {
    IMPLICIT_UNLIMITED_ENVIRONMENT,
}

/** Structured diagnostic emitted to an opt-in host callback (never printed by the library). */
class PolicyDiagnostic(
    val kind: PolicyDiagnosticKind,
    val message: String,
)
