package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CORE_REGISTRY_ID
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FunctionMemoryEffectV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.MemoryAccessKind

const val MANIFEST_FORMAT_VERSION: Int = 1
const val MANIFEST_FORMAT_VERSION_V2: Int = 2
const val MANIFEST_REGISTRY_CORE_1: String = CORE_REGISTRY_ID
const val DEFAULT_PRODUCER_COMPILER: String = "kotl-1"
const val DEFAULT_PRODUCER_LANGUAGE: String = "kotl-1"

enum class ManifestStatus(val wireValue: String) {
    INDEXED("indexed"),
    CHECKED("checked"),
    ;

    companion object {
        fun fromWire(value: String): ManifestStatus = entries.firstOrNull { it.wireValue == value }
            ?: throw IllegalArgumentException("Unknown manifest status '$value'")
    }
}

enum class CheckScope(val wireValue: String) {
    PUBLIC_API("public-api"),
    SELECTED_API("selected-api"),
    ;

    companion object {
        fun fromWire(value: String): CheckScope = entries.firstOrNull { it.wireValue == value }
            ?: throw IllegalArgumentException("Unknown check scope '$value'")
    }
}

enum class CheckMethod(val wireValue: String) {
    STATIC("static"),
    STATIC_AND_EXECUTED("static-and-executed"),
    ;

    companion object {
        fun fromWire(value: String): CheckMethod = entries.firstOrNull { it.wireValue == value }
            ?: throw IllegalArgumentException("Unknown check method '$value'")
    }
}

enum class CheckResultStatus(val wireValue: String) {
    PASSED("passed"),
    FAILED("failed"),
    CONDITIONAL("conditional"),
    ;

    companion object {
        fun fromWire(value: String): CheckResultStatus = entries.firstOrNull { it.wireValue == value }
            ?: throw IllegalArgumentException("Unknown check result '$value'")
    }
}

data class ManifestProducer(
    val compiler: String = DEFAULT_PRODUCER_COMPILER,
    val language: String = DEFAULT_PRODUCER_LANGUAGE,
)

data class ManifestComponent(
    val coordinates: String,
    val variant: String,
    val sourceSets: List<String>,
    val archiveSha256: String,
)

data class ManifestRequirements(
    val features: List<String> = emptyList(),
    val apiIds: List<String> = emptyList(),
    val capabilities: List<String> = emptyList(),
    val unknown: List<String> = emptyList(),
) {
    fun isEmpty(): Boolean =
        features.isEmpty() && apiIds.isEmpty() && capabilities.isEmpty() && unknown.isEmpty()

    fun normalized(): ManifestRequirements = ManifestRequirements(
        features = features.distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
        apiIds = apiIds.distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
        capabilities = capabilities.distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
        unknown = unknown.distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
    )

    infix fun union(other: ManifestRequirements): ManifestRequirements = ManifestRequirements(
        features = (features + other.features).distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
        apiIds = (apiIds + other.apiIds).distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
        capabilities = (capabilities + other.capabilities).distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
        unknown = (unknown + other.unknown).distinct().sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
    )

    companion object {
        val EMPTY: ManifestRequirements = ManifestRequirements()

        fun unionAll(items: Iterable<ManifestRequirements>): ManifestRequirements {
            val features = LinkedHashSet<String>()
            val apiIds = LinkedHashSet<String>()
            val capabilities = LinkedHashSet<String>()
            val unknown = LinkedHashSet<String>()
            for (item in items) {
                features.addAll(item.features)
                apiIds.addAll(item.apiIds)
                capabilities.addAll(item.capabilities)
                unknown.addAll(item.unknown)
            }
            return ManifestRequirements(
                features = features.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
                apiIds = apiIds.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
                capabilities = capabilities.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
                unknown = unknown.sortedWith(ManifestHashes.UNSIGNED_UTF8_COMPARATOR),
            )
        }
    }
}

data class ManifestDeclaration(
    val id: String,
    val start: Long,
    val end: Long,
    val status: ManifestStatus,
    val requirements: ManifestRequirements,
    val references: List<String>,
)

data class ManifestFile(
    val path: String,
    val sha256: String,
    val status: ManifestStatus,
    val requirements: ManifestRequirements,
    val declarations: List<ManifestDeclaration>,
)

data class ManifestCheck(
    val profile: String,
    val profileSha256: String,
    val scope: CheckScope,
    val rootIds: List<String>,
    val scopeSha256: String,
    val graphSha256: String,
    val method: CheckMethod,
    val result: CheckResultStatus,
    val assumptions: List<String>,
)

/** Published or inferred memory-effect summary for a single function parameter (manifest format 2, XMM §10). */
data class ManifestParameterMemoryEffect(
    val access: String,
    val retained: Boolean,
    val consumed: Boolean,
)

/** Published or inferred memory-effect summary for a single function (manifest format 2, XMM §10). */
data class ManifestFunctionMemoryEffect(
    val parameters: Map<String, ManifestParameterMemoryEffect>,
    val returnAliases: List<String> = emptyList(),
) {
    fun canonicalized(): ManifestFunctionMemoryEffect {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val sortedParams = LinkedHashMap<String, ManifestParameterMemoryEffect>(parameters.size)
        for (paramName in parameters.keys.sortedWith(cmp)) {
            sortedParams[paramName] = parameters.getValue(paramName)
        }
        return ManifestFunctionMemoryEffect(
            parameters = sortedParams,
            returnAliases = returnAliases.distinct().sortedWith(cmp),
        )
    }
}

/** Optional `memory:` metadata block carried by Kotl Manifest format 2 (XMM §10). */
data class ManifestMemoryMetadata(
    val functions: Map<String, ManifestFunctionMemoryEffect>,
) {
    fun canonicalized(): ManifestMemoryMetadata {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val sortedFns = LinkedHashMap<String, ManifestFunctionMemoryEffect>(functions.size)
        for (fnId in functions.keys.sortedWith(cmp)) {
            sortedFns[fnId] = functions.getValue(fnId).canonicalized()
        }
        return ManifestMemoryMetadata(functions = sortedFns)
    }

    companion object {
        val VALID_ACCESS_VALUES: Set<String> = setOf(
            MemoryAccessKind.NONE.wireValue,
            MemoryAccessKind.READ.wireValue,
            MemoryAccessKind.WRITE.wireValue,
        )

        /**
         * Lowers frontend-inferred [FunctionMemoryEffectV1] summaries into a canonically sorted
         * [ManifestMemoryMetadata] block (unsigned UTF-8 order on function IDs, parameter names,
         * and return aliases).
         */
        fun fromFrontendEffects(
            effects: Map<String, FunctionMemoryEffectV1>,
        ): ManifestMemoryMetadata {
            val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
            val sortedFns = LinkedHashMap<String, ManifestFunctionMemoryEffect>(effects.size)
            for (fnId in effects.keys.sortedWith(cmp)) {
                val fnEffect = effects.getValue(fnId)
                val sortedParams = LinkedHashMap<String, ManifestParameterMemoryEffect>(fnEffect.parameters.size)
                for (paramName in fnEffect.parameters.keys.sortedWith(cmp)) {
                    val param = fnEffect.parameters.getValue(paramName)
                    sortedParams[paramName] = ManifestParameterMemoryEffect(
                        access = param.access.wireValue,
                        retained = param.retained,
                        consumed = param.consumed,
                    )
                }
                sortedFns[fnId] = ManifestFunctionMemoryEffect(
                    parameters = sortedParams,
                    returnAliases = fnEffect.returnAliases.distinct().sortedWith(cmp),
                )
            }
            return ManifestMemoryMetadata(functions = sortedFns)
        }
    }
}

data class KotlManifest(
    val format: Int = MANIFEST_FORMAT_VERSION,
    val registry: String = MANIFEST_REGISTRY_CORE_1,
    val producer: ManifestProducer,
    val component: ManifestComponent,
    val status: ManifestStatus,
    val requirements: ManifestRequirements,
    val dependencies: List<String>,
    val files: List<ManifestFile>,
    val checks: List<ManifestCheck>,
    val memory: ManifestMemoryMetadata? = null,
)
