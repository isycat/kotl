package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Single component/contract/option input record contributing to [ManifestHashes.computeGraphSha256]. */
data class GraphInputRecord(
    val kind: String,
    val id: String,
    val variant: String,
    val sha256: String,
) {
    init {
        require(kind.isNotEmpty()) { "GraphInputRecord.kind must not be empty" }
        require(id.isNotEmpty()) { "GraphInputRecord.id must not be empty" }
        require(variant.isNotEmpty()) { "GraphInputRecord.variant must not be empty" }
        require(ManifestHashes.isValidSha256Hex(sha256)) {
            "GraphInputRecord.sha256 must be lowercase 64-hex, got '$sha256'"
        }
    }

    /** Encodes the 4 individually u32be-length-prefixed UTF-8 strings (without outer length). */
    fun encodePayload(): ByteArray {
        val out = ByteArrayOutputStream(128)
        ManifestHashes.writeLengthPrefixedUtf8(out, kind)
        ManifestHashes.writeLengthPrefixedUtf8(out, id)
        ManifestHashes.writeLengthPrefixedUtf8(out, variant)
        ManifestHashes.writeLengthPrefixedUtf8(out, sha256)
        return out.toByteArray()
    }
}

/**
 * Deterministic SHA-256 hashing utilities matching the Kotl manifest specification.
 */
object ManifestHashes {
    const val GRAPH_HASH_DOMAIN: String = "kotl-graph-v1"
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")

    val UNSIGNED_BYTES_COMPARATOR: Comparator<ByteArray> = Comparator { a, b ->
        compareUnsignedBytes(a, b)
    }

    val UNSIGNED_UTF8_COMPARATOR: Comparator<String> = Comparator { a, b ->
        compareUnsignedBytes(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    fun isValidSha256Hex(value: String): Boolean = SHA256_REGEX.matches(value)

    fun compareUnsignedBytes(a: ByteArray, b: ByteArray): Int {
        val minLen = minOf(a.size, b.size)
        for (i in 0 until minLen) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return a.size - b.size
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return toLowerHex(digest)
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /**
     * Computes `scopeSha256`: SHA-256 of length-prefixed (`u32be`) UTF-8 [scope], followed by
     * each ID in [rootIds] sorted in unsigned UTF-8 byte order and prefixed with its `u32be`
     * UTF-8 byte length.
     */
    fun computeScopeSha256(scope: String, rootIds: List<String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        updateLengthPrefixedUtf8(md, scope)
        val sortedRoots = rootIds.sortedWith(UNSIGNED_UTF8_COMPARATOR)
        for (id in sortedRoots) {
            updateLengthPrefixedUtf8(md, id)
        }
        return toLowerHex(md.digest())
    }

    /**
     * Computes `graphSha256` using length-prefixed (`u32be`) encoding over:
     * `"kotl-graph-v1"`, [compiler], [language], [registry], [profileSha256], [scopeSha256],
     * followed by [records] whose inner 4-field payloads are sorted in unsigned byte order and
     * each prefixed with its outer `u32be` byte length.
     */
    fun computeGraphSha256(
        compiler: String,
        language: String,
        registry: String,
        profileSha256: String,
        scopeSha256: String,
        records: List<GraphInputRecord>,
    ): String {
        require(isValidSha256Hex(profileSha256)) { "Invalid profileSha256: '$profileSha256'" }
        require(isValidSha256Hex(scopeSha256)) { "Invalid scopeSha256: '$scopeSha256'" }
        val md = MessageDigest.getInstance("SHA-256")
        updateLengthPrefixedUtf8(md, GRAPH_HASH_DOMAIN)
        updateLengthPrefixedUtf8(md, compiler)
        updateLengthPrefixedUtf8(md, language)
        updateLengthPrefixedUtf8(md, registry)
        updateLengthPrefixedUtf8(md, profileSha256)
        updateLengthPrefixedUtf8(md, scopeSha256)

        val encodedRecords = records.map { it.encodePayload() }.sortedWith(UNSIGNED_BYTES_COMPARATOR)
        for (payload in encodedRecords) {
            updateU32Be(md, payload.size)
            md.update(payload)
        }
        return toLowerHex(md.digest())
    }

    internal fun writeU32Be(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    internal fun writeLengthPrefixedUtf8(out: ByteArrayOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        writeU32Be(out, bytes.size)
        out.write(bytes)
    }

    internal fun updateU32Be(md: MessageDigest, value: Int) {
        val buf = byteArrayOf(
            ((value ushr 24) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            (value and 0xFF).toByte(),
        )
        md.update(buf)
    }

    internal fun updateLengthPrefixedUtf8(md: MessageDigest, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        updateU32Be(md, bytes.size)
        md.update(bytes)
    }

    fun toLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
