package benchmarks

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Verifies `doc/design/feature-matrix.{yaml,md}` stays strictly framed and in sync with live executable fixtures. */
class FeatureMatrixTest {

    @Test
    fun committedFeatureMatrixMatchesExecutableConformanceFixtures() {
        val yamlFile = File("../doc/design/feature-matrix.yaml")
        val mdFile = File("../doc/design/feature-matrix.md")
        assertTrue(yamlFile.exists(), "Expected ${yamlFile.canonicalPath}; run :benchmarks:generateFeatureMatrix")
        assertTrue(mdFile.exists(), "Expected ${mdFile.canonicalPath}; run :benchmarks:generateFeatureMatrix")

        val yamlBytes = yamlFile.readBytes()
        assertFalse(yamlBytes.any { it == '\r'.code.toByte() }, "feature-matrix.yaml must use LF line endings only")
        val yamlContent = yamlBytes.toString(Charsets.UTF_8)
        assertTrue(yamlContent.startsWith("---\n"), "feature-matrix.yaml must start with ---")
        assertTrue(yamlContent.endsWith("\n...\n"), "feature-matrix.yaml must end with ... and LF")

        val mdBytes = mdFile.readBytes()
        assertFalse(mdBytes.any { it == '\r'.code.toByte() }, "feature-matrix.md must use LF line endings only")
        val mdContent = mdBytes.toString(Charsets.UTF_8)

        val rows = FeatureMatrixGenerator.evaluateAll()
        assertTrue(rows.all { it.interpreterStatus == "supported" }, "All core-1 features must pass in interpreter")
        assertTrue(
            rows.filter { it.firmwareStatus == "supported" }.all { it.interpreterStatus == "supported" },
            "No firmware-exclusive features allowed",
        )

        assertEquals(
            FeatureMatrixGenerator.renderYaml(rows),
            yamlContent,
            "doc/design/feature-matrix.yaml is out of date; regenerate with ./gradlew :benchmarks:generateFeatureMatrix",
        )
        assertEquals(
            FeatureMatrixGenerator.renderMarkdown(rows),
            mdContent,
            "doc/design/feature-matrix.md is out of date; regenerate with ./gradlew :benchmarks:generateFeatureMatrix",
        )
    }
}
