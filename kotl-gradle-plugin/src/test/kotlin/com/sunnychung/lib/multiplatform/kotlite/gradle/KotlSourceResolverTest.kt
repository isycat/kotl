package com.sunnychung.lib.multiplatform.kotlite.gradle

import com.sun.net.httpserver.HttpServer
import org.gradle.api.GradleException
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Targeted security and hardening unit tests for [KotlSourceResolver]:
 * path traversal confinement, HTTP 3xx redirect rejection, streaming byte ceilings,
 * cacheDir download containment/offline replay, and exact gradle.lockfile parsing.
 */
class KotlSourceResolverTest {

    @Test
    fun rejectsCoordinateTraversalAndUnsafeCharacters() {
        val tmp = Files.createTempDirectory("kotl-resolver-trav").toFile()
        try {
            val repo = File(tmp, "repo").apply { mkdirs() }
            val cacheDir = File(tmp, "cache").apply { mkdirs() }
            val repoUrls = listOf(repo.toURI().toString())

            val badCoords = listOf(
                Triple("../escape", "art", "1.0.0"),
                Triple("com.example", "../escape", "1.0.0"),
                Triple("com.example", "art", "../1.0.0"),
                Triple("com..example", "art", "1.0.0"),
                Triple("com.example", "..", "1.0.0"),
                Triple("com.example", ".", "1.0.0"),
                Triple("com.example", "art%2fbad", "1.0.0"),
                Triple("com.example", "art", "1.0.0?x=1"),
                Triple("com.example", "art", "1.0.0#frag"),
                Triple("com.example", "art\\bad", "1.0.0"),
            )
            for ((g, a, v) in badCoords) {
                assertFailsWith<GradleException>("Expected unsafe coordinate ($g, $a, $v) to be rejected") {
                    KotlSourceResolver.fetchPinnedMavenArtifact(
                        group = g,
                        artifact = a,
                        version = v,
                        classifier = "sources",
                        extension = "jar",
                        mavenRepoUrls = repoUrls,
                        offlineMode = false,
                        optional = false,
                        maxBytes = 1024 * 1024L,
                        cacheDir = cacheDir,
                    )
                }
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun rejectsHttpRedirectsEnforcesStreamingByteLimitsAndCachesDownloadsInsideCacheDir() {
        val tmp = Files.createTempDirectory("kotl-resolver-http").toFile()
        val redirectTargetHit = AtomicBoolean(false)
        val payload = KotlTestKitSupport.writeZipBytes(
            listOf("m/Ok.kt" to "package m\nfun ok() = 1\n".toByteArray())
        )
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val port = server.address.port
            val baseUrl = "http://127.0.0.1:$port"

            server.createContext("/secret-target") { ex ->
                redirectTargetHit.set(true)
                val body = "secret".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/com/example/redir/1.0.0/redir-1.0.0-sources.jar") { ex ->
                ex.responseHeaders.add("Location", "$baseUrl/secret-target")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
            server.createContext("/com/example/huge/1.0.0/huge-1.0.0-sources.jar") { ex ->
                // Send chunked (no Content-Length) oversized body to verify streaming bound!
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { out ->
                    val chunk = ByteArray(1024) { 'A'.code.toByte() }
                    repeat(10) { out.write(chunk) }
                }
            }
            server.createContext("/com/example/good/1.0.0/good-1.0.0-sources.jar") { ex ->
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
            server.start()

            val cacheDir = File(tmp, "cache").apply { mkdirs() }

            // 1. 302 redirect MUST be rejected without following Location header
            val redirEx = assertFailsWith<GradleException> {
                KotlSourceResolver.fetchPinnedMavenArtifact(
                    group = "com.example",
                    artifact = "redir",
                    version = "1.0.0",
                    classifier = "sources",
                    extension = "jar",
                    mavenRepoUrls = listOf(baseUrl),
                    offlineMode = false,
                    optional = false,
                    maxBytes = 1024 * 1024L,
                    cacheDir = cacheDir,
                )
            }
            assertTrue(redirEx.message.orEmpty().contains("redirect", ignoreCase = true), redirEx.message)
            assertFalse(redirectTargetHit.get(), "HTTP redirect target must never be contacted")

            // 2. Oversized chunked HTTP response MUST be rejected by streaming ceiling
            val hugeEx = assertFailsWith<GradleException> {
                KotlSourceResolver.fetchPinnedMavenArtifact(
                    group = "com.example",
                    artifact = "huge",
                    version = "1.0.0",
                    classifier = "sources",
                    extension = "jar",
                    mavenRepoUrls = listOf(baseUrl),
                    offlineMode = false,
                    optional = false,
                    maxBytes = 2048L,
                    cacheDir = cacheDir,
                )
            }
            assertTrue(hugeEx.message.orEmpty().contains("exceeds maximum allowed size", ignoreCase = true), hugeEx.message)

            // 3. Valid HTTP artifact downloads into cacheDir/downloads/... and replays offline after server stops
            val downloaded = KotlSourceResolver.fetchPinnedMavenArtifact(
                group = "com.example",
                artifact = "good",
                version = "1.0.0",
                classifier = "sources",
                extension = "jar",
                mavenRepoUrls = listOf(baseUrl),
                offlineMode = false,
                optional = false,
                maxBytes = 1024 * 1024L,
                cacheDir = cacheDir,
            )
            assertNotNull(downloaded)
            assertTrue(
                downloaded.canonicalPath.startsWith(File(cacheDir, "downloads").canonicalPath + File.separator),
                "Downloaded file must live strictly inside cacheDir/downloads, got: ${downloaded.canonicalPath}",
            )
            assertContentEquals(payload, downloaded.readBytes())

            // Stop server and verify offline replay hits the cached download cleanly!
            server.stop(0)
            val offlineReplay = KotlSourceResolver.fetchPinnedMavenArtifact(
                group = "com.example",
                artifact = "good",
                version = "1.0.0",
                classifier = "sources",
                extension = "jar",
                mavenRepoUrls = listOf(baseUrl),
                offlineMode = true,
                optional = false,
                maxBytes = 1024 * 1024L,
                cacheDir = cacheDir,
            )
            assertEquals(downloaded.canonicalFile, offlineReplay?.canonicalFile)
        } finally {
            runCatching { server.stop(0) }
            tmp.deleteRecursively()
        }
    }

    @Test
    fun parsesGradleLockfileCoordinatesAndRejectsEmptyOrCommentOnlyFiles() {
        val tmp = Files.createTempDirectory("kotl-lock-parse").toFile()
        try {
            val emptyLock = File(tmp, "empty.lockfile").apply { writeText("", Charsets.UTF_8) }
            assertEquals(emptySet(), KotlSourceResolver.parseGradleLockfileCoordinates(emptyLock))

            val headerOnlyLock = File(tmp, "header.lockfile").apply {
                writeText("# Generated by Gradle\nempty=kotlResolvable\n", Charsets.UTF_8)
            }
            assertEquals(emptySet(), KotlSourceResolver.parseGradleLockfileCoordinates(headerOnlyLock))

            val validLock = File(tmp, "valid.lockfile").apply {
                writeText(
                    """
                    # This is a Gradle generated file for dependency locking.
                    com.example:alpha:1.0.0=kotlResolvable
                    com.example:beta:2.3.4=compileClasspath,kotlResolvable
                    empty=
                    """.trimIndent() + "\n",
                    Charsets.UTF_8,
                )
            }
            assertEquals(
                setOf("com.example:alpha:1.0.0", "com.example:beta:2.3.4"),
                KotlSourceResolver.parseGradleLockfileCoordinates(validLock),
            )
        } finally {
            tmp.deleteRecursively()
        }
    }
}
