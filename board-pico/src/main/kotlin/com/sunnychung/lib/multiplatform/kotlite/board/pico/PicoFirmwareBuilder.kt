package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.CompiledIrResult
import com.sunnychung.lib.multiplatform.kotlite.compiler.KotlCompilerPipeline
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.LoweringProfile
import com.sunnychung.lib.multiplatform.kotlite.compiler.SequenceLoweringMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11EmitOptions
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.C11Emitter
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DifferentialTester
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.DiscoveredToolchains
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.EmittedC11Unit
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.ToolchainDiscovery
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.Yaml12Writer
import com.sunnychung.lib.multiplatform.kotlite.compiler.embedded.YamlVal
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

data class Tier1BuildEvidence(
    val kotlObjectPath: Path,
    val kotlElfPath: Path,
    val kotlMapPath: Path,
    val kotlObjectAnalysis: ThumbV6mElfAnalysis,
    val kotlElfAnalysis: ThumbV6mElfAnalysis,
    val baselineObjectPath: Path?,
    val baselineElfPath: Path?,
    val baselineMapPath: Path?,
    val baselineObjectAnalysis: ThumbV6mElfAnalysis?,
    val baselineElfAnalysis: ThumbV6mElfAnalysis?,
    val kotlForbiddenSymbols: List<String>,
    val baselineForbiddenSymbols: List<String>,
)

data class Tier2BuildStatus(
    val status: String, // "verified" or "unavailable"
    val reason: String,
    val picoSdkPath: String?,
    val cmakeVersion: String?,
    val armNoneEabiGccVersion: String?,
)

data class PicoFirmwareBuildResult(
    val outputDir: Path,
    val emittedUnit: EmittedC11Unit,
    val cmakeListsPath: Path,
    val picoSdkImportPath: Path,
    val runtimeCPath: Path,
    val baselineCPath: Path?,
    val tier1: Tier1BuildEvidence?,
    val tier2: Tier2BuildStatus,
    val toolchainStatusYaml: String,
    val buildReportYaml: String,
    val compiledIr: CompiledIrResult? = null,
    val actualClangFlags: List<String> = Rp2040BoardProfile.clangThumbV6mFlags,
    val profile: BoardTargetDefinition = Rp2040BoardProfile.DEFINITION,
)

/**
 * Builds RP2040 (Raspberry Pi Pico) Phase 5 prototype firmware artifacts from checked Kotl
 * modules and compares them against a matched handwritten C baseline compiled with identical
 * flags, runtime hooks, and linker script.
 *
 * Clearly separates:
 * - **Tier 1 (Clang 21 Cortex-M0+ Thumb-1 `.o` + `ld.lld --gc-sections` RP2040 ELF32 link)**
 *   using a link/codegen-only bare-metal stub (NOT physical RP2040 boot without Pico SDK `.boot2`/`IO_BANK0`).
 * - **Tier 2 (Full Pico SDK 1.5.0 CMake + `arm-none-eabi-gcc` UF2 build, run when `executeTier2IfAvailable=true` and tools are present; otherwise honestly reported as `ready_not_executed` or `unavailable`).**
 * - **Physical RP2040 hardware fixture trace (`pending_hardware` until flashed on a real board).**
 */
object PicoFirmwareBuilder {

    /**
     * Matched handwritten C equivalent of the minimal non-constant GPIO blink smoke program,
     * calling the exact same `kotl_board_*` hooks so Tier 1 and Tier 2 size/stack comparisons
     * are strictly apples-to-apples.
     */
    const val MATCHED_BASELINE_BLINK_C: String = """/* Matched handwritten C baseline for RP2040 non-constant GPIO blink comparison. */
#include <stdint.h>
#include <stdbool.h>
#include "kotl_app.h"

void kotl_init_globals(void) {
}

void kotl_main(void) {
    const int32_t led_pin = INT32_C(25);
    kotl_board_gpio_init(led_pin, true);
    bool led_on = false;
    int32_t step = INT32_C(0);
    for (;;) {
        led_on = !led_on;
        kotl_board_gpio_set(led_pin, led_on);
        int32_t delay_ms = (int32_t)(UINT32_C(100) + ((((uint32_t)step) & UINT32_C(3)) * UINT32_C(50)));
        step = (int32_t)((uint32_t)step + UINT32_C(1));
        kotl_board_sleep_ms(delay_ms);
    }
}
"""

    /**
     * Matched handwritten C baseline for scalar arithmetic kernel (CRC-like mixing + accumulation).
     */
    const val MATCHED_BASELINE_SCALAR_C: String = """/* Matched handwritten C baseline for RP2040 scalar arithmetic kernel. */
#include <stdint.h>
#include <stdbool.h>
#include "kotl_app.h"

void kotl_init_globals(void) {
}

static int32_t mix_step(int32_t acc, int32_t x) {
    uint32_t a = (uint32_t)acc * UINT32_C(31);
    uint32_t b = ((uint32_t)x ^ (a >> 5u)) + UINT32_C(17);
    return (int32_t)(a ^ b);
}

void kotl_main(void) {
    int32_t acc = INT32_C(0x1357);
    for (int32_t i = INT32_C(0); i < INT32_C(64); ++i) {
        int32_t s = kotl_board_read_adc();
        acc = mix_step(acc, s + i);
    }
    kotl_board_write_led((acc & INT32_C(1)) != INT32_C(0));
}
"""

    /**
     * Matched handwritten C baseline for bounded registered callbacks with static owner state
     * and by-value captured step parameters.
     */
    const val MATCHED_BASELINE_CALLBACKS_C: String = """/* Matched handwritten C baseline for RP2040 bounded registered callbacks. */
#include <stdint.h>
#include <stdbool.h>
#include "kotl_app.h"

static int32_t g_hits = INT32_C(0);
static int32_t g_cb_tag = INT32_C(0);
static int32_t g_cb_delta = INT32_C(0);

void kotl_init_globals(void) {
    g_hits = INT32_C(0);
}

static void handler_inc(int32_t delta) {
    g_hits = (int32_t)((uint32_t)g_hits + (uint32_t)delta);
}

static void handler_add_boost(int32_t boost) {
    g_hits = (int32_t)((uint32_t)g_hits + (uint32_t)boost);
}

static void dispatch_cb(void) {
    if (g_cb_tag == INT32_C(1)) {
        handler_inc(g_cb_delta);
    } else if (g_cb_tag == INT32_C(2)) {
        handler_add_boost(g_cb_delta);
    }
}

void kotl_main(void) {
    int32_t step = INT32_C(1);
    int32_t boost = INT32_C(2);
    g_cb_tag = INT32_C(1);
    g_cb_delta = step;
    for (int32_t i = INT32_C(0); i < INT32_C(4); ++i) {
        int32_t v = kotl_board_read_adc();
        if (v > INT32_C(2048)) {
            dispatch_cb();
        }
    }
    g_cb_tag = INT32_C(0);
    g_cb_tag = INT32_C(2);
    g_cb_delta = boost;
    dispatch_cb();
    g_cb_tag = INT32_C(0);
    kotl_board_write_led(g_hits >= INT32_C(4));
}
"""

    /**
     * Matched handwritten C baseline for the canonical 64-sample sensor sequence pipeline
     * (`samples.asSequence().filter { it > threshold }.take(8).count()`).
     */
    const val MATCHED_BASELINE_SEQUENCE_C: String = """/* Matched handwritten C baseline for RP2040 fused 64-sample sensor sequence pipeline. */
#include <stdint.h>
#include <stdbool.h>
#include "kotl_app.h"

void kotl_init_globals(void) {
}

static int32_t count_above(const int32_t *samples, int32_t len, int32_t threshold) {
    int32_t count = INT32_C(0);
    for (int32_t i = INT32_C(0); i < len; ++i) {
        if (samples[i] > threshold) {
            count = (int32_t)((uint32_t)count + UINT32_C(1));
            if (count >= INT32_C(8)) {
                break;
            }
        }
    }
    return count;
}

void kotl_main(void) {
    int32_t samples[64];
    for (int32_t z = INT32_C(0); z < INT32_C(64); ++z) {
        samples[z] = INT32_C(0);
    }
    for (;;) {
        for (int32_t i = INT32_C(0); i < INT32_C(64); ++i) {
            samples[i] = kotl_board_read_adc();
        }
        kotl_board_write_led(count_above(samples, INT32_C(64), INT32_C(2048)) >= INT32_C(4));
    }
}
"""

    fun build(
        modules: List<ModuleUnit>,
        outputDir: Path,
        entryFunctionName: String = "main",
        baselineCSource: String? = null,
        executeTier2IfAvailable: Boolean = false,
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
        clangFlagsOverride: List<String>? = null,
        sequenceLoweringMode: SequenceLoweringMode = SequenceLoweringMode.FUSED,
        maxFormattedStringBytes: Int = 256,
        profile: BoardTargetDefinition = Rp2040BoardProfile.DEFINITION,
        memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
    ): PicoFirmwareBuildResult {
        val effectiveClangFlags = clangFlagsOverride ?: profile.clangFlags
        Files.createDirectories(outputDir)

        // 1. Export CheckedProgramGraphV1 via public KotlFrontendV1 API, lower, prune, verify, emit C11
        val checkEnv = DifferentialTester.createCheckEnvironment(
            intrinsics = profile.allowedIntrinsics,
            memoryExplicitness = memoryExplicitness,
        )
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = !profile.noFloat,
                intrinsics = profile.allowedIntrinsics,
                entryFunctionName = entryFunctionName,
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
                sequenceLoweringMode = sequenceLoweringMode,
                maxFormattedStringBytes = maxFormattedStringBytes,
                maxStaticArrayLength = profile.maxStaticArrayLength,
                memoryExplicitness = memoryExplicitness,
            ),
        )
        val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = "kotl_app"))

        // 2. Write generated C, header, YAML source map, YAML symbol manifest, Pico SDK CMake project
        val appCPath = outputDir.resolve(emitted.cFileName)
        val appHPath = outputDir.resolve(emitted.headerFileName)
        val sourceMapPath = outputDir.resolve("kotl_app.sourcemap.yaml")
        val symManifestPath = outputDir.resolve("kotl_app.symbols.yaml")
        writeUtf8(appCPath, emitted.cSource)
        writeUtf8(appHPath, emitted.headerSource)
        writeUtf8(sourceMapPath, emitted.sourceMapYaml)
        writeUtf8(symManifestPath, emitted.symbolManifestYaml)

        val runtimeCPath = outputDir.resolve("kotl_pico_runtime.c")
        val linkerScriptPath = outputDir.resolve("${profile.boardId}_tier1.ld")
        val cmakeListsPath = outputDir.resolve("CMakeLists.txt")
        val picoImportPath = outputDir.resolve("pico_sdk_import.cmake")

        val flagsFp = StorageFingerprints.compilerFlagsFingerprint(effectiveClangFlags)
        writeUtf8(runtimeCPath, generatePicoRuntimeC(emitted, flagsFp, profile))
        writeUtf8(linkerScriptPath, generateTier1LinkerScript(profile))

        val baselineCPath = baselineCSource?.let { src ->
            outputDir.resolve("baseline_blink.c").also { writeUtf8(it, src) }
        }
        writeUtf8(cmakeListsPath, generateCMakeLists(includeBaseline = baselineCPath != null, profile = profile))
        writePicoSdkImport(picoImportPath, toolchains.picoSdkPath, profile)

        // 3. Tier 1: Real bare-metal compilation (Clang) + freestanding ELF link (ld.lld)
        val tier1 = if (toolchains.hasThumbV6mTier1) {
            runTier1ThumbV6mBuild(
                outputDir = outputDir,
                runtimeCPath = runtimeCPath,
                appCPath = appCPath,
                baselineCPath = baselineCPath,
                linkerScriptPath = linkerScriptPath,
                toolchains = toolchains,
                clangFlags = effectiveClangFlags,
                profile = profile,
            )
        } else null

        // 4. Tier 2: Full Pico SDK CMake + arm-none-eabi-gcc check (and optional execution)
        val tier2 = evaluateOrRunTier2(outputDir, toolchains, executeTier2IfAvailable)

        // 5. Emit deterministic LF-only YAML status & comparison reports ending with `2e 2e 2e 0a`
        val toolchainStatusYaml = buildToolchainStatusYaml(toolchains, tier1 != null, tier2, profile)
        val buildReportYaml = buildReportYaml(emitted, toolchains, tier1, tier2, profile)
        writeUtf8(outputDir.resolve("pico-toolchain-status.yaml"), toolchainStatusYaml)
        writeUtf8(outputDir.resolve("pico-build-report.yaml"), buildReportYaml)

        return PicoFirmwareBuildResult(
            outputDir = outputDir,
            emittedUnit = emitted,
            cmakeListsPath = cmakeListsPath,
            picoSdkImportPath = picoImportPath,
            runtimeCPath = runtimeCPath,
            baselineCPath = baselineCPath,
            tier1 = tier1,
            tier2 = tier2,
            toolchainStatusYaml = toolchainStatusYaml,
            buildReportYaml = buildReportYaml,
            compiledIr = compiled,
            actualClangFlags = effectiveClangFlags,
            profile = profile,
        )
    }

    private fun runTier1ThumbV6mBuild(
        outputDir: Path,
        runtimeCPath: Path,
        appCPath: Path,
        baselineCPath: Path?,
        linkerScriptPath: Path,
        toolchains: DiscoveredToolchains,
        clangFlags: List<String>,
        profile: BoardTargetDefinition,
    ): Tier1BuildEvidence {
        val clang = toolchains.clang!!
        val lld = toolchains.ldLld!!

        fun compileThumb(src: Path, obj: Path) {
            val cmd = listOf(clang.path.toString()) +
                clangFlags +
                listOf("-I", outputDir.toString(), "-c", src.toString(), "-o", obj.toString())
            val res = ToolchainDiscovery.runProcess(cmd, workingDir = outputDir, prependPathDirs = clang.extraPathDirs)
            if (res.exitCode != 0) {
                error("Tier 1 ${profile.cpu} compile failed for ${src.fileName} (exit=${res.exitCode}):\n${res.stdout}\n${res.stderr}")
            }
        }

        fun linkThumb(objs: List<Path>, elf: Path, map: Path) {
            val cmd = listOf(
                lld.path.toString(),
                "--gc-sections",
                "--entry=${profile.resetEntry}",
                "-T", linkerScriptPath.toString(),
                "--Map=${map}",
            ) + objs.map { it.toString() } + listOf("-o", elf.toString())
            val res = ToolchainDiscovery.runProcess(cmd, workingDir = outputDir, prependPathDirs = lld.extraPathDirs)
            if (res.exitCode != 0) {
                error("Tier 1 ld.lld ${profile.boardId} link failed for ${elf.fileName} (exit=${res.exitCode}):\n${res.stdout}\n${res.stderr}")
            }
        }

        val runtimeObj = outputDir.resolve("kotl_pico_runtime.o")
        val kotlObj = outputDir.resolve("kotl_app.o")
        val kotlElf = outputDir.resolve("kotl_app.elf")
        val kotlMap = outputDir.resolve("kotl_app.map")

        compileThumb(runtimeCPath, runtimeObj)
        compileThumb(appCPath, kotlObj)
        linkThumb(listOf(runtimeObj, kotlObj), kotlElf, kotlMap)

        val kotlObjAnalysis = ThumbV6mElfAnalyzer.analyze(kotlObj, expectedMachine = profile.elfMachine)
        val kotlElfAnalysis = ThumbV6mElfAnalyzer.analyze(kotlElf, expectedMachine = profile.elfMachine)
        val forbiddenPrefixes = if (profile.noFloat) profile.forbiddenNoFloatPrefixes else emptyList()
        val kotlForbidden = (
            kotlObjAnalysis.findForbiddenSymbols(profile.forbiddenHeapSymbols, forbiddenPrefixes) +
                kotlElfAnalysis.findForbiddenSymbols(profile.forbiddenHeapSymbols, forbiddenPrefixes)
            ).distinct().sorted()

        var baseObjPath: Path? = null
        var baseElfPath: Path? = null
        var baseMapPath: Path? = null
        var baseObjAnalysis: ThumbV6mElfAnalysis? = null
        var baseElfAnalysis: ThumbV6mElfAnalysis? = null
        var baseForbidden: List<String> = emptyList()

        if (baselineCPath != null) {
            val bObj = outputDir.resolve("baseline_blink.o")
            val bElf = outputDir.resolve("baseline_c.elf")
            val bMap = outputDir.resolve("baseline_c.map")
            compileThumb(baselineCPath, bObj)
            linkThumb(listOf(runtimeObj, bObj), bElf, bMap)
            baseObjPath = bObj
            baseElfPath = bElf
            baseMapPath = bMap
            baseObjAnalysis = ThumbV6mElfAnalyzer.analyze(bObj, expectedMachine = profile.elfMachine)
            baseElfAnalysis = ThumbV6mElfAnalyzer.analyze(bElf, expectedMachine = profile.elfMachine)
            baseForbidden = (
                baseObjAnalysis.findForbiddenSymbols(profile.forbiddenHeapSymbols, forbiddenPrefixes) +
                    baseElfAnalysis.findForbiddenSymbols(profile.forbiddenHeapSymbols, forbiddenPrefixes)
                ).distinct().sorted()
        }

        return Tier1BuildEvidence(
            kotlObjectPath = kotlObj,
            kotlElfPath = kotlElf,
            kotlMapPath = kotlMap,
            kotlObjectAnalysis = kotlObjAnalysis,
            kotlElfAnalysis = kotlElfAnalysis,
            baselineObjectPath = baseObjPath,
            baselineElfPath = baseElfPath,
            baselineMapPath = baseMapPath,
            baselineObjectAnalysis = baseObjAnalysis,
            baselineElfAnalysis = baseElfAnalysis,
            kotlForbiddenSymbols = kotlForbidden,
            baselineForbiddenSymbols = baseForbidden,
        )
    }

    private fun evaluateOrRunTier2(
        outputDir: Path,
        toolchains: DiscoveredToolchains,
        executeIfAvailable: Boolean,
    ): Tier2BuildStatus {
        val missing = buildList {
            if (toolchains.armNoneEabiGcc == null) add("arm-none-eabi-gcc")
            if (toolchains.cmake == null) add("cmake")
            if (toolchains.picoSdkPath == null) add("PICO_SDK_PATH")
        }
        if (missing.isNotEmpty()) {
            return Tier2BuildStatus(
                status = "unavailable",
                reason = "missing required tool(s): ${missing.joinToString(", ")}",
                picoSdkPath = toolchains.picoSdkPath?.toString(),
                cmakeVersion = toolchains.cmake?.versionLine,
                armNoneEabiGccVersion = toolchains.armNoneEabiGcc?.versionLine,
            )
        }
        if (!executeIfAvailable) {
            return Tier2BuildStatus(
                status = "ready_not_executed",
                reason = "arm-none-eabi-gcc, cmake, and PICO_SDK_PATH detected (pass executeTier2IfAvailable=true to run full Pico SDK build)",
                picoSdkPath = toolchains.picoSdkPath?.toString(),
                cmakeVersion = toolchains.cmake?.versionLine,
                armNoneEabiGccVersion = toolchains.armNoneEabiGcc?.versionLine,
            )
        }
        val cmake = toolchains.cmake!!
        val buildDir = outputDir.resolve("build-tier2")
        val cfgRes = ToolchainDiscovery.runProcess(
            command = listOf(
                cmake.path.toString(),
                "-S", outputDir.toString(),
                "-B", buildDir.toString(),
                "-DPICO_SDK_PATH=${toolchains.picoSdkPath}",
            ),
            workingDir = outputDir,
            prependPathDirs = cmake.extraPathDirs + toolchains.armNoneEabiGcc!!.extraPathDirs,
            timeoutSeconds = 120,
        )
        if (cfgRes.exitCode != 0) {
            return Tier2BuildStatus(
                status = "failed",
                reason = "CMake configure failed (exit=${cfgRes.exitCode})",
                picoSdkPath = toolchains.picoSdkPath?.toString(),
                cmakeVersion = cmake.versionLine,
                armNoneEabiGccVersion = toolchains.armNoneEabiGcc?.versionLine,
            )
        }
        val bldRes = ToolchainDiscovery.runProcess(
            command = listOf(cmake.path.toString(), "--build", buildDir.toString()),
            workingDir = outputDir,
            prependPathDirs = cmake.extraPathDirs + toolchains.armNoneEabiGcc!!.extraPathDirs,
            timeoutSeconds = 180,
        )
        return if (bldRes.exitCode == 0) {
            Tier2BuildStatus(
                status = "verified",
                reason = "Full Pico SDK CMake + arm-none-eabi-gcc build succeeded",
                picoSdkPath = toolchains.picoSdkPath?.toString(),
                cmakeVersion = cmake.versionLine,
                armNoneEabiGccVersion = toolchains.armNoneEabiGcc?.versionLine,
            )
        } else {
            Tier2BuildStatus(
                status = "failed",
                reason = "CMake build failed (exit=${bldRes.exitCode})",
                picoSdkPath = toolchains.picoSdkPath?.toString(),
                cmakeVersion = cmake.versionLine,
                armNoneEabiGccVersion = toolchains.armNoneEabiGcc?.versionLine,
            )
        }
    }

    private fun buildToolchainStatusYaml(
        toolchains: DiscoveredToolchains,
        tier1Executed: Boolean,
        tier2: Tier2BuildStatus,
        profile: BoardTargetDefinition,
    ): String {
        val tier1Key = when {
            profile.elfMachine == ThumbV6mElfAnalyzer.EM_RISCV -> "tier1_riscv32_clang_lld"
            profile.chip.equals("RP2350", ignoreCase = true) -> "tier1_thumbv8m_clang_lld"
            else -> "tier1_thumbv6m_clang_lld"
        }
        val hwKey = "hardware_${profile.chip.lowercase()}_trace"
        val root = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-pico-toolchain-status"),
            "board_id" to YamlVal.Str(profile.boardId),
            "chip" to YamlVal.Str(profile.chip),
            "supported_core" to YamlVal.Str(profile.supportedCore),
            "profile_sha256" to YamlVal.Str(profile.profileSha256),
            "maturity" to YamlVal.Str(profile.maturity),
            "memory_safety_claim" to YamlVal.Str(profile.memorySafetyClaim),
            "host_os" to YamlVal.Str(toolchains.hostOs),
            "tools" to YamlVal.Map.of(
                "gcc" to YamlVal.Str(toolchains.gcc?.versionLine ?: "unavailable"),
                "clang" to YamlVal.Str(toolchains.clang?.versionLine ?: "unavailable"),
                "ld_lld" to YamlVal.Str(toolchains.ldLld?.versionLine ?: "unavailable"),
                "cmake" to YamlVal.Str(toolchains.cmake?.versionLine ?: "unavailable"),
                "arm_none_eabi_gcc" to YamlVal.Str(toolchains.armNoneEabiGcc?.versionLine ?: "unavailable"),
                "pico_sdk_detected" to YamlVal.Bool(toolchains.picoSdkPath != null),
            ),
            "verification_tiers" to YamlVal.Map.of(
                tier1Key to YamlVal.Str(if (tier1Executed) "verified" else "unavailable"),
                "tier2_pico_sdk_link" to YamlVal.Str("${tier2.status} (${tier2.reason})"),
                hwKey to YamlVal.Str("pending_hardware"),
            ),
        )
        return Yaml12Writer.emit(root)
    }

    private fun buildReportYaml(
        emitted: EmittedC11Unit,
        toolchains: DiscoveredToolchains,
        tier1: Tier1BuildEvidence?,
        tier2: Tier2BuildStatus,
        profile: BoardTargetDefinition,
    ): String {
        fun elfMap(a: ThumbV6mElfAnalysis): YamlVal.Map = YamlVal.Map.of(
            "text_bytes" to YamlVal.Num(a.textBytes),
            "rodata_bytes" to YamlVal.Num(a.rodataBytes),
            "data_bytes" to YamlVal.Num(a.dataBytes),
            "bss_bytes" to YamlVal.Num(a.bssBytes),
            "pt_load_file_bytes" to YamlVal.Num(a.ptLoadFileBytes),
            "pt_load_mem_bytes" to YamlVal.Num(a.ptLoadMemBytes),
            "total_loadable_bytes" to YamlVal.Num(a.totalLoadableBytes),
            "defined_symbol_count" to YamlVal.Num(a.definedSymbols.size.toLong()),
            "undefined_symbol_count" to YamlVal.Num(a.undefinedSymbols.size.toLong()),
            "stack_frames" to YamlVal.Seq(
                a.stackFrames.map { sf ->
                    YamlVal.Map.of(
                        "function" to YamlVal.Str(sf.functionName),
                        "stack_bytes" to YamlVal.Num(sf.stackBytes),
                    )
                }
            ),
        )

        val tier1Node: YamlVal = if (tier1 != null) {
            val m = LinkedHashMap<String, YamlVal>()
            m["status"] = YamlVal.Str("verified")
            m["target_triple"] = YamlVal.Str(profile.targetTriple)
            m["cpu"] = YamlVal.Str(profile.cpu)
            m["clang_version"] = YamlVal.Str(toolchains.clang?.versionLine ?: "unknown")
            m["lld_version"] = YamlVal.Str(toolchains.ldLld?.versionLine ?: "unknown")
            m["kotl_object"] = elfMap(tier1.kotlObjectAnalysis)
            m["kotl_elf"] = elfMap(tier1.kotlElfAnalysis)
            m["kotl_forbidden_symbols"] = YamlVal.Seq(tier1.kotlForbiddenSymbols.map { YamlVal.Str(it) })
            if (tier1.baselineElfAnalysis != null && tier1.baselineObjectAnalysis != null) {
                m["baseline_c_object"] = elfMap(tier1.baselineObjectAnalysis)
                m["baseline_c_elf"] = elfMap(tier1.baselineElfAnalysis)
                m["kotl_minus_baseline_text_bytes"] = YamlVal.Num(tier1.kotlElfAnalysis.textBytes - tier1.baselineElfAnalysis.textBytes)
                m["kotl_minus_baseline_loadable_bytes"] = YamlVal.Num(tier1.kotlElfAnalysis.totalLoadableBytes - tier1.baselineElfAnalysis.totalLoadableBytes)
            }
            YamlVal.Map(m)
        } else {
            YamlVal.Map.of("status" to YamlVal.Str("unavailable"))
        }

        val tier1ReportKey = when {
            profile.elfMachine == ThumbV6mElfAnalyzer.EM_RISCV -> "tier1_riscv32_elf"
            profile.chip.equals("RP2350", ignoreCase = true) -> "tier1_thumbv8m_elf"
            else -> "tier1_thumbv6m_elf"
        }
        val hwReportKey = "hardware_${profile.chip.lowercase()}_trace"
        val root = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-pico-firmware-report"),
            "board_id" to YamlVal.Str(profile.boardId),
            "chip" to YamlVal.Str(profile.chip),
            "supported_core" to YamlVal.Str(profile.supportedCore),
            "profile_sha256" to YamlVal.Str(profile.profileSha256),
            "maturity" to YamlVal.Str(profile.maturity),
            "memory_safety_claim" to YamlVal.Str(profile.memorySafetyClaim),
            "no_float" to YamlVal.Bool(profile.noFloat),
            "entry_c_symbol" to YamlVal.Str(emitted.entryCSymbol),
            tier1ReportKey to tier1Node,
            "tier2_pico_sdk_link" to YamlVal.Map.of(
                "status" to YamlVal.Str(tier2.status),
                "reason" to YamlVal.Str(tier2.reason),
            ),
            hwReportKey to YamlVal.Str("pending_hardware"),
        )
        return Yaml12Writer.emit(root)
    }

    private fun generatePicoRuntimeC(
        emitted: EmittedC11Unit,
        compilerFlagsFingerprint: String,
        profile: BoardTargetDefinition,
    ): String {
        val callMain = when (emitted.entryReturnType) {
            com.sunnychung.lib.multiplatform.kotlite.compiler.IrType.UNIT,
            com.sunnychung.lib.multiplatform.kotlite.compiler.IrType.VOID,
            -> "    ${emitted.entryCSymbol}();\n"
            else -> "    (void)${emitted.entryCSymbol}();\n"
        }
        val isRp2350 = profile.chip.equals("RP2350", ignoreCase = true)
        val isRiscv = profile.elfMachine == ThumbV6mElfAnalyzer.EM_RISCV
        val idleAsm = if (isRiscv) "__asm volatile(\"nop\");" else "__asm volatile(\"wfi\");"
        // C3: RP2350 Datasheet §3.1.11 shifted SIO lower-bank GPIO registers for GPIO_HI_*!
        val sioGpioInAddr = "0xD0000004u"
        val sioGpioOutSetAddr = if (isRp2350) "0xD0000018u" else "0xD0000014u"
        val sioGpioOutClrAddr = if (isRp2350) "0xD0000020u" else "0xD0000018u"
        val sioGpioOeSetAddr = if (isRp2350) "0xD0000038u" else "0xD0000024u"
        val sioGpioOeClrAddr = if (isRp2350) "0xD0000040u" else "0xD0000028u"
        val timerRawlAddr = if (isRp2350) "0x400B0028u" else "0x40054028u"
        val adcCsAddr = if (isRp2350) "0x400A0000u" else "0x4004C000u"
        val adcResultAddr = if (isRp2350) "0x400A0004u" else "0x4004C004u"
        val wdtCtrlAddr = if (isRp2350) "0x400D8000u" else "0x40058000u"
        val wdtLoadAddr = if (isRp2350) "0x400D8004u" else "0x40058004u"
        // M2: RP2040-E1 decrements watchdog by 2 ticks/us (2000u/ms); RP2350 fixed E1 (1000u/ms).
        val wdtTicksPerMs = if (isRp2350) "1000u" else "2000u"
        val uartDrAddr = if (isRp2350) "0x40070000u" else "0x40034000u"
        val uartFrAddr = if (isRp2350) "0x40070018u" else "0x40034018u"
        val vectorSymName = if (isRp2350) "kotl_rp2350_vectors" else "kotl_rp2040_vectors"
        val vectorBlock = if (isRiscv) {
            "/* RISC-V Hazard3 entry starts at _start directly (no ARM Cortex-M .isr_vector table). */\n"
        } else {
            """__attribute__((section(".isr_vector"), used))
const uint32_t ${vectorSymName}[2] = {
    (uint32_t)(uintptr_t)&__stack_top,
    (uint32_t)(uintptr_t)&_start
};
"""
        }
        return """/* ${profile.chip} (${profile.boardName}) board runtime bridge for Kotl (Pico SDK & Tier 1 freestanding). */
#include <stdint.h>
#include <stdbool.h>
#include "${emitted.headerFileName}"

#ifdef KOTL_PICO_SDK
#include <stdio.h>
#include "pico/stdlib.h"
#include "hardware/gpio.h"
#include "hardware/adc.h"
#include "hardware/watchdog.h"

static bool g_adc_initialized = false;

_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {
    (void)file_id;
    (void)line;
    (void)code;
    for (;;) {
        $idleAsm
    }
}

void kotl_board_gpio_init(int32_t pin, bool output) {
    if (pin < 0 || pin >= 30) { return; }
    gpio_init((uint)pin);
    gpio_set_dir((uint)pin, output ? GPIO_OUT : GPIO_IN);
}

void kotl_board_gpio_set(int32_t pin, bool high) {
    if (pin < 0 || pin >= 30) { return; }
    gpio_put((uint)pin, high);
}

bool kotl_board_gpio_get(int32_t pin) {
    if (pin < 0 || pin >= 30) { return false; }
    return gpio_get((uint)pin);
}

int32_t kotl_board_adc_read(int32_t channel) {
    if (channel < 0 || channel >= 5) { return 0; }
    if (!g_adc_initialized) {
        adc_init();
        g_adc_initialized = true;
    }
    if (channel < 4) {
        adc_gpio_init((uint)(26 + channel));
    }
    adc_select_input((uint)channel);
    return (int32_t)adc_read();
}

int32_t kotl_board_read_adc(void) {
    return kotl_board_adc_read(0);
}

static bool g_led_initialized = false;
void kotl_board_write_led(bool on) {
    if (!g_led_initialized) {
        gpio_init(25u);
        gpio_set_dir(25u, GPIO_OUT);
        g_led_initialized = true;
    }
    gpio_put(25u, on);
}

#ifdef KOTL_HAS_STR_VIEW
void kotl_board_write_log(kotl_str_view_t msg) {
    if (msg.byte_len > 0 && msg.data != NULL) {
        (void)fwrite(msg.data, 1u, (size_t)msg.byte_len, stdout);
    }
    (void)putchar('\n');
}
#endif

void kotl_board_sleep_ms(int32_t ms) {
    if (ms > 0) {
        sleep_ms((uint32_t)ms);
    }
}

int32_t kotl_board_ticks_ms(void) {
    return (int32_t)to_ms_since_boot(get_absolute_time());
}

void kotl_board_watchdog_enable(int32_t timeout_ms) {
    if (timeout_ms <= 0 || timeout_ms > 8388) { kotl_fault(0u, 0u, 5u); }
    watchdog_enable((uint32_t)timeout_ms, true);
}

void kotl_board_watchdog_feed(void) {
    watchdog_update();
}

int main(void) {
    kotl_init_globals();
$callMain    return 0;
}

#else
/*
 * Tier 1 link/codegen-only freestanding ${profile.cpu} ${profile.chip} stub runtime.
 * NOTE: This stub intentionally omits Pico SDK `.boot2` flash stage2 and IO_BANK0 pad muxing;
 * it is strictly for Tier 1 codegen, section/size auditing, and `ld.lld --gc-sections`
 * verification. Physical ${profile.chip} firmware MUST build via Tier 2 (`-DKOTL_PICO_SDK=1`).
 */
#define RP2040_SIO_GPIO_IN       (*(volatile uint32_t *)$sioGpioInAddr)
#define RP2040_SIO_GPIO_OUT_SET  (*(volatile uint32_t *)$sioGpioOutSetAddr)
#define RP2040_SIO_GPIO_OUT_CLR  (*(volatile uint32_t *)$sioGpioOutClrAddr)
#define RP2040_SIO_GPIO_OE_SET   (*(volatile uint32_t *)$sioGpioOeSetAddr)
#define RP2040_SIO_GPIO_OE_CLR   (*(volatile uint32_t *)$sioGpioOeClrAddr)
#define RP2040_TIMER_TIMERAWL    (*(volatile uint32_t *)$timerRawlAddr)
#define RP2040_ADC_CS            (*(volatile uint32_t *)$adcCsAddr)
#define RP2040_ADC_RESULT        (*(volatile uint32_t *)$adcResultAddr)
#define RP2040_WATCHDOG_CTRL     (*(volatile uint32_t *)$wdtCtrlAddr)
#define RP2040_WATCHDOG_LOAD     (*(volatile uint32_t *)$wdtLoadAddr)

extern uint32_t __stack_top;
extern uint32_t __data_load_start;
extern uint32_t __data_start;
extern uint32_t __data_end;
extern uint32_t __bss_start;
extern uint32_t __bss_end;

void _start(void);
void kotl_board_gpio_init(int32_t pin, bool output);
void kotl_board_gpio_set(int32_t pin, bool high);
bool kotl_board_gpio_get(int32_t pin);
int32_t kotl_board_adc_read(int32_t channel);
int32_t kotl_board_read_adc(void);
void kotl_board_write_led(bool on);
#ifdef KOTL_HAS_STR_VIEW
void kotl_board_write_log(kotl_str_view_t msg);
#endif
void kotl_board_sleep_ms(int32_t ms);
int32_t kotl_board_ticks_ms(void);
void kotl_board_watchdog_enable(int32_t timeout_ms);
void kotl_board_watchdog_feed(void);

$vectorBlock
_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {
    (void)file_id;
    (void)line;
    (void)code;
    for (;;) {
        $idleAsm
    }
}

void kotl_board_gpio_init(int32_t pin, bool output) {
    if (pin < 0 || pin >= 30) { return; }
    uint32_t mask = 1u << (uint32_t)pin;
    if (output) {
        RP2040_SIO_GPIO_OE_SET = mask;
    } else {
        RP2040_SIO_GPIO_OE_CLR = mask;
    }
}

void kotl_board_gpio_set(int32_t pin, bool high) {
    if (pin < 0 || pin >= 30) { return; }
    uint32_t mask = 1u << (uint32_t)pin;
    if (high) {
        RP2040_SIO_GPIO_OUT_SET = mask;
    } else {
        RP2040_SIO_GPIO_OUT_CLR = mask;
    }
}

bool kotl_board_gpio_get(int32_t pin) {
    if (pin < 0 || pin >= 30) { return false; }
    return (RP2040_SIO_GPIO_IN & (1u << (uint32_t)pin)) != 0u;
}

int32_t kotl_board_adc_read(int32_t channel) {
    if (channel < 0 || channel >= 5) { return 0; }
    RP2040_ADC_CS = (1u) | (((uint32_t)channel & 7u) << 12u) | (1u << 2u);
    while ((RP2040_ADC_CS & (1u << 8u)) == 0u) {
    }
    return (int32_t)(RP2040_ADC_RESULT & 0xFFFu);
}

int32_t kotl_board_read_adc(void) {
    RP2040_ADC_CS = (1u) | (1u << 2u);
    while ((RP2040_ADC_CS & (1u << 8u)) == 0u) {
    }
    return (int32_t)(RP2040_ADC_RESULT & 0xFFFu);
}

void kotl_board_write_led(bool on) {
    const uint32_t mask = 1u << 25u;
    RP2040_SIO_GPIO_OE_SET = mask;
    if (on) {
        RP2040_SIO_GPIO_OUT_SET = mask;
    } else {
        RP2040_SIO_GPIO_OUT_CLR = mask;
    }
}

#ifdef KOTL_HAS_STR_VIEW
#define RP2040_UART0_DR (*(volatile uint32_t *)$uartDrAddr)
#define RP2040_UART0_FR (*(volatile uint32_t *)$uartFrAddr)
void kotl_board_write_log(kotl_str_view_t msg) {
    for (int32_t i = 0; i < msg.byte_len; ++i) {
        while ((RP2040_UART0_FR & (1u << 5u)) != 0u) {
        }
        RP2040_UART0_DR = (uint32_t)msg.data[i];
    }
}
#endif

void kotl_board_sleep_ms(int32_t ms) {
    if (ms <= 0) { return; }
    int32_t rem = ms;
    while (rem > 0) {
        int32_t chunk = rem > 1000 ? 1000 : rem;
        uint32_t start = RP2040_TIMER_TIMERAWL;
        uint32_t wait_us = (uint32_t)chunk * 1000u;
        while ((uint32_t)(RP2040_TIMER_TIMERAWL - start) < wait_us) {
        }
        rem -= chunk;
    }
}

/* Tier 1 codegen stub: approximate ms counter (Tier 2 uses exact `to_ms_since_boot`). */
int32_t kotl_board_ticks_ms(void) {
    return (int32_t)(RP2040_TIMER_TIMERAWL >> 10u);
}

static uint32_t g_wdt_reload_ticks = 0u;

void kotl_board_watchdog_enable(int32_t timeout_ms) {
    if (timeout_ms <= 0 || timeout_ms > 8388) { kotl_fault(0u, 0u, 5u); }
    g_wdt_reload_ticks = (uint32_t)timeout_ms * $wdtTicksPerMs;
    RP2040_WATCHDOG_LOAD = g_wdt_reload_ticks;
    RP2040_WATCHDOG_CTRL |= (1u << 30u);
}

void kotl_board_watchdog_feed(void) {
    if (g_wdt_reload_ticks != 0u) {
        RP2040_WATCHDOG_LOAD = g_wdt_reload_ticks;
    }
}

void _start(void) {
    uint32_t *src = &__data_load_start;
    uint32_t *dst = &__data_start;
    while (dst < &__data_end) {
        *dst++ = *src++;
    }
    uint32_t *bss = &__bss_start;
    while (bss < &__bss_end) {
        *bss++ = 0u;
    }
    kotl_init_globals();
$callMain    for (;;) {
        $idleAsm
    }
}

#if defined(__ELF__)
__asm__(
    ".pushsection .note.kotl.build,\"\",%progbits\n"
    ".ascii \"ir=${emitted.irFingerprintSha256};flags=${compilerFlagsFingerprint};c=${emitted.cSourceSha256};profile=${profile.profileSha256};contracts=${StorageFingerprints.contractsFingerprint(profile.storageContracts)}\\0\"\n"
    ".popsection\n"
);
#endif
#endif
"""
    }

    private fun generateCMakeLists(includeBaseline: Boolean, profile: BoardTargetDefinition): String {
        val baselineBlock = if (includeBaseline) {
            """
add_executable(baseline_c_blink
    kotl_pico_runtime.c
    baseline_blink.c
)
target_compile_definitions(baseline_c_blink PRIVATE KOTL_PICO_SDK=1)
target_compile_options(baseline_c_blink PRIVATE -Os -ffunction-sections -fdata-sections -Wall -Wextra)
set_source_files_properties(baseline_blink.c PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror")
target_link_options(baseline_c_blink PRIVATE -Wl,--gc-sections)
target_link_libraries(baseline_c_blink pico_stdlib hardware_adc hardware_watchdog)
pico_add_extra_outputs(baseline_c_blink)
"""
        } else ""

        val platformBlock = when {
            profile.chip.equals("RP2350", ignoreCase = true) && profile.elfMachine == ThumbV6mElfAnalyzer.EM_RISCV ->
                "set(PICO_PLATFORM rp2350-riscv)\nset(PICO_BOARD pico2)\n\n"
            profile.chip.equals("RP2350", ignoreCase = true) ->
                "set(PICO_PLATFORM rp2350-arm-s)\nset(PICO_BOARD pico2)\n\n"
            else ->
                "set(PICO_PLATFORM rp2040)\nset(PICO_BOARD pico)\n\n"
        }

        return """cmake_minimum_required(VERSION 3.13)

${platformBlock}include(pico_sdk_import.cmake)

project(kotl_${profile.boardId.replace('-', '_')}_firmware C CXX ASM)
set(CMAKE_C_STANDARD 11)

pico_sdk_init()

add_executable(kotl_app
    kotl_pico_runtime.c
    kotl_app.c
)
target_compile_definitions(kotl_app PRIVATE KOTL_PICO_SDK=1)
target_compile_options(kotl_app PRIVATE -Os -ffunction-sections -fdata-sections -Wall -Wextra)
set_source_files_properties(kotl_app.c PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror")
target_link_options(kotl_app PRIVATE -Wl,--gc-sections)
target_link_libraries(kotl_app pico_stdlib hardware_adc hardware_watchdog)
pico_add_extra_outputs(kotl_app)
$baselineBlock"""
    }

    private fun writePicoSdkImport(dest: Path, picoSdkPath: Path?, profile: BoardTargetDefinition) {
        val upstream = picoSdkPath?.resolve("external")?.resolve("pico_sdk_import.cmake")
        if (upstream != null && Files.isRegularFile(upstream)) {
            val content = String(Files.readAllBytes(upstream), StandardCharsets.UTF_8).replace("\r\n", "\n")
            writeUtf8(dest, content)
            return
        }
        val fallback = """# Standard Pico SDK ${profile.sdkVersion} CMake import shim (${profile.chip})
if (DEFINED ENV{PICO_SDK_PATH} AND (NOT PICO_SDK_PATH))
    set(PICO_SDK_PATH ${'$'}ENV{PICO_SDK_PATH})
endif ()
if (NOT PICO_SDK_PATH)
    message(FATAL_ERROR "PICO_SDK_PATH is not set; point it to Pico SDK ${profile.sdkVersion}")
endif ()
include(${'$'}{PICO_SDK_PATH}/pico_sdk_init.cmake)
"""
        writeUtf8(dest, fallback)
    }

    private fun writeUtf8(path: Path, text: String) {
        Files.write(path, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun generateTier1LinkerScript(profile: BoardTargetDefinition): String {
        val flashOriginHex = "0x" + profile.flashOrigin.toString(16)
        val sramOriginHex = "0x" + profile.sramOrigin.toString(16)
        return """/* Minimal ${profile.chip} (${profile.boardName}) FLASH/SRAM linker script for Tier 1 ELF32 verification. */
MEMORY
{
    FLASH (rx)  : ORIGIN = $flashOriginHex, LENGTH = ${profile.flashSizeBytes}
    RAM   (rwx) : ORIGIN = $sramOriginHex, LENGTH = ${profile.sramSizeBytes}
}

ENTRY(${profile.resetEntry})

SECTIONS
{
    .text : ALIGN(4)
    {
        KEEP(*(.isr_vector))
        *(.text*)
        . = ALIGN(4);
    } > FLASH

    .rodata : ALIGN(4)
    {
        *(.rodata*)
        . = ALIGN(4);
    } > FLASH

    __data_load_start = LOADADDR(.data);

    .data : ALIGN(4)
    {
        __data_start = .;
        *(.data*)
        *(.sdata*)
        . = ALIGN(4);
        __data_end = .;
    } > RAM AT > FLASH

    .bss (NOLOAD) : ALIGN(4)
    {
        __bss_start = .;
        *(.bss*)
        *(.sbss*)
        *(COMMON)
        . = ALIGN(4);
        __bss_end = .;
    } > RAM

    __stack_top = ORIGIN(RAM) + LENGTH(RAM);

    .stack_sizes 0 :
    {
        *(.stack_sizes*)
    }

    .note.kotl.build 0 :
    {
        KEEP(*(.note.kotl.build*))
    }
}
"""
    }
}
