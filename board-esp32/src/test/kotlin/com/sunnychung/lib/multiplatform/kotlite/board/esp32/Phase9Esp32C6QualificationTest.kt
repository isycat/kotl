package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.board.pico.EvidenceScope
import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Phase9Esp32C6QualificationTest {

    private val toolchains: DiscoveredToolchains by lazy { ToolchainDiscovery.discover() }

    private fun assertStrictYaml12(yaml: String, label: String) {
        val bytes = yaml.toByteArray(StandardCharsets.UTF_8)
        assertTrue(yaml.startsWith("---\n"), "$label must start with '---\\n'")
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "$label must be LF-only (no CR)")
        val tail = bytes.takeLast(4).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x2e, 0x2e, 0x2e, 0x0a), tail, "$label must end with exact bytes 2e 2e 2e 0a")
    }

    private fun repoRoot(): Path {
        var cur = Paths.get("").toAbsolutePath().normalize()
        while (cur.parent != null && !Files.isRegularFile(cur.resolve("settings.gradle.kts"))) {
            cur = cur.parent
        }
        return cur
    }

    private fun esp32C6TelemetryAppModule(): ModuleUnit = ModuleUnit(
        moduleId = "app",
        sources = listOf(
            SourceUnit(
                path = "app/Esp32C6Telemetry.kt",
                code = """
                    package app

                    var cbDispatches = 0
                    var reconnectCycles = 0
                    var enqueuedOk = 0
                    var backpressureDrops = 0

                    fun main(): Int {
                        val ledPin = 8
                        val weight = 1
                        var seq = 0

                        registerHandler { cbDispatches += weight }

                        for (iter in 0 until 160) {
                            val ev = netPollEvent()
                            if (ev == 2) {
                                clearHandler()
                                gpioSet(ledPin, false)
                                if (wifiReconnect()) {
                                    reconnectCycles += 1
                                    gpioSet(ledPin, true)
                                    registerHandler { cbDispatches += weight }
                                    dispatchHandler()
                                }
                            } else if (ev == 3) {
                                dispatchHandler()
                                seq += 1
                                if (netTryEnqueue(1, seq)) {
                                    enqueuedOk += 1
                                } else {
                                    backpressureDrops += 1
                                }
                                if (netTryEnqueue(2, seq + 1000)) {
                                    enqueuedOk += 1
                                } else {
                                    backpressureDrops += 1
                                }
                            } else if (wifiConnected()) {
                                dispatchHandler()
                                if (netTryEnqueue(3, iter)) {
                                    enqueuedOk += 1
                                } else {
                                    backpressureDrops += 1
                                }
                            }
                            if ((iter and 7) == 0) {
                                watchdogFeed()
                            }
                            sleepMs(10)
                        }
                        clearHandler()
                        traceEvent(99, cbDispatches)
                        return cbDispatches
                    }
                """.trimIndent() + "\n",
            ),
        ),
    )

    private fun unusedLib(): ModuleUnit = ModuleUnit(
        moduleId = "unused_c6_zigbee_helpers",
        sources = listOf(
            SourceUnit(
                path = "zigbee/Unused.kt",
                code = "package zigbee\nval UNUSED_PAN: Int = 0x1234\nfun unusedChecksum(a: IntArray): Int { var s = 0; for (i in 0 until a.size) s += a[i]; return s + UNUSED_PAN }\nfun unusedDouble(x: Double): Double = x * 3.14\n",
            ),
        ),
    )

    @Test
    fun esp32c6ProfileEnforcesRv32ImacHpSramNoSpiramAndRefusesWholeImageClaim() {
        val c6 = Esp32C6BoardProfile.DEFINITION
        val c3 = Esp32C3BoardProfile.DEFINITION

        assertEquals("esp32c6-devkitc1", c6.boardId)
        assertEquals("ESP32-C6", c6.chip)
        assertEquals("rv32imac", c6.cpu)
        assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, c6.elfMachine)
        assertEquals(0x4200_0000L, c6.flashOrigin)
        assertEquals(4L * 1024L * 1024L, c6.flashSizeBytes)
        assertEquals(0x4080_0000L, c6.sramOrigin)
        assertEquals(512L * 1024L, c6.sramSizeBytes)
        assertEquals(30, c6.gpioPinCount)
        assertEquals(7, c6.adcChannelCount)
        assertFalse(c6.allowWholeImageStrict)
        assertNotEquals(c3.profileSha256, c6.profileSha256)

        val memCaps = Esp32C6BoardProfile.DEFAULT_MEMORY_CAPABILITIES
        assertEquals(0L, memCaps.spiramBytes)
        assertEquals(512L * 1024L, memCaps.internalSramTotalBytes)
        assertEquals(448L * 1024L, memCaps.internalDramAvailableBytes)
        assertEquals(192L * 1024L, memCaps.dmaCapablePoolBytes)

        assertFailsWith<IllegalArgumentException> {
            Esp32C6BoardProfile.toPostLinkPolicy(EvidenceScope.WHOLE_IMAGE_STRICT)
        }
        assertFailsWith<IllegalArgumentException> {
            Esp32C6BoardProfile.DEFINITION.toPostLinkPolicy(EvidenceScope.WHOLE_IMAGE_STRICT)
        }
        val appPolicy = Esp32C6BoardProfile.toPostLinkPolicy(EvidenceScope.APPLICATION_ONLY)
        assertEquals(EvidenceScope.APPLICATION_ONLY, appPolicy.evidenceScope)
        assertTrue(appPolicy.excludedExternalComponents.any { "Wi-Fi 6" in it })
        assertTrue(appPolicy.excludedExternalComponents.any { "802.15.4" in it })
    }

    @Test
    fun esp32c6Rv32ImacTier1VerificationLoadParityStandaloneIdfProjectAndZeroUnusedLibDelta() {
        val appMod = esp32C6TelemetryAppModule()
        val unused = unusedLib()
        val modules = listOf(appMod)
        val modulesWithUnused = listOf(unused, appMod.copy(dependencies = appMod.dependencies + unused.moduleId))

        val script = Esp32LoadScript(
            queueCapacity = 4,
            drainEveryPolls = 11,
            events = List(40) {
                listOf(
                    Esp32NetEventCode.MSG_RX,
                    Esp32NetEventCode.DISCONNECTED,
                    Esp32NetEventCode.MSG_RX,
                    Esp32NetEventCode.NONE,
                    Esp32NetEventCode.MSG_RX,
                )
            }.flatten(),
            maxPolls = 0,
            initialWifiConnected = true,
        )
        val diff = Esp32ReconnectSimulator.runAndVerify(
            modules = modules,
            script = script,
            toolchains = toolchains,
            unitName = "p9_esp32c6_reconnect_load",
        )
        val interpRet = diff.interpreterOutcome as Esp32ExecutionOutcome.Returned
        assertTrue((interpRet.value as Int) >= 100)
        assertTrue(diff.metrics.reconnectCount >= 25)
        assertTrue(diff.metrics.backpressureRejectCount > 0)

        val outDir = Files.createTempDirectory("kotl-p9-esp32c6-")
        try {
            val build = Esp32ComponentBuilder.build(
                modules = modules,
                outputDir = outDir,
                unusedLibraryModules = modulesWithUnused,
                toolchains = toolchains,
                boundedQueueCapacity = 16,
                differentialResult = diff,
                profile = Esp32C6BoardProfile.DEFINITION,
                emitStandaloneIdfProject = true,
            )

            // Verify standalone ESP-IDF project scaffolding for CI `espressif/idf:v5.3.2` + QEMU builds
            assertTrue(Files.isRegularFile(outDir.resolve("CMakeLists.txt")))
            assertTrue(Files.isRegularFile(outDir.resolve("sdkconfig.defaults")))
            assertTrue(Files.isRegularFile(outDir.resolve("main/CMakeLists.txt")))
            assertTrue(Files.isRegularFile(outDir.resolve("main/main.c")))
            assertTrue("kotl_esp32c6_qemu" in Files.readString(outDir.resolve("CMakeLists.txt")))
            assertTrue("KOTL_ESP32_BOOT chip=ESP32-C6" in Files.readString(outDir.resolve("main/main.c")))

            val t1 = assertNotNull(build.tier1)
            assertEquals(ThumbV6mElfAnalyzer.EM_RISCV, t1.kotlElfAnalysis.machine)
            assertTrue(t1.kotlObjectForbiddenSymbols.isEmpty())
            assertTrue(t1.kotlElfForbiddenSymbols.isEmpty())
            assertEquals(0L, t1.unusedLibraryDeltaBytes)
            assertEquals(0L, t1.unusedLibraryMemDeltaBytes)
            assertTrue(t1.postLinkResult.passed, "ESP32-C6 APPLICATION_ONLY failed: ${t1.postLinkResult.diagnostics}")

            assertStrictYaml12(build.qualificationReportYaml, "esp32c6-qualification-report.yaml")
            assertTrue("chip: ESP32-C6" in build.qualificationReportYaml)
            assertTrue("cpu: rv32imac" in build.qualificationReportYaml)
            assertTrue("sram_origin: \"0x40800000\"" in build.qualificationReportYaml)
            assertTrue("sram_size_bytes: 524288" in build.qualificationReportYaml)
            assertTrue("evidence_scope: application-only" in build.qualificationReportYaml)
            assertTrue("whole_image_leak_freedom_claimed: false" in build.qualificationReportYaml)
            assertTrue("MALLOC_CAP_SPIRAM: 0" in build.qualificationReportYaml)

            println(
                "ESP32C6_RV32IMAC_ELF: text=${t1.kotlElfAnalysis.textBytes}B bss=${t1.kotlElfAnalysis.bssBytes}B " +
                    "unusedDelta=${t1.unusedLibraryDeltaBytes}B/${t1.unusedLibraryMemDeltaBytes}B " +
                    "peakStack=${t1.postLinkResult.ledger?.mainStackPeakBytes}B",
            )

            val target = repoRoot().resolve("doc/design/baselines/phase9-esp32c6-qualification.yaml")
            if (System.getProperty("kotl.updateBaselines") == "true") {
                Files.createDirectories(target.parent)
                Files.write(target, build.qualificationReportYaml.toByteArray(StandardCharsets.UTF_8))
            } else if (Files.isRegularFile(target)) {
                val archived = Files.readString(target, StandardCharsets.UTF_8)
                assertStrictYaml12(archived, "committed phase9-esp32c6-qualification.yaml")
                assertTrue(build.profile.profileSha256 in archived)
            }
        } finally {
            outDir.toFile().deleteRecursively()
        }
    }
}
