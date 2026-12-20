package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts

/**
 * Pinned Raspberry Pi Pico 2 (RP2350 — Arm Cortex-M33) target profile for Phase 9.
 *
 * Reuses the Pico adapter (`PicoSimulator`, `PicoFirmwareBuilder`, `PostLinkEvidenceVerifier`,
 * `Rp2040QualificationRunner`) behind a distinct cryptographically fingerprinted
 * [BoardTargetDefinition]:
 * - Chip: RP2350, Board: Raspberry Pi Pico 2 (Arm Cortex-M33)
 * - Supported core: Core 0 Arm Cortex-M33 single-core (`PICO_PLATFORM=rp2350-arm-s`).
 *   The RP2350 Hazard3 RISC-V core (`riscv32`) is explicitly a separate architecture requiring
 *   its own ABI, relocation/soft-float rules, and verification evidence (see [RISCV_HAZARD3_STATUS]).
 * - SDK: Pico SDK 2.0.0, Compiler: Clang (`thumbv8m.main-none-eabi -mcpu=cortex-m33 -mthumb -mfloat-abi=soft`),
 *   Linker: `ld.lld --gc-sections`
 * - Flash: 4 MiB XIP QSPI @ `0x10000000`, SRAM: 520 KiB @ `0x20000000` (512 KiB striped banks 0..7 + 8 KiB scratch X/Y)
 * - Interrupt model: ARMv8-M 8-word basic exception frame + `STKALIGN` + state padding (`40 B` aligned per level),
 *   default `maxNestedIsrDepth = 2` (nested NVIC priorities), `mainStackReservationBytes = 16384`, `boardReservedRamBytes = 8192`.
 */
object Rp2350ArmBoardProfile {
    const val BOARD_ID: String = "rp2350-pico2-arm"
    const val CHIP: String = "RP2350"
    const val BOARD_NAME: String = "Raspberry Pi Pico 2 (Arm Cortex-M33)"
    const val SUPPORTED_CORE: String = "core0-cortex-m33-single-core"
    const val RISCV_HAZARD3_STATUS: String = "unsupported-requires-separate-riscv32-abi-and-evidence"
    const val MATURITY: String = "qualified-phase9-tier1-software-pending-hardware"
    const val MEMORY_SAFETY_CLAIM: String = "verified-kotl-tier1-strict-pending-tier2-sdk-and-hardware"
    const val TARGET_TRIPLE: String = "thumbv8m.main-none-eabi"
    const val CPU: String = "cortex-m33"
    const val ABI: String = "ilp32-little-endian-thumb2-armv8m"
    const val PICO_SDK_TARGET_VERSION: String = "2.0.0"

    const val FLASH_ORIGIN: Long = 0x1000_0000L
    const val FLASH_SIZE_BYTES: Long = 4L * 1024L * 1024L // 4 MiB external QSPI flash on Pico 2
    const val SRAM_ORIGIN: Long = 0x2000_0000L
    const val SRAM_SIZE_BYTES: Long = 520L * 1024L // 520 KiB on-chip SRAM (512 KiB striped + 8 KiB scratch X/Y)
    const val MAIN_STACK_RESERVATION_BYTES: Long = 16_384L // 16 KiB main stack including nested ARMv8-M ISR frames
    const val BOARD_RESERVED_RAM_BYTES: Long = 8_192L // 8 KiB RP2350 Core 0 scratch/SDK reservation
    const val ARMV8M_ISR_ENTRY_OVERHEAD_BYTES: Long = 40L // 32B ARMv8-M basic frame + 4B STKALIGN + 4B alignment -> 40B aligned
    const val DEFAULT_MAX_NESTED_ISR_DEPTH: Int = 2

    const val GPIO_PIN_COUNT: Int = 30
    const val ADC_CHANNEL_COUNT: Int = 5
    const val ONBOARD_LED_PIN: Int = 25
    const val NO_FLOAT: Boolean = true

    val allowedIntrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.RP2040_CORE

    val clangThumbV8mFlags: List<String> = listOf(
        "--target=$TARGET_TRIPLE",
        "-mcpu=$CPU",
        "-mthumb",
        "-mfloat-abi=soft",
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
        elfMachine = ThumbV6mElfAnalyzer.EM_ARM,
        flashOrigin = FLASH_ORIGIN,
        flashSizeBytes = FLASH_SIZE_BYTES,
        sramOrigin = SRAM_ORIGIN,
        sramSizeBytes = SRAM_SIZE_BYTES,
        dmaBanks = listOf(
            DmaBankRange("RP2350_SRAM_STRIPED_0_7", SRAM_ORIGIN, 512L * 1024L),
            DmaBankRange("RP2350_SRAM_SCRATCH_XY", SRAM_ORIGIN + 512L * 1024L, 8L * 1024L),
        ),
        resetEntry = "_start",
        globalInitEntry = "kotl_init_globals",
        applicationEntry = "kotl_main",
        mainStackReservationBytes = MAIN_STACK_RESERVATION_BYTES,
        isrStackReservationBytes = 0L,
        isrEntryOverheadBytes = ARMV8M_ISR_ENTRY_OVERHEAD_BYTES,
        maxNestedIsrDepth = DEFAULT_MAX_NESTED_ISR_DEPTH,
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
        clangFlags = clangThumbV8mFlags,
        forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
        forbiddenNoFloatPrefixes = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
        buildModeLabel = "tier1-freestanding-thumbv8m-m33-clang-lld",
    )
}
