package com.sunnychung.lib.multiplatform.kotlite.board.esp32

import com.sunnychung.lib.multiplatform.kotlite.compiler.storage.StorageMath

/**
 * FreeRTOS task stack depth unit convention.
 *
 * CRITICAL: ESP-IDF FreeRTOS (`xTaskCreate(..., usStackDepth, ...)`) interprets `usStackDepth`
 * in **BYTES** (`ESP_IDF_BYTES`), whereas upstream vanilla FreeRTOS interprets `usStackDepth`
 * in `StackType_t` **WORDS** (4 bytes each on RV32). Confusing these units silently under- or
 * over-allocates task stacks by 4x.
 */
enum class StackDepthUnit(val wireValue: String) {
    ESP_IDF_BYTES("esp-idf-bytes"),
    VANILLA_FREERTOS_WORDS("vanilla-freertos-words"),
}

/**
 * Verified FreeRTOS task stack budget for the Kotl application task under ESP-IDF v5.3.2 on ESP32-C3.
 *
 * Enforces:
 * - [sdkUnits] MUST be [StackDepthUnit.ESP_IDF_BYTES] (ESP-IDF `xTaskCreate` byte units).
 * - [configuredTaskStackBytes] MUST be `>= max(2048, alignUp16(verifiedKotlPeakStackBytes + sdkCallMarginBytes + rv32TrapOverheadBytes))`.
 * - [configuredTaskStackBytes] MUST be 16-byte aligned as required by the RISC-V ILP32 ABI (`rv32imc`).
 */
data class EspIdfTaskStackBudget(
    val verifiedKotlPeakStackBytes: Long,
    val sdkCallMarginBytes: Long = DEFAULT_SDK_CALL_MARGIN_BYTES,
    val rv32TrapOverheadBytes: Long = RV32_TRAP_OVERHEAD_BYTES,
    val configuredTaskStackBytes: Long,
    val sdkUnits: StackDepthUnit = StackDepthUnit.ESP_IDF_BYTES,
) {
    val requiredMinimumBytes: Long

    init {
        require(sdkUnits == StackDepthUnit.ESP_IDF_BYTES) {
            "ESP-IDF xTaskCreate takes stack depth in BYTES (${StackDepthUnit.ESP_IDF_BYTES.wireValue}), " +
                "not ${sdkUnits.wireValue}; refusing potentially 4x mis-scaled task stack configuration"
        }
        require(verifiedKotlPeakStackBytes >= 0L) {
            "verifiedKotlPeakStackBytes must be >= 0, got $verifiedKotlPeakStackBytes"
        }
        require(sdkCallMarginBytes >= 0L) {
            "sdkCallMarginBytes must be >= 0, got $sdkCallMarginBytes"
        }
        require(rv32TrapOverheadBytes >= RV32_TRAP_OVERHEAD_BYTES) {
            "rv32TrapOverheadBytes must be >= $RV32_TRAP_OVERHEAD_BYTES B (RV32IMC trap context), got $rv32TrapOverheadBytes"
        }
        require(configuredTaskStackBytes >= MINIMUM_TASK_STACK_BYTES) {
            "configuredTaskStackBytes ($configuredTaskStackBytes B) must be >= minimum $MINIMUM_TASK_STACK_BYTES B"
        }
        require((configuredTaskStackBytes % STACK_ALIGNMENT_BYTES) == 0L) {
            "configuredTaskStackBytes ($configuredTaskStackBytes B) must be $STACK_ALIGNMENT_BYTES-byte aligned for RV32IMC ILP32 ABI"
        }
        val rawRequired = StorageMath.checkedAdd(
            StorageMath.checkedAdd(verifiedKotlPeakStackBytes, sdkCallMarginBytes, null, "Kotl peak + ESP-IDF call margin"),
            rv32TrapOverheadBytes,
            null,
            "Kotl peak + ESP-IDF call margin + RV32 trap overhead",
        )
        val alignedRequired = StorageMath.checkedAlignUp(
            rawRequired,
            STACK_ALIGNMENT_BYTES,
            null,
            "ESP-IDF task stack 16-byte alignment",
        )
        requiredMinimumBytes = maxOf(MINIMUM_TASK_STACK_BYTES, alignedRequired)
        require(configuredTaskStackBytes >= requiredMinimumBytes) {
            "configuredTaskStackBytes ($configuredTaskStackBytes B) is below verified minimum " +
                "$requiredMinimumBytes B (kotlPeak=$verifiedKotlPeakStackBytes B + sdkMargin=$sdkCallMarginBytes B + rv32Trap=$rv32TrapOverheadBytes B)"
        }
    }

    val headroomBytes: Long
        get() = configuredTaskStackBytes - requiredMinimumBytes

    val unitClarification: String
        get() = "ESP-IDF xTaskCreate usStackDepth=$configuredTaskStackBytes bytes " +
            "(NOT ${configuredTaskStackBytes / 4L} vanilla FreeRTOS 32-bit words)"

    companion object {
        const val DEFAULT_SDK_CALL_MARGIN_BYTES: Long = 1536L
        const val RV32_TRAP_OVERHEAD_BYTES: Long = 144L
        const val MINIMUM_TASK_STACK_BYTES: Long = 2048L
        const val STACK_ALIGNMENT_BYTES: Long = 16L

        fun computeForVerifiedPeak(
            verifiedKotlPeakStackBytes: Long,
            sdkCallMarginBytes: Long = DEFAULT_SDK_CALL_MARGIN_BYTES,
            rv32TrapOverheadBytes: Long = RV32_TRAP_OVERHEAD_BYTES,
            configuredTaskStackBytes: Long? = null,
        ): EspIdfTaskStackBudget {
            require(verifiedKotlPeakStackBytes >= 0L) {
                "verifiedKotlPeakStackBytes must be >= 0, got $verifiedKotlPeakStackBytes"
            }
            require(sdkCallMarginBytes >= 0L) {
                "sdkCallMarginBytes must be >= 0, got $sdkCallMarginBytes"
            }
            require(rv32TrapOverheadBytes >= RV32_TRAP_OVERHEAD_BYTES) {
                "rv32TrapOverheadBytes must be >= $RV32_TRAP_OVERHEAD_BYTES B, got $rv32TrapOverheadBytes"
            }
            val rawRequired = StorageMath.checkedAdd(
                StorageMath.checkedAdd(verifiedKotlPeakStackBytes, sdkCallMarginBytes, null, "Kotl peak + SDK margin"),
                rv32TrapOverheadBytes,
                null,
                "Kotl peak + SDK margin + RV32 trap frame",
            )
            val alignedRequired = StorageMath.checkedAlignUp(
                rawRequired,
                STACK_ALIGNMENT_BYTES,
                null,
                "ESP-IDF task stack alignment",
            )
            val computed = maxOf(MINIMUM_TASK_STACK_BYTES, alignedRequired)
            return EspIdfTaskStackBudget(
                verifiedKotlPeakStackBytes = verifiedKotlPeakStackBytes,
                sdkCallMarginBytes = sdkCallMarginBytes,
                rv32TrapOverheadBytes = rv32TrapOverheadBytes,
                configuredTaskStackBytes = configuredTaskStackBytes ?: computed,
                sdkUnits = StackDepthUnit.ESP_IDF_BYTES,
            )
        }
    }
}

/**
 * Deterministic bounded-queue backpressure policy under sustained network load.
 */
enum class BackpressurePolicy(val wireValue: String) {
    REJECT_WITH_STATUS("reject-with-status"),
    DROP_NEWEST("drop-newest"),
    DROP_OLDEST("drop-oldest"),
}

/**
 * ESP32-C3 hardware memory capability pools (`MALLOC_CAP_INTERNAL`, `MALLOC_CAP_DMA`, `MALLOC_CAP_SPIRAM`).
 *
 * ESP32-C3 integrates 400 KiB of internal SRAM (with 16 KiB cache + ROM/IRAM reservations)
 * and has NO external PSRAM (`spiramBytes` MUST be `0L`).
 */
data class Esp32MemoryCapabilitiesBudget(
    val internalSramTotalBytes: Long = DEFAULT_INTERNAL_SRAM_TOTAL_BYTES,
    val internalDramAvailableBytes: Long = DEFAULT_INTERNAL_DRAM_AVAILABLE_BYTES,
    val dmaCapablePoolBytes: Long = DEFAULT_DMA_CAPABLE_POOL_BYTES,
    val spiramBytes: Long = 0L,
) {
    init {
        require(spiramBytes == 0L) {
            "ESP32-C3 has no external PSRAM; MALLOC_CAP_SPIRAM must be 0 bytes, got $spiramBytes"
        }
        require(internalSramTotalBytes > 0L) {
            "internalSramTotalBytes must be > 0, got $internalSramTotalBytes"
        }
        require(internalDramAvailableBytes in 1L..internalSramTotalBytes) {
            "internalDramAvailableBytes ($internalDramAvailableBytes) must be in 1..$internalSramTotalBytes"
        }
        require(dmaCapablePoolBytes in 0L..internalDramAvailableBytes) {
            "dmaCapablePoolBytes ($dmaCapablePoolBytes) must be in 0..$internalDramAvailableBytes"
        }
    }

    companion object {
        const val DEFAULT_INTERNAL_SRAM_TOTAL_BYTES: Long = 409_600L // 400 KiB total on-chip SRAM (16 KiB I-cache + 384 KiB D-bus SRAM1)
        const val DEFAULT_INTERNAL_DRAM_AVAILABLE_BYTES: Long = 327_680L // 320 KiB available DRAM after ROM/IRAM reservation
        const val DEFAULT_DMA_CAPABLE_POOL_BYTES: Long = 131_072L // 128 KiB GDMA-capable pool inside internal DRAM1
    }
}

/**
 * Separate accounting for external ESP-IDF v5.3.2 RTOS/Wi-Fi/lwIP/newlib heap usage.
 *
 * Kept strictly separated from verified Kotl application storage so application-only proofs
 * are NEVER extrapolated to whole-image leak freedom ([wholeImageLeakFreedomClaimed] is
 * enforced to always be `false`).
 */
data class Esp32ExternalSdkHeapAccounting(
    val excludedExternalComponents: List<String> = DEFAULT_EXCLUDED_COMPONENTS,
    val excludedExternalSymbolPrefixes: Set<String> = DEFAULT_EXCLUDED_SYMBOL_PREFIXES,
    val estimatedSdkHeapBytes: Long = DEFAULT_ESTIMATED_SDK_HEAP_BYTES,
    val wholeImageLeakFreedomClaimed: Boolean = WHOLE_IMAGE_LEAK_FREEDOM_CLAIMED,
) {
    init {
        require(!wholeImageLeakFreedomClaimed) {
            "wholeImageLeakFreedomClaimed MUST remain false for ESP-IDF v5.3.2 targets; " +
                "application-only Kotl proofs must never be extrapolated to external FreeRTOS/Wi-Fi/lwIP/newlib heap code"
        }
        require(excludedExternalComponents.isNotEmpty() && excludedExternalComponents.all { it.isNotBlank() }) {
            "excludedExternalComponents must explicitly list non-blank external ESP-IDF components"
        }
        require(excludedExternalSymbolPrefixes.isNotEmpty() && excludedExternalSymbolPrefixes.all { it.isNotBlank() }) {
            "excludedExternalSymbolPrefixes must be non-empty and contain no blank entries"
        }
        require(estimatedSdkHeapBytes >= 0L) {
            "estimatedSdkHeapBytes must be >= 0, got $estimatedSdkHeapBytes"
        }
    }

    companion object {
        const val WHOLE_IMAGE_LEAK_FREEDOM_CLAIMED: Boolean = false
        /**
         * Residual non-buffer, non-stack ESP-IDF heap pool (FreeRTOS TCBs/queues, esp_event,
         * esp_netif, newlib control structs), disjoint from the itemized task stacks and
         * Wi-Fi/lwIP packet buffers in [Esp32SubsystemAccounting].
         */
        const val DEFAULT_ESTIMATED_SDK_HEAP_BYTES: Long = 98_304L

        val DEFAULT_EXCLUDED_COMPONENTS: List<String> = listOf(
            "freertos (ESP-IDF v5.3.2)",
            "esp_wifi (ESP-IDF v5.3.2)",
            "lwip (ESP-IDF v5.3.2)",
            "esp_netif (ESP-IDF v5.3.2)",
            "esp_event (ESP-IDF v5.3.2)",
            "newlib-nano (ESP-IDF v5.3.2)",
        )

        val DEFAULT_EXCLUDED_SYMBOL_PREFIXES: Set<String> = setOf(
            "esp_",
            "wifi_",
            "lwip_",
            "vTask",
            "xTask",
            "xQueue",
            "pvPort",
            "vPort",
            "heap_caps_",
        )
    }
}

/**
 * Complete ESP32-C3 subsystem RAM accounting spanning:
 * - Verified Kotl static RAM (`.data` + `.bss` + dedicated scratch)
 * - FreeRTOS task stacks in ESP-IDF byte units (`kotl_app`, `idle`, `tcpip`, `wifi`, `sys_event`)
 * - Wi-Fi radio RX/TX and lwIP network buffers
 * - Bounded driver callback slots & fixed-capacity outbound event queue with explicit backpressure
 * - Separate external ESP-IDF SDK/RTOS heap pool ([sdkHeapAccounting])
 *
 * Fails closed if the combined DRAM footprint exceeds [Esp32MemoryCapabilitiesBudget.internalDramAvailableBytes].
 */
data class Esp32SubsystemAccounting(
    val kotlStaticRamBytes: Long,
    val taskStackBudget: EspIdfTaskStackBudget,
    val idleTaskStackBytes: Long = DEFAULT_IDLE_TASK_STACK_BYTES,
    val tcpipTaskStackBytes: Long = DEFAULT_TCPIP_TASK_STACK_BYTES,
    val wifiTaskStackBytes: Long = DEFAULT_WIFI_TASK_STACK_BYTES,
    val sysEventTaskStackBytes: Long = DEFAULT_SYS_EVENT_TASK_STACK_BYTES,
    val wifiStaticRxBuffersBytes: Long = DEFAULT_WIFI_STATIC_RX_BUFFERS_BYTES,
    val wifiDynamicRxBuffersMaxBytes: Long = DEFAULT_WIFI_DYNAMIC_RX_BUFFERS_MAX_BYTES,
    val wifiTxBuffersBytes: Long = DEFAULT_WIFI_TX_BUFFERS_BYTES,
    val lwipNetworkBuffersBytes: Long = DEFAULT_LWIP_NETWORK_BUFFERS_BYTES,
    val maxDriverCallbackSlots: Int = 0,
    val boundedEventQueueCapacity: Int = DEFAULT_EVENT_QUEUE_CAPACITY,
    val eventQueueEntryBytes: Long = DEFAULT_EVENT_QUEUE_ENTRY_BYTES,
    val backpressurePolicy: BackpressurePolicy = BackpressurePolicy.REJECT_WITH_STATUS,
    val memoryCapabilities: Esp32MemoryCapabilitiesBudget = Esp32MemoryCapabilitiesBudget(),
    val sdkHeapAccounting: Esp32ExternalSdkHeapAccounting = Esp32ExternalSdkHeapAccounting(),
    /** True when [kotlStaticRamBytes] comes from a linked ELF whose `.bss` already contains the bounded event queue. */
    val queueIncludedInStaticRam: Boolean = false,
) {
    val kotlAppTaskStackBytes: Long
        get() = taskStackBudget.configuredTaskStackBytes

    val totalRtosTaskStacksBytes: Long
    val totalWifiDmaBuffersBytes: Long
    val totalRadioAndNetBuffersBytes: Long
    val boundedEventQueueBytes: Long
    /** Verified Kotl application static RAM excluding the runtime bridge's bounded event queue (single-assignment). */
    val kotlNonQueueStaticRamBytes: Long
    val totalAccountedDramBytes: Long
    val dramHeadroomBytes: Long
    val dmaPoolHeadroomBytes: Long

    init {
        require(kotlStaticRamBytes >= 0L) { "kotlStaticRamBytes must be >= 0" }
        require(idleTaskStackBytes >= 0L) { "idleTaskStackBytes must be >= 0" }
        require(tcpipTaskStackBytes >= 0L) { "tcpipTaskStackBytes must be >= 0" }
        require(wifiTaskStackBytes >= 0L) { "wifiTaskStackBytes must be >= 0" }
        require(sysEventTaskStackBytes >= 0L) { "sysEventTaskStackBytes must be >= 0" }
        require(wifiStaticRxBuffersBytes >= 0L) { "wifiStaticRxBuffersBytes must be >= 0" }
        require(wifiDynamicRxBuffersMaxBytes >= 0L) { "wifiDynamicRxBuffersMaxBytes must be >= 0" }
        require(wifiTxBuffersBytes >= 0L) { "wifiTxBuffersBytes must be >= 0" }
        require(lwipNetworkBuffersBytes >= 0L) { "lwipNetworkBuffersBytes must be >= 0" }
        require(maxDriverCallbackSlots >= 0) { "maxDriverCallbackSlots must be >= 0" }
        require(boundedEventQueueCapacity >= 1) { "boundedEventQueueCapacity must be >= 1" }
        require(eventQueueEntryBytes >= 8L) { "eventQueueEntryBytes must be >= 8" }

        var taskSum = StorageMath.checkedAdd(kotlAppTaskStackBytes, idleTaskStackBytes, null, "FreeRTOS stacks")
        taskSum = StorageMath.checkedAdd(taskSum, tcpipTaskStackBytes, null, "FreeRTOS stacks")
        taskSum = StorageMath.checkedAdd(taskSum, wifiTaskStackBytes, null, "FreeRTOS stacks")
        taskSum = StorageMath.checkedAdd(taskSum, sysEventTaskStackBytes, null, "FreeRTOS stacks")
        totalRtosTaskStacksBytes = taskSum

        // H2: Wi-Fi RX/TX buffers require MALLOC_CAP_DMA; enforce against memoryCapabilities.dmaCapablePoolBytes!
        var wifiDmaSum = StorageMath.checkedAdd(wifiStaticRxBuffersBytes, wifiDynamicRxBuffersMaxBytes, null, "Wi-Fi DMA RX buffers")
        wifiDmaSum = StorageMath.checkedAdd(wifiDmaSum, wifiTxBuffersBytes, null, "Wi-Fi DMA RX+TX buffers")
        totalWifiDmaBuffersBytes = wifiDmaSum
        require(totalWifiDmaBuffersBytes <= memoryCapabilities.dmaCapablePoolBytes) {
            "ESP32-C3 DMA-backed Wi-Fi buffers ($totalWifiDmaBuffersBytes B) exceed MALLOC_CAP_DMA pool " +
                "(${memoryCapabilities.dmaCapablePoolBytes} B) by ${totalWifiDmaBuffersBytes - memoryCapabilities.dmaCapablePoolBytes} byte(s)"
        }
        dmaPoolHeadroomBytes = memoryCapabilities.dmaCapablePoolBytes - totalWifiDmaBuffersBytes

        totalRadioAndNetBuffersBytes = StorageMath.checkedAdd(
            totalWifiDmaBuffersBytes,
            lwipNetworkBuffersBytes,
            null,
            "Wi-Fi + lwIP buffers",
        )

        boundedEventQueueBytes = StorageMath.checkedMul(
            boundedEventQueueCapacity.toLong(),
            eventQueueEntryBytes,
            null,
            "bounded event queue",
        )

        // H2: Single-assignment accounting — never double-count the event queue when already present in ELF .bss!
        kotlNonQueueStaticRamBytes = if (queueIncludedInStaticRam) {
            (kotlStaticRamBytes - boundedEventQueueBytes).coerceAtLeast(0L)
        } else {
            kotlStaticRamBytes
        }

        var total = StorageMath.checkedAdd(kotlNonQueueStaticRamBytes, totalRtosTaskStacksBytes, null, "ESP32-C3 DRAM")
        total = StorageMath.checkedAdd(total, totalRadioAndNetBuffersBytes, null, "ESP32-C3 DRAM")
        total = StorageMath.checkedAdd(total, boundedEventQueueBytes, null, "ESP32-C3 DRAM")
        total = StorageMath.checkedAdd(total, sdkHeapAccounting.estimatedSdkHeapBytes, null, "ESP32-C3 DRAM + residual SDK heap")
        totalAccountedDramBytes = total

        require(totalAccountedDramBytes <= memoryCapabilities.internalDramAvailableBytes) {
            "ESP32-C3 accounted DRAM ($totalAccountedDramBytes B = kotlStatic:$kotlNonQueueStaticRamBytes + " +
                "rtosStacks:$totalRtosTaskStacksBytes + radioNet:$totalRadioAndNetBuffersBytes + " +
                "eventQueue:$boundedEventQueueBytes + residualSdkHeap:${sdkHeapAccounting.estimatedSdkHeapBytes}) " +
                "exceeds available internal DRAM (${memoryCapabilities.internalDramAvailableBytes} B) " +
                "by ${totalAccountedDramBytes - memoryCapabilities.internalDramAvailableBytes} byte(s)"
        }
        dramHeadroomBytes = memoryCapabilities.internalDramAvailableBytes - totalAccountedDramBytes
    }

    companion object {
        const val DEFAULT_IDLE_TASK_STACK_BYTES: Long = 1536L
        const val DEFAULT_TCPIP_TASK_STACK_BYTES: Long = 3072L
        const val DEFAULT_WIFI_TASK_STACK_BYTES: Long = 3584L
        const val DEFAULT_SYS_EVENT_TASK_STACK_BYTES: Long = 2304L

        const val DEFAULT_WIFI_STATIC_RX_BUFFERS_BYTES: Long = 10L * 1600L // 16,000 B
        const val DEFAULT_WIFI_DYNAMIC_RX_BUFFERS_MAX_BYTES: Long = 16L * 1600L // 25,600 B
        const val DEFAULT_WIFI_TX_BUFFERS_BYTES: Long = 16L * 1600L // 25,600 B
        const val DEFAULT_LWIP_NETWORK_BUFFERS_BYTES: Long = 24_576L // 24 KiB

        const val DEFAULT_EVENT_QUEUE_CAPACITY: Int = 16
        /** Matches C struct `kotl_esp32_net_msg_t { int32_t topic_id; int32_t payload_value; }` (8 bytes). */
        const val DEFAULT_EVENT_QUEUE_ENTRY_BYTES: Long = 8L
    }
}
