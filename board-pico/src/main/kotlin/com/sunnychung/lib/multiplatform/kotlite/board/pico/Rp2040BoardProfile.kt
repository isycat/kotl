package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.CanonicalHashBuilder
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBudgetConfig
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageFingerprints

/**
 * Single canonical, cryptographically fingerprinted board target definition driving BOTH the
 * host simulator and the native embedded compiler/linker/post-link verifier from one definition.
 *
 * Changing ANY pinned field (chip, SDK, core, memory map, reservations, compiler flags, or
 * intrinsics) changes [profileSha256] and automatically invalidates prior `StoragePlan` and
 * ELF `.note.kotl.build` verification evidence.
 */
data class BoardTargetDefinition(
    val boardId: String,
    val chip: String,
    val boardName: String,
    val supportedCore: String,
    val maturity: String,
    val memorySafetyClaim: String,
    val sdkName: String,
    val sdkVersion: String,
    val targetTriple: String,
    val cpu: String,
    val abi: String,
    val elfMachine: Int = 40, // EM_ARM = 40
    val flashOrigin: Long,
    val flashSizeBytes: Long,
    val sramOrigin: Long,
    val sramSizeBytes: Long,
    val dmaBanks: List<DmaBankRange>,
    val resetEntry: String = "_start",
    val globalInitEntry: String = "kotl_init_globals",
    val applicationEntry: String = "kotl_main",
    val mainStackReservationBytes: Long = 8192L,
    val isrStackReservationBytes: Long = 0L,
    val isrEntryOverheadBytes: Long = 36L,
    val maxNestedIsrDepth: Int = 1,
    val isrHandlerMaxStackBytes: Long = 0L,
    val stackAlignmentBytes: Long = 8L,
    val boardReservedRamBytes: Long = 0L,
    val gpioPinCount: Int = 30,
    val adcChannelCount: Int = 5,
    val onboardLedPin: Int = 25,
    val noFloat: Boolean = true,
    val pointerSizeBytes: Long = 4L,
    val pointerAlignmentBytes: Long = 4L,
    val maxStaticArrayLength: Int = 16_384,
    val allowedIntrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.RP2040_CORE,
    val storageContracts: Map<String, StorageBindingContract> = StandardStorageContracts.RP2040_CORE,
    val clangFlags: List<String>,
    val forbiddenHeapSymbols: Set<String> = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
    val forbiddenNoFloatPrefixes: List<String> = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
    val buildModeLabel: String = "tier1-freestanding-thumbv6m-clang-lld",
    val allowWholeImageStrict: Boolean = true,
) {
    /** Deterministic SHA-256 fingerprint over every pinned hardware, ABI, contract, symbol-policy, and reservation parameter. */
    val profileSha256: String by lazy {
        val h = CanonicalHashBuilder("kotl.board.target.v2")
        h.writeString(boardId)
        h.writeString(chip)
        h.writeString(boardName)
        h.writeString(supportedCore)
        h.writeString(maturity)
        h.writeString(memorySafetyClaim)
        h.writeString(buildModeLabel)
        h.writeString(sdkName)
        h.writeString(sdkVersion)
        h.writeString(targetTriple)
        h.writeString(cpu)
        h.writeString(abi)
        h.writeInt(elfMachine)
        h.writeLong(flashOrigin)
        h.writeLong(flashSizeBytes)
        h.writeLong(sramOrigin)
        h.writeLong(sramSizeBytes)
        h.writeInt(dmaBanks.size)
        for (bank in dmaBanks) {
            h.writeString(bank.name)
            h.writeLong(bank.startAddr)
            h.writeLong(bank.sizeBytes)
        }
        h.writeString(resetEntry)
        h.writeString(globalInitEntry)
        h.writeString(applicationEntry)
        h.writeLong(mainStackReservationBytes)
        h.writeLong(isrStackReservationBytes)
        h.writeLong(isrEntryOverheadBytes)
        h.writeInt(maxNestedIsrDepth)
        h.writeLong(isrHandlerMaxStackBytes)
        h.writeLong(stackAlignmentBytes)
        h.writeLong(boardReservedRamBytes)
        h.writeInt(gpioPinCount)
        h.writeInt(adcChannelCount)
        h.writeInt(onboardLedPin)
        h.writeBool(noFloat)
        h.writeLong(pointerSizeBytes)
        h.writeLong(pointerAlignmentBytes)
        h.writeInt(maxStaticArrayLength)
        val sortedIntrinsics = allowedIntrinsics.sortedBy { it.id }
        h.writeInt(sortedIntrinsics.size)
        for (intr in sortedIntrinsics) {
            h.writeString(intr.id)
            h.writeString(intr.kotlinName)
            h.writeString(intr.cSymbol)
            h.writeStringList(intr.paramNames)
            h.writeStringList(intr.paramTypes.map { it.toString() })
            h.writeString(intr.returnType.toString())
            h.writeBool(intr.hasSideEffects)
        }
        h.writeString(StorageFingerprints.contractsFingerprint(storageContracts))
        h.writeStringList(clangFlags)
        h.writeStringList(forbiddenHeapSymbols.sorted())
        h.writeStringList(forbiddenNoFloatPrefixes.sorted())
        h.writeBool(allowWholeImageStrict)
        h.digestHex()
    }

    fun toStorageBudgetConfig(compilerFlags: List<String> = clangFlags): StorageBudgetConfig =
        StorageBudgetConfig(
            maxStaticRamBytes = sramSizeBytes,
            maxScratchBytes = (sramSizeBytes / 4L).coerceAtLeast(8192L),
            maxStackBytes = mainStackReservationBytes,
            maxTotalRamBytes = sramSizeBytes,
            maxStaticArrayLength = maxStaticArrayLength,
            targetProfileId = "$boardId-$abi-$profileSha256",
            pointerSizeBytes = pointerSizeBytes,
            pointerAlignmentBytes = pointerAlignmentBytes,
            compilerFlags = compilerFlags,
        )

    fun toPostLinkPolicy(
        evidenceScope: EvidenceScope = if (allowWholeImageStrict) EvidenceScope.WHOLE_IMAGE_STRICT else EvidenceScope.APPLICATION_ONLY,
        excludedExternalComponents: List<String> = emptyList(),
        excludedExternalSymbolPrefixes: Set<String> = emptySet(),
        trustedRuntimeFrameBounds: Map<String, Long> = emptyMap(),
        dmaBufferSections: Set<String> = emptySet(),
        unknownIndirectCallTargets: Set<String> = emptySet(),
        requireLinkerMap: Boolean = true,
        requireElfBuildMetadata: Boolean = true,
    ): PostLinkPolicy {
        require(allowWholeImageStrict || evidenceScope != EvidenceScope.WHOLE_IMAGE_STRICT) {
            "Target '$boardId' ($sdkName $sdkVersion) forbids EvidenceScope.WHOLE_IMAGE_STRICT; " +
                "application-only proofs MUST NOT be extrapolated to whole-image leak freedom!"
        }
        return PostLinkPolicy(
            boardId = boardId,
            targetTriple = targetTriple,
            flashOrigin = flashOrigin,
            flashSizeBytes = flashSizeBytes,
            sramOrigin = sramOrigin,
            sramSizeBytes = sramSizeBytes,
            resetEntry = resetEntry,
            globalInitEntry = globalInitEntry,
            mainStackReservationBytes = mainStackReservationBytes,
            isrStackReservationBytes = isrStackReservationBytes,
            isrEntryOverheadBytes = isrEntryOverheadBytes,
            maxNestedIsrDepth = maxNestedIsrDepth,
            isrHandlerMaxStackBytes = isrHandlerMaxStackBytes,
            stackAlignmentBytes = stackAlignmentBytes,
            boardReservedRamBytes = boardReservedRamBytes,
            trustedRuntimeFrameBounds = trustedRuntimeFrameBounds,
            dmaBanks = dmaBanks,
            dmaBufferSections = dmaBufferSections,
            noFloat = noFloat,
            forbiddenHeapSymbols = forbiddenHeapSymbols,
            forbiddenNoFloatPrefixes = forbiddenNoFloatPrefixes,
            excludedExternalComponents = excludedExternalComponents,
            excludedExternalSymbolPrefixes = excludedExternalSymbolPrefixes,
            buildModeLabel = buildModeLabel,
            requireLinkerMap = requireLinkerMap,
            requireElfBuildMetadata = requireElfBuildMetadata,
            evidenceScope = evidenceScope,
            expectedProfileSha256 = profileSha256,
            expectedElfMachine = elfMachine,
            unknownIndirectCallTargets = unknownIndirectCallTargets,
        )
    }
}

/**
 * Pinned Raspberry Pi Pico (RP2040) target profile for Phase 8 qualification.
 *
 * Single source of truth driving BOTH [PicoSimulator] and [PicoFirmwareBuilder] /
 * [PostLinkEvidenceVerifier]:
 * - Chip: RP2040, Board: Raspberry Pi Pico, Core: Core 0 single-core (Core 1 unconfigured/parked)
 * - SDK: Pico SDK 1.5.0, Compiler: Clang (`thumbv6m-none-eabi`), Linker: `ld.lld --gc-sections`
 * - Flash: 2 MiB XIP QSPI @ `0x10000000`, SRAM: 264 KiB @ `0x20000000`
 * - Entry points: `_start` -> `kotl_init_globals` -> `kotl_main`
 * - Reservations: 8 KiB main stack (including ARMv6-M 36B->40B `STKALIGN` ISR frame), 4 KiB board/scratch reservation
 * - Honest validation boundary: Tier 1 freestanding Cortex-M0+ Thumb-1 ELF + Simulator + Desktop C UBSan
 *   verified; Tier 2 Pico SDK UF2 link (`arm-none-eabi-gcc`) & physical RP2040 hardware trace tracked separately.
 */
object Rp2040BoardProfile {
    const val BOARD_ID: String = "rp2040-pico"
    const val CHIP: String = "RP2040"
    const val BOARD_NAME: String = "Raspberry Pi Pico"
    const val SUPPORTED_CORE: String = "core0-single-core"
    const val MATURITY: String = "qualified-phase8-tier1-software-pending-hardware"
    const val MEMORY_SAFETY_CLAIM: String = "verified-kotl-tier1-strict-pending-tier2-sdk-and-hardware"
    const val TARGET_TRIPLE: String = "thumbv6m-none-eabi"
    const val CPU: String = "cortex-m0plus"
    const val ABI: String = "ilp32-little-endian-thumb1"
    const val PICO_SDK_TARGET_VERSION: String = "1.5.0"

    const val FLASH_ORIGIN: Long = 0x1000_0000L
    const val FLASH_SIZE_BYTES: Long = 2L * 1024L * 1024L // 2 MiB external QSPI flash
    const val SRAM_ORIGIN: Long = 0x2000_0000L
    const val SRAM_SIZE_BYTES: Long = 264L * 1024L // 264 KiB on-chip SRAM
    const val MAIN_STACK_RESERVATION_BYTES: Long = 8192L // 8 KiB main stack including ARMv6-M STKALIGN ISR frame
    const val BOARD_RESERVED_RAM_BYTES: Long = 4096L // 4 KiB Core 0 scratch/SDK reservation

    const val GPIO_PIN_COUNT: Int = 30
    const val ADC_CHANNEL_COUNT: Int = 5
    const val ONBOARD_LED_PIN: Int = 25
    const val NO_FLOAT: Boolean = true

    val allowedIntrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.RP2040_CORE

    val clangThumbV6mFlags: List<String> = listOf(
        "--target=$TARGET_TRIPLE",
        "-mcpu=$CPU",
        "-mthumb",
        "-ffreestanding",
        "-std=c11",
        "-Os",
        "-ffunction-sections",
        "-fdata-sections",
        "-fstack-size-section",
        "-Wall",
        "-Wextra",
        "-Werror",
    )

    val forbiddenNoFloatHeapSymbols: Set<String> = setOf(
        "malloc",
        "calloc",
        "realloc",
        "free",
        "aligned_alloc",
        "strdup",
        "_sbrk",
        "sbrk",
        "_malloc_r",
        "_calloc_r",
        "_realloc_r",
        "_free_r",
        "pvPortMalloc",
        "vPortFree",
        "heap_caps_malloc",
        "heap_caps_calloc",
        "heap_caps_realloc",
        "heap_caps_free",
        "pico_malloc",
        "pico_calloc",
        "pico_realloc",
        "pico_free",
        "__wrap_malloc",
        "__wrap_calloc",
        "__wrap_realloc",
        "__wrap_free",
        "__real_malloc",
        "__real_calloc",
        "__real_realloc",
        "__real_free",
        "printf",
        "sprintf",
        "snprintf",
        "vprintf",
        "vfprintf",
        "puts",
        "fwrite",
    )

    val forbiddenHeapSymbols: Set<String> = forbiddenNoFloatHeapSymbols

    val forbiddenNoFloatPrefixes: List<String> = listOf(
        "__aeabi_f",
        "__aeabi_d",
        "__aeabi_cf",
        "__aeabi_cd",
        "__aeabi_i2f",
        "__aeabi_i2d",
        "__aeabi_ui2f",
        "__aeabi_ui2d",
        "__aeabi_l2f",
        "__aeabi_l2d",
        "__aeabi_ul2f",
        "__aeabi_ul2d",
        "__aeabi_f2",
        "__aeabi_d2",
    )

    val DEFINITION: BoardTargetDefinition = BoardTargetDefinition(
        boardId = BOARD_ID,
        chip = CHIP,
        boardName = BOARD_NAME,
        supportedCore = SUPPORTED_CORE,
        maturity = MATURITY,
        memorySafetyClaim = MEMORY_SAFETY_CLAIM,
        sdkName = "pico-sdk",
        sdkVersion = PICO_SDK_TARGET_VERSION,
        targetTriple = TARGET_TRIPLE,
        cpu = CPU,
        abi = ABI,
        elfMachine = 40, // EM_ARM
        flashOrigin = FLASH_ORIGIN,
        flashSizeBytes = FLASH_SIZE_BYTES,
        sramOrigin = SRAM_ORIGIN,
        sramSizeBytes = SRAM_SIZE_BYTES,
        dmaBanks = listOf(
            DmaBankRange("RP2040_SRAM_STRIPED", SRAM_ORIGIN, 256L * 1024L),
            DmaBankRange("RP2040_SRAM_SCRATCH_XY", SRAM_ORIGIN + 256L * 1024L, 8L * 1024L),
        ),
        resetEntry = "_start",
        globalInitEntry = "kotl_init_globals",
        applicationEntry = "kotl_main",
        mainStackReservationBytes = MAIN_STACK_RESERVATION_BYTES,
        isrStackReservationBytes = 0L,
        isrEntryOverheadBytes = 36L, // 32B ARMv6-M 8-word frame + 4B STKALIGN padding -> 40B aligned
        maxNestedIsrDepth = 1,
        isrHandlerMaxStackBytes = 0L,
        stackAlignmentBytes = 8L,
        boardReservedRamBytes = BOARD_RESERVED_RAM_BYTES,
        gpioPinCount = GPIO_PIN_COUNT,
        adcChannelCount = ADC_CHANNEL_COUNT,
        onboardLedPin = ONBOARD_LED_PIN,
        noFloat = NO_FLOAT,
        pointerSizeBytes = 4L,
        pointerAlignmentBytes = 4L,
        maxStaticArrayLength = 16_384,
        allowedIntrinsics = allowedIntrinsics,
        storageContracts = StandardStorageContracts.RP2040_CORE,
        clangFlags = clangThumbV6mFlags,
        forbiddenHeapSymbols = forbiddenNoFloatHeapSymbols,
        forbiddenNoFloatPrefixes = forbiddenNoFloatPrefixes,
        buildModeLabel = "tier1-freestanding-thumbv6m-clang-lld",
    )
}
