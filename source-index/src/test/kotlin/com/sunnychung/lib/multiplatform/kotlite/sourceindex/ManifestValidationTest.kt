package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ManifestValidationTest {

    private val geometrySource =
        "package geometry\n\nfun clamp(x: Int): Int = if (x < 0) 0 else x\n\nfun save(x: Int, file: java.io.File) {\n    file.writeText(x.toString())\n}\n"

    private fun loadRepoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not locate repository file '$relativePath' from '${System.getProperty("user.dir")}'")
    }

    @Test
    fun bundledSchemaValidatesDesignExampleManifestAndRoundTripsByteIdentically() {
        val exampleFile = loadRepoFile("doc/design/kotl-manifest.example.yaml")
        val rawBytes = exampleFile.readBytes()

        // Verify the example file itself is LF-only and ends with 2e 2e 2e 0a
        val manifest = ManifestValidator.parseAndValidate(
            bytes = rawBytes,
            expectedBinding = ExpectedComponentBinding(
                coordinates = "com.example:geometry:1.2.0",
                variant = "jvm-sources",
                archiveSha256 = "dfcfd2e078075dcf991b58b176e75885927fcd5dd442d39d2dd2de4885b47925",
                fileBytesByPath = mapOf("src/geometry/Example.kt" to geometrySource.toByteArray(Charsets.UTF_8)),
            ),
        )

        assertEquals(1, manifest.format)
        assertEquals("core-1", manifest.registry)
        assertEquals("com.example:geometry:1.2.0", manifest.component.coordinates)
        assertEquals(1, manifest.files.size)

        val file = manifest.files.single()
        assertEquals("c6294864a850e2c6befa3a1aefbbb473633f1478c5576b130231ab05bb93326c", file.sha256)
        assertEquals(ManifestHashes.sha256Hex(geometrySource), file.sha256)
        assertEquals(2, file.declarations.size)

        val clamp = file.declarations[0]
        assertEquals("com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)", clamp.id)
        assertEquals(18L, clamp.start)
        assertEquals(62L, clamp.end)
        assertEquals(ManifestStatus.CHECKED, clamp.status)

        val save = file.declarations[1]
        assertEquals("com.example:geometry:1.2.0#geometry.save(kotlin.Int,java.io.File)", save.id)
        assertEquals(64L, save.start)
        assertEquals(137L, save.end)
        assertEquals(ManifestStatus.INDEXED, save.status)

        // Exact byte-for-byte reproducible round-trip
        val reemitted = ManifestEmitter.emitBytes(manifest)
        assertEquals(rawBytes.toString(Charsets.UTF_8), reemitted.toString(Charsets.UTF_8))
    }

    @Test
    fun scannerProducesExactGeometrySpansIdsAndRequirements() {
        val scanned = TolerantKotlinScanner.scan(
            moduleId = "com.example:geometry:1.2.0",
            path = "src/geometry/Example.kt",
            code = geometrySource,
        )
        assertEquals("c6294864a850e2c6befa3a1aefbbb473633f1478c5576b130231ab05bb93326c", scanned.sha256)
        assertEquals(2, scanned.declarations.size)
        val clamp = scanned.declarations[0]
        assertEquals("com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)", clamp.id)
        assertEquals(18L, clamp.startByte)
        assertEquals(62L, clamp.endByte)
        assertTrue(clamp.provisionalUnknowns.isEmpty())
        assertTrue(clamp.provisionalFeatures.isEmpty())

        val save = scanned.declarations[1]
        assertEquals("com.example:geometry:1.2.0#geometry.save(kotlin.Int,java.io.File)", save.id)
        assertEquals(64L, save.startByte)
        assertEquals(137L, save.endByte)
        assertEquals(setOf("signature:java.io.File", "unresolved:file.writeText"), save.provisionalUnknowns)
    }

    @Test
    fun scopeSha256AndGraphSha256AreDeterministicAndOrderIndependentOnInputLists() {
        val s1 = ManifestHashes.computeScopeSha256("public-api", listOf("b", "a", "c"))
        val s2 = ManifestHashes.computeScopeSha256("public-api", listOf("c", "b", "a"))
        val s3 = ManifestHashes.computeScopeSha256("selected-api", listOf("a", "b", "c"))
        assertEquals(s1, s2)
        assertTrue(s1 != s3)
        assertTrue(ManifestHashes.isValidSha256Hex(s1))

        val r1 = GraphInputRecord("root-archive", "com.example:a:1.0", "jvm-sources", s1)
        val r2 = GraphInputRecord("dependency-source", "com.example:b:1.0", "jvm-sources", s3)
        val g1 = ManifestHashes.computeGraphSha256("kotl-1", "kotl-1", "core-1", s1, s2, listOf(r1, r2))
        val g2 = ManifestHashes.computeGraphSha256("kotl-1", "kotl-1", "core-1", s1, s2, listOf(r2, r1))
        assertEquals(g1, g2)
        assertTrue(ManifestHashes.isValidSha256Hex(g1))
    }

    @Test
    fun rejectsForgedAggregateUnionsIntegrityMismatchAndInvalidChecks() {
        val exampleFile = loadRepoFile("doc/design/kotl-manifest.example.yaml")
        val valid = ManifestValidator.parseAndValidate(exampleFile.readBytes())

        // Integrity mismatch on archiveSha256 -> hard ManifestIntegrityException
        assertFailsWith<ManifestIntegrityException> {
            ManifestValidator.validateInvariants(
                valid,
                ExpectedComponentBinding(
                    coordinates = "com.example:geometry:1.2.0",
                    archiveSha256 = "0".repeat(64),
                ),
            )
        }

        // Forged empty module requirements hiding file unknowns
        val forgedReqs = valid.copy(requirements = ManifestRequirements.EMPTY)
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(forgedReqs)
        }

        // Checked declaration with non-empty unknown
        val badCheckedDecl = valid.files[0].declarations[1].copy(status = ManifestStatus.CHECKED)
        val badManifest = valid.copy(
            files = listOf(valid.files[0].copy(declarations = listOf(valid.files[0].declarations[0], badCheckedDecl)))
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(badManifest)
        }

        // Duplicate declaration ID across files
        val dupFile = valid.files[0].copy(path = "src/geometry/Example2.kt")
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(valid.copy(files = listOf(valid.files[0], dupFile)))
        }

        // Check with mismatched scopeSha256
        val badCheck = ManifestCheck(
            profile = "sandbox-v1",
            profileSha256 = CompatibilityProfiles.SANDBOX_V1.profileSha256,
            scope = CheckScope.SELECTED_API,
            rootIds = listOf("com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)"),
            scopeSha256 = "f".repeat(64),
            graphSha256 = "a".repeat(64),
            method = CheckMethod.STATIC,
            result = CheckResultStatus.PASSED,
            assumptions = emptyList(),
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(valid.copy(checks = listOf(badCheck)))
        }
    }

    @Test
    fun rejectsTrailingNewlineSha256OmittedArchiveFileUndeclaredExternalRefAndUncheckedTransitiveRef() {
        val exampleFile = loadRepoFile("doc/design/kotl-manifest.example.yaml")
        val rawText = exampleFile.readText(Charsets.UTF_8)
        val valid = ManifestValidator.parseAndValidate(rawText.toByteArray(Charsets.UTF_8))

        // 1. Trailing-newline SHA-256 rejected by ECMA-262 regex anchoring AND explicit invariant check
        val trailingNewlineYaml = rawText.replace(
            "archiveSha256: \"dfcfd2e078075dcf991b58b176e75885927fcd5dd442d39d2dd2de4885b47925\"",
            "archiveSha256: \"dfcfd2e078075dcf991b58b176e75885927fcd5dd442d39d2dd2de4885b47925\\n\"",
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.parseAndValidate(trailingNewlineYaml.toByteArray(Charsets.UTF_8))
        }
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(
                valid.copy(component = valid.component.copy(archiveSha256 = valid.component.archiveSha256 + "\n"))
            )
        }

        // 2. Forged manifest omitting an archive .kt file rejected with ManifestIntegrityException
        assertFailsWith<ManifestIntegrityException> {
            ManifestValidator.validateInvariants(
                valid,
                ExpectedComponentBinding(
                    coordinates = "com.example:geometry:1.2.0",
                    variant = "jvm-sources",
                    archiveSha256 = "dfcfd2e078075dcf991b58b176e75885927fcd5dd442d39d2dd2de4885b47925",
                    fileBytesByPath = mapOf(
                        "src/geometry/Example.kt" to geometrySource.toByteArray(Charsets.UTF_8),
                        "src/geometry/Hidden.kt" to "package geometry\nfun hidden() = java.io.File(\"x\")\n".toByteArray(Charsets.UTF_8),
                    ),
                ),
            )
        }

        // 3. Undeclared external reference rejected even when dependencies == []
        val clampWithUndeclaredExtRef = valid.files[0].declarations[0].copy(
            references = listOf("com.other:secret:1.0.0#secret.run()")
        )
        val manifestWithExtRef = valid.copy(
            dependencies = emptyList(),
            files = listOf(valid.files[0].copy(declarations = listOf(clampWithUndeclaredExtRef, valid.files[0].declarations[1]))),
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(manifestWithExtRef)
        }

        // 4. Unchecked transitive local reference under a PASSED check rejected
        val clampRefSave = valid.files[0].declarations[0].copy(
            references = listOf("com.example:geometry:1.2.0#geometry.save(kotlin.Int,java.io.File)")
        )
        val clampRoot = listOf("com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)")
        val passingCheck = ManifestCheck(
            profile = "sandbox-v1",
            profileSha256 = CompatibilityProfiles.SANDBOX_V1.profileSha256,
            scope = CheckScope.SELECTED_API,
            rootIds = clampRoot,
            scopeSha256 = ManifestHashes.computeScopeSha256(CheckScope.SELECTED_API.wireValue, clampRoot),
            graphSha256 = "a".repeat(64),
            method = CheckMethod.STATIC,
            result = CheckResultStatus.PASSED,
            assumptions = emptyList(),
        )
        val manifestUncheckedTransitive = valid.copy(
            files = listOf(valid.files[0].copy(declarations = listOf(clampRefSave, valid.files[0].declarations[1]))),
            checks = listOf(passingCheck),
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(manifestUncheckedTransitive)
        }
    }

    @Test
    fun acceptsMultipleSelectedApiPromisesOnSameProfileWithCanonicalOrdering() {
        val src = "package demo\nfun a(x: Int): Int = x\nfun b(x: Int): Int = x + 1\n"
        val fileSha = ManifestHashes.sha256Hex(src)
        val idA = "com.example:multi:1.0.0#demo.a(kotlin.Int)"
        val idB = "com.example:multi:1.0.0#demo.b(kotlin.Int)"
        val scopeA = ManifestHashes.computeScopeSha256(CheckScope.SELECTED_API.wireValue, listOf(idA))
        val scopeB = ManifestHashes.computeScopeSha256(CheckScope.SELECTED_API.wireValue, listOf(idB))
        val checkA = ManifestCheck(
            profile = "sandbox-v1",
            profileSha256 = CompatibilityProfiles.SANDBOX_V1.profileSha256,
            scope = CheckScope.SELECTED_API,
            rootIds = listOf(idA),
            scopeSha256 = scopeA,
            graphSha256 = "1".repeat(64),
            method = CheckMethod.STATIC,
            result = CheckResultStatus.PASSED,
            assumptions = emptyList(),
        )
        val checkB = ManifestCheck(
            profile = "sandbox-v1",
            profileSha256 = CompatibilityProfiles.SANDBOX_V1.profileSha256,
            scope = CheckScope.SELECTED_API,
            rootIds = listOf(idB),
            scopeSha256 = scopeB,
            graphSha256 = "2".repeat(64),
            method = CheckMethod.STATIC,
            result = CheckResultStatus.PASSED,
            assumptions = emptyList(),
        )
        val manifest = KotlManifest(
            format = 1,
            registry = "core-1",
            producer = ManifestProducer("kotl-1", "kotl-1"),
            component = ManifestComponent(
                coordinates = "com.example:multi:1.0.0",
                variant = "jvm-sources",
                sourceSets = listOf("main"),
                archiveSha256 = "c".repeat(64),
            ),
            status = ManifestStatus.CHECKED,
            requirements = ManifestRequirements.EMPTY,
            dependencies = emptyList(),
            files = listOf(
                ManifestFile(
                    path = "demo/Multi.kt",
                    sha256 = fileSha,
                    status = ManifestStatus.CHECKED,
                    requirements = ManifestRequirements.EMPTY,
                    declarations = listOf(
                        ManifestDeclaration(idA, 13L, 35L, ManifestStatus.CHECKED, ManifestRequirements.EMPTY, emptyList()),
                        ManifestDeclaration(idB, 36L, 62L, ManifestStatus.CHECKED, ManifestRequirements.EMPTY, emptyList()),
                    ),
                )
            ),
            // Pass in reverse order; ManifestEmitter.canonicalize must canonically sort by (profile, scope, scopeSha256)
            checks = listOf(checkB, checkA).sortedByDescending { it.scopeSha256 },
        )
        val emitted = ManifestEmitter.emitBytes(ManifestEmitter.canonicalize(manifest))
        val validated = ManifestValidator.parseAndValidate(emitted)
        assertEquals(2, validated.checks.size)
        assertTrue(validated.checks[0].scopeSha256 < validated.checks[1].scopeSha256)
    }
}
