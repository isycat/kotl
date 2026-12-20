package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.compiler.IntrinsicContract
import com.sunnychung.lib.multiplatform.kotlite.compiler.IrType
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.ParamAccessMode
import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageBindingContract

/**
 * Deterministic network event codes returned by `netPollEvent()` (`kotl_esp32_net_poll_event`)
 * across the Kotl interpreter simulator, Desktop C11 harness, Tier 1 RV32IMC stub, and ESP-IDF v5.3.2 runtime.
 */
object Esp32NetEventCode {
    const val NONE: Int = 0
    const val CONNECTED: Int = 1
    const val DISCONNECTED: Int = 2
    const val MSG_RX: Int = 3
    const val QUEUE_DRAINED: Int = 4
}

/**
 * Allowlisted native intrinsic contracts for the ESP32-C3 (`ESP32-C3-DevKitM-1`, ESP-IDF v5.3.2)
 * board target covering Wi-Fi connectivity, reconnects, bounded zero-heap queue backpressure,
 * GPIO (`0..21`), millisecond timers, task watchdog feeding, and deterministic trace events.
 */
object Esp32Intrinsics {

    val WIFI_CONNECTED: IntrinsicContract = IntrinsicContract(
        id = "esp32.wifiConnected",
        kotlinName = "wifiConnected",
        cSymbol = "kotl_esp32_wifi_connected",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.BOOL,
        hasSideEffects = true,
        description = "Query whether ESP32-C3 Wi-Fi station link is currently connected",
    )

    val WIFI_RECONNECT: IntrinsicContract = IntrinsicContract(
        id = "esp32.wifiReconnect",
        kotlinName = "wifiReconnect",
        cSymbol = "kotl_esp32_wifi_reconnect",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.BOOL,
        hasSideEffects = true,
        description = "Trigger a bounded ESP32-C3 Wi-Fi station reconnect attempt",
    )

    val NET_TRY_ENQUEUE: IntrinsicContract = IntrinsicContract(
        id = "esp32.netTryEnqueue",
        kotlinName = "netTryEnqueue",
        cSymbol = "kotl_esp32_net_try_enqueue",
        paramTypes = listOf(IrType.I32, IrType.I32),
        paramNames = listOf("topicId", "payloadValue"),
        returnType = IrType.BOOL,
        hasSideEffects = true,
        description = "Attempt zero-heap enqueue into the fixed-capacity outbound ring buffer; returns false on backpressure",
    )

    val NET_POLL_EVENT: IntrinsicContract = IntrinsicContract(
        id = "esp32.netPollEvent",
        kotlinName = "netPollEvent",
        cSymbol = "kotl_esp32_net_poll_event",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.I32,
        hasSideEffects = true,
        description = "Poll next deterministic network event code (0=NONE, 1=CONNECTED, 2=DISCONNECTED, 3=MSG_RX, 4=QUEUE_DRAINED)",
    )

    val NET_QUEUE_DEPTH: IntrinsicContract = IntrinsicContract(
        id = "esp32.netQueueDepth",
        kotlinName = "netQueueDepth",
        cSymbol = "kotl_esp32_net_queue_depth",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.I32,
        hasSideEffects = true,
        description = "Read current occupancy of the bounded ESP32-C3 outbound ring buffer",
    )

    val GPIO_SET: IntrinsicContract = IntrinsicContract(
        id = "esp32.gpioSet",
        kotlinName = "gpioSet",
        cSymbol = "kotl_esp32_gpio_set",
        paramTypes = listOf(IrType.I32, IrType.BOOL),
        paramNames = listOf("pin", "high"),
        returnType = IrType.UNIT,
        hasSideEffects = true,
        description = "Drive ESP32-C3 GPIO pin (0..21) high (true) or low (false)",
    )

    val SLEEP_MS: IntrinsicContract = IntrinsicContract(
        id = "esp32.sleepMs",
        kotlinName = "sleepMs",
        cSymbol = "kotl_esp32_sleep_ms",
        paramTypes = listOf(IrType.I32),
        paramNames = listOf("ms"),
        returnType = IrType.UNIT,
        hasSideEffects = true,
        description = "Yield/delay the Kotl FreeRTOS task for ms milliseconds",
    )

    val TICKS_MS: IntrinsicContract = IntrinsicContract(
        id = "esp32.ticksMs",
        kotlinName = "ticksMs",
        cSymbol = "kotl_esp32_ticks_ms",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.I32,
        hasSideEffects = true,
        description = "Read monotonic millisecond counter from esp_timer / systimer",
    )

    val WATCHDOG_FEED: IntrinsicContract = IntrinsicContract(
        id = "esp32.watchdogFeed",
        kotlinName = "watchdogFeed",
        cSymbol = "kotl_esp32_watchdog_feed",
        paramTypes = emptyList(),
        paramNames = emptyList(),
        returnType = IrType.UNIT,
        hasSideEffects = true,
        description = "Reset/feed the ESP-IDF task watchdog timer for the Kotl application task",
    )

    val TRACE_EVENT: IntrinsicContract = IntrinsicContract(
        id = "esp32.traceEvent",
        kotlinName = "traceEvent",
        cSymbol = "kotl_esp32_trace_event",
        paramTypes = listOf(IrType.I32, IrType.I32),
        paramNames = listOf("tag", "value"),
        returnType = IrType.UNIT,
        hasSideEffects = true,
        description = "Emit a deterministic (tag, value) trace record without heap allocation",
    )

    val ALL: List<IntrinsicContract> = listOf(
        WIFI_CONNECTED,
        WIFI_RECONNECT,
        NET_TRY_ENQUEUE,
        NET_POLL_EVENT,
        NET_QUEUE_DEPTH,
        GPIO_SET,
        SLEEP_MS,
        TICKS_MS,
        WATCHDOG_FEED,
        TRACE_EVENT,
    )

    val ESP32C3_CORE: List<IntrinsicContract> = ALL
}

/**
 * Reviewed, versioned Phase 6/9 [StorageBindingContract] entries for all ESP32-C3 board intrinsics.
 *
 * Every contract declares zero Kotl-side heap allocation (`allocatesNativeHeap = false`),
 * zero retained pointers, and explicit conservative stack frame bounds. External ESP-IDF
 * FreeRTOS/Wi-Fi/lwIP/newlib heap behavior is accounted separately under `APPLICATION_ONLY` scope.
 */
object Esp32StorageContracts {

    val WIFI_CONNECTED: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.WIFI_CONNECTED.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.WIFI_CONNECTED.cSymbol,
        paramModes = emptyList(),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 32L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 1L,
        description = "Read atomic Wi-Fi station connection flag; zero heap allocation, no retained pointers.",
    )

    val WIFI_RECONNECT: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.WIFI_RECONNECT.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.WIFI_RECONNECT.cSymbol,
        paramModes = emptyList(),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 64L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 1L,
        description = "Request ESP-IDF Wi-Fi reconnect; Kotl bridge allocates zero heap (external esp_wifi heap tracked separately).",
    )

    val NET_TRY_ENQUEUE: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.NET_TRY_ENQUEUE.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.NET_TRY_ENQUEUE.cSymbol,
        paramModes = listOf(ParamAccessMode.READ, ParamAccessMode.READ),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 48L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 1L,
        description = "Bounded fixed-capacity ring buffer enqueue; returns false on full backpressure with zero heap allocation.",
    )

    val NET_POLL_EVENT: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.NET_POLL_EVENT.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.NET_POLL_EVENT.cSymbol,
        paramModes = emptyList(),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 32L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 4L,
        description = "Non-blocking poll of bounded network event state; returns scalar event code.",
    )

    val NET_QUEUE_DEPTH: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.NET_QUEUE_DEPTH.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.NET_QUEUE_DEPTH.cSymbol,
        paramModes = emptyList(),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 4L,
        description = "Read current depth of bounded outbound ring buffer; returns scalar Int.",
    )

    val GPIO_SET: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.GPIO_SET.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.GPIO_SET.cSymbol,
        paramModes = listOf(ParamAccessMode.READ, ParamAccessMode.READ),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 24L,
        reentrant = false,
        mayFault = false,
        description = "Synchronous ESP32-C3 GPIO (pins 0..21) output write; no retained pointers or heap allocation.",
    )

    val SLEEP_MS: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.SLEEP_MS.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.SLEEP_MS.cSymbol,
        paramModes = listOf(ParamAccessMode.READ),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 32L,
        reentrant = false,
        mayFault = false,
        description = "Synchronous FreeRTOS vTaskDelay / systimer sleep; scalar ms parameter only.",
    )

    val TICKS_MS: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.TICKS_MS.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.TICKS_MS.cSymbol,
        paramModes = emptyList(),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 16L,
        reentrant = false,
        mayFault = false,
        outputMaxBytes = 4L,
        description = "Read monotonic millisecond counter; returns scalar Int.",
    )

    val WATCHDOG_FEED: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.WATCHDOG_FEED.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.WATCHDOG_FEED.cSymbol,
        paramModes = emptyList(),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 24L,
        reentrant = false,
        mayFault = false,
        description = "Feed/reset ESP-IDF task watchdog timer; no heap allocation or retained pointers.",
    )

    val TRACE_EVENT: StorageBindingContract = StorageBindingContract(
        bindingId = Esp32Intrinsics.TRACE_EVENT.id,
        contractVersion = 1,
        cSymbol = Esp32Intrinsics.TRACE_EVENT.cSymbol,
        paramModes = listOf(ParamAccessMode.READ, ParamAccessMode.READ),
        allocatesNativeHeap = false,
        modeled = true,
        stackBytes = 32L,
        reentrant = false,
        mayFault = false,
        description = "Deterministic scalar (tag, value) trace sink; zero heap allocation.",
    )

    val ALL: Map<String, StorageBindingContract> = linkedMapOf(
        WIFI_CONNECTED.bindingId to WIFI_CONNECTED,
        WIFI_RECONNECT.bindingId to WIFI_RECONNECT,
        NET_TRY_ENQUEUE.bindingId to NET_TRY_ENQUEUE,
        NET_POLL_EVENT.bindingId to NET_POLL_EVENT,
        NET_QUEUE_DEPTH.bindingId to NET_QUEUE_DEPTH,
        GPIO_SET.bindingId to GPIO_SET,
        SLEEP_MS.bindingId to SLEEP_MS,
        TICKS_MS.bindingId to TICKS_MS,
        WATCHDOG_FEED.bindingId to WATCHDOG_FEED,
        TRACE_EVENT.bindingId to TRACE_EVENT,
    )

    val ESP32C3_CORE: Map<String, StorageBindingContract> = ALL
}
