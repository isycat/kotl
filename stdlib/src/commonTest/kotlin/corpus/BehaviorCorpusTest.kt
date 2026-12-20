package corpus

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs the reusable Phase 0 behavior corpus across every supported Kotl target (JVM, Wasm/d8, Native). */
class BehaviorCorpusTest {

    private fun runCategory(category: String) {
        val fixtures = BehaviorCorpus.all.filter { it.category == category }
        assertTrue(fixtures.isNotEmpty(), "expected fixtures in category `$category`")
        fixtures.forEach { BehaviorFixtureRunner.run(it) }
    }

    @Test
    fun corpusIdsAreUniqueAndChecksumsAreDeterministic() {
        val fixtures = BehaviorCorpus.all
        assertTrue(fixtures.size >= 20, "expected at least 20 seeded fixtures, got ${fixtures.size}")
        assertEquals(fixtures.size, fixtures.map { it.id }.toSet().size, "fixture IDs must be unique")
        fixtures.forEach { fixture ->
            assertEquals(16, fixture.sourceChecksum.length, "checksum for ${fixture.id} must be 16 hex chars")
            assertEquals(fixture.sourceChecksum, fnv1a64Hex(fixture.source))
        }
    }

    @Test fun readmeFixtures() = runCategory("readme")
    @Test fun embeddingFixtures() = runCategory("embedding")
    @Test fun dataObjectSealedFixtures() = runCategory("data-object-sealed")
    @Test fun smartCastFixtures() = runCategory("smart-cast")
    @Test fun sequenceFixtures() = runCategory("sequence")
    @Test fun operatorFixtures() = runCategory("operators")
    @Test fun delegationFixtures() = runCategory("delegation")
    @Test fun cadWorkloadFixtures() = runCategory("cad-workload")
    @Test fun storageBaselineFixtures() = runCategory("storage-baseline")
}
