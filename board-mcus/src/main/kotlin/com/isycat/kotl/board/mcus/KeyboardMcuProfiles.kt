package com.isycat.kotl.board.mcus

import com.isycat.kotl.board.pico.BoardTargetDefinition
import com.isycat.kotl.board.pico.DmaBankRange
import com.isycat.kotl.board.pico.Rp2040BoardProfile
import com.isycat.kotl.board.pico.Rp2350RiscvBoardProfile
import com.isycat.kotl.board.pico.ThumbV6mElfAnalyzer

/**
 * Bootloader & flash-partition metadata pinning exact application address ceilings,
 * USB identifiers, and UF2/DFU/SAM-BA validation rules for Drop CTRL and dittoKEYS boards.
 */
data class McuBootloaderSpec(
    val bootloaderName: String,
    val usbVid: Int,
    val usbPid: Int,
    val chipFlashOrigin: Long,
    val chipFlashTotalBytes: Long,
    val appFlashOrigin: Long,
    val appFlashCeiling: Long,
    val reservedStorageTailBytes: Long = 0L,
    val uf2FamilyId: Long? = null,
    val requiresArmVectorTableCheck: Boolean = true,
) {
    val appMaxBytes: Long get() = appFlashCeiling - appFlashOrigin

    init {
        require(appFlashOrigin >= chipFlashOrigin) {
            "appFlashOrigin ($appFlashOrigin) must be >= chipFlashOrigin ($chipFlashOrigin)"
        }
        require(appFlashCeiling in (appFlashOrigin + 1L)..(chipFlashOrigin + chipFlashTotalBytes)) {
            "appFlashCeiling ($appFlashCeiling) out of chip flash bounds"
        }
        require(reservedStorageTailBytes >= 0L)
        require(appFlashCeiling + reservedStorageTailBytes <= chipFlashOrigin + chipFlashTotalBytes) {
            "appFlashCeiling + reservedStorageTailBytes exceeds chipFlashTotalBytes"
        }
    }
}

/**
 * Complete hardware & toolchain profile bundling [BoardTargetDefinition] with [McuBootloaderSpec]
 * and board-level peripheral metadata (matrix dimensions, buses, LEDs, reference board).
 */
data class KeyboardMcuTarget(
    val definition: BoardTargetDefinition,
    val bootloader: McuBootloaderSpec,
    val referenceBoard: String,
    val matrixRows: Int,
    val matrixCols: Int,
    val peripheralsSummary: String,
)

/**
 * Authoritative pinned MCU profiles for Drop CTRL (v1 & v2) and all sibling dittoKEYS boards:
 *
 * 1. **Drop CTRL v1 (`ATSAMD51J18A`)**: ARM Cortex-M4F @ 120 MHz, 256 KiB Flash (`0x00000000`),
 *    Massdrop SAM-BA bootloader (`0x0000..0x4000`), app region `0x4000..0x3C000` (224 KiB),
 *    16 KiB SmartEEPROM/fallback storage log (`0x3C000..0x40000`), 128 KiB SRAM (`0x20000000`),
 *    USB `04D8:EED2`, 11x8 matrix, 2x IS31FL3733 (I2C1 DMA), USB2422 (I2C0), 74HC595 (SPI).
 * 2. **Drop CTRL v2 (`STM32F303`)**: ARM Cortex-M4F @ 72 MHz, 256 KiB Flash (`0x08000000`),
 *    TinyUF2 bootloader (`0x08000000..0x08004000`, `familyID = 0x6B846188`), app region
 *    `0x08004000..0x08040000` (240 KiB), 40 KiB SRAM (`0x20000000`) + 8 KiB CCM SRAM (`0x10000000`),
 *    USB `359B:0009`, 11x8 matrix, IS31FL3733 RGB.
 * 3. **GMMK Pro rev1 (`STM32F303xC`)**: ARM Cortex-M4F @ 72 MHz, 256 KiB Flash (`0x08000000`),
 *    ST ROM DFU (`0483:DF11`), 40 KiB SRAM (`0x20000000`) + 8 KiB CCM SRAM (`0x10000000`),
 *    USB `320F:5044`, 11x8 matrix + quadrature encoder + 2x AW20216S (SPI1).
 * 4. **GMMK Pro rev2 (`WB32F3G71`)**: ARM Cortex-M3 @ 96 MHz, 256 KiB Flash (`0x08000000`),
 *    WestBerry ROM DFU (`342D:DFA0`), 36 KiB SRAM (`0x20000000`), 11x8 matrix + encoder + AW20216S.
 * 5. **AK820 Pro main (`SN32F290` / `HFD80CP100`)**: ARM Cortex-M0 @ 48 MHz, 256 KiB Flash (`0x00000000`),
 *    Sonix boot ROM (`0C45:7140`), 32 KiB SRAM (`0x20000000`), USB `0C45:8009`, 6x15 matrix +
 *    encoder + SPI LCD + UART2 link to CH582F radio.
 * 6. **AK820 Pro BLE radio (`CH582F`)**: WCH RISC-V `RV32IMAC` @ 60 MHz, 448 KiB Flash (`0x00000000`),
 *    32 KiB SRAM (`0x20000000`), BLE 5.3 + USB + UART controller.
 */
object KeyboardMcuProfiles {

    private fun armNoFloatClangFlags(triple: String, cpu: String, softFloat: Boolean): List<String> = buildList {
        add("--target=$triple")
        add("-mcpu=$cpu")
        add("-mthumb")
        if (softFloat) add("-mfloat-abi=soft")
        add("-ffreestanding")
        add("-std=c11")
        add("-Os")
        add("-ffunction-sections")
        add("-fdata-sections")
        add("-fstack-size-section")
        add("-Wall")
        add("-Wextra")
        add("-Werror")
    }

    private fun riscvNoFloatClangFlags(march: String): List<String> = listOf(
        "--target=riscv32-unknown-none-elf",
        "-march=$march",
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

    val DROP_CTRL_V1_SAMD51J18A: KeyboardMcuTarget = KeyboardMcuTarget(
        definition = BoardTargetDefinition(
            boardId = "drop-ctrl-v1-samd51j18a",
            chip = "ATSAMD51J18A",
            boardName = "Drop CTRL v1 (Microchip ATSAMD51J18A)",
            supportedCore = "cortex-m4-single-core",
            maturity = "qualified-tier1-strict-and-ci-emulated",
            memorySafetyClaim = "verified-kotl-whole-image-strict-samd51j18a",
            sdkName = "cmsis-samd51",
            sdkVersion = "1.0.0",
            targetTriple = "thumbv7em-none-eabi",
            cpu = "cortex-m4",
            abi = "ilp32-little-endian-thumb2-armv7em",
            elfMachine = ThumbV6mElfAnalyzer.EM_ARM,
            // App lives behind the 16 KiB Massdrop SAM-BA bootloader and reserves last 16 KiB for storage!
            flashOrigin = 0x0000_4000L,
            flashSizeBytes = 224L * 1024L, // 0x4000..0x3C000
            sramOrigin = 0x2000_0000L,
            sramSizeBytes = 128L * 1024L, // 128 KiB SRAM (0x20000000..0x20020000)
            dmaBanks = listOf(
                DmaBankRange("SAMD51_HMCRAMC0", 0x2000_0000L, 128L * 1024L),
            ),
            resetEntry = "_start",
            globalInitEntry = "kotl_init_globals",
            applicationEntry = "kotl_main",
            mainStackReservationBytes = 8192L,
            isrStackReservationBytes = 0L,
            isrEntryOverheadBytes = 40L, // Cortex-M4 basic frame + STKALIGN
            maxNestedIsrDepth = 2,
            isrHandlerMaxStackBytes = 0L,
            stackAlignmentBytes = 8L,
            boardReservedRamBytes = 4096L,
            gpioPinCount = 51,
            adcChannelCount = 16,
            onboardLedPin = 27, // PA27 debug_led
            noFloat = true,
            pointerSizeBytes = 4L,
            pointerAlignmentBytes = 4L,
            maxStaticArrayLength = 8192,
            allowedIntrinsics = KeyboardMcuIntrinsics.ALL,
            storageContracts = KeyboardMcuIntrinsics.STORAGE_CONTRACTS,
            clangFlags = armNoFloatClangFlags("thumbv7em-none-eabi", "cortex-m4", softFloat = true),
            forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
            forbiddenNoFloatPrefixes = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
            buildModeLabel = "tier1-freestanding-thumbv7em-samd51j18a",
        ),
        bootloader = McuBootloaderSpec(
            bootloaderName = "massdrop-samba",
            usbVid = 0x04D8,
            usbPid = 0xEED2,
            chipFlashOrigin = 0x0000_0000L,
            chipFlashTotalBytes = 256L * 1024L,
            appFlashOrigin = 0x0000_4000L,
            appFlashCeiling = 0x0003_C000L,
            reservedStorageTailBytes = 16L * 1024L,
            uf2FamilyId = null,
            requiresArmVectorTableCheck = true,
        ),
        referenceBoard = "dittoKEYS/drop-ctrl-v1",
        matrixRows = 11,
        matrixCols = 8,
        peripheralsSummary = "11x8 matrix, I2C0 USB2422 hub (0x2C), I2C1 DMA 2x IS31FL3733 (0x50/0x5F), SPI 74HC595, VBUS/CC ADC",
    )

    val DROP_CTRL_V2_STM32F303: KeyboardMcuTarget = KeyboardMcuTarget(
        definition = BoardTargetDefinition(
            boardId = "drop-ctrl-v2-stm32f303",
            chip = "STM32F303",
            boardName = "Drop CTRL v2 (STMicroelectronics STM32F303)",
            supportedCore = "cortex-m4-single-core",
            maturity = "qualified-tier1-strict-and-ci-emulated",
            memorySafetyClaim = "verified-kotl-whole-image-strict-stm32f303",
            sdkName = "cmsis-stm32f3",
            sdkVersion = "2.3.7",
            targetTriple = "thumbv7em-none-eabi",
            cpu = "cortex-m4",
            abi = "ilp32-little-endian-thumb2-armv7em",
            elfMachine = ThumbV6mElfAnalyzer.EM_ARM,
            // App starts at 0x08004000 behind 16 KiB TinyUF2 bootloader (verified from drop_ctrl_v2_via.uf2!)
            flashOrigin = 0x0800_4000L,
            flashSizeBytes = 240L * 1024L,
            sramOrigin = 0x2000_0000L,
            sramSizeBytes = 40L * 1024L, // 40 KiB main SRAM (plus 8 KiB CCM SRAM @ 0x10000000)
            dmaBanks = listOf(
                DmaBankRange("STM32F303_SRAM", 0x2000_0000L, 40L * 1024L),
            ),
            resetEntry = "_start",
            globalInitEntry = "kotl_init_globals",
            applicationEntry = "kotl_main",
            mainStackReservationBytes = 4096L,
            isrStackReservationBytes = 0L,
            isrEntryOverheadBytes = 40L,
            maxNestedIsrDepth = 2,
            isrHandlerMaxStackBytes = 0L,
            stackAlignmentBytes = 8L,
            boardReservedRamBytes = 2048L,
            gpioPinCount = 37,
            adcChannelCount = 12,
            onboardLedPin = 13,
            noFloat = true,
            pointerSizeBytes = 4L,
            pointerAlignmentBytes = 4L,
            maxStaticArrayLength = 2048,
            allowedIntrinsics = KeyboardMcuIntrinsics.ALL,
            storageContracts = KeyboardMcuIntrinsics.STORAGE_CONTRACTS,
            clangFlags = armNoFloatClangFlags("thumbv7em-none-eabi", "cortex-m4", softFloat = true),
            forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
            forbiddenNoFloatPrefixes = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
            buildModeLabel = "tier1-freestanding-thumbv7em-stm32f303-uf2",
        ),
        bootloader = McuBootloaderSpec(
            bootloaderName = "tinyuf2-stm32f3",
            usbVid = 0x359B,
            usbPid = 0x0009,
            chipFlashOrigin = 0x0800_0000L,
            chipFlashTotalBytes = 256L * 1024L,
            appFlashOrigin = 0x0800_4000L,
            appFlashCeiling = 0x0804_0000L,
            reservedStorageTailBytes = 0L,
            uf2FamilyId = 0x6B84_6188L, // ST STM32F3xx UF2 family ID (verified in drop_ctrl_v2_via.uf2)
            requiresArmVectorTableCheck = true,
        ),
        referenceBoard = "qmk/drop/ctrl/v2",
        matrixRows = 11,
        matrixCols = 8,
        peripheralsSummary = "11x8 matrix (PA/PB/PC), I2C EEPROM, IS31FL3733 RGB, TinyUF2 family 0x6B846188",
    )

    val GMMK_PRO_REV1_STM32F303: KeyboardMcuTarget = KeyboardMcuTarget(
        definition = BoardTargetDefinition(
            boardId = "gmmk-pro-rev1-stm32f303",
            chip = "STM32F303xC",
            boardName = "Glorious GMMK Pro rev1 (STM32F303xC)",
            supportedCore = "cortex-m4-single-core",
            maturity = "qualified-tier1-strict-and-ci-emulated",
            memorySafetyClaim = "verified-kotl-whole-image-strict-stm32f303xc",
            sdkName = "cmsis-stm32f3",
            sdkVersion = "2.3.7",
            targetTriple = "thumbv7em-none-eabi",
            cpu = "cortex-m4",
            abi = "ilp32-little-endian-thumb2-armv7em",
            elfMachine = ThumbV6mElfAnalyzer.EM_ARM,
            flashOrigin = 0x0800_0000L,
            flashSizeBytes = 252L * 1024L, // Last 2 KiB-4 KiB page reserved for storage journal (ST AN3156 / dittoKEYS)
            sramOrigin = 0x2000_0000L,
            sramSizeBytes = 40L * 1024L,
            dmaBanks = listOf(
                DmaBankRange("STM32F303_SRAM", 0x2000_0000L, 40L * 1024L),
            ),
            resetEntry = "_start",
            globalInitEntry = "kotl_init_globals",
            applicationEntry = "kotl_main",
            mainStackReservationBytes = 4096L,
            isrStackReservationBytes = 0L,
            isrEntryOverheadBytes = 40L,
            maxNestedIsrDepth = 2,
            isrHandlerMaxStackBytes = 0L,
            stackAlignmentBytes = 8L,
            boardReservedRamBytes = 2048L,
            gpioPinCount = 37,
            adcChannelCount = 12,
            onboardLedPin = 13,
            noFloat = true,
            pointerSizeBytes = 4L,
            pointerAlignmentBytes = 4L,
            maxStaticArrayLength = 2048,
            allowedIntrinsics = KeyboardMcuIntrinsics.ALL,
            storageContracts = KeyboardMcuIntrinsics.STORAGE_CONTRACTS,
            clangFlags = armNoFloatClangFlags("thumbv7em-none-eabi", "cortex-m4", softFloat = true),
            forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
            forbiddenNoFloatPrefixes = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
            buildModeLabel = "tier1-freestanding-thumbv7em-gmmk-rev1",
        ),
        bootloader = McuBootloaderSpec(
            bootloaderName = "stm32-rom-dfu",
            usbVid = 0x320F,
            usbPid = 0x5044,
            chipFlashOrigin = 0x0800_0000L,
            chipFlashTotalBytes = 256L * 1024L,
            appFlashOrigin = 0x0800_0000L,
            appFlashCeiling = 0x0803_F000L,
            reservedStorageTailBytes = 4L * 1024L,
            uf2FamilyId = null,
            requiresArmVectorTableCheck = true,
        ),
        referenceBoard = "dittoKEYS/gmmk-pro-rev1",
        matrixRows = 11,
        matrixCols = 8,
        peripheralsSummary = "11x8 matrix (PA/PB), PC14/PC15 quadrature encoder, SPI1 2x AW20216S LEDs, ROM DFU 0483:DF11",
    )

    val GMMK_PRO_REV2_WB32F3G71: KeyboardMcuTarget = KeyboardMcuTarget(
        definition = BoardTargetDefinition(
            boardId = "gmmk-pro-rev2-wb32f3g71",
            chip = "WB32F3G71",
            boardName = "Glorious GMMK Pro rev2 (WestBerry WB32F3G71)",
            supportedCore = "cortex-m3-single-core",
            maturity = "qualified-tier1-strict-and-ci-emulated",
            memorySafetyClaim = "verified-kotl-whole-image-strict-wb32f3g71",
            sdkName = "wb32-hal",
            sdkVersion = "1.0.0",
            targetTriple = "thumbv7m-none-eabi",
            cpu = "cortex-m3",
            abi = "ilp32-little-endian-thumb2-armv7m",
            elfMachine = ThumbV6mElfAnalyzer.EM_ARM,
            flashOrigin = 0x0800_0000L,
            flashSizeBytes = 256L * 1024L,
            sramOrigin = 0x2000_0000L,
            sramSizeBytes = 36L * 1024L,
            dmaBanks = listOf(
                DmaBankRange("WB32F3G71_SRAM", 0x2000_0000L, 36L * 1024L),
            ),
            resetEntry = "_start",
            globalInitEntry = "kotl_init_globals",
            applicationEntry = "kotl_main",
            mainStackReservationBytes = 4096L,
            isrStackReservationBytes = 0L,
            isrEntryOverheadBytes = 40L,
            maxNestedIsrDepth = 2,
            isrHandlerMaxStackBytes = 0L,
            stackAlignmentBytes = 8L,
            boardReservedRamBytes = 2048L,
            gpioPinCount = 37,
            adcChannelCount = 10,
            onboardLedPin = 13,
            noFloat = true,
            pointerSizeBytes = 4L,
            pointerAlignmentBytes = 4L,
            maxStaticArrayLength = 2048,
            allowedIntrinsics = KeyboardMcuIntrinsics.ALL,
            storageContracts = KeyboardMcuIntrinsics.STORAGE_CONTRACTS,
            clangFlags = armNoFloatClangFlags("thumbv7m-none-eabi", "cortex-m3", softFloat = false),
            forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
            forbiddenNoFloatPrefixes = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
            buildModeLabel = "tier1-freestanding-thumbv7m-wb32f3g71",
        ),
        bootloader = McuBootloaderSpec(
            bootloaderName = "wb32-dfu",
            usbVid = 0x342D,
            usbPid = 0xDFA0,
            chipFlashOrigin = 0x0800_0000L,
            chipFlashTotalBytes = 256L * 1024L,
            appFlashOrigin = 0x0800_0000L,
            appFlashCeiling = 0x0804_0000L,
            reservedStorageTailBytes = 0L,
            uf2FamilyId = null,
            requiresArmVectorTableCheck = true,
        ),
        referenceBoard = "dittoKEYS/gmmk-pro-rev2",
        matrixRows = 11,
        matrixCols = 8,
        peripheralsSummary = "11x8 matrix, quadrature encoder, SPI AW20216S LEDs, WestBerry DFU 342D:DFA0",
    )

    val AK820_PRO_SN32F290: KeyboardMcuTarget = KeyboardMcuTarget(
        definition = BoardTargetDefinition(
            boardId = "ak820-pro-sn32f290",
            chip = "SN32F290",
            boardName = "AJAZZ AK820 Pro Main MCU (Sonix SN32F290 / HFD80CP100)",
            supportedCore = "cortex-m0-single-core",
            maturity = "qualified-tier1-strict-and-ci-emulated",
            memorySafetyClaim = "verified-kotl-whole-image-strict-sn32f290",
            sdkName = "sonix-sn32f2xx",
            sdkVersion = "1.0.0",
            targetTriple = "thumbv6m-none-eabi",
            cpu = "cortex-m0",
            abi = "ilp32-little-endian-thumb1",
            elfMachine = ThumbV6mElfAnalyzer.EM_ARM,
            flashOrigin = 0x0000_0000L,
            flashSizeBytes = 256L * 1024L,
            sramOrigin = 0x2000_0000L,
            sramSizeBytes = 32L * 1024L,
            dmaBanks = listOf(
                DmaBankRange("SN32F290_SRAM", 0x2000_0000L, 32L * 1024L),
            ),
            resetEntry = "_start",
            globalInitEntry = "kotl_init_globals",
            applicationEntry = "kotl_main",
            mainStackReservationBytes = 4096L,
            isrStackReservationBytes = 0L,
            isrEntryOverheadBytes = 36L, // ARMv6-M 32B frame + 4B STKALIGN -> 40B aligned
            maxNestedIsrDepth = 1,
            isrHandlerMaxStackBytes = 0L,
            stackAlignmentBytes = 8L,
            boardReservedRamBytes = 2048L,
            gpioPinCount = 60,
            adcChannelCount = 8,
            onboardLedPin = 18,
            noFloat = true,
            pointerSizeBytes = 4L,
            pointerAlignmentBytes = 4L,
            maxStaticArrayLength = 1024,
            allowedIntrinsics = KeyboardMcuIntrinsics.ALL,
            storageContracts = KeyboardMcuIntrinsics.STORAGE_CONTRACTS,
            clangFlags = armNoFloatClangFlags("thumbv6m-none-eabi", "cortex-m0", softFloat = false),
            forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
            forbiddenNoFloatPrefixes = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
            buildModeLabel = "tier1-freestanding-thumbv6m-sn32f290",
        ),
        bootloader = McuBootloaderSpec(
            bootloaderName = "sonix-boot-rom",
            usbVid = 0x0C45,
            usbPid = 0x8009,
            chipFlashOrigin = 0x0000_0000L,
            chipFlashTotalBytes = 256L * 1024L,
            appFlashOrigin = 0x0000_0000L,
            appFlashCeiling = 0x0004_0000L,
            reservedStorageTailBytes = 0L,
            uf2FamilyId = null,
            requiresArmVectorTableCheck = true,
        ),
        referenceBoard = "dittoKEYS/ak820-pro",
        matrixRows = 6,
        matrixCols = 15,
        peripheralsSummary = "6x15 matrix, knob encoder, SPI0 LCD, SPI1 16MB external flash, UART2 (115200) -> CH582F radio",
    )

    val AK820_PRO_CH582F: KeyboardMcuTarget = KeyboardMcuTarget(
        definition = BoardTargetDefinition(
            boardId = "ak820-pro-ch582f",
            chip = "CH582F",
            boardName = "AJAZZ AK820 Pro BLE Radio MCU (WCH CH582F RISC-V)",
            supportedCore = "riscv32-qingke-v4a-single-core",
            maturity = "qualified-tier1-strict-and-ci-emulated",
            memorySafetyClaim = "verified-kotl-whole-image-strict-standalone-ch582f",
            sdkName = "wch-ch58x",
            sdkVersion = "1.9.0",
            targetTriple = "riscv32-unknown-none-elf",
            cpu = "rv32imac",
            abi = "ilp32-little-endian-rv32imac",
            elfMachine = ThumbV6mElfAnalyzer.EM_RISCV,
            flashOrigin = 0x0000_0000L,
            flashSizeBytes = 448L * 1024L,
            sramOrigin = 0x2000_0000L,
            sramSizeBytes = 32L * 1024L,
            dmaBanks = listOf(
                DmaBankRange("CH582F_SRAM", 0x2000_0000L, 32L * 1024L),
            ),
            resetEntry = "_start",
            globalInitEntry = "kotl_init_globals",
            applicationEntry = "kotl_main",
            mainStackReservationBytes = 4096L,
            isrStackReservationBytes = 0L,
            isrEntryOverheadBytes = 144L,
            maxNestedIsrDepth = 1,
            isrHandlerMaxStackBytes = 0L,
            stackAlignmentBytes = 16L,
            boardReservedRamBytes = 2048L,
            gpioPinCount = 26,
            adcChannelCount = 8,
            onboardLedPin = 8,
            noFloat = true,
            pointerSizeBytes = 4L,
            pointerAlignmentBytes = 4L,
            maxStaticArrayLength = 1024,
            allowedIntrinsics = KeyboardMcuIntrinsics.ALL,
            storageContracts = KeyboardMcuIntrinsics.STORAGE_CONTRACTS,
            clangFlags = riscvNoFloatClangFlags("rv32imac"),
            forbiddenHeapSymbols = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
            forbiddenNoFloatPrefixes = Rp2350RiscvBoardProfile.forbiddenRiscvNoFloatPrefixes,
            buildModeLabel = "tier1-freestanding-riscv32-ch582f",
        ),
        bootloader = McuBootloaderSpec(
            bootloaderName = "wch-isp-rom",
            usbVid = 0x4348,
            usbPid = 0x55E0,
            chipFlashOrigin = 0x0000_0000L,
            chipFlashTotalBytes = 448L * 1024L,
            appFlashOrigin = 0x0000_0000L,
            appFlashCeiling = 0x0007_0000L,
            reservedStorageTailBytes = 0L,
            uf2FamilyId = null,
            requiresArmVectorTableCheck = false,
        ),
        referenceBoard = "dittoKEYS/ak820-pro (CH582F radio)",
        matrixRows = 0,
        matrixCols = 0,
        peripheralsSummary = "BLE 5.3 + 2.4GHz radio controller, UART2 host link (115200 8N1), 32 KiB SRAM, 448 KiB Flash",
    )

    val ALL: List<KeyboardMcuTarget> = listOf(
        DROP_CTRL_V1_SAMD51J18A,
        DROP_CTRL_V2_STM32F303,
        GMMK_PRO_REV1_STM32F303,
        GMMK_PRO_REV2_WB32F3G71,
        AK820_PRO_SN32F290,
        AK820_PRO_CH582F,
    )

    fun resolveByKey(key: String): KeyboardMcuTarget = when (key.trim().lowercase()) {
        "dropctrlv1", "drop-ctrl-v1", "drop-ctrl-v1-samd51j18a", "samd51j18a" -> DROP_CTRL_V1_SAMD51J18A
        "dropctrlv2", "drop-ctrl-v2", "drop-ctrl-v2-stm32f303" -> DROP_CTRL_V2_STM32F303
        "gmmkprorev1", "gmmk-pro-rev1", "gmmk-pro-rev1-stm32f303", "gmmk-pro-rev1-stm32f303xc" -> GMMK_PRO_REV1_STM32F303
        "gmmkprorev2", "gmmk-pro-rev2", "gmmk-pro-rev2-wb32f3g71", "wb32f3g71" -> GMMK_PRO_REV2_WB32F3G71
        "ak820pro", "ak820-pro", "ak820-pro-sn32f290", "sn32f290" -> AK820_PRO_SN32F290
        "ak820proradio", "ak820-pro-radio", "ak820-pro-ch582f", "ch582f" -> AK820_PRO_CH582F
        else -> throw IllegalArgumentException(
            "Unknown keyboard MCU target '$key'. Available targets: " +
                "dropCtrlV1, dropCtrlV2, gmmkProRev1, gmmkProRev2, ak820Pro, ak820ProRadio"
        )
    }
}
