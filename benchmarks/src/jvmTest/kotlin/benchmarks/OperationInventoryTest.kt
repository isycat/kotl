package benchmarks

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Verifies that `doc/design/operation-inventory.yaml` stays strictly framed and in exact sync with live modules. */
class OperationInventoryTest {

    @Test
    fun committedOperationInventoryMatchesLiveModules() {
        val inventoryFile = File("../doc/design/operation-inventory.yaml")
        assertTrue(inventoryFile.exists(), "Expected ${inventoryFile.canonicalPath} to exist; run :benchmarks:generateOperationInventory")

        val bytes = inventoryFile.readBytes()
        assertFalse(bytes.any { it == '\r'.code.toByte() }, "YAML inventory must use LF line endings only")
        val content = bytes.toString(Charsets.UTF_8)
        assertTrue(content.startsWith("---\n"), "YAML inventory must start with explicit document start marker ---")
        assertTrue(content.endsWith("\n...\n"), "YAML inventory must end with explicit document end marker ... and LF")

        val generated = OperationInventoryGenerator.renderYaml()
        assertEquals(
            generated,
            content,
            "doc/design/operation-inventory.yaml is out of date; regenerate with ./gradlew :benchmarks:generateOperationInventory",
        )
    }
}
