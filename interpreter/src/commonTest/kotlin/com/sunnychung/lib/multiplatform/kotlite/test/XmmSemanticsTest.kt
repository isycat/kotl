package com.sunnychung.lib.multiplatform.kotlite.test

import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.MemoryExplicitnessPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.MemoryAccessKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class XmmSemanticsTest {

    private fun evalInt(code: String, env: ExecutionEnvironment = ExecutionEnvironment.sandboxed()): Int {
        val interp = KotliteInterpreter("xmm.kt", code, env)
        interp.eval()
        return (interp.symbolTable().findPropertyByDeclaredName("result") as IntValue).value
    }

    @Test
    fun allFourXmmIntrinsicsExecuteCleanlyWithNestedReclaimSharedMutableBorrowAndScopedSurrender() {
        val code = """
            class Payload(var sum: Int)
            class Packet(var size: Int, val payload: Payload) {
                fun normalize() {
                    size = size + 1
                    payload.sum = payload.sum * 2
                }
            }
            fun receive(seed: Int): Packet = Packet(seed, Payload(seed + 10))
            fun checksum(p: Packet): Int = p.size + p.payload.sum
            fun consume(p: Packet): Int = p.size * 10 + p.payload.sum

            var total = 0
            var i = 0
            while (i < 3) {
                val loopVal = reclaim {
                    val pkt = receive(i + 1)
                    val inner = reclaim {
                        borrow(pkt) { first ->
                            borrow(pkt) { second ->
                                first.normalize()
                                second.payload.sum += 1
                            }
                        }
                        checksum(pkt)
                    }
                    val consumed = surrender(pkt) { owned ->
                        consume(surrender(owned))
                    }
                    inner + consumed
                }
                total += loopVal
                i++
            }
            val result = total
        """.trimIndent()
        val expected = (0 until 3).sumOf { i ->
            val size = (i + 1) + 1
            val sum = ((i + 1) + 10) * 2 + 1
            (size + sum) + (size * 10 + sum)
        }
        assertEquals(expected, evalInt(code))
    }

    @Test
    fun userDefinedFunctionsWithMatchingNamesNeverAcquireIntrinsicSemantics() {
        val code = """
            class Box(var v: Int)
            var retained: Box? = null
            fun reclaim(block: () -> Int): Int = block() + 100
            fun borrow(x: Box, block: (Box) -> Int): Int = block(x) + 10
            fun surrender(x: Box): Box = x

            val b = Box(5)
            // If user-defined functions accidentally acquired XMM semantics, assigning into outer `retained`
            // inside `reclaim` or using `b` after `surrender(b)` would fail!
            val a = reclaim {
                retained = b
                borrow(b) { it.v }
            }
            val c = surrender(b)
            val result = a + b.v + c.v + (retained?.v ?: 0)
        """.trimIndent()
        assertEquals(130, evalInt(code))

        val view = KotlFrontendV1.checkScript(SourceUnit("user_names.kt", code), ExecutionEnvironment.sandboxed())
        assertFalse("memory.reclaim" in view.requirements.features)
        assertFalse("memory.borrow" in view.requirements.features)
        assertFalse("memory.surrender" in view.requirements.features)
    }

    @Test
    fun reclaimRejectsOuterVarEscapeEarlyReturnEscapeAndSurrenderBypass() {
        val outerEscape = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                fun receive(): Packet = Packet(7)
                var retained: Packet? = null
                reclaim {
                    retained = receive()
                }
                val result = retained?.n ?: 0
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (outerEscape.message ?: ""), "Expected KOTL-XMM-201, got: ${outerEscape.message}")

        val surrenderBypass = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                fun receive(): Packet = Packet(7)
                var retained: Packet? = null
                reclaim {
                    val p = receive()
                    retained = surrender(p)
                }
                val result = retained?.n ?: 0
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (surrenderBypass.message ?: ""), "Expected KOTL-XMM-201, got: ${surrenderBypass.message}")

        val earlyReturnEscape = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                fun receive(): Packet = Packet(7)
                fun bad(): Packet {
                    reclaim {
                        val p = receive()
                        return p
                    }
                    return Packet(0)
                }
                val result = bad().n
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (earlyReturnEscape.message ?: ""), "Expected KOTL-XMM-201, got: ${earlyReturnEscape.message}")

        // Returning an independent primitive or newly produced independent value IS valid
        val okVal = evalInt(
            """
            class Json(val temperature: Int)
            class Config(val mode: Int)
            fun parseJson(): Json = Json(23)
            fun parseIndependentConfig(j: Json): Config = Config(j.temperature + 1)
            val temp = reclaim {
                val j = parseJson()
                j.temperature
            }
            val cfg = reclaim {
                val j = parseJson()
                parseIndependentConfig(j)
            }
            val result = temp + cfg.mode
            """.trimIndent(),
        )
        assertEquals(47, okVal)
    }

    @Test
    fun borrowRejectsEscapeSurrenderThroughBorrowAndInvalidatingBorrowedOwner() {
        val escapeToVar = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                var retained: Packet? = null
                val p = Packet(1)
                borrow(p) {
                    retained = it
                }
                val result = retained?.n ?: 0
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-202" in (escapeToVar.message ?: ""), "Expected KOTL-XMM-202, got: ${escapeToVar.message}")

        val escapeByReturn = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                val p = Packet(1)
                val leaked = borrow(p) { it }
                val result = leaked.n
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-202" in (escapeByReturn.message ?: ""), "Expected KOTL-XMM-202, got: ${escapeByReturn.message}")

        val surrenderBorrowed = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                fun enqueue(x: Packet): Int = x.n
                val p = Packet(5)
                borrow(p) {
                    enqueue(surrender(it))
                }
                val result = p.n
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-203" in (surrenderBorrowed.message ?: ""), "Expected KOTL-XMM-203, got: ${surrenderBorrowed.message}")

        val surrenderWhileBorrowed = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val n: Int)
                fun enqueue(x: Packet): Int = x.n
                val p = Packet(5)
                borrow(p) {
                    enqueue(surrender(p))
                    it.n
                }
                val result = 0
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-204" in (surrenderWhileBorrowed.message ?: ""), "Expected KOTL-XMM-204, got: ${surrenderWhileBorrowed.message}")
    }

    @Test
    fun surrenderEnforcesPostMoveInvalidationPathSensitivityReassignmentFailurePathsAndLastUseLiveness() {
        // Post-surrender use rejected
        val useAfterSurrender = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                fun enqueue(p: Packet): Int = p.size
                val packet = Packet(9)
                val x = enqueue(surrender(packet))
                val result = x + packet.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-206" in (useAfterSurrender.message ?: ""), "Expected KOTL-XMM-206, got: ${useAfterSurrender.message}")

        // Conditional surrender join rejects post-branch use
        val condSurrender = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                fun transmit(p: Packet): Int = p.size
                fun inspect(p: Packet): Int = p.size
                val connected = true
                val packet = Packet(4)
                if (connected) {
                    transmit(surrender(packet))
                }
                val result = inspect(packet)
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-206" in (condSurrender.message ?: ""), "Expected KOTL-XMM-206, got: ${condSurrender.message}")

        // Legal reassignment restores ownership on `var`
        val reassignedOk = evalInt(
            """
            class Packet(val size: Int)
            fun transmit(p: Packet): Int = p.size
            var packet = Packet(4)
            val a = transmit(surrender(packet))
            packet = Packet(8)
            val result = a + packet.size
            """.trimIndent(),
        )
        assertEquals(12, reassignedOk)

        // Exception inside scoped surrender does NOT restore original binding
        val exceptionNotRestored = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                val packet = Packet(4)
                try {
                    surrender(packet) {
                        throw Exception("tx failed")
                    }
                } catch (e: Exception) {
                }
                val result = packet.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-206" in (exceptionNotRestored.message ?: ""), "Expected KOTL-XMM-206, got: ${exceptionNotRestored.message}")

        // Partial move from field rejected (KOTL-XMM-205)
        val fieldMove = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Payload(val n: Int)
                class Packet(val payload: Payload)
                val p = Packet(Payload(3))
                val q = surrender(p.payload)
                val result = q.n
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-205" in (fieldMove.message ?: ""), "Expected KOTL-XMM-205, got: ${fieldMove.message}")

        // Last-use liveness PERMITS surrender once alias `payload` is dead!
        val lastUseOk = evalInt(
            """
            class Payload(val n: Int)
            class Packet(val payload: Payload)
            fun calculateChecksum(pl: Payload): Int = pl.n * 2
            fun transmit(p: Packet): Int = p.payload.n + 1
            val packet = Packet(Payload(20))
            val payload = packet.payload
            val checksum = calculateChecksum(payload)
            val sent = transmit(surrender(packet))
            val result = checksum + sent
            """.trimIndent(),
        )
        assertEquals(61, lastUseOk)

        // Surviving LIVE alias used after surrender MUST be rejected (KOTL-XMM-207)!
        val liveAliasReject = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Payload(val n: Int)
                class Packet(val payload: Payload)
                fun transmit(p: Packet): Int = p.payload.n + 1
                val packet = Packet(Payload(20))
                val payload = packet.payload
                val sent = transmit(surrender(packet))
                val result = sent + payload.n
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-207" in (liveAliasReject.message ?: ""), "Expected KOTL-XMM-207, got: ${liveAliasReject.message}")
    }

    @Test
    fun explicitnessPoliciesWorkIndependentlyCollectivelyAndIgnorePrimitivesAndLocalProvenLifetimes() {
        val defaultPolicy = SandboxPolicy.defaults()
        val reclaimOnly = defaultPolicy.narrow { memory { requireExplicitReclaim = true } }
        val borrowOnly = defaultPolicy.narrow { memory { requireExplicitBorrow = true } }
        val surrenderOnly = defaultPolicy.narrow { memory { requireExplicitSurrender = true } }
        val allStrict = defaultPolicy.narrow {
            memory {
                requireExplicitReclaim = true
                requireExplicitBorrow = true
                requireExplicitSurrender = true
            }
        }
        assertNotEquals(defaultPolicy.fingerprint, reclaimOnly.fingerprint)
        assertNotEquals(reclaimOnly.fingerprint, surrenderOnly.fingerprint)
        assertEquals(
            MemoryExplicitnessPolicy.STRICT_ALL,
            MemoryExplicitnessPolicy.fromCompilerFlags(listOf("-Xkotl-require-explicit-memory")),
        )

        // Primitive arithmetic and simple local object NEVER require explicit XMM syntax even under allStrict!
        val primAndLocal = """
            class Point(val x: Int, val y: Int)
            var sum = 0
            var i = 0
            while (i < 5) {
                sum += i * 2 + 1
                i++
            }
            val pt = Point(3, 4)
            val result = sum + pt.x + pt.y
        """.trimIndent()
        assertEquals(32, evalInt(primAndLocal, ExecutionEnvironment.sandboxed(allStrict)))

        // KOTL-XMM-101: missing surrender for retaining/consuming destination
        val missingSurrenderCode = """
            class Packet(val n: Int)
            var queueHead: Packet? = null
            fun enqueue(p: Packet): Int {
                queueHead = p
                return p.n
            }
            val packet = Packet(11)
            val result = enqueue(packet)
        """.trimIndent()
        assertEquals(11, evalInt(missingSurrenderCode, ExecutionEnvironment.sandboxed(defaultPolicy)))
        val e101 = assertFailsWith<SemanticException> {
            evalInt(missingSurrenderCode, ExecutionEnvironment.sandboxed(surrenderOnly))
        }
        assertTrue("KOTL-XMM-101" in (e101.message ?: ""), "Expected KOTL-XMM-101, got: ${e101.message}")
        val explicitSurrenderCode = """
            class Packet(val n: Int)
            var queueHead: Packet? = null
            fun enqueue(p: Packet): Int {
                queueHead = surrender(p)
                return queueHead?.n ?: 0
            }
            val packet = Packet(11)
            val result = enqueue(surrender(packet))
        """.trimIndent()
        assertEquals(11, evalInt(explicitSurrenderCode, ExecutionEnvironment.sandboxed(surrenderOnly)))

        // KOTL-XMM-102: temporary allocation inside loop without reclaim
        val missingReclaimCode = """
            class Packet(val n: Int)
            var acc = 0
            var k = 0
            while (k < 3) {
                val tmp = Packet(k)
                acc += tmp.n
                k++
            }
            val result = acc
        """.trimIndent()
        assertEquals(3, evalInt(missingReclaimCode, ExecutionEnvironment.sandboxed(defaultPolicy)))
        val e102 = assertFailsWith<SemanticException> {
            evalInt(missingReclaimCode, ExecutionEnvironment.sandboxed(reclaimOnly))
        }
        assertTrue("KOTL-XMM-102" in (e102.message ?: ""), "Expected KOTL-XMM-102, got: ${e102.message}")
        val explicitReclaimCode = """
            class Packet(val n: Int)
            var acc = 0
            var k = 0
            while (k < 3) {
                acc += reclaim {
                    val tmp = Packet(k)
                    tmp.n
                }
                k++
            }
            val result = acc
        """.trimIndent()
        assertEquals(3, evalInt(explicitReclaimCode, ExecutionEnvironment.sandboxed(reclaimOnly)))

        // KOTL-XMM-103: shared/parameter object passed to non-retaining helper without borrow
        val missingBorrowCode = """
            class Buffer(val v: Int)
            fun inspect(b: Buffer): Int = b.v * 2
            fun run(buffer: Buffer): Int = inspect(buffer)
            val result = run(Buffer(6))
        """.trimIndent()
        assertEquals(12, evalInt(missingBorrowCode, ExecutionEnvironment.sandboxed(defaultPolicy)))
        val e103 = assertFailsWith<SemanticException> {
            evalInt(missingBorrowCode, ExecutionEnvironment.sandboxed(borrowOnly))
        }
        assertTrue("KOTL-XMM-103" in (e103.message ?: ""), "Expected KOTL-XMM-103, got: ${e103.message}")
        val explicitBorrowCode = """
            class Buffer(val v: Int)
            fun inspect(b: Buffer): Int = b.v * 2
            fun run(buffer: Buffer): Int = borrow(buffer) { inspect(it) }
            val result = run(Buffer(6))
        """.trimIndent()
        assertEquals(12, evalInt(explicitBorrowCode, ExecutionEnvironment.sandboxed(borrowOnly)))
    }

    @Test
    fun memoryEffectInferenceTracksReadWriteRetainedConsumedAndReturnAliasesIndependently() {
        val mod = listOf(
            ModuleUnit(
                moduleId = "lib",
                sources = listOf(
                    SourceUnit(
                        "lib/Packets.kt",
                        """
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
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val view = KotlFrontendV1.checkModules(mod, ExecutionEnvironment.sandboxed())
        val checksumEff = view.memoryEffects["lib.checksum(lib.Packet)"]!!
        assertEquals(MemoryAccessKind.READ, checksumEff.parameters["data"]?.access)
        assertEquals(false, checksumEff.parameters["data"]?.retained)
        assertEquals(false, checksumEff.parameters["data"]?.consumed)

        val normalizeEff = view.memoryEffects["lib.normalize(lib.Packet)"]!!
        assertEquals(MemoryAccessKind.WRITE, normalizeEff.parameters["packet"]?.access)
        assertEquals(false, normalizeEff.parameters["packet"]?.retained)
        assertEquals(false, normalizeEff.parameters["packet"]?.consumed)

        // Retained reference MUST NOT automatically be classified as consumed!
        val retainEff = view.memoryEffects["lib.retainOnly(lib.Packet)"]!!
        assertEquals(true, retainEff.parameters["packet"]?.retained)
        assertEquals(false, retainEff.parameters["packet"]?.consumed)

        val consumeEff = view.memoryEffects["lib.consumePacket(lib.Packet)"]!!
        assertEquals(true, consumeEff.parameters["packet"]?.consumed)

        val aliasEff = view.memoryEffects["lib.payloadOf(lib.Packet)"]!!
        assertEquals(listOf("packet.payload"), aliasEff.returnAliases)
        assertTrue("memory.surrender" in view.requirements.features)
    }

    @Test
    fun explicitnessAppliesToApplicationByDefaultAndDependenciesRemainSafetyChecked() {
        val depModule = ModuleUnit(
            moduleId = "dep",
            sources = listOf(
                SourceUnit(
                    "dep/Helper.kt",
                    """
                    package dep
                    class Item(val x: Int)
                    fun sumItems(n: Int): Int {
                        var total = 0
                        var i = 0
                        while (i < n) {
                            val it = Item(i)
                            total += it.x
                            i++
                        }
                        return total
                    }
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val appModule = ModuleUnit(
            moduleId = "app",
            dependencies = listOf("dep"),
            sources = listOf(
                SourceUnit(
                    "app/Main.kt",
                    """
                    package app
                    import dep.sumItems
                    fun run(): Int = sumItems(4)
                    """.trimIndent() + "\n",
                ),
            ),
        )

        val appOnlyReclaim = SandboxPolicy.defaults().narrow {
            memory {
                requireExplicitReclaim = true
                applyToDependencies = false
            }
        }
        val withDepsReclaim = SandboxPolicy.defaults().narrow {
            memory {
                requireExplicitReclaim = true
                applyToDependencies = true
            }
        }

        // Default (`applyToDependencies = false`): dependency does not trigger KOTL-XMM-102
        val view = KotlFrontendV1.checkModules(listOf(depModule, appModule), ExecutionEnvironment.sandboxed(appOnlyReclaim))
        assertEquals(2, view.modules.size)

        // When `applyToDependencies = true`: dependency triggers KOTL-XMM-102
        val errDep = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(listOf(depModule, appModule), ExecutionEnvironment.sandboxed(withDepsReclaim))
        }
        assertTrue("KOTL-XMM-102" in (errDep.message ?: ""), "Expected KOTL-XMM-102, got: ${errDep.message}")

        // Mandatory safety checks STILL apply to dependencies even when `applyToDependencies = false`!
        val unsafeDep = ModuleUnit(
            moduleId = "dep",
            sources = listOf(
                SourceUnit(
                    "dep/Unsafe.kt",
                    """
                    package dep
                    class Box(val v: Int)
                    var leaked: Box? = null
                    fun bad() {
                        reclaim {
                            leaked = Box(1)
                        }
                    }
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val unsafeAppModule = ModuleUnit(
            moduleId = "app",
            dependencies = listOf("dep"),
            sources = listOf(
                SourceUnit(
                    "app/Main.kt",
                    """
                    package app
                    import dep.bad
                    fun run() { bad() }
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val unsafeErr = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(listOf(unsafeDep, unsafeAppModule), ExecutionEnvironment.sandboxed(appOnlyReclaim))
        }
        assertTrue("KOTL-XMM-201" in (unsafeErr.message ?: ""), "Expected KOTL-XMM-201, got: ${unsafeErr.message}")

        // M2: An unrelated sibling library listed alongside app must not mask `appModule` as application,
        // and passing modules in reverse order still classifies the root consumer module as application.
        val appWithLoopAlloc = ModuleUnit(
            moduleId = "app",
            dependencies = listOf("dep"),
            sources = listOf(
                SourceUnit(
                    "app/Loop.kt",
                    """
                    package app
                    import dep.Item
                    fun makeLoop(): Int {
                        var total = 0
                        var i = 0
                        while (i < 3) {
                            val item = Item(i)
                            total += item.x
                            i++
                        }
                        return total
                    }
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val zUnusedLib = ModuleUnit(
            moduleId = "zUnusedLib",
            sources = listOf(
                SourceUnit(
                    "z/Unused.kt",
                    """
                    package z
                    fun noop(): Int = 1
                    """.trimIndent() + "\n",
                ),
            ),
        )
        val reversedErr = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(listOf(appWithLoopAlloc, depModule), ExecutionEnvironment.sandboxed(appOnlyReclaim))
        }
        assertTrue("KOTL-XMM-102" in (reversedErr.message ?: ""), "Expected KOTL-XMM-102 on reversed module list, got: ${reversedErr.message}")

        val siblingErr = assertFailsWith<SemanticException> {
            KotlFrontendV1.checkModules(listOf(depModule, zUnusedLib, appWithLoopAlloc), ExecutionEnvironment.sandboxed(appOnlyReclaim))
        }
        assertTrue("KOTL-XMM-102" in (siblingErr.message ?: ""), "Expected KOTL-XMM-102 with sibling unused lib, got: ${siblingErr.message}")
    }

    @Test
    fun borrowDeclDepthRejectsEscapeInsideReclaimAndAllowsLocalBorrowVar() {
        // C8: Escaping borrow into an outer variable declared inside the same reclaim scope MUST fail (KOTL-XMM-202)
        val reclaimBorrowEscape = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                reclaim {
                    val p = Packet(4)
                    var esc: Packet? = null
                    borrow(p) {
                        esc = it
                    }
                }
                val result = 0
                """.trimIndent(),
            )
        }
        assertTrue(
            "KOTL-XMM-202" in (reclaimBorrowEscape.message ?: ""),
            "Expected KOTL-XMM-202, got: ${reclaimBorrowEscape.message}",
        )

        // C8: Assigning borrowed parameter into a local variable declared INSIDE the borrow scope MUST succeed!
        val localBorrowVarOk = evalInt(
            """
            class Packet(val size: Int)
            val p = Packet(4)
            val result = borrow(p) { b ->
                var tmp: Packet? = null
                tmp = b
                tmp?.size ?: 0
            }
            """.trimIndent(),
        )
        assertEquals(4, localBorrowVarOk)

        val localBorrowInReclaimOk = evalInt(
            """
            class Packet(val size: Int)
            val result = reclaim {
                val p = Packet(9)
                borrow(p) { b ->
                    var tmp: Packet? = null
                    tmp = b
                    tmp?.size ?: 0
                }
            }
            """.trimIndent(),
        )
        assertEquals(9, localBorrowInReclaimOk)
    }

    @Test
    fun wrapperConstructorsAndInfixCallsPropagateProvenanceAndAliases() {
        // C9: Box(it), Pair(it, 0), and `it to 0` cannot smuggle borrowed references out of borrow { }
        val borrowBox = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                class Box(val a: Packet)
                val p = Packet(7)
                val leaked = borrow(p) { Box(it) }
                val result = leaked.a.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-202" in (borrowBox.message ?: ""), "Expected KOTL-XMM-202, got: ${borrowBox.message}")

        val borrowPair = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                val p = Packet(7)
                val leaked = borrow(p) { Pair(it, 0) }
                val result = leaked.first.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-202" in (borrowPair.message ?: ""), "Expected KOTL-XMM-202, got: ${borrowPair.message}")

        val borrowInfixTo = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                val p = Packet(7)
                val leaked = borrow(p) { it to 0 }
                val result = leaked.first.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-202" in (borrowInfixTo.message ?: ""), "Expected KOTL-XMM-202, got: ${borrowInfixTo.message}")

        // C9: Box(p), Pair(p, 0), and `p to 0` cannot smuggle reclaim-local bindings out of reclaim { }
        val reclaimBox = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                class Box(val a: Packet)
                val leaked = reclaim {
                    val p = Packet(7)
                    Box(p)
                }
                val result = leaked.a.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (reclaimBox.message ?: ""), "Expected KOTL-XMM-201, got: ${reclaimBox.message}")

        val reclaimPair = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                val leaked = reclaim {
                    val p = Packet(7)
                    Pair(p, 0)
                }
                val result = leaked.first.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (reclaimPair.message ?: ""), "Expected KOTL-XMM-201, got: ${reclaimPair.message}")

        val reclaimInfixTo = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                val leaked = reclaim {
                    val p = Packet(7)
                    p to 0
                }
                val result = leaked.first.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (reclaimInfixTo.message ?: ""), "Expected KOTL-XMM-201, got: ${reclaimInfixTo.message}")

        // C9: Live wrapper `val b = Box(p)` aliases `p` so surrendering `p` while `b` is still live MUST fail (KOTL-XMM-207)
        val liveWrapperAlias = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                class Box(val a: Packet)
                fun consume(p: Packet): Int = p.size
                val p = Packet(7)
                val b = Box(p)
                val x = consume(surrender(p))
                val result = x + b.a.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-207" in (liveWrapperAlias.message ?: ""), "Expected KOTL-XMM-207, got: ${liveWrapperAlias.message}")
    }

    @Test
    fun controlFlowPathTerminationLoopBreakAndBackEdgeLiveness() {
        // H1: Surrendering before `break` in a loop leaves `p` maybe-surrendered after loop (KOTL-XMM-206)
        val loopBreakSurrender = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                fun consume(p: Packet): Int = p.size
                var p = Packet(4)
                val flag = true
                var i = 0
                while (i < 2) {
                    if (flag) {
                        consume(surrender(p))
                        break
                    }
                    p = Packet(4)
                    i++
                }
                val result = p.size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-206" in (loopBreakSurrender.message ?: ""), "Expected KOTL-XMM-206, got: ${loopBreakSurrender.message}")

        // H1: Outer alias read earlier in loop body stays live across the back-edge -> reject surrender (KOTL-XMM-207)
        val loopBackEdgeAlias = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Payload(val n: Int)
                class Packet(val payload: Payload)
                fun consume(p: Packet): Int = p.payload.n
                var p = Packet(Payload(5))
                val alias = p.payload
                var acc = 0
                var i = 0
                while (i < 2) {
                    acc += alias.n
                    consume(surrender(p))
                    p = Packet(Payload(6))
                    i++
                }
                val result = acc
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-207" in (loopBackEdgeAlias.message ?: ""), "Expected KOTL-XMM-207, got: ${loopBackEdgeAlias.message}")

        // H1: Early return in `if` branch terminates that path, so post-if continuation still owns `p`!
        val earlyReturnBranchOk = evalInt(
            """
            class Packet(val size: Int)
            fun transmit(p: Packet): Int = p.size
            fun sendOrRead(connected: Boolean): Int {
                val p = Packet(9)
                if (connected) {
                    transmit(surrender(p))
                    return 1
                }
                return p.size
            }
            val result = sendOrRead(true) + sendOrRead(false)
            """.trimIndent(),
        )
        assertEquals(10, earlyReturnBranchOk)
    }

    @Test
    fun nestedReclaimRejectsOuterClosureCaptureAndInfersMemberReceiverWrites() {
        // H2: Nested reclaim MUST NOT let an inner closure capture an outer reclaim-scoped binding (KOTL-XMM-201)
        val nestedCapture = assertFailsWith<SemanticException> {
            evalInt(
                """
                class Packet(val size: Int)
                val fn = reclaim<() -> Packet> {
                    val a = Packet(1)
                    reclaim<() -> Packet> {
                        { a }
                    }
                }
                val result = fn().size
                """.trimIndent(),
            )
        }
        assertTrue("KOTL-XMM-201" in (nestedCapture.message ?: ""), "Expected KOTL-XMM-201, got: ${nestedCapture.message}")

        // H2: Effect inference infers `writesReceiver` on member functions mutating `this` and propagates WRITE to callers
        val mod = listOf(
            ModuleUnit(
                moduleId = "fx",
                sources = listOf(
                    SourceUnit(
                        "fx/Mut.kt",
                        """
                        package fx
                        class Counter(var n: Int) {
                            fun bump() { n = n + 1 }
                            fun bumpTwice() { bump(); bump() }
                        }
                        fun touch(c: Counter) { c.bumpTwice() }
                        fun pick(flag: Boolean, a: Counter, b: Counter): Counter {
                            val chosen = if (flag) a else b
                            return chosen
                        }
                        """.trimIndent() + "\n",
                    ),
                ),
            ),
        )
        val view = KotlFrontendV1.checkModules(mod, ExecutionEnvironment.sandboxed())
        val touchEff = view.memoryEffects["fx.touch(fx.Counter)"]!!
        assertEquals(MemoryAccessKind.WRITE, touchEff.parameters["c"]?.access)
        val pickEff = view.memoryEffects["fx.pick(Boolean,fx.Counter,fx.Counter)"]!!
        assertEquals(listOf("a", "b"), pickEff.returnAliases)
    }
}
