package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.FunctionMemoryEffectV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.MemoryAccessKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ParameterMemoryEffectV1
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class XmmManifestMetadataTest {

    private val packetLibrarySource = """
        package lib
        class Payload(var v: Int)
        class Packet(var tag: Int, val payload: Payload)
        var stored: Packet? = null

        fun checksum(data: Packet): Int = data.tag + data.payload.v
        fun normalize(packet: Packet) { packet.tag = packet.tag + 1 }
        fun retainOnly(packet: Packet) { stored = packet }
        fun consumePacket(packet: Packet): Int {
            val owned = surrender(packet)
            return owned.tag
        }
        fun payloadOf(packet: Packet): Payload = packet.payload
    """.trimIndent() + "\n"

    private fun loadRepoFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir")).canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not locate repository file '$relativePath' from '${System.getProperty("user.dir")}'")
    }

    private fun moduleFromSources(
        moduleId: String,
        files: Map<String, String>,
        dependencies: List<String> = emptyList(),
        variant: String = "jvm-sources",
        optionalManifestBytes: ByteArray? = null,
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

    private fun baseV2ManifestYaml(
        format: Int = 2,
        memoryBlock: String? = null,
    ): String {
        val src = "package demo\nfun f(x: Int): Int = x\n"
        val fileSha = ManifestHashes.sha256Hex(src)
        return buildString {
            append("---\n")
            append("format: ").append(format).append('\n')
            append("registry: \"core-1\"\n")
            append("producer:\n")
            append("  compiler: \"kotl-1\"\n")
            append("  language: \"kotl-1\"\n")
            append("component:\n")
            append("  coordinates: \"com.example:demo:1.0.0\"\n")
            append("  variant: \"jvm-sources\"\n")
            append("  sourceSets:\n")
            append("    - \"main\"\n")
            append("  archiveSha256: \"").append("a".repeat(64)).append("\"\n")
            append("status: \"checked\"\n")
            append("requirements:\n")
            append("  features: []\n")
            append("  apiIds: []\n")
            append("  capabilities: []\n")
            append("  unknown: []\n")
            append("dependencies: []\n")
            append("files:\n")
            append("  - path: \"demo/Demo.kt\"\n")
            append("    sha256: \"").append(fileSha).append("\"\n")
            append("    status: \"checked\"\n")
            append("    requirements:\n")
            append("      features: []\n")
            append("      apiIds: []\n")
            append("      capabilities: []\n")
            append("      unknown: []\n")
            append("    declarations:\n")
            append("      - id: \"com.example:demo:1.0.0#demo.f(kotlin.Int)\"\n")
            append("        start: 13\n")
            append("        end: 35\n")
            append("        status: \"checked\"\n")
            append("        requirements:\n")
            append("          features: []\n")
            append("          apiIds: []\n")
            append("          capabilities: []\n")
            append("          unknown: []\n")
            append("        references: []\n")
            append("checks: []\n")
            if (memoryBlock != null) {
                append(memoryBlock)
            }
            append("...\n")
        }
    }

    @Test
    fun v1ManifestBackwardCompatibilityStillRejectsBooleansAndMemoryField() {
        val exampleFile = loadRepoFile("doc/design/kotl-manifest.example.yaml")
        val v1Valid = ManifestValidator.parseAndValidate(exampleFile.readBytes())
        assertEquals(MANIFEST_FORMAT_VERSION, v1Valid.format)
        assertNull(v1Valid.memory)

        // Format 1 parser still forbids booleans directly
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nflag: true\n...\n")
        }
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nflag: false\n...\n")
        }

        // Format 1 manifest containing a boolean anywhere is rejected with StrictYamlException
        val v1WithBool = baseV2ManifestYaml(
            format = 1,
            memoryBlock = """
                memory:
                  functions:
                    "demo.f(Int)":
                      parameters:
                        x:
                          access: "read"
                          retained: false
                          consumed: false
            """.trimIndent() + "\n",
        )
        assertFailsWith<StrictYamlException> {
            ManifestValidator.parseAndValidate(v1WithBool)
        }

        // Format 1 manifest containing `memory:` without booleans is rejected by v1 schema
        val v1WithMemoryNoBool = baseV2ManifestYaml(
            format = 1,
            memoryBlock = "memory:\n  functions: {}\n",
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.parseAndValidate(v1WithMemoryNoBool)
        }

        // In-memory invariant check rejects format=1 carrying non-null memory metadata
        val v1InMemory = v1Valid.copy(memory = ManifestMemoryMetadata(emptyMap()))
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.validateInvariants(v1InMemory)
        }
    }

    @Test
    fun v2YamlParserAllowsOnlyLowercaseBooleansAndSchemaValidatesRoundTrip() {
        // StrictYaml12.parseManifestV2 accepts lowercase true/false and emits cleanly
        val boolNode = StrictYaml12.parseManifestV2("---\na: true\nb: false\n...\n") as YamlNode.Mapping
        assertEquals(YamlNode.BoolValue(true), boolNode["a"])
        assertEquals(YamlNode.BoolValue(false), boolNode["b"])
        val emittedBool = StrictYaml12.emit(boolNode)
        assertEquals("---\na: true\nb: false\n...\n", emittedBool)

        // YAML 1.1 words, mixed-case booleans, floats, nulls, anchors, aliases, and tags stay forbidden!
        val rejectedScalars = listOf(
            "yes", "no", "on", "off", "y", "n",
            "True", "TRUE", "False", "FALSE",
            "1.5", "null", "~", "&a \"x\"", "*a", "!!str \"x\"",
        )
        for (bad in rejectedScalars) {
            assertFailsWith<StrictYamlException>("Expected parseManifestV2 to reject '$bad'") {
                StrictYaml12.parseManifestV2("---\nv: $bad\n...\n")
            }
        }

        // Format 2 manifest without optional `memory:` validates cleanly
        val v2NoMemory = ManifestValidator.parseAndValidate(baseV2ManifestYaml(format = 2, memoryBlock = null))
        assertEquals(MANIFEST_FORMAT_VERSION_V2, v2NoMemory.format)
        assertNull(v2NoMemory.memory)

        // Format 2 manifest WITH `memory:` validates and round-trips byte-for-byte with LF-only + 2e 2e 2e 0a
        val v2Yaml = baseV2ManifestYaml(
            format = 2,
            memoryBlock = """
                memory:
                  functions:
                    "demo.f(Int)":
                      parameters:
                        x:
                          access: "read"
                          retained: false
                          consumed: false
                    "demo.g(Packet)":
                      parameters:
                        packet:
                          access: "write"
                          retained: true
                          consumed: false
                      returns:
                        aliases:
                          - "packet.payload"
                    "demo.zero()":
                      parameters: {}
            """.trimIndent() + "\n",
        )
        val parsed = ManifestValidator.parseAndValidate(v2Yaml)
        assertEquals(MANIFEST_FORMAT_VERSION_V2, parsed.format)
        val mem = assertNotNull(parsed.memory)
        assertEquals(3, mem.functions.size)
        assertEquals(
            ManifestParameterMemoryEffect(access = "read", retained = false, consumed = false),
            mem.functions["demo.f(Int)"]?.parameters?.get("x"),
        )
        assertEquals(emptyList(), mem.functions["demo.f(Int)"]?.returnAliases)
        assertEquals(
            ManifestParameterMemoryEffect(access = "write", retained = true, consumed = false),
            mem.functions["demo.g(Packet)"]?.parameters?.get("packet"),
        )
        assertEquals(listOf("packet.payload"), mem.functions["demo.g(Packet)"]?.returnAliases)
        assertEquals(emptyMap(), mem.functions["demo.zero()"]?.parameters)

        val emittedBytes = ManifestEmitter.emitBytes(ManifestEmitter.canonicalize(parsed))
        assertTrue(emittedBytes.none { it == 0x0D.toByte() }, "Emitted v2 manifest must be LF-only (zero CR)")
        assertContentEquals(
            byteArrayOf(0x2D, 0x2D, 0x2D, 0x0A),
            emittedBytes.copyOfRange(0, 4),
        )
        assertContentEquals(
            byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A),
            emittedBytes.copyOfRange(emittedBytes.size - 4, emittedBytes.size),
        )
        val emittedText = emittedBytes.toString(Charsets.UTF_8)
        assertEquals(v2Yaml, emittedText)
        val reparsed = ManifestValidator.parseAndValidate(emittedBytes)
        assertEquals(parsed, reparsed)

        // Schema violations inside `memory:` are rejected by BUNDLED_MANIFEST_V2_VALIDATOR
        val badAccess = baseV2ManifestYaml(
            format = 2,
            memoryBlock = """
                memory:
                  functions:
                    "demo.f(Int)":
                      parameters:
                        x:
                          access: "readwrite"
                          retained: false
                          consumed: false
            """.trimIndent() + "\n",
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.parseAndValidate(badAccess)
        }

        val badBoolType = baseV2ManifestYaml(
            format = 2,
            memoryBlock = """
                memory:
                  functions:
                    "demo.f(Int)":
                      parameters:
                        x:
                          access: "read"
                          retained: "false"
                          consumed: false
            """.trimIndent() + "\n",
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.parseAndValidate(badBoolType)
        }

        val badExtraProp = baseV2ManifestYaml(
            format = 2,
            memoryBlock = """
                memory:
                  functions:
                    "demo.f(Int)":
                      parameters:
                        x:
                          access: "read"
                          retained: false
                          consumed: false
                          extra: true
            """.trimIndent() + "\n",
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.parseAndValidate(badExtraProp)
        }

        val dupAliases = baseV2ManifestYaml(
            format = 2,
            memoryBlock = """
                memory:
                  functions:
                    "demo.g(Packet)":
                      parameters:
                        packet:
                          access: "read"
                          retained: false
                          consumed: false
                      returns:
                        aliases:
                          - "packet.payload"
                          - "packet.payload"
            """.trimIndent() + "\n",
        )
        assertFailsWith<ManifestValidationException> {
            ManifestValidator.parseAndValidate(dupAliases)
        }
    }

    @Test
    fun verifyPublicationGeneratesV2ManifestWithAutomaticInferredMemoryEffects() {
        val lib = moduleFromSources(
            moduleId = "com.example:packets:1.0.0",
            files = mapOf("lib/Packets.kt" to packetLibrarySource),
        )
        val pub = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:packets:1.0.0",
            modules = listOf(lib),
            profile = CompatibilityProfiles.SANDBOX_V1,
            scope = CheckScope.PUBLIC_API,
        )
        assertTrue(pub.success, pub.diagnostics.joinToString { it.format() })
        val manifest = assertNotNull(pub.manifest)
        assertEquals(MANIFEST_FORMAT_VERSION_V2, manifest.format)

        val mem = assertNotNull(manifest.memory)
        val checksumEff = assertNotNull(mem.functions["lib.checksum(lib.Packet)"])
        assertEquals(
            ManifestParameterMemoryEffect(access = "read", retained = false, consumed = false),
            checksumEff.parameters["data"],
        )
        assertTrue(checksumEff.returnAliases.isEmpty())

        val normalizeEff = assertNotNull(mem.functions["lib.normalize(lib.Packet)"])
        assertEquals(
            ManifestParameterMemoryEffect(access = "write", retained = false, consumed = false),
            normalizeEff.parameters["packet"],
        )
        assertTrue(normalizeEff.returnAliases.isEmpty())

        val retainEff = assertNotNull(mem.functions["lib.retainOnly(lib.Packet)"])
        assertEquals(true, retainEff.parameters["packet"]?.retained)
        assertEquals(false, retainEff.parameters["packet"]?.consumed)

        val consumeEff = assertNotNull(mem.functions["lib.consumePacket(lib.Packet)"])
        assertEquals(true, consumeEff.parameters["packet"]?.consumed)

        val payloadEff = assertNotNull(mem.functions["lib.payloadOf(lib.Packet)"])
        assertEquals(listOf("packet.payload"), payloadEff.returnAliases)

        // Emit bytes and verify exact framing, schema validation, and round-trip identity
        val bytes = ManifestEmitter.emitBytes(manifest)
        assertTrue(bytes.none { it == 0x0D.toByte() })
        assertContentEquals(byteArrayOf(0x2D, 0x2D, 0x2D, 0x0A), bytes.copyOfRange(0, 4))
        assertContentEquals(byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A), bytes.copyOfRange(bytes.size - 4, bytes.size))

        val yamlText = bytes.toString(Charsets.UTF_8)
        assertTrue("returns:" in yamlText, "Expected returns.aliases for payloadOf in YAML:\n$yamlText")

        val reparsed = ManifestValidator.parseAndValidate(
            bytes = bytes,
            expectedBinding = ExpectedComponentBinding(
                coordinates = "com.example:packets:1.0.0",
                variant = "jvm-sources",
                archiveSha256 = lib.archiveSha256,
                fileBytesByPath = lib.files.associate { it.path to it.bytes },
            ),
        )
        assertEquals(manifest, reparsed)

        // Pure Kotlin library with zero XMM intrinsics also automatically exports v2 memory metadata
        val pureLib = moduleFromSources(
            moduleId = "com.example:pure:1.0.0",
            files = mapOf(
                "pure/Box.kt" to """
                    package pure
                    class Box(var v: Int)
                    fun readBox(b: Box): Int = b.v
                    fun mutateBox(b: Box) { b.v = b.v + 1 }
                """.trimIndent() + "\n",
            ),
        )
        val purePub = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:pure:1.0.0",
            modules = listOf(pureLib),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertTrue(purePub.success, purePub.diagnostics.joinToString { it.format() })
        val pureManifest = assertNotNull(purePub.manifest)
        assertEquals(MANIFEST_FORMAT_VERSION_V2, pureManifest.format)
        assertEquals("read", pureManifest.memory?.functions?.get("pure.readBox(pure.Box)")?.parameters?.get("b")?.access)
        assertEquals("write", pureManifest.memory?.functions?.get("pure.mutateBox(pure.Box)")?.parameters?.get("b")?.access)
    }

    @Test
    fun verifyConsumptionRejectsLyingPublishedV2MemoryManifestWithMemoryContractMismatch() {
        val libBase = moduleFromSources(
            moduleId = "com.example:packets:1.0.0",
            files = mapOf("lib/Packets.kt" to packetLibrarySource),
        )
        val pub = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:packets:1.0.0",
            modules = listOf(libBase),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertTrue(pub.success, pub.diagnostics.joinToString { it.format() })
        val honestManifest = assertNotNull(pub.manifest)
        val honestBytes = ManifestEmitter.emitBytes(honestManifest)

        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf(
                "app/App.kt" to """
                    package app
                    import lib.Packet
                    import lib.Payload
                    import lib.checksum
                    import lib.normalize
                    import lib.retainOnly
                    import lib.consumePacket
                    import lib.payloadOf

                    fun runAll(): Int {
                        val p1 = Packet(1, Payload(10))
                        normalize(p1)
                        val pl = payloadOf(p1)
                        val c = checksum(p1) + pl.v
                        retainOnly(p1)
                        val p2 = Packet(2, Payload(20))
                        return c + consumePacket(p2)
                    }
                """.trimIndent() + "\n",
            ),
            dependencies = listOf("com.example:packets:1.0.0"),
        )

        // 1. Honest v2 manifest succeeds
        val honestRes = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = honestBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertTrue(honestRes.success, honestRes.diagnostics.joinToString { it.format() })

        fun withForgedFunctionEffect(
            fnId: String,
            transform: (ManifestFunctionMemoryEffect) -> ManifestFunctionMemoryEffect,
        ): ByteArray {
            val origFns = honestManifest.memory!!.functions.toMutableMap()
            origFns[fnId] = transform(origFns.getValue(fnId))
            val forged = ManifestEmitter.canonicalize(
                honestManifest.copy(memory = ManifestMemoryMetadata(origFns))
            )
            return ManifestEmitter.emitBytes(forged)
        }

        // 2. Lying about retained=false when retainOnly actually retains -> MEMORY_CONTRACT_MISMATCH!
        val lyingRetainBytes = withForgedFunctionEffect("lib.retainOnly(lib.Packet)") { fn ->
            fn.copy(
                parameters = mapOf(
                    "packet" to fn.parameters.getValue("packet").copy(retained = false),
                )
            )
        }
        val retainFail = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = lyingRetainBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertFalse(retainFail.success, "Lying retained=false must fail consumption verification closed")
        assertNull(retainFail.approvedBundle)
        assertTrue(
            retainFail.diagnostics.any {
                it.code == "MEMORY_CONTRACT_MISMATCH" &&
                    it.severity == DependencyDiagnosticSeverity.ERROR &&
                    it.moduleId == "com.example:packets:1.0.0" &&
                    it.message.contains("retainOnly")
            },
            "Expected MEMORY_CONTRACT_MISMATCH diagnostic, got: ${retainFail.diagnostics.map { it.format() }}",
        )

        // 3. Lying about consumed=false when consumePacket actually consumes -> MEMORY_CONTRACT_MISMATCH!
        val lyingConsumeBytes = withForgedFunctionEffect("lib.consumePacket(lib.Packet)") { fn ->
            fn.copy(
                parameters = mapOf(
                    "packet" to fn.parameters.getValue("packet").copy(consumed = false),
                )
            )
        }
        val consumeFail = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = lyingConsumeBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertFalse(consumeFail.success)
        assertTrue(consumeFail.diagnostics.any { it.code == "MEMORY_CONTRACT_MISMATCH" })

        // 4. Lying about access="read" when normalize actually writes -> MEMORY_CONTRACT_MISMATCH!
        val lyingAccessBytes = withForgedFunctionEffect("lib.normalize(lib.Packet)") { fn ->
            fn.copy(
                parameters = mapOf(
                    "packet" to fn.parameters.getValue("packet").copy(access = "read"),
                )
            )
        }
        val accessFail = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = lyingAccessBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertFalse(accessFail.success)
        assertTrue(accessFail.diagnostics.any { it.code == "MEMORY_CONTRACT_MISMATCH" })

        // 5. Lying by omitting return alias `packet.payload` on payloadOf -> MEMORY_CONTRACT_MISMATCH!
        val lyingAliasBytes = withForgedFunctionEffect("lib.payloadOf(lib.Packet)") { fn ->
            fn.copy(returnAliases = emptyList())
        }
        val aliasFail = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = lyingAliasBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertFalse(aliasFail.success)
        assertTrue(aliasFail.diagnostics.any { it.code == "MEMORY_CONTRACT_MISMATCH" })

        // 6. Conservative published summary (claiming retained=true on read-only checksum) IS allowed
        val conservativeBytes = withForgedFunctionEffect("lib.checksum(lib.Packet)") { fn ->
            fn.copy(
                parameters = mapOf(
                    "data" to fn.parameters.getValue("data").copy(retained = true),
                )
            )
        }
        val conservativeRes = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = conservativeBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertTrue(conservativeRes.success, conservativeRes.diagnostics.joinToString { it.format() })
    }

    @Test
    fun diffMemoryContractsDetectsOwnershipRetentionMutationAndAliasChanges() {
        val v1 = ManifestMemoryMetadata(
            functions = linkedMapOf(
                "lib.a(lib.Packet)" to ManifestFunctionMemoryEffect(
                    parameters = linkedMapOf(
                        "p" to ManifestParameterMemoryEffect(access = "read", retained = false, consumed = false),
                    ),
                    returnAliases = emptyList(),
                ),
                "lib.b(lib.Packet)" to ManifestFunctionMemoryEffect(
                    parameters = linkedMapOf(
                        "p" to ManifestParameterMemoryEffect(access = "write", retained = true, consumed = false),
                    ),
                    returnAliases = listOf("p.payload"),
                ),
                "lib.removed(lib.Packet)" to ManifestFunctionMemoryEffect(
                    parameters = linkedMapOf(
                        "p" to ManifestParameterMemoryEffect(access = "read", retained = false, consumed = false),
                    ),
                ),
            )
        )
        val v2 = ManifestMemoryMetadata(
            functions = linkedMapOf(
                "lib.a(lib.Packet)" to ManifestFunctionMemoryEffect(
                    parameters = linkedMapOf(
                        "p" to ManifestParameterMemoryEffect(access = "write", retained = true, consumed = true),
                    ),
                    returnAliases = listOf("p.payload"),
                ),
                "lib.added(lib.Packet)" to ManifestFunctionMemoryEffect(
                    parameters = linkedMapOf(
                        "p" to ManifestParameterMemoryEffect(access = "read", retained = false, consumed = false),
                    ),
                ),
                "lib.b(lib.Packet)" to ManifestFunctionMemoryEffect(
                    parameters = linkedMapOf(
                        "p" to ManifestParameterMemoryEffect(access = "read", retained = false, consumed = false),
                    ),
                    returnAliases = emptyList(),
                ),
            )
        )

        assertTrue(ManifestValidator.diffMemoryContracts(v1, v1).isEmpty())
        assertTrue(ManifestValidator.diffMemoryContracts(null, null).isEmpty())

        val changes = ManifestValidator.diffMemoryContracts(v1, v2)
        assertTrue(changes.isNotEmpty())
        assertTrue(changes.all { it.code == "MEMORY_CONTRACT_CHANGED" })

        // Breaking escalations on lib.a(lib.Packet)
        assertTrue(changes.any { it.functionId == "lib.a(lib.Packet)" && it.kind == MemoryContractChangeKind.ACCESS_CHANGED && it.breaking })
        assertTrue(changes.any { it.functionId == "lib.a(lib.Packet)" && it.kind == MemoryContractChangeKind.RETENTION_CHANGED && it.breaking })
        assertTrue(changes.any { it.functionId == "lib.a(lib.Packet)" && it.kind == MemoryContractChangeKind.CONSUMPTION_CHANGED && it.breaking })
        assertTrue(changes.any { it.functionId == "lib.a(lib.Packet)" && it.kind == MemoryContractChangeKind.RETURN_ALIAS_ADDED && it.breaking })

        // Non-breaking relaxations on lib.b(lib.Packet)
        assertTrue(changes.any { it.functionId == "lib.b(lib.Packet)" && it.kind == MemoryContractChangeKind.ACCESS_CHANGED && !it.breaking })
        assertTrue(changes.any { it.functionId == "lib.b(lib.Packet)" && it.kind == MemoryContractChangeKind.RETENTION_CHANGED && !it.breaking })
        assertTrue(changes.any { it.functionId == "lib.b(lib.Packet)" && it.kind == MemoryContractChangeKind.RETURN_ALIAS_REMOVED && !it.breaking })

        // Added & removed function contracts
        assertTrue(changes.any { it.functionId == "lib.added(lib.Packet)" && it.kind == MemoryContractChangeKind.FUNCTION_ADDED && !it.breaking })
        assertTrue(changes.any { it.functionId == "lib.removed(lib.Packet)" && it.kind == MemoryContractChangeKind.FUNCTION_REMOVED && it.breaking })

        // Direct unit check on verifyPublishedMemoryContracts with synthetic FunctionMemoryEffectV1
        val actual = mapOf(
            "lib.a(lib.Packet)" to FunctionMemoryEffectV1(
                functionId = "lib.a(lib.Packet)",
                parameters = mapOf(
                    "p" to ParameterMemoryEffectV1("p", MemoryAccessKind.WRITE, retained = true, consumed = true),
                ),
                returnAliases = listOf("p.payload"),
            )
        )
        val violations = ManifestValidator.verifyPublishedMemoryContracts(v1, actual)
        assertEquals(4, violations.size)
        assertTrue(violations.any { it.kind == MemoryContractViolationKind.WEAKER_ACCESS })
        assertTrue(violations.any { it.kind == MemoryContractViolationKind.UNDECLARED_RETENTION })
        assertTrue(violations.any { it.kind == MemoryContractViolationKind.UNDECLARED_CONSUMPTION })
        assertTrue(violations.any { it.kind == MemoryContractViolationKind.OMITTED_RETURN_ALIAS })
    }

    @Test
    fun localIndexCacheInvalidatesOnDependencyMemoryEffectChangeAndExplicitnessPolicyChange() {
        val baseProfile = CompatibilityProfiles.SANDBOX_V1
        val explicitSurrenderProfile = baseProfile.withMemoryExplicitness(
            MemoryExplicitnessPolicy.of(requireExplicitSurrender = true)
        )
        assertNotEquals(baseProfile.sandboxPolicy.fingerprint, explicitSurrenderProfile.sandboxPolicy.fingerprint)
        assertNotEquals(baseProfile.profileSha256, explicitSurrenderProfile.profileSha256)
        // Monotonic narrowing: applying DEFAULT does not weaken an already narrowed profile
        assertEquals(
            explicitSurrenderProfile.profileSha256,
            explicitSurrenderProfile.withMemoryExplicitness(MemoryExplicitnessPolicy.DEFAULT).profileSha256,
        )

        val tmp = Files.createTempDirectory("kotl-xmm-cache-test").toFile()
        try {
            val cache = LocalIndexCache(File(tmp, "cache"))
            val libZip = File(tmp, "dep-1.0.0-sources.jar")
            val appDir = File(tmp, "app-src").apply { mkdirs() }

            // Version 1 of dependency: process(p) only reads p (does NOT retain)
            writeZip(
                libZip,
                mapOf(
                    "dep/Dep.kt" to """
                        package dep
                        class Packet(val tag: Int)
                        var slot: Packet? = null
                        fun process(p: Packet): Int = p.tag
                    """.trimIndent() + "\n",
                ),
            )
            File(appDir, "App.kt").writeText(
                """
                package app
                import dep.Packet
                import dep.process
                fun run(): Int {
                    val pkt = Packet(7)
                    return process(pkt)
                }
                """.trimIndent() + "\n",
                Charsets.UTF_8,
            )

            // 1. Cold run under permissive baseProfile -> succeeds & caches
            val m1 = MetricsCollector()
            val dep1 = cache.indexZipArchive("com.example:dep:1.0.0", "jvm-sources", libZip, metrics = m1)
            val app1 = cache.indexSourceDirectory(":app", rootDir = appDir, dependencies = listOf("com.example:dep:1.0.0"), metrics = m1)
            val res1 = cache.verifyConsumptionCached(":app", listOf(dep1, app1), baseProfile, metrics = m1)
            assertTrue(res1.success, res1.diagnostics.joinToString { it.format() })
            assertTrue(m1.fullBodiesAnalyzed > 0)

            // 2. Warm rerun unchanged -> cache hit (0 bodies analyzed)
            val m2 = MetricsCollector()
            val res2 = cache.verifyConsumptionCached(":app", listOf(dep1, app1), baseProfile, metrics = m2)
            assertTrue(res2.success)
            assertEquals(0, m2.fullBodiesAnalyzed)
            assertEquals(1, m2.cacheHits)

            // 3. Consumer switches to explicitSurrenderProfile -> MUST invalidate cache (different key!)
            val m3 = MetricsCollector()
            val res3 = cache.verifyConsumptionCached(":app", listOf(dep1, app1), explicitSurrenderProfile, metrics = m3)
            assertTrue(res3.success, res3.diagnostics.joinToString { it.format() })
            assertTrue(m3.fullBodiesAnalyzed > 0, "Changing memoryExplicitness policy must invalidate verification cache")
            assertEquals(1, m3.cacheMisses)

            // 4. Dependency source changes memory effect: process(p) now RETAINS p into `slot = p`!
            writeZip(
                libZip,
                mapOf(
                    "dep/Dep.kt" to """
                        package dep
                        class Packet(val tag: Int)
                        var slot: Packet? = null
                        fun process(p: Packet): Int {
                            slot = p
                            return p.tag
                        }
                    """.trimIndent() + "\n",
                ),
            )
            // Re-index with trustFileStat=false since zip length/mtime could match within filesystem granularity
            val m4 = MetricsCollector()
            val depRetaining = cache.indexZipArchive(
                moduleId = "com.example:dep:1.0.0",
                variant = "jvm-sources",
                archiveFile = libZip,
                trustFileStat = false,
                metrics = m4,
            )
            // Under permissive baseProfile: invalidates cache and succeeds
            val res4Permissive = cache.verifyConsumptionCached(":app", listOf(depRetaining, app1), baseProfile, metrics = m4)
            assertTrue(res4Permissive.success, res4Permissive.diagnostics.joinToString { it.format() })
            assertTrue(m4.fullBodiesAnalyzed > 0, "Changing dependency memory effect must invalidate verification cache")

            // Under explicitSurrenderProfile: invalidates cache and FAILS with KOTL-XMM-101!
            val m5 = MetricsCollector()
            val res5Strict = cache.verifyConsumptionCached(":app", listOf(depRetaining, app1), explicitSurrenderProfile, metrics = m5)
            assertFalse(res5Strict.success, "Retaining dependency called without surrender must fail explicit surrender policy")
            assertTrue(
                res5Strict.diagnostics.any { "KOTL-XMM-101" in it.message },
                "Expected KOTL-XMM-101 diagnostic, got: ${res5Strict.diagnostics.map { it.format() }}",
            )

            // 5. Changing ONLY the dependency's published v2 manifest `memory:` bytes invalidates cache too!
            val pubDep = ReachabilityVerifier.verifyPublication(
                libraryModuleId = "com.example:dep:1.0.0",
                modules = listOf(depRetaining),
                profile = baseProfile,
            )
            assertTrue(pubDep.success, pubDep.diagnostics.joinToString { it.format() })
            val honestDepManifest = assertNotNull(pubDep.manifest)
            val honestDepBytes = ManifestEmitter.emitBytes(honestDepManifest)

            val m6 = MetricsCollector()
            val res6 = cache.verifyConsumptionCached(
                consumerModuleId = ":app",
                modules = listOf(depRetaining.copy(optionalManifestBytes = honestDepBytes), app1),
                profile = baseProfile,
                metrics = m6,
            )
            assertTrue(res6.success, res6.diagnostics.joinToString { it.format() })
            assertTrue(m6.fullBodiesAnalyzed > 0, "Attaching v2 manifest bytes must invalidate previous manifest-less cache entry")

            val lyingFns = honestDepManifest.memory!!.functions.toMutableMap()
            val procFn = lyingFns.getValue("dep.process(dep.Packet)")
            lyingFns["dep.process(dep.Packet)"] = procFn.copy(
                parameters = mapOf("p" to procFn.parameters.getValue("p").copy(retained = false))
            )
            val lyingDepBytes = ManifestEmitter.emitBytes(
                ManifestEmitter.canonicalize(honestDepManifest.copy(memory = ManifestMemoryMetadata(lyingFns)))
            )
            val m7 = MetricsCollector()
            val res7 = cache.verifyConsumptionCached(
                consumerModuleId = ":app",
                modules = listOf(depRetaining.copy(optionalManifestBytes = lyingDepBytes), app1),
                profile = baseProfile,
                metrics = m7,
            )
            assertFalse(res7.success, "Changing manifest memory bytes to a weaker contract must invalidate cache and fail closed")
            assertTrue(m7.fullBodiesAnalyzed > 0)
            assertTrue(res7.diagnostics.any { it.code == "MEMORY_CONTRACT_MISMATCH" })
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun v2SchemaDesignDocMatchesBundledResourceByteForByteAndEndsWithExactTerminator() {
        val designDocBytes = loadRepoFile("doc/design/kotl-manifest-v2.schema.yaml").readBytes()
        val resourceStream = Draft202012Validator::class.java.getResourceAsStream(
            Draft202012Validator.BUNDLED_MANIFEST_V2_SCHEMA_RESOURCE
        )
        assertNotNull(resourceStream, "Missing bundled v2 schema resource")
        val resourceBytes = resourceStream.use { it.readBytes() }

        assertContentEquals(designDocBytes, resourceBytes, "Design doc v2 schema must match bundled classpath resource byte-for-byte")
        assertTrue(designDocBytes.none { it == 0x0D.toByte() }, "v2 schema YAML must be LF-only (zero CR)")
        assertContentEquals(
            byteArrayOf(0x2D, 0x2D, 0x2D, 0x0A),
            designDocBytes.copyOfRange(0, 4),
            "v2 schema YAML must start with '---\\n'",
        )
        assertContentEquals(
            byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A),
            designDocBytes.copyOfRange(designDocBytes.size - 4, designDocBytes.size),
            "v2 schema YAML must end with exact bytes 2e 2e 2e 0a ('...\\n')",
        )

        // Ensure BUNDLED_MANIFEST_V2_VALIDATOR initializes cleanly with zero remote refs
        val v2Validator = Draft202012Validator.BUNDLED_MANIFEST_V2_VALIDATOR
        assertNotNull(v2Validator)
    }

    @Test
    fun verifyPublishedMemoryContractsRejectsOmittedFunctionWithNonTrivialEffects() {
        // Regression test for L4: deleting a checked function with non-trivial effects from `memory.functions`
        // must fail both direct ManifestValidator.verifyPublishedMemoryContracts and ReachabilityVerifier.verifyConsumption.
        val libBase = moduleFromSources(
            moduleId = "com.example:packets:1.0.0",
            files = mapOf("lib/Packets.kt" to packetLibrarySource),
        )
        val pub = ReachabilityVerifier.verifyPublication(
            libraryModuleId = "com.example:packets:1.0.0",
            modules = listOf(libBase),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertTrue(pub.success, pub.diagnostics.joinToString { it.format() })
        val honestManifest = assertNotNull(pub.manifest)

        val omittedFns = honestManifest.memory!!.functions.toMutableMap()
        assertNotNull(omittedFns.remove("lib.retainOnly(lib.Packet)"))
        val omittedManifest = ManifestEmitter.canonicalize(
            honestManifest.copy(memory = ManifestMemoryMetadata(omittedFns))
        )
        val omittedBytes = ManifestEmitter.emitBytes(omittedManifest)

        // Direct validator check
        val directActual = mapOf(
            "lib.retainOnly(lib.Packet)" to FunctionMemoryEffectV1(
                functionId = "lib.retainOnly(lib.Packet)",
                parameters = mapOf(
                    "packet" to ParameterMemoryEffectV1("packet", MemoryAccessKind.READ, retained = true, consumed = false),
                ),
                returnAliases = emptyList(),
            ),
        )
        val directViolations = ManifestValidator.verifyPublishedMemoryContracts(omittedManifest.memory!!, directActual)
        assertTrue(
            directViolations.any {
                it.functionId == "lib.retainOnly(lib.Packet)" &&
                    it.kind == MemoryContractViolationKind.MISSING_FUNCTION_CONTRACT
            },
            "Expected MISSING_FUNCTION_CONTRACT violation, got: $directViolations",
        )

        // End-to-end consumption check must fail closed with MEMORY_CONTRACT_MISMATCH
        val app = moduleFromSources(
            moduleId = ":app",
            files = mapOf(
                "app/App.kt" to """
                    package app
                    import lib.Packet
                    import lib.Payload
                    import lib.retainOnly

                    fun runApp() {
                        val p = Packet(1, Payload(2))
                        retainOnly(p)
                    }
                """.trimIndent() + "\n",
            ),
            dependencies = listOf("com.example:packets:1.0.0"),
        )
        val res = ReachabilityVerifier.verifyConsumption(
            consumerModuleId = ":app",
            modules = listOf(libBase.copy(optionalManifestBytes = omittedBytes), app),
            profile = CompatibilityProfiles.SANDBOX_V1,
        )
        assertFalse(res.success, "Omitting retaining function from published v2 memory metadata must fail closed")
        assertTrue(
            res.diagnostics.any {
                it.code == "MEMORY_CONTRACT_MISMATCH" &&
                    it.message.contains("retainOnly")
            },
            "Expected MEMORY_CONTRACT_MISMATCH mentioning retainOnly, got: ${res.diagnostics.map { it.format() }}",
        )
    }
}
