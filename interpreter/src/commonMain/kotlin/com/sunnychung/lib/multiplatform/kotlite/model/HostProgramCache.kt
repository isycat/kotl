package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind

/**
 * Bounded per-host admission gate and LRU program cache keyed strictly by environment fingerprint,
 * canonical source content digest, and filename (never trusting tenant-supplied cache keys).
 */
class HostProgramCache<V : Any>(val limits: HostAdmissionLimits = HostAdmissionLimits.defaults()) {
    private data class CacheKey(
        val envFingerprint: String,
        val sourceDigest: String,
        val filename: String,
        val source: String,
    )
    private data class Entry<V>(val key: CacheKey, val value: V, val estimatedBytes: Long, var pinned: Boolean)

    private val lock = PlatformLock()
    private val entries = LinkedHashMap<CacheKey, Entry<V>>()
    private var usedBytes: Long = 0L
    private var activeChecks: Int = 0

    data class Stats(val entryCount: Int, val usedBytes: Long, val activeChecks: Int)

    fun stats(): Stats = lock.withLock { Stats(entries.size, usedBytes, activeChecks) }

    /**
     * Executes [block] under the bounded concurrent-check admission limit.
     * Throws [ExecutionLimitException] with [LimitKind.FRONTEND_BUDGET] if active checks exceed [limits.maxConcurrentChecks].
     */
    fun <R> withCheckPermit(position: SourcePosition = SourcePosition.NONE, block: () -> R): R {
        lock.withLock {
            if (activeChecks >= limits.maxConcurrentChecks) {
                throw ExecutionLimitException(
                    "concurrent checks exceed host admission limit of ${limits.maxConcurrentChecks}",
                    position,
                    LimitKind.FRONTEND_BUDGET,
                )
            }
            activeChecks++
        }
        return try {
            block()
        } finally {
            lock.withLock {
                if (activeChecks > 0) activeChecks--
            }
        }
    }

    fun get(environment: ExecutionEnvironment, filename: String, source: String): V? = lock.withLock {
        val key = CacheKey(environment.policyFingerprint, computeFingerprint(source), filename, source)
        val entry = entries.remove(key) ?: return@withLock null
        entries[key] = entry // refresh LRU order
        entry.value
    }

    /**
     * Reserves cache bytes before storing [value]. Evicts unpinned LRU entries to fit;
     * returns false and refuses admission (without evicting existing entries) if pinned entries
     * or budget caps prevent storing [estimatedBytes].
     */
    fun put(
        environment: ExecutionEnvironment,
        filename: String,
        source: String,
        estimatedBytes: Long,
        value: V,
        pinned: Boolean = false,
    ): Boolean = lock.withLock {
        require(estimatedBytes >= 0L) { "estimatedBytes must be non-negative" }
        if (limits.maxCachedEntries == 0 || estimatedBytes > limits.maxCacheBytes) {
            return@withLock false
        }
        val key = CacheKey(environment.policyFingerprint, computeFingerprint(source), filename, source)
        val existing = entries[key]
        val baseCount = entries.size - (if (existing != null) 1 else 0)
        val baseBytes = usedBytes - (existing?.estimatedBytes ?: 0L)

        // Pre-check whether evicting unpinned entries can satisfy both count and byte caps before mutating state.
        var evictableCount = 0
        var reclaimableBytes = 0L
        for (entry in entries.values) {
            if (entry.key != key && !entry.pinned) {
                evictableCount++
                reclaimableBytes += entry.estimatedBytes
            }
        }
        val minCountAfterEvict = baseCount - evictableCount
        val minBytesAfterEvict = baseBytes - reclaimableBytes
        if (minCountAfterEvict >= limits.maxCachedEntries || estimatedBytes > limits.maxCacheBytes - minBytesAfterEvict) {
            return@withLock false
        }

        if (existing != null) {
            entries.remove(key)
            usedBytes -= existing.estimatedBytes
        }
        while (entries.size >= limits.maxCachedEntries || estimatedBytes > limits.maxCacheBytes - usedBytes) {
            val victim = entries.values.firstOrNull { !it.pinned } ?: break
            entries.remove(victim.key)
            usedBytes -= victim.estimatedBytes
        }
        entries[key] = Entry(key, value, estimatedBytes, pinned)
        usedBytes += estimatedBytes
        true
    }

    fun unpin(environment: ExecutionEnvironment, filename: String, source: String) = lock.withLock {
        val key = CacheKey(environment.policyFingerprint, computeFingerprint(source), filename, source)
        entries[key]?.pinned = false
    }

    fun clear() = lock.withLock {
        entries.clear()
        usedBytes = 0L
    }
}
