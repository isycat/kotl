package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class GradleMavenComplianceTest {

    private fun buildZipBytes(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun javaOnlySourceArchiveIsRejectedWithDedicatedJavaOnlyDiagnosticAndCached() {
        val dir = Files.createTempDirectory("kotl-java-only-")
        try {
            val jarFile = dir.resolve("java-lib-1.0.0-sources.jar").toFile()
            jarFile.writeBytes(
                buildZipBytes(
                    mapOf(
                        "com/example/Helper.java" to "package com.example;\npublic class Helper { public static int x() { return 1; } }\n",
                    ),
                ),
            )
            val cache = LocalIndexCache(dir.resolve("cache").toFile())
            val first = cache.indexZipArchive("com.example:java-lib:1.0.0", "jvm-sources", jarFile)
            assertTrue(first.hasJavaFiles)
            assertTrue(first.files.isEmpty())

            // Cache hit must also preserve hasJavaFiles!
            val second = cache.indexZipArchive("com.example:java-lib:1.0.0", "jvm-sources", jarFile)
            assertTrue(second.hasJavaFiles)

            val appCode = "package app\nfun main(): Int = 1\n"
            val appBytes = appCode.toByteArray(StandardCharsets.UTF_8)
            val appSha = ManifestHashes.sha256Hex(appBytes)
            val appMod = IndexedModuleInput(
                moduleId = "com.example:app:1.0.0",
                variant = "local-sources",
                archiveSha256 = appSha,
                dependencies = listOf("com.example:java-lib:1.0.0"),
                files = listOf(SourceFileEntry("app/Main.kt", "main", appBytes, appCode, appSha)),
                scannedFiles = listOf(TolerantKotlinScanner.scan("com.example:app:1.0.0", "app/Main.kt", appCode, appSha)),
            )

            val res = ReachabilityVerifier.verifyConsumption(
                consumerModuleId = appMod.moduleId,
                modules = listOf(second, appMod),
                profile = CompatibilityProfiles.SANDBOX_V1,
            )
            assertFalse(res.success)
            assertTrue(
                res.diagnostics.any { it.code == "JAVA_ONLY_SOURCE" && it.moduleId == "com.example:java-lib:1.0.0" },
                "Expected JAVA_ONLY_SOURCE diagnostic, got: ${res.diagnostics.map { it.format() }}",
            )
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun kmpMetadataIntermediateNonMainSourceSetResolvesAndMixedUnclassifiedFailsClosed() {
        val kmpMeta = """
            {
              "formatVersion": "0.3.3",
              "sourceSets": [
                { "name": "commonMain", "dependsOn": [] },
                { "name": "nonJvm", "dependsOn": ["commonMain"] },
                { "name": "kotlMain", "dependsOn": ["nonJvm"] }
              ]
            }
        """.trimIndent()
        val okZip = buildZipBytes(
            mapOf(
                "META-INF/kotlin-project-structure-metadata.json" to kmpMeta,
                "commonMain/kotlin/pkg/Common.kt" to "package pkg\nfun base(): Int = 10\n",
                "nonJvm/kotlin/pkg/Shared.kt" to "package pkg\nfun mid(): Int = base() + 5\n",
                "kotlMain/kotlin/pkg/Kotl.kt" to "package pkg\nfun top(): Int = mid() + 1\n",
            ),
        )
        val parsed = BoundedZipReader.readZipBytes(okZip, label = "kmp-inter.jar")
        assertTrue(parsed.hasKmpStructureMetadata)
        assertEquals(listOf("commonMain", "kotlMain", "nonJvm"), parsed.sourceSets)
        assertEquals(3, parsed.kotlinFiles.size)

        val mixedZip = buildZipBytes(
            mapOf(
                "commonMain/kotlin/pkg/Common.kt" to "package pkg\nfun base(): Int = 10\n",
                "loose/Unclassified.kt" to "package loose\nfun bad(): Int = 1\n",
            ),
        )
        assertFailsWith<ArchiveSecurityException> {
            BoundedZipReader.readZipBytes(mixedZip, label = "kmp-mixed.jar")
        }
    }

    @Test
    fun compatibilityProfileAllowedApiIdsEnforcesAllowlistAndChangesProfileDigest() {
        val base = CompatibilityProfiles.SANDBOX_IO_V1
        val restricted = CompatibilityProfile(
            id = "sandbox-io-restricted-v1",
            registryId = base.registryId,
            allowedFeatures = base.allowedFeatures,
            allowedCapabilities = base.allowedCapabilities,
            sandboxPolicy = base.sandboxPolicy,
            includeStdlib = true,
            allowedApiIds = setOf("stdlib.math.abs"), // deliberately omit println!
        )
        assertNotEquals(base.profileSha256, restricted.profileSha256)

        val code = "package app\nfun main() { println(\"hi\") }\n"
        val bytes = code.toByteArray(StandardCharsets.UTF_8)
        val sha = ManifestHashes.sha256Hex(bytes)
        val mod = IndexedModuleInput(
            moduleId = "com.example:app:1.0.0",
            variant = "local-sources",
            archiveSha256 = sha,
            files = listOf(SourceFileEntry("app/Main.kt", "main", bytes, code, sha)),
            scannedFiles = listOf(TolerantKotlinScanner.scan("com.example:app:1.0.0", "app/Main.kt", code, sha)),
        )

        val allowedRes = ReachabilityVerifier.verifyConsumption(mod.moduleId, listOf(mod), base)
        assertTrue(allowedRes.success, "Expected base profile to pass: ${allowedRes.diagnostics.map { it.format() }}")

        val deniedRes = ReachabilityVerifier.verifyConsumption(mod.moduleId, listOf(mod), restricted)
        assertFalse(deniedRes.success)
        assertTrue(
            deniedRes.diagnostics.any { it.code == "UNSUPPORTED_API" },
            "Expected UNSUPPORTED_API diagnostic, got: ${deniedRes.diagnostics.map { it.format() }}",
        )
    }
}
