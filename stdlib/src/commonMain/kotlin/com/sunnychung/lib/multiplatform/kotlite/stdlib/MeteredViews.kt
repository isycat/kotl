package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.util.wrapPrimitiveValueAsRuntimeValue

/** Iterator wrapper charging host work per element read and checking abort/cancellation. */
internal class MeteredIterator<T>(
    private val delegate: Iterator<T>,
    private val interpreter: Interpreter,
) : Iterator<T> {
    override fun hasNext(): Boolean {
        interpreter.checkExecutionAllowed()
        return delegate.hasNext()
    }

    override fun next(): T {
        interpreter.chargeHostWork(1L)
        return delegate.next()
    }
}

/** Lazy, zero-copy metered Iterable view over a host iterable of runtime values. */
internal class MeteredIterableView<T>(
    internal val delegate: Iterable<*>,
    private val interpreter: Interpreter,
    private val transform: (Any?) -> T,
) : Iterable<T> {
    override fun iterator(): Iterator<T> {
        val it = delegate.iterator()
        return object : Iterator<T> {
            override fun hasNext(): Boolean {
                interpreter.checkExecutionAllowed()
                return it.hasNext()
            }

            override fun next(): T {
                interpreter.chargeHostWork(1L)
                return transform(it.next())
            }
        }
    }
}

/** Lazy, zero-copy metered Collection view preserving O(1) size while metering iteration. */
internal class MeteredCollectionView<T>(
    internal val delegate: Collection<*>,
    private val interpreter: Interpreter,
    private val transform: (Any?) -> T,
) : AbstractCollection<T>() {
    override val size: Int get() = delegate.size

    override fun iterator(): Iterator<T> {
        val it = delegate.iterator()
        return object : Iterator<T> {
            override fun hasNext(): Boolean {
                interpreter.checkExecutionAllowed()
                return it.hasNext()
            }

            override fun next(): T {
                interpreter.chargeHostWork(1L)
                return transform(it.next())
            }
        }
    }
}

/** Lazy, zero-copy metered List view preserving O(1) size and random access while metering reads and iteration. */
internal class MeteredListView<T>(
    internal val delegate: List<*>,
    private val interpreter: Interpreter,
    private val transform: (Any?) -> T,
) : AbstractList<T>(), RandomAccess {
    override val size: Int get() = delegate.size

    override fun get(index: Int): T {
        interpreter.chargeHostWork(1L)
        return transform(delegate[index])
    }

    override fun iterator(): Iterator<T> {
        val it = delegate.iterator()
        return object : Iterator<T> {
            override fun hasNext(): Boolean {
                interpreter.checkExecutionAllowed()
                return it.hasNext()
            }

            override fun next(): T {
                interpreter.chargeHostWork(1L)
                return transform(it.next())
            }
        }
    }
}

/** Lazy, zero-materialization metered view over a PrimitiveIterable (e.g. IntRange, LongRange). */
internal class MeteredPrimitiveIterableView<T>(
    internal val delegate: Iterable<*>,
    private val elementType: DataType,
    private val interpreter: Interpreter,
    private val transform: (RuntimeValue) -> T,
) : Iterable<T> {
    override fun iterator(): Iterator<T> {
        val it = delegate.iterator()
        return object : Iterator<T> {
            override fun hasNext(): Boolean {
                interpreter.checkExecutionAllowed()
                return it.hasNext()
            }

            override fun next(): T {
                interpreter.chargeHostWork(1L)
                val raw = it.next()
                val wrapped = wrapPrimitiveValueAsRuntimeValue(raw, elementType, interpreter.symbolTable())
                return transform(wrapped)
            }
        }
    }
}

/**
 * Unified flat list view supporting arbitrary interleavings of `asReversed()` and `subList()`
 * in strictly constant depth = 1, preventing wrapper-stacking host StackOverflowError.
 */
internal class FlatListSlice<T>(
    internal val base: List<T>,
    internal val offset: Int,
    override val size: Int,
    internal val reversed: Boolean,
) : AbstractList<T>(), RandomAccess {
    override fun get(index: Int): T {
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("Index $index out of bounds for length $size")
        val target = if (reversed) offset + size - 1 - index else offset + index
        return base[target]
    }
}

internal class MeteredSequenceWrapper(
    val delegate: Sequence<RuntimeValue>,
    val interpreter: Interpreter,
    val depth: Int,
) : Sequence<RuntimeValue> {
    override fun iterator(): Iterator<RuntimeValue> = MeteredIterator(delegate.iterator(), interpreter)
}

internal fun <T> meterList(raw: List<*>, interpreter: Interpreter, transform: (Any?) -> T): List<T> =
    MeteredListView(raw, interpreter, transform)

internal fun <T> meterCollection(raw: Collection<*>, interpreter: Interpreter, transform: (Any?) -> T): Collection<T> =
    MeteredCollectionView(raw, interpreter, transform)

internal fun <T> meterIterable(raw: Iterable<*>, interpreter: Interpreter, transform: (Any?) -> T): Iterable<T> =
    when (raw) {
        is List<*> -> MeteredListView(raw, interpreter, transform)
        is Collection<*> -> MeteredCollectionView(raw, interpreter, transform)
        else -> MeteredIterableView(raw, interpreter, transform)
    }

internal fun <T> meterPrimitiveIterable(
    raw: Iterable<*>,
    elementType: DataType,
    interpreter: Interpreter,
    transform: (RuntimeValue) -> T,
): Iterable<T> = MeteredPrimitiveIterableView(raw, elementType, interpreter, transform)

internal fun meteredSequence(raw: Sequence<RuntimeValue>, interpreter: Interpreter, depth: Int? = null): Sequence<RuntimeValue> {
    if (raw is MeteredSequenceWrapper && raw.interpreter === interpreter && depth == null) {
        return raw
    }
    val nextDepth = depth ?: if (raw is MeteredSequenceWrapper) raw.depth else 1
    val maxDepth = interpreter.executionEnvironment.policy.evaluatorDepth
    if (nextDepth > maxDepth) {
        val msg = "sequence chain depth > $maxDepth"
        interpreter.currentInvocation?.abort(LimitKind.EVALUATOR_DEPTH, msg, interpreter.providedCallPosition)
            ?: throw ExecutionLimitException(msg, interpreter.providedCallPosition, LimitKind.EVALUATOR_DEPTH)
    }
    return MeteredSequenceWrapper(raw, interpreter, nextDepth)
}

/** Precharging and metered bulk operation helpers invoked by generated and handwritten stdlib modules. */
internal object MeteredOps {
    fun prechargeListInit(interpreter: Interpreter, size: Int) {
        if (size < 0) {
            throw IllegalArgumentException("List size cannot be negative: $size")
        }
        interpreter.chargeAllocation(size.toLong(), 8L, 40L)
    }

    fun prechargeByteArray(interpreter: Interpreter, size: Int) {
        if (size < 0) {
            throw IllegalArgumentException("ByteArray size cannot be negative: $size")
        }
        interpreter.chargeAllocation(size.toLong(), 1L, 32L)
    }

    fun prechargeByteArrayLong(interpreter: Interpreter, size: Long) {
        if (size < 0L) {
            throw IllegalArgumentException("ByteArray size cannot be negative: $size")
        }
        interpreter.chargeAllocation(size, 1L, 32L)
    }

    fun prechargeUtf8Encode(interpreter: Interpreter, charCount: Long) {
        if (charCount <= 0L) return
        // Worst-case 3 UTF-8 bytes per UTF-16 code unit, while keeping length count equal to charCount.
        interpreter.chargeAllocation(charCount, 3L, 32L)
    }

    fun prechargeStringChars(interpreter: Interpreter, charCount: Long) {
        if (charCount <= 0L) return
        interpreter.chargeAllocation(charCount, 2L, 40L)
    }

    fun prechargeRepeatString(interpreter: Interpreter, baseLength: Int, n: Int) {
        if (n < 0) {
            throw IllegalArgumentException("Count 'n' must be non-negative, but was $n.")
        }
        if (baseLength == 0 || n == 0) return
        if (baseLength > 0 && n > Int.MAX_VALUE / baseLength) {
            interpreter.chargeAllocation(Long.MAX_VALUE / 4L, 2L, 40L)
            return
        }
        interpreter.chargeAllocation(baseLength.toLong() * n.toLong(), 2L, 40L)
    }

    fun prechargePadString(interpreter: Interpreter, currentLength: Int, targetLength: Int) {
        if (targetLength < 0) {
            throw IllegalArgumentException("Desired length $targetLength is less than zero.")
        }
        val resultLength = if (targetLength > currentLength) targetLength else currentLength
        interpreter.chargeAllocation(resultLength.toLong(), 2L, 40L)
    }

    /** Metered substring search charging bounded chunks of character comparisons so O(N*M) searches abort cleanly. */
    fun meteredIndexOf(
        interpreter: Interpreter,
        haystack: String,
        needle: String,
        startIndex: Int = 0,
        ignoreCase: Boolean = false,
    ): Int {
        val hLen = haystack.length
        val nLen = needle.length
        val start = startIndex.coerceAtLeast(0)
        if (nLen == 0) return start.coerceAtMost(hLen)
        if (start > hLen - nLen) return -1
        if (!interpreter.isMetered) return haystack.indexOf(needle, startIndex, ignoreCase)
        val limit = hLen - nLen
        var work = 0L
        for (i in start..limit) {
            var j = 0
            while (j < nLen) {
                work++
                if (work >= 256L) {
                    interpreter.chargeHostWork(work)
                    work = 0L
                }
                val a = haystack[i + j]
                val b = needle[j]
                if (a != b && (!ignoreCase || !a.equals(b, ignoreCase = true))) {
                    break
                }
                j++
            }
            if (j == nLen) {
                if (work > 0L) interpreter.chargeHostWork(work)
                return i
            }
        }
        if (work > 0L) interpreter.chargeHostWork(work)
        return -1
    }

    fun meteredLastIndexOf(
        interpreter: Interpreter,
        haystack: String,
        needle: String,
        startIndex: Int = haystack.lastIndex,
        ignoreCase: Boolean = false,
    ): Int {
        val hLen = haystack.length
        val nLen = needle.length
        if (nLen == 0) return startIndex.coerceIn(0, hLen)
        val maxStart = (hLen - nLen).coerceAtMost(startIndex)
        if (maxStart < 0) return -1
        if (!interpreter.isMetered) return haystack.lastIndexOf(needle, startIndex, ignoreCase)
        var work = 0L
        for (i in maxStart downTo 0) {
            var j = 0
            while (j < nLen) {
                work++
                if (work >= 256L) {
                    interpreter.chargeHostWork(work)
                    work = 0L
                }
                val a = haystack[i + j]
                val b = needle[j]
                if (a != b && (!ignoreCase || !a.equals(b, ignoreCase = true))) {
                    break
                }
                j++
            }
            if (j == nLen) {
                if (work > 0L) interpreter.chargeHostWork(work)
                return i
            }
        }
        if (work > 0L) interpreter.chargeHostWork(work)
        return -1
    }

    fun meteredContains(interpreter: Interpreter, haystack: String, needle: String, ignoreCase: Boolean = false): Boolean =
        meteredIndexOf(interpreter, haystack, needle, 0, ignoreCase) >= 0

    fun meteredReplaceString(
        interpreter: Interpreter,
        receiver: String,
        oldValue: String,
        newValue: String,
        ignoreCase: Boolean = false,
    ): String {
        if (!interpreter.isMetered) return receiver.replace(oldValue, newValue, ignoreCase)
        if (oldValue.isEmpty()) {
            val delta = newValue.length.toLong()
            val pieces = receiver.length.toLong() + 1L
            val totalChars = if (delta > 0L && pieces > Long.MAX_VALUE / delta) {
                Long.MAX_VALUE / 4L
            } else {
                receiver.length.toLong() + pieces * delta
            }
            interpreter.chargeAllocation(totalChars, 2L, 40L)
            interpreter.chargeHostWork(pieces)
            return receiver.replace(oldValue, newValue, ignoreCase)
        }
        val sb = StringBuilder()
        interpreter.chargeAllocation(0L, 2L, 40L)
        var pos = 0
        var match = meteredIndexOf(interpreter, receiver, oldValue, 0, ignoreCase)
        if (match < 0) return receiver
        while (match >= 0) {
            val segLen = (match - pos).toLong()
            val addLen = segLen + newValue.length.toLong()
            interpreter.chargeAllocationWithLength(sb.length.toLong() + addLen, addLen, 2L, 0L)
            sb.append(receiver, pos, match)
            sb.append(newValue)
            pos = match + oldValue.length
            match = meteredIndexOf(interpreter, receiver, oldValue, pos, ignoreCase)
        }
        val tailLen = (receiver.length - pos).toLong()
        if (tailLen > 0L) {
            interpreter.chargeAllocationWithLength(sb.length.toLong() + tailLen, tailLen, 2L, 0L)
            sb.append(receiver, pos, receiver.length)
        }
        return sb.toString()
    }

    fun meteredReplaceFirstString(
        interpreter: Interpreter,
        receiver: String,
        oldValue: String,
        newValue: String,
        ignoreCase: Boolean = false,
    ): String {
        if (!interpreter.isMetered) return receiver.replaceFirst(oldValue, newValue, ignoreCase)
        val idx = meteredIndexOf(interpreter, receiver, oldValue, 0, ignoreCase)
        if (idx < 0) return receiver
        val total = receiver.length.toLong() - oldValue.length.toLong() + newValue.length.toLong()
        interpreter.chargeAllocation(total.coerceAtLeast(0L), 2L, 40L)
        return buildString(total.toInt()) {
            append(receiver, 0, idx)
            append(newValue)
            append(receiver, idx + oldValue.length, receiver.length)
        }
    }

    fun prechargePrependIndent(interpreter: Interpreter, receiver: String, indent: String) {
        if (!interpreter.isMetered) return
        var lines = 1L
        var work = 0L
        for (i in 0 until receiver.length) {
            if (++work >= 256L) {
                interpreter.chargeHostWork(work)
                work = 0L
            }
            if (receiver[i] == '\n') lines++
        }
        if (work > 0L) interpreter.chargeHostWork(work)
        val added = if (indent.isNotEmpty() && lines > Long.MAX_VALUE / indent.length) {
            Long.MAX_VALUE / 4L
        } else {
            lines * indent.length.toLong()
        }
        interpreter.chargeAllocation(receiver.length.toLong() + added, 2L, 40L)
    }

    /** Precharges a full copy of a collection (used by immutable `+`, `toList`, `toSet`, `Map.keys/values`, etc.). */
    fun prechargeCollectionAdd(interpreter: Interpreter, existingSize: Int, addedCount: Long) {
        val total = existingSize.toLong() + addedCount
        interpreter.chargeAllocation(total, 16L, 48L)
    }

    /** Precharges incremental in-place growth (linear O(N) total cost while still enforcing `maxCollectionLength`). */
    fun prechargeInPlaceGrowth(interpreter: Interpreter, existingSize: Int, addedCount: Long, elementBytes: Long = 16L) {
        val total = existingSize.toLong() + addedCount
        interpreter.chargeAllocationWithLength(total, addedCount, elementBytes, 0L)
    }

    /** Estimates known O(1) element count of collections and Kotlin ranges/progressions before materialization. */
    fun knownIterableCount(raw: Any?): Long? {
        val target = when (raw) {
            is MeteredListView<*> -> raw.delegate
            is MeteredCollectionView<*> -> raw.delegate
            is MeteredIterableView<*> -> raw.delegate
            is MeteredPrimitiveIterableView<*> -> raw.delegate
            else -> raw
        }
        return when (target) {
            is Collection<*> -> target.size.toLong()
            is IntProgression -> {
                if (target.isEmpty()) 0L else {
                    val step = target.step.toLong()
                    val diff = target.last.toLong() - target.first.toLong()
                    (diff / step) + 1L
                }
            }
            is LongProgression -> {
                if (target.isEmpty()) 0L else {
                    val step = target.step
                    val first = target.first
                    val last = target.last
                    // Overflow-safe count for full 64-bit LongProgression
                    if (step > 0L) {
                        val diff = last.toULong() - first.toULong()
                        val q = diff / step.toULong()
                        if (q >= Long.MAX_VALUE.toULong()) Long.MAX_VALUE else q.toLong() + 1L
                    } else {
                        val diff = first.toULong() - last.toULong()
                        val q = diff / (-step).toULong()
                        if (q >= Long.MAX_VALUE.toULong()) Long.MAX_VALUE else q.toLong() + 1L
                    }
                }
            }
            is CharProgression -> {
                if (target.isEmpty()) 0L else {
                    val diff = target.last.code.toLong() - target.first.code.toLong()
                    (diff / target.step.toLong()) + 1L
                }
            }
            else -> null
        }
    }

    fun prechargeIterableMaterialize(interpreter: Interpreter, raw: Any?, elementBytes: Long = 16L) {
        if (!interpreter.isMetered) return
        val count = knownIterableCount(raw) ?: return
        interpreter.chargeAllocation(count, elementBytes, 48L)
    }

    fun prechargeIterableSort(interpreter: Interpreter, raw: Any?) {
        if (!interpreter.isMetered) return
        val count = knownIterableCount(raw) ?: return
        interpreter.chargeAllocation(count, 16L, 48L)
        if (count > 1L) {
            val clamped = if (count > Int.MAX_VALUE.toLong()) Int.MAX_VALUE else count.toInt()
            prechargeSortWork(interpreter, clamped)
        }
    }

    fun prechargeWindowed(interpreter: Interpreter, raw: Any?, size: Int, step: Int, partialWindows: Boolean) {
        if (!interpreter.isMetered) return
        if (size <= 0 || step <= 0) return
        val total = knownIterableCount(raw) ?: return
        if (total == 0L) return
        val windows = if (partialWindows) {
            (total + step.toLong() - 1L) / step.toLong()
        } else if (total < size.toLong()) {
            0L
        } else {
            ((total - size.toLong()) / step.toLong()) + 1L
        }
        interpreter.chargeAllocation(windows, 48L, 48L)
        val totalElements = if (windows > 0L && size.toLong() > Long.MAX_VALUE / windows) {
            Long.MAX_VALUE / 4L
        } else {
            windows * size.toLong()
        }
        interpreter.chargeAllocationWithLength(windows.coerceAtLeast(size.toLong()), totalElements, 16L, 0L)
    }

    fun prechargeChunked(interpreter: Interpreter, raw: Any?, size: Int) {
        if (!interpreter.isMetered || size <= 0) return
        val total = knownIterableCount(raw) ?: return
        val chunks = (total + size.toLong() - 1L) / size.toLong()
        interpreter.chargeAllocation(chunks, 48L, 48L)
        interpreter.chargeAllocation(total, 16L, 0L)
    }

    fun <T> meteredJoinToString(
        interpreter: Interpreter,
        iterable: Iterable<T>,
        separator: CharSequence,
        prefix: CharSequence,
        postfix: CharSequence,
        limit: Int,
        truncated: CharSequence,
        transform: ((T) -> CharSequence)?,
    ): String {
        if (!interpreter.isMetered) {
            return iterable.joinToString(separator, prefix, postfix, limit, truncated, transform)
        }
        val sb = StringBuilder()
        interpreter.chargeAllocation(0L, 2L, 40L)
        fun appendChecked(cs: CharSequence) {
            val len = cs.length.toLong()
            if (len > 0L) {
                interpreter.chargeAllocationWithLength(sb.length.toLong() + len, len, 2L, 0L)
                sb.append(cs)
            }
        }
        appendChecked(prefix)
        var count = 0
        for (element in iterable) {
            interpreter.chargeHostWork(1L)
            if (++count > 1) appendChecked(separator)
            if (limit < 0 || count <= limit) {
                val text: CharSequence = if (transform != null) transform(element) else element.toString()
                appendChecked(text)
            } else {
                break
            }
        }
        if (limit >= 0 && count > limit) appendChecked(truncated)
        appendChecked(postfix)
        return sb.toString()
    }

    fun meteredByteArrayJoinToString(
        interpreter: Interpreter,
        bytes: ByteArray,
        separator: CharSequence,
        prefix: CharSequence,
        postfix: CharSequence,
        limit: Int,
        truncated: CharSequence,
        transform: ((Byte) -> CharSequence)?,
    ): String {
        if (!interpreter.isMetered) {
            return bytes.joinToString(separator, prefix, postfix, limit, truncated, transform)
        }
        val sb = StringBuilder()
        interpreter.chargeAllocation(0L, 2L, 40L)
        fun appendChecked(cs: CharSequence) {
            val len = cs.length.toLong()
            if (len > 0L) {
                interpreter.chargeAllocationWithLength(sb.length.toLong() + len, len, 2L, 0L)
                sb.append(cs)
            }
        }
        appendChecked(prefix)
        var count = 0
        for (b in bytes) {
            interpreter.chargeHostWork(1L)
            if (++count > 1) appendChecked(separator)
            if (limit < 0 || count <= limit) {
                val text: CharSequence = if (transform != null) transform(b) else b.toString()
                appendChecked(text)
            } else {
                break
            }
        }
        if (limit >= 0 && count > limit) appendChecked(truncated)
        appendChecked(postfix)
        return sb.toString()
    }

    /** Flat, non-stacking `orEmpty()` for lists (unwraps MeteredListView instead of nesting it). */
    fun <T> flatOrEmptyList(list: List<T>?): List<T> {
        if (list == null) return emptyList()
        return if (list is MeteredListView<*>) {
            @Suppress("UNCHECKED_CAST")
            (list.delegate as List<T>)
        } else {
            list
        }
    }

    /** Precharged `orEmpty()` for sets (since generated wrapper copies via `.toSet()`). */
    fun <T> meteredOrEmptySet(interpreter: Interpreter, set: Set<T>?): Set<T> {
        if (set == null) return emptySet()
        prechargeLinearWork(interpreter, set.size)
        prechargeCollectionAdd(interpreter, set.size, 0L)
        return set
    }

    /** Flat, non-stacking `asReversed()` view (depth strictly <= 1 even when interleaved with `subList`). */
    fun <T> flatReversed(list: List<T>): List<T> {
        val raw = if (list is MeteredListView<*>) {
            @Suppress("UNCHECKED_CAST")
            (list.delegate as List<T>)
        } else {
            list
        }
        return if (raw is FlatListSlice<T>) {
            if (!raw.reversed || raw.offset != 0 || raw.size != raw.base.size) {
                FlatListSlice(raw.base, raw.offset, raw.size, !raw.reversed)
            } else {
                raw.base
            }
        } else {
            FlatListSlice(raw, 0, raw.size, reversed = true)
        }
    }

    /** Flat, non-stacking `subList()` view (depth strictly <= 1 even when interleaved with `asReversed`). */
    fun <T> flatSubList(list: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        val raw = if (list is MeteredListView<*>) {
            @Suppress("UNCHECKED_CAST")
            (list.delegate as List<T>)
        } else {
            list
        }
        if (fromIndex < 0 || toIndex > raw.size || fromIndex > toIndex) {
            throw IndexOutOfBoundsException("fromIndex: $fromIndex, toIndex: $toIndex, size: ${raw.size}")
        }
        val newSize = toIndex - fromIndex
        return if (raw is FlatListSlice<T>) {
            val newOffset = if (raw.reversed) raw.offset + raw.size - toIndex else raw.offset + fromIndex
            FlatListSlice(raw.base, newOffset, newSize, raw.reversed)
        } else {
            FlatListSlice(raw, fromIndex, newSize, reversed = false)
        }
    }

    fun prechargeLinearWork(interpreter: Interpreter, count: Int) {
        if (count > 0) {
            interpreter.chargeHostWork(count.toLong())
        }
    }

    fun prechargeSortWork(interpreter: Interpreter, count: Int) {
        if (count <= 1) return
        var log2 = 1L
        var n = count
        while (n > 1) {
            n = n ushr 1
            log2++
        }
        interpreter.chargeHostWork(count.toLong() * log2)
    }

    fun meteredRepeat(interpreter: Interpreter, times: Int, action: (Int) -> Unit) {
        for (index in 0 until times) {
            interpreter.chargeHostWork(1L)
            action(index)
        }
    }

    fun chargeResult(interpreter: Interpreter, result: Any?) {
        if (!interpreter.isMetered || result == null) return
        when (result) {
            is String -> interpreter.chargeAllocation(result.length.toLong(), 2L, 40L)
            is ByteArray -> interpreter.chargeAllocation(result.size.toLong(), 1L, 32L)
            is Collection<*> -> {
                interpreter.chargeAllocation(result.size.toLong(), 16L, 48L)
                // Account for nested collections produced by chunked/windowed/partition/etc.
                for (item in result) {
                    if (item is Collection<*>) {
                        interpreter.chargeAllocation(item.size.toLong(), 16L, 40L)
                    }
                }
            }
            is Map<*, *> -> {
                interpreter.chargeAllocation(result.size.toLong(), 32L, 64L)
                for (v in result.values) {
                    if (v is Collection<*>) {
                        interpreter.chargeAllocation(v.size.toLong(), 16L, 40L)
                    }
                }
            }
        }
    }
}
