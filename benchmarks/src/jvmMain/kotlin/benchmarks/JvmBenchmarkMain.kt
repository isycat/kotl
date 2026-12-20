package benchmarks

import com.sun.management.ThreadMXBean
import java.io.File
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ceil

/**
 * Reproducible JVM benchmark runner following Design Section 10:
 * - `--mode=driver`: spawns N fresh JVM worker processes (default 5), aggregates p50, p95, min, max, IQR,
 *   per-process medians, and thread allocated bytes.
 * - `--mode=worker`: lazily instantiates each case right before measuring so earlier benchmarks do not
 *   pre-warm later cold measurements.
 */
object JvmBenchmarkRunner {

    data class ProcessSample(
        val processIndex: Int,
        val name: String,
        val kind: String,
        val checksum: String,
        val warmupUsed: Int,
        val coldFirstNs: Long,
        val timesNs: List<Long>,
        val allocBytes: List<Long>,
    )

    private val threadMxBean: ThreadMXBean? =
        (ManagementFactory.getThreadMXBean() as? ThreadMXBean)?.takeIf { it.isThreadAllocatedMemorySupported }

    private fun currentThreadAllocatedBytes(): Long {
        val bean = threadMxBean ?: return -1L
        if (!bean.isThreadAllocatedMemoryEnabled) {
            bean.isThreadAllocatedMemoryEnabled = true
        }
        return bean.getCurrentThreadAllocatedBytes()
    }

    fun runWorker(processIndex: Int, warmup: Int, initWarmup: Int, iterations: Int) {
        for (spec in BenchmarkWorkloads.specs()) {
            val case = spec.instantiate()

            // Cold first execution of this case in this process
            case.prepareIteration()
            val coldStart = System.nanoTime()
            var sink = case.run()
            val coldNs = System.nanoTime() - coldStart

            val effectiveWarmup = if (case.kind == "init") initWarmup else warmup
            repeat(effectiveWarmup) {
                case.prepareIteration()
                sink = sink xor case.run()
            }

            val times = LongArray(iterations)
            val allocs = LongArray(iterations)
            for (i in 0 until iterations) {
                case.prepareIteration()
                val allocBefore = currentThreadAllocatedBytes()
                val t0 = System.nanoTime()
                sink = sink xor case.run()
                val t1 = System.nanoTime()
                val allocAfter = currentThreadAllocatedBytes()
                times[i] = t1 - t0
                allocs[i] = if (allocBefore >= 0L && allocAfter >= allocBefore) allocAfter - allocBefore else -1L
            }
            println(
                "SAMPLE|p=$processIndex|name=${case.name}|kind=${case.kind}|checksum=${case.sourceChecksum}|" +
                    "warmup=$effectiveWarmup|coldNs=$coldNs|times=${times.joinToString(",")}|" +
                    "allocs=${allocs.joinToString(",")}|sink=$sink",
            )
        }
    }

    fun runDriver(processes: Int, warmup: Int, initWarmup: Int, iterations: Int, classpath: String, outFile: File) {
        val isWin = System.getProperty("os.name").lowercase(Locale.ROOT).contains("win")
        val javaBin = File(System.getProperty("java.home"), "bin/java" + if (isWin) ".exe" else "").absolutePath
        val allSamples = mutableListOf<ProcessSample>()

        for (p in 0 until processes) {
            val cmd = listOf(
                javaBin,
                "-Xmx1g",
                "-cp",
                classpath,
                "benchmarks.JvmBenchmarkMainKt",
                "--mode=worker",
                "--process=$p",
                "--warmup=$warmup",
                "--init-warmup=$initWarmup",
                "--iterations=$iterations",
            )
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readLines()
            val exitCode = proc.waitFor()
            check(exitCode == 0) {
                "Worker process $p failed with exit $exitCode:\n${output.joinToString("\n")}"
            }
            output.filter { it.startsWith("SAMPLE|") }.forEach { line ->
                val fields = line.removePrefix("SAMPLE|").split("|").associate {
                    val idx = it.indexOf('=')
                    it.substring(0, idx) to it.substring(idx + 1)
                }
                allSamples += ProcessSample(
                    processIndex = fields["p"]!!.toInt(),
                    name = fields["name"]!!,
                    kind = fields["kind"]!!,
                    checksum = fields["checksum"]!!,
                    warmupUsed = fields["warmup"]!!.toInt(),
                    coldFirstNs = fields["coldNs"]!!.toLong(),
                    timesNs = fields["times"]!!.split(",").map { it.toLong() },
                    allocBytes = fields["allocs"]!!.split(",").map { it.toLong() },
                )
            }
        }

        val yaml = renderReportYaml(processes, warmup, initWarmup, iterations, allSamples)
        outFile.parentFile?.mkdirs()
        outFile.writeBytes(yaml.toByteArray(Charsets.UTF_8))
        println(yaml)
    }

    private fun percentile(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val idx = (ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    private fun fmt2(v: Double): String = String.format(Locale.ROOT, "%.2f", v)

    private fun renderReportYaml(
        processes: Int,
        warmup: Int,
        initWarmup: Int,
        iterations: Int,
        samples: List<ProcessSample>,
    ): String = buildString {
        append("---\n")
        append("format: 1\n")
        append("runtime: \"jvm\"\n")
        append("environment:\n")
        append("  os: \"${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}\"\n")
        append("  javaVersion: \"${System.getProperty("java.version")}\"\n")
        append("  javaVendor: \"${System.getProperty("java.vendor")}\"\n")
        append("  processes: $processes\n")
        append("  warmupIterations: $warmup\n")
        append("  initWarmupIterations: $initWarmup\n")
        append("  measuredIterationsPerProcess: $iterations\n")
        append("  totalMeasuredSamplesPerWorkload: ${processes * iterations}\n")
        append("  workloadSuiteSha256: \"${sha256(BenchmarkWorkloads.canonicalSuiteText)}\"\n")
        append("workloads:\n")
        val grouped = samples.groupBy { it.name }
        grouped.forEach { (name, procSamples) ->
            val first = procSamples.first()
            val allTimes = procSamples.flatMap { it.timesNs }.sorted()
            val allAllocs = procSamples.flatMap { it.allocBytes }.filter { it >= 0L }.sorted()
            val coldTimes = procSamples.map { it.coldFirstNs }.sorted()
            val procMedians = procSamples.map { percentile(it.timesNs.sorted(), 0.50) }.sorted()
            val p25 = percentile(allTimes, 0.25)
            val p50 = percentile(allTimes, 0.50)
            val p75 = percentile(allTimes, 0.75)
            val p95 = percentile(allTimes, 0.95)
            val iqr = p75 - p25
            val procSpreadPct = if (p50 > 0L) ((procMedians.last() - procMedians.first()).toDouble() * 100.0 / p50.toDouble()) else 0.0
            append("  - name: \"$name\"\n")
            append("    kind: \"${first.kind}\"\n")
            append("    fixtureChecksum: \"${first.checksum}\"\n")
            append("    warmupUsed: ${first.warmupUsed}\n")
            append("    coldFirstNs:\n")
            append("      p50: ${percentile(coldTimes, 0.50)}\n")
            append("      min: ${coldTimes.first()}\n")
            append("      max: ${coldTimes.last()}\n")
            append("    warmNs:\n")
            append("      p50: $p50\n")
            append("      p95: $p95\n")
            append("      min: ${allTimes.first()}\n")
            append("      max: ${allTimes.last()}\n")
            append("      iqr: $iqr\n")
            append("      perProcessP50: [${procMedians.joinToString(", ")}]\n")
            append("      processMedianSpreadPct: ${fmt2(procSpreadPct)}\n")
            if (allAllocs.isNotEmpty()) {
                val allocP50 = percentile(allAllocs, 0.50)
                val allocProcMedians = procSamples.map { ps ->
                    percentile(ps.allocBytes.filter { it >= 0L }.sorted(), 0.50)
                }.sorted()
                val allocSpreadPct = if (allocP50 > 0L) ((allocProcMedians.last() - allocProcMedians.first()).toDouble() * 100.0 / allocP50.toDouble()) else 0.0
                append("    allocBytes:\n")
                append("      p50: $allocP50\n")
                append("      p95: ${percentile(allAllocs, 0.95)}\n")
                append("      min: ${allAllocs.first()}\n")
                append("      max: ${allAllocs.last()}\n")
                append("      perProcessP50: [${allocProcMedians.joinToString(", ")}]\n")
                append("      processMedianSpreadPct: ${fmt2(allocSpreadPct)}\n")
            }
        }
        append("...\n")
    }
}

fun main(args: Array<String>) {
    val opts = args.mapNotNull { arg ->
        if (!arg.startsWith("--")) return@mapNotNull null
        val idx = arg.indexOf('=')
        if (idx < 0) arg.removePrefix("--") to "true"
        else arg.substring(2, idx) to arg.substring(idx + 1)
    }.toMap()

    val mode = opts["mode"] ?: "worker"
    val warmup = opts["warmup"]?.toInt() ?: 50
    val initWarmup = opts["init-warmup"]?.toInt() ?: 5
    val iterations = opts["iterations"]?.toInt() ?: 35
    when (mode) {
        "worker" -> JvmBenchmarkRunner.runWorker(
            processIndex = opts["process"]?.toInt() ?: 0,
            warmup = warmup,
            initWarmup = initWarmup,
            iterations = iterations,
        )
        "driver" -> JvmBenchmarkRunner.runDriver(
            processes = opts["processes"]?.toInt() ?: 5,
            warmup = warmup,
            initWarmup = initWarmup,
            iterations = iterations,
            classpath = opts["classpath"] ?: System.getProperty("java.class.path"),
            outFile = File(opts["out"] ?: "build/reports/benchmarks/jvm-baseline.yaml"),
        )
        else -> error("Unknown mode: $mode")
    }
}
