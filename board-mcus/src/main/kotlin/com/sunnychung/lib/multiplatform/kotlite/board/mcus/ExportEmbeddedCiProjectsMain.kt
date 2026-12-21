package com.sunnychung.lib.multiplatform.kotlite.board.mcus

import com.sunnychung.lib.multiplatform.kotlite.board.esp32.Esp32C3BoardProfile
import com.sunnychung.lib.multiplatform.kotlite.board.esp32.Esp32C6BoardProfile
import com.sunnychung.lib.multiplatform.kotlite.board.esp32.Esp32ComponentBuilder
import com.sunnychung.lib.multiplatform.kotlite.board.pico.PicoFirmwareBuilder
import com.sunnychung.lib.multiplatform.kotlite.board.pico.Rp2040BoardProfile
import com.sunnychung.lib.multiplatform.kotlite.board.pico.Rp2350ArmBoardProfile
import com.sunnychung.lib.multiplatform.kotlite.board.pico.Rp2350RiscvBoardProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.Yaml12Writer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.YamlVal
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Exports Kotl-compiled projects & Tier 1 ELFs for GitHub Actions Tier 2 SDK builds
 * (Pico SDK 2.1.0 for RP2040/RP2350-Arm/RP2350-RISC-V; ESP-IDF v5.3.2 + QEMU for ESP32-C3/C6)
 * and Unicorn machine-code emulation across all 9 bare-metal MCU targets.
 */
fun main(args: Array<String>) {
    val outRoot = if (args.isNotEmpty()) Paths.get(args[0]).toAbsolutePath().normalize() else Paths.get("build/embedded-ci-export").toAbsolutePath().normalize()
    Files.createDirectories(outRoot)
    val toolchains = ToolchainDiscovery.discover()
    require(toolchains.hasThumbV6mTier1) {
        "Clang + ld.lld required to export embedded CI artifacts (discovered: clang=${toolchains.clang}, lld=${toolchains.ldLld})"
    }

    val picoSensorApp = listOf(
        ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    "app/Main.kt",
                    """
                        package app

                        fun countAbove(samples: IntArray, threshold: Int): Int {
                            return samples.asSequence().filter { it > threshold }.take(8).count()
                        }

                        fun main() {
                            gpioInit(25, true)
                            val samples = IntArray(64)
                            for (i in 0 until 64) {
                                samples[i] = readAdc()
                            }
                            val hits = countAbove(samples, 2048)
                            writeLed(hits >= 4)
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        ),
    )

    val espQemuApp = listOf(
        ModuleUnit(
            moduleId = "app",
            sources = listOf(
                SourceUnit(
                    "app/EspQemuApp.kt",
                    """
                        package app

                        var cbDispatches = 0

                        fun main(): Int {
                            val weight = 1
                            registerHandler { cbDispatches += weight }
                            for (i in 0 until 160) {
                                dispatchHandler()
                                if (netTryEnqueue(1, i)) {
                                    // enqueued into zero-heap bounded ring buffer
                                }
                                if ((i and 15) == 0) {
                                    watchdogFeed()
                                }
                            }
                            clearHandler()
                            return cbDispatches
                        }
                    """.trimIndent() + "\n",
                ),
            ),
        ),
    )

    val manifestTargets = mutableListOf<YamlVal>()

    // 1. Export RP2040, RP2350 Arm, and RP2350 RISC-V Hazard3 projects + Tier 1 ELFs
    val picoTargets = listOf(
        "pico-rp2040" to Rp2040BoardProfile.DEFINITION,
        "pico-rp2350-arm" to Rp2350ArmBoardProfile.DEFINITION,
        "pico-rp2350-riscv" to Rp2350RiscvBoardProfile.DEFINITION,
    )
    for ((dirName, profile) in picoTargets) {
        val dir = outRoot.resolve(dirName)
        val built = PicoFirmwareBuilder.build(
            modules = picoSensorApp,
            outputDir = dir,
            baselineCSource = PicoFirmwareBuilder.MATCHED_BASELINE_SEQUENCE_C,
            toolchains = toolchains,
            profile = profile,
        )
        val t1 = requireNotNull(built.tier1) { "Tier 1 ELF missing for ${profile.boardId}" }
        manifestTargets += YamlVal.Map.of(
            "board_id" to YamlVal.Str(profile.boardId),
            "chip" to YamlVal.Str(profile.chip),
            "kind" to YamlVal.Str("pico"),
            "cpu" to YamlVal.Str(profile.cpu),
            "elf_machine" to YamlVal.Num(profile.elfMachine.toLong()),
            "elf_rel_path" to YamlVal.Str(outRoot.relativize(t1.kotlElfPath).toString().replace('\\', '/')),
            "flash_origin" to YamlVal.Num(profile.flashOrigin),
            "flash_size" to YamlVal.Num(profile.flashSizeBytes),
            "sram_origin" to YamlVal.Num(profile.sramOrigin),
            "sram_size" to YamlVal.Num(profile.sramSizeBytes),
        )
        println("Exported ${profile.boardId} -> $dir")
    }

    // 2. Export ESP32-C3 and ESP32-C6 standalone ESP-IDF v5.3.2 projects
    val espTargets = listOf(
        "esp32-c3" to Esp32C3BoardProfile.DEFINITION,
        "esp32-c6" to Esp32C6BoardProfile.DEFINITION,
    )
    for ((dirName, profile) in espTargets) {
        val dir = outRoot.resolve(dirName)
        Esp32ComponentBuilder.build(
            modules = espQemuApp,
            outputDir = dir,
            toolchains = toolchains,
            boundedQueueCapacity = 16,
            profile = profile,
            emitStandaloneIdfProject = true,
        )
        println("Exported ${profile.boardId} standalone ESP-IDF project -> $dir")
    }

    // 3. Export all 6 Drop CTRL & dittoKEYS keyboard MCU bare-metal ELFs (+ raw .bin & .uf2)
    val mcusRoot = outRoot.resolve("mcus")
    for (target in KeyboardMcuProfiles.ALL) {
        val dir = mcusRoot.resolve(target.definition.boardId)
        val res = KeyboardMcuFirmwareBuilder.buildAndVerify(
            target = target,
            outputDir = dir,
            toolchains = toolchains,
        )
        require(res.postLinkResult.passed) { "WHOLE_IMAGE_STRICT failed for ${target.definition.boardId}" }
        require(res.bootloaderCheck.passed) { "Bootloader check failed for ${target.definition.boardId}: ${res.bootloaderCheck.errors}" }
        val def = target.definition
        manifestTargets += YamlVal.Map.of(
            "board_id" to YamlVal.Str(def.boardId),
            "chip" to YamlVal.Str(def.chip),
            "kind" to YamlVal.Str("keyboard_mcu"),
            "cpu" to YamlVal.Str(def.cpu),
            "elf_machine" to YamlVal.Num(def.elfMachine.toLong()),
            "elf_rel_path" to YamlVal.Str(outRoot.relativize(res.kotlElfPath).toString().replace('\\', '/')),
            "flash_origin" to YamlVal.Num(def.flashOrigin),
            "flash_size" to YamlVal.Num(def.flashSizeBytes),
            "sram_origin" to YamlVal.Num(def.sramOrigin),
            "sram_size" to YamlVal.Num(def.sramSizeBytes),
            "mailbox_addr" to YamlVal.Num(def.sramOrigin + def.sramSizeBytes - 64L),
            "expected_exit_code" to YamlVal.Num(8L),
            "expected_hid_count" to YamlVal.Num(8L),
            "expected_wdt_feeds" to YamlVal.Num(8L),
        )
        println("Exported ${def.boardId} -> $dir")
    }

    val manifestYaml = Yaml12Writer.emit(
        YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-emulation-manifest"),
            "targets" to YamlVal.Seq(manifestTargets),
        ),
    )
    Files.write(outRoot.resolve("emulation-manifest.yaml"), manifestYaml.toByteArray(StandardCharsets.UTF_8))
    println("Wrote emulation manifest with ${manifestTargets.size} bare-metal targets to ${outRoot.resolve("emulation-manifest.yaml")}")
}
