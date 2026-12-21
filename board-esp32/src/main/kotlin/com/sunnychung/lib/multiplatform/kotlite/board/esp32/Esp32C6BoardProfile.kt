package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.board.pico.BoardTargetDefinition
import com.sunnychung.lib.multiplatform.kotlite.board.pico.DmaBankRange
import com.sunnychung.lib.multiplatform.kotlite.board.pico.EvidenceScope
import com.sunnychung.lib.multiplatform.kotlite.board.pico.PostLinkPolicy
import com.sunnychung.lib.multiplatform.kotlite.board.pico.ThumbV6mElfAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract

/**
 * Pinned Espressif ESP32-C6 (`ESP32-C6-DevKitC-1`) target profile.
 *
 * Key pinned hardware & ABI parameters (ESP32-C6 Technical Reference Manual + ESP-IDF v5.3.2):
 * - Chip: ESP32-C6 (32-bit RISC-V High-Performance single-core `RV32IMAC`, 160 MHz, no FPU, no PSRAM;
 *   plus 20 MHz LP RISC-V core and 16 KiB LP SRAM @ `0x50000000` kept separate from HP application proofs)
 * - Board: `ESP32-C6-DevKitC-1` (QFN40 package, 30 GPIOs, 7 ADC1 channels on GPIO0..GPIO6, onboard RGB LED GPIO8)
 * - SDK: `esp-idf v5.3.2`, Target triple: `riscv32-unknown-none-elf`, ISA: `rv32imac`, ABI: `ilp32-little-endian-rv32imac`
 * - ELF machine: `EM_RISCV` (`243`)
 * - Flash XIP window: 4 MiB @ `0x42000000` (up to 16 MiB hardware XIP aperture)
 * - HP Internal SRAM: 512 KiB @ `0x40800000..0x40880000` (`ESP32C6_HP_DMA_SRAM`, 0 B `MALLOC_CAP_SPIRAM`)
 * - LP SRAM: 16 KiB @ `0x50000000` (documented separately, never merged into HP DRAM accounting)
 * - Stack alignment: 16 bytes (RISC-V ILP32 ABI), RV32IMAC trap frame: 144 bytes
 * - Evidence scope: STRICTLY `APPLICATION_ONLY` — refuses `WHOLE_IMAGE_STRICT` because
 *   ESP-IDF v5.3.2 FreeRTOS, Wi-Fi 6, BLE 5, IEEE 802.15.4, lwIP, and newlib-nano use native heap
 *   outside Kotl's verified application boundary.
 */
object Esp32C6BoardProfile {
    const val BOARD_ID: String = "esp32c6-devkitc1"
    const val CHIP: String = "ESP32-C6"
    const val BOARD_NAME: String = "ESP32-C6-DevKitC-1"
    const val SUPPORTED_CORE: String = "riscv32-hp-single-core"
    const val SDK_NAME: String = "esp-idf"
    const val SDK_VERSION: String = "v5.3.2"
    const val IDF_TARGET: String = "esp32c6"
    const val TARGET_TRIPLE: String = "riscv32-unknown-none-elf"
    const val CPU: String = "rv32imac"
    const val ABI: String = "ilp32-little-endian-rv32imac"
    const val ELF_MACHINE: Int = ThumbV6mElfAnalyzer.EM_RISCV // 243

    const val MATURITY: String = "qualified-phase9-tier1-application-only-and-ci-idf-qemu"
    const val MEMORY_SAFETY_CLAIM: String =
        "verified-kotl-application-only-excluding-esp-idf-freertos-wifi6-ble-802154-lwip-heap"

    const val FLASH_ORIGIN: Long = 0x4200_0000L
    const val FLASH_SIZE_BYTES: Long = 4L * 1024L * 1024L // 4 MiB module flash (16 MiB XIP window)
    const val SRAM_ORIGIN: Long = 0x4080_0000L // ESP32-C6 HP SRAM base [0x40800000..0x40880000)
    const val SRAM_SIZE_BYTES: Long = 512L * 1024L // 512 KiB HP SRAM (all GDMA-accessible)
    const val LP_SRAM_ORIGIN: Long = 0x5000_0000L // 16 KiB LP SRAM (tracked separately)
    const val LP_SRAM_SIZE_BYTES: Long = 16L * 1024L
    const val INTERNAL_DMA_SRAM_SIZE_BYTES: Long = 512L * 1024L

    const val MAIN_STACK_RESERVATION_BYTES: Long = 4096L // ESP-IDF byte units, 16-byte aligned
    const val BOARD_RESERVED_RAM_BYTES: Long = 65_536L // 64 KiB ROM/bootloader/cache reservation (512 KiB - 448 KiB available HP DRAM)
    const val STACK_ALIGNMENT_BYTES: Long = 16L // RISC-V ILP32 ABI 16-byte stack alignment
    const val ISR_ENTRY_OVERHEAD_BYTES: Long = 144L // RV32IMAC trap context frame

    const val GPIO_PIN_COUNT: Int = 30 // ESP32-C6 QFN40 GPIO 0..29 (22 on QFN32)
    const val ADC_CHANNEL_COUNT: Int = 7 // ADC1 channels 0..6 (GPIO0..GPIO6)
    const val ONBOARD_LED_PIN: Int = 8
    const val NO_FLOAT: Boolean = true

    val allowedIntrinsics: List<IntrinsicContract> = Esp32Intrinsics.ALL
    val storageContracts: Map<String, StorageBindingContract> = Esp32StorageContracts.ALL

    val clangFlags: List<String> = listOf(
        "--target=riscv32-unknown-none-elf",
        "-march=rv32imac",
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

    val DEFAULT_MEMORY_CAPABILITIES: Esp32MemoryCapabilitiesBudget = Esp32MemoryCapabilitiesBudget(
        internalSramTotalBytes = SRAM_SIZE_BYTES, // 512 KiB HP SRAM
        internalDramAvailableBytes = 448L * 1024L, // 448 KiB available HP DRAM
        dmaCapablePoolBytes = 192L * 1024L, // 192 KiB GDMA pool inside HP DRAM
        spiramBytes = 0L, // ESP32-C6 has NO external PSRAM
    )

    val DEFAULT_SDK_HEAP_ACCOUNTING: Esp32ExternalSdkHeapAccounting = Esp32ExternalSdkHeapAccounting(
        excludedExternalComponents = listOf(
            "freertos (ESP-IDF v5.3.2)",
            "esp_wifi (Wi-Fi 6, ESP-IDF v5.3.2)",
            "bt/ieee802154 (BLE 5 / IEEE 802.15.4 Thread & Zigbee radio, ESP-IDF v5.3.2)",
            "lwip (ESP-IDF v5.3.2)",
            "esp_netif (ESP-IDF v5.3.2)",
            "esp_event (ESP-IDF v5.3.2)",
            "newlib-nano (ESP-IDF v5.3.2)",
        ),
        excludedExternalSymbolPrefixes = Esp32ExternalSdkHeapAccounting.DEFAULT_EXCLUDED_SYMBOL_PREFIXES +
            setOf("ble_", "ieee802154_"),
        estimatedSdkHeapBytes = 114_688L, // 112 KiB residual SDK heap pool (Wi-Fi 6 + multi-radio control structs)
        wholeImageLeakFreedomClaimed = false,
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
            DmaBankRange("ESP32C6_HP_DMA_SRAM", SRAM_ORIGIN, INTERNAL_DMA_SRAM_SIZE_BYTES),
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
        forbiddenHeapSymbols = Esp32C3BoardProfile.forbiddenHeapSymbols,
        forbiddenNoFloatPrefixes = Esp32C3BoardProfile.forbiddenNoFloatPrefixes,
        buildModeLabel = "tier1-freestanding-rv32imac-clang-lld-application-only",
        allowWholeImageStrict = false,
    )

    /**
     * Constructs a post-link verification policy for ESP32-C6 (strictly [EvidenceScope.APPLICATION_ONLY]).
     */
    fun toPostLinkPolicy(
        evidenceScope: EvidenceScope = EvidenceScope.APPLICATION_ONLY,
        sdkHeapAccounting: Esp32ExternalSdkHeapAccounting = DEFAULT_SDK_HEAP_ACCOUNTING,
        mainStackReservationBytes: Long = DEFINITION.mainStackReservationBytes,
        trustedRuntimeFrameBounds: Map<String, Long> = emptyMap(),
        dmaBufferSections: Set<String> = emptySet(),
        unknownIndirectCallTargets: Set<String> = emptySet(),
        requireLinkerMap: Boolean = true,
        requireElfBuildMetadata: Boolean = true,
        profile: BoardTargetDefinition = DEFINITION,
    ): PostLinkPolicy {
        require(evidenceScope != EvidenceScope.WHOLE_IMAGE_STRICT) {
            "ESP-IDF $SDK_VERSION on ESP32-C6 includes unverified FreeRTOS/Wi-Fi 6/BLE/802.15.4/lwIP/newlib heap code; " +
                "application-only proofs MUST NOT be extrapolated to whole-image leak freedom!"
        }
        require(
            mainStackReservationBytes >= EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES &&
                (mainStackReservationBytes % STACK_ALIGNMENT_BYTES) == 0L,
        ) {
            "ESP32-C6 task stack reservation must be >= ${EspIdfTaskStackBudget.MINIMUM_TASK_STACK_BYTES} B " +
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
