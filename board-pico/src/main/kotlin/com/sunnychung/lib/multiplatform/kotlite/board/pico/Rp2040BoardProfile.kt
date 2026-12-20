package com.sunnychung.lib.multiplatform.kotlite.board.pico

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.StandardBoardIntrinsics

/**
 * Pinned Raspberry Pi Pico (RP2040) target profile for the Phase 5 native prototype.
 *
 * Explicitly scoped as `experimental-phase5-prototype` with NO general memory-safety or
 * whole-image certification claims yet (those belong to Phases 6 and 8).
 */
object Rp2040BoardProfile {
    const val BOARD_ID: String = "rp2040-pico"
    const val MATURITY: String = "experimental-phase5-prototype"
    const val MEMORY_SAFETY_CLAIM: String = "none-phase5-prototype-only"
    const val TARGET_TRIPLE: String = "thumbv6m-none-eabi"
    const val CPU: String = "cortex-m0plus"
    const val ABI: String = "ilp32-little-endian-thumb1"
    const val PICO_SDK_TARGET_VERSION: String = "1.5.0"

    const val FLASH_ORIGIN: Long = 0x1000_0000L
    const val FLASH_SIZE_BYTES: Long = 2L * 1024L * 1024L // 2 MiB external QSPI flash
    const val SRAM_ORIGIN: Long = 0x2000_0000L
    const val SRAM_SIZE_BYTES: Long = 264L * 1024L // 264 KiB on-chip SRAM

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
        "printf",
        "sprintf",
        "snprintf",
        "vprintf",
        "vfprintf",
        "puts",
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
}
