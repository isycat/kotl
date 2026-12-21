package com.sunnychung.lib.multiplatform.kotlite.board.mcus

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.ParamAccessMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract

/**
 * Hardware-agnostic keyboard & general-purpose MCU board intrinsics shared across Drop CTRL
 * (`ATSAMD51J18A`, `STM32F303`), GMMK Pro (`STM32F303`, `WB32F3G71`), and AK820 Pro
 * (`SN32F290`, `CH582F`) profiles.
 */
object KeyboardMcuIntrinsics {
    val MATRIX_SCAN_ROW = IntrinsicContract(
        id = "board.matrixScanRow",
        kotlinName = "matrixScanRow",
        cSymbol = "kotl_kbd_matrix_scan_row",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("row"),
        returnType = IrType.I32,
    )

    val HID_SEND_REPORT = IntrinsicContract(
        id = "board.hidSendReport",
        kotlinName = "hidSendReport",
        cSymbol = "kotl_kbd_hid_send_report",
        paramTypes = listOf(IrType.I32, IrType.I32, IrType.I32),
        paramNames = listOf("mods", "key0", "key1"),
        returnType = IrType.BOOL,
    )

    val LED_SET_RGB = IntrinsicContract(
        id = "board.ledSetRgb",
        kotlinName = "ledSetRgb",
        cSymbol = "kotl_kbd_led_set_rgb",
        paramTypes = listOf(IrType.I32, IrType.I32, IrType.I32, IrType.I32),
        paramNames = listOf("index", "r", "g", "b"),
        returnType = IrType.UNIT,
    )

    val UART_SEND_BYTE = IntrinsicContract(
        id = "board.uartSendByte",
        kotlinName = "uartSendByte",
        cSymbol = "kotl_kbd_uart_send_byte",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("byteVal"),
        returnType = IrType.BOOL,
    )

    val ADC_READ_RAW = IntrinsicContract(
        id = "board.adcReadRaw",
        kotlinName = "adcReadRaw",
        cSymbol = "kotl_kbd_adc_read_raw",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("channel"),
        returnType = IrType.I32,
    )

    val TICKS_US = IntrinsicContract(
        id = "board.ticksUs",
        kotlinName = "ticksUs",
        cSymbol = "kotl_kbd_ticks_us",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.I32,
    )

    val SLEEP_US = IntrinsicContract(
        id = "board.sleepUs",
        kotlinName = "sleepUs",
        cSymbol = "kotl_kbd_sleep_us",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("us"),
        returnType = IrType.UNIT,
    )

    val WATCHDOG_FEED = IntrinsicContract(
        id = "board.watchdogFeed",
        kotlinName = "watchdogFeed",
        cSymbol = "kotl_kbd_watchdog_feed",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.UNIT,
    )

    val TRACE_EVENT = IntrinsicContract(
        id = "board.traceEvent",
        kotlinName = "traceEvent",
        cSymbol = "kotl_kbd_trace_event",
        paramTypes = listOf(IrType.I32, IrType.I32),
        paramNames = listOf("tag", "value"),
        returnType = IrType.UNIT,
    )

    val ALL: List<IntrinsicContract> = listOf(
        MATRIX_SCAN_ROW,
        HID_SEND_REPORT,
        LED_SET_RGB,
        UART_SEND_BYTE,
        ADC_READ_RAW,
        TICKS_US,
        SLEEP_US,
        WATCHDOG_FEED,
        TRACE_EVENT,
    )

    val STORAGE_CONTRACTS: Map<String, StorageBindingContract> = ALL.associate { c ->
        c.id to StorageBindingContract(
            bindingId = c.id,
            contractVersion = 1,
            cSymbol = c.cSymbol,
            paramModes = List(c.paramTypes.size) { ParamAccessMode.READ },
            retainedParamIndices = emptySet(),
            allocatesNativeHeap = false,
            modeled = true,
            stackBytes = 16L,
            reentrant = false,
            mayFault = false,
            description = "Synchronous bare-metal keyboard MCU intrinsic '${c.id}'; no retained references or heap allocation.",
        )
    }
}
