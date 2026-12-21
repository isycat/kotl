package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StandardStorageContracts

/**
 * Pinned Raspberry Pi Pico 2 (RP2350 — RISC-V Hazard3) target profile.
 *
 * Separate architecture profile from [Rp2350ArmBoardProfile] (Arm Cortex-M33) with its own
 * RISC-V ILP32 ABI (`rv32imac`, `EM_RISCV = 243`), 16-byte stack alignment, RV32 trap frame
 * accounting (`144 B x 2 = 288 B`), RISC-V soft-float symbol bans (`__addsf3`..`__truncdfsf2`),
 * and `PICO_PLATFORM=rp2350-riscv` Pico SDK 2.1.0 Tier 2 CMake build configuration.
 *
 * Hardware map (RP2350 Datasheet):
 * - Chip: RP2350, Board: Raspberry Pi Pico 2 (RISC-V Hazard3)
 * - Supported core: Core 0 Hazard3 RISC-V (`PICO_PLATFORM=rp2350-riscv`)
 * - Flash: 4 MiB XIP QSPI @ `0x10000000`
 * - SRAM: 520 KiB @ `0x20000000` (512 KiB striped banks 0..7 + 8 KiB scratch X/Y)
 * - SIO GPIO offsets (RP2350 Datasheet §3.1.11): OUT_SET `0xD0000018`, OUT_CLR `0xD0000020`,
 *   OE_SET `0xD0000038`, OE_CLR `0xD0000040`; Watchdog reload `1000` ticks/ms (E1 fixed).
 */
object Rp2350RiscvBoardProfile {
    const val BOARD_ID: String = "rp2350-pico2-riscv"
    const val CHIP: String = "RP2350"
    const val BOARD_NAME: String = "Raspberry Pi Pico 2 (RISC-V Hazard3)"
    const val SUPPORTED_CORE: String = "core0-hazard3-riscv32-single-core"
    const val MATURITY: String = "qualified-phase9-tier1-and-ci-tier2-sdk"
    const val MEMORY_SAFETY_CLAIM: String = "verified-kotl-tier1-strict-and-ci-pico-sdk-riscv"
    const val TARGET_TRIPLE: String = "riscv32-unknown-none-elf"
    const val CPU: String = "rv32imac"
    const val ABI: String = "ilp32-little-endian-rv32imac"
    const val PICO_SDK_TARGET_VERSION: String = "2.1.0"

    const val FLASH_ORIGIN: Long = 0x1000_0000L
    const val FLASH_SIZE_BYTES: Long = 4L * 1024L * 1024L // 4 MiB external QSPI flash on Pico 2
    const val SRAM_ORIGIN: Long = 0x2000_0000L
    const val SRAM_SIZE_BYTES: Long = 520L * 1024L // 520 KiB on-chip SRAM (512 KiB striped + 8 KiB scratch X/Y)
    const val MAIN_STACK_RESERVATION_BYTES: Long = 16_384L // 16 KiB main stack, 16-byte aligned
    const val BOARD_RESERVED_RAM_BYTES: Long = 8_192L // 8 KiB RP2350 Core 0 scratch/SDK reservation
    const val STACK_ALIGNMENT_BYTES: Long = 16L // RISC-V ILP32 ABI requires 16-byte stack alignment
    const val RV32_TRAP_FRAME_BYTES: Long = 144L // 32 RV32 regs + CSRs, 16B aligned
    const val DEFAULT_MAX_NESTED_ISR_DEPTH: Int = 2

    const val GPIO_PIN_COUNT: Int = 30
    const val ADC_CHANNEL_COUNT: Int = 5
    const val ONBOARD_LED_PIN: Int = 25
    const val NO_FLOAT: Boolean = true

    val allowedIntrinsics: List<IntrinsicContract> = StandardBoardIntrinsics.RP2040_CORE

    val clangRiscv32Flags: List<String> = listOf(
        "--target=$TARGET_TRIPLE",
        "-march=$CPU",
        "-mabi=ilp32",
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

    val forbiddenRiscvNoFloatPrefixes: List<String> = listOf(
        "__addsf3",
        "__subsf3",
        "__mulsf3",
        "__divsf3",
        "__adddf3",
        "__subdf3",
        "__muldf3",
        "__divdf3",
        "__floatsisf",
        "__floatsidf",
        "__fixsfsi",
        "__fixdfsi",
        "__eqsf2",
        "__nesf2",
        "__ltsf2",
        "__gtsf2",
        "__eqdf2",
        "__nedf2",
        "__ltdf2",
        "__gtdf2",
        "__extendsfdf2",
        "__truncdfsf2",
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
        elfMachine = ThumbV6mElfAnalyzer.EM_RISCV,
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
        isrEntryOverheadBytes = RV32_TRAP_FRAME_BYTES,
        maxNestedIsrDepth = DEFAULT_MAX_NESTED_ISR_DEPTH,
        isrHandlerMaxStackBytes = 0L,
        stackAlignmentBytes = STACK_ALIGNMENT_BYTES,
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
        clangFlags = clangRiscv32Flags,
        forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
        forbiddenNoFloatPrefixes = forbiddenRiscvNoFloatPrefixes,
        buildModeLabel = "tier1-freestanding-riscv32-hazard3-clang-lld",
    )
}
