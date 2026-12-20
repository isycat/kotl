package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.IrLoweringException
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardEvent
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.BoardInputScript
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ExecutionOutcome
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageDiagnosticCodes
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StoragePlanValidator
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ApprovedModuleBundle
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.BoundedZipReader
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.CompatibilityProfiles
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.IndexedModuleInput
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ManifestHashes
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.ReachabilityVerifier
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.SourceFileEntry
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.TolerantKotlinScanner
import com.sunnychung.lib.multiplatform.kotlite.sourceindex.VerificationMode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Phase7SensorAppEndToEndTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private fun writeSourcesJar(target: File, entries: Map<String, String>) {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries.entries.sortedBy { it.key }) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        target.writeBytes(baos.toByteArray())
    }

    private fun indexFromSourcesJar(
        moduleId: String,
        jarFile: File,
        dependencies: List<String> = emptyList(),
    ): IndexedModuleInput {
        val archive = BoundedZipReader.readZipFile(jarFile)
        val scanned = archive.kotlinFiles.map { entry ->
            TolerantKotlinScanner.scan(moduleId, entry.path, entry.text, entry.sha256)
        }
        return IndexedModuleInput(
            moduleId = moduleId,
            variant = "jvm-sources",
            archiveSha256 = archive.archiveSha256,
            sourceSets = archive.sourceSets,
            selectionReason = archive.selectionReason,
            dependencies = dependencies,
            files = archive.kotlinFiles,
            scannedFiles = scanned,
        )
    }

    private fun indexFromInlineSources(
        moduleId: String,
        files: Map<String, String>,
        dependencies: List<String> = emptyList(),
    ): IndexedModuleInput {
        val entries = files.entries.sortedBy { it.key }.map { (path, code) ->
            val bytes = code.toByteArray(StandardCharsets.UTF_8)
            SourceFileEntry(path, "main", bytes, code, ManifestHashes.sha256Hex(bytes))
        }
        val scanned = entries.map { e ->
            TolerantKotlinScanner.scan(moduleId, e.path, e.text, e.sha256)
        }
        val sha = ManifestHashes.sha256Hex(entries.joinToString("|") { "${it.path}:${it.sha256}" })
        return IndexedModuleInput(
            moduleId = moduleId,
            variant = "project-sources",
            archiveSha256 = sha,
            sourceSets = listOf("main"),
            selectionReason = "app-source",
            dependencies = dependencies,
            files = entries,
            scannedFiles = scanned,
        )
    }

    private fun consumeMavenSensorJar(
        jarFile: File,
        sensorModuleId: String,
        appMainSource: String,
    ): Pair<List<ModuleUnit>, Set<String>> {
        // Pure board contract stubs for :source-index reachability verification only; stripped before board compilation!
        val boardStubId = ":rp2040-board-stubs"
        val boardStubs = indexFromInlineSources(
            moduleId = boardStubId,
            files = mapOf(
                "app/BoardStubs.kt" to """
                    package app
                    fun readAdc(): Int = 0
                    fun writeLed(on: Boolean) {}
                    fun traceEvent(tag: Int, value: Int) {}
                """.trimIndent() + "\n"
            ),
        )
        val sensorLib = indexFromSourcesJar(sensorModuleId, jarFile)
        val appMod = indexFromInlineSources(
            moduleId = ":app",
            files = mapOf("app/Main.kt" to appMainSource),
            dependencies = listOf(sensorModuleId, boardStubId),
        )

        val verification = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(sensorLib, boardStubs, appMod),
            profile = CompatibilityProfiles.SANDBOX_V1,
            mode = VerificationMode.SELECTIVE,
        )
        assertTrue(
            verification.success,
            "Phase 4 ReachabilityVerifier failed:\n${verification.diagnostics.joinToString("\n") { it.format() }}"
        )
        val bundle = assertNotNull(verification.approvedBundle)
        // Prove offline ApprovedModuleBundle serialization + parse round-trip
        val reloaded = ApprovedModuleBundle.parse(bundle.serializeBytes())
        val units = reloaded.toModuleUnits().filter { it.moduleId != boardStubId }.map { u ->
            u.copy(dependencies = u.dependencies.filter { it != boardStubId })
        }
        return units to verification.excludedDeclarationIds
    }

    @Test
    fun canonicalSensorAppFromMavenSourcesJarMatchesAcrossSimulatorGccUbsanAndLinksCleanRp2040Elf() {
        val tempDir = Files.createTempDirectory("kotl-p7-sensor-app-")
        try {
            // Ordinary Maven -sources.jar (NO Kotl annotations or custom APIs!) + unused JVM-only function
            val jarFile = tempDir.resolve("sensor-1.0.0-sources.jar").toFile()
            writeSourcesJar(
                jarFile,
                mapOf(
                    "sensor/SensorStats.kt" to """
                        package sensor

                        fun countAbove(samples: IntArray, threshold: Int): Int =
                            samples.asSequence().filter { it > threshold }.take(8).count()

                        fun dumpToDisk(file: java.io.File) {
                            file.writeText("x")
                        }
                    """.trimIndent() + "\n"
                ),
            )

            // Exact canonical spec app/Main.kt
            val appMainSource = """
                package app
                import sensor.countAbove

                fun main() {
                    val samples = IntArray(64)
                    while (true) {
                        for (i in 0 until samples.size) samples[i] = readAdc()
                        writeLed(countAbove(samples, 2048) >= 4)
                    }
                }
            """.trimIndent() + "\n"

            val (approvedModules, excludedIds) = consumeMavenSensorJar(
                jarFile = jarFile,
                sensorModuleId = "com.example:sensor:1.0.0",
                appMainSource = appMainSource,
            )
            assertTrue(
                excludedIds.any { "dumpToDisk" in it },
                "Unused JVM-only dumpToDisk must be selectively excluded by :source-index; excluded=$excludedIds"
            )

            // Build 5 batches of 64 ADC samples covering: 0, 3, 4, 8, and 64 qualifying samples,
            // including boundary equality `2048` (which MUST NOT qualify for `it > 2048`!).
            fun makeBatch(qualifyingCount: Int): List<Int> = List(64) { idx ->
                when {
                    idx < qualifyingCount -> 2049 + idx
                    idx == qualifyingCount -> 2048 // exact threshold boundary -> MUST NOT exceed 2048!
                    else -> 1024
                }
            }
            val batchQualifyingCounts = listOf(0, 3, 4, 8, 64)
            val expectedLeds = listOf(false, false, true, true, true)
            val allAdcSamples = batchQualifyingCounts.flatMap(::makeBatch)
            val script = BoardInputScript(
                adcSamplesByChannel = mapOf(0 to allAdcSamples),
                maxLedWrites = batchQualifyingCounts.size,
            )

            // 1. RP2040 Simulator (:interpreter)
            val sim = PicoSimulator.simulate(
                modules = approvedModules,
                inputs = script,
                verifyCompilerSlice = true,
            )
            val simStop = sim.outcome as ExecutionOutcome.StoppedByLimit
            val expectedEvents = buildList {
                for (b in batchQualifyingCounts.indices) {
                    val base = b * 64
                    for (i in 0 until 64) {
                        add(BoardEvent.AdcRead(0, allAdcSamples[base + i]))
                    }
                    add(BoardEvent.GpioWrite(25, expectedLeds[b]))
                }
            }
            assertEquals(expectedEvents, simStop.events, "Each batch must perform 64 readAdc() calls followed by 1 writeLed()")
            assertEquals(320, simStop.events.count { it is BoardEvent.AdcRead })
            assertEquals(5, simStop.events.count { it is BoardEvent.GpioWrite })

            // 2. Desktop C (GCC 9.2.0 + Clang 21.1.6 UBSan) differential equivalence
            val diff = DifferentialTester.runAndVerify(
                modules = approvedModules,
                inputs = script,
                intrinsics = Rp2040BoardProfile.allowedIntrinsics,
                toolchains = toolchains,
                unitName = "kotl_sensor_app",
            )
            assertNotNull(diff.gccRun)
            assertNotNull(diff.ubsanRun)
            assertEquals(simStop, diff.gccRun!!.outcome)
            assertEquals(simStop, diff.ubsanRun!!.outcome)

            // 3. Build real RP2040 Cortex-M0+ Thumb-1 ELF + full Phase 6 post-link verification!
            val fwDir = tempDir.resolve("rp2040-fw")
            val fw = PicoFirmwareBuilder.build(
                modules = approvedModules,
                outputDir = fwDir,
                toolchains = toolchains,
            )
            val cSrc = fw.emittedUnit.cSource
            assertFalse("malloc" in cSrc, "Sensor C source must not reference malloc")
            assertFalse("free(" in cSrc, "Sensor C source must not reference free")
            assertFalse("calloc" in cSrc, "Sensor C source must not reference calloc")
            assertFalse("realloc" in cSrc, "Sensor C source must not reference realloc")
            assertFalse("kotl_struct_" in cSrc, "Fused sensor pipeline must allocate ZERO closure/iterator structs!")

            val compiledIr = assertNotNull(fw.compiledIr)
            val countAboveIr = assertNotNull(compiledIr.module.functions.firstOrNull { it.kotlinName == "countAbove" })
            assertTrue(countAboveIr.arraySlots.isEmpty(), "Fused countAbove must allocate 0 intermediate array buffers")
            assertTrue(countAboveIr.structSlots.isEmpty(), "Fused countAbove must allocate 0 closure/iterator structs")

            val budgets = StorageBudgetConfig(compilerFlags = fw.actualClangFlags)
            val storageRes = StorageAnalyzer.analyze(
                module = compiledIr.module,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(storageRes.passed, "StorageAnalyzer failed:\n${storageRes.diagnostics.joinToString("\n") { it.format() }}")
            val plan = assertNotNull(storageRes.plan)

            val valRes = StoragePlanValidator.validate(
                module = compiledIr.module,
                plan = plan,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
            )
            assertTrue(valRes.passed, "StoragePlanValidator failed:\n${valRes.diagnostics.joinToString("\n") { it.format() }}")

            val tier1 = assertNotNull(fw.tier1, "Clang + ld.lld Tier 1 RP2040 toolchain must be available")
            assertTrue(
                tier1.kotlForbiddenSymbols.isEmpty(),
                "Linked RP2040 sensor ELF must have ZERO forbidden heap/float symbols: ${tier1.kotlForbiddenSymbols}"
            )
            val postLink = PostLinkEvidenceVerifier.verify(
                module = compiledIr.module,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfPath = tier1.kotlElfPath,
                mapPath = tier1.kotlMapPath,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = storageRes.siteReports,
            )
            assertTrue(
                postLink.passed,
                "PostLinkEvidenceVerifier failed for sensor ELF:\n${postLink.diagnostics.joinToString("\n") { it.format() }}"
            )
            val ledger = assertNotNull(postLink.ledger)
            assertTrue(ledger.mainStackPeakBytes > 0L)
            assertTrue(ledger.flashHeadroomBytes > 0L)
            assertTrue(ledger.ramHeadroomBytes > 0L)

            // Verify YAML framing (`---\n` ... `2e 2e 2e 0a`, LF-only)
            for (yaml in listOf(fw.buildReportYaml, fw.toolchainStatusYaml, postLink.yamlReport)) {
                assertTrue(yaml.startsWith("---\n"))
                assertTrue(yaml.endsWith("\n...\n"))
                assertFalse('\r' in yaml)
            }

            // Print real RP2040 sensor ELF measurements for verification log
            println(
                "SENSOR_APP_ELF_METRICS: text=${tier1.kotlElfAnalysis.textBytes}B " +
                    "rodata=${tier1.kotlElfAnalysis.rodataBytes}B " +
                    "data=${tier1.kotlElfAnalysis.dataBytes}B " +
                    "bss=${tier1.kotlElfAnalysis.bssBytes}B " +
                    "totalLoadable=${tier1.kotlElfAnalysis.totalLoadableBytes}B " +
                    "peakStack=${ledger.mainStackPeakBytes}B " +
                    "stackPath=${postLink.worstCaseStackPath?.path} " +
                    "frames=${postLink.functionStackSizes}"
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun predicateCounterProvesFusedStopsImmediatelyAfterEighthMatchMatchingInterpreterAndReferenceUnfused() {
        val code = """
            package app

            var filterCalls = 0

            fun countAboveInstrumented(samples: IntArray, threshold: Int, limit: Int): Int =
                samples.asSequence()
                    .filter {
                        filterCalls = filterCalls + 1
                        it > threshold
                    }
                    .take(limit)
                    .count()

            fun main() {
                val samples = IntArray(64)
                for (i in 0 until samples.size) samples[i] = readAdc()

                // Batch check 1: limit = 8 with 8th match at index 10 (3 non-matches at 0,3,6 + 8 matches in 0..10 -> 11 calls!)
                filterCalls = 0
                val hits = countAboveInstrumented(samples, 2048, 8)
                traceEvent(1, hits)
                traceEvent(2, filterCalls)

                // Batch check 2: limit = 0 -> filter MUST be called 0 times!
                filterCalls = 0
                val zeroHits = countAboveInstrumented(samples, 2048, 0)
                traceEvent(3, zeroHits)
                traceEvent(4, filterCalls)

                writeLed(hits >= 4)
            }
        """.trimIndent() + "\n"

        // Indices 0, 3, 6 are <= 2048 (including exact 2048 at index 3); all others are 3000.
        // So indices 0..10 have 3 non-matches (0,3,6) and 8 matches (1,2,4,5,7,8,9,10) -> index 10 is 8th match!
        val adcSamples = List(64) { idx ->
            when (idx) {
                0 -> 1000
                3 -> 2048
                6 -> 0
                else -> 3000
            }
        }
        val script = BoardInputScript(
            adcSamplesByChannel = mapOf(0 to adcSamples),
            maxLedWrites = 1,
        )
        val mod = ModuleUnit(moduleId = "app", sources = listOf(SourceUnit("Main.kt", code)))

        val fused = DifferentialTester.runAndVerify(
            modules = listOf(mod),
            inputs = script,
            intrinsics = StandardBoardIntrinsics.ALL,
            toolchains = toolchains,
            unitName = "p7_pred_fused",
            sequenceLoweringMode = SequenceLoweringMode.FUSED,
        )
        val unfused = DifferentialTester.runAndVerify(
            modules = listOf(mod),
            inputs = script,
            intrinsics = StandardBoardIntrinsics.ALL,
            toolchains = toolchains,
            unitName = "p7_pred_unfused",
            sequenceLoweringMode = SequenceLoweringMode.REFERENCE_UNFUSED,
        )
        assertEquals(fused.interpreterOutcome, unfused.interpreterOutcome)
        assertEquals(fused.gccRun!!.outcome, unfused.gccRun!!.outcome)
        assertEquals(fused.ubsanRun!!.outcome, unfused.ubsanRun!!.outcome)

        val stop = fused.interpreterOutcome as ExecutionOutcome.StoppedByLimit
        // Assert ALL 64 readAdc() calls executed BEFORE ANY filter trace events!
        val first64 = stop.events.take(64)
        assertTrue(first64.all { it is BoardEvent.AdcRead }, "All 64 readAdc() calls must run before countAbove!")
        val tail = stop.events.drop(64)
        assertEquals(
            listOf(
                BoardEvent.Trace(1, 8),  // hits == 8
                BoardEvent.Trace(2, 11), // filter visited ONLY indices 0..10 (11 calls, NEVER 11..63!)
                BoardEvent.Trace(3, 0),  // take(0) -> 0 hits
                BoardEvent.Trace(4, 0),  // take(0) -> 0 filter calls!
                BoardEvent.GpioWrite(25, true),
            ),
            tail,
        )
    }

    @Test
    fun directSourceVsPublishedMavenSourcesJarNegativeParity() {
        val tempDir = Files.createTempDirectory("kotl-p7-neg-parity-")
        try {
            // Case 1: Escaping lazy Sequence over local IntArray -> KOTL-XMM-004 identically from direct source AND Maven -sources.jar!
            val leakyLibSrc = """
                package badlib
                fun leakySeq(): Sequence<Int> {
                    val local = IntArray(4)
                    return local.asSequence().filter { it > 0 }
                }
            """.trimIndent() + "\n"
            val leakyAppSrc = """
                package app
                import badlib.leakySeq
                fun main() {
                    writeLed(leakySeq().count() > 0)
                }
            """.trimIndent() + "\n"

            val leakyDirectModules = listOf(
                ModuleUnit("com.example:badlib:1.0.0", listOf(SourceUnit("badlib/Leaky.kt", leakyLibSrc))),
                ModuleUnit(":app", listOf(SourceUnit("app/Main.kt", leakyAppSrc)), dependencies = listOf("com.example:badlib:1.0.0")),
            )
            val leakyJar = tempDir.resolve("badlib-1.0.0-sources.jar").toFile()
            writeSourcesJar(leakyJar, mapOf("badlib/Leaky.kt" to leakyLibSrc))
            val (leakyJarModules, _) = consumeMavenSensorJar(leakyJar, "com.example:badlib:1.0.0", leakyAppSrc)

            fun compileExpectLoweringError(modules: List<ModuleUnit>): Set<String> {
                val env = DifferentialTester.createCheckEnvironment(Rp2040BoardProfile.allowedIntrinsics)
                val graph = KotlFrontendV1.exportModuleGraph(modules, env)
                val ex = assertFailsWith<IrLoweringException> {
                    KotlCompilerPipeline.compile(
                        graph = graph,
                        config = LoweringConfig(
                            allowFloatingPoint = false,
                            intrinsics = Rp2040BoardProfile.allowedIntrinsics,
                            entryFunctionName = "main",
                            pruneUnreachableBeforeLowering = true,
                            profile = LoweringProfile.PHASE7_IDIOMATIC,
                        ),
                    )
                }
                return ex.errors.map { it.code }.toSet()
            }

            val directEscCodes = compileExpectLoweringError(leakyDirectModules)
            val jarEscCodes = compileExpectLoweringError(leakyJarModules)
            assertTrue(StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE in directEscCodes, "got $directEscCodes")
            assertEquals(directEscCodes, jarEscCodes, "Direct source vs Maven -sources.jar must fail with identical KOTL-XMM-004 codes!")

            // Case 2: Disallowed/interpreter-only dynamic heap operation (`listOf`) -> KOTL-IR-INTERPRETER-ONLY-OP identically on both paths!
            val badOpLibSrc = """
                package badop
                fun heapListSize(x: Int): Int {
                    val items = listOf(x, x + 1)
                    return items.size
                }
            """.trimIndent() + "\n"
            val badOpAppSrc = """
                package app
                import badop.heapListSize
                fun main() {
                    writeLed(heapListSize(readAdc()) > 1)
                }
            """.trimIndent() + "\n"

            val badOpDirectModules = listOf(
                ModuleUnit("com.example:badop:1.0.0", listOf(SourceUnit("badop/BadOp.kt", badOpLibSrc))),
                ModuleUnit(":app", listOf(SourceUnit("app/Main.kt", badOpAppSrc)), dependencies = listOf("com.example:badop:1.0.0")),
            )
            val badOpJar = tempDir.resolve("badop-1.0.0-sources.jar").toFile()
            writeSourcesJar(badOpJar, mapOf("badop/BadOp.kt" to badOpLibSrc))
            val (badOpJarModules, _) = consumeMavenSensorJar(badOpJar, "com.example:badop:1.0.0", badOpAppSrc)

            val directOpCodes = compileExpectLoweringError(badOpDirectModules)
            val jarOpCodes = compileExpectLoweringError(badOpJarModules)
            assertTrue("KOTL-IR-INTERPRETER-ONLY-OP" in directOpCodes, "got $directOpCodes")
            assertEquals(directOpCodes, jarOpCodes, "Direct source vs Maven -sources.jar must fail with identical disallowed-op codes!")
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun l5DirectSourceVsMavenSourcesJarStorageAnalyzerXmmNegativeParity() {
        val tempDir = Files.createTempDirectory("kotl-p7-xmm-parity-")
        try {
            // Library compiles cleanly to IR, then fails StorageAnalyzer AND StoragePlanValidator with KOTL-XMM-004!
            val libSrc = """
                package badstore
                class Holder(var msg: String)
                fun escapeInto(h: Holder, v: Int) {
                    h.msg = "v=${'$'}v"
                }
            """.trimIndent() + "\n"
            val appSrc = """
                package app
                import badstore.Holder
                import badstore.escapeInto
                fun main() {
                    val h = Holder("ok")
                    escapeInto(h, readAdc())
                    writeLed(h.msg.length > 0)
                }
            """.trimIndent() + "\n"

            val directModules = listOf(
                ModuleUnit("com.example:badstore:1.0.0", listOf(SourceUnit("badstore/BadStore.kt", libSrc))),
                ModuleUnit(":app", listOf(SourceUnit("app/Main.kt", appSrc)), dependencies = listOf("com.example:badstore:1.0.0")),
            )
            val jarFile = tempDir.resolve("badstore-1.0.0-sources.jar").toFile()
            writeSourcesJar(jarFile, mapOf("badstore/BadStore.kt" to libSrc))
            val (jarModules, _) = consumeMavenSensorJar(jarFile, "com.example:badstore:1.0.0", appSrc)

            fun analyzeStorageCodes(modules: List<ModuleUnit>): Set<String> {
                val env = DifferentialTester.createCheckEnvironment(Rp2040BoardProfile.allowedIntrinsics)
                val graph = KotlFrontendV1.exportModuleGraph(modules, env)
                val compiled = KotlCompilerPipeline.compile(
                    graph = graph,
                    config = LoweringConfig(
                        allowFloatingPoint = false,
                        intrinsics = Rp2040BoardProfile.allowedIntrinsics,
                        entryFunctionName = "main",
                        pruneUnreachableBeforeLowering = true,
                        profile = LoweringProfile.PHASE7_IDIOMATIC,
                    ),
                )
                val res = StorageAnalyzer.analyze(
                    module = compiled.module,
                    contracts = StandardStorageContracts.RP2040_CORE,
                )
                assertFalse(res.passed, "Expected StorageAnalyzer to reject escaping field store")
                return res.diagnostics.map { it.code }.toSet()
            }

            val directCodes = analyzeStorageCodes(directModules)
            val jarCodes = analyzeStorageCodes(jarModules)
            assertTrue(StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE in directCodes, "Expected KOTL-XMM-004, got $directCodes")
            assertEquals(directCodes, jarCodes, "Direct source vs Maven -sources.jar must fail StorageAnalyzer with identical KOTL-XMM-* codes!")
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun h4AndL5PostLinkRejectsUnaccountedKotlPrefixHelperSumsHelperCallChainAndWiresTier2WriteLog() {
        val tempDir = Files.createTempDirectory("kotl-p7-h4-postlink-")
        try {
            val code = """
                package app
                fun main() {
                    val v: Long = readAdc().toLong()
                    writeLog("adc=${'$'}v")
                }
            """.trimIndent() + "\n"
            val mod = ModuleUnit("app", listOf(SourceUnit("Main.kt", code)))
            val fw = PicoFirmwareBuilder.build(
                modules = listOf(mod),
                outputDir = tempDir,
                toolchains = toolchains,
            )
            // L5: Verify Tier 2 runtime bridges kotl_board_write_log to fwrite(..., stdout) + putchar('\n')
            val runtimeSrc = Files.readString(fw.runtimeCPath)
            assertTrue("fwrite(msg.data, 1u, (size_t)msg.byte_len, stdout)" in runtimeSrc)
            assertTrue("putchar('\\n')" in runtimeSrc)

            val compiledIr = assertNotNull(fw.compiledIr)
            val budgets = StorageBudgetConfig(compilerFlags = fw.actualClangFlags)
            val storageRes = StorageAnalyzer.analyze(compiledIr.module, budgets, StandardStorageContracts.RP2040_CORE)
            assertTrue(storageRes.passed, "StorageAnalyzer failed: ${storageRes.diagnostics}")
            val plan = assertNotNull(storageRes.plan)
            val tier1 = assertNotNull(fw.tier1)
            val mapText = Files.readString(tier1.kotlMapPath)

            // 1. Real ELF passes strict post-link verification cleanly
            val realVerify = PostLinkEvidenceVerifier.verify(
                module = compiledIr.module,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = tier1.kotlElfAnalysis,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = storageRes.siteReports,
            )
            assertTrue(realVerify.passed, "Real ELF post-link failed: ${realVerify.diagnostics}")

            // 2. H4: Injecting an unaccounted `kotl_fmt_fake` symbol MUST FAIL CLOSED (wildcard prefix removed!)
            val textSecIdx = tier1.kotlElfAnalysis.sections.first { it.name == ".text" }.index
            val fakeSym = ElfSymbolInfo(
                name = "kotl_fmt_fake",
                value = 0x10000100L,
                size = 16L,
                bind = 0,
                type = 2, // STT_FUNC
                sectionIndex = textSecIdx,
                sectionName = ".text",
            )
            val fakeFrame = ElfStackFrameInfo(
                functionName = fakeSym.name,
                functionAddress = fakeSym.value,
                stackBytes = 16L,
                resolvedSymbol = true,
            )
            val rogueElf = tier1.kotlElfAnalysis.copy(
                definedSymbols = tier1.kotlElfAnalysis.definedSymbols + fakeSym,
                stackFrames = tier1.kotlElfAnalysis.stackFrames + fakeFrame,
            )
            val rogueVerify = PostLinkEvidenceVerifier.verify(
                module = compiledIr.module,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = rogueElf,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = storageRes.siteReports,
            )
            assertFalse(rogueVerify.passed, "H4: Unaccounted kotl_fmt_fake symbol MUST fail closed!")
            assertTrue(
                rogueVerify.diagnostics.any {
                    it.code == StorageDiagnosticCodes.POST_LINK_MISSING_STACK_EVIDENCE && "kotl_fmt_fake" in it.summary
                },
                "Expected POST_LINK_MISSING_STACK_EVIDENCE mentioning kotl_fmt_fake, got ${rogueVerify.diagnostics}",
            )

            // 3. H4: Outlined helper chain kotl_fmt_i64 (24B) -> kotl_fmt_u64 (32B) MUST sum BOTH frames!
            val i64Sym = ElfSymbolInfo("kotl_fmt_i64", 0x10000200L, 24L, 0, 2, textSecIdx, ".text")
            val u64Sym = ElfSymbolInfo("kotl_fmt_u64", 0x10000220L, 32L, 0, 2, textSecIdx, ".text")
            val chainElf = tier1.kotlElfAnalysis.copy(
                definedSymbols = tier1.kotlElfAnalysis.definedSymbols.filterNot { it.name == "kotl_fmt_i64" || it.name == "kotl_fmt_u64" } + listOf(i64Sym, u64Sym),
                stackFrames = tier1.kotlElfAnalysis.stackFrames.filterNot { it.functionName == "kotl_fmt_i64" || it.functionName == "kotl_fmt_u64" } + listOf(
                    ElfStackFrameInfo("kotl_fmt_i64", i64Sym.value, 24L, true),
                    ElfStackFrameInfo("kotl_fmt_u64", u64Sym.value, 32L, true),
                ),
            )
            val chainVerify = PostLinkEvidenceVerifier.verify(
                module = compiledIr.module,
                emittedUnit = fw.emittedUnit,
                plan = plan,
                elfAnalysis = chainElf,
                linkerMapText = mapText,
                actualCompilerFlags = fw.actualClangFlags,
                budgets = budgets,
                contracts = StandardStorageContracts.RP2040_CORE,
                siteReports = storageRes.siteReports,
            )
            assertTrue(chainVerify.passed, "H4 helper chain verification failed: ${chainVerify.diagnostics}")
            val chainPath = assertNotNull(chainVerify.worstCaseStackPath)
            val path = chainPath.path
            assertTrue(
                "kotl_fmt_i64" in path && "kotl_fmt_u64" in path,
                "H4: Expected worst-case stack path to traverse kotl_fmt_i64 -> kotl_fmt_u64, got $path",
            )
            val basePeak = assertNotNull(realVerify.worstCaseStackPath).alignedFrameBytes
            val chainPeak = chainPath.alignedFrameBytes
            assertTrue(
                chainPeak >= 24L + 32L,
                "H4: Expected summed helper chain frames >= 56B (chainPeak=$chainPeak, basePeak=$basePeak)",
            )
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
