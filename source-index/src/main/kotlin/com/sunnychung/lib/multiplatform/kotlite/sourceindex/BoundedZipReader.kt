package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Resource and security ceilings enforced during archive/directory ingestion. */
data class ArchiveLimits(
    val maxCompressedBytes: Long = 32L * 1024L * 1024L,
    val maxExpandedBytes: Long = 128L * 1024L * 1024L,
    val maxExpansionRatio: Double = 100.0,
    val minBytesForRatioCheck: Long = 4096L,
    val maxEntryCount: Int = 20_000,
    val maxPathLength: Int = 512,
    val maxSingleFileBytes: Long = 4L * 1024L * 1024L,
) {
    init {
        require(maxCompressedBytes > 0) { "maxCompressedBytes must be positive" }
        require(maxExpandedBytes > 0) { "maxExpandedBytes must be positive" }
        require(maxExpansionRatio > 0.0) { "maxExpansionRatio must be positive" }
        require(maxEntryCount > 0) { "maxEntryCount must be positive" }
        require(maxPathLength > 0) { "maxPathLength must be positive" }
        require(maxSingleFileBytes > 0) { "maxSingleFileBytes must be positive" }
    }

    companion object {
        val DEFAULT: ArchiveLimits = ArchiveLimits()
    }
}

/** Raised when an archive violates path safety, UTF-8 validity, symlink rules, or format integrity. */
open class ArchiveSecurityException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Raised when an archive exceeds configured [ArchiveLimits] ceilings (size, ratio, entries). */
class ArchiveLimitException(message: String) : ArchiveSecurityException(message)

/** Single validated Kotlin source file read from an archive or directory. */
data class SourceFileEntry(
    val path: String,
    val sourceSet: String,
    val bytes: ByteArray,
    val text: String,
    val sha256: String,
) {
    override fun equals(other: Any?): Boolean = other is SourceFileEntry &&
        path == other.path &&
        sourceSet == other.sourceSet &&
        sha256 == other.sha256 &&
        bytes.contentEquals(other.bytes)

    override fun hashCode(): Int {
        var r = path.hashCode()
        r = 31 * r + sourceSet.hashCode()
        r = 31 * r + sha256.hashCode()
        return r
    }
}

/** Preserved license or notice artifact discovered in an archive or directory. */
data class LicenseEntry(
    val path: String,
    val sha256: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean = other is LicenseEntry &&
        path == other.path &&
        sha256 == other.sha256 &&
        bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = 31 * path.hashCode() + sha256.hashCode()
}

/** Result of reading a source archive or source directory through [BoundedZipReader]. */
data class ReadSourceArchive(
    val archiveSha256: String,
    val compressedBytes: Long,
    val expandedBytes: Long,
    val totalEntries: Int,
    val sourceSets: List<String>,
    val selectionReason: String,
    val kotlinFiles: List<SourceFileEntry>,
    val licenseFiles: List<LicenseEntry>,
    val hasClassFiles: Boolean,
    val hasJavaFiles: Boolean,
    val hasKmpStructureMetadata: Boolean,
    val kmpStructureMetadataText: String?,
)

/**
 * Streaming, zero-extraction ZIP archive and source directory reader enforcing strict EOCD/Central-Directory
 * mode & symlink verification, per-entry & overall expansion-bomb ceilings, unified file/dir path
 * collision rejection, strict UTF-8 decoding, KMP structure metadata `dependsOn` resolution, and
 * license/notice preservation.
 */
object BoundedZipReader {
    private const val ZIP_CD_SIGNATURE: Int = 0x02014B50
    private const val ZIP_EOCD_SIGNATURE: Int = 0x06054B50
    private const val ZIP64_LOCATOR_SIGNATURE: Int = 0x07064B50
    private const val ZIP64_EOCD_SIGNATURE: Int = 0x06064B50
    private const val UNIX_FILE_TYPE_MASK: Int = 0xF000
    private const val UNIX_REGULAR_FILE: Int = 0x8000
    private const val UNIX_DIRECTORY: Int = 0x4000
    private const val UNIX_UNSPECIFIED: Int = 0x0000
    private const val BUFFER_SIZE: Int = 8192
    private const val MAX_DIR_DEPTH: Int = 64

    private data class CentralDirEntry(
        val rawName: String,
        val compressedSize: Long,
        val uncompressedSize: Long,
    )

    /** Reads a ZIP archive directly from [file] without extracting to disk. */
    fun readZipFile(
        file: File,
        limits: ArchiveLimits = ArchiveLimits.DEFAULT,
        preferredSourceSets: Set<String>? = null,
    ): ReadSourceArchive {
        if (!file.isFile) {
            throw ArchiveSecurityException("Source archive does not exist or is not a file: ${file.name}")
        }
        val fileLen = file.length()
        if (fileLen > limits.maxCompressedBytes) {
            throw ArchiveLimitException(
                "Archive '${file.name}' size $fileLen bytes exceeds maxCompressedBytes ${limits.maxCompressedBytes}"
            )
        }
        val rawBytes = readBoundedBytes(file.inputStream(), limits.maxCompressedBytes, file.name)
        return readZipBytes(rawBytes, limits, preferredSourceSets, label = file.name)
    }

    /** Reads a ZIP archive from raw [archiveBytes] in memory without filesystem extraction. */
    fun readZipBytes(
        archiveBytes: ByteArray,
        limits: ArchiveLimits = ArchiveLimits.DEFAULT,
        preferredSourceSets: Set<String>? = null,
        label: String = "<archive>",
    ): ReadSourceArchive {
        if (archiveBytes.isEmpty()) {
            throw ArchiveSecurityException("Archive '$label' is empty (0 bytes)")
        }
        if (archiveBytes.size.toLong() > limits.maxCompressedBytes) {
            throw ArchiveLimitException(
                "Archive '$label' size ${archiveBytes.size} bytes exceeds maxCompressedBytes ${limits.maxCompressedBytes}"
            )
        }
        val archiveSha = ManifestHashes.sha256Hex(archiveBytes)

        // Parse the real End-of-Central-Directory & Central Directory entries first, rejecting
        // symlinks/FIFOs/devices/sockets and gathering authoritative per-entry compressed sizes.
        val cdEntries = parseAndVerifyCentralDirectory(archiveBytes, limits, label)
        val cdByRawName = LinkedHashMap<String, CentralDirEntry>(cdEntries.size)
        for (cd in cdEntries) {
            if (cd.rawName in cdByRawName) {
                throw ArchiveSecurityException("Duplicate ZIP Central Directory entry '${cd.rawName}' in '$label'")
            }
            cdByRawName[cd.rawName] = cd
        }

        val countingInput = CountingInputStream(ByteArrayInputStream(archiveBytes))
        val seenExact = HashSet<String>()
        val seenLower = HashMap<String, String>()
        val seenLocalRawNames = HashSet<String>()
        val rawKtEntries = ArrayList<Pair<String, ByteArray>>()
        val licenseEntries = ArrayList<LicenseEntry>()
        var hasClassFiles = false
        var hasJavaFiles = false
        var kmpMetadataText: String? = null

        var entryCount = 0
        var totalExpanded = 0L

        try {
            ZipInputStream(countingInput, Charsets.UTF_8).use { zis ->
                while (true) {
                    val entry: ZipEntry = try {
                        zis.nextEntry ?: break
                    } catch (e: IllegalArgumentException) {
                        throw ArchiveSecurityException("Invalid ZIP entry header or UTF-8 entry name in '$label': ${e.message}", e)
                    } catch (e: ZipException) {
                        throw ArchiveSecurityException("Malformed ZIP stream in '$label': ${e.message}", e)
                    }
                    entryCount++
                    if (entryCount > limits.maxEntryCount) {
                        throw ArchiveLimitException(
                            "Archive '$label' entry count exceeds limit ${limits.maxEntryCount}"
                        )
                    }

                    val rawName = entry.name
                    val cdEntry = cdByRawName[rawName]
                        ?: throw ArchiveSecurityException(
                            "Local ZIP entry '$rawName' in '$label' is absent from Central Directory (header mismatch)"
                        )
                    if (!seenLocalRawNames.add(rawName)) {
                        throw ArchiveSecurityException("Duplicate local ZIP entry '$rawName' in '$label'")
                    }

                    val isDir = entry.isDirectory
                    val normalizedPath = validateAndNormalizePath(rawName, isDir, limits.maxPathLength, label)

                    if (normalizedPath.isNotEmpty()) {
                        if (!seenExact.add(normalizedPath)) {
                            throw ArchiveSecurityException("Duplicate or colliding path '$normalizedPath' in archive '$label'")
                        }
                        val lower = normalizedPath.lowercase(Locale.ROOT)
                        val prev = seenLower.put(lower, normalizedPath)
                        if (prev != null) {
                            throw ArchiveSecurityException(
                                "Case-insensitive path collision in archive '$label': '$prev' vs '$normalizedPath'"
                            )
                        }
                    }

                    if (!isDir) {
                        val entryStartPos = countingInput.bytesRead
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(BUFFER_SIZE)
                        var entryExpanded = 0L
                        while (true) {
                            val read = try {
                                zis.read(buf)
                            } catch (e: ZipException) {
                                throw ArchiveSecurityException("Corrupt compressed data for '$normalizedPath' in '$label': ${e.message}", e)
                            }
                            if (read < 0) break
                            entryExpanded += read
                            totalExpanded += read
                            if (entryExpanded > limits.maxSingleFileBytes) {
                                throw ArchiveLimitException(
                                    "Entry '$normalizedPath' in '$label' exceeds maxSingleFileBytes ${limits.maxSingleFileBytes}"
                                )
                            }
                            if (totalExpanded > limits.maxExpandedBytes) {
                                throw ArchiveLimitException(
                                    "Archive '$label' expanded size exceeds maxExpandedBytes ${limits.maxExpandedBytes}"
                                )
                            }
                            // Per-entry expansion ratio check (immune to padding entries in the same archive)
                            if (entryExpanded >= limits.minBytesForRatioCheck) {
                                val entryCompressed = when {
                                    cdEntry.compressedSize > 0L -> cdEntry.compressedSize
                                    entry.compressedSize > 0L -> entry.compressedSize
                                    else -> maxOf(1L, countingInput.bytesRead - entryStartPos)
                                }
                                val entryRatio = entryExpanded.toDouble() / maxOf(entryCompressed, 1L).toDouble()
                                if (entryRatio > limits.maxExpansionRatio) {
                                    throw ArchiveLimitException(
                                        "Entry '$normalizedPath' expansion ratio ${"%.1f".format(Locale.ROOT, entryRatio)}x " +
                                            "exceeds limit ${limits.maxExpansionRatio}x"
                                    )
                                }
                            }
                            // Overall archive expansion ratio check
                            if (totalExpanded >= limits.minBytesForRatioCheck) {
                                val compressedSoFar = maxOf(countingInput.bytesRead, 1L)
                                val overallRatio = totalExpanded.toDouble() / compressedSoFar.toDouble()
                                if (overallRatio > limits.maxExpansionRatio) {
                                    throw ArchiveLimitException(
                                        "Archive '$label' expansion ratio ${"%.1f".format(Locale.ROOT, overallRatio)}x " +
                                            "exceeds limit ${limits.maxExpansionRatio}x"
                                    )
                                }
                            }
                            out.write(buf, 0, read)
                        }

                        val entryBytes = out.toByteArray()
                        when {
                            normalizedPath.endsWith(".kt") -> rawKtEntries += normalizedPath to entryBytes
                            normalizedPath.endsWith(".class") -> hasClassFiles = true
                            normalizedPath.endsWith(".java") -> hasJavaFiles = true
                            normalizedPath == "META-INF/kotlin-project-structure-metadata.json" -> {
                                kmpMetadataText = decodeStrictUtf8(entryBytes, normalizedPath, label)
                            }
                        }
                        if (isLicenseOrNoticePath(normalizedPath)) {
                            licenseEntries += LicenseEntry(
                                path = normalizedPath,
                                sha256 = ManifestHashes.sha256Hex(entryBytes),
                                bytes = entryBytes,
                            )
                        }
                    }
                    zis.closeEntry()
                }
            }
        } catch (e: ArchiveSecurityException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw ArchiveSecurityException("Invalid ZIP archive '$label': ${e.message}", e)
        } catch (e: IOException) {
            throw ArchiveSecurityException("Malformed ZIP archive '$label': ${e.message}", e)
        }

        if (entryCount != cdEntries.size || seenLocalRawNames.size != cdEntries.size) {
            throw ArchiveSecurityException(
                "ZIP local entry count ($entryCount) does not match Central Directory entry count (${cdEntries.size}) in '$label'"
            )
        }

        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val layout = classifyAndSelectSourceSets(rawKtEntries, kmpMetadataText, preferredSourceSets, label)

        val selectedKtFiles = layout.selectedEntries
            .sortedWith(compareBy(cmp) { it.first })
            .map { (path, pair) ->
                val (sourceSet, bytes) = pair
                val text = decodeStrictUtf8(bytes, path, label)
                SourceFileEntry(
                    path = path,
                    sourceSet = sourceSet,
                    bytes = bytes,
                    text = text,
                    sha256 = ManifestHashes.sha256Hex(bytes),
                )
            }

        val sortedLicenses = licenseEntries.sortedWith(compareBy(cmp) { it.path })

        return ReadSourceArchive(
            archiveSha256 = archiveSha,
            compressedBytes = archiveBytes.size.toLong(),
            expandedBytes = totalExpanded,
            totalEntries = entryCount,
            sourceSets = layout.selectedSourceSets.sortedWith(cmp),
            selectionReason = layout.selectionReason,
            kotlinFiles = selectedKtFiles,
            licenseFiles = sortedLicenses,
            hasClassFiles = hasClassFiles,
            hasJavaFiles = hasJavaFiles,
            hasKmpStructureMetadata = kmpMetadataText != null,
            kmpStructureMetadataText = kmpMetadataText,
        )
    }

    /**
     * Reads Kotlin sources from a local project directory [rootDir] deterministically using
     * `Files.walkFileTree` (no symlink following), rejecting directory/file symlinks, special files,
     * case collisions, invalid UTF-8, and size/entry-count ceilings.
     */
    fun readDirectory(
        rootDir: File,
        limits: ArchiveLimits = ArchiveLimits.DEFAULT,
        sourceSetName: String = "main",
    ): ReadSourceArchive {
        val rootPath = rootDir.toPath().toAbsolutePath().normalize()
        if (Files.isSymbolicLink(rootPath)) {
            throw ArchiveSecurityException("Root source directory must not be a symbolic link: ${rootDir.name}")
        }
        if (!Files.isDirectory(rootPath)) {
            throw ArchiveSecurityException("Source directory does not exist: ${rootDir.name}")
        }
        val canonicalRootPath = rootPath.toRealPath()

        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val seenExact = HashSet<String>()
        val seenLower = HashMap<String, String>()
        val discoveredFiles = ArrayList<Pair<String, Path>>()
        var entryCount = 0

        Files.walkFileTree(
            rootPath,
            emptySet(),
            MAX_DIR_DEPTH,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir == rootPath) return FileVisitResult.CONTINUE
                    if (attrs.isSymbolicLink || attrs.isOther || !attrs.isDirectory) {
                        throw ArchiveSecurityException("Symbolic link or non-directory entry is forbidden: ${dir.fileName}")
                    }
                    if (!dir.toRealPath().startsWith(canonicalRootPath)) {
                        throw ArchiveSecurityException("Directory entry escapes source root: ${dir.fileName}")
                    }
                    entryCount++
                    if (entryCount > limits.maxEntryCount) {
                        throw ArchiveLimitException("Directory entry count exceeds limit ${limits.maxEntryCount}")
                    }
                    val rel = rootPath.relativize(dir).toString().replace('\\', '/')
                    val normalized = validateAndNormalizePath(rel, isDir = true, maxPathLength = limits.maxPathLength, label = rootDir.name)
                    if (normalized.isNotEmpty()) {
                        if (!seenExact.add(normalized)) {
                            throw ArchiveSecurityException("Duplicate directory path '$normalized'")
                        }
                        val lower = normalized.lowercase(Locale.ROOT)
                        val prev = seenLower.put(lower, normalized)
                        if (prev != null) {
                            throw ArchiveSecurityException("Case-insensitive path collision: '$prev' vs '$normalized'")
                        }
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isSymbolicLink || attrs.isOther || !attrs.isRegularFile) {
                        throw ArchiveSecurityException("Symbolic link or special file is forbidden in source directory: ${file.fileName}")
                    }
                    if (!file.toRealPath().startsWith(canonicalRootPath)) {
                        throw ArchiveSecurityException("File entry escapes source root: ${file.fileName}")
                    }
                    entryCount++
                    if (entryCount > limits.maxEntryCount) {
                        throw ArchiveLimitException("Directory entry count exceeds limit ${limits.maxEntryCount}")
                    }
                    val rel = rootPath.relativize(file).toString().replace('\\', '/')
                    val normalized = validateAndNormalizePath(rel, isDir = false, maxPathLength = limits.maxPathLength, label = rootDir.name)
                    if (!seenExact.add(normalized)) {
                        throw ArchiveSecurityException("Duplicate or colliding path '$normalized'")
                    }
                    val lower = normalized.lowercase(Locale.ROOT)
                    val prev = seenLower.put(lower, normalized)
                    if (prev != null) {
                        throw ArchiveSecurityException("Case-insensitive path collision: '$prev' vs '$normalized'")
                    }
                    discoveredFiles += normalized to file
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    throw ArchiveSecurityException("Failed to traverse '${file.fileName}': ${exc.message}", exc)
                }
            }
        )

        discoveredFiles.sortWith(compareBy(cmp) { it.first })

        val ktEntries = ArrayList<SourceFileEntry>()
        val licenseEntries = ArrayList<LicenseEntry>()
        var hasClassFiles = false
        var hasJavaFiles = false
        var totalBytes = 0L
        val md = MessageDigest.getInstance("SHA-256")

        for ((normalized, filePath) in discoveredFiles) {
            val bytes = readBoundedBytes(Files.newInputStream(filePath), limits.maxSingleFileBytes, normalized)
            totalBytes += bytes.size
            if (totalBytes > limits.maxExpandedBytes) {
                throw ArchiveLimitException("Directory total bytes exceeds limit ${limits.maxExpandedBytes}")
            }

            val sha = ManifestHashes.sha256Hex(bytes)
            ManifestHashes.updateLengthPrefixedUtf8(md, normalized)
            ManifestHashes.updateLengthPrefixedUtf8(md, sha)

            when {
                normalized.endsWith(".kt") -> {
                    val text = decodeStrictUtf8(bytes, normalized, rootDir.name)
                    ktEntries += SourceFileEntry(
                        path = normalized,
                        sourceSet = sourceSetName,
                        bytes = bytes,
                        text = text,
                        sha256 = sha,
                    )
                }
                normalized.endsWith(".class") -> hasClassFiles = true
                normalized.endsWith(".java") -> hasJavaFiles = true
            }
            if (isLicenseOrNoticePath(normalized)) {
                licenseEntries += LicenseEntry(path = normalized, sha256 = sha, bytes = bytes)
            }
        }

        return ReadSourceArchive(
            archiveSha256 = ManifestHashes.toLowerHex(md.digest()),
            compressedBytes = totalBytes,
            expandedBytes = totalBytes,
            totalEntries = entryCount,
            sourceSets = listOf(sourceSetName),
            selectionReason = "local-project-directory",
            kotlinFiles = ktEntries.sortedWith(compareBy(cmp) { it.path }),
            licenseFiles = licenseEntries.sortedWith(compareBy(cmp) { it.path }),
            hasClassFiles = hasClassFiles,
            hasJavaFiles = hasJavaFiles,
            hasKmpStructureMetadata = false,
            kmpStructureMetadataText = null,
        )
    }

    /**
     * Locates the authoritative ZIP End-of-Central-Directory record (supporting ZIP64 EOCD locator)
     * and iterates strictly over Central Directory headers (`PK\x01\x02`), rejecting non-regular
     * Unix modes (symlinks `0xA000`, FIFOs `0x1000`, devices `0x2000`/`0x6000`, sockets `0xC000`).
     */
    private fun parseAndVerifyCentralDirectory(
        bytes: ByteArray,
        limits: ArchiveLimits,
        label: String,
    ): List<CentralDirEntry> {
        if (bytes.size < 22) {
            throw ArchiveSecurityException("Input '$label' is too small to be a valid ZIP archive (${bytes.size} bytes)")
        }

        // Locate EOCD backwards from end of archive (comment length <= 65535)
        val minEocdPos = maxOf(0, bytes.size - 22 - 65535)
        var eocdPos = -1
        var p = bytes.size - 22
        while (p >= minEocdPos) {
            if (readU32Le(bytes, p) == ZIP_EOCD_SIGNATURE) {
                val commentLen = readU16Le(bytes, p + 20)
                if (p + 22 + commentLen == bytes.size) {
                    eocdPos = p
                    break
                }
            }
            p--
        }
        if (eocdPos < 0) {
            throw ArchiveSecurityException("Missing ZIP End-of-Central-Directory record in '$label'")
        }

        val diskNum = readU16Le(bytes, eocdPos + 4)
        val cdDiskNum = readU16Le(bytes, eocdPos + 6)
        if (diskNum != 0 || cdDiskNum != 0) {
            throw ArchiveSecurityException("Multi-disk ZIP archives are forbidden in '$label'")
        }

        var entryCount = readU16Le(bytes, eocdPos + 10).toLong()
        var cdSize = readU32LeUnsigned(bytes, eocdPos + 12)
        var cdOffset = readU32LeUnsigned(bytes, eocdPos + 16)

        // Check ZIP64 EOCD locator immediately preceding EOCD
        if (eocdPos >= 20 && readU32Le(bytes, eocdPos - 20) == ZIP64_LOCATOR_SIGNATURE) {
            val z64Offset = readU64Le(bytes, eocdPos - 12)
            if (z64Offset < 0L || z64Offset > (eocdPos - 20 - 56).toLong()) {
                throw ArchiveSecurityException("Invalid ZIP64 EOCD offset in '$label'")
            }
            val z64 = z64Offset.toInt()
            if (readU32Le(bytes, z64) != ZIP64_EOCD_SIGNATURE) {
                throw ArchiveSecurityException("Invalid ZIP64 EOCD signature in '$label'")
            }
            entryCount = readU64Le(bytes, z64 + 32)
            cdSize = readU64Le(bytes, z64 + 40)
            cdOffset = readU64Le(bytes, z64 + 48)
        } else if (entryCount == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            throw ArchiveSecurityException("ZIP64 sentinel values present without ZIP64 EOCD locator in '$label'")
        }

        if (entryCount < 0L || entryCount > limits.maxEntryCount.toLong()) {
            throw ArchiveLimitException("ZIP Central Directory entry count $entryCount exceeds limit ${limits.maxEntryCount} in '$label'")
        }
        if (cdOffset < 0L || cdSize < 0L || cdOffset + cdSize > eocdPos.toLong()) {
            throw ArchiveSecurityException("ZIP Central Directory bounds [$cdOffset, ${cdOffset + cdSize}) exceed archive in '$label'")
        }

        val entries = ArrayList<CentralDirEntry>(entryCount.toInt())
        var pos = cdOffset.toInt()
        val cdEnd = (cdOffset + cdSize).toInt()
        var idx = 0L

        while (idx < entryCount) {
            if (pos + 46 > cdEnd) {
                throw ArchiveSecurityException("Truncated ZIP Central Directory header #$idx in '$label'")
            }
            if (readU32Le(bytes, pos) != ZIP_CD_SIGNATURE) {
                throw ArchiveSecurityException("Corrupt ZIP Central Directory signature at offset $pos in '$label'")
            }
            val versionMadeBy = readU16Le(bytes, pos + 4)
            val hostOs = (versionMadeBy ushr 8) and 0xFF
            var compSize = readU32LeUnsigned(bytes, pos + 20)
            var uncompSize = readU32LeUnsigned(bytes, pos + 24)
            val nameLen = readU16Le(bytes, pos + 28)
            val extraLen = readU16Le(bytes, pos + 30)
            val commentLen = readU16Le(bytes, pos + 32)
            val externalAttrs = readU32Le(bytes, pos + 38)

            val nextPos = pos + 46 + nameLen + extraLen + commentLen
            if (nextPos > cdEnd || nextPos < pos) {
                throw ArchiveSecurityException("ZIP Central Directory entry #$idx overflows directory bounds in '$label'")
            }

            val nameBytes = bytes.copyOfRange(pos + 46, pos + 46 + nameLen)
            val rawName = decodeStrictUtf8(nameBytes, "<zip-entry-$idx>", label)

            // Parse ZIP64 extra field (header ID 0x0001) if sizes are 0xFFFFFFFF
            if (compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL) {
                val (z64Uncomp, z64Comp) = readZip64SizesFromExtra(
                    bytes, pos + 46 + nameLen, extraLen, uncompSize, compSize
                )
                uncompSize = z64Uncomp
                compSize = z64Comp
            }

            val unixMode = (externalAttrs ushr 16) and 0xFFFF
            val fileType = unixMode and UNIX_FILE_TYPE_MASK
            if ((hostOs == 3 || unixMode != 0) &&
                fileType != UNIX_REGULAR_FILE &&
                fileType != UNIX_DIRECTORY &&
                fileType != UNIX_UNSPECIFIED
            ) {
                throw ArchiveSecurityException(
                    "Forbidden non-regular Unix file mode 0x${unixMode.toString(16)} (type 0x${fileType.toString(16)}) " +
                        "for entry '$rawName' in archive '$label'"
                )
            }

            entries += CentralDirEntry(
                rawName = rawName,
                compressedSize = compSize,
                uncompressedSize = uncompSize,
            )
            pos = nextPos
            idx++
        }

        if (pos != cdEnd) {
            throw ArchiveSecurityException("Trailing unexpected bytes in ZIP Central Directory of '$label'")
        }
        return entries
    }

    private fun readZip64SizesFromExtra(
        bytes: ByteArray,
        extraStart: Int,
        extraLen: Int,
        origUncomp: Long,
        origComp: Long,
    ): Pair<Long, Long> {
        var pos = extraStart
        val end = extraStart + extraLen
        while (pos + 4 <= end) {
            val headerId = readU16Le(bytes, pos)
            val dataSize = readU16Le(bytes, pos + 2)
            pos += 4
            if (pos + dataSize > end) break
            if (headerId == 0x0001) {
                var off = pos
                var u = origUncomp
                var c = origComp
                if (u == 0xFFFFFFFFL && off + 8 <= pos + dataSize) {
                    u = readU64Le(bytes, off)
                    off += 8
                }
                if (c == 0xFFFFFFFFL && off + 8 <= pos + dataSize) {
                    c = readU64Le(bytes, off)
                }
                return u to c
            }
            pos += dataSize
        }
        return origUncomp to origComp
    }

    private data class SourceSetSelection(
        val selectedSourceSets: List<String>,
        val selectionReason: String,
        val selectedEntries: List<Pair<String, Pair<String, ByteArray>>>,
    )

    private fun classifyAndSelectSourceSets(
        rawKtEntries: List<Pair<String, ByteArray>>,
        kmpMetadataText: String?,
        preferredSourceSets: Set<String>?,
        label: String,
    ): SourceSetSelection {
        if (rawKtEntries.isEmpty()) {
            return SourceSetSelection(
                selectedSourceSets = listOf("main"),
                selectionReason = "empty-kotlin-sources",
                selectedEntries = emptyList(),
            )
        }

        val kmpDependsOn: Map<String, List<String>> = if (kmpMetadataText != null) {
            parseKmpStructureDependsOn(kmpMetadataText, label)
        } else {
            emptyMap()
        }

        fun expandWithAncestors(roots: Collection<String>, available: Set<String>): List<String> {
            val out = LinkedHashSet<String>()
            val queue = ArrayDeque<String>()
            for (r in roots) {
                if (r in available && out.add(r)) queue.addLast(r)
            }
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                for (dep in kmpDependsOn[cur].orEmpty()) {
                    if (dep in available && out.add(dep)) queue.addLast(dep)
                }
            }
            return out.toList()
        }

        // Detect KMP multi-source-set layout: e.g. commonMain/..., jvmMain/..., kotlMain/...,
        // or intermediate source sets declared in META-INF/kotlin-project-structure-metadata.json (e.g. nonJvm/, apple/).
        val knownMetadataSets: Set<String> = (kmpDependsOn.keys + kmpDependsOn.values.flatten()).toSet()
        val kmpPrefixRegex = Regex("^(?:src/)?([a-zA-Z][a-zA-Z0-9]*Main)/(?:kotlin/)?(.+)$")
        val genericDirRegex = Regex("^(?:src/)?([a-zA-Z][a-zA-Z0-9_-]*)/(?:kotlin/)?(.+)$")
        val kmpClassified = rawKtEntries.mapNotNull { (path, bytes) ->
            val mainMatch = kmpPrefixRegex.matchEntire(path)
            if (mainMatch != null) {
                return@mapNotNull Triple(mainMatch.groupValues[1], path, bytes)
            }
            if (knownMetadataSets.isNotEmpty()) {
                val metaMatch = genericDirRegex.matchEntire(path)
                if (metaMatch != null && metaMatch.groupValues[1] in knownMetadataSets) {
                    return@mapNotNull Triple(metaMatch.groupValues[1], path, bytes)
                }
            }
            null
        }

        if (kmpClassified.isNotEmpty() && kmpClassified.size < rawKtEntries.size) {
            val classifiedPaths = kmpClassified.map { it.second }.toSet()
            val unclassified = rawKtEntries.map { it.first }.filter { it !in classifiedPaths }
            throw ArchiveSecurityException(
                "Mixed KMP and unclassified Kotlin source paths in '$label' (unclassified: ${unclassified.take(5)}); " +
                    "refusing to silently merge incompatible platform source sets"
            )
        }

        if (kmpClassified.size == rawKtEntries.size) {
            val allSets = kmpClassified.map { it.first }.distinct()
            val availableSet = allSets.toSet()
            val chosenSets: List<String> = when {
                preferredSourceSets != null -> {
                    val direct = allSets.filter { it in preferredSourceSets }
                    if (direct.isEmpty()) {
                        throw ArchiveSecurityException(
                            "Requested KMP source sets $preferredSourceSets not found in '$label' (available: $allSets)"
                        )
                    }
                    expandWithAncestors(direct, availableSet)
                }
                "kotlMain" in availableSet -> {
                    val base = if ("commonMain" in availableSet) listOf("kotlMain", "commonMain") else listOf("kotlMain")
                    expandWithAncestors(base, availableSet)
                }
                "commonMain" in availableSet -> {
                    expandWithAncestors(listOf("commonMain"), availableSet)
                }
                allSets.size == 1 -> allSets
                "jvmMain" in availableSet && allSets.all { it == "jvmMain" || it in kmpDependsOn["jvmMain"].orEmpty() } -> {
                    expandWithAncestors(listOf("jvmMain"), availableSet)
                }
                else -> throw ArchiveSecurityException(
                    "Ambiguous KMP source-set layout in '$label': found multiple incompatible source sets " +
                        "${allSets.sorted()} with no commonMain/kotlMain selection"
                )
            }
            val chosenSetLookup = chosenSets.toSet()
            val reason = when {
                "kotlMain" in chosenSetLookup -> "kmp-kotl-source-set"
                "commonMain" in chosenSetLookup && kmpMetadataText != null -> "kmp-metadata-common-source-set"
                "commonMain" in chosenSetLookup -> "kmp-common-source-set"
                else -> "kmp-source-set:${chosenSets.joinToString("+")}"
            }
            return SourceSetSelection(
                selectedSourceSets = chosenSets,
                selectionReason = reason,
                selectedEntries = kmpClassified
                    .filter { it.first in chosenSetLookup }
                    .map { (ss, path, bytes) -> path to (ss to bytes) },
            )
        }

        // Standard src/main/kotlin/... layout
        if (rawKtEntries.all { it.first.startsWith("src/main/kotlin/") }) {
            return SourceSetSelection(
                selectedSourceSets = listOf("main"),
                selectionReason = "standard-src-main-kotlin",
                selectedEntries = rawKtEntries.map { (path, bytes) -> path to ("main" to bytes) },
            )
        }

        // src/<pkg>/... layout (e.g. src/geometry/Example.kt)
        if (rawKtEntries.all { it.first.startsWith("src/") }) {
            return SourceSetSelection(
                selectedSourceSets = listOf("main"),
                selectionReason = "src-root-kotlin",
                selectedEntries = rawKtEntries.map { (path, bytes) -> path to ("main" to bytes) },
            )
        }

        // Flat sources JAR layout (e.g. geometry/Example.kt)
        return SourceSetSelection(
            selectedSourceSets = listOf("main"),
            selectionReason = "flat-sources-jar",
            selectedEntries = rawKtEntries.map { (path, bytes) -> path to ("main" to bytes) },
        )
    }

    /**
     * Parses `dependsOn` source-set edges from `META-INF/kotlin-project-structure-metadata.json`
     * using a tiny zero-dependency JSON parser.
     */
    internal fun parseKmpStructureDependsOn(json: String, label: String): Map<String, List<String>> {
        val root = try {
            MiniJsonParser(json).parseValue() as? Map<*, *>
        } catch (e: Exception) {
            throw ArchiveSecurityException("Malformed kotlin-project-structure-metadata.json in '$label': ${e.message}", e)
        } ?: return emptyMap()
        val projectStructure = (root["projectStructure"] as? Map<*, *>) ?: root
        val sourceSets = projectStructure["sourceSets"] as? List<*> ?: return emptyMap()
        val result = LinkedHashMap<String, List<String>>()
        for (item in sourceSets) {
            val map = item as? Map<*, *> ?: continue
            val name = map["name"] as? String ?: continue
            val deps = (map["dependsOn"] as? List<*>)?.filterIsInstance<String>().orEmpty()
            result[name] = deps
        }
        return result
    }

    internal fun validateAndNormalizePath(
        rawName: String,
        isDir: Boolean,
        maxPathLength: Int,
        label: String,
    ): String {
        if (rawName.isEmpty()) {
            throw ArchiveSecurityException("Empty entry path in '$label'")
        }
        if (rawName.length > maxPathLength) {
            throw ArchiveLimitException("Entry path length ${rawName.length} exceeds maxPathLength $maxPathLength in '$label'")
        }
        for (c in rawName) {
            if (c == '\u0000' || c.code < 0x20) {
                throw ArchiveSecurityException("Control/NUL character in entry path '$rawName' of '$label'")
            }
            if (c == '\\') {
                throw ArchiveSecurityException("Backslash path separator is forbidden in '$rawName' of '$label'")
            }
        }
        if (rawName.startsWith("/")) {
            throw ArchiveSecurityException("Absolute path '$rawName' is forbidden in '$label'")
        }
        if (rawName.length >= 2 && rawName[1] == ':') {
            throw ArchiveSecurityException("Drive-qualified path '$rawName' is forbidden in '$label'")
        }
        val trimmed = if (isDir && rawName.endsWith("/")) rawName.dropLast(1) else rawName
        if (trimmed.isEmpty()) {
            if (isDir) return ""
            throw ArchiveSecurityException("Empty file path '$rawName' in '$label'")
        }
        val segments = trimmed.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw ArchiveSecurityException("Unsafe path traversal or empty segment in '$rawName' of '$label'")
            }
        }
        return trimmed
    }

    private fun readU16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun readU32LeUnsigned(bytes: ByteArray, offset: Int): Long =
        readU32Le(bytes, offset).toLong() and 0xFFFFFFFFL

    private fun readU64Le(bytes: ByteArray, offset: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((bytes[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return v
    }

    private fun decodeStrictUtf8(bytes: ByteArray, path: String, label: String): String {
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw ArchiveSecurityException("Invalid UTF-8 encoding in '$path' of '$label'", e)
        }
    }

    private fun isLicenseOrNoticePath(path: String): Boolean {
        val base = path.substringAfterLast('/').uppercase(Locale.ROOT)
        return base == "LICENSE" ||
            base.startsWith("LICENSE.") ||
            base.startsWith("LICENSE-") ||
            base == "NOTICE" ||
            base.startsWith("NOTICE.") ||
            base.startsWith("NOTICE-") ||
            base == "COPYING" ||
            base.startsWith("COPYING.")
    }

    private fun readBoundedBytes(stream: InputStream, maxBytes: Long, label: String): ByteArray {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(BUFFER_SIZE)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw ArchiveLimitException("Input '$label' exceeds byte limit $maxBytes")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) bytesRead += n
            return n
        }
    }

    /** Zero-dependency bounded JSON parser used strictly for `kotlin-project-structure-metadata.json`. */
    private class MiniJsonParser(private val text: String) {
        private var pos = 0
        private var depth = 0

        fun parseValue(): Any? {
            skipWs()
            if (pos >= text.length) error("Unexpected EOF in JSON")
            return when (val c = text[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { expect("true"); true }
                'f' -> { expect("false"); false }
                'n' -> { expect("null"); null }
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected character '$c' at offset $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            enter()
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < text.length && text[pos] == '}') {
                pos++; exit(); return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                if (pos >= text.length || text[pos] != ':') error("Expected ':' at offset $pos")
                pos++
                val value = parseValue()
                map[key] = value
                skipWs()
                if (pos >= text.length) error("Unterminated JSON object")
                when (text[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; exit(); return map }
                    else -> error("Expected ',' or '}' at offset $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            enter()
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < text.length && text[pos] == ']') {
                pos++; exit(); return list
            }
            while (true) {
                list += parseValue()
                skipWs()
                if (pos >= text.length) error("Unterminated JSON array")
                when (text[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; exit(); return list }
                    else -> error("Expected ',' or ']' at offset $pos")
                }
            }
        }

        private fun parseString(): String {
            if (pos >= text.length || text[pos] != '"') error("Expected '\"' at offset $pos")
            pos++
            val sb = StringBuilder()
            while (pos < text.length) {
                val c = text[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= text.length) error("Dangling escape in JSON string")
                        when (val esc = text[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > text.length) error("Truncated \\u escape")
                                val cp = text.substring(pos, pos + 4).toInt(16)
                                sb.append(cp.toChar())
                                pos += 4
                            }
                            else -> error("Invalid JSON escape '\\$esc'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (text[pos] == '-') pos++
            while (pos < text.length && text[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < text.length && text[pos] == '.') {
                isFloat = true; pos++
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                isFloat = true; pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                while (pos < text.length && text[pos] in '0'..'9') pos++
            }
            val raw = text.substring(start, pos)
            return if (isFloat) raw.toDouble() else raw.toLong()
        }

        private fun expect(lit: String) {
            if (!text.startsWith(lit, pos)) error("Expected '$lit' at offset $pos")
            pos += lit.length
        }

        private fun skipWs() {
            while (pos < text.length && text[pos] in " \t\r\n") pos++
        }

        private fun enter() {
            if (++depth > 32) error("JSON nesting depth exceeds limit")
        }

        private fun exit() {
            depth--
        }
    }
}
