package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.board.pico.BoardTargetDefinition
import com.sunnychung.lib.multiplatform.kotlite.board.pico.DmaBankRange
import com.sunnychung.lib.multiplatform.kotlite.board.pico.EvidenceScope
import com.sunnychung.lib.multiplatform.kotlite.board.pico.PostLinkPolicy
import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract

/**
 * Pinned Espressif ESP32-C3 (`ESP32-C3-DevKitM-1`) target profile for Phase 9 qualification.
 *
 * Key pinned hardware & ABI parameters (ESP32-C3 datasheet + ESP-IDF v5.3.2):
 * - Chip: ESP32-C3 (32-bit RISC-V single-core `RV32IMC`, 160 MHz, no hardware FPU, no PSRAM)
 * - Board: `ESP32-C3-DevKitM-1`, SDK: `esp-idf v5.3.2`
 * - Target triple: `riscv32-unknown-none-elf`, ISA: `rv32imc`, ABI: `ilp32-little-endian-rv32imc`
 * - ELF machine: `EM_RISCV` (`243`)
 * - Flash XIP window: 4 MiB @ `0x42000000`, Internal SRAM: 400 KiB @ `0x3FC80000`
 * - GDMA bank: `ESP32C3_INTERNAL_DMA_SRAM` (384 KiB @ `0x3FC80000`, 0 B `MALLOC_CAP_SPIRAM`)
 * - Stack alignment: 16 bytes (RISC-V ILP32 ABI), RV32IMC trap frame: 144 bytes
 * - Evidence scope: STRICTLY `APPLICATION_ONLY` — refuses `WHOLE_IMAGE_STRICT` because
 *   ESP-IDF v5.3.2 FreeRTOS/Wi-Fi/lwIP/newlib runtime code uses native heap outside Kotl's proof.
 */
object Esp32C3BoardProfile {
    const val BOARD_ID: String = "esp32c3-devkitm1"
    const val CHIP: String = "ESP32-C3"
    const val BOARD_NAME: String = "ESP32-C3-DevKitM-1"
    const val SUPPORTED_CORE: String = "riscv32-single-core"
    const val SDK_NAME: String = "esp-idf"
    const val SDK_VERSION: String = "v5.3.2"
    const val TARGET_TRIPLE: String = "riscv32-unknown-none-elf"
    const val CPU: String = "rv32imc"
    const val ABI: String = "ilp32-little-endian-rv32imc"
    const val ELF_MACHINE: Int = ThumbV6mElfAnalyzer.EM_RISCV // 243

    const val MATURITY: String = "qualified-phase9-tier1-application-only-pending-idf-and-hardware"
    const val MEMORY_SAFETY_CLAIM: String =
        "verified-kotl-application-only-excluding-esp-idf-freertos-wifi-lwip-heap"

    const val FLASH_ORIGIN: Long = 0x4200_0000L
    const val FLASH_SIZE_BYTES: Long = 4L * 1024L * 1024L // 4 MiB external SPI Flash XIP window
    // H1: ESP32-C3 SRAM0 (16 KiB) is I-cache only (not mapped on D-bus); physical D-bus SRAM1 is 384 KiB [0x3FC80000..0x3FCE0000).
    const val SRAM_ORIGIN: Long = 0x3FC8_0000L
    const val SRAM_SIZE_BYTES: Long = 384L * 1024L // 384 KiB D-bus internal SRAM1 (0x3FC80000..0x3FCE0000)
    const val INTERNAL_DMA_SRAM_SIZE_BYTES: Long = 384L * 1024L // GDMA-accessible internal SRAM1; 0 B SPIRAM

    const val MAIN_STACK_RESERVATION_BYTES: Long = 4096L // ESP-IDF byte units, 16-byte aligned
    const val BOARD_RESERVED_RAM_BYTES: Long = 65_536L // 64 KiB ROM/IRAM reservation (384 KiB - 320 KiB available DRAM)
    const val STACK_ALIGNMENT_BYTES: Long = 16L // RISC-V ILP32 ABI 16-byte stack alignment
    const val ISR_ENTRY_OVERHEAD_BYTES: Long = 144L // RV32IMC trap context frame (32 regs + CSRs, 16B aligned)

    const val GPIO_PIN_COUNT: Int = 22 // ESP32-C3 GPIO 0..21
    const val ADC_CHANNEL_COUNT: Int = 6
    const val ONBOARD_LED_PIN: Int = 8
    const val NO_FLOAT: Boolean = true

    val allowedIntrinsics: List<IntrinsicContract> = Esp32Intrinsics.ALL
    val storageContracts: Map<String, StorageBindingContract> = Esp32StorageContracts.ALL

    val clangFlags: List<String> = listOf(
        "--target=riscv32-unknown-none-elf",
        "-march=rv32imc",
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

    val forbiddenNoFloatPrefixes: List<String> = listOf(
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

    val forbiddenHeapSymbols: Set<String> = setOf(
        "malloc",
        "calloc",
        "realloc",
        "free",
        "pvPortMalloc",
        "vPortFree",
        "heap_caps_malloc",
        "heap_caps_calloc",
        "heap_caps_realloc",
        "heap_caps_free",
        "heap_caps_aligned_alloc",
        "_malloc_r",
        "_free_r",
        "_sbrk",
        "printf",
        "snprintf",
        "puts",
        "fwrite",
    )

    val DEFINITION: BoardTargetDefinition = BoardTargetDefinition(
        boardId = BOARD_ID,
        chip = CHIP,
        boardName = BOARD_NAME,
        supportedCore = SUPPORTED_CORE,
        maturity = MATURITY,
        memorySafetyClaim = MEMORY_SAFETY_CLAIM,
        sdkName = SDK_NAME,
        sdkVersion = SDK_VERSION,
        targetTriple = TARGET_TRIPLE,
        cpu = CPU,
        abi = ABI,
        elfMachine = ELF_MACHINE,
        flashOrigin = FLASH_ORIGIN,
        flashSizeBytes = FLASH_SIZE_BYTES,
        sramOrigin = SRAM_ORIGIN,
        sramSizeBytes = SRAM_SIZE_BYTES,
        dmaBanks = listOf(
            DmaBankRange("ESP32C3_INTERNAL_DMA_SRAM", SRAM_ORIGIN, INTERNAL_DMA_SRAM_SIZE_BYTES),
        ),
        resetEntry = "_start",
        globalInitEntry = "kotl_init_globals",
        applicationEntry = "kotl_main",
        mainStackReservationBytes = MAIN_STACK_RESERVATION_BYTES,
        isrStackReservationBytes = 0L,
        isrEntryOverheadBytes = ISR_ENTRY_OVERHEAD_BYTES,
        maxNestedIsrDepth = 1,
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
        storageContracts = storageContracts,
        clangFlags = clangFlags,
        forbiddenHeapSymbols = forbiddenHeapSymbols,
        forbiddenNoFloatPrefixes = forbiddenNoFloatPrefixes,
        buildModeLabel = "tier1-freestanding-rv32imc-clang-lld-application-only",
        allowWholeImageStrict = false,
    )

    /**
     * Constructs a post-link verification policy for ESP32-C3 (or a customized ESP32-C3 [profile]).
     *
     * Explicitly REJECTS [EvidenceScope.WHOLE_IMAGE_STRICT]: ESP-IDF v5.3.2 links unverified
     * FreeRTOS, Wi-Fi, lwIP, and newlib-nano heap code, so application-only Kotl proofs MUST NOT
     * be extrapolated to whole-image leak freedom.
     */
    fun toPostLinkPolicy(
        evidenceScope: EvidenceScope = EvidenceScope.APPLICATION_ONLY,
        sdkHeapAccounting: Esp32ExternalSdkHeapAccounting = Esp32ExternalSdkHeapAccounting(),
        mainStackReservationBytes: Long = DEFINITION.mainStackReservationBytes,
        trustedRuntimeFrameBounds: Map<String, Long> = emptyMap(),
        dmaBufferSections: Set<String> = emptySet(),
        unknownIndirectCallTargets: Set<String> = emptySet(),
        requireLinkerMap: Boolean = true,
        requireElfBuildMetadata: Boolean = true,
        profile: BoardTargetDefinition = DEFINITION,
    ): PostLinkPolicy {
        require(evidenceScope != EvidenceScope.WHOLE_IMAGE_STRICT) {
            "ESP-IDF $SDK_VERSION includes unverified FreeRTOS/Wi-Fi/lwIP/newlib heap code; " +
                "application-only proofs MUST NOT be extrapolated to whole-image leak freedom!"
        }
        require(
            mainStackReservationBytes >= EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES &&
                (mainStackReservationBytes % STACK_ALIGNMENT_BYTES) == 0L,
        ) {
            "ESP32-C3 task stack reservation must be >= ${EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES} B " +
                "and $STACK_ALIGNMENT_BYTES-byte aligned, got $mainStackReservationBytes"
        }
        return profile.toPostLinkPolicy(
            evidenceScope = EvidenceScope.APPLICATION_ONLY,
            excludedExternalComponents = sdkHeapAccounting.excludedExternalComponents,
            excludedExternalSymbolPrefixes = sdkHeapAccounting.excludedExternalSymbolPrefixes,
            trustedRuntimeFrameBounds = trustedRuntimeFrameBounds,
            dmaBufferSections = dmaBufferSections,
            unknownIndirectCallTargets = unknownIndirectCallTargets,
            requireLinkerMap = requireLinkerMap,
            requireElfBuildMetadata = requireElfBuildMetadata,
        ).copy(
            mainStackReservationBytes = mainStackReservationBytes,
        )
    }
}
