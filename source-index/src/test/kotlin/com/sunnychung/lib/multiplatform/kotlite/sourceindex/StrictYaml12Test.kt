package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StrictYaml12Test {

    @Test
    fun parsesValidManifestAndEmitsExactTerminatorBytes() {
        val yaml = "---\nformat: 1\nregistry: \"core-1\"\nitems:\n  - \"alpha\"\n  - \"beta\"\nemptyList: []\nemptyMap: {}\n...\n"
        val node = StrictYaml12.parseManifest(yaml) as YamlNode.Mapping
        assertEquals(YamlNode.IntValue(1), node["format"])
        assertEquals(YamlNode.StringValue("core-1"), node["registry"])
        assertEquals(
            YamlNode.Sequence(listOf(YamlNode.StringValue("alpha"), YamlNode.StringValue("beta"))),
            node["items"],
        )
        assertEquals(YamlNode.Sequence(emptyList()), node["emptyList"])
        assertEquals(YamlNode.Mapping(emptyMap()), node["emptyMap"])

        val emitted = StrictYaml12.emitBytes(node)
        assertTrue(emitted.size >= 8)
        assertContentEquals(
            byteArrayOf(0x2E, 0x2E, 0x2E, 0x0A),
            emitted.copyOfRange(emitted.size - 4, emitted.size),
        )
        assertEquals(yaml, emitted.toString(Charsets.UTF_8))
    }

    @Test
    fun emitsExplicitStartAndEndEvents() {
        val events = ArrayList<YamlEvent>()
        val yaml = "---\na: 1\nb:\n  - \"x\"\n...\n"
        StrictYaml12.parseEvents(yaml.toByteArray(Charsets.UTF_8)) { events += it }
        assertEquals(YamlEvent.DocumentStart, events.first())
        assertEquals(YamlEvent.DocumentEnd, events.last())
        assertEquals(1, events.count { it == YamlEvent.DocumentStart })
        assertEquals(1, events.count { it == YamlEvent.DocumentEnd })
    }

    @Test
    fun rejectsFramingViolations() {
        // Missing '---'
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("format: 1\n...\n")
        }
        // Missing '...'
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nformat: 1\n")
        }
        // Missing final LF after '...'
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nformat: 1\n...")
        }
        // CRLF line endings
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\r\nformat: 1\r\n...\r\n")
        }
        // UTF-8 BOM
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "---\nformat: 1\n...\n".toByteArray(Charsets.UTF_8)
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest(withBom)
        }
        // Trailing newline after '...'
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nformat: 1\n...\n\n")
        }
        // Trailing content / second document
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nformat: 1\n...\n---\nformat: 2\n...\n")
        }
        // Extra '---' inside document
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\nformat: 1\n---\nother: 2\n...\n")
        }
        // Invalid UTF-8 bytes
        val badUtf8 = "---\nkey: \"".toByteArray() + byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "\"\n...\n".toByteArray()
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest(badUtf8)
        }
    }

    @Test
    fun rejectsDuplicateKeysAndUnsafeYamlFeatures() {
        // Duplicate mapping key
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: 1\na: 2\n...\n")
        }
        // Duplicate mapping key via quoted + unquoted form
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: 1\n\"a\": 2\n...\n")
        }
        // Anchor
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: &ref \"hello\"\n...\n")
        }
        // Alias
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: *ref\n...\n")
        }
        // Merge key
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\n<<: \"bad\"\n...\n")
        }
        // Explicit tag
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: !!str \"hello\"\n...\n")
        }
        // Directive
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("%YAML 1.2\n---\na: 1\n...\n")
        }
        // Null scalars
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: null\n...\n")
        }
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: ~\n...\n")
        }
        // Missing value (implicit null)
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na:\nb: 1\n...\n")
        }
        // Boolean forbidden in manifest mode
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: true\n...\n")
        }
        // YAML 1.1 boolean words forbidden even in schema mode
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseSchema("---\na: yes\n...\n")
        }
        // Float forbidden
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: 1.5\n...\n")
        }
        // Negative integer forbidden
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: -1\n...\n")
        }
        // Date / timestamp forbidden
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: 2026-01-01\n...\n")
        }
        // Non-string key forbidden
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\n123: \"x\"\n...\n")
        }
        // Non-empty flow collection forbidden
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: [1, 2]\n...\n")
        }
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: {b: 1}\n...\n")
        }
    }

    @Test
    fun enforcesStreamingLimitsBeforeTreeBuilding() {
        // maxBytes
        assertFailsWith<YamlLimitException> {
            StrictYaml12.parseManifest("---\na: \"1234567890\"\n...\n", YamlLimits(maxBytes = 10))
        }
        // maxDepth
        val deep = buildString {
            append("---\n")
            for (i in 0 until 6) {
                append("  ".repeat(i)).append("k$i:\n")
            }
            append("  ".repeat(6)).append("leaf: 1\n")
            append("...\n")
        }
        assertFailsWith<YamlLimitException> {
            StrictYaml12.parseManifest(deep, YamlLimits(maxDepth = 4))
        }
        // maxNodes
        val manyKeys = buildString {
            append("---\n")
            for (i in 0 until 20) append("k$i: $i\n")
            append("...\n")
        }
        assertFailsWith<YamlLimitException> {
            StrictYaml12.parseManifest(manyKeys, YamlLimits(maxNodes = 10))
        }
        // maxScalarBytes
        assertFailsWith<YamlLimitException> {
            StrictYaml12.parseManifest("---\na: \"${"x".repeat(100)}\"\n...\n", YamlLimits(maxScalarBytes = 32))
        }
    }

    @Test
    fun parsesSchemaWithBooleansAndRejectsRemoteRef() {
        val validSchema = StrictYaml12.parseSchema("---\ntype: \"object\"\nadditionalProperties: false\n...\n")
        assertTrue(validSchema is YamlNode.Mapping)

        val remoteRefSchema = StrictYaml12.parseSchema(
            "---\n\$ref: \"https://example.com/evil.json\"\n...\n"
        ) as YamlNode.Mapping
        assertFailsWith<SchemaSecurityException> {
            Draft202012Validator(remoteRefSchema)
        }
    }

    @Test
    fun rejectsUtf16SurrogateEscapesInvalidPlainScalarsAndHandlesTabComments() {
        // UTF-16 surrogate code points forbidden in \u and \U escapes
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: \"\\uD800\"\n...\n")
        }
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: \"\\uDFFF\"\n...\n")
        }
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: \"\\U0000D800\"\n...\n")
        }
        assertFailsWith<StrictYamlException> {
            StrictYaml12.parseManifest("---\na: \"\\U0000DFFF\"\n...\n")
        }
        // Valid non-surrogate supplementary code point still accepted
        val okSupp = StrictYaml12.parseManifest("---\na: \"\\U0001F600\"\n...\n") as YamlNode.Mapping
        assertEquals(YamlNode.StringValue("\uD83D\uDE00"), okSupp["a"])

        // Invalid YAML 1.2 plain scalars starting with indicator + space or standalone indicator
        for (bad in listOf("- 1", "? 1", ":", "-", "?", ": val")) {
            assertFailsWith<StrictYamlException>("Expected invalid plain scalar '$bad' to fail") {
                StrictYaml12.parseManifest("---\na: $bad\n...\n")
            }
        }

        // Tab-delimited comments (\t#) and stray '"' inside a plain scalar do not confuse comment stripping
        val tabCommentYaml = "---\na: 42\t# tab comment\nb: plain\"quote\t# trailing comment\nc: \"quoted # not comment\"\t# after quote\n...\n"
        val parsed = StrictYaml12.parseManifest(tabCommentYaml) as YamlNode.Mapping
        assertEquals(YamlNode.IntValue(42), parsed["a"])
        assertEquals(YamlNode.StringValue("plain\"quote"), parsed["b"])
        assertEquals(YamlNode.StringValue("quoted # not comment"), parsed["c"])
    }
}
