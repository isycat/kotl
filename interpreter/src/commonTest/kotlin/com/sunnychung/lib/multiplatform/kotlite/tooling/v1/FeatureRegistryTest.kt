package com.sunnychung.lib.multiplatform.kotlite.tooling.v1

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FeatureRegistryTest {

    @Test
    fun core1RegistryValidatesAndHasDeterministicSortedDescriptors() {
        val registry = FeatureRegistry.CORE_1
        registry.validate()

        assertEquals(CORE_REGISTRY_ID, registry.id)
        assertEquals(71, registry.descriptors.size)
        assertNotNull(registry.descriptor("memory.reclaim"))
        assertNotNull(registry.descriptor("memory.borrow"))
        assertNotNull(registry.descriptor("memory.surrender"))

        val ids = registry.descriptors.map { it.id }
        assertEquals(ids.sorted(), ids, "descriptors must be deterministically sorted by id")
        assertEquals(ids.distinct(), ids, "descriptor ids must be unique")

        for (descriptor in registry.descriptors) {
            assertTrue(descriptor.semanticRevision >= 1)
            assertEquals(listOf("$CORE_REGISTRY_ID/${descriptor.id}"), descriptor.fixtureIds)
            assertEquals(descriptor, registry.descriptor(descriptor.id))
        }
        assertNull(registry.descriptor("unknown.feature"))

        val uintDescriptor = assertNotNull(registry.descriptor("types.uint"))
        assertFalse(uintDescriptor.baseline)
        assertEquals(listOf("core-1/types.uint"), uintDescriptor.fixtureIds)
    }

    @Test
    fun baselineOnlyFeaturesCompactToEmptySetByDefault() {
        val registry = FeatureRegistry.CORE_1
        val clampBaselineFeatures = listOf(
            "baseline.int",
            "baseline.boolean",
            "baseline.control-flow",
            "baseline.functions",
            "baseline.locals",
            "baseline.loops",
        )

        val compacted = registry.compact(clampBaselineFeatures)
        assertTrue(compacted.isEmpty())
        assertFalse(compacted.isNotEmpty())
        assertEquals(0, compacted.size)
        assertEquals(FeatureBitSet.EMPTY, compacted)
        assertEquals(emptyList(), registry.expand(compacted))
        assertEquals(emptyList(), compacted.toSortedIds(registry))

        val withBaseline = registry.compact(clampBaselineFeatures, includeBaseline = true)
        assertFalse(withBaseline.isEmpty())
        assertEquals(clampBaselineFeatures.size, withBaseline.size)
        assertEquals(clampBaselineFeatures.sorted(), registry.expand(withBaseline))

        val mixed = registry.compact(listOf("baseline.int", "types.uint", "baseline.control-flow"))
        assertEquals(listOf("types.uint"), registry.expand(mixed))
    }

    @Test
    fun compactTransitivelyClosesImplies() {
        val registry = FeatureRegistry.CORE_1

        // 2-hop closure: calls.capturing-lambda -> calls.lambda -> types.function-types
        val capturing = registry.compact(listOf("calls.capturing-lambda"))
        assertEquals(
            listOf("calls.capturing-lambda", "calls.lambda", "types.function-types"),
            capturing.toSortedIds(registry),
        )

        assertEquals(
            listOf("types.int-array", "types.primitive-array"),
            registry.compact(listOf("types.int-array")).toSortedIds(registry),
        )
        assertEquals(
            listOf("types.byte", "types.byte-array", "types.primitive-array"),
            registry.compact(listOf("types.byte-array")).toSortedIds(registry),
        )
        assertEquals(
            listOf("syntax.class", "syntax.data-class"),
            registry.compact(listOf("syntax.data-class")).toSortedIds(registry),
        )
        assertEquals(
            listOf("syntax.class", "syntax.sealed-class"),
            registry.compact(listOf("syntax.sealed-class")).toSortedIds(registry),
        )
        assertEquals(
            listOf("syntax.class", "syntax.enum-class"),
            registry.compact(listOf("syntax.enum-class")).toSortedIds(registry),
        )
        assertEquals(
            listOf("syntax.companion-object", "syntax.object"),
            registry.compact(listOf("syntax.companion-object")).toSortedIds(registry),
        )
        assertEquals(
            listOf("calls.recursion", "calls.tailrec"),
            registry.compact(listOf("calls.tailrec")).toSortedIds(registry),
        )

        // Multi-hop custom chain including a baseline leaf
        val custom = FeatureRegistry(
            id = "chain-1",
            descriptors = listOf(
                FeatureDescriptor("f.d", 1, baseline = true),
                FeatureDescriptor("f.c", 1, implies = setOf("f.d")),
                FeatureDescriptor("f.b", 1, implies = setOf("f.c")),
                FeatureDescriptor("f.a", 1, implies = setOf("f.b")),
            ),
        )
        custom.validate()
        assertEquals(listOf("f.a", "f.b", "f.c"), custom.compact(listOf("f.a")).toSortedIds(custom))
        assertEquals(
            listOf("f.a", "f.b", "f.c", "f.d"),
            custom.compact(listOf("f.a"), includeBaseline = true).toSortedIds(custom),
        )
    }

    @Test
    fun bitSetOperationsWorkAcrossWordsAndProduceDeterministicSortedIds() {
        val registry = FeatureRegistry.CORE_1
        // Pick features spanning word 0 (index < 64) and word 1 (index >= 64)
        val highIndexId = registry.descriptors.last().id
        assertTrue(registry.bitIndex(highIndexId) >= 64, "CORE_1 should span multiple Long words")

        val lowSet = registry.compact(listOf("calls.bitwise", "syntax.when"))
        val highSet = registry.compact(listOf(highIndexId, "types.uint"))

        assertTrue(lowSet.contains(registry.bitIndex("calls.bitwise")))
        assertTrue(lowSet.contains("calls.bitwise", registry))
        assertFalse(lowSet.contains(-1))
        assertFalse(lowSet.contains(10_000))
        assertFalse(lowSet.contains("types.uint", registry))

        val combined = lowSet union highSet
        val expectedCombined = listOf("calls.bitwise", "syntax.when", "types.uint", highIndexId).sorted()
        assertEquals(expectedCombined, combined.toSortedIds(registry))
        assertEquals(
            expectedCombined,
            registry.compact(listOf(highIndexId, "syntax.when", "types.uint", "calls.bitwise")).toSortedIds(registry),
        )

        assertTrue(lowSet isSubsetOf combined)
        assertTrue(highSet isSubsetOf combined)
        assertTrue(FeatureBitSet.EMPTY isSubsetOf lowSet)
        assertFalse(combined isSubsetOf lowSet)
        assertFalse(highSet isSubsetOf lowSet)

        assertEquals(lowSet, combined - highSet)
        assertEquals(highSet, combined - lowSet)
        assertEquals(FeatureBitSet.EMPTY, combined - combined)
        assertTrue((combined - combined).isEmpty())

        assertEquals(emptyList(), registry.missing(required = lowSet, supported = combined))
        assertEquals(
            listOf("types.uint", highIndexId).sorted(),
            registry.missing(required = combined, supported = lowSet),
        )
        assertEquals(
            listOf("calls.bitwise", "syntax.when"),
            registry.missing(required = combined, supported = highSet),
        )
    }

    @Test
    fun unknownFeatureIdsAreRejected() {
        val registry = FeatureRegistry.CORE_1

        assertFailsWith<IllegalArgumentException> {
            registry.bitIndex("types.nonexistent")
        }
        assertFailsWith<IllegalArgumentException> {
            registry.compact(listOf("types.uint", "types.nonexistent"))
        }
        assertFailsWith<IllegalArgumentException> {
            registry.compact(listOf("types.nonexistent"), includeBaseline = true)
        }
        assertFailsWith<IllegalArgumentException> {
            FeatureBitSet.EMPTY.contains("types.nonexistent", registry)
        }
    }

    @Test
    fun validateRejectsDuplicateIdsUnknownImpliesAndCycles() {
        val duplicateRegistry = FeatureRegistry(
            id = "dup-1",
            descriptors = listOf(
                FeatureDescriptor("a", 1),
                FeatureDescriptor("a", 1),
            ),
        )
        assertFailsWith<IllegalArgumentException> { duplicateRegistry.validate() }

        val danglingImplies = FeatureRegistry(
            id = "dangling-1",
            descriptors = listOf(
                FeatureDescriptor("a", 1, implies = setOf("missing")),
            ),
        )
        assertFailsWith<IllegalArgumentException> { danglingImplies.validate() }

        val selfCycle = FeatureRegistry(
            id = "self-cycle-1",
            descriptors = listOf(
                FeatureDescriptor("a", 1, implies = setOf("a")),
            ),
        )
        assertFailsWith<IllegalArgumentException> { selfCycle.validate() }

        val multiNodeCycle = FeatureRegistry(
            id = "cycle-1",
            descriptors = listOf(
                FeatureDescriptor("a", 1, implies = setOf("b")),
                FeatureDescriptor("b", 1, implies = setOf("c")),
                FeatureDescriptor("c", 1, implies = setOf("a")),
            ),
        )
        assertFailsWith<IllegalArgumentException> { multiNodeCycle.validate() }
    }

    @Test
    fun featureDescriptorIsDefensivelyImmutableAndUsesValueEquality() {
        val impliesInput = mutableSetOf("z", "a")
        val fixturesInput = mutableListOf("core-1/test.a", "core-1/test.b")

        val descriptor = FeatureDescriptor(
            id = "test.feature",
            semanticRevision = 2,
            implies = impliesInput,
            fixtureIds = fixturesInput,
            baseline = false,
        )

        impliesInput.add("mutated")
        fixturesInput.add("mutated")

        assertEquals(setOf("a", "z"), descriptor.implies)
        assertEquals(listOf("a", "z"), descriptor.implies.toList())
        assertEquals(listOf("core-1/test.a", "core-1/test.b"), descriptor.fixtureIds)

        val equivalent = FeatureDescriptor(
            id = "test.feature",
            semanticRevision = 2,
            implies = setOf("a", "z"),
            fixtureIds = listOf("core-1/test.a", "core-1/test.b"),
            baseline = false,
        )
        assertEquals(equivalent, descriptor)
        assertEquals(equivalent.hashCode(), descriptor.hashCode())
    }

    @Test
    fun expandRejectsBitIndicesOutOfRangeForSmallerRegistry() {
        val smallRegistry = FeatureRegistry(
            id = "small-1",
            descriptors = listOf(FeatureDescriptor("only.one", 1)),
        )
        val highBitSet = FeatureRegistry.CORE_1.compact(listOf("types.uint"))

        assertFailsWith<IllegalArgumentException> {
            smallRegistry.expand(highBitSet)
        }
    }
}
