package benchmarks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Fast sanity check that all benchmark workloads execute cleanly and produce verified results. */
class BenchmarkSmokeTest {

    @Test
    fun allBenchmarkWorkloadsSucceed() {
        val specs = BenchmarkWorkloads.specs()
        assertEquals(12, specs.size)
        assertEquals(specs.size, specs.map { it.name }.toSet().size, "benchmark names must be unique")
        specs.forEach { spec ->
            val case = spec.instantiate()
            case.prepareIteration()
            val result = case.run()
            assertTrue(result != Long.MIN_VALUE, "workload ${case.name} returned sentinel")
        }
    }
}
