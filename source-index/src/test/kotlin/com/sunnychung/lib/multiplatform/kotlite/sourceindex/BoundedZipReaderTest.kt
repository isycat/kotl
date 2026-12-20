package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BoundedZipReaderTest {

    private data class RawZipSpec(
        val nameBytes: ByteArray,
        val data: ByteArray,
        val versionMadeBy: Int = 0x031E,
        val externalAttrs: Int = 0x81A40000.toInt(),
        val deflate: Boolean = false,
    )

    private fun buildRawZip(entries: List<RawZipSpec>): ByteArray {
        val localOut = ByteArrayOutputStream()
        val cdOut = ByteArrayOutputStream()
        for (spec in entries) {
            val localOffset = localOut.size()
            val crc = CRC32().apply { update(spec.data) }.value.toInt()
            val (method, payload) = if (spec.deflate) {
                val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
                deflater.setInput(spec.data)
                deflater.finish()
                val compressed = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (!deflater.finished()) {
                    val n = deflater.deflate(buf)
                    if (n > 0) compressed.write(buf, 0, n)
                }
                deflater.end()
                8 to compressed.toByteArray()
            } else {
                0 to spec.data
            }

            // Local File Header (30 bytes + name)
            val lfh = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN)
            lfh.putInt(0x04034B50)
            lfh.putShort(20)
            lfh.putShort(0x0800) // UTF-8 flag
            lfh.putShort(method.toShort())
            lfh.putShort(0)
            lfh.putShort(0)
            lfh.putInt(crc)
            lfh.putInt(payload.size)
            lfh.putInt(spec.data.size)
            lfh.putShort(spec.nameBytes.size.toShort())
            lfh.putShort(0)
            localOut.write(lfh.array())
            localOut.write(spec.nameBytes)
            localOut.write(payload)

            // Central Directory Header (46 bytes + name)
            val cdh = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN)
            cdh.putInt(0x02014B50)
            cdh.putShort(spec.versionMadeBy.toShort())
            cdh.putShort(20)
            cdh.putShort(0x0800)
            cdh.putShort(method.toShort())
            cdh.putShort(0)
            cdh.putShort(0)
            cdh.putInt(crc)
            cdh.putInt(payload.size)
            cdh.putInt(spec.data.size)
            cdh.putShort(spec.nameBytes.size.toShort())
            cdh.putShort(0)
            cdh.putShort(0)
            cdh.putShort(0)
            cdh.putShort(0)
            cdh.putInt(spec.externalAttrs)
            cdh.putInt(localOffset)
            cdOut.write(cdh.array())
            cdOut.write(spec.nameBytes)
        }

        val cdOffset = localOut.size()
        val cdBytes = cdOut.toByteArray()
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
        eocd.putInt(0x06054B50)
        eocd.putShort(0)
        eocd.putShort(0)
        eocd.putShort(entries.size.toShort())
        eocd.putShort(entries.size.toShort())
        eocd.putInt(cdBytes.size)
        eocd.putInt(cdOffset)
        eocd.putShort(0)

        val out = ByteArrayOutputStream()
        out.write(localOut.toByteArray())
        out.write(cdBytes)
        out.write(eocd.array())
        return out.toByteArray()
    }

    private fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun readsValidSourcesAndPreservesLicensesAndKmpCommonLayout() {
        val zip = buildZip(
            listOf(
                "commonMain/kotlin/math/Calc.kt" to "package math\nfun inc(x: Int) = x + 1\n".toByteArray(),
                "jvmMain/kotlin/math/JvmOnly.kt" to "package math\nfun io() = java.io.File(\"a\")\n".toByteArray(),
                "META-INF/LICENSE.txt" to "MIT License\n".toByteArray(),
                "META-INF/NOTICE" to "Notice\n".toByteArray(),
            )
        )
        val read = BoundedZipReader.readZipBytes(zip)
        assertEquals(listOf("commonMain"), read.sourceSets)
        assertEquals("kmp-common-source-set", read.selectionReason)
        assertEquals(1, read.kotlinFiles.size)
        assertEquals("commonMain/kotlin/math/Calc.kt", read.kotlinFiles[0].path)
        assertEquals(2, read.licenseFiles.size)
        assertEquals(listOf("META-INF/LICENSE.txt", "META-INF/NOTICE"), read.licenseFiles.map { it.path })
    }

    @Test
    fun rejectsTraversalAbsoluteBackslashAndCaseCollisions() {
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(buildZip(listOf("../evil.kt" to "fun a() = 1".toByteArray())))
        }
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(buildZip(listOf("/abs/Evil.kt" to "fun a() = 1".toByteArray())))
        }
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(buildZip(listOf("a\\b.kt" to "fun a() = 1".toByteArray())))
        }
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(buildZip(listOf("C:drive/A.kt" to "fun a() = 1".toByteArray())))
        }
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(
                buildZip(
                    listOf(
                        "pkg/Foo.kt" to "fun a() = 1".toByteArray(),
                        "pkg/foo.kt" to "fun b() = 2".toByteArray(),
                    )
                )
            )
        }
    }

    @Test
    fun rejectsInvalidUtf8AndExpansionRatioBombs() {
        // Invalid UTF-8 in .kt file
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(
                buildZip(listOf("Bad.kt" to byteArrayOf(0xC3.toByte(), 0x28.toByte())))
            )
        }

        // Highly compressible zip bomb (500 KB of zeros compresses to ~550 bytes -> ~900x ratio!)
        val bomb = buildZip(listOf("Bomb.kt" to ByteArray(512 * 1024) { ' '.code.toByte() }))
        assertFailsWith<ArchiveLimitException> {
            BoundedZipReader.readZipBytes(bomb, ArchiveLimits(maxExpansionRatio = 50.0))
        }

        // Max expanded bytes ceiling
        assertFailsWith<ArchiveLimitException> {
            BoundedZipReader.readZipBytes(
                buildZip(listOf("Big.kt" to "a".repeat(2000).toByteArray())),
                ArchiveLimits(maxExpandedBytes = 1000, maxExpansionRatio = 1000.0),
            )
        }

        // Max entry count ceiling
        val many = (1..10).map { "F$it.kt" to "fun f$it() = $it\n".toByteArray() }
        assertFailsWith<ArchiveLimitException> {
            BoundedZipReader.readZipBytes(buildZip(many), ArchiveLimits(maxEntryCount = 5))
        }
    }

    @Test
    fun detectsClassOnlyJarWithoutExecutingBytecode() {
        val jar = buildZip(listOf("pkg/Foo.class" to byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte())))
        val read = BoundedZipReader.readZipBytes(jar)
        assertTrue(read.hasClassFiles)
        assertTrue(read.kotlinFiles.isEmpty())
    }

    @Test
    fun verifiesCentralDirectorySymlinkFifoDecoyPayloadDuplicatesInvalidUtf8AndEmptyArchive() {
        // Fake PK\x01\x02 Central Directory header with Unix symlink mode embedded inside a regular file payload
        val decoyCdHeader = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x02014B50)
            putShort(0x031E)
            putShort(20)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0)
            putInt(0)
            putInt(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0xA1FF0000.toInt()) // symlink mode inside payload bytes only!
            putInt(0)
        }.array()

        // 1a. Regular file containing decoy PK\x01\x02 bytes must NOT falsely fail
        val benignWithDecoy = buildRawZip(
            listOf(
                RawZipSpec("meta/decoy.bin".toByteArray(), decoyCdHeader),
                RawZipSpec("pkg/Ok.kt".toByteArray(), "package pkg\nfun ok() = 1\n".toByteArray()),
            )
        )
        val okRead = BoundedZipReader.readZipBytes(benignWithDecoy)
        assertEquals(1, okRead.kotlinFiles.size)

        // 1b. Real symlink entry (0xA000) in Central Directory alongside decoy PK\x01\x02 payload MUST fail
        val realSymlinkWithDecoy = buildRawZip(
            listOf(
                RawZipSpec("meta/decoy.bin".toByteArray(), decoyCdHeader),
                RawZipSpec(
                    nameBytes = "pkg/Link.kt".toByteArray(),
                    data = "/etc/passwd".toByteArray(),
                    versionMadeBy = 0x031E,
                    externalAttrs = 0xA1FF0000.toInt(),
                ),
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(realSymlinkWithDecoy)
        }

        // 2. Non-regular Unix FIFO entry (0x1000) in Central Directory MUST fail
        val fifoZip = buildRawZip(
            listOf(
                RawZipSpec(
                    nameBytes = "pkg/pipe.kt".toByteArray(),
                    data = ByteArray(0),
                    versionMadeBy = 0x031E,
                    externalAttrs = 0x11A40000,
                )
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(fifoZip)
        }

        // 3. Duplicate ZIP entry MUST fail
        val dupZip = buildRawZip(
            listOf(
                RawZipSpec("pkg/Dup.kt".toByteArray(), "package pkg\nfun a() = 1\n".toByteArray()),
                RawZipSpec("pkg/Dup.kt".toByteArray(), "package pkg\nfun a() = 2\n".toByteArray()),
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(dupZip)
        }

        // 4. Invalid UTF-8 ZIP entry name MUST fail with ArchiveSecurityException
        val badNameZip = buildRawZip(
            listOf(
                RawZipSpec(
                    nameBytes = byteArrayOf('p'.code.toByte(), '/'.code.toByte(), 0xFF.toByte(), 0xFE.toByte(), '.'.code.toByte(), 'k'.code.toByte(), 't'.code.toByte()),
                    data = "fun x() = 1\n".toByteArray(),
                )
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(badNameZip)
        }

        // 5. 0-byte archive MUST fail with ArchiveSecurityException
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(ByteArray(0))
        }
    }

    @Test
    fun rejectsPaddedPerEntryExpansionRatioBombAndFileDirCollisions() {
        // 1 MiB incompressible pseudo-random padding + 512 KiB spaces bomb:
        // Overall ratio is ~1.5x (well under 50x), yet Bomb.kt alone exceeds 500x -> MUST reject!
        val randomPadding = ByteArray(1024 * 1024).also { Random(42L).nextBytes(it) }
        val paddedBomb = buildZip(
            listOf(
                "assets/pad.bin" to randomPadding,
                "Bomb.kt" to ByteArray(512 * 1024) { ' '.code.toByte() },
            )
        )
        assertFailsWith<ArchiveLimitException> {
            BoundedZipReader.readZipBytes(paddedBomb, ArchiveLimits(maxExpansionRatio = 50.0))
        }

        // File vs directory collision (`pkg/Foo` vs `pkg/Foo/`)
        val fileVsDir = buildRawZip(
            listOf(
                RawZipSpec("pkg/Foo".toByteArray(), "x".toByteArray()),
                RawZipSpec("pkg/Foo/".toByteArray(), ByteArray(0), externalAttrs = 0x41ED0000),
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(fileVsDir)
        }

        // Directory case collision (`pkg/Foo/` vs `pkg/foo/`)
        val dirCaseCollision = buildRawZip(
            listOf(
                RawZipSpec("pkg/Foo/".toByteArray(), ByteArray(0), externalAttrs = 0x41ED0000),
                RawZipSpec("pkg/foo/".toByteArray(), ByteArray(0), externalAttrs = 0x41ED0000),
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(dirCaseCollision)
        }
    }

    @Test
    fun rejectsDirectorySymlinkOrJunctionEscapeInReadDirectory() {
        val tmp = Files.createTempDirectory("kotl-dir-symlink-test").toFile()
        try {
            val outside = File(tmp, "outside").apply { mkdirs() }
            File(outside, "Secret.kt").writeText("package secret\nfun leak() = 1\n")

            val srcRoot = File(tmp, "src").apply { mkdirs() }
            File(srcRoot, "Ok.kt").writeText("package ok\nfun ok() = 1\n")

            val linkPath = srcRoot.toPath().resolve("escaped")
            val createdLink = runCatching {
                Files.createSymbolicLink(linkPath, outside.toPath())
                true
            }.getOrElse {
                // On Windows without SeCreateSymbolicLinkPrivilege, create an NTFS directory junction (`mklink /J`)
                val isWin = System.getProperty("os.name").lowercase().contains("win")
                if (isWin) {
                    val proc = ProcessBuilder("cmd", "/c", "mklink", "/J", linkPath.toString(), outside.absolutePath)
                        .redirectErrorStream(true)
                        .start()
                    proc.waitFor() == 0 && Files.exists(linkPath)
                } else {
                    false
                }
            }
            assertTrue(createdLink, "Test environment failed to create either a symbolic link or directory junction")

            assertFailsWith<ArchiveSecurityException> {
                BoundedZipReader.readDirectory(srcRoot)
            }
        } finally {
            // Remove link entry safely before deleting outside directory
            runCatching { Files.deleteIfExists(File(tmp, "src/escaped").toPath()) }
            runCatching { tmp.deleteRecursively() }
        }
    }

    @Test
    fun honorsKmpMetadataDependsOnHierarchyAndRejectsAmbiguousMultiPlatformLayouts() {
        val kmpMeta = """
            {
              "formatVersion": "0.3.3",
              "sourceSets": [
                {"name": "commonMain", "dependsOn": []},
                {"name": "sharedMain", "dependsOn": ["commonMain"]},
                {"name": "kotlMain", "dependsOn": ["sharedMain"]},
                {"name": "jvmMain", "dependsOn": ["sharedMain"]}
              ]
            }
        """.trimIndent()
        val kmpZip = buildZip(
            listOf(
                "META-INF/kotlin-project-structure-metadata.json" to kmpMeta.toByteArray(),
                "commonMain/kotlin/a/Common.kt" to "package a\nfun c() = 1\n".toByteArray(),
                "sharedMain/kotlin/a/Shared.kt" to "package a\nfun s() = 2\n".toByteArray(),
                "kotlMain/kotlin/a/Kotl.kt" to "package a\nfun k() = 3\n".toByteArray(),
                "jvmMain/kotlin/a/Jvm.kt" to "package a\nfun j() = java.io.File(\"x\")\n".toByteArray(),
            )
        )
        val read = BoundedZipReader.readZipBytes(kmpZip)
        assertEquals(listOf("commonMain", "kotlMain", "sharedMain"), read.sourceSets)
        assertTrue(read.kotlinFiles.none { it.sourceSet == "jvmMain" })
        assertEquals(3, read.kotlinFiles.size)

        // Ambiguous sibling native source sets with no commonMain/kotlMain/preference MUST fail!
        val ambiguous = buildZip(
            listOf(
                "linuxMain/kotlin/a/L.kt" to "package a\nfun os() = \"linux\"\n".toByteArray(),
                "macosMain/kotlin/a/M.kt" to "package a\nfun os() = \"macos\"\n".toByteArray(),
            )
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(ambiguous)
        }
    }
}
