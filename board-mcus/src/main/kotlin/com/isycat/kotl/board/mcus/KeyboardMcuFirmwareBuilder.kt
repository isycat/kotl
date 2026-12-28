package com.isycat.kotl.board.mcus

import com.isycat.kotl.board.pico.BoardTargetDefinition
import com.isycat.kotl.board.pico.EvidenceScope
import com.isycat.kotl.board.pico.PostLinkEvidenceVerifier
import com.isycat.kotl.board.pico.PostLinkVerificationResult
import com.isycat.kotl.board.pico.ThumbV6mElfAnalysis
import com.isycat.kotl.board.pico.ThumbV6mElfAnalyzer
import com.isycat.kotl.compiler.CompiledIrResult
import com.isycat.kotl.compiler.IrType
import com.isycat.kotl.compiler.KotlCompilerPipeline
import com.isycat.kotl.compiler.LoweringConfig
import com.isycat.kotl.compiler.LoweringProfile
import com.isycat.kotl.compiler.SequenceLoweringMode
import com.isycat.kotl.compiler.embedded.C11EmitOptions
import com.isycat.kotl.compiler.embedded.C11Emitter
import com.isycat.kotl.compiler.embedded.DifferentialTester
import com.isycat.kotl.compiler.embedded.DiscoveredToolchains
import com.isycat.kotl.compiler.embedded.EmittedC11Unit
import com.isycat.kotl.compiler.embedded.StorageReportWriter
import com.isycat.kotl.compiler.embedded.ToolchainDiscovery
import com.isycat.kotl.compiler.embedded.Yaml12Writer
import com.isycat.kotl.compiler.embedded.YamlVal
import com.isycat.kotl.compiler.storage.StorageAnalyzer
import com.isycat.kotl.compiler.storage.StorageFingerprints
import com.isycat.kotl.compiler.storage.StoragePlan
import com.isycat.kotl.compiler.storage.StoragePlanValidator
import com.isycat.kotl.model.MemoryExplicitnessPolicy
import com.isycat.kotl.tooling.v1.KotlFrontendV1
import com.isycat.kotl.tooling.v1.ModuleUnit
import com.isycat.kotl.tooling.v1.SourceUnit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

data class BootloaderImageCheckResult(
    val passed: Boolean,
    val imageBytes: Int,
    val initialSp: Long?,
    val resetHandler: Long?,
    val uf2BlockCount: Int?,
    val errors: List<String>,
)

data class KeyboardMcuApplicationResult(
    val target: KeyboardMcuTarget,
    val outputDir: Path,
    val compiledIr: CompiledIrResult,
    val storagePlan: StoragePlan,
    val emittedUnit: EmittedC11Unit,
    val actualClangFlags: List<String>,
    val tier1Verified: Boolean,
    val kotlObjectPath: Path?,
    val kotlElfPath: Path?,
    val kotlMapPath: Path?,
    val rawBinaryPath: Path?,
    val uf2Path: Path?,
    val kotlObjectAnalysis: ThumbV6mElfAnalysis?,
    val kotlElfAnalysis: ThumbV6mElfAnalysis?,
    val postLinkResult: PostLinkVerificationResult?,
    val bootloaderCheck: BootloaderImageCheckResult?,
    val forbiddenSymbols: List<String>,
)

data class KeyboardMcuBuildResult(
    val target: KeyboardMcuTarget,
    val outputDir: Path,
    val compiledIr: CompiledIrResult,
    val storagePlan: StoragePlan,
    val emittedUnit: EmittedC11Unit,
    val kotlObjectPath: Path,
    val kotlElfPath: Path,
    val kotlMapPath: Path,
    val rawBinaryPath: Path,
    val uf2Path: Path?,
    val kotlObjectAnalysis: ThumbV6mElfAnalysis,
    val kotlElfAnalysis: ThumbV6mElfAnalysis,
    val baselineElfAnalysis: ThumbV6mElfAnalysis,
    val postLinkResult: PostLinkVerificationResult,
    val bootloaderCheck: BootloaderImageCheckResult,
    val forbiddenSymbols: List<String>,
    val unusedLibraryDeltaBytes: Long,
    val unusedLibraryMemDeltaBytes: Long,
) {
    val kotlMinusBaselineTextBytes: Long
        get() = kotlElfAnalysis.textBytes - baselineElfAnalysis.textBytes
    val kotlMinusBaselineLoadableBytes: Long
        get() = kotlElfAnalysis.totalLoadableBytes - baselineElfAnalysis.totalLoadableBytes
}

/**
 * Verifies raw flash images & UF2 containers against exact bootloader contracts matching
 * `dittoKEYS/samd51j18a::check_image` (SP inside SRAM & 8B aligned, odd Thumb reset vector
 * inside app bounds, total image <= `appFlashCeiling - appFlashOrigin`, valid UF2 block framing
 * & chip family ID when applicable).
 */
object BootloaderImageVerifier {
    private const val UF2_MAGIC0: Int = 0x0A324655
    private const val UF2_MAGIC1: Int = 0x9E5D5157.toInt()
    private const val UF2_MAGIC_END: Int = 0x0AB16F30
    private const val UF2_FLAG_FAMILY_ID: Int = 0x00002000

    fun extractFlatFlashImageFromElf(elfBytes: ByteArray, appFlashOrigin: Long): ByteArray {
        val buf = ByteBuffer.wrap(elfBytes).order(ByteOrder.LITTLE_ENDIAN)
        require(elfBytes.size >= 52 && elfBytes[0] == 0x7F.toByte() && elfBytes[1] == 'E'.code.toByte()) {
            "Not a valid ELF32 image"
        }
        val phoff = buf.getInt(28).toLong() and 0xFFFF_FFFFL
        val phentsize = buf.getShort(42).toInt() and 0xFFFF
        val phnum = buf.getShort(44).toInt() and 0xFFFF

        data class Seg(val paddr: Long, val offset: Int, val filesz: Int)
        val segs = mutableListOf<Seg>()
        var maxEnd = appFlashOrigin
        for (i in 0 until phnum) {
            val base = (phoff + i.toLong() * phentsize).toInt()
            val pType = buf.getInt(base)
            val pOffset = buf.getInt(base + 4)
            val pPaddr = buf.getInt(base + 12).toLong() and 0xFFFF_FFFFL
            val pFilesz = buf.getInt(base + 16)
            if (pType == 1 && pFilesz > 0) { // PT_LOAD
                require(pPaddr >= appFlashOrigin) {
                    "PT_LOAD paddr 0x${pPaddr.toString(16)} is below appFlashOrigin 0x${appFlashOrigin.toString(16)}"
                }
                segs += Seg(pPaddr, pOffset, pFilesz)
                val end = pPaddr + pFilesz.toLong()
                if (end > maxEnd) maxEnd = end
            }
        }
        val totalSize = (maxEnd - appFlashOrigin).toInt()
        val flat = ByteArray(totalSize)
        for (s in segs) {
            val destOff = (s.paddr - appFlashOrigin).toInt()
            System.arraycopy(elfBytes, s.offset, flat, destOff, s.filesz)
        }
        return flat
    }

    fun packUf2(flatImage: ByteArray, appFlashOrigin: Long, familyId: Long): ByteArray {
        val blockPayload = 256
        val numBlocks = maxOf(1, (flatImage.size + blockPayload - 1) / blockPayload)
        val out = ByteArray(numBlocks * 512)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (b in 0 until numBlocks) {
            val off = b * 512
            val srcStart = b * blockPayload
            val payloadLen = minOf(blockPayload, maxOf(0, flatImage.size - srcStart))
            bb.putInt(off + 0, UF2_MAGIC0)
            bb.putInt(off + 4, UF2_MAGIC1)
            bb.putInt(off + 8, UF2_FLAG_FAMILY_ID)
            bb.putInt(off + 12, (appFlashOrigin + srcStart.toLong()).toInt())
            bb.putInt(off + 16, payloadLen)
            bb.putInt(off + 20, b)
            bb.putInt(off + 24, numBlocks)
            bb.putInt(off + 28, familyId.toInt())
            if (payloadLen > 0) {
                System.arraycopy(flatImage, srcStart, out, off + 32, payloadLen)
            }
            bb.putInt(off + 508, UF2_MAGIC_END)
        }
        return out
    }

    fun verifyRawImage(
        flatImage: ByteArray,
        target: KeyboardMcuTarget,
        uf2Bytes: ByteArray? = null,
    ): BootloaderImageCheckResult {
        val errors = mutableListOf<String>()
        val bl = target.bootloader
        val def = target.definition
        if (flatImage.size < 16) {
            errors += "Image too small (${flatImage.size} B)"
        }
        if (flatImage.size.toLong() > bl.appMaxBytes) {
            errors += "Image size (${flatImage.size} B) exceeds app region limit (${bl.appMaxBytes} B)"
        }
        var spVal: Long? = null
        var pcVal: Long? = null
        if (bl.requiresArmVectorTableCheck && flatImage.size >= 8) {
            val bb = ByteBuffer.wrap(flatImage).order(ByteOrder.LITTLE_ENDIAN)
            val sp = bb.getInt(0).toLong() and 0xFFFF_FFFFL
            val pc = bb.getInt(4).toLong() and 0xFFFF_FFFFL
            spVal = sp
            pcVal = pc
            val ramEnd = def.sramOrigin + def.sramSizeBytes
            if (sp <= def.sramOrigin || sp > ramEnd || (sp and 7L) != 0L) {
                errors += "Invalid initial SP 0x${sp.toString(16)} (expected 8B-aligned in (0x${def.sramOrigin.toString(16)}..0x${ramEnd.toString(16)}])"
            }
            val appEnd = bl.appFlashOrigin + flatImage.size.toLong()
            if ((pc and 1L) == 0L || pc < bl.appFlashOrigin + 8L || pc >= appEnd) {
                errors += "Invalid ARM Thumb reset vector 0x${pc.toString(16)} (expected odd address in [0x${(bl.appFlashOrigin + 8L).toString(16)}..0x${appEnd.toString(16)}))"
            }
        }
        var uf2Blocks: Int? = null
        if (bl.uf2FamilyId != null) {
            if (uf2Bytes == null) {
                errors += "Target ${def.boardId} requires UF2 output (family 0x${bl.uf2FamilyId.toString(16)})"
            } else if (uf2Bytes.isEmpty() || (uf2Bytes.size % 512) != 0) {
                errors += "UF2 size ${uf2Bytes.size} is not a positive multiple of 512 bytes"
            } else {
                val count = uf2Bytes.size / 512
                uf2Blocks = count
                val bb = ByteBuffer.wrap(uf2Bytes).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until count) {
                    val off = i * 512
                    if (bb.getInt(off) != UF2_MAGIC0 || bb.getInt(off + 4) != UF2_MAGIC1 || bb.getInt(off + 508) != UF2_MAGIC_END) {
                        errors += "Corrupt UF2 magic in block $i"
                        break
                    }
                    val fam = bb.getInt(off + 28).toLong() and 0xFFFF_FFFFL
                    if (fam != bl.uf2FamilyId) {
                        errors += "UF2 block $i familyID 0x${fam.toString(16)} != expected 0x${bl.uf2FamilyId.toString(16)}"
                        break
                    }
                    val addr = bb.getInt(off + 12).toLong() and 0xFFFF_FFFFL
                    val sz = bb.getInt(off + 16).toLong() and 0xFFFF_FFFFL
                    if (addr < bl.appFlashOrigin || addr + sz > bl.appFlashCeiling) {
                        errors += "UF2 block $i address range [0x${addr.toString(16)}, +$sz) escapes app flash"
                        break
                    }
                }
            }
        }
        return BootloaderImageCheckResult(
            passed = errors.isEmpty(),
            imageBytes = flatImage.size,
            initialSp = spVal,
            resetHandler = pcVal,
            uf2BlockCount = uf2Blocks,
            errors = errors,
        )
    }
}

/**
 * Compiles canonical keyboard matrix-scan + per-key debounce + HID report + LED status firmware
 * for every Drop CTRL and dittoKEYS MCU target, verifies `WHOLE_IMAGE_STRICT` post-link evidence
 * + bootloader vector-table/UF2 geometry + 0 B unused-library delta, and compares against a
 * matched handwritten C baseline.
 */
object KeyboardMcuFirmwareBuilder {

    /** Canonical Kotl keyboard scanner/debouncer/HID/LED firmware exercising real MCU hot loops. */
    fun canonicalKeyboardAppModule(): ModuleUnit = ModuleUnit(
        moduleId = "kbd_app",
        sources = listOf(
            SourceUnit(
                path = "kbd/KeyboardMain.kt",
                code = """
                    package kbd

                    var lastScanMask = 0
                    var activeKeyCount = 0
                    var reportCount = 0

                    fun countPressedBits(mask: Int): Int {
                        var m = mask
                        var c = 0
                        for (bit in 0 until 8) {
                            if ((m and 1) != 0) {
                                c += 1
                            }
                            m = m ushr 1
                        }
                        return c
                    }

                    fun main(): Int {
                        val rowState = IntArray(11)
                        var totalEvents = 0
                        for (frame in 0 until 8) {
                            var pressed = 0
                            var firstKey = 0
                            var secondKey = 0
                            for (row in 0 until 11) {
                                val raw = matrixScanRow(row)
                                val prev = rowState[row]
                                val stable = raw and prev
                                rowState[row] = raw
                                pressed += countPressedBits(stable)
                                if (stable != 0) {
                                    val code = (row shl 3) + 4
                                    if (firstKey == 0) {
                                        firstKey = code
                                    } else if (secondKey == 0) {
                                        secondKey = code
                                    }
                                }
                            }
                            lastScanMask = rowState[0]
                            activeKeyCount = pressed
                            if (hidSendReport(0, firstKey, secondKey)) {
                                reportCount += 1
                            }
                            ledSetRgb(0, if (pressed > 0) 188 else 0, 177, 241)
                            watchdogFeed()
                            sleepUs(1000)
                            totalEvents += pressed
                        }
                        traceEvent(1, reportCount)
                        traceEvent(2, totalEvents)
                        return reportCount
                    }
                """.trimIndent() + "\n",
            ),
        ),
    )

    fun unusedKeyboardLibraryModule(): ModuleUnit = ModuleUnit(
        moduleId = "unused_kbd_dsp_lib",
        sources = listOf(
            SourceUnit(
                path = "unused/ExtraAnimations.kt",
                code = """
                    package unused

                    val UNUSED_GAMMA: Int = 220

                    fun unusedRainbowPixel(x: Int, y: Int): Int = ((x * 17) xor (y * 31)) + UNUSED_GAMMA

                    fun unusedFloatGamma(v: Double): Double = v * 2.2
                """.trimIndent() + "\n",
            ),
        ),
    )

    const val MATCHED_BASELINE_KEYBOARD_C: String = """/* Matched handwritten C baseline for Drop CTRL / dittoKEYS keyboard matrix scan comparison. */
#include <stdint.h>
#include <stdbool.h>
#include "kotl_app.h"

static __attribute__((unused)) int32_t g_last_scan_mask = 0;
static __attribute__((unused)) int32_t g_active_key_count = 0;
static int32_t g_report_count = 0;

void kotl_init_globals(void) {
    g_last_scan_mask = 0;
    g_active_key_count = 0;
    g_report_count = 0;
}

static int32_t count_pressed_bits(int32_t mask) {
    uint32_t m = (uint32_t)mask;
    int32_t c = 0;
    for (int32_t bit = 0; bit < 8; ++bit) {
        if ((m & 1u) != 0u) {
            c = (int32_t)((uint32_t)c + 1u);
        }
        m >>= 1u;
    }
    return c;
}

int32_t kotl_main(void) {
    int32_t row_state[11];
    for (int32_t z = 0; z < 11; ++z) {
        row_state[z] = 0;
    }
    int32_t total_events = 0;
    for (int32_t frame = 0; frame < 8; ++frame) {
        int32_t pressed = 0;
        int32_t first_key = 0;
        int32_t second_key = 0;
        for (int32_t row = 0; row < 11; ++row) {
            int32_t raw = kotl_kbd_matrix_scan_row(row);
            int32_t prev = row_state[row];
            int32_t stable = raw & prev;
            row_state[row] = raw;
            pressed = (int32_t)((uint32_t)pressed + (uint32_t)count_pressed_bits(stable));
            if (stable != 0) {
                int32_t code = (int32_t)(((uint32_t)row << 3u) + 4u);
                if (first_key == 0) {
                    first_key = code;
                } else if (second_key == 0) {
                    second_key = code;
                }
            }
        }
        g_last_scan_mask = row_state[0];
        g_active_key_count = pressed;
        if (kotl_kbd_hid_send_report(0, first_key, second_key)) {
            g_report_count = (int32_t)((uint32_t)g_report_count + 1u);
        }
        kotl_kbd_led_set_rgb(0, pressed > 0 ? 188 : 0, 177, 241);
        kotl_kbd_watchdog_feed();
        kotl_kbd_sleep_us(1000);
        total_events = (int32_t)((uint32_t)total_events + (uint32_t)pressed);
    }
    kotl_kbd_trace_event(1, g_report_count);
    kotl_kbd_trace_event(2, total_events);
    return g_report_count;
}
"""

    /**
     * Compiles, storage-verifies, and (when Clang + ld.lld are available) cross-links and post-link +
     * bootloader-verifies an arbitrary Kotl application [modules] for [target].
     *
     * Used directly by `:kotl-gradle-plugin` tasks (`buildKotlDropCtrlV1`, `buildKotlDropCtrlV2`,
     * `buildKotlGmmkProRev1`, `buildKotlGmmkProRev2`, `buildKotlAk820Pro`, `buildKotlAk820ProRadio`).
     */
    fun buildApplication(
        target: KeyboardMcuTarget,
        outputDir: Path,
        modules: List<ModuleUnit>,
        entryFunctionName: String = "main",
        memoryExplicitness: MemoryExplicitnessPolicy = MemoryExplicitnessPolicy.DEFAULT,
        evidenceScope: EvidenceScope = EvidenceScope.WHOLE_IMAGE_STRICT,
        excludedExternalComponents: List<String> = emptyList(),
        excludedExternalSymbolPrefixes: Set<String> = emptySet(),
        requireTier1PostLink: Boolean = true,
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
    ): KeyboardMcuApplicationResult {
        Files.createDirectories(outputDir)
        val def = target.definition
        val clangFlags = def.clangFlags
        // Validate post-link policy invariants up front (fail closed even when requireTier1PostLink = false)
        val postLinkPolicy = def.toPostLinkPolicy(
            evidenceScope = evidenceScope,
            excludedExternalComponents = excludedExternalComponents,
            excludedExternalSymbolPrefixes = excludedExternalSymbolPrefixes,
        )

        fun purgeUnverifiedArtifacts() {
            listOf(
                "kotl_app.elf",
                "kotl_app.o",
                "kotl_app_rt.o",
                "kotl_app.map",
                "${def.boardId}.bin",
                "${def.boardId}.uf2",
            ).forEach { Files.deleteIfExists(outputDir.resolve(it)) }
        }

        val checkEnv = DifferentialTester.createCheckEnvironment(
            intrinsics = def.allowedIntrinsics,
            memoryExplicitness = memoryExplicitness,
        )
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = !def.noFloat,
                intrinsics = def.allowedIntrinsics,
                entryFunctionName = entryFunctionName,
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
                sequenceLoweringMode = SequenceLoweringMode.FUSED,
                maxStaticArrayLength = def.maxStaticArrayLength,
                memoryExplicitness = memoryExplicitness,
            ),
        )
        val budgets = def.toStorageBudgetConfig(clangFlags).copy(memoryExplicitness = memoryExplicitness)
        val storageRes = StorageAnalyzer.analyze(
            module = compiled.module,
            budgets = budgets,
            contracts = def.storageContracts,
            compilerFlags = clangFlags,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        )
        writeUtf8(outputDir.resolve("storage-report.yaml"), StorageReportWriter.emitYamlReport(storageRes))
        val plan = storageRes.requirePassed()
        StoragePlanValidator.validate(
            module = compiled.module,
            plan = plan,
            budgets = budgets,
            contracts = def.storageContracts,
            compilerFlags = clangFlags,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        ).requireValid()

        val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = "kotl_app"))
        val appCPath = outputDir.resolve(emitted.cFileName)
        val appHPath = outputDir.resolve(emitted.headerFileName)
        val runtimeCPath = outputDir.resolve("kotl_kbd_runtime.c")
        val linkerScriptPath = outputDir.resolve("${def.boardId}.ld")

        writeUtf8(appCPath, emitted.cSource)
        writeUtf8(appHPath, emitted.headerSource)
        writeUtf8(
            runtimeCPath,
            generateRuntimeC(
                emitted = emitted,
                target = target,
                flagsFingerprint = StorageFingerprints.compilerFlagsFingerprint(clangFlags),
                contractsFingerprint = StorageFingerprints.contractsFingerprint(def.storageContracts),
            ),
        )
        writeUtf8(linkerScriptPath, generateLinkerScript(def))

        val canRunTier1 = toolchains.hasThumbV6mTier1
        if (!canRunTier1) {
            require(!requireTier1PostLink) {
                "Clang + ld.lld required for ${def.boardId} Tier 1 bare-metal post-link verification"
            }
            return KeyboardMcuApplicationResult(
                target = target,
                outputDir = outputDir,
                compiledIr = compiled,
                storagePlan = plan,
                emittedUnit = emitted,
                actualClangFlags = clangFlags,
                tier1Verified = false,
                kotlObjectPath = null,
                kotlElfPath = null,
                kotlMapPath = null,
                rawBinaryPath = null,
                uf2Path = null,
                kotlObjectAnalysis = null,
                kotlElfAnalysis = null,
                postLinkResult = null,
                bootloaderCheck = null,
                forbiddenSymbols = emptyList(),
            )
        }

        return try {
            val (kotlObj, kotlElf, kotlMap) = compileAndLink(
                workDir = outputDir,
                runtimeC = runtimeCPath,
                appC = appCPath,
                linkerScript = linkerScriptPath,
                outPrefix = "kotl_app",
                toolchains = toolchains,
                clangFlags = clangFlags,
                profile = def,
            )

            val kotlObjAnalysis = ThumbV6mElfAnalyzer.analyze(kotlObj, expectedMachine = def.elfMachine)
            val kotlElfAnalysis = ThumbV6mElfAnalyzer.analyze(kotlElf, expectedMachine = def.elfMachine)
            val forbiddenPrefixes = if (def.noFloat) def.forbiddenNoFloatPrefixes else emptyList()
            val forbidden = (
                kotlObjAnalysis.findForbiddenSymbols(def.forbiddenHeapSymbols, forbiddenPrefixes) +
                    kotlElfAnalysis.findForbiddenSymbols(def.forbiddenHeapSymbols, forbiddenPrefixes)
                ).distinct().sorted()

            val postLink = PostLinkEvidenceVerifier.verify(
                module = compiled.module,
                emittedUnit = emitted,
                plan = plan,
                elfPath = kotlElf,
                mapPath = kotlMap,
                actualCompilerFlags = clangFlags,
                budgets = budgets,
                contracts = def.storageContracts,
                policy = postLinkPolicy,
                siteReports = storageRes.siteReports,
                callerSlotFunctions = compiled.module.callerSlotFunctionIds,
                kotlObjectAnalysis = kotlObjAnalysis,
            )
            writeUtf8(outputDir.resolve("post-link-report.yaml"), postLink.yamlReport)
            postLink.requireVerified()
            check(forbidden.isEmpty()) {
                "Forbidden symbols found in ${def.boardId} ELF: ${forbidden.joinToString(", ")}"
            }

            // Verify raw flash & UF2 bootloader contract BEFORE persisting .bin/.uf2 to disk!
            val elfBytes = Files.readAllBytes(kotlElf)
            val rawFlat = BootloaderImageVerifier.extractFlatFlashImageFromElf(elfBytes, target.bootloader.appFlashOrigin)
            val uf2Bytes = target.bootloader.uf2FamilyId?.let { fam ->
                BootloaderImageVerifier.packUf2(rawFlat, target.bootloader.appFlashOrigin, fam)
            }
            val blCheck = BootloaderImageVerifier.verifyRawImage(rawFlat, target, uf2Bytes)
            check(blCheck.passed) {
                "Bootloader image verification failed for ${def.boardId}: ${blCheck.errors.joinToString("; ")}"
            }
            val rawBinPath = outputDir.resolve("${def.boardId}.bin")
            Files.write(rawBinPath, rawFlat)
            val uf2Path = uf2Bytes?.let { bytes ->
                outputDir.resolve("${def.boardId}.uf2").also { Files.write(it, bytes) }
            }

            KeyboardMcuApplicationResult(
                target = target,
                outputDir = outputDir,
                compiledIr = compiled,
                storagePlan = plan,
                emittedUnit = emitted,
                actualClangFlags = clangFlags,
                tier1Verified = true,
                kotlObjectPath = kotlObj,
                kotlElfPath = kotlElf,
                kotlMapPath = kotlMap,
                rawBinaryPath = rawBinPath,
                uf2Path = uf2Path,
                kotlObjectAnalysis = kotlObjAnalysis,
                kotlElfAnalysis = kotlElfAnalysis,
                postLinkResult = postLink,
                bootloaderCheck = blCheck,
                forbiddenSymbols = forbidden,
            )
        } catch (t: Throwable) {
            purgeUnverifiedArtifacts()
            throw t
        }
    }

    fun buildAndVerify(
        target: KeyboardMcuTarget,
        outputDir: Path,
        modules: List<ModuleUnit> = listOf(canonicalKeyboardAppModule()),
        unusedLib: ModuleUnit = unusedKeyboardLibraryModule(),
        toolchains: DiscoveredToolchains = ToolchainDiscovery.discover(),
    ): KeyboardMcuBuildResult {
        require(toolchains.hasThumbV6mTier1) {
            "Clang + ld.lld required for ${target.definition.boardId} Tier 1 bare-metal build"
        }
        Files.createDirectories(outputDir)
        val def = target.definition
        val clangFlags = def.clangFlags

        val checkEnv = DifferentialTester.createCheckEnvironment(def.allowedIntrinsics)
        val graph = KotlFrontendV1.exportModuleGraph(modules, checkEnv)
        val compiled = KotlCompilerPipeline.compile(
            graph = graph,
            config = LoweringConfig(
                allowFloatingPoint = !def.noFloat,
                intrinsics = def.allowedIntrinsics,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
                sequenceLoweringMode = SequenceLoweringMode.FUSED,
                maxStaticArrayLength = def.maxStaticArrayLength,
            ),
        )
        val budgets = def.toStorageBudgetConfig(clangFlags)
        val plan = StorageAnalyzer.analyze(
            module = compiled.module,
            budgets = budgets,
            contracts = def.storageContracts,
            compilerFlags = clangFlags,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        ).requirePassed()
        StoragePlanValidator.validate(
            module = compiled.module,
            plan = plan,
            budgets = budgets,
            contracts = def.storageContracts,
            compilerFlags = clangFlags,
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
        ).requireValid()

        val emitted = C11Emitter.emit(compiled, C11EmitOptions(unitName = "kotl_app"))
        val appCPath = outputDir.resolve(emitted.cFileName)
        val appHPath = outputDir.resolve(emitted.headerFileName)
        val runtimeCPath = outputDir.resolve("kotl_kbd_runtime.c")
        val baselineCPath = outputDir.resolve("baseline_kbd.c")
        val linkerScriptPath = outputDir.resolve("${def.boardId}.ld")

        writeUtf8(appCPath, emitted.cSource)
        writeUtf8(appHPath, emitted.headerSource)
        writeUtf8(baselineCPath, MATCHED_BASELINE_KEYBOARD_C)
        writeUtf8(
            runtimeCPath,
            generateRuntimeC(
                emitted = emitted,
                target = target,
                flagsFingerprint = StorageFingerprints.compilerFlagsFingerprint(clangFlags),
                contractsFingerprint = StorageFingerprints.contractsFingerprint(def.storageContracts),
            ),
        )
        writeUtf8(linkerScriptPath, generateLinkerScript(def))

        val (kotlObj, kotlElf, kotlMap) = compileAndLink(
            workDir = outputDir,
            runtimeC = runtimeCPath,
            appC = appCPath,
            linkerScript = linkerScriptPath,
            outPrefix = "kotl_app",
            toolchains = toolchains,
            clangFlags = clangFlags,
            profile = def,
        )
        val (_, baseElf, _) = compileAndLink(
            workDir = outputDir,
            runtimeC = runtimeCPath,
            appC = baselineCPath,
            linkerScript = linkerScriptPath,
            outPrefix = "baseline_kbd",
            toolchains = toolchains,
            clangFlags = clangFlags,
            profile = def,
        )

        val kotlObjAnalysis = ThumbV6mElfAnalyzer.analyze(kotlObj, expectedMachine = def.elfMachine)
        val kotlElfAnalysis = ThumbV6mElfAnalyzer.analyze(kotlElf, expectedMachine = def.elfMachine)
        val baseElfAnalysis = ThumbV6mElfAnalyzer.analyze(baseElf, expectedMachine = def.elfMachine)

        val forbiddenPrefixes = if (def.noFloat) def.forbiddenNoFloatPrefixes else emptyList()
        val forbidden = (
            kotlObjAnalysis.findForbiddenSymbols(def.forbiddenHeapSymbols, forbiddenPrefixes) +
                kotlElfAnalysis.findForbiddenSymbols(def.forbiddenHeapSymbols, forbiddenPrefixes)
            ).distinct().sorted()

        val postLink = PostLinkEvidenceVerifier.verify(
            module = compiled.module,
            emittedUnit = emitted,
            plan = plan,
            elfPath = kotlElf,
            mapPath = kotlMap,
            actualCompilerFlags = clangFlags,
            budgets = budgets,
            contracts = def.storageContracts,
            policy = def.toPostLinkPolicy(EvidenceScope.WHOLE_IMAGE_STRICT),
            callerSlotFunctions = compiled.module.callerSlotFunctionIds,
            kotlObjectAnalysis = kotlObjAnalysis,
        )

        // Measure unused-library Flash + RAM delta (must be 0 B / 0 B)
        val unusedDir = outputDir.resolve("unused-lib-check")
        Files.createDirectories(unusedDir)
        val withUnusedModules = listOf(unusedLib) + modules.map { m ->
            if (m.moduleId == modules.last().moduleId) m.copy(dependencies = m.dependencies + unusedLib.moduleId) else m
        }
        val uGraph = KotlFrontendV1.exportModuleGraph(withUnusedModules, checkEnv)
        val uCompiled = KotlCompilerPipeline.compile(
            graph = uGraph,
            config = LoweringConfig(
                allowFloatingPoint = !def.noFloat,
                intrinsics = def.allowedIntrinsics,
                entryFunctionName = "main",
                pruneUnreachableBeforeLowering = true,
                profile = LoweringProfile.PHASE7_IDIOMATIC,
                sequenceLoweringMode = SequenceLoweringMode.FUSED,
                maxStaticArrayLength = def.maxStaticArrayLength,
            ),
        )
        val uEmitted = C11Emitter.emit(uCompiled, C11EmitOptions(unitName = "kotl_app"))
        val uAppC = unusedDir.resolve("kotl_app.c")
        val uAppH = unusedDir.resolve("kotl_app.h")
        val uRtC = unusedDir.resolve("kotl_kbd_runtime.c")
        writeUtf8(uAppC, uEmitted.cSource)
        writeUtf8(uAppH, uEmitted.headerSource)
        writeUtf8(
            uRtC,
            generateRuntimeC(
                emitted = uEmitted,
                target = target,
                flagsFingerprint = StorageFingerprints.compilerFlagsFingerprint(clangFlags),
                contractsFingerprint = StorageFingerprints.contractsFingerprint(def.storageContracts),
            ),
        )
        val (_, uElf, _) = compileAndLink(
            workDir = unusedDir,
            runtimeC = uRtC,
            appC = uAppC,
            linkerScript = linkerScriptPath,
            outPrefix = "kotl_app_unused",
            toolchains = toolchains,
            clangFlags = clangFlags,
            profile = def,
        )
        val uAnalysis = ThumbV6mElfAnalyzer.analyze(uElf, expectedMachine = def.elfMachine)
        val unusedFlashDelta = uAnalysis.totalLoadableBytes - kotlElfAnalysis.totalLoadableBytes
        val unusedMemDelta = (uAnalysis.ptLoadMemBytes + uAnalysis.bssBytes) -
            (kotlElfAnalysis.ptLoadMemBytes + kotlElfAnalysis.bssBytes)

        // Extract raw flat flash image (+ UF2 when target uses UF2 bootloader) and validate bootloader contract!
        val elfBytes = Files.readAllBytes(kotlElf)
        val rawFlat = BootloaderImageVerifier.extractFlatFlashImageFromElf(elfBytes, target.bootloader.appFlashOrigin)
        val rawBinPath = outputDir.resolve("${def.boardId}.bin")
        Files.write(rawBinPath, rawFlat)
        val uf2Bytes = target.bootloader.uf2FamilyId?.let { fam ->
            BootloaderImageVerifier.packUf2(rawFlat, target.bootloader.appFlashOrigin, fam)
        }
        val uf2Path = uf2Bytes?.let { bytes ->
            outputDir.resolve("${def.boardId}.uf2").also { Files.write(it, bytes) }
        }
        val blCheck = BootloaderImageVerifier.verifyRawImage(rawFlat, target, uf2Bytes)

        return KeyboardMcuBuildResult(
            target = target,
            outputDir = outputDir,
            compiledIr = compiled,
            storagePlan = plan,
            emittedUnit = emitted,
            kotlObjectPath = kotlObj,
            kotlElfPath = kotlElf,
            kotlMapPath = kotlMap,
            rawBinaryPath = rawBinPath,
            uf2Path = uf2Path,
            kotlObjectAnalysis = kotlObjAnalysis,
            kotlElfAnalysis = kotlElfAnalysis,
            baselineElfAnalysis = baseElfAnalysis,
            postLinkResult = postLink,
            bootloaderCheck = blCheck,
            forbiddenSymbols = forbidden,
            unusedLibraryDeltaBytes = unusedFlashDelta,
            unusedLibraryMemDeltaBytes = unusedMemDelta,
        )
    }

    fun renderSuiteReportYaml(
        results: List<KeyboardMcuBuildResult>,
        toolchains: DiscoveredToolchains,
    ): String {
        val root = YamlVal.Map.of(
            "format" to YamlVal.Num(1),
            "kind" to YamlVal.Str("kotl-keyboard-mcus-qualification-report"),
            "toolchains" to YamlVal.Map.of(
                "host_os" to YamlVal.Str(toolchains.hostOs),
                "clang" to YamlVal.Str(toolchains.clang?.versionLine ?: "unavailable"),
                "ld_lld" to YamlVal.Str(toolchains.ldLld?.versionLine ?: "unavailable"),
            ),
            "targets" to YamlVal.Seq(
                results.map { r ->
                    val def = r.target.definition
                    val bl = r.target.bootloader
                    YamlVal.Map.of(
                        "board_id" to YamlVal.Str(def.boardId),
                        "chip" to YamlVal.Str(def.chip),
                        "reference_board" to YamlVal.Str(r.target.referenceBoard),
                        "target_triple" to YamlVal.Str(def.targetTriple),
                        "cpu" to YamlVal.Str(def.cpu),
                        "elf_machine" to YamlVal.Num(def.elfMachine.toLong()),
                        "bootloader" to YamlVal.Str(bl.bootloaderName),
                        "app_flash_origin" to YamlVal.Str("0x" + bl.appFlashOrigin.toString(16)),
                        "app_flash_ceiling" to YamlVal.Str("0x" + bl.appFlashCeiling.toString(16)),
                        "sram_origin" to YamlVal.Str("0x" + def.sramOrigin.toString(16)),
                        "sram_size_bytes" to YamlVal.Num(def.sramSizeBytes),
                        "profile_sha256" to YamlVal.Str(def.profileSha256),
                        "whole_image_strict_passed" to YamlVal.Bool(r.postLinkResult.passed),
                        "bootloader_image_check_passed" to YamlVal.Bool(r.bootloaderCheck.passed),
                        "kotl_elf" to YamlVal.Map.of(
                            "text_bytes" to YamlVal.Num(r.kotlElfAnalysis.textBytes),
                            "rodata_bytes" to YamlVal.Num(r.kotlElfAnalysis.rodataBytes),
                            "data_bytes" to YamlVal.Num(r.kotlElfAnalysis.dataBytes),
                            "bss_bytes" to YamlVal.Num(r.kotlElfAnalysis.bssBytes),
                            "total_loadable_bytes" to YamlVal.Num(r.kotlElfAnalysis.totalLoadableBytes),
                        ),
                        "matched_c_elf" to YamlVal.Map.of(
                            "text_bytes" to YamlVal.Num(r.baselineElfAnalysis.textBytes),
                            "rodata_bytes" to YamlVal.Num(r.baselineElfAnalysis.rodataBytes),
                            "data_bytes" to YamlVal.Num(r.baselineElfAnalysis.dataBytes),
                            "bss_bytes" to YamlVal.Num(r.baselineElfAnalysis.bssBytes),
                            "total_loadable_bytes" to YamlVal.Num(r.baselineElfAnalysis.totalLoadableBytes),
                        ),
                        "comparison" to YamlVal.Map.of(
                            "kotl_minus_c_text_bytes" to YamlVal.Num(r.kotlMinusBaselineTextBytes),
                            "kotl_minus_c_loadable_bytes" to YamlVal.Num(r.kotlMinusBaselineLoadableBytes),
                            "unused_library_delta_bytes" to YamlVal.Num(r.unusedLibraryDeltaBytes),
                            "unused_library_mem_delta_bytes" to YamlVal.Num(r.unusedLibraryMemDeltaBytes),
                        ),
                        "stack_peak_bytes" to YamlVal.Num(r.postLinkResult.ledger?.mainStackPeakBytes ?: 0L),
                        "forbidden_symbols" to YamlVal.Seq(r.forbiddenSymbols.map { YamlVal.Str(it) }),
                    )
                },
            ),
        )
        return Yaml12Writer.emit(root)
    }

    private fun compileAndLink(
        workDir: Path,
        runtimeC: Path,
        appC: Path,
        linkerScript: Path,
        outPrefix: String,
        toolchains: DiscoveredToolchains,
        clangFlags: List<String>,
        profile: BoardTargetDefinition,
    ): Triple<Path, Path, Path> {
        val clang = toolchains.clang ?: error("Clang required")
        val lld = toolchains.ldLld ?: error("ld.lld required")
        val rtObj = workDir.resolve("${outPrefix}_rt.o")
        val appObj = workDir.resolve("${outPrefix}.o")
        val elf = workDir.resolve("${outPrefix}.elf")
        val map = workDir.resolve("${outPrefix}.map")

        fun cc(src: Path, obj: Path) {
            val res = ToolchainDiscovery.runProcess(
                command = listOf(clang.path.toString()) + clangFlags +
                    listOf("-I", workDir.toString(), "-c", src.toString(), "-o", obj.toString()),
                workingDir = workDir,
                prependPathDirs = clang.extraPathDirs,
            )
            if (res.exitCode != 0) {
                error("Compile failed for ${profile.boardId}/${src.fileName} (exit=${res.exitCode}):\n${res.stdout}\n${res.stderr}")
            }
        }
        cc(runtimeC, rtObj)
        cc(appC, appObj)

        val linkRes = ToolchainDiscovery.runProcess(
            command = listOf(
                lld.path.toString(),
                "--gc-sections",
                "--entry=${profile.resetEntry}",
                "-T", linkerScript.toString(),
                "--Map=$map",
                rtObj.toString(),
                appObj.toString(),
                "-o", elf.toString(),
            ),
            workingDir = workDir,
            prependPathDirs = lld.extraPathDirs,
        )
        if (linkRes.exitCode != 0) {
            error("ld.lld failed for ${profile.boardId} (exit=${linkRes.exitCode}):\n${linkRes.stdout}\n${linkRes.stderr}")
        }
        return Triple(appObj, elf, map)
    }

    private fun generateRuntimeC(
        emitted: EmittedC11Unit,
        target: KeyboardMcuTarget,
        flagsFingerprint: String,
        contractsFingerprint: String,
    ): String {
        val def = target.definition
        val isArm = def.elfMachine == ThumbV6mElfAnalyzer.EM_ARM
        val idleAsm = if (isArm) "__asm volatile(\"wfi\");" else "__asm volatile(\"nop\");"
        // Deterministic MMIO trace mailbox at top of SRAM minus 16 bytes (emulated cleanly by Unicorn/QEMU!)
        val mailboxBase = "0x" + (def.sramOrigin + def.sramSizeBytes - 64L).toString(16) + "u"
        val callMain = when (emitted.entryReturnType) {
            IrType.UNIT, IrType.VOID -> "    ${emitted.entryCSymbol}();\n    g_kotl_exit_code = 0;\n"
            else -> "    g_kotl_exit_code = (int32_t)${emitted.entryCSymbol}();\n"
        }
        val vecBlock = if (isArm) {
            """__attribute__((section(".isr_vector"), used))
const uint32_t kotl_mcu_vectors[2] = {
    (uint32_t)(uintptr_t)&__stack_top,
    (uint32_t)(uintptr_t)&_start
};
"""
        } else {
            "/* RISC-V target enters directly at _start. */\n"
        }
        return """/* Freestanding ${def.chip} (${def.boardName}) runtime bridge for Kotl keyboard & MCU qualification. */
#include <stdint.h>
#include <stdbool.h>
#include "${emitted.headerFileName}"

#define KOTL_MMIO_MAILBOX ((volatile uint32_t *)$mailboxBase)

extern uint32_t __stack_top;
extern uint32_t __data_load_start;
extern uint32_t __data_start;
extern uint32_t __data_end;
extern uint32_t __bss_start;
extern uint32_t __bss_end;

void _start(void);
int32_t kotl_kbd_matrix_scan_row(int32_t row);
bool kotl_kbd_hid_send_report(int32_t mods, int32_t key0, int32_t key1);
void kotl_kbd_led_set_rgb(int32_t index, int32_t r, int32_t g, int32_t b);
bool kotl_kbd_uart_send_byte(int32_t byte_val);
int32_t kotl_kbd_adc_read_raw(int32_t channel);
int32_t kotl_kbd_ticks_us(void);
void kotl_kbd_sleep_us(int32_t us);
void kotl_kbd_watchdog_feed(void);
void kotl_kbd_trace_event(int32_t tag, int32_t value);

static volatile int32_t g_kotl_exit_code = 0;
static volatile uint32_t g_ticks_us = 0u;
static volatile uint32_t g_hid_count = 0u;
static volatile uint32_t g_wdt_feeds = 0u;

$vecBlock
_Noreturn void kotl_fault(uint32_t file_id, uint32_t line, uint32_t code) {
    KOTL_MMIO_MAILBOX[1] = file_id;
    KOTL_MMIO_MAILBOX[2] = line;
    KOTL_MMIO_MAILBOX[0] = 0xFA010000u | (code & 0xFFFFu);
    for (;;) {
        $idleAsm
    }
}

int32_t kotl_kbd_matrix_scan_row(int32_t row) {
    /* Deterministic synthetic pressed key on row 0 col 2 & row 2 col 1 for bare-metal emulation. */
    if (row == 0) { return 0x04; }
    if (row == 2) { return 0x02; }
    return 0;
}

bool kotl_kbd_hid_send_report(int32_t mods, int32_t key0, int32_t key1) {
    g_hid_count += 1u;
    KOTL_MMIO_MAILBOX[3] = ((uint32_t)(mods & 0xFF) << 16u) | ((uint32_t)(key0 & 0xFF) << 8u) | (uint32_t)(key1 & 0xFF);
    return true;
}

void kotl_kbd_led_set_rgb(int32_t index, int32_t r, int32_t g, int32_t b) {
    KOTL_MMIO_MAILBOX[4] = ((uint32_t)(index & 0xFF) << 24u) | ((uint32_t)(r & 0xFF) << 16u) | ((uint32_t)(g & 0xFF) << 8u) | (uint32_t)(b & 0xFF);
}

bool kotl_kbd_uart_send_byte(int32_t byte_val) {
    KOTL_MMIO_MAILBOX[5] = (uint32_t)(byte_val & 0xFF);
    return true;
}

int32_t kotl_kbd_adc_read_raw(int32_t channel) {
    return (channel & 0x0F) * 256 + 2048;
}

int32_t kotl_kbd_ticks_us(void) {
    return (int32_t)g_ticks_us;
}

void kotl_kbd_sleep_us(int32_t us) {
    if (us > 0) {
        g_ticks_us += (uint32_t)us;
    }
}

void kotl_kbd_watchdog_feed(void) {
    g_wdt_feeds += 1u;
}

void kotl_kbd_trace_event(int32_t tag, int32_t value) {
    KOTL_MMIO_MAILBOX[6] = (uint32_t)tag;
    KOTL_MMIO_MAILBOX[7] = (uint32_t)value;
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
$callMain    KOTL_MMIO_MAILBOX[1] = g_hid_count;
    KOTL_MMIO_MAILBOX[2] = g_wdt_feeds;
    KOTL_MMIO_MAILBOX[0] = 0xC0DE0000u | ((uint32_t)g_kotl_exit_code & 0xFFFFu);
    for (;;) {
        $idleAsm
    }
}

#if defined(__ELF__)
__asm__(
    ".pushsection .note.kotl.build,\"\",%progbits\n"
    ".ascii \"ir=${emitted.irFingerprintSha256};flags=$flagsFingerprint;c=${emitted.cSourceSha256};profile=${def.profileSha256};contracts=$contractsFingerprint\\0\"\n"
    ".popsection\n"
);
#endif
"""
    }

    private fun generateLinkerScript(def: BoardTargetDefinition): String {
        val flashOriginHex = "0x" + def.flashOrigin.toString(16)
        val sramOriginHex = "0x" + def.sramOrigin.toString(16)
        // Reserve top 64 bytes of SRAM for the deterministic Unicorn/QEMU MMIO mailbox!
        val stackTopOffset = def.sramSizeBytes - 64L
        return """/* Freestanding ${def.chip} (${def.boardName}) linker script for Kotl Tier 1 & emulated ELF32 builds. */
MEMORY
{
    FLASH (rx)  : ORIGIN = $flashOriginHex, LENGTH = ${def.flashSizeBytes}
    RAM   (rwx) : ORIGIN = $sramOriginHex, LENGTH = $stackTopOffset
}

ENTRY(${def.resetEntry})

PHDRS
{
    flash PT_LOAD FLAGS(5); /* R | X */
    ram   PT_LOAD FLAGS(6); /* R | W */
}

SECTIONS
{
    .text : ALIGN(4)
    {
        KEEP(*(.isr_vector))
        *(.text*)
        . = ALIGN(4);
    } > FLASH :flash

    .rodata : ALIGN(4)
    {
        *(.rodata*)
        . = ALIGN(4);
    } > FLASH :flash

    __data_load_start = LOADADDR(.data);

    .data : ALIGN(4)
    {
        __data_start = .;
        *(.data*)
        *(.sdata*)
        . = ALIGN(4);
        __data_end = .;
    } > RAM AT > FLASH :ram

    .bss (NOLOAD) : ALIGN(4)
    {
        __bss_start = .;
        *(.bss*)
        *(.sbss*)
        *(COMMON)
        . = ALIGN(4);
        __bss_end = .;
    } > RAM :ram

    __stack_top = ORIGIN(RAM) + LENGTH(RAM);

    .stack_sizes 0 :
    {
        *(.stack_sizes*)
    } :NONE

    .note.kotl.build 0 :
    {
        KEEP(*(.note.kotl.build*))
    } :NONE

    /DISCARD/ :
    {
        *(.ARM.exidx*)
        *(.ARM.extab*)
        *(.eh_frame*)
    }
}
"""
    }

    private fun writeUtf8(path: Path, text: String) {
        Files.write(path, text.toByteArray(StandardCharsets.UTF_8))
    }
}
