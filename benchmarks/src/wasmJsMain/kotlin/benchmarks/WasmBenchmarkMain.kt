package benchmarks

import kotlin.time.TimeSource

/**
 * Multi-process standalone V8 (`d8`) benchmark harness. Binary size baselines for minimal and full hosts
 * are measured separately from `:benchmarks:wasm-minimal` and `:benchmarks:wasm-full` so benchmark harness
 * changes never pollute host binary size tracking.
 */
fun main() {
    val clock = TimeSource.Monotonic
    val warmup = 15
    val initWarmup = 3
    val iterations = 30

    println("WASM_META|warmup=$warmup|initWarmup=$initWarmup|iterations=$iterations|suiteChecksum=${BenchmarkWorkloads.fnv1a64Hex(BenchmarkWorkloads.canonicalSuiteText)}")

    for (spec in BenchmarkWorkloads.specs()) {
        val case = spec.instantiate()

        case.prepareIteration()
        val coldMark = clock.markNow()
        var sink = case.run()
        val coldUs = coldMark.elapsedNow().inWholeMicroseconds

        val effectiveWarmup = if (case.kind == "init") initWarmup else warmup
        repeat(effectiveWarmup) {
            case.prepareIteration()
            sink = sink xor case.run()
        }

        val timesUs = LongArray(iterations)
        for (i in 0 until iterations) {
            case.prepareIteration()
            val mark = clock.markNow()
            sink = sink xor case.run()
            timesUs[i] = mark.elapsedNow().inWholeMicroseconds
        }
        println(
            "WASM_SAMPLE|name=${case.name}|kind=${case.kind}|checksum=${case.sourceChecksum}|" +
                "warmup=$effectiveWarmup|coldUs=$coldUs|timesUs=${timesUs.joinToString(",")}|sink=$sink",
        )
    }
}
