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

    @Test
    fun externalConsumerExportsCheckedBodyGraphWithoutInternalAstAccess() {
        val env = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules())
        }
        val modules = listOf(
            ModuleUnit(
                moduleId = "math-lib",
                sources = listOf(
                    SourceUnit(
                        path = "math/Ops.kt",
                        code = """
                            package math
                            fun sumAbove(samples: IntArray, threshold: Int): Int {
                                var total = 0
                                for (i in 0 until samples.size) {
                                    if (samples[i] > threshold) total += samples[i]
                                }
                                return total
                            }
                            fun unusedHelper(): Int = 999
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                moduleId = "app",
                dependencies = listOf("math-lib"),
                sources = listOf(
                    SourceUnit(
                        path = "app/Main.kt",
                        code = """
                            package app
                            import math.sumAbove
                            fun main(): Int {
                                val arr = IntArray(4)
                                arr[0] = 5
                                arr[1] = 20
                                arr[2] = 10
                                arr[3] = 30
                                return sumAbove(arr, 15)
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val graph = KotlFrontendV1.exportModuleGraph(modules, env, entryExpression = "main()")
        assertEquals(TOOLING_API_VERSION, graph.apiVersion)
        assertEquals(3, graph.functions.size)
        val sumAbove = graph.functions.first { it.name == "sumAbove" }
        assertEquals("Int", sumAbove.returnType.name)
        assertEquals(2, sumAbove.parameters.size)
        assertEquals("IntArray", sumAbove.parameters[0].type.name)
        assertTrue(sumAbove.body != null && sumAbove.body!!.statements.isNotEmpty())
        assertTrue(graph.entryExpression != null)
        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "main()")
        assertEquals(50, (interp.eval() as IntValue).value)
    }

    @Test
    fun crossPackageImportedExtensionOperatorWorksInsideFunctionScope() {
        val env = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules())
        }
        val modules = listOf(
            ModuleUnit(
                moduleId = "vec-ops",
                sources = listOf(
                    SourceUnit(
                        path = "ops/Vec.kt",
                        code = """
                            package ops
                            class Vec(val x: Int)
                            operator fun Vec.plus(other: Vec): Vec = Vec(this.x + other.x)
                        """.trimIndent(),
                    ),
                ),
            ),
            ModuleUnit(
                moduleId = "app",
                dependencies = listOf("vec-ops"),
                sources = listOf(
                    SourceUnit(
                        path = "app/UseVec.kt",
                        code = """
                            package app
                            import ops.Vec
                            import ops.plus
                            fun addVecs(): Int {
                                val c = Vec(17) + Vec(25)
                                return c.x
                            }
                        """.trimIndent(),
                    ),
                ),
            ),
        )
        val interp = KotlFrontendV1.createModuleInterpreter(modules, env, entryExpression = "addVecs()")
        assertEquals(42, (interp.eval() as IntValue).value)
    }
}
