package com.sunnychung.lib.multiplatform.kotlite.compiler.registry

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrFaultKind
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.CanonicalHashBuilder
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.ParamAccessMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract
import com.sunnychung.lib.multiplatform.kotlite.model.XmmIntrinsics

/**
 * Explicit version of the Phase 7 Kotl standard library operation registry.
 * Any change to registered signatures, lowering semantics, work costs, or storage contracts
 * bumps this version and alters [StdlibOperationRegistry.fingerprintSha256].
 */
const val STDLIB_REGISTRY_VERSION: Int = 1

/**
 * Provenance of a Kotl stdlib operation: generated from `:stdlib/src/kotlinheader` via
 * `:stdlib-generator`, or implemented by hand in `:stdlib` (e.g. `ArrayLibModule`,
 * `NumbersLibModule`, `SequenceValue`, `IOLibModule`).
 */
enum class StdlibOrigin {
    GENERATED_HEADER,
    HANDWRITTEN_MODULE,
}

/**
 * Static work-cost classification of a registered stdlib operation.
 */
enum class OperationCost {
    CONSTANT,
    LINEAR_INPUT,
    BOUNDED_BY_TAKE,
    CALLBACK_DRIVEN,
}

/**
 * Explicit compiler lowering disposition for a registered stdlib operation.
 * Zero host reflection fallback exists anywhere in the compiler.
 */
enum class OperationLoweringKind {
    FUSED_SEQUENCE_SOURCE,
    FUSED_SEQUENCE_STAGE,
    FUSED_SEQUENCE_TERMINAL,
    EAGER_ARRAY_OP,
    DIRECT_INTRINSIC,
    BOUNDED_STRING_OP,
    INTERPRETER_ONLY_REJECT,
}

/**
 * Immutable specification of a single Kotl stdlib overload, mapping its canonical signature
 * to exact interpreter semantics (including edge cases), work cost, Phase 6 storage/alias
 * contract, fault behavior, and compiler lowering disposition.
 */
data class OperationRegistryEntry(
    val apiId: String,
    val origin: StdlibOrigin,
    val moduleName: String,
    val ownerType: String?,
    val name: String,
    val paramTypes: List<String>,
    val returnType: String,
    val interpreterSemantics: String,
    val workCost: OperationCost,
    val storageContract: StorageBindingContract,
    val loweringKind: OperationLoweringKind,
    val resultAliasesInput: Boolean = false,
    val allocatesCallerBuffer: Boolean = false,
    val singleUseOnly: Boolean = false,
    val reusableSequence: Boolean = false,
    val possibleFaults: Set<IrFaultKind> = emptySet(),
) {
    init {
        require(apiId.isNotBlank()) { "OperationRegistryEntry.apiId must be non-blank" }
        require(name.isNotBlank()) { "OperationRegistryEntry.name must be non-blank" }
        require(moduleName.isNotBlank()) { "OperationRegistryEntry.moduleName must be non-blank" }
        require(!(singleUseOnly && reusableSequence)) {
            "Operation '$apiId' cannot be both singleUseOnly and reusableSequence"
        }
    }
}

/**
 * Immutable, explicitly versioned standard library operation registry covering both
 * `:stdlib-generator` headers (`Range.kt`, `Text.kt`, `Byte.kt`, `Core.kt`, `Math.kt`,
 * `Regex.kt`, `Collections.kt`) and handwritten modules (`ArrayLibModule`, `NumbersLibModule`,
 * `Sequence`, `IOLibModule`).
 *
 * ZERO host reflection fallback: any operation absent from this registry fails closed with
 * `KOTL-IR-UNREGISTERED-OP`.
 */
class StdlibOperationRegistry private constructor(
    val version: Int,
    entries: List<OperationRegistryEntry>,
) {
    val entries: List<OperationRegistryEntry> = entries.toList()

    private val byApiId: Map<String, OperationRegistryEntry>
    private val byOwnerAndName: Map<Pair<String?, String>, List<OperationRegistryEntry>>

    init {
        val idMap = LinkedHashMap<String, OperationRegistryEntry>(entries.size)
        for (e in entries) {
            require(e.apiId !in idMap) {
                "Duplicate apiId '${e.apiId}' in StdlibOperationRegistry v$version"
            }
            idMap[e.apiId] = e
        }
        byApiId = idMap
        byOwnerAndName = entries.groupBy { it.ownerType to it.name }
    }

    val fingerprintSha256: String by lazy {
        val h = CanonicalHashBuilder("kotl.stdlib-registry.v$version")
        h.writeInt(version)
        h.writeInt(this.entries.size)
        for (e in this.entries.sortedBy { it.apiId }) {
            h.writeString(e.apiId)
            h.writeString(e.origin.name)
            h.writeString(e.moduleName)
            h.writeNullableString(e.ownerType)
            h.writeString(e.name)
            h.writeStringList(e.paramTypes)
            h.writeString(e.returnType)
            h.writeString(e.interpreterSemantics)
            h.writeString(e.workCost.name)
            h.writeString(e.loweringKind.name)
            h.writeBool(e.resultAliasesInput)
            h.writeBool(e.allocatesCallerBuffer)
            h.writeBool(e.singleUseOnly)
            h.writeBool(e.reusableSequence)
            h.writeStringList(e.possibleFaults.map { it.name }.sorted())
            h.writeString(e.storageContract.bindingId)
            h.writeInt(e.storageContract.contractVersion)
            h.writeStringList(e.storageContract.paramModes.map { it.name })
            h.writeBool(e.storageContract.allocatesNativeHeap)
            h.writeBool(e.storageContract.mayFault)
            h.writeNullableLong(e.storageContract.outputMaxBytes)
        }
        h.digestHex()
    }

    fun findByApiId(apiId: String): OperationRegistryEntry? = byApiId[apiId]

    fun findByOwnerAndName(ownerType: String?, name: String): List<OperationRegistryEntry> =
        byOwnerAndName[ownerType to name].orEmpty()

    /**
     * Resolves an operation strictly from explicit registry entries (never via reflection).
     * Matches exact [apiId] first, then exact `(ownerType, name, arity, paramTypes)` with
     * generic owner normalization (`Sequence<Int>` -> `Sequence`, `List<Int>` -> `List`).
     */
    fun resolveOrNull(
        targetId: String?,
        ownerType: String?,
        name: String,
        argTypes: List<String>,
    ): OperationRegistryEntry? {
        if (targetId != null) {
            byApiId[targetId]?.let { return it }
            // Also check normalized targetId without generic arguments on owner type (e.g. Sequence<Int>.count() -> Sequence.count())
            val normalizedTarget = normalizeGenericOwnerInApiId(targetId)
            if (normalizedTarget != targetId) {
                byApiId[normalizedTarget]?.let { return it }
            }
        }

        val normalizedOwner = ownerType?.let(::normalizeOwnerType)
        val candidates = buildList {
            addAll(byOwnerAndName[ownerType to name].orEmpty())
            if (ownerType != null && normalizedOwner != ownerType) {
                addAll(byOwnerAndName[normalizedOwner to name].orEmpty())
            }
            if (normalizedOwner == "List" || normalizedOwner == "MutableList" || normalizedOwner == "Set") {
                addAll(byOwnerAndName["Iterable" to name].orEmpty())
            }
        }.distinctBy { it.apiId }

        if (candidates.isEmpty()) return null

        val exactArity = candidates.filter { it.paramTypes.size == argTypes.size }
        if (exactArity.size == 1) {
            val single = exactArity.single()
            if (paramsCompatible(single.paramTypes, argTypes)) return single
        } else if (exactArity.isNotEmpty()) {
            exactArity.firstOrNull { entry -> entry.paramTypes == argTypes }?.let { return it }
            exactArity.firstOrNull { entry -> paramsCompatible(entry.paramTypes, argTypes) }?.let { return it }
        }

        // Vararg fallback for explicit vararg entries (e.g. `listOf(vararg T)`, `mutableListOf(vararg T)`)
        val varargCandidates = candidates.filter { entry ->
            entry.paramTypes.lastOrNull()?.startsWith("vararg ") == true &&
                argTypes.size >= entry.paramTypes.size - 1
        }
        return varargCandidates.firstOrNull { entry ->
            val fixedCount = entry.paramTypes.size - 1
            val varargElemType = entry.paramTypes.last().removePrefix("vararg ").trim()
            val expandedExpected = entry.paramTypes.take(fixedCount) +
                List(argTypes.size - fixedCount) { varargElemType }
            paramsCompatible(expandedExpected, argTypes)
        }
    }

    private fun normalizeOwnerType(raw: String): String {
        val noNull = raw.removeSuffix("?")
        val lt = noNull.indexOf('<')
        return if (lt >= 0) noNull.substring(0, lt) else noNull
    }

    private fun normalizeGenericOwnerInApiId(apiId: String): String {
        val dot = apiId.indexOf('.')
        if (dot <= 0) return apiId
        val ownerPart = apiId.substring(0, dot)
        val lt = ownerPart.indexOf('<')
        if (lt < 0) return apiId
        return ownerPart.substring(0, lt) + apiId.substring(dot)
    }

    private fun paramsCompatible(expected: List<String>, actual: List<String>): Boolean {
        if (expected.size != actual.size) return false
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            if (e == a) continue
            if (e == "Any" || e == "Any?" || e == "T" || e == "R" || e == "K" || e == "V") continue
            if (e.contains("->") && a.contains("->")) continue
            if (normalizeOwnerType(e) == normalizeOwnerType(a)) continue
            if (e.endsWith("?") && e.removeSuffix("?") == a) continue
            return false
        }
        return true
    }

    companion object {
        fun of(version: Int = STDLIB_REGISTRY_VERSION, entries: List<OperationRegistryEntry>): StdlibOperationRegistry =
            StdlibOperationRegistry(version, entries)

        private fun pureContract(
            id: String,
            paramCount: Int,
            mayFault: Boolean = false,
            outputMaxBytes: Long? = null,
            allocatesNativeHeap: Boolean = false,
            retainedParamIndices: Set<Int> = emptySet(),
            desc: String = "",
        ): StorageBindingContract = StorageBindingContract(
            bindingId = "stdlib.$id",
            contractVersion = STDLIB_REGISTRY_VERSION,
            cSymbol = "kotl_stdlib_${id.replace(Regex("[^A-Za-z0-9_]"), "_")}",
            paramModes = List(paramCount) { idx ->
                if (idx in retainedParamIndices) ParamAccessMode.RETAIN else ParamAccessMode.READ
            },
            retainedParamIndices = retainedParamIndices,
            allocatesNativeHeap = allocatesNativeHeap,
            modeled = !allocatesNativeHeap,
            mayFault = mayFault,
            outputMaxBytes = outputMaxBytes,
            description = desc,
        )

        private fun rwContract(
            id: String,
            modes: List<ParamAccessMode>,
            mayFault: Boolean = false,
            outputMaxBytes: Long? = null,
            desc: String = "",
        ): StorageBindingContract = StorageBindingContract(
            bindingId = "stdlib.$id",
            contractVersion = STDLIB_REGISTRY_VERSION,
            cSymbol = "kotl_stdlib_${id.replace(Regex("[^A-Za-z0-9_]"), "_")}",
            paramModes = modes,
            mayFault = mayFault,
            outputMaxBytes = outputMaxBytes,
            description = desc,
        )

        /**
         * Canonical immutable v1 standard library operation registry covering both `:stdlib-generator`
         * header modules and handwritten `:stdlib` modules.
         */
        val V1: StdlibOperationRegistry by lazy { buildV1() }

        private fun buildV1(): StdlibOperationRegistry {
            val list = mutableListOf<OperationRegistryEntry>()

            // =====================================================================
            // 1. Handwritten NumbersLibModule & Core.kt numeric conversions/bitwise
            // =====================================================================
            val intBitwiseOps = listOf(
                Triple("shl", "Int", "Masked left shift: a shl (bitCount and 31); wrapping 32-bit two's-complement, never UB."),
                Triple("shr", "Int", "Masked arithmetic right shift: sign-extending a shr (bitCount and 31), never UB."),
                Triple("ushr", "Int", "Masked logical right shift: zero-filling a ushr (bitCount and 31), never UB."),
                Triple("and", "Int", "Bitwise AND of 32-bit signed integers."),
                Triple("or", "Int", "Bitwise OR of 32-bit signed integers."),
                Triple("xor", "Int", "Bitwise XOR of 32-bit signed integers."),
            )
            for ((op, param, sem) in intBitwiseOps) {
                list += OperationRegistryEntry(
                    apiId = "Int.$op($param)",
                    origin = StdlibOrigin.HANDWRITTEN_MODULE,
                    moduleName = "NumbersLibModule",
                    ownerType = "Int",
                    name = op,
                    paramTypes = listOf(param),
                    returnType = "Int",
                    interpreterSemantics = sem,
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("Int.$op", 2, outputMaxBytes = 4L, desc = sem),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
            }
            list += OperationRegistryEntry(
                apiId = "Int.inv()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "NumbersLibModule",
                ownerType = "Int",
                name = "inv",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Bitwise complement of 32-bit signed integer.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Int.inv", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )

            val longBitwiseOps = listOf(
                Triple("shl", "Int", "Masked 64-bit left shift (bitCount and 63); wrapping two's-complement."),
                Triple("shr", "Int", "Masked 64-bit arithmetic right shift (bitCount and 63)."),
                Triple("ushr", "Int", "Masked 64-bit logical right shift (bitCount and 63)."),
                Triple("and", "Long", "Bitwise AND of 64-bit signed integers."),
                Triple("or", "Long", "Bitwise OR of 64-bit signed integers."),
                Triple("xor", "Long", "Bitwise XOR of 64-bit signed integers."),
            )
            for ((op, param, sem) in longBitwiseOps) {
                list += OperationRegistryEntry(
                    apiId = "Long.$op($param)",
                    origin = StdlibOrigin.HANDWRITTEN_MODULE,
                    moduleName = "NumbersLibModule",
                    ownerType = "Long",
                    name = op,
                    paramTypes = listOf(param),
                    returnType = "Long",
                    interpreterSemantics = sem,
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("Long.$op", 2, outputMaxBytes = 8L, desc = sem),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
            }
            list += OperationRegistryEntry(
                apiId = "Long.inv()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "NumbersLibModule",
                ownerType = "Long",
                name = "inv",
                paramTypes = emptyList(),
                returnType = "Long",
                interpreterSemantics = "Bitwise complement of 64-bit signed integer.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Long.inv", 1, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )

            for (unsignedType in listOf("UInt", "ULong")) {
                val widthBytes = if (unsignedType == "UInt") 4L else 8L
                val mask = if (unsignedType == "UInt") 31 else 63
                for (op in listOf("shl", "shr")) {
                    list += OperationRegistryEntry(
                        apiId = "$unsignedType.$op(Int)",
                        origin = StdlibOrigin.HANDWRITTEN_MODULE,
                        moduleName = "NumbersLibModule",
                        ownerType = unsignedType,
                        name = op,
                        paramTypes = listOf("Int"),
                        returnType = unsignedType,
                        interpreterSemantics = "Unsigned $op masked by $mask; zero-fills vacated bits.",
                        workCost = OperationCost.CONSTANT,
                        storageContract = pureContract("$unsignedType.$op", 2, outputMaxBytes = widthBytes),
                        loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                    )
                }
                for (op in listOf("and", "or", "xor")) {
                    list += OperationRegistryEntry(
                        apiId = "$unsignedType.$op($unsignedType)",
                        origin = StdlibOrigin.HANDWRITTEN_MODULE,
                        moduleName = "NumbersLibModule",
                        ownerType = unsignedType,
                        name = op,
                        paramTypes = listOf(unsignedType),
                        returnType = unsignedType,
                        interpreterSemantics = "Bitwise $op on $unsignedType.",
                        workCost = OperationCost.CONSTANT,
                        storageContract = pureContract("$unsignedType.$op", 2, outputMaxBytes = widthBytes),
                        loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                    )
                }
                list += OperationRegistryEntry(
                    apiId = "$unsignedType.inv()",
                    origin = StdlibOrigin.HANDWRITTEN_MODULE,
                    moduleName = "NumbersLibModule",
                    ownerType = unsignedType,
                    name = "inv",
                    paramTypes = emptyList(),
                    returnType = unsignedType,
                    interpreterSemantics = "Bitwise complement of $unsignedType.",
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("$unsignedType.inv", 1, outputMaxBytes = widthBytes),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
            }

            for (op in listOf("and", "or", "xor")) {
                list += OperationRegistryEntry(
                    apiId = "Boolean.$op(Boolean)",
                    origin = StdlibOrigin.HANDWRITTEN_MODULE,
                    moduleName = "NumbersLibModule",
                    ownerType = "Boolean",
                    name = op,
                    paramTypes = listOf("Boolean"),
                    returnType = "Boolean",
                    interpreterSemantics = "Eager (non-short-circuiting) logical $op; evaluates both operands left-to-right.",
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("Boolean.$op", 2, outputMaxBytes = 1L),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
            }

            val intTypes = listOf("Int" to 4L, "Long" to 8L, "UInt" to 4L, "ULong" to 8L)
            for ((src, _) in intTypes) {
                for ((dst, dstBytes) in intTypes) {
                    val isCoreGen = (src == "Int" && dst == "Long") || (src == "Long" && dst == "Int")
                    list += OperationRegistryEntry(
                        apiId = "$src.to$dst()",
                        origin = if (isCoreGen) StdlibOrigin.GENERATED_HEADER else StdlibOrigin.HANDWRITTEN_MODULE,
                        moduleName = if (isCoreGen) "Core.kt" else "NumbersLibModule",
                        ownerType = src,
                        name = "to$dst",
                        paramTypes = emptyList(),
                        returnType = dst,
                        interpreterSemantics = "Exact Kotlin fixed-width integer conversion $src -> $dst (sign-extends signed widening, zero-extends unsigned widening, truncates bits on narrowing; no overflow trap).",
                        workCost = OperationCost.CONSTANT,
                        storageContract = pureContract("$src.to$dst", 1, outputMaxBytes = dstBytes),
                        loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                    )
                }
                for (fp in listOf("Float", "Double")) {
                    val isCoreGen = (src == "Int" || src == "Long") && fp == "Double"
                    list += OperationRegistryEntry(
                        apiId = "$src.to$fp()",
                        origin = if (isCoreGen) StdlibOrigin.GENERATED_HEADER else StdlibOrigin.HANDWRITTEN_MODULE,
                        moduleName = if (isCoreGen) "Core.kt" else "NumbersLibModule",
                        ownerType = src,
                        name = "to$fp",
                        paramTypes = emptyList(),
                        returnType = fp,
                        interpreterSemantics = "Converts $src to IEEE-754 $fp; rejected under no-float firmware profile.",
                        workCost = OperationCost.CONSTANT,
                        storageContract = pureContract("$src.to$fp", 1, outputMaxBytes = if (fp == "Float") 4L else 8L),
                        loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                    )
                }
            }
            for (fp in listOf("Float", "Double")) {
                for (pred in listOf("isNaN", "isInfinite", "isFinite")) {
                    list += OperationRegistryEntry(
                        apiId = "$fp.$pred()",
                        origin = if (fp == "Double") StdlibOrigin.GENERATED_HEADER else StdlibOrigin.HANDWRITTEN_MODULE,
                        moduleName = if (fp == "Double") "Core.kt" else "NumbersLibModule",
                        ownerType = fp,
                        name = pred,
                        paramTypes = emptyList(),
                        returnType = "Boolean",
                        interpreterSemantics = "IEEE-754 $fp predicate $pred (NaN/infinity semantics); rejected under no-float profile.",
                        workCost = OperationCost.CONSTANT,
                        storageContract = pureContract("$fp.$pred", 1, outputMaxBytes = 1L),
                        loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                    )
                }
            }

            // =====================================================================
            // 2. Generated Range.kt (IntRange / LongRange / progressions)
            // =====================================================================
            for (numType in listOf("Int", "Long")) {
                val rangeType = "${numType}Range"
                val progType = "${numType}Progression"
                list += OperationRegistryEntry(
                    apiId = "$numType.rangeTo($numType)",
                    origin = StdlibOrigin.GENERATED_HEADER,
                    moduleName = "Range.kt",
                    ownerType = numType,
                    name = "rangeTo",
                    paramTypes = listOf(numType),
                    returnType = rangeType,
                    interpreterSemantics = "Closed inclusive range a..b; empty if a > b; handles ${numType}.MAX_VALUE without wraparound infinite loop.",
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("$numType.rangeTo", 2),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
                list += OperationRegistryEntry(
                    apiId = "$numType.until($numType)",
                    origin = StdlibOrigin.GENERATED_HEADER,
                    moduleName = "Range.kt",
                    ownerType = numType,
                    name = "until",
                    paramTypes = listOf(numType),
                    returnType = rangeType,
                    interpreterSemantics = "Half-open range [a, b); empty if a >= b (including b == ${numType}.MIN_VALUE).",
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("$numType.until", 2),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
                list += OperationRegistryEntry(
                    apiId = "$numType.rangeUntil($numType)",
                    origin = StdlibOrigin.GENERATED_HEADER,
                    moduleName = "Range.kt",
                    ownerType = numType,
                    name = "rangeUntil",
                    paramTypes = listOf(numType),
                    returnType = rangeType,
                    interpreterSemantics = "Half-open range a..<b; empty if a >= b.",
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("$numType.rangeUntil", 2),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
                list += OperationRegistryEntry(
                    apiId = "$numType.downTo($numType)",
                    origin = StdlibOrigin.GENERATED_HEADER,
                    moduleName = "Range.kt",
                    ownerType = numType,
                    name = "downTo",
                    paramTypes = listOf(numType),
                    returnType = progType,
                    interpreterSemantics = "Descending inclusive progression a downTo b; empty if a < b; safe at ${numType}.MIN_VALUE.",
                    workCost = OperationCost.CONSTANT,
                    storageContract = pureContract("$numType.downTo", 2),
                    loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                )
            }
            list += OperationRegistryEntry(
                apiId = "IntRange.random()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Range.kt",
                ownerType = "IntRange",
                name = "random",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Non-deterministic random element from IntRange; throws NoSuchElementException if empty; interpreter-only.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntRange.random", 1, mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                possibleFaults = setOf(IrFaultKind.NO_SUCH_ELEMENT),
            )

            // =====================================================================
            // 3. Handwritten ArrayLibModule (IntArray core + eager ops + sequence source)
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = "IntArray(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = null,
                name = "IntArray",
                paramTypes = listOf("Int"),
                returnType = "IntArray",
                interpreterSemantics = "Allocates zero-initialized IntArray of length size; throws IllegalArgumentException if size < 0; requires compile-time constant non-negative size in embedded mode.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("IntArray.ctor", 1, mayFault = true, desc = "Caller/frame bounded static IntArray slot."),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                allocatesCallerBuffer = true,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "IntArray(Int,(Int)->Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = null,
                name = "IntArray",
                paramTypes = listOf("Int", "(Int) -> Int"),
                returnType = "IntArray",
                interpreterSemantics = "Allocates IntArray(size) and invokes init(i) for i in 0 until size strictly left-to-right.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.ctorInit", 2, mayFault = true),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                allocatesCallerBuffer = true,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.size",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "size",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns exact element count of the IntArray.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.size", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.lastIndex",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "lastIndex",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns size - 1 (which is -1 for an empty IntArray).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.lastIndex", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.indices",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "indices",
                paramTypes = emptyList(),
                returnType = "IntRange",
                interpreterSemantics = "Returns IntRange 0 until size.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.indices", 1),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.get(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "get",
                paramTypes = listOf("Int"),
                returnType = "Int",
                interpreterSemantics = "Bounds-checked read at index; traps IndexOutOfBoundsException if index < 0 || index >= size.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.get", 2, mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.INDEX_OUT_OF_BOUNDS),
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.set(Int,Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "set",
                paramTypes = listOf("Int", "Int"),
                returnType = "Unit",
                interpreterSemantics = "Bounds-checked write at index; traps IndexOutOfBoundsException if index < 0 || index >= size.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("IntArray.set", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ, ParamAccessMode.READ), mayFault = true),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.INDEX_OUT_OF_BOUNDS),
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.asSequence()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "asSequence",
                paramTypes = emptyList(),
                returnType = "Sequence<Int>",
                interpreterSemantics = "Creates a reusable lazy Sequence<Int> view aliasing the backing IntArray without copying; must not outlive the backing array.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.asSequence", 1, desc = "Returns lazy view aliasing input IntArray; reusable."),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_SOURCE,
                resultAliasesInput = true,
                reusableSequence = true,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.forEach((Int)->Unit)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "forEach",
                paramTypes = listOf("(Int) -> Unit"),
                returnType = "Unit",
                interpreterSemantics = "Eagerly invokes action(elem) for every element in index order 0 until size; synchronous, no closure escape.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.forEach", 2),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.count()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "count",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns IntArray.size in O(1).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.count", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.count((Int)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "count",
                paramTypes = listOf("(Int) -> Boolean"),
                returnType = "Int",
                interpreterSemantics = "Eagerly evaluates predicate on every element in index order and counts true results.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.countPred", 2, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.sum()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "sum",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Sums all elements using wrapping 32-bit two's-complement Int addition; returns 0 for empty array.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("IntArray.sum", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.first()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "first",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns element at index 0; throws NoSuchElementException if empty.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.first", 1, mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                possibleFaults = setOf(IrFaultKind.NO_SUCH_ELEMENT),
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.firstOrNull()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "firstOrNull",
                paramTypes = emptyList(),
                returnType = "Int?",
                interpreterSemantics = "Returns element at index 0 or null if empty.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.firstOrNull", 1, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.any((Int)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "any",
                paramTypes = listOf("(Int) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting predicate scan left-to-right; returns true on first match, false if empty or none match.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.anyPred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.all((Int)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "all",
                paramTypes = listOf("(Int) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting predicate scan left-to-right; returns false on first mismatch, vacuously true if empty.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.allPred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.map((Int)->R)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "map",
                paramTypes = listOf("(Int) -> R"),
                returnType = "List<R>",
                interpreterSemantics = "Eagerly evaluates transform on ALL elements in strict left-to-right order into a newly allocated bounded buffer before returning; requires static upper bound in embedded mode.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.map", 2),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                allocatesCallerBuffer = true,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.filter((Int)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "filter",
                paramTypes = listOf("(Int) -> Boolean"),
                returnType = "List<Int>",
                interpreterSemantics = "Eagerly evaluates predicate on ALL elements in strict left-to-right order into a bounded buffer of capacity <= input.size before returning; requires static upper bound.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("IntArray.filter", 2),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                allocatesCallerBuffer = true,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.isEmpty()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "isEmpty",
                paramTypes = emptyList(),
                returnType = "Boolean",
                interpreterSemantics = "Returns size == 0.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.isEmpty", 1, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.isNotEmpty()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "isNotEmpty",
                paramTypes = emptyList(),
                returnType = "Boolean",
                interpreterSemantics = "Returns size > 0.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IntArray.isNotEmpty", 1, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.sort()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "sort",
                paramTypes = emptyList(),
                returnType = "Unit",
                interpreterSemantics = "In-place O(n log n) sort; not yet lowered in Phase 7 embedded profile.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = rwContract("IntArray.sort", listOf(ParamAccessMode.WRITE)),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "IntArray.contentToString()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "IntArray",
                name = "contentToString",
                paramTypes = emptyList(),
                returnType = "String",
                interpreterSemantics = "Dynamic string formatting of unbounded array; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("IntArray.contentToString", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )

            // =====================================================================
            // 4. Handwritten Sequence (SequenceValue.kt) - Fused + Reference Lowering
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = "Sequence.filter((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "filter",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Sequence<T>",
                interpreterSemantics = "Lazy intermediate filter stage; evaluates predicate strictly on demand per upstream element; preserves reusability of upstream sequence.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.filter", 2),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_STAGE,
                resultAliasesInput = true,
                reusableSequence = true,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.filterNot((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "filterNot",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Sequence<T>",
                interpreterSemantics = "Lazy intermediate inverted filter stage; yields elements where predicate returns false.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.filterNot", 2),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_STAGE,
                resultAliasesInput = true,
                reusableSequence = true,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.map((T)->R)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "map",
                paramTypes = listOf("(T) -> R"),
                returnType = "Sequence<R>",
                interpreterSemantics = "Lazy intermediate transform stage; invokes transform on demand per upstream element; preserves reusability.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.map", 2),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_STAGE,
                resultAliasesInput = true,
                reusableSequence = true,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.take(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "take",
                paramTypes = listOf("Int"),
                returnType = "Sequence<T>",
                interpreterSemantics = "Eagerly checks require(n >= 0) trapping IllegalArgumentException if n < 0; yields at most n elements and short-circuits upstream immediately once n elements are produced (0 pulls if n == 0).",
                workCost = OperationCost.BOUNDED_BY_TAKE,
                storageContract = pureContract("Sequence.take", 2, mayFault = true),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_STAGE,
                resultAliasesInput = true,
                reusableSequence = true,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.drop(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "drop",
                paramTypes = listOf("Int"),
                returnType = "Sequence<T>",
                interpreterSemantics = "Eagerly checks require(n >= 0) trapping IllegalArgumentException if n < 0; skips first n upstream elements lazily.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Sequence.drop", 2, mayFault = true),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_STAGE,
                resultAliasesInput = true,
                reusableSequence = true,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.count()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "count",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Terminal operation counting all yielded elements; returns 0 on empty sequence.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Sequence.count", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.count((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "count",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Int",
                interpreterSemantics = "Terminal operation counting elements matching predicate; returns 0 on empty sequence.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.countPred", 2, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.sum()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "sum",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Terminal operation summing numeric elements using wrapping two's-complement addition; returns 0 on empty sequence.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Sequence.sum", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.first()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "first",
                paramTypes = emptyList(),
                returnType = "T",
                interpreterSemantics = "Terminal operation returning first yielded element and stopping immediately; throws NoSuchElementException if empty.",
                workCost = OperationCost.BOUNDED_BY_TAKE,
                storageContract = pureContract("Sequence.first", 1, mayFault = true),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
                possibleFaults = setOf(IrFaultKind.NO_SUCH_ELEMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.first((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "first",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "T",
                interpreterSemantics = "Terminal operation returning first element matching predicate and stopping immediately; throws NoSuchElementException if none match.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.firstPred", 2, mayFault = true),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
                possibleFaults = setOf(IrFaultKind.NO_SUCH_ELEMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.firstOrNull()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "firstOrNull",
                paramTypes = emptyList(),
                returnType = "T?",
                interpreterSemantics = "Terminal operation returning first yielded element or null if empty; stops immediately after first element.",
                workCost = OperationCost.BOUNDED_BY_TAKE,
                storageContract = pureContract("Sequence.firstOrNull", 1),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.firstOrNull((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "firstOrNull",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "T?",
                interpreterSemantics = "Terminal operation returning first element matching predicate or null if none match; stops immediately.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.firstOrNullPred", 2),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.any()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "any",
                paramTypes = emptyList(),
                returnType = "Boolean",
                interpreterSemantics = "Returns true on first yielded element (stopping immediately), false if empty.",
                workCost = OperationCost.BOUNDED_BY_TAKE,
                storageContract = pureContract("Sequence.any", 1, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.any((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "any",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting terminal: returns true on first matching element, false if empty or none match.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.anyPred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.all((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "all",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting terminal: returns false on first mismatch, vacuously true if empty.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.allPred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.none((T)->Boolean)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "none",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting terminal: returns false on first match, vacuously true if empty.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.nonePred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.forEach((T)->Unit)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "forEach",
                paramTypes = listOf("(T) -> Unit"),
                returnType = "Unit",
                interpreterSemantics = "Terminal operation executing action for each yielded element in order.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Sequence.forEach", 2),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.toIntArray()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "toIntArray",
                paramTypes = emptyList(),
                returnType = "IntArray",
                interpreterSemantics = "Materializes Sequence<Int> into a bounded caller/frame IntArray when static upper bound is proven (source IntArray(N) or take(constK)); fails closed KOTL-XMM-005 if unbounded.",
                workCost = OperationCost.BOUNDED_BY_TAKE,
                storageContract = pureContract("Sequence.toIntArray", 1),
                loweringKind = OperationLoweringKind.FUSED_SEQUENCE_TERMINAL,
                allocatesCallerBuffer = true,
            )
            // Interpreter-only Sequence operations (dynamic/unbounded/single-use)
            list += OperationRegistryEntry(
                apiId = "generateSequence(T?,(T)->T?)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = null,
                name = "generateSequence",
                paramTypes = listOf("T?", "(T) -> T?"),
                returnType = "Sequence<T>",
                interpreterSemantics = "Potentially infinite seed-driven sequence; interpreter-only under Phase 7.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("generateSequence", 2, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                singleUseOnly = true,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.distinct()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "distinct",
                paramTypes = emptyList(),
                returnType = "Sequence<T>",
                interpreterSemantics = "Requires dynamic hash set proportional to unique items; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Sequence.distinct", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.sorted()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "sorted",
                paramTypes = emptyList(),
                returnType = "Sequence<T>",
                interpreterSemantics = "Materializes full dynamic ArrayList to sort; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Sequence.sorted", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "Sequence.toList()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "Sequence",
                ownerType = "Sequence",
                name = "toList",
                paramTypes = emptyList(),
                returnType = "List<T>",
                interpreterSemantics = "Materializes unbounded dynamic List<T> on host heap; interpreter-only (use toIntArray() with static bound).",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Sequence.toList", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )

            // =====================================================================
            // 5. Generated Collections.kt (Bounded List<Int> eager pipeline ops + rejects)
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = "List.size",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "List",
                name = "size",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns element count of bounded eager Int list result.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("List.size", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "List.get(Int)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "List",
                name = "get",
                paramTypes = listOf("Int"),
                returnType = "T",
                interpreterSemantics = "Bounds-checked element read at index; traps IndexOutOfBoundsException if out of range.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("List.get", 2, mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                possibleFaults = setOf(IrFaultKind.INDEX_OUT_OF_BOUNDS),
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.forEach((T)->Unit)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "forEach",
                paramTypes = listOf("(T) -> Unit"),
                returnType = "Unit",
                interpreterSemantics = "Eagerly invokes action on every element of a bounded eager collection in left-to-right order.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Iterable.forEach", 2),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.map((T)->R)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "map",
                paramTypes = listOf("(T) -> R"),
                returnType = "List<R>",
                interpreterSemantics = "Eagerly maps all elements of a bounded collection left-to-right into a bounded buffer.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Iterable.map", 2),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                allocatesCallerBuffer = true,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.filter((T)->Boolean)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "filter",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "List<T>",
                interpreterSemantics = "Eagerly filters all elements of a bounded collection left-to-right into a bounded buffer.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Iterable.filter", 2),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                allocatesCallerBuffer = true,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.count()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "count",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns element count of bounded collection.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Iterable.count", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.count((T)->Boolean)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "count",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Int",
                interpreterSemantics = "Counts matching elements left-to-right.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Iterable.countPred", 2, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.sum()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "CollectionsLibModule",
                ownerType = "Iterable",
                name = "sum",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Wrapping two's-complement sum of Int elements; 0 if empty.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("Iterable.sum", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.first()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "first",
                paramTypes = emptyList(),
                returnType = "T",
                interpreterSemantics = "Returns first element or throws NoSuchElementException if empty.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Iterable.first", 1, mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                possibleFaults = setOf(IrFaultKind.NO_SUCH_ELEMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.firstOrNull()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "firstOrNull",
                paramTypes = emptyList(),
                returnType = "T?",
                interpreterSemantics = "Returns first element or null if empty.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Iterable.firstOrNull", 1),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.any((T)->Boolean)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "any",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting predicate scan; returns true on first match, false if empty.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Iterable.anyPred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "Iterable.all((T)->Boolean)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Collections.kt",
                ownerType = "Iterable",
                name = "all",
                paramTypes = listOf("(T) -> Boolean"),
                returnType = "Boolean",
                interpreterSemantics = "Short-circuiting predicate scan; returns false on first mismatch, true if empty.",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("Iterable.allPred", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
            )
            list += OperationRegistryEntry(
                apiId = "List.toIntArray()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "ArrayLibModule",
                ownerType = "List",
                name = "toIntArray",
                paramTypes = emptyList(),
                returnType = "IntArray",
                interpreterSemantics = "Copies bounded List<Int> into a freshly allocated IntArray of matching length.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("List.toIntArray", 1),
                loweringKind = OperationLoweringKind.EAGER_ARRAY_OP,
                allocatesCallerBuffer = true,
            )
            for (heapFactory in listOf("listOf", "mutableListOf", "mapOf", "mutableMapOf", "setOf", "mutableSetOf")) {
                list += OperationRegistryEntry(
                    apiId = "$heapFactory(vararg)",
                    origin = StdlibOrigin.GENERATED_HEADER,
                    moduleName = "Collections.kt",
                    ownerType = null,
                    name = heapFactory,
                    paramTypes = listOf("vararg Any?"),
                    returnType = "Any",
                    interpreterSemantics = "Allocates dynamic heap collection on host JVM/JS; rejected in zero-heap embedded builds.",
                    workCost = OperationCost.LINEAR_INPUT,
                    storageContract = pureContract(heapFactory, 1, allocatesNativeHeap = true),
                    loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                )
            }

            // =====================================================================
            // 6. Generated Text.kt (String bounded ops + interpreter-only rejects)
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = "String.length",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Text.kt",
                ownerType = "String",
                name = "length",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "UTF-16 code unit count matching Kotlin String.length (1 per BMP scalar including ASCII/µ/Ω/€, 2 per supplementary surrogate pair).",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("String.length", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.BOUNDED_STRING_OP,
            )
            list += OperationRegistryEntry(
                apiId = "String.isEmpty()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Text.kt",
                ownerType = "String",
                name = "isEmpty",
                paramTypes = emptyList(),
                returnType = "Boolean",
                interpreterSemantics = "Returns byte_len == 0 in O(1).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("String.isEmpty", 1, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.BOUNDED_STRING_OP,
            )
            list += OperationRegistryEntry(
                apiId = "String.isNotEmpty()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Text.kt",
                ownerType = "String",
                name = "isNotEmpty",
                paramTypes = emptyList(),
                returnType = "Boolean",
                interpreterSemantics = "Returns byte_len > 0 in O(1).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("String.isNotEmpty", 1, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.BOUNDED_STRING_OP,
            )
            list += OperationRegistryEntry(
                apiId = "String.equals(String?)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Text.kt",
                ownerType = "String",
                name = "equals",
                paramTypes = listOf("String?"),
                returnType = "Boolean",
                interpreterSemantics = "Exact UTF-8 byte sequence equality matching Kotlin String structural equality.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("String.equals", 2, outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.BOUNDED_STRING_OP,
            )
            for (heapStrOp in listOf("uppercase", "lowercase", "trim", "reversed")) {
                list += OperationRegistryEntry(
                    apiId = "String.$heapStrOp()",
                    origin = StdlibOrigin.GENERATED_HEADER,
                    moduleName = "Text.kt",
                    ownerType = "String",
                    name = heapStrOp,
                    paramTypes = emptyList(),
                    returnType = "String",
                    interpreterSemantics = "Allocates dynamic String on host heap (locale/Unicode case mapping); interpreter-only.",
                    workCost = OperationCost.LINEAR_INPUT,
                    storageContract = pureContract("String.$heapStrOp", 1, allocatesNativeHeap = true),
                    loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                )
            }
            list += OperationRegistryEntry(
                apiId = "String.repeat(Int)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Text.kt",
                ownerType = "String",
                name = "repeat",
                paramTypes = listOf("Int"),
                returnType = "String",
                interpreterSemantics = "Dynamic string repetition; throws IllegalArgumentException if n < 0; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("String.repeat", 2, mayFault = true, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "String.toRegex()",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Regex.kt",
                ownerType = "String",
                name = "toRegex",
                paramTypes = emptyList(),
                returnType = "Regex",
                interpreterSemantics = "Compiles dynamic regular expression; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("String.toRegex", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )

            // =====================================================================
            // 7. Generated Byte.kt & Math.kt & Core.kt & Handwritten IOLibModule
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = "ByteArray.size",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Byte.kt",
                ownerType = "ByteArray",
                name = "size",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Returns length of ByteArray; ByteArray lowering deferred past Phase 7 IntArray slice.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("ByteArray.size", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "ByteArray.decodeToString(Int,Int,Boolean)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Byte.kt",
                ownerType = "ByteArray",
                name = "decodeToString",
                paramTypes = listOf("Int", "Int", "Boolean"),
                returnType = "String",
                interpreterSemantics = "Allocates decoded UTF-8 String on host heap; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("ByteArray.decodeToString", 4, mayFault = true, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "abs(Int)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Math.kt",
                ownerType = null,
                name = "abs",
                paramTypes = listOf("Int"),
                returnType = "Int",
                interpreterSemantics = "Two's-complement absolute value of Int (abs(Int.MIN_VALUE) == Int.MIN_VALUE, matching Kotlin/JVM).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("abs.Int", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "min(Int,Int)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Math.kt",
                ownerType = null,
                name = "min",
                paramTypes = listOf("Int", "Int"),
                returnType = "Int",
                interpreterSemantics = "Returns smaller of two Int values.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("min.Int", 2, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "max(Int,Int)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Math.kt",
                ownerType = null,
                name = "max",
                paramTypes = listOf("Int", "Int"),
                returnType = "Int",
                interpreterSemantics = "Returns larger of two Int values.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("max.Int", 2, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "sqrt(Double)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Math.kt",
                ownerType = null,
                name = "sqrt",
                paramTypes = listOf("Double"),
                returnType = "Double",
                interpreterSemantics = "IEEE-754 square root (returns NaN for negative input); rejected under no-float profile.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("sqrt.Double", 1, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "repeat(Int,(Int)->Unit)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Core.kt",
                ownerType = null,
                name = "repeat",
                paramTypes = listOf("Int", "(Int) -> Unit"),
                returnType = "Unit",
                interpreterSemantics = "Executes action(i) for i in 0 until times (no-op if times <= 0).",
                workCost = OperationCost.CALLBACK_DRIVEN,
                storageContract = pureContract("repeat", 2),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "require(Boolean)",
                origin = StdlibOrigin.GENERATED_HEADER,
                moduleName = "Core.kt",
                ownerType = null,
                name = "require",
                paramTypes = listOf("Boolean"),
                returnType = "Unit",
                interpreterSemantics = "Traps IllegalArgumentException (KOTL_FAULT_ILLEGAL_ARGUMENT) if value is false.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("require", 1, mayFault = true),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "println()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "IOLibModule",
                ownerType = null,
                name = "println",
                paramTypes = emptyList(),
                returnType = "Unit",
                interpreterSemantics = "Unbounded host console output; interpreter-only (use explicit bounded writeLog(msg) on firmware).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("IOLibModule.println0", 0, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "println(Any?)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "IOLibModule",
                ownerType = null,
                name = "println",
                paramTypes = listOf("Any?"),
                returnType = "Unit",
                interpreterSemantics = "Unbounded host console output invoking toString(); interpreter-only (use bounded writeLog(msg) on firmware).",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("IOLibModule.println1", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "print(Any?)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "IOLibModule",
                ownerType = null,
                name = "print",
                paramTypes = listOf("Any?"),
                returnType = "Unit",
                interpreterSemantics = "Unbounded host console output; interpreter-only.",
                workCost = OperationCost.LINEAR_INPUT,
                storageContract = pureContract("IOLibModule.print1", 1, allocatesNativeHeap = true),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )

            // =====================================================================
            // 8. RandomLibModule (deterministic seeded XorWowRandom in firmware;
            //    ambient Random.Companion / float / heap-allocating byte arrays rejected)
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = "Random(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = null,
                name = "Random",
                paramTypes = listOf("Int"),
                returnType = "Random",
                interpreterSemantics = "Constructs deterministic Kotlin XorWowRandom seeded from Int (24 B stack state, zero heap).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Random.seedInt", 1, outputMaxBytes = 24L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random(Long)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = null,
                name = "Random",
                paramTypes = listOf("Long"),
                returnType = "Random",
                interpreterSemantics = "Constructs deterministic Kotlin XorWowRandom seeded from Long (24 B stack state, zero heap).",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Random.seedLong", 1, outputMaxBytes = 24L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextBits(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextBits",
                paramTypes = listOf("Int"),
                returnType = "Int",
                interpreterSemantics = "Advances XorWowRandom and returns upper bitCount bits.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextBits", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ), outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextInt()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextInt",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Advances XorWowRandom and returns next 32-bit Int.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextInt0", listOf(ParamAccessMode.WRITE), outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextInt(Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextInt",
                paramTypes = listOf("Int"),
                returnType = "Int",
                interpreterSemantics = "Returns uniform Int in [0, until); traps ILLEGAL_ARGUMENT if until <= 0.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextInt1", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextInt(Int,Int)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextInt",
                paramTypes = listOf("Int", "Int"),
                returnType = "Int",
                interpreterSemantics = "Returns uniform Int in [from, until); traps ILLEGAL_ARGUMENT if from >= until.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextInt2", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextLong()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextLong",
                paramTypes = emptyList(),
                returnType = "Long",
                interpreterSemantics = "Advances XorWowRandom twice and returns next 64-bit Long.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextLong0", listOf(ParamAccessMode.WRITE), outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextLong(Long)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextLong",
                paramTypes = listOf("Long"),
                returnType = "Long",
                interpreterSemantics = "Returns uniform Long in [0, until); traps ILLEGAL_ARGUMENT if until <= 0.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextLong1", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextLong(Long,Long)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextLong",
                paramTypes = listOf("Long", "Long"),
                returnType = "Long",
                interpreterSemantics = "Returns uniform Long in [from, until); traps ILLEGAL_ARGUMENT if from >= until.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextLong2", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextBoolean()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextBoolean",
                paramTypes = emptyList(),
                returnType = "Boolean",
                interpreterSemantics = "Returns nextBits(1) != 0.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextBoolean", listOf(ParamAccessMode.WRITE), outputMaxBytes = 1L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextUInt()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextUInt",
                paramTypes = emptyList(),
                returnType = "UInt",
                interpreterSemantics = "Returns nextInt().toUInt().",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextUInt0", listOf(ParamAccessMode.WRITE), outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextUInt(UInt)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextUInt",
                paramTypes = listOf("UInt"),
                returnType = "UInt",
                interpreterSemantics = "Returns uniform UInt in [0u, until); traps ILLEGAL_ARGUMENT if until == 0u.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextUInt1", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextUInt(UInt,UInt)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextUInt",
                paramTypes = listOf("UInt", "UInt"),
                returnType = "UInt",
                interpreterSemantics = "Returns uniform UInt in [from, until); traps ILLEGAL_ARGUMENT if from >= until.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextUInt2", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextULong()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextULong",
                paramTypes = emptyList(),
                returnType = "ULong",
                interpreterSemantics = "Returns nextLong().toULong().",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextULong0", listOf(ParamAccessMode.WRITE), outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextULong(ULong)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextULong",
                paramTypes = listOf("ULong"),
                returnType = "ULong",
                interpreterSemantics = "Returns uniform ULong in [0uL, until); traps ILLEGAL_ARGUMENT if until == 0uL.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextULong1", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextULong(ULong,ULong)",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextULong",
                paramTypes = listOf("ULong", "ULong"),
                returnType = "ULong",
                interpreterSemantics = "Returns uniform ULong in [from, until); traps ILLEGAL_ARGUMENT if from >= until.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextULong2", listOf(ParamAccessMode.WRITE, ParamAccessMode.READ, ParamAccessMode.READ), mayFault = true, outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                possibleFaults = setOf(IrFaultKind.ILLEGAL_ARGUMENT),
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextDouble()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextDouble",
                paramTypes = emptyList(),
                returnType = "Double",
                interpreterSemantics = "Floating-point random rejected under no-float embedded profile.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextDouble0", listOf(ParamAccessMode.WRITE), outputMaxBytes = 8L),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "Random.nextFloat()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random",
                name = "nextFloat",
                paramTypes = emptyList(),
                returnType = "Float",
                interpreterSemantics = "Floating-point random rejected under no-float embedded profile.",
                workCost = OperationCost.CONSTANT,
                storageContract = rwContract("Random.nextFloat", listOf(ParamAccessMode.WRITE), outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )
            list += OperationRegistryEntry(
                apiId = "Random.Companion.nextInt()",
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "RandomLibModule",
                ownerType = "Random.Companion",
                name = "nextInt",
                paramTypes = emptyList(),
                returnType = "Int",
                interpreterSemantics = "Ambient host entropy is forbidden on deterministic embedded targets; use seeded Random(seed) or a board TRNG intrinsic.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract("Random.Companion.nextInt0", 1, outputMaxBytes = 4L),
                loweringKind = OperationLoweringKind.INTERPRETER_ONLY_REJECT,
            )

            // =====================================================================
            // Extreme Memory Management (XMM) compiler-recognized intrinsics
            // =====================================================================
            list += OperationRegistryEntry(
                apiId = XmmIntrinsics.RECLAIM_ID,
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "XmmIntrinsics",
                ownerType = null,
                name = "reclaim",
                paramTypes = listOf("() -> R"),
                returnType = "R",
                interpreterSemantics = "Executes block() directly in an explicit deterministic reclaim scope with zero runtime overhead.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract(
                    id = "xmm.reclaim",
                    paramCount = 1,
                    mayFault = false,
                    allocatesNativeHeap = false,
                    desc = "Explicit deterministic XMM reclaim scope boundary.",
                ),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = XmmIntrinsics.BORROW_ID,
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "XmmIntrinsics",
                ownerType = null,
                name = "borrow",
                paramTypes = listOf("T", "(T) -> R"),
                returnType = "R",
                interpreterSemantics = "Executes block(value) with a scoped non-escaping borrow of value and zero runtime overhead.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract(
                    id = "xmm.borrow",
                    paramCount = 2,
                    mayFault = false,
                    allocatesNativeHeap = false,
                    desc = "Explicit XMM scoped borrow boundary.",
                ),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )
            list += OperationRegistryEntry(
                apiId = XmmIntrinsics.SURRENDER_ID,
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "XmmIntrinsics",
                ownerType = null,
                name = "surrender",
                paramTypes = listOf("T"),
                returnType = "T",
                interpreterSemantics = "Explicitly surrenders ownership of value and returns it directly with zero copy and zero runtime overhead.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract(
                    id = "xmm.surrender",
                    paramCount = 1,
                    mayFault = false,
                    allocatesNativeHeap = false,
                    desc = "Explicit XMM ownership surrender expression.",
                ),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
                resultAliasesInput = true,
            )
            list += OperationRegistryEntry(
                apiId = XmmIntrinsics.SURRENDER_SCOPED_ID,
                origin = StdlibOrigin.HANDWRITTEN_MODULE,
                moduleName = "XmmIntrinsics",
                ownerType = null,
                name = "surrender",
                paramTypes = listOf("T", "(T) -> R"),
                returnType = "R",
                interpreterSemantics = "Explicitly surrenders ownership of value into block(value) with zero copy and zero runtime overhead.",
                workCost = OperationCost.CONSTANT,
                storageContract = pureContract(
                    id = "xmm.surrender.scoped",
                    paramCount = 2,
                    mayFault = false,
                    allocatesNativeHeap = false,
                    desc = "Explicit XMM scoped ownership surrender.",
                ),
                loweringKind = OperationLoweringKind.DIRECT_INTRINSIC,
            )

            return StdlibOperationRegistry(STDLIB_REGISTRY_VERSION, list)
        }
    }
}
