package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReachabilityVerifierAndCacheTest {

    private fun moduleFromSources(
        moduleId: String,
        files: Map<String, String>,
        dependencies: List<String> = emptyList(),
        variant: String = "jvm-sources",
        optionalManifestBytes: ByteArray? = null,
        missingSourceReason: String? = null,
        hasClassFilesOnly: Boolean = false,
    ): IndexedModuleInput {
        val entries = files.entries.sortedBy { it.key }.map { (path, code) ->
            val bytes = code.toByteArray(Charsets.UTF_8)
            SourceFileEntry(path, "main", bytes, code, ManifestHashes.sha256Hex(bytes))
        }
        val scanned = entries.map { e ->
            TolerantKotlinScanner.scan(moduleId, e.path, e.text, e.sha256)
        }
        val archiveSha = ManifestHashes.sha256Hex(entries.joinToString("|") { "${it.path}:${it.sha256}" })
        return IndexedModuleInput(
            moduleId = moduleId,
            variant = variant,
            archiveSha256 = archiveSha,
            sourceSets = listOf("main"),
            selectionReason = "test-fixture",
            dependencies = dependencies,
            files = entries,
            scannedFiles = scanned,
            optionalManifestBytes = optionalManifestBytes,
            missingSourceReason = missingSourceReason,
            hasClassFilesOnly = hasClassFilesOnly,
        )
    }

    private fun writeZip(target: File, entries: Map<String, String>) {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        target.writeBytes(baos.toByteArray())
    }

    @Test
    fun fixture1_plainKotlinWithoutMetadataSucceedsAndMatchesReferenceAndRunsOffline() {
        val lib = moduleFromSources(
            moduleId = "com.example:math:1.0.0",
            files = mapOf("math/Ops.kt" to "package math\nfun add(a: Int, b: Int): Int = a + b\n"),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nimport math.add\nfun runApp(): Int = add(20, 22)\n"),
            dependencies = listOf("com.example:math:1.0.0"),
        )
        val profile = CompatibilityProfiles.SANDBOX_V1

        val selective = ReachabilityVerifier.verifyConsumption(":app", listOf(lib, app), profile, mode = VerificationMode.SELECTIVE)
        val fullRef = ReachabilityVerifier.verifyConsumption(":app", listOf(lib, app), profile, mode = VerificationMode.FULL_REFERENCE)

        assertTrue(selective.success, selective.diagnostics.joinToString { it.format() })
        assertTrue(fullRef.success, fullRef.diagnostics.joinToString { it.format() })

        // Offline ApprovedModuleBundle serialization + execution without Gradle/resolver
        val bundle = assertNotNull(selective.approvedBundle)
        val serialized = bundle.serializeBytes()
        val reloaded = ApprovedModuleBundle.parse(serialized)
        val interp = reloaded.createInterpreter(profile, entryExpression = "runApp()")
        val result = interp.eval() as IntValue
        assertEquals(42, result.value)
    }

    @Test
    fun fixture3_portableClampSucceedsSelectivelyWhileWholeLibraryPromiseFails() {
        val geometryCode =
            "package geometry\n\nfun clamp(x: Int): Int = if (x < 0) 0 else x\n\nfun save(x: Int, file: java.io.File) {\n    file.writeText(x.toString())\n}\n"
        val lib = moduleFromSources(
            moduleId = "com.example:geometry:1.2.0",
            files = mapOf("src/geometry/Example.kt" to geometryCode),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nimport geometry.clamp\nfun testClamp(): Int = clamp(-5) + clamp(7)\n"),
            dependencies = listOf("com.example:geometry:1.2.0"),
        )
        val profile = CompatibilityProfiles.SANDBOX_V1

        val selective = ReachabilityVerifier.verifyConsumption(":app", listOf(lib, app), profile, mode = VerificationMode.SELECTIVE)
        assertTrue(selective.success, selective.diagnostics.joinToString { it.format() })
        assertTrue("com.example:geometry:1.2.0#geometry.save(kotlin.Int,java.io.File)" in selective.excludedDeclarationIds)

        val interp = selective.approvedBundle!!.createInterpreter(profile, entryExpression = "testClamp()")
        assertEquals(7, (interp.eval() as IntValue).value)

        // Whole-library publication promise MUST fail because `save` uses java.io.File!
        val pubPublic = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:geometry:1.2.0",
            modules = listOf(lib),
            profile = profile,
            scope = CheckScope.PUBLIC_API,
        )
        assertFalse(pubPublic.success)
        assertTrue(pubPublic.diagnostics.isNotEmpty())

        // Narrow selected-api promise covering ONLY `clamp` succeeds and produces a valid manifest!
        val pubSelected = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:geometry:1.2.0",
            modules = listOf(lib),
            profile = profile,
            scope = CheckScope.SELECTED_API,
            selectedRootIds = listOf("com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)"),
            testSnippets = listOf("geometry.clamp(-10)"),
        )
        assertTrue(pubSelected.success, pubSelected.diagnostics.joinToString { it.format() })
        assertEquals(CheckMethod.STATIC_AND_EXECUTED, pubSelected.method)
        assertNotNull(pubSelected.manifest)
    }

    @Test
    fun fixture4_competingOverloadAndRelevantJvmInitializerRejectWithoutFalseSuccess() {
        val profile = CompatibilityProfiles.SANDBOX_V1

        // 4a: competing `clamp` overload with unsupported signature
        val overloadLib = moduleFromSources(
            moduleId = "com.example:overload:1.0.0",
            files = mapOf(
                "geometry/Clamp.kt" to """
                    package geometry
                    fun clamp(x: Int): Int = if (x < 0) 0 else x
                    fun clamp(x: java.io.File): Int = 0
                """.trimIndent() + "\n"
            ),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nimport geometry.clamp\nfun mainVal(): Int = clamp(3)\n"),
            dependencies = listOf("com.example:overload:1.0.0"),
        )
        val resOverload = ReachabilityVerifier.verifyConsumption(":app", listOf(overloadLib, app), profile)
        assertFalse(resOverload.success, "Competing overload with java.io.File must not be silently skipped")

        // 4b: relevant top-level JVM initializer in touched file
        val initLib = moduleFromSources(
            moduleId = "com.example:initlib:1.0.0",
            files = mapOf(
                "geometry/Clamp.kt" to """
                    package geometry
                    val log = java.io.File("x")
                    fun clamp(x: Int): Int = if (x < 0) 0 else x
                """.trimIndent() + "\n"
            ),
        )
        val app2 = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nimport geometry.clamp\nfun mainVal(): Int = clamp(3)\n"),
            dependencies = listOf("com.example:initlib:1.0.0"),
        )
        val resInit = ReachabilityVerifier.verifyConsumption(":app", listOf(initLib, app2), profile)
        assertFalse(resInit.success, "Relevant top-level JVM initializer must not be silently skipped")
    }

    @Test
    fun fixture5_kmpCommonExpectWithoutActualFailsNamingUnresolvedDeclaration() {
        val kmpLib = moduleFromSources(
            moduleId = "com.example:kmp:1.0.0",
            files = mapOf("commonMain/kotlin/kmp/Platform.kt" to "package kmp\nexpect fun platformTag(): String\n"),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nimport kmp.platformTag\nfun tag(): String = platformTag()\n"),
            dependencies = listOf("com.example:kmp:1.0.0"),
        )
        val res = ReachabilityVerifier.verifyConsumption(":app", listOf(kmpLib, app), CompatibilityProfiles.SANDBOX_V1)
        assertFalse(res.success)
        assertTrue(res.diagnostics.any { it.code == "UNRESOLVED_EXPECT" && it.unavailableItem?.contains("platformTag") == true })
    }

    @Test
    fun fixture6_missingSourceOrJarOnlyFailsCleanly() {
        val jarOnly = moduleFromSources(
            moduleId = "com.example:binary:1.0.0",
            files = emptyMap(),
            missingSourceReason = "Only binary JAR available; no sources artifact published",
            hasClassFilesOnly = true,
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nfun ok(): Int = 1\n"),
            dependencies = listOf("com.example:binary:1.0.0"),
        )
        val res = ReachabilityVerifier.verifyConsumption(":app", listOf(jarOnly, app), CompatibilityProfiles.SANDBOX_V1)
        assertFalse(res.success)
        assertTrue(res.diagnostics.any { it.code == "MISSING_SOURCE" && it.moduleId == "com.example:binary:1.0.0" })
    }

    @Test
    fun fixture7_forgedOrCorruptManifestHintReanalyzesOrRejectsUnderIntegrityPolicy() {
        val code = "package math\nfun ok(x: Int): Int = x + 1\n"
        val forgedManifest = """
            ---
            format: 1
            registry: "core-1"
            producer:
              compiler: "forged"
              language: "kotl-1"
            component:
              coordinates: "com.example:math:1.0.0"
              variant: "jvm-sources"
              sourceSets:
                - "main"
              archiveSha256: "${"0".repeat(64)}"
            status: "checked"
            requirements:
              features: []
              apiIds: []
              capabilities: []
              unknown: []
            dependencies: []
            files:
              - path: "math/Ok.kt"
                sha256: "${ManifestHashes.sha256Hex(code)}"
                status: "checked"
                requirements:
                  features: []
                  apiIds: []
                  capabilities: []
                  unknown: []
                declarations: []
            checks: []
            ...
        """.trimIndent() + "\n"

        val lib = moduleFromSources(
            moduleId = "com.example:math:1.0.0",
            files = mapOf("math/Ok.kt" to code),
            optionalManifestBytes = forgedManifest.toByteArray(Charsets.UTF_8),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("App.kt" to "package app\nimport math.ok\nfun runApp(): Int = ok(1)\n"),
            dependencies = listOf("com.example:math:1.0.0"),
        )

        // Under strict integrity policy (default): mismatched archive digest FAILS hard
        val strict = ReachabilityVerifier.verifyConsumption(
            ":app", listOf(lib, app), CompatibilityProfiles.SANDBOX_V1,
            hintPolicy = ManifestHintPolicy(verifyHints = true, failOnIntegrityMismatch = true),
        )
        assertFalse(strict.success)
        assertTrue(strict.diagnostics.any { it.code == "MANIFEST_INTEGRITY_FAILURE" })

        // Malformed optional YAML hint (not a digest mismatch) is ignored safely and reanalyzed from verified source
        val libMalformedHint = lib.copy(optionalManifestBytes = "not valid yaml".toByteArray())
        val fallback = ReachabilityVerifier.verifyConsumption(
            ":app", listOf(libMalformedHint, app), CompatibilityProfiles.SANDBOX_V1,
        )
        assertTrue(fallback.success)
        assertTrue(fallback.diagnostics.any { it.code == "MANIFEST_HINT_IGNORED" })
    }

    @Test
    fun fixture9_publicApiWithIncompatibleDefaultExpressionFailsPublication() {
        val lib = moduleFromSources(
            moduleId = "com.example:defexpr:1.0.0",
            files = mapOf(
                "demo/Api.kt" to "package demo\nfun f(x: Int = java.io.File(\"a\").hashCode()): Int = x\n"
            ),
        )
        val pub = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:defexpr:1.0.0",
            modules = listOf(lib),
            profile = CompatibilityProfiles.SANDBOX_V1,
            scope = CheckScope.PUBLIC_API,
        )
        assertFalse(pub.success, "Incompatible default parameter expression must fail publication verification")
    }

    @Test
    fun localCacheSkipsOpeningUnchangedArchivesAndInvalidatesSingleFileEdits() {
        val tmp = Files.createTempDirectory("kotl-cache-test").toFile()
        try {
            val cache = LocalIndexCache(File(tmp, "cache"))
            val libZip = File(tmp, "math-1.0.0-sources.jar")
            writeZip(libZip, mapOf("math/Ops.kt" to "package math\nfun add(a: Int, b: Int): Int = a + b\n"))

            val appDir = File(tmp, "app-src").apply { mkdirs() }
            val f1 = File(appDir, "One.kt").apply { writeText("package app\nimport math.add\nfun one(): Int = add(1, 2)\n") }
            val f2 = File(appDir, "Two.kt").apply { writeText("package app\nfun two(): Int = 2\n") }

            // Cold run: opens archive, scans files, analyzes bodies
            val m1 = MetricsCollector()
            val lib1 = cache.indexZipArchive("com.example:math:1.0.0", "jvm-sources", libZip, metrics = m1)
            val app1 = cache.indexSourceDirectory(":app", rootDir = appDir, dependencies = listOf("com.example:math:1.0.0"), metrics = m1)
            val res1 = cache.verifyConsumptionCached(":app", listOf(lib1, app1), CompatibilityProfiles.SANDBOX_V1, metrics = m1)
            assertTrue(res1.success)
            assertEquals(1, m1.archivesOpened)
            assertTrue(m1.bytesRead > 0)
            assertEquals(3, m1.filesScanned)
            assertTrue(m1.fullBodiesAnalyzed > 0)

            // Warm rerun with NO changes: archivesOpened == 0, bytesRead for archive == 0, filesScanned == 0, fullBodiesAnalyzed == 0!
            val m2 = MetricsCollector()
            val lib2 = cache.indexZipArchive("com.example:math:1.0.0", "jvm-sources", libZip, metrics = m2)
            assertEquals(0, m2.archivesOpened, "Unchanged archive must not be reopened")
            assertEquals(0L, m2.bytesRead, "Unchanged archive must read 0 bytes")
            val app2 = cache.indexSourceDirectory(":app", rootDir = appDir, dependencies = listOf("com.example:math:1.0.0"), metrics = m2)
            assertEquals(0, m2.filesScanned, "Unchanged local files must not be re-scanned")
            val res2 = cache.verifyConsumptionCached(":app", listOf(lib2, app2), CompatibilityProfiles.SANDBOX_V1, metrics = m2)
            assertTrue(res2.success)
            assertEquals(0, m2.fullBodiesAnalyzed, "Unchanged verification graph must hit cache")

            // Single-file edit in f2: only f2 is re-scanned, archive stays closed (archivesOpened == 0), verification re-runs
            f2.writeText("package app\nfun two(): Int = 20\n")
            val m3 = MetricsCollector()
            val lib3 = cache.indexZipArchive("com.example:math:1.0.0", "jvm-sources", libZip, metrics = m3)
            val app3 = cache.indexSourceDirectory(":app", rootDir = appDir, dependencies = listOf("com.example:math:1.0.0"), metrics = m3)
            val res3 = cache.verifyConsumptionCached(":app", listOf(lib3, app3), CompatibilityProfiles.SANDBOX_V1, metrics = m3)
            assertTrue(res3.success)
            assertEquals(0, m3.archivesOpened)
            assertEquals(1, m3.filesScanned, "Only the single modified file should be re-scanned")
            assertTrue(m3.fullBodiesAnalyzed > 0, "Modified body must invalidate verification cache")
            assertEquals(20, (res3.approvedBundle!!.createInterpreter(CompatibilityProfiles.SANDBOX_V1, "two()").eval() as IntValue).value)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun deniedCapabilityInSandboxV1IsRejectedUnlessGranted() {
        val lib = moduleFromSources(
            moduleId = "com.example:printer:1.0.0",
            files = mapOf("p/Log.kt" to "package p\nfun shout(): Int { println(\"hi\"); return 1 }\n"),
        )
        val resPure = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:printer:1.0.0",
            modules = listOf(lib),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertFalse(resPure.success)
        assertTrue(resPure.diagnostics.any { it.code == "DENIED_CAPABILITY" && it.unavailableItem == "WRITE_OUTPUT" })

        val resIo = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:printer:1.0.0",
            modules = listOf(lib),
            profile = CompatibilityProfiles.SANDBOX_IO_V1,
        )
        assertTrue(resIo.success, resIo.diagnostics.joinToString { it.format() })
    }

    @Test
    fun preservesExplicitOperatorImportDuringSelectiveFiltering() {
        val opsLib = moduleFromSources(
            moduleId = "com.example:ops:1.0.0",
            files = mapOf(
                "ops/Vec.kt" to """
                    package ops
                    class Vec(val x: Int)
                    operator fun Vec.plus(other: Vec): Vec = Vec(this.x + other.x)
                    fun unusedJvm(f: java.io.File): Int = f.hashCode()
                """.trimIndent() + "\n"
            ),
        )
        // Non-root intermediate module with CRLF line endings so filterKotlinSourcePreservingLines filters imports & decls
        val midCode = "package mid\r\nimport ops.Vec\r\nimport ops.plus\r\nimport java.io.File\r\n" +
            "fun sumVec(): Int = (Vec(17) + Vec(25)).x\r\n" +
            "fun unusedMidJvm(f: File): Int = f.hashCode()\r\n"
        val midLib = moduleFromSources(
            moduleId = "com.example:mid:1.0.0",
            files = mapOf("mid/Calc.kt" to midCode),
            dependencies = listOf("com.example:ops:1.0.0"),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf(
                "app/App.kt" to """
                    package app
                    import mid.sumVec
                    fun runSum(): Int = sumVec()
                """.trimIndent() + "\n"
            ),
            dependencies = listOf("com.example:mid:1.0.0"),
        )

        // 1. Direct verification of filterKotlinSourcePreservingLines:
        //    - preserves explicit operator import `import ops.plus` even when `plus` is invoked as `+`
        //    - blanks unused `import java.io.File` and `unusedMidJvm`
        //    - preserves CRLF (`\r\n`) line endings identically
        val midScanned = midLib.scannedFiles.single()
        val keptDecl = midScanned.declarations.single { it.name == "sumVec" }
        val filtered = ReachabilityVerifier.filterKotlinSourcePreservingLines(
            originalCode = midCode,
            scannedFile = midScanned,
            includedDecls = listOf(keptDecl),
            stripActualIds = emptySet(),
            preserveOperatorImportNames = setOf("plus"),
        )
        assertTrue(filtered.contains("import ops.plus"), "Explicit operator import must be preserved:\n$filtered")
        assertTrue(filtered.contains("import ops.Vec"), "Used type import must be preserved:\n$filtered")
        assertFalse(filtered.contains("java.io.File"), "Unused JVM import should be blanked:\n$filtered")
        assertFalse(filtered.contains("unusedMidJvm"), "Unused JVM decl should be blanked:\n$filtered")
        assertEquals(midCode.count { it == '\r' }, filtered.count { it == '\r' }, "CRLF \\r bytes must be preserved")
        assertEquals(midCode.count { it == '\n' }, filtered.count { it == '\n' }, "Line count must be preserved")

        // 2. Selective closure enqueues `operator fun Vec.plus` from `import ops.plus` while excluding unused JVM decls
        val closureRes = ReachabilityVerifier.verifyConsumption(":app", listOf(opsLib, midLib, app), CompatibilityProfiles.SANDBOX_V1)
        assertTrue(
            closureRes.includedDeclarationIds.any { it.contains("ops.Vec.plus(") || it.contains("Vec.plus(") },
            "Expected operator fun Vec.plus to be enqueued from `import ops.plus`, got: ${closureRes.includedDeclarationIds}",
        )
        assertTrue("com.example:ops:1.0.0#ops.unusedJvm(java.io.File)" in closureRes.excludedDeclarationIds)
        assertTrue("com.example:mid:1.0.0#mid.unusedMidJvm(java.io.File)" in closureRes.excludedDeclarationIds)

        // 3. End-to-end selective verification + offline execution with member operator `plus` and excluded JVM neighbor
        val memberOpsLib = moduleFromSources(
            moduleId = "com.example:mops:1.0.0",
            files = mapOf(
                "mops/Vec.kt" to """
                    package mops
                    class Vec(val x: Int) {
                        operator fun plus(other: Vec): Vec = Vec(this.x + other.x)
                    }
                    fun unusedJvm(f: java.io.File): Int = f.hashCode()
                """.trimIndent() + "\n"
            ),
        )
        val appMember = moduleFromSources(
            moduleId = ":app-member",
            files = mapOf("app/App.kt" to "package app\nimport mops.Vec\nfun runSum(): Int = (Vec(17) + Vec(25)).x\n"),
            dependencies = listOf("com.example:mops:1.0.0"),
        )
        val resMember = ReachabilityVerifier.verifyConsumption(":app-member", listOf(memberOpsLib, appMember), CompatibilityProfiles.SANDBOX_V1)
        assertTrue(resMember.success, resMember.diagnostics.joinToString { it.format() })
        val bundle = assertNotNull(resMember.approvedBundle)
        assertEquals(42, (bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, entryExpression = "runSum()").eval() as IntValue).value)
    }

    @Test
    fun rejectsDisallowedFeatureOrCapabilityInEntryExpressionAndInApprovedBundle() {
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nfun ok(): Int = 1\n"),
        )
        // Denied capability in entryExpression during verification (`println` in SANDBOX_V1)
        val deniedCap = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(app),
            profile = CompatibilityProfiles.SANDBOX_V1,
            entryExpression = "println(\"leak\")",
        )
        assertFalse(deniedCap.success, "println in entryExpression must fail SANDBOX_V1")
        assertTrue(deniedCap.diagnostics.any { it.code == "DENIED_CAPABILITY" })

        // Disallowed language feature in entryExpression under BASELINE_PURE_V1 (lambda / when)
        val deniedFeat = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(app),
            profile = CompatibilityProfiles.BASELINE_PURE_V1,
            entryExpression = "run { 1 + 2 }",
        )
        assertFalse(deniedFeat.success, "Disallowed feature/API in entryExpression must fail BASELINE_PURE_V1")

        // ApprovedModuleBundle.createInterpreter MUST enforce profile policy on entryExpression AND graphSha256!
        val okRes = ReachabilityVerifier.verifyConsumption(":app", listOf(app), CompatibilityProfiles.SANDBOX_V1)
        assertTrue(okRes.success, okRes.diagnostics.joinToString { it.format() })
        val bundle = okRes.approvedBundle!!

        val bundleCapFail = kotlin.runCatching {
            bundle.createInterpreter(CompatibilityProfiles.SANDBOX_V1, entryExpression = "println(\"leak\")")
        }.exceptionOrNull()
        assertNotNull(bundleCapFail, "ApprovedModuleBundle.createInterpreter must reject println in SANDBOX_V1")

        // Tampered graphSha256 in bundle YAML must fail verification before interpreter creation
        val tampered = bundle.copy(graphSha256 = "0".repeat(64))
        val tamperedFail = kotlin.runCatching {
            tampered.createInterpreter(CompatibilityProfiles.SANDBOX_V1, entryExpression = "ok()")
        }.exceptionOrNull()
        assertNotNull(tamperedFail, "Tampered graphSha256 must be rejected")
    }

    @Test
    fun includesSealedSubclassesAutomaticallyInSelectiveClosure() {
        val lib = moduleFromSources(
            moduleId = "com.example:sealedlib:1.0.0",
            files = mapOf(
                "model/Shape.kt" to """
                    package model
                    sealed class Shape
                    class Circle(val r: Int) : Shape()
                    class BadFileShape(val f: java.io.File) : Shape()
                    fun area(s: Shape): Int = when (s) {
                        is Circle -> s.r * s.r
                        else -> 0
                    }
                """.trimIndent() + "\n"
            ),
        )
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf(
                "app/App.kt" to """
                    package app
                    import model.Circle
                    import model.area
                    fun runArea(): Int = area(Circle(3))
                """.trimIndent() + "\n"
            ),
            dependencies = listOf("com.example:sealedlib:1.0.0"),
        )
        val res = ReachabilityVerifier.verifyConsumption(":app", listOf(lib, app), CompatibilityProfiles.SANDBOX_V1)
        assertFalse(res.success, "Incompatible sealed subclass BadFileShape must be enqueued and rejected")
    }

    @Test
    fun resolvesProgressiveImportsForEnumsObjectsAndNestedTypes() {
        val lib = moduleFromSources(
            moduleId = "com.example:nested:1.0.0",
            files = mapOf(
                "pkg/Defs.kt" to """
                    package pkg
                    enum class Color { RED, BLUE }
                    object Obj {
                        fun helper(): Int = 10
                        fun extra(): Int = 32
                    }
                    class Outer {
                        class Inner(val v: Int)
                    }
                    fun unusedBad(f: java.io.File): Int = f.hashCode()
                """.trimIndent() + "\n"
            ),
        )

        // 1. Progressive explicit & star import owner resolution: import pkg.Color.RED / pkg.Obj.helper / pkg.Obj.* / pkg.Outer.Inner
        //    must enqueue owning declarations Color, Obj, and Outer while leaving unusedBad excluded!
        val appImports = moduleFromSources(
            moduleId = ":app-imports",
            files = mapOf(
                "app/App.kt" to """
                    package app
                    import pkg.Color.RED
                    import pkg.Obj.helper
                    import pkg.Obj.*
                    import pkg.Outer.Inner
                    fun refs(): Int {
                        val c = RED
                        val i = Inner(1)
                        return helper() + extra() + i.v + if (c == RED) 0 else 1
                    }
                """.trimIndent() + "\n"
            ),
            dependencies = listOf("com.example:nested:1.0.0"),
        )
        val importRes = ReachabilityVerifier.verifyConsumption(":app-imports", listOf(lib, appImports), CompatibilityProfiles.SANDBOX_V1)
        assertTrue("com.example:nested:1.0.0#pkg.Color" in importRes.includedDeclarationIds, "Expected Color enqueued: ${importRes.includedDeclarationIds}")
        assertTrue("com.example:nested:1.0.0#pkg.Obj" in importRes.includedDeclarationIds, "Expected Obj enqueued: ${importRes.includedDeclarationIds}")
        assertTrue("com.example:nested:1.0.0#pkg.Outer" in importRes.includedDeclarationIds, "Expected Outer enqueued: ${importRes.includedDeclarationIds}")
        assertTrue("com.example:nested:1.0.0#pkg.unusedBad(java.io.File)" in importRes.excludedDeclarationIds)

        // 2. End-to-end execution with qualified progressive references (`pkg.Color.RED`, `pkg.Obj.helper()`, `pkg.Obj.extra()`)
        val appQualified = moduleFromSources(
            moduleId = ":app-qual",
            files = mapOf(
                "app/App.kt" to """
                    package app
                    fun compute(): Int {
                        val c = pkg.Color.RED
                        return pkg.Obj.helper() + pkg.Obj.extra() + if (c == pkg.Color.RED) 0 else 1
                    }
                """.trimIndent() + "\n"
            ),
            dependencies = listOf("com.example:nested:1.0.0"),
        )
        val qualRes = ReachabilityVerifier.verifyConsumption(":app-qual", listOf(lib, appQualified), CompatibilityProfiles.SANDBOX_V1)
        assertTrue(qualRes.success, qualRes.diagnostics.joinToString { it.format() })
        val value = (qualRes.approvedBundle!!.createInterpreter(CompatibilityProfiles.SANDBOX_V1, "compute()").eval() as IntValue).value
        assertEquals(42, value)
    }

    @Test
    fun roundTripsLargeSourceFilesOver64KiBInBundleAndLocalIndexCache() {
        val tmp = Files.createTempDirectory("kotl-large-file-test").toFile()
        try {
            // Generate a >72 KiB valid Kotlin source file with realistic non-repetitive content
            // (so compression ratio stays realistic ~2-4x while exceeding the 64 KiB untrusted manifest scalar cap)
            val rng = java.util.Random(12345L)
            val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
            val largeSource = buildString {
                append("package big\n")
                repeat(700) { idx ->
                    append("// line_").append(idx).append('_')
                    repeat(100) { append(alphabet[rng.nextInt(alphabet.length)]) }
                    append('\n')
                }
                append("fun bigAnswer(): Int = 123\n")
            }
            assertTrue(largeSource.toByteArray(Charsets.UTF_8).size > 70 * 1024)

            val libZip = File(tmp, "big-1.0.0-sources.jar")
            writeZip(libZip, mapOf("big/Big.kt" to largeSource))
            val appDir = File(tmp, "app").apply { mkdirs() }
            File(appDir, "App.kt").writeText("package app\nimport big.bigAnswer\nfun runBig(): Int = bigAnswer()\n")

            val cache = LocalIndexCache(File(tmp, "cache"))
            val m1 = MetricsCollector()
            val lib1 = cache.indexZipArchive("com.example:big:1.0.0", "jvm-sources", libZip, metrics = m1)
            val app1 = cache.indexSourceDirectory(":app", rootDir = appDir, dependencies = listOf("com.example:big:1.0.0"), metrics = m1)
            val res1 = cache.verifyConsumptionCached(":app", listOf(lib1, app1), CompatibilityProfiles.SANDBOX_V1, metrics = m1)
            assertTrue(res1.success, res1.diagnostics.joinToString { it.format() })

            // Round-trip ApprovedModuleBundle YAML > 64 KiB
            val bundleBytes = res1.approvedBundle!!.serializeBytes()
            val reloaded = ApprovedModuleBundle.parse(bundleBytes)
            assertEquals(123, (reloaded.createInterpreter(CompatibilityProfiles.SANDBOX_V1, "runBig()").eval() as IntValue).value)

            // Warm cache hit reloads > 64 KiB cached verification bundle cleanly
            val m2 = MetricsCollector()
            val lib2 = cache.indexZipArchive("com.example:big:1.0.0", "jvm-sources", libZip, metrics = m2)
            val app2 = cache.indexSourceDirectory(":app", rootDir = appDir, dependencies = listOf("com.example:big:1.0.0"), metrics = m2)
            val res2 = cache.verifyConsumptionCached(":app", listOf(lib2, app2), CompatibilityProfiles.SANDBOX_V1, metrics = m2)
            assertTrue(res2.success)
            assertEquals(0, m2.archivesOpened)
            assertEquals(0, m2.fullBodiesAnalyzed)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun fixture4Extended_rejectsCompetingExtensionOverloadAndCrossFileOverload() {
        val profile = CompatibilityProfiles.SANDBOX_V1

        // 4c: competing extension overload with unsupported receiver/parameter type
        val extLib = moduleFromSources(
            moduleId = "com.example:extover:1.0.0",
            files = mapOf(
                "pkg/Ext.kt" to """
                    package pkg
                    fun Int.score(): Int = this * 2
                    fun java.io.File.score(): Int = 0
                """.trimIndent() + "\n"
            ),
        )
        val appExt = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nimport pkg.score\nfun run(): Int = 5.score()\n"),
            dependencies = listOf("com.example:extover:1.0.0"),
        )
        val resExt = ReachabilityVerifier.verifyConsumption(":app", listOf(extLib, appExt), profile)
        assertFalse(resExt.success, "Competing extension overload with java.io.File must not be skipped")

        // 4d: competing overload split across a second file in the same package
        val crossFileLib = moduleFromSources(
            moduleId = "com.example:crossfile:1.0.0",
            files = mapOf(
                "pkg/Good.kt" to "package pkg\nfun calc(x: Int): Int = x + 1\n",
                "pkg/Bad.kt" to "package pkg\nfun calc(f: java.io.File): Int = f.hashCode()\n",
            ),
        )
        val appCross = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nimport pkg.calc\nfun run(): Int = calc(5)\n"),
            dependencies = listOf("com.example:crossfile:1.0.0"),
        )
        val resCross = ReachabilityVerifier.verifyConsumption(":app", listOf(crossFileLib, appCross), profile)
        assertFalse(resCross.success, "Competing cross-file overload in same package must not be skipped")
    }

    @Test
    fun cyclicDependenciesReturnStructuredDiagnosticAndElidedIntermediatePreservesEdges() {
        val profile = CompatibilityProfiles.SANDBOX_V1

        // 1. Cyclic module dependencies return DEPENDENCY_CYCLE diagnostic instead of throwing
        val modA = moduleFromSources(
            moduleId = "com.example:a:1.0.0",
            files = mapOf("a/A.kt" to "package a\nfun a() = 1\n"),
            dependencies = listOf("com.example:b:1.0.0"),
        )
        val modB = moduleFromSources(
            moduleId = "com.example:b:1.0.0",
            files = mapOf("b/B.kt" to "package b\nfun b() = 2\n"),
            dependencies = listOf("com.example:a:1.0.0"),
        )
        val appCycle = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nimport a.a\nfun r() = a()\n"),
            dependencies = listOf("com.example:a:1.0.0"),
        )
        val cycleRes = ReachabilityVerifier.verifyConsumption(":app", listOf(modA, modB, appCycle), profile)
        assertFalse(cycleRes.success)
        assertTrue(cycleRes.diagnostics.any { it.code == "DEPENDENCY_CYCLE" }, cycleRes.diagnostics.joinToString { it.format() })

        // 2. Elided intermediate module B (app -> mid -> leaf, where app imports leaf directly and mid is unused)
        val leaf = moduleFromSources(
            moduleId = "com.example:leaf:1.0.0",
            files = mapOf("leaf/Leaf.kt" to "package leaf\nfun leafVal(): Int = 77\n"),
        )
        val mid = moduleFromSources(
            moduleId = "com.example:mid:1.0.0",
            files = mapOf("mid/Mid.kt" to "package mid\nfun unusedMid(f: java.io.File): Int = f.hashCode()\n"),
            dependencies = listOf("com.example:leaf:1.0.0"),
        )
        val appChain = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nimport leaf.leafVal\nfun runChain(): Int = leafVal()\n"),
            dependencies = listOf("com.example:mid:1.0.0"),
        )
        val chainRes = ReachabilityVerifier.verifyConsumption(":app", listOf(leaf, mid, appChain), profile)
        assertTrue(chainRes.success, chainRes.diagnostics.joinToString { it.format() })
        assertEquals(77, (chainRes.approvedBundle!!.createInterpreter(profile, "runChain()").eval() as IntValue).value)
    }

    @Test
    fun rejectsAmbiguousActualAndReceiverOrReturnTypeMismatch() {
        val profile = CompatibilityProfiles.SANDBOX_V1

        // Ambiguous actual declarations matching one expect
        val ambigLib = moduleFromSources(
            moduleId = "com.example:ambig:1.0.0",
            files = mapOf(
                "kmp/Common.kt" to "package kmp\nexpect fun tag(): String\n",
                "kmp/A1.kt" to "package kmp\nactual fun tag(): String = \"a1\"\n",
                "kmp/A2.kt" to "package kmp\nactual fun tag(): String = \"a2\"\n",
            ),
        )
        val app1 = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nimport kmp.tag\nfun r(): String = tag()\n"),
            dependencies = listOf("com.example:ambig:1.0.0"),
        )
        val ambigRes = ReachabilityVerifier.verifyConsumption(":app", listOf(ambigLib, app1), profile)
        assertFalse(ambigRes.success)
        assertTrue(ambigRes.diagnostics.any { it.code == "AMBIGUOUS_ACTUAL" }, ambigRes.diagnostics.joinToString { it.format() })

        // Return type mismatch between expect and actual fails with UNRESOLVED_EXPECT
        val mismatchLib = moduleFromSources(
            moduleId = "com.example:mismatch:1.0.0",
            files = mapOf(
                "kmp/Common.kt" to "package kmp\nexpect fun Int.fmt(): String\n",
                "kmp/Actual.kt" to "package kmp\nactual fun Int.fmt(): Int = this\n",
            ),
        )
        val app2 = moduleFromSources(
            moduleId = ":app",
            files = mapOf("app/App.kt" to "package app\nimport kmp.fmt\nfun r(): String = 1.fmt()\n"),
            dependencies = listOf("com.example:mismatch:1.0.0"),
        )
        val mismatchRes = ReachabilityVerifier.verifyConsumption(":app", listOf(mismatchLib, app2), profile)
        assertFalse(mismatchRes.success)
        assertTrue(mismatchRes.diagnostics.any { it.code == "UNRESOLVED_EXPECT" }, mismatchRes.diagnostics.joinToString { it.format() })
    }
}
