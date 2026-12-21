package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Streaming resource ceilings enforced by [StrictYaml12] BEFORE building a node tree.
 */
data class YamlLimits(
    val maxBytes: Int = 8 * 1024 * 1024,
    val maxDepth: Int = 32,
    val maxNodes: Int = 250_000,
    val maxScalarBytes: Int = 64 * 1024,
) {
    init {
        require(maxBytes > 0) { "maxBytes must be positive" }
        require(maxDepth > 0) { "maxDepth must be positive" }
        require(maxNodes > 0) { "maxNodes must be positive" }
        require(maxScalarBytes > 0) { "maxScalarBytes must be positive" }
    }

    companion object {
        val DEFAULT: YamlLimits = YamlLimits()
    }
}

/** Failure raised when a YAML stream violates framing, subset restrictions, or safety ceilings. */
open class StrictYamlException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Failure raised when a YAML input exceeds a configured [YamlLimits] ceiling. */
class YamlLimitException(message: String) : StrictYamlException(message)

/** Explicit streaming events emitted by [StrictYaml12.parseEvents]. */
sealed class YamlEvent {
    data object DocumentStart : YamlEvent()
    data object DocumentEnd : YamlEvent()
    data object MappingStart : YamlEvent()
    data object MappingEnd : YamlEvent()
    data object SequenceStart : YamlEvent()
    data object SequenceEnd : YamlEvent()
    data class MappingKey(val key: String) : YamlEvent()
    data class StringScalar(val value: String) : YamlEvent()
    data class IntScalar(val value: Long) : YamlEvent()
    data class BoolScalar(val value: Boolean) : YamlEvent()
}

/** Immutable AST for the strict YAML 1.2 manifest and schema subset. */
sealed class YamlNode {
    data class Mapping(val entries: Map<String, YamlNode>) : YamlNode() {
        operator fun get(key: String): YamlNode? = entries[key]
    }

    data class Sequence(val items: List<YamlNode>) : YamlNode()
    data class StringValue(val value: String) : YamlNode()
    data class IntValue(val value: Long) : YamlNode()
    data class BoolValue(val value: Boolean) : YamlNode()
}

/**
 * Zero-dependency streaming parser and reproducible emitter for Kotl's strict YAML 1.2 subset.
 *
 * Enforces:
 * - Strict UTF-8 without BOM, LF-only (`\n`), no NUL/CR bytes, no tab indentation.
 * - Single document framed by standalone `---` first line and standalone `...` final line
 *   ending with exact bytes `2e 2e 2e 0a`.
 * - Explicit document start/end events, rejecting trailing content, extra documents, or implicit EOF.
 * - Streaming byte, depth, node, and scalar limits enforced before constructing trees.
 * - Unique string keys (duplicate keys rejected before map insertion).
 * - Rejection of anchors (`&`), aliases (`*`), merge keys (`<<`), explicit tags (`!`),
 *   directives (`%`), nulls (`null`/`~`/missing), floats, negative/octal/hex numbers,
 *   dates/timestamps, flow collections with entries, and (in manifest mode) booleans.
 */
object StrictYaml12 {
    private val YAML11_BOOL_WORDS = setOf(
        "true", "false", "yes", "no", "on", "off", "y", "n",
    )
    private val DATE_OR_TIMESTAMP_REGEX =
        Regex("^\\d{4}-\\d{1,2}-\\d{1,2}([Tt ].*)?$")
    private val FLOAT_OR_SPECIAL_NUM_REGEX =
        Regex("^[+-]?(\\d+\\.\\d*([eE][+-]?\\d+)?|\\.\\d+([eE][+-]?\\d+)?|\\d+[eE][+-]?\\d+|\\.(inf|Inf|INF|nan|NaN|NAN))$")
    private val SIGNED_OR_RADIX_INT_REGEX =
        Regex("^([+-]\\d+|0[0-9]+|0[xXoObB][0-9a-fA-F_]+|\\d+_\\d[0-9_]*|\\d+:\\d+(:\\d+)?)$")

    /** Parses an untrusted manifest document (format 1 strict: booleans forbidden). */
    fun parseManifest(bytes: ByteArray, limits: YamlLimits = YamlLimits()): YamlNode =
        parse(bytes = bytes, limits = limits, allowBooleans = false)

    /** Parses a manifest from UTF-8 text (encodes as UTF-8 bytes first). */
    fun parseManifest(text: String, limits: YamlLimits = YamlLimits()): YamlNode =
        parseManifest(text.toByteArray(Charsets.UTF_8), limits)

    /**
     * Parses an untrusted format-2 manifest document allowing ONLY lowercase YAML 1.2
     * `true`/`false` booleans, while still strictly rejecting YAML 1.1 words
     * (`yes`/`no`/`on`/`off`/`y`/`n`), mixed-case booleans (`True`/`FALSE`), nulls, floats,
     * anchors, aliases, merge keys, directives, and explicit tags.
     */
    fun parseManifestV2(bytes: ByteArray, limits: YamlLimits = YamlLimits()): YamlNode =
        parse(bytes = bytes, limits = limits, allowBooleans = true)

    /** Parses a format-2 manifest from UTF-8 text (encodes as UTF-8 bytes first). */
    fun parseManifestV2(text: String, limits: YamlLimits = YamlLimits()): YamlNode =
        parseManifestV2(text.toByteArray(Charsets.UTF_8), limits)

    /** Parses a bundled Draft 2020-12 YAML schema document (lowercase `true`/`false` allowed). */
    fun parseSchema(bytes: ByteArray, limits: YamlLimits = YamlLimits()): YamlNode =
        parse(bytes = bytes, limits = limits, allowBooleans = true)

    /** Parses a schema from UTF-8 text. */
    fun parseSchema(text: String, limits: YamlLimits = YamlLimits()): YamlNode =
        parseSchema(text.toByteArray(Charsets.UTF_8), limits)

    /** Streams explicit [YamlEvent]s, checking framing and limits without retaining an AST. */
    fun parseEvents(
        bytes: ByteArray,
        limits: YamlLimits = YamlLimits(),
        allowBooleans: Boolean = false,
        consumer: (YamlEvent) -> Unit,
    ) {
        val lines = validateAndSplitLines(bytes, limits)
        val parser = StreamParser(lines, limits, allowBooleans, consumer)
        parser.parseDocument()
    }

    private fun parse(bytes: ByteArray, limits: YamlLimits, allowBooleans: Boolean): YamlNode {
        var sawStart = false
        var sawEnd = false
        var root: YamlNode? = null

        val stack = ArrayDeque<Frame>()

        fun attach(node: YamlNode) {
            if (stack.isEmpty()) {
                if (root != null) {
                    throw StrictYamlException("Multiple root values in YAML document")
                }
                root = node
                return
            }
            when (val top = stack.last()) {
                is Frame.MapFrame -> {
                    val key = top.pendingKey
                        ?: throw StrictYamlException("Internal state error: missing pending key in mapping")
                    top.pendingKey = null
                    top.entries[key] = node
                }
                is Frame.SeqFrame -> top.items.add(node)
            }
        }

        parseEvents(bytes, limits, allowBooleans) { event ->
            when (event) {
                YamlEvent.DocumentStart -> {
                    if (sawStart) throw StrictYamlException("Duplicate document start event")
                    sawStart = true
                }
                YamlEvent.DocumentEnd -> {
                    if (!sawStart || sawEnd) throw StrictYamlException("Unexpected document end event")
                    if (stack.isNotEmpty()) throw StrictYamlException("Unclosed YAML collection at document end")
                    sawEnd = true
                }
                YamlEvent.MappingStart -> stack.addLast(Frame.MapFrame())
                YamlEvent.MappingEnd -> {
                    val frame = stack.removeLastOrNull() as? Frame.MapFrame
                        ?: throw StrictYamlException("Mismatched MappingEnd event")
                    if (frame.pendingKey != null) {
                        throw StrictYamlException("Dangling mapping key '${frame.pendingKey}' without value")
                    }
                    attach(YamlNode.Mapping(frame.entries))
                }
                YamlEvent.SequenceStart -> stack.addLast(Frame.SeqFrame())
                YamlEvent.SequenceEnd -> {
                    val frame = stack.removeLastOrNull() as? Frame.SeqFrame
                        ?: throw StrictYamlException("Mismatched SequenceEnd event")
                    attach(YamlNode.Sequence(frame.items))
                }
                is YamlEvent.MappingKey -> {
                    val frame = stack.lastOrNull() as? Frame.MapFrame
                        ?: throw StrictYamlException("MappingKey outside mapping")
                    if (frame.pendingKey != null) {
                        throw StrictYamlException("Consecutive MappingKey events")
                    }
                    if (!frame.seenKeys.add(event.key)) {
                        throw StrictYamlException("Duplicate mapping key '${event.key}'")
                    }
                    frame.pendingKey = event.key
                }
                is YamlEvent.StringScalar -> attach(YamlNode.StringValue(event.value))
                is YamlEvent.IntScalar -> attach(YamlNode.IntValue(event.value))
                is YamlEvent.BoolScalar -> attach(YamlNode.BoolValue(event.value))
            }
        }

        if (!sawStart || !sawEnd) {
            throw StrictYamlException("YAML document lacked explicit '---' and '...' framing events")
        }
        return root ?: throw StrictYamlException("Empty YAML document")
    }

    private sealed class Frame {
        class MapFrame : Frame() {
            val seenKeys = HashSet<String>()
            val entries = LinkedHashMap<String, YamlNode>()
            var pendingKey: String? = null
        }

        class SeqFrame : Frame() {
            val items = ArrayList<YamlNode>()
        }
    }

    /**
     * Emits [node] as a reproducible, explicitly terminated LF-only YAML 1.2 document
     * starting with `---\n` and ending with exact bytes `...\n` (`2e 2e 2e 0a`).
     */
    fun emit(node: YamlNode): String {
        val sb = StringBuilder()
        sb.append("---\n")
        when (node) {
            is YamlNode.Mapping -> {
                if (node.entries.isEmpty()) {
                    sb.append("{}\n")
                } else {
                    emitMappingEntries(node, indent = 0, inlineFirst = false, sb = sb)
                }
            }
            is YamlNode.Sequence -> {
                if (node.items.isEmpty()) {
                    sb.append("[]\n")
                } else {
                    emitSequenceItems(node, indent = 0, sb = sb)
                }
            }
            else -> {
                emitScalar(node, sb)
                sb.append('\n')
            }
        }
        sb.append("...\n")
        return sb.toString()
    }

    /** Emits [node] as exact UTF-8 bytes ending with `2e 2e 2e 0a`. */
    fun emitBytes(node: YamlNode): ByteArray = emit(node).toByteArray(Charsets.UTF_8)

    private fun emitMappingEntries(
        mapping: YamlNode.Mapping,
        indent: Int,
        inlineFirst: Boolean,
        sb: StringBuilder,
    ) {
        var first = true
        for ((key, value) in mapping.entries) {
            if (!first || !inlineFirst) {
                appendSpaces(sb, indent)
            }
            first = false
            emitKey(key, sb)
            sb.append(':')
            when (value) {
                is YamlNode.Mapping -> {
                    if (value.entries.isEmpty()) {
                        sb.append(" {}\n")
                    } else {
                        sb.append('\n')
                        emitMappingEntries(value, indent + 2, inlineFirst = false, sb = sb)
                    }
                }
                is YamlNode.Sequence -> {
                    if (value.items.isEmpty()) {
                        sb.append(" []\n")
                    } else {
                        sb.append('\n')
                        emitSequenceItems(value, indent + 2, sb)
                    }
                }
                else -> {
                    sb.append(' ')
                    emitScalar(value, sb)
                    sb.append('\n')
                }
            }
        }
    }

    private fun emitSequenceItems(sequence: YamlNode.Sequence, indent: Int, sb: StringBuilder) {
        for (item in sequence.items) {
            appendSpaces(sb, indent)
            sb.append('-')
            when (item) {
                is YamlNode.Mapping -> {
                    if (item.entries.isEmpty()) {
                        sb.append(" {}\n")
                    } else {
                        sb.append(' ')
                        emitMappingEntries(item, indent + 2, inlineFirst = true, sb = sb)
                    }
                }
                is YamlNode.Sequence -> {
                    if (item.items.isEmpty()) {
                        sb.append(" []\n")
                    } else {
                        sb.append('\n')
                        emitSequenceItems(item, indent + 2, sb)
                    }
                }
                else -> {
                    sb.append(' ')
                    emitScalar(item, sb)
                    sb.append('\n')
                }
            }
        }
    }

    private fun emitKey(key: String, sb: StringBuilder) {
        if (isSafePlainKey(key)) {
            sb.append(key)
        } else {
            emitQuotedString(key, sb)
        }
    }

    private fun isSafePlainKey(key: String): Boolean {
        if (key.isEmpty()) return false
        if (key == "<<" || key == "~" || key.equals("null", ignoreCase = true)) return false
        if (key.lowercase() in YAML11_BOOL_WORDS) return false
        val first = key[0]
        if (!(first in 'a'..'z' || first in 'A'..'Z' || first == '$' || first == '_')) return false
        for (c in key) {
            if (!(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == '$')) {
                return false
            }
        }
        return true
    }

    private fun emitScalar(node: YamlNode, sb: StringBuilder) {
        when (node) {
            is YamlNode.StringValue -> emitQuotedString(node.value, sb)
            is YamlNode.IntValue -> sb.append(node.value)
            is YamlNode.BoolValue -> sb.append(if (node.value) "true" else "false")
            is YamlNode.Mapping, is YamlNode.Sequence -> error("Expected scalar node")
        }
    }

    private fun emitQuotedString(value: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch.code < 0x20 || ch.code == 0x7F) {
                    sb.append("\\u")
                    sb.append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private fun appendSpaces(sb: StringBuilder, count: Int) {
        repeat(count) { sb.append(' ') }
    }

    private fun validateAndSplitLines(bytes: ByteArray, limits: YamlLimits): List<String> {
        if (bytes.size > limits.maxBytes) {
            throw YamlLimitException("YAML document size ${bytes.size} bytes exceeds limit ${limits.maxBytes}")
        }
        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            throw StrictYamlException("UTF-8 BOM is forbidden")
        }
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0x0D) {
                throw StrictYamlException("CR / CRLF line endings are forbidden (LF only) at byte offset $i")
            }
            if (b == 0x00) {
                throw StrictYamlException("NUL byte is forbidden at byte offset $i")
            }
        }
        if (bytes.size < 8) {
            throw StrictYamlException("YAML document too short to contain explicit '---' and '...' framing")
        }
        val n = bytes.size
        if (bytes[n - 4] != 0x2E.toByte() ||
            bytes[n - 3] != 0x2E.toByte() ||
            bytes[n - 2] != 0x2E.toByte() ||
            bytes[n - 1] != 0x0A.toByte()
        ) {
            throw StrictYamlException("YAML document must end with exact bytes '...\\n' (2e 2e 2e 0a)")
        }

        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw StrictYamlException("Invalid UTF-8 encoding in YAML document", e)
        }

        // Exact trailing LF already verified; strip the single trailing LF before splitting.
        val body = text.substring(0, text.length - 1)
        val lines = body.split('\n')
        if (lines.isEmpty() || lines[0] != "---") {
            throw StrictYamlException("First line must be standalone '---' (found '${lines.firstOrNull().orEmpty()}')")
        }
        if (lines.last() != "...") {
            throw StrictYamlException("Final line must be standalone '...' (found '${lines.last()}')")
        }

        // Verify no directives, extra documents, or premature '...' markers at column 0.
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.startsWith("%")) {
                throw StrictYamlException("YAML directives are forbidden (line ${i + 1})")
            }
            if (line == "---" || line.startsWith("--- ") || line.startsWith("---\t")) {
                throw StrictYamlException("Multiple YAML documents or embedded '---' marker forbidden (line ${i + 1})")
            }
            if (i < lines.lastIndex && (line == "..." || line.startsWith("... ") || line.startsWith("...\t"))) {
                throw StrictYamlException("Trailing content or second document after '...' marker (line ${i + 1})")
            }
        }
        return lines
    }

    private class StreamParser(
        private val lines: List<String>,
        private val limits: YamlLimits,
        private val allowBooleans: Boolean,
        private val emit: (YamlEvent) -> Unit,
    ) {
        private val endLine: Int = lines.lastIndex // exclusive index of body (lines[endLine] == "...")
        private var lineIdx: Int = 1
        private var depth: Int = 0
        private var nodes: Int = 0

        fun parseDocument() {
            emit(YamlEvent.DocumentStart)
            skipBlankAndCommentLines()
            if (lineIdx >= endLine) {
                throw StrictYamlException("YAML document has no content between '---' and '...'")
            }
            val (indent, content) = splitIndent(lineIdx)
            if (indent != 0) {
                throw StrictYamlException("Top-level document content must start at column 0 (line ${lineIdx + 1})")
            }
            parseBlockNodeAt(indent, content, isTopLevel = true)
            skipBlankAndCommentLines()
            if (lineIdx < endLine) {
                throw StrictYamlException("Unexpected trailing content at line ${lineIdx + 1}")
            }
            emit(YamlEvent.DocumentEnd)
        }

        private fun enterCollection() {
            depth++
            if (depth > limits.maxDepth) {
                throw YamlLimitException("YAML nesting depth $depth exceeds limit ${limits.maxDepth}")
            }
            countNode()
        }

        private fun exitCollection() {
            depth--
        }

        private fun countNode() {
            nodes++
            if (nodes > limits.maxNodes) {
                throw YamlLimitException("YAML node count $nodes exceeds limit ${limits.maxNodes}")
            }
        }

        private fun parseBlockNodeAt(indent: Int, content: String, isTopLevel: Boolean) {
            if (isSequenceDash(content)) {
                parseBlockSequence(indent, inlineStart = null)
                return
            }
            val colon = findMappingColon(content, lineIdx + 1)
            if (colon >= 0) {
                parseBlockMapping(indent, inlineFirst = null)
                return
            }
            if (isTopLevel) {
                val valueStr = stripTrailingComment(content, lineIdx + 1).trim()
                parseInlineValue(valueStr, lineIdx + 1)
                lineIdx++
            } else {
                throw StrictYamlException("Expected mapping or sequence at line ${lineIdx + 1}")
            }
        }

        private data class InlineSlice(val lineNum: Int, val col: Int, val text: String)

        private fun parseBlockMapping(expectedIndent: Int, inlineFirst: InlineSlice?) {
            enterCollection()
            emit(YamlEvent.MappingStart)
            val seenKeys = HashSet<String>()
            var firstInline = inlineFirst

            while (true) {
                val lineNum: Int
                val entryText: String
                val consumedFromCursor: Boolean

                if (firstInline != null) {
                    lineNum = firstInline.lineNum
                    entryText = firstInline.text
                    firstInline = null
                    consumedFromCursor = false
                } else {
                    skipBlankAndCommentLines()
                    if (lineIdx >= endLine) break
                    val (indent, content) = splitIndent(lineIdx)
                    if (indent < expectedIndent) break
                    if (indent > expectedIndent) {
                        throw StrictYamlException(
                            "Unexpected indentation $indent (expected $expectedIndent) at line ${lineIdx + 1}"
                        )
                    }
                    if (isSequenceDash(content)) break
                    lineNum = lineIdx + 1
                    entryText = content
                    consumedFromCursor = true
                }

                if (entryText.startsWith("?") && (entryText.length == 1 || entryText[1] == ' ')) {
                    throw StrictYamlException("Explicit complex mapping keys ('?') are forbidden at line $lineNum")
                }
                val colonIdx = findMappingColon(entryText, lineNum)
                if (colonIdx < 0) {
                    throw StrictYamlException("Expected 'key: value' mapping entry at line $lineNum")
                }
                val rawKey = entryText.substring(0, colonIdx).trimEnd()
                val key = parseKeyScalar(rawKey, lineNum)
                if (!seenKeys.add(key)) {
                    throw StrictYamlException("Duplicate mapping key '$key' at line $lineNum")
                }
                countNode()
                emit(YamlEvent.MappingKey(key))

                val rawRest = entryText.substring(colonIdx + 1)
                val valueText = stripTrailingComment(rawRest, lineNum).trim()
                if (consumedFromCursor) {
                    lineIdx++
                }

                if (valueText.isNotEmpty()) {
                    parseInlineValue(valueText, lineNum)
                } else {
                    skipBlankAndCommentLines()
                    if (lineIdx >= endLine) {
                        throw StrictYamlException("Missing/null value for key '$key' at line $lineNum")
                    }
                    val (childIndent, childContent) = splitIndent(lineIdx)
                    if (isSequenceDash(childContent) && childIndent >= expectedIndent) {
                        parseBlockSequence(childIndent, inlineStart = null)
                    } else if (childIndent > expectedIndent) {
                        val childColon = findMappingColon(childContent, lineIdx + 1)
                        if (childColon >= 0) {
                            parseBlockMapping(childIndent, inlineFirst = null)
                        } else {
                            throw StrictYamlException(
                                "Multi-line or implicit scalar value for key '$key' is forbidden at line ${lineIdx + 1}"
                            )
                        }
                    } else {
                        throw StrictYamlException("Missing/null value for key '$key' at line $lineNum")
                    }
                }
            }

            emit(YamlEvent.MappingEnd)
            exitCollection()
        }

        private fun parseBlockSequence(expectedIndent: Int, inlineStart: InlineSlice?) {
            enterCollection()
            emit(YamlEvent.SequenceStart)
            var firstInline = inlineStart

            while (true) {
                val lineNum: Int
                val entryCol: Int
                val content: String

                if (firstInline != null) {
                    lineNum = firstInline.lineNum
                    entryCol = firstInline.col
                    content = firstInline.text
                    firstInline = null
                } else {
                    skipBlankAndCommentLines()
                    if (lineIdx >= endLine) break
                    val (indent, lineContent) = splitIndent(lineIdx)
                    if (indent < expectedIndent) break
                    if (indent > expectedIndent) {
                        throw StrictYamlException(
                            "Unexpected indentation $indent in sequence (expected $expectedIndent) at line ${lineIdx + 1}"
                        )
                    }
                    if (!isSequenceDash(lineContent)) break
                    lineNum = lineIdx + 1
                    entryCol = indent
                    content = lineContent
                    lineIdx++
                }

                // Content starts with '-' followed by EOL or spaces
                val afterDashRaw = if (content.length == 1) "" else content.substring(1)
                var extraSpaces = 0
                while (extraSpaces < afterDashRaw.length && afterDashRaw[extraSpaces] == ' ') {
                    extraSpaces++
                }
                if (extraSpaces < afterDashRaw.length && afterDashRaw[extraSpaces] == '\t') {
                    throw StrictYamlException("Tab indentation after '-' is forbidden at line $lineNum")
                }
                val itemStartCol = entryCol + 1 + extraSpaces
                val itemRaw = afterDashRaw.substring(extraSpaces)
                val itemStripped = stripTrailingComment(itemRaw, lineNum).trimEnd()

                if (itemStripped.isEmpty()) {
                    skipBlankAndCommentLines()
                    if (lineIdx >= endLine) {
                        throw StrictYamlException("Empty/null sequence item at line $lineNum")
                    }
                    val (childIndent, childContent) = splitIndent(lineIdx)
                    if (childIndent <= expectedIndent) {
                        throw StrictYamlException("Empty/null sequence item at line $lineNum")
                    }
                    if (isSequenceDash(childContent)) {
                        parseBlockSequence(childIndent, inlineStart = null)
                    } else if (findMappingColon(childContent, lineIdx + 1) >= 0) {
                        parseBlockMapping(childIndent, inlineFirst = null)
                    } else {
                        val scalarStr = stripTrailingComment(childContent, lineIdx + 1).trim()
                        parseInlineValue(scalarStr, lineIdx + 1)
                        lineIdx++
                    }
                } else if (isSequenceDash(itemRaw)) {
                    parseBlockSequence(
                        expectedIndent = itemStartCol,
                        inlineStart = InlineSlice(lineNum, itemStartCol, itemRaw),
                    )
                } else if (findMappingColon(itemRaw, lineNum) >= 0) {
                    parseBlockMapping(
                        expectedIndent = itemStartCol,
                        inlineFirst = InlineSlice(lineNum, itemStartCol, itemRaw),
                    )
                } else {
                    parseInlineValue(itemStripped, lineNum)
                }
            }

            emit(YamlEvent.SequenceEnd)
            exitCollection()
        }

        private fun parseInlineValue(text: String, lineNum: Int) {
            if (text.isEmpty()) {
                throw StrictYamlException("Empty/null scalar at line $lineNum")
            }
            if (text == "[]") {
                enterCollection()
                emit(YamlEvent.SequenceStart)
                emit(YamlEvent.SequenceEnd)
                exitCollection()
                return
            }
            if (text == "{}") {
                enterCollection()
                emit(YamlEvent.MappingStart)
                emit(YamlEvent.MappingEnd)
                exitCollection()
                return
            }
            val first = text[0]
            when (first) {
                '&' -> throw StrictYamlException("YAML anchors ('&') are forbidden at line $lineNum")
                '*' -> throw StrictYamlException("YAML aliases ('*') are forbidden at line $lineNum")
                '!' -> throw StrictYamlException("Explicit YAML tags ('!') are forbidden at line $lineNum")
                '%' -> throw StrictYamlException("YAML directives ('%') are forbidden at line $lineNum")
                '|', '>' -> throw StrictYamlException("Block scalars ('$first') are forbidden at line $lineNum")
                '[', '{', ']', '}' -> throw StrictYamlException("Non-empty or malformed flow collection is forbidden at line $lineNum")
                '\'' -> throw StrictYamlException("Single-quoted scalars are forbidden; use double quotes at line $lineNum")
                '@', '`' -> throw StrictYamlException("Reserved YAML indicator '$first' is forbidden at line $lineNum")
                '"' -> {
                    val decoded = parseDoubleQuoted(text, lineNum)
                    countNode()
                    emit(YamlEvent.StringScalar(decoded))
                    return
                }
            }
            if (text == "-" || text == "?" || text == ":" ||
                text.startsWith("- ") || text.startsWith("-\t") ||
                text.startsWith("? ") || text.startsWith("?\t") ||
                text.startsWith(": ") || text.startsWith(":\t")
            ) {
                throw StrictYamlException("Invalid plain scalar starting with YAML indicator '$text' at line $lineNum")
            }
            // Reject inline tag/anchor prefixes or flow tricks embedded in unquoted value
            checkScalarByteLimit(text, lineNum)
            if (text == "~" || text.equals("null", ignoreCase = true)) {
                throw StrictYamlException("Null scalar '$text' is forbidden at line $lineNum")
            }
            if (text == "true" || text == "false") {
                if (allowBooleans) {
                    countNode()
                    emit(YamlEvent.BoolScalar(text == "true"))
                    return
                }
                throw StrictYamlException(
                    "Boolean scalar '$text' is forbidden in manifest mode (quote it if a string) at line $lineNum"
                )
            }
            if (text.lowercase() in YAML11_BOOL_WORDS) {
                throw StrictYamlException("Ambiguous boolean scalar '$text' is forbidden at line $lineNum")
            }
            if (text == "0" || (text[0] in '1'..'9' && text.all { it in '0'..'9' })) {
                val parsed = text.toLongOrNull()
                    ?: throw StrictYamlException("Integer '$text' exceeds 64-bit signed range at line $lineNum")
                countNode()
                emit(YamlEvent.IntScalar(parsed))
                return
            }
            if (DATE_OR_TIMESTAMP_REGEX.matches(text)) {
                throw StrictYamlException("Unquoted date/timestamp scalar '$text' is forbidden at line $lineNum")
            }
            if (FLOAT_OR_SPECIAL_NUM_REGEX.matches(text)) {
                throw StrictYamlException("Float/special numeric scalar '$text' is forbidden at line $lineNum")
            }
            if (SIGNED_OR_RADIX_INT_REGEX.matches(text)) {
                throw StrictYamlException("Signed, leading-zero, or non-decimal integer '$text' is forbidden at line $lineNum")
            }
            if (text.contains(": ")) {
                throw StrictYamlException("Unexpected mapping separator ': ' inside scalar at line $lineNum")
            }
            countNode()
            emit(YamlEvent.StringScalar(text))
        }

        private fun parseKeyScalar(rawKey: String, lineNum: Int): String {
            if (rawKey.isEmpty()) {
                throw StrictYamlException("Empty mapping key at line $lineNum")
            }
            val first = rawKey[0]
            when (first) {
                '&' -> throw StrictYamlException("YAML anchors ('&') are forbidden in key at line $lineNum")
                '*' -> throw StrictYamlException("YAML aliases ('*') are forbidden in key at line $lineNum")
                '!' -> throw StrictYamlException("Explicit YAML tags ('!') are forbidden in key at line $lineNum")
                '[', '{', '?', '\'', '|', '>', '%', '@', '`' ->
                    throw StrictYamlException("Non-string or unsupported mapping key '$rawKey' at line $lineNum")
                '"' -> return parseDoubleQuoted(rawKey, lineNum)
            }
            if (rawKey == "-" || rawKey == "?" || rawKey == ":" ||
                rawKey.startsWith("- ") || rawKey.startsWith("-\t") ||
                rawKey.startsWith("? ") || rawKey.startsWith("?\t") ||
                rawKey.startsWith(": ") || rawKey.startsWith(":\t")
            ) {
                throw StrictYamlException("Invalid plain mapping key starting with YAML indicator '$rawKey' at line $lineNum")
            }
            if (rawKey == "<<") {
                throw StrictYamlException("YAML merge key '<<' is forbidden at line $lineNum")
            }
            if (rawKey == "~" || rawKey.equals("null", ignoreCase = true)) {
                throw StrictYamlException("Null mapping key '$rawKey' is forbidden at line $lineNum")
            }
            if (rawKey.lowercase() in YAML11_BOOL_WORDS) {
                throw StrictYamlException("Boolean/non-string mapping key '$rawKey' is forbidden at line $lineNum")
            }
            if (rawKey == "0" || (rawKey[0] in '1'..'9' && rawKey.all { it in '0'..'9' }) ||
                SIGNED_OR_RADIX_INT_REGEX.matches(rawKey) ||
                FLOAT_OR_SPECIAL_NUM_REGEX.matches(rawKey) ||
                DATE_OR_TIMESTAMP_REGEX.matches(rawKey)
            ) {
                throw StrictYamlException("Non-string mapping key '$rawKey' is forbidden at line $lineNum")
            }
            checkScalarByteLimit(rawKey, lineNum)
            return rawKey
        }

        private fun parseDoubleQuoted(text: String, lineNum: Int): String {
            if (text.length < 2 || text[0] != '"') {
                throw StrictYamlException("Invalid double-quoted string at line $lineNum")
            }
            val sb = StringBuilder(text.length)
            var i = 1
            var closed = false
            while (i < text.length) {
                val c = text[i]
                if (c == '"') {
                    closed = true
                    i++
                    break
                }
                if (c == '\\') {
                    if (i + 1 >= text.length) {
                        throw StrictYamlException("Dangling escape in double-quoted string at line $lineNum")
                    }
                    when (val esc = text[i + 1]) {
                        '\\' -> { sb.append('\\'); i += 2 }
                        '"' -> { sb.append('"'); i += 2 }
                        '/' -> { sb.append('/'); i += 2 }
                        '0' -> { sb.append('\u0000'); i += 2 }
                        'a' -> { sb.append('\u0007'); i += 2 }
                        'b' -> { sb.append('\b'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        'v' -> { sb.append('\u000B'); i += 2 }
                        'f' -> { sb.append('\u000C'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        'e' -> { sb.append('\u001B'); i += 2 }
                        ' ' -> { sb.append(' '); i += 2 }
                        'N' -> { sb.append('\u0085'); i += 2 }
                        '_' -> { sb.append('\u00A0'); i += 2 }
                        'L' -> { sb.append('\u2028'); i += 2 }
                        'P' -> { sb.append('\u2029'); i += 2 }
                        'x' -> {
                            val cp = parseHexEscape(text, i + 2, 2, lineNum)
                            sb.append(cp.toChar())
                            i += 4
                        }
                        'u' -> {
                            val cp = parseHexEscape(text, i + 2, 4, lineNum)
                            if (cp in 0xD800..0xDFFF) {
                                throw StrictYamlException("UTF-16 surrogate code point in \\u escape is forbidden at line $lineNum")
                            }
                            sb.append(cp.toChar())
                            i += 6
                        }
                        'U' -> {
                            val cp = parseHexEscape(text, i + 2, 8, lineNum)
                            if (!Character.isValidCodePoint(cp) || cp in 0xD800..0xDFFF) {
                                throw StrictYamlException("Invalid Unicode code point in \\U escape at line $lineNum")
                            }
                            sb.appendCodePoint(cp)
                            i += 10
                        }
                        else -> throw StrictYamlException("Unsupported escape sequence '\\$esc' at line $lineNum")
                    }
                } else {
                    if (c.code < 0x20 && c != '\t') {
                        throw StrictYamlException("Unescaped control character in string at line $lineNum")
                    }
                    sb.append(c)
                    i++
                }
                if (sb.length > limits.maxScalarBytes) {
                    throw YamlLimitException("Scalar length exceeds limit ${limits.maxScalarBytes} bytes at line $lineNum")
                }
            }
            if (!closed) {
                throw StrictYamlException("Unterminated double-quoted string at line $lineNum")
            }
            if (i < text.length) {
                throw StrictYamlException("Unexpected trailing characters after quoted string at line $lineNum")
            }
            val result = sb.toString()
            checkScalarByteLimit(result, lineNum)
            return result
        }

        private fun parseHexEscape(text: String, start: Int, digits: Int, lineNum: Int): Int {
            if (start + digits > text.length) {
                throw StrictYamlException("Truncated hex escape at line $lineNum")
            }
            var value = 0
            for (k in start until start + digits) {
                val d = when (val c = text[k]) {
                    in '0'..'9' -> c - '0'
                    in 'a'..'f' -> c - 'a' + 10
                    in 'A'..'F' -> c - 'A' + 10
                    else -> throw StrictYamlException("Invalid hex digit '$c' in escape at line $lineNum")
                }
                value = (value shl 4) or d
            }
            return value
        }

        private fun checkScalarByteLimit(value: String, lineNum: Int) {
            val byteLen = value.toByteArray(Charsets.UTF_8).size
            if (byteLen > limits.maxScalarBytes) {
                throw YamlLimitException(
                    "Scalar byte size $byteLen exceeds limit ${limits.maxScalarBytes} at line $lineNum"
                )
            }
        }

        private fun skipBlankAndCommentLines() {
            while (lineIdx < endLine) {
                val line = lines[lineIdx]
                var i = 0
                while (i < line.length && line[i] == ' ') i++
                if (i < line.length && line[i] == '\t') {
                    throw StrictYamlException("Tab indentation is forbidden at line ${lineIdx + 1}")
                }
                if (i == line.length || line[i] == '#') {
                    lineIdx++
                } else {
                    break
                }
            }
        }

        private fun splitIndent(idx: Int): Pair<Int, String> {
            val line = lines[idx]
            var indent = 0
            while (indent < line.length && line[indent] == ' ') {
                indent++
            }
            if (indent < line.length && line[indent] == '\t') {
                throw StrictYamlException("Tab indentation is forbidden at line ${idx + 1}")
            }
            return indent to line.substring(indent)
        }

        private fun isSequenceDash(content: String): Boolean =
            content == "-" || (content.length >= 2 && content[0] == '-' && (content[1] == ' ' || content[1] == '\t'))

        /**
         * Finds the `:` separating a mapping key from its value on a single line, respecting
         * double-quoted strings. Returns -1 if no mapping separator exists.
         */
        private fun findMappingColon(text: String, lineNum: Int): Int {
            if (text.isEmpty()) return -1
            if (text[0] == '"') {
                var i = 1
                var escaped = false
                while (i < text.length) {
                    val c = text[i]
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        i++
                        while (i < text.length && text[i] == ' ') i++
                        if (i < text.length && text[i] == ':' &&
                            (i + 1 == text.length || text[i + 1] == ' ')
                        ) {
                            return i
                        }
                        return -1
                    }
                    i++
                }
                throw StrictYamlException("Unterminated double-quoted string at line $lineNum")
            }
            if (text[0] == '#' || text[0] == '[' || text[0] == '{') return -1
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == ':' && (i + 1 == text.length || text[i + 1] == ' ' || text[i + 1] == '\t')) {
                    return if (i == 0) -1 else i
                }
                if (c == '#' && i > 0 && (text[i - 1] == ' ' || text[i - 1] == '\t')) {
                    return -1
                }
                i++
            }
            return -1
        }

        private fun stripTrailingComment(text: String, lineNum: Int): String {
            var firstNonSpace = 0
            while (firstNonSpace < text.length && (text[firstNonSpace] == ' ' || text[firstNonSpace] == '\t')) {
                firstNonSpace++
            }
            val startsWithQuote = firstNonSpace < text.length && text[firstNonSpace] == '"'
            var inQuotes = false
            var escaped = false
            for (i in text.indices) {
                val c = text[i]
                if (inQuotes) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inQuotes = false
                    }
                } else {
                    if (startsWithQuote && i == firstNonSpace && c == '"') {
                        inQuotes = true
                    } else if (c == '#' && (i == 0 || text[i - 1] == ' ' || text[i - 1] == '\t')) {
                        return text.substring(0, i)
                    }
                }
            }
            if (inQuotes) {
                throw StrictYamlException("Unterminated double-quoted string at line $lineNum")
            }
            return text
        }
    }
}
