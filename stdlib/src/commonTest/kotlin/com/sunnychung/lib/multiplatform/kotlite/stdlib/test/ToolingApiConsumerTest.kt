package com.sunnychung.lib.multiplatform.kotlite.stdlib.test

import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.CheckMode
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.TOOLING_API_VERSION
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Separately compiled consumer compatibility test in `:stdlib` (no Kotlin friend-module access
 * to `:interpreter` internals). Verifies that `KotlFrontendV1` exposes only immutable `tooling.v1`
 * records and IDs while supporting full multi-file module checking and in-memory execution.
 */
class ToolingApiConsumerTest {

    @Test
    fun externalConsumerChecksAndExecutesMultiFileLibraryViaPublicV1Api() {
        val env = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules())
        }

        assertEquals(TOOLING_API_VERSION, KotlFrontendV1.apiVersion)
        assertEquals("core-1", KotlFrontendV1.coreFeatureRegistry.id)

        val modules = listOf(
            ModuleUnit(
                moduleId = "sensor-math",
                sources = listOf(
                    SourceUnit(
                        path = "sensor/Threshold.kt",
                        code = """
                            package sensor

                            fun clamp(x: Int): Int = if (x < 0) 0 else x

                            fun countAbove(values: List<Int>, threshold: Int): Int =
                                values.filter { it > threshold }.size
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                moduleId = "sensor-app",
                dependencies = listOf("sensor-math"),
                sources = listOf(
                    SourceUnit(
                        path = "app/Run.kt",
                        code = """
                            package app

                            import sensor.clamp
                            import sensor.countAbove

                            fun evaluate(): Int {
                                val readings = listOf(clamp(-3), 10, 25, 30, 5)
                                println("readings=${'$'}{readings.size}")
                                return countAbove(readings, 15)
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )

        val view = KotlFrontendV1.checkModules(modules, env, entryExpression = "evaluate()")
        assertEquals(TOOLING_API_VERSION, view.apiVersion)
        assertEquals(CheckMode.MODULE_GRAPH, view.mode)
        assertEquals("core-1", view.registryId)
        assertEquals(2, view.modules.size)

        val clampDecl = view.declarations.first { it.name == "clamp" }
        assertEquals(DeclarationKind.FUNCTION, clampDecl.kind)
        assertEquals(emptyList(), clampDecl.directFeatures)
        assertEquals(emptyList(), clampDecl.directApiIds)
        assertEquals(emptyList(), clampDecl.directCapabilities)

        val evalDecl = view.declarations.first { it.name == "evaluate" }
        assertTrue("WRITE_OUTPUT" in evalDecl.directCapabilities, "Expected println WRITE_OUTPUT capability, got ${evalDecl.directCapabilities}")
        assertTrue(view.callSites.any { it.targetId.contains("countAbove") })
        assertTrue(view.negativeLookups.isNotEmpty())

        // Execute the checked multi-file module graph directly in memory without Gradle/classloader
        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "evaluate()")
        assertEquals(2, (interp.eval() as IntValue).value)
    }
}
