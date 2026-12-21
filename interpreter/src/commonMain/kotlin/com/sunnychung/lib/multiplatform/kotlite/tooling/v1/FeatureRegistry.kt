package com.sunnychung.lib.multiplatform.kotlite.tooling.v1

/**
 * Identifier of the versioned baseline `core-1` language feature registry.
 * Wire feature IDs are stable strings; numeric bit indices are strictly process-local.
 */
const val CORE_REGISTRY_ID: String = "core-1"

private class ReadOnlyIterator<E>(private val delegate: Iterator<E>) : Iterator<E> {
    override fun hasNext(): Boolean = delegate.hasNext()
    override fun next(): E = delegate.next()
}

private class ImmutableSet<E>(private val backing: Set<E>) : AbstractSet<E>() {
    override val size: Int get() = backing.size
    override fun contains(element: E): Boolean = backing.contains(element)
    override fun iterator(): Iterator<E> = ReadOnlyIterator(backing.iterator())
}

private class ImmutableList<E>(private val backing: List<E>) : AbstractList<E>() {
    override val size: Int get() = backing.size
    override fun get(index: Int): E = backing[index]
}

/**
 * Immutable description of a versioned language feature in a [FeatureRegistry].
 *
 * @property id Stable wire identifier (e.g. `"types.uint"`, `"calls.operator-invoke"`).
 * @property semanticRevision Monotonic revision of the feature's semantics within its registry.
 * @property implies Direct prerequisite feature IDs implied whenever this feature is required.
 * @property fixtureIds Stable conformance fixture identifiers covering this feature.
 * @property baseline When `true`, this feature belongs to the always-available language baseline
 *   and is omitted from emitted requirement sets by default.
 */
class FeatureDescriptor(
    val id: String,
    val semanticRevision: Int,
    implies: Set<String> = emptySet(),
    fixtureIds: List<String> = emptyList(),
    val baseline: Boolean = false,
) {
    val implies: Set<String> = if (implies.isEmpty()) {
        emptySet()
    } else {
        ImmutableSet(implies.sorted().toSet())
    }

    val fixtureIds: List<String> = if (fixtureIds.isEmpty()) {
        emptyList()
    } else {
        ImmutableList(fixtureIds.toList())
    }

    init {
        require(id.isNotBlank()) { "Feature id must not be blank" }
        require(semanticRevision >= 1) {
            "Feature '$id' semanticRevision must be >= 1, got $semanticRevision"
        }
        for (impliedId in this.implies) {
            require(impliedId.isNotBlank()) { "Implied feature id must not be blank in '$id'" }
        }
        for (fixtureId in this.fixtureIds) {
            require(fixtureId.isNotBlank()) { "Fixture id must not be blank in '$id'" }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FeatureDescriptor) return false
        return id == other.id &&
            semanticRevision == other.semanticRevision &&
            implies == other.implies &&
            fixtureIds == other.fixtureIds &&
            baseline == other.baseline
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + semanticRevision
        result = 31 * result + implies.hashCode()
        result = 31 * result + fixtureIds.hashCode()
        result = 31 * result + baseline.hashCode()
        return result
    }

    override fun toString(): String =
        "FeatureDescriptor(id=$id, semanticRevision=$semanticRevision, implies=$implies, " +
            "fixtureIds=$fixtureIds, baseline=$baseline)"
}

/**
 * Immutable, process-local bitset of features compacted against a [FeatureRegistry].
 *
 * Numeric bit positions are strictly local to the in-process [FeatureRegistry] instance and
 * must never be serialized or treated as wire identifiers; use [toSortedIds] or
 * [FeatureRegistry.expand] for wire output.
 */
class FeatureBitSet private constructor(
    private val words: LongArray,
) {
    /** Number of feature bits currently set. */
    val size: Int
        get() {
            var count = 0
            for (word in words) {
                count += word.countOneBits()
            }
            return count
        }

    fun isEmpty(): Boolean = words.isEmpty()

    fun isNotEmpty(): Boolean = words.isNotEmpty()

    /** Returns `true` if the process-local [bitIndex] is set in this bitset. */
    operator fun contains(bitIndex: Int): Boolean {
        if (bitIndex < 0) return false
        val wordIndex = bitIndex ushr 6
        if (wordIndex >= words.size) return false
        return ((words[wordIndex] ushr (bitIndex and 63)) and 1L) != 0L
    }

    /** Returns `true` if [featureId] (resolved in [registry]) is set in this bitset. */
    fun contains(featureId: String, registry: FeatureRegistry): Boolean =
        contains(registry.bitIndex(featureId))

    /** Returns a new bitset containing all features present in either `this` or [other]. */
    infix fun union(other: FeatureBitSet): FeatureBitSet {
        if (isEmpty()) return other
        if (other.isEmpty()) return this
        val maxLen = maxOf(words.size, other.words.size)
        val out = LongArray(maxLen)
        for (i in 0 until maxLen) {
            val a = if (i < words.size) words[i] else 0L
            val b = if (i < other.words.size) other.words[i] else 0L
            out[i] = a or b
        }
        return fromTrimmedOrCopy(out)
    }

    /** Returns a new bitset containing all features present in both `this` and [other]. */
    infix fun intersect(other: FeatureBitSet): FeatureBitSet {
        if (isEmpty() || other.isEmpty()) return EMPTY
        val minLen = minOf(words.size, other.words.size)
        val out = LongArray(minLen)
        for (i in 0 until minLen) {
            out[i] = words[i] and other.words[i]
        }
        return fromTrimmedOrCopy(out)
    }

    /** Returns a new bitset containing features present in `this` that are not in [other]. */
    operator fun minus(other: FeatureBitSet): FeatureBitSet {
        if (isEmpty() || other.isEmpty()) return this
        val out = LongArray(words.size)
        for (i in words.indices) {
            val b = if (i < other.words.size) other.words[i] else 0L
            out[i] = words[i] and b.inv()
        }
        return fromTrimmedOrCopy(out)
    }

    /** Returns `true` if every feature in `this` is also present in [other]. */
    infix fun isSubsetOf(other: FeatureBitSet): Boolean {
        if (words.size > other.words.size) return false
        for (i in words.indices) {
            if ((words[i] and other.words[i].inv()) != 0L) return false
        }
        return true
    }

    /** Expands this bitset into lexicographically sorted wire feature IDs using [registry]. */
    fun toSortedIds(registry: FeatureRegistry): List<String> = registry.expand(this)

    internal fun expandInto(registryId: String, descriptors: List<FeatureDescriptor>): List<String> {
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<String>(size)
        for (wordIndex in words.indices) {
            var word = words[wordIndex]
            val base = wordIndex shl 6
            while (word != 0L) {
                val bitIndex = base + word.countTrailingZeroBits()
                if (bitIndex !in descriptors.indices) {
                    throw IllegalArgumentException(
                        "Feature bit index $bitIndex is out of bounds for registry '$registryId' " +
                            "(size ${descriptors.size})"
                    )
                }
                out.add(descriptors[bitIndex].id)
                word = word and (word - 1L)
            }
        }
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FeatureBitSet) return false
        return words.contentEquals(other.words)
    }

    override fun hashCode(): Int = words.contentHashCode()

    override fun toString(): String = "FeatureBitSet(count=$size)"

    companion object {
        val EMPTY: FeatureBitSet = FeatureBitSet(LongArray(0))

        internal fun fromWords(words: LongArray): FeatureBitSet = fromTrimmedOrCopy(words)

        private fun fromTrimmedOrCopy(words: LongArray): FeatureBitSet {
            var lastNonZero = words.lastIndex
            while (lastNonZero >= 0 && words[lastNonZero] == 0L) {
                lastNonZero--
            }
            if (lastNonZero < 0) return EMPTY
            val trimmed = if (lastNonZero == words.lastIndex) words else words.copyOf(lastNonZero + 1)
            return FeatureBitSet(trimmed)
        }
    }
}

/**
 * Versioned registry mapping stable wire feature identifiers to [FeatureDescriptor] metadata
 * and process-local [FeatureBitSet] indices.
 */
class FeatureRegistry(
    val id: String,
    descriptors: List<FeatureDescriptor>,
) {
    /** All registered feature descriptors in deterministic lexicographical order by [FeatureDescriptor.id]. */
    val descriptors: List<FeatureDescriptor> = if (descriptors.isEmpty()) {
        emptyList()
    } else {
        ImmutableList(descriptors.sortedBy { it.id })
    }

    private val descriptorById: Map<String, FeatureDescriptor>
    private val bitIndexById: Map<String, Int>

    init {
        val byId = HashMap<String, FeatureDescriptor>(this.descriptors.size)
        val idxById = HashMap<String, Int>(this.descriptors.size)
        for (i in this.descriptors.indices) {
            val descriptor = this.descriptors[i]
            if (descriptor.id !in byId) {
                byId[descriptor.id] = descriptor
                idxById[descriptor.id] = i
            }
        }
        descriptorById = byId
        bitIndexById = idxById
    }

    /** Returns the descriptor for [featureId], or `null` if unknown. */
    fun descriptor(featureId: String): FeatureDescriptor? = descriptorById[featureId]

    /**
     * Returns the process-local bit index for [featureId].
     *
     * @throws IllegalArgumentException if [featureId] is not registered in this registry.
     */
    fun bitIndex(featureId: String): Int =
        bitIndexById[featureId]
            ?: throw IllegalArgumentException("Unknown feature id '$featureId' in registry '$id'")

    /**
     * Compacts [featureIds] into a process-local [FeatureBitSet], transitively closing all
     * [FeatureDescriptor.implies] edges.
     *
     * Baseline features are omitted unless [includeBaseline] is `true`, so a function using only
     * baseline constructs yields [FeatureBitSet.EMPTY].
     *
     * @throws IllegalArgumentException if any direct or implied feature ID is unknown.
     */
    fun compact(
        featureIds: Iterable<String>,
        includeBaseline: Boolean = false,
    ): FeatureBitSet {
        val wordCount = (descriptors.size + 63) ushr 6
        if (wordCount == 0) {
            for (featureId in featureIds) {
                bitIndex(featureId)
            }
            return FeatureBitSet.EMPTY
        }

        val visited = LongArray(wordCount)
        val result = LongArray(wordCount)
        val queue = ArrayDeque<Int>()

        for (featureId in featureIds) {
            val index = bitIndex(featureId)
            if (setBitIfAbsent(visited, index)) {
                queue.addLast(index)
            }
        }

        while (queue.isNotEmpty()) {
            val index = queue.removeFirst()
            val descriptor = descriptors[index]
            if (includeBaseline || !descriptor.baseline) {
                setBit(result, index)
            }
            for (impliedId in descriptor.implies) {
                val impliedIndex = bitIndex(impliedId)
                if (setBitIfAbsent(visited, impliedIndex)) {
                    queue.addLast(impliedIndex)
                }
            }
        }

        return FeatureBitSet.fromWords(result)
    }

    /** Expands [bitSet] into lexicographically sorted stable wire feature IDs. */
    fun expand(bitSet: FeatureBitSet): List<String> = bitSet.expandInto(id, descriptors)

    /**
     * Returns the lexicographically sorted wire feature IDs required by [required] that are
     * absent from [supported].
     */
    fun missing(required: FeatureBitSet, supported: FeatureBitSet): List<String> =
        expand(required - supported)

    /**
     * Verifies registry invariants: non-blank registry ID, unique descriptor IDs, all `implies`
     * targets exist in the registry, and no implication cycles exist.
     *
     * @throws IllegalArgumentException if any invariant is violated.
     */
    fun validate() {
        require(id.isNotBlank()) { "Feature registry id must not be blank" }

        val seen = HashSet<String>(descriptors.size)
        for (descriptor in descriptors) {
            require(seen.add(descriptor.id)) {
                "Duplicate feature id '${descriptor.id}' in registry '$id'"
            }
        }

        for (descriptor in descriptors) {
            for (impliedId in descriptor.implies) {
                require(impliedId in bitIndexById) {
                    "Feature '${descriptor.id}' in registry '$id' implies unknown feature '$impliedId'"
                }
            }
        }

        // 0 = unvisited, 1 = visiting (on active stack), 2 = visited (verified acyclic)
        val state = ByteArray(descriptors.size)
        val path = ArrayList<String>()

        fun dfs(index: Int) {
            when (state[index].toInt()) {
                2 -> return
                1 -> {
                    val currentId = descriptors[index].id
                    val cycleStart = path.indexOf(currentId)
                    val cycle = (path.subList(cycleStart, path.size) + currentId).joinToString(" -> ")
                    throw IllegalArgumentException(
                        "Implication cycle detected in registry '$id': $cycle"
                    )
                }
            }
            state[index] = 1
            val descriptor = descriptors[index]
            path.add(descriptor.id)
            for (impliedId in descriptor.implies) {
                dfs(bitIndexById.getValue(impliedId))
            }
            path.removeAt(path.lastIndex)
            state[index] = 2
        }

        for (i in descriptors.indices) {
            if (state[i].toInt() == 0) {
                dfs(i)
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FeatureRegistry) return false
        return id == other.id && descriptors == other.descriptors
    }

    override fun hashCode(): Int = 31 * id.hashCode() + descriptors.hashCode()

    override fun toString(): String = "FeatureRegistry(id=$id, size=${descriptors.size})"

    companion object {
        private fun coreFeature(
            id: String,
            implies: Set<String> = emptySet(),
            baseline: Boolean = false,
        ): FeatureDescriptor = FeatureDescriptor(
            id = id,
            semanticRevision = 1,
            implies = implies,
            fixtureIds = listOf("$CORE_REGISTRY_ID/$id"),
            baseline = baseline,
        )

        private fun setBit(words: LongArray, bitIndex: Int) {
            words[bitIndex ushr 6] = words[bitIndex ushr 6] or (1L shl (bitIndex and 63))
        }

        private fun setBitIfAbsent(words: LongArray, bitIndex: Int): Boolean {
            val wordIndex = bitIndex ushr 6
            val mask = 1L shl (bitIndex and 63)
            val prev = words[wordIndex]
            if ((prev and mask) != 0L) return false
            words[wordIndex] = prev or mask
            return true
        }

        /** The stable `core-1` language feature registry. */
        val CORE_1: FeatureRegistry = FeatureRegistry(
            id = CORE_REGISTRY_ID,
            descriptors = listOf(
                // Baseline markers (always available; omitted from emitted requirement sets by default)
                coreFeature("baseline.int", baseline = true),
                coreFeature("baseline.boolean", baseline = true),
                coreFeature("baseline.control-flow", baseline = true),
                coreFeature("baseline.functions", baseline = true),
                coreFeature("baseline.locals", baseline = true),
                coreFeature("baseline.loops", baseline = true),

                // Non-baseline types.*
                coreFeature("types.byte"),
                coreFeature("types.short"),
                coreFeature("types.long"),
                coreFeature("types.float"),
                coreFeature("types.double"),
                coreFeature("types.char"),
                coreFeature("types.string"),
                coreFeature("types.ubyte"),
                coreFeature("types.ushort"),
                coreFeature("types.uint"),
                coreFeature("types.ulong"),
                coreFeature("types.nullable"),
                coreFeature("types.generics"),
                coreFeature("types.function-types"),
                coreFeature("types.array"),
                coreFeature("types.primitive-array"),
                coreFeature("types.int-array", implies = setOf("types.primitive-array")),
                coreFeature("types.byte-array", implies = setOf("types.primitive-array", "types.byte")),
                coreFeature("types.unsigned-array", implies = setOf("types.primitive-array")),

                // Non-baseline syntax.*
                coreFeature("syntax.hex-literal"),
                coreFeature("syntax.binary-literal"),
                coreFeature("syntax.destructuring"),
                coreFeature("syntax.when"),
                coreFeature("syntax.try-catch"),
                coreFeature("syntax.string-template", implies = setOf("types.string")),
                coreFeature("syntax.labels"),
                coreFeature("syntax.const-val"),
                coreFeature("syntax.typealias"),
                coreFeature("syntax.delegation"),
                coreFeature("syntax.class"),
                coreFeature("syntax.data-class", implies = setOf("syntax.class")),
                coreFeature("syntax.sealed-class", implies = setOf("syntax.class")),
                coreFeature("syntax.enum-class", implies = setOf("syntax.class")),
                coreFeature("syntax.value-class", implies = setOf("syntax.class")),
                coreFeature("syntax.secondary-constructor", implies = setOf("syntax.class")),
                coreFeature("syntax.object"),
                coreFeature("syntax.companion-object", implies = setOf("syntax.object")),
                coreFeature("syntax.interface"),
                coreFeature("syntax.fun-interface", implies = setOf("syntax.interface")),
                coreFeature("syntax.extension-function"),
                coreFeature("syntax.extension-property"),
                coreFeature("syntax.default-arguments"),
                coreFeature("syntax.named-arguments"),
                coreFeature("syntax.vararg"),
                coreFeature("syntax.spread", implies = setOf("syntax.vararg")),
                coreFeature("syntax.packages-imports"),
                coreFeature("syntax.visibility"),

                // Non-baseline calls.*
                coreFeature("calls.lambda", implies = setOf("types.function-types")),
                coreFeature("calls.capturing-lambda", implies = setOf("calls.lambda")),
                coreFeature("calls.callable-reference", implies = setOf("types.function-types")),
                coreFeature("calls.operator-overloading"),
                coreFeature("calls.operator-invoke", implies = setOf("calls.operator-overloading")),
                coreFeature("calls.infix"),
                coreFeature("calls.bitwise"),
                coreFeature("calls.shifts"),
                coreFeature("calls.recursion"),
                coreFeature("calls.tailrec", implies = setOf("calls.recursion")),
                coreFeature("calls.inline"),

                // Non-baseline checks.*
                coreFeature("checks.smart-cast"),
                coreFeature("checks.type-cast"),
                coreFeature("checks.null-assertion", implies = setOf("types.nullable")),
                coreFeature("checks.identity-equality"),

                // Non-baseline memory.* (XMM Addendum — optional explicit lifetime & ownership intrinsics)
                coreFeature("memory.reclaim", implies = setOf("calls.lambda")),
                coreFeature("memory.borrow", implies = setOf("calls.lambda")),
                coreFeature("memory.surrender"),
            ),
        ).apply { validate() }
    }
}
