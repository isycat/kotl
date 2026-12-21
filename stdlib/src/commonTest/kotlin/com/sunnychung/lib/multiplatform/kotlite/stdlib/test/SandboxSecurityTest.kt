package com.sunnychung.lib.multiplatform.kotlite.stdlib.test

import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Negative and containment tests verifying Phase 1C stdlib metering, allocation precharging,
 * output capping, regex/random denial, and host-reentry budgeting across JVM, Wasm/d8, and Native.
 */
class SandboxSecurityTest {

    private fun sandboxedStdlib(
        configurePolicy: SandboxPolicy.Builder.() -> Unit = {},
        outputSink: (String) -> Unit = {},
        classFilter: (String) -> Boolean = { true },
    ): ExecutionEnvironment = ExecutionEnvironment.sandboxed(
        policy = SandboxPolicy.defaults().narrow(configurePolicy),
        classFilter = classFilter,
    ) {
        install(AllStdLibModules(outputToConsoleFunction = outputSink))
    }

    @Test
    fun hugeAllocationsFailBeforeHostAllocation() {
        val env = sandboxedStdlib({
            allocationBytes = 64L * 1024L
            maxCollectionLength = 10_000
        })

        for (snippet in listOf(
            "List(1_000_000_000) { it }",
            "MutableList(1_000_000_000) { it }",
            "byteArrayOf(1.toByte()).copyOf(1_000_000_000)",
            "\"abcd\".repeat(1_000_000_000)",
            "\"abcd\".padStart(1_000_000_000, 'x')",
            "\"abcd\".padEnd(1_000_000_000, 'x')",
        )) {
            val err = assertFailsWith<ExecutionLimitException>("expected precharge failure for: $snippet") {
                KotliteInterpreter("oom.kts", snippet, env).eval()
            }
            assertTrue(
                err.kind == LimitKind.ALLOCATION_BYTES || err.kind == LimitKind.COLLECTION_LENGTH,
                "unexpected limit kind ${err.kind} for $snippet",
            )
        }
    }

    @Test
    fun repeatedCopiesAndGrowthFailUnderAllocationBudget() {
        val env = sandboxedStdlib({
            allocationBytes = 32L * 1024L
            steps = 500_000L
            hostWorkUnits = 500_000L
        })

        // List doubling via +=
        val listErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter(
                "grow-list.kts",
                "val xs = mutableListOf(1, 2, 3, 4)\nvar i = 0\nwhile (i < 20) { xs += xs.toList(); i++ }",
                env,
            ).eval()
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, listErr.kind)

        // String.replace amplification
        val replaceErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter(
                "grow-replace.kts",
                "var s = \"aaaa\"\nvar i = 0\nwhile (i < 10) { s = s.replace(\"a\", \"aaaaaaaa\"); i++ }",
                env,
            ).eval()
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, replaceErr.kind)

        // Unbounded Sequence.toList()
        val seqErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("seq-list.kts", "generateSequence(1) { it + 1 }.toList()", env).eval()
        }
        assertTrue(seqErr.kind == LimitKind.ALLOCATION_BYTES || seqErr.kind == LimitKind.HOST_WORK || seqErr.kind == LimitKind.STEPS)
    }

    @Test
    fun emptyLoopsAndCallbackFreeInfiniteTerminalsStopCleanly() {
        val env = sandboxedStdlib({
            steps = 2_000L
            hostWorkUnits = 2_000L
        })

        // Empty for-loop over built-in IntRange (previously 0 steps!)
        assertEquals(
            LimitKind.STEPS,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("for.kts", "for (i in 1..2_000_000_000) {}", env).eval()
            }.kind,
        )

        // Empty repeat loop (previously 0 steps!)
        val repeatErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("repeat.kts", "repeat(2_000_000_000) {}", env).eval()
        }
        assertTrue(repeatErr.kind == LimitKind.HOST_WORK || repeatErr.kind == LimitKind.STEPS)

        // Callback-free infinite Sequence terminal over LongRange
        assertEquals(
            LimitKind.HOST_WORK,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("seq-count.kts", "(1L..9_000_000_000_000L).asSequence().count()", env).eval()
            }.kind,
        )

        // Sequence emitting nothing while consuming infinite upstream
        val filterErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("seq-filter.kts", "generateSequence { 1 }.filter { false }.take(1).firstOrNull()", env).eval()
        }
        assertTrue(filterErr.kind == LimitKind.HOST_WORK || filterErr.kind == LimitKind.STEPS)

        // Huge PrimitiveIterable range operations (previously OOMed via double ArrayList copy!)
        assertEquals(
            1,
            (KotliteInterpreter("range-first.kts", "(1..1_000_000_000).first()", env).eval() as IntValue).value,
        )
        assertEquals(
            LimitKind.HOST_WORK,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("range-sum.kts", "(1..1_000_000_000).sum()", env).eval()
            }.kind,
        )
    }

    @Test
    fun hostSortingAndFormattingShareInvocationBudget() {
        val env = sandboxedStdlib({
            steps = 1_500L
            hostWorkUnits = 1_500L
        })

        // Expensive user compareTo invoked from host sorted()
        val sortCode = """
            class Heavy(val v: Int) : Comparable<Heavy> {
                override fun compareTo(other: Heavy): Int {
                    var i = 0
                    while (i < 500) { i++ }
                    return v - other.v
                }
            }
            listOf(Heavy(4), Heavy(1), Heavy(3), Heavy(2)).sorted()
        """.trimIndent()
        val sortErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("sort.kts", sortCode, env).eval()
        }
        assertTrue(sortErr.kind == LimitKind.STEPS || sortErr.kind == LimitKind.HOST_WORK)

        // Expensive user toString() invoked from host println()
        val printCode = """
            class Loud {
                override fun toString(): String {
                    while (true) {}
                    return "x"
                }
            }
            println(Loud())
        """.trimIndent()
        assertEquals(
            LimitKind.STEPS,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("print.kts", printCode, env).eval()
            }.kind,
        )
    }

    @Test
    fun ioOutputBytesAreCappedBeforeEmitting() {
        val emitted = StringBuilder()
        val env = sandboxedStdlib(
            configurePolicy = { outputBytes = 32L },
            outputSink = { emitted.append(it) },
        )
        val err = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("io.kts", "repeat(20) { println(\"0123456789\") }", env).eval()
        }
        assertEquals(LimitKind.OUTPUT_BYTES, err.kind)
        assertTrue(emitted.length <= 32, "emitted bytes (${emitted.length}) must never exceed output cap (32)")
    }

    @Test
    fun regexAndAmbientRandomAreDeniedInDefaultSandboxAndFilteredClassesDropSignatures() {
        val env = sandboxedStdlib()
        assertTrue(env.deniedBindingIds.any { it.startsWith("stdlib.regex") })
        assertTrue(env.deniedBindingIds.any { it.contains("random") })

        assertFailsWith<SemanticException> {
            KotliteInterpreter("rx1.kts", "\"abc\".toRegex()", env)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("rx2.kts", "Regex(\"a+\")", env)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("rnd.kts", "listOf(1, 2, 3).random()", env)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("rnd-def.kts", "Random.Default.nextInt()", env)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("rnd-comp.kts", "Random.nextInt()", env)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("rnd-comp-bytes.kts", "Random.nextBytes(8)", env)
        }

        // Seeded deterministic Random(seed) uses zero ambient entropy and is ALLOWED by default in sandboxed mode.
        val seededResult = KotliteInterpreter(
            "rnd-seeded.kts",
            """
                val rng = Random(42)
                val a = rng.nextInt(100)
                val b = listOf(10, 20, 30, 40).random(rng)
                val xs = mutableListOf(1, 2, 3, 4)
                xs.shuffle(rng)
                val ys = (1..5).shuffled(rng)
                val bytes = rng.nextBytes(16)
                a + b + xs.size + ys.size + bytes.size
            """.trimIndent(),
            env,
        ).eval() as IntValue
        val refRng = kotlin.random.Random(42)
        val expectedA = refRng.nextInt(100)
        val expectedB = listOf(10, 20, 30, 40).random(refRng)
        assertEquals(expectedA + expectedB + 4 + 5 + 16, seededResult.value)

        // Ambient Random works when explicitly enabled by policy.
        val ambientEnv = ExecutionEnvironment.trusted(
            policy = SandboxPolicy.trusted().narrow {
                steps = 1_000_000L
                hostWorkUnits = 1_000_000L
            },
        ) {
            install(AllStdLibModules())
        }
        val ambientVal = KotliteInterpreter(
            "rnd-ambient-ok.kts",
            """
                val x = Random.nextInt(1000)
                val y = Random.Default.nextInt(1000)
                x in 0 until 1000 && y in 0 until 1000
            """.trimIndent(),
            ambientEnv,
        ).eval() as BooleanValue
        assertEquals(true, ambientVal.value)

        // Precharged bulk Random operations fail BEFORE host allocation.
        assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("rnd-oom-bytes.kts", "Random(1).nextBytes(10_000_000)", env).eval()
        }
        assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("rnd-oom-ubytes.kts", "Random(1).nextUBytes(10_000_000)", env).eval()
        }
        assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("rnd-oom-shuffled.kts", "(1..10_000_000).shuffled(Random(1))", env).eval()
        }

        // Defense-in-depth: even if host code injects RandomValue(Random.Default) without setting isAmbient=true,
        // drawing from it inside a sandbox with allowAmbientRandom=false is still denied at runtime.
        val injectedAmbientEnv = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules())
            registerGlobalProperty(
                com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty(
                    position = com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition("Host", 1, 1),
                    declaredName = "hostAmbientRng",
                    type = "Random",
                    isMutable = false,
                    getter = { interp ->
                        com.sunnychung.lib.multiplatform.kotlite.stdlib.RandomValue(
                            kotlin.random.Random.Default,
                            interp.symbolTable(),
                        )
                    },
                ),
            )
        }
        assertEquals(
            LimitKind.POLICY_DENIED,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("rnd-injected-ambient.kts", "hostAmbientRng.nextInt()", injectedAmbientEnv).eval()
            }.kind,
        )

        // Filtering out `Random` via classFilter also strips `Random.Companion.*` signatures cleanly.
        val noRandomEnv = ExecutionEnvironment.trusted(
            policy = SandboxPolicy.trusted().narrow {
                steps = 500_000L
                hostWorkUnits = 500_000L
            },
            classFilter = { it != "Random" },
        ) {
            install(AllStdLibModules())
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("no-rnd-comp.kts", "Random.nextInt()", noRandomEnv)
        }
        assertEquals(
            3,
            (KotliteInterpreter("no-rnd-ok.kts", "1 + 2", noRandomEnv).eval() as IntValue).value,
        )

        // Excluding MutableList via classFilter automatically strips all stdlib signatures returning/taking MutableList.
        val noMutList = sandboxedStdlib(classFilter = { it != "MutableList" })
        assertFailsWith<SemanticException> {
            KotliteInterpreter("ml1.kts", "mutableListOf(1, 2, 3)", noMutList)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("ml2.kts", "buildList<Int> { add(1) }", noMutList)
        }
        // Unrelated immutable List operations continue working cleanly.
        assertEquals(
            6,
            (KotliteInterpreter("list-ok.kts", "listOf(1, 2, 3).sum()", noMutList).eval() as IntValue).value,
        )
    }

    @Test
    fun recursiveLazyInitializationFailsCleanlyWithoutStackOverflow() {
        val env = sandboxedStdlib()
        val code = """
            var holder: Lazy<Int>? = null
            val item: Lazy<Int> = lazy { holder!!.value + 1 }
            holder = item
            item.value
        """.trimIndent()
        val err = assertFailsWith<EvaluateRuntimeException> {
            KotliteInterpreter("lazy-cycle.kts", code, env).eval()
        }
        assertTrue(err.message?.contains("Recursive lazy initialization") == true)
    }

    @Test
    fun inPlaceGrowthIsLinearAndGetOrPutRespectsCollectionCaps() {
        // Inserting 2,500 items into a MutableList / MutableMap must NOT exhaust the default 16 MB quota (no O(N^2) charge).
        val defaultEnv = sandboxedStdlib({ steps = 500_000L; hostWorkUnits = 500_000L })
        val ok = KotliteInterpreter(
            "linear-grow.kts",
            """
                val xs = mutableListOf<Int>()
                val m = mutableMapOf<Int, Int>()
                var i = 0
                while (i < 2500) {
                    xs.add(i)
                    m.getOrPut(i) { i * 2 }
                    i++
                }
                xs.size + m.size
            """.trimIndent(),
            defaultEnv,
        ).eval() as IntValue
        assertEquals(5000, ok.value)

        // Tight maxCollectionLength must stop MutableMap.getOrPut immediately.
        val tightEnv = sandboxedStdlib({ maxCollectionLength = 20 })
        val err = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter(
                "getorput-cap.kts",
                """
                    val m = mutableMapOf<Int, Int>()
                    var i = 0
                    while (i < 100) {
                        m.getOrPut(i) { i }
                        i++
                    }
                """.trimIndent(),
                tightEnv,
            ).eval()
        }
        assertEquals(LimitKind.COLLECTION_LENGTH, err.kind)
    }

    @Test
    fun byteArrayAsListMapKeysValuesAndJoinToStringArePrechargedAndMetered() {
        val tightAlloc = sandboxedStdlib({ allocationBytes = 4_096L; maxCollectionLength = 2_000 })

        // Iterable.joinToString with huge separator must abort before host allocation.
        assertEquals(
            LimitKind.ALLOCATION_BYTES,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("join.kts", "(1..500).joinToString(separator = \"x\".repeat(1000))", tightAlloc).eval()
            }.kind,
        )

        // ByteArray.asList() eagerly boxes bytes: must respect allocationBytes in a loop.
        assertEquals(
            LimitKind.ALLOCATION_BYTES,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("aslist.kts", "val b = \"a\".repeat(200).encodeToByteArray()\nrepeat(50) { b.asList() }", tightAlloc).eval()
            }.kind,
        )

        // Map.keys / Map.values copy into lists: must charge allocation in a loop.
        assertEquals(
            LimitKind.ALLOCATION_BYTES,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("mapkeys.kts", "val m = mapOf(1 to 1, 2 to 2, 3 to 3, 4 to 4)\nrepeat(100) { m.keys; m.values }", tightAlloc).eval()
            }.kind,
        )
    }

    @Test
    fun sequenceAndComparatorRespectMaxCollectionLength() {
        val tightLen = sandboxedStdlib({ maxCollectionLength = 15 })
        assertEquals(
            LimitKind.COLLECTION_LENGTH,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("seq-len.kts", "(1..100).asSequence().toList()", tightLen).eval()
            }.kind,
        )
        assertEquals(
            LimitKind.COLLECTION_LENGTH,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("cmp-len.kts", "(1..100).sortedWith(naturalOrder())", tightLen).eval()
            }.kind,
        )
        // Range materialization and windowed must precharge before allocating.
        assertEquals(
            LimitKind.COLLECTION_LENGTH,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("range-len.kts", "(1..1000).toList()", tightLen).eval()
            }.kind,
        )
        assertEquals(
            LimitKind.ALLOCATION_BYTES,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter(
                    "win.kts",
                    "List(50) { it }.windowed(40, 1, true) { it }",
                    sandboxedStdlib({ allocationBytes = 4_096L }),
                ).eval()
            }.kind,
        )
    }

    @Test
    fun stringIndexOfAndMapContainsValueAreMeteredAgainstCpuDos() {
        val tightWork = sandboxedStdlib({ hostWorkUnits = 2_000L; steps = 500_000L })

        // Pathological O(N*M) String.indexOf must abort on HOST_WORK.
        assertEquals(
            LimitKind.HOST_WORK,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("idx.kts", "\"a\".repeat(400).indexOf(\"a\".repeat(100) + \"b\")", tightWork).eval()
            }.kind,
        )

        // Repeated Map.containsValue on an unwrapped Map must charge hostWorkUnits.
        assertEquals(
            LimitKind.HOST_WORK,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter(
                    "mapval.kts",
                    """
                        val m = mutableMapOf<Int, Int>()
                        for (i in 1..200) m[i] = i
                        repeat(50) { m.containsValue(-1) }
                    """.trimIndent(),
                    tightWork,
                ).eval()
            }.kind,
        )
    }

    @Test
    fun wrapperStackingOnListViewsSequenceAndComparatorIsBounded() {
        val env = sandboxedStdlib({ steps = 500_000L; hostWorkUnits = 500_000L; evaluatorDepth = 32 })

        // Flat views (asReversed / subList / orEmpty) must NOT stack or overflow even after 2000 iterations.
        val flatOk = KotliteInterpreter(
            "flat-views.kts",
            """
                var xs: List<Int>? = listOf(10, 20, 30)
                var i = 0
                while (i < 2000) {
                    xs = xs.orEmpty().asReversed().subList(0, 3)
                    i++
                }
                xs!![0]
            """.trimIndent(),
            env,
        ).eval() as IntValue
        assertEquals(10, flatOk.value)

        // Unbounded Sequence chain must abort cleanly on EVALUATOR_DEPTH before host stack overflow.
        assertEquals(
            LimitKind.EVALUATOR_DEPTH,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter(
                    "seq-stack.kts",
                    """
                        var s = sequenceOf(1, 2, 3)
                        var i = 0
                        while (i < 100) {
                            s = s.take(3)
                            i++
                        }
                        s.first()
                    """.trimIndent(),
                    env,
                ).eval()
            }.kind,
        )

        // Double-reversed comparator stays flat, while unbounded `then` chain hits EVALUATOR_DEPTH.
        val flatRevCmp = KotliteInterpreter(
            "cmp-rev.kts",
            """
                var c = naturalOrder<Int>()
                var i = 0
                while (i < 200) {
                    c = c.reversed()
                    i++
                }
                c.compare(1, 2)
            """.trimIndent(),
            env,
        ).eval() as IntValue
        assertTrue(flatRevCmp.value < 0)

        assertEquals(
            LimitKind.EVALUATOR_DEPTH,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter(
                    "cmp-chain.kts",
                    """
                        var c = naturalOrder<Int>()
                        var i = 0
                        while (i < 100) {
                            c = c.then(naturalOrder<Int>())
                            i++
                        }
                        c.compare(1, 2)
                    """.trimIndent(),
                    env,
                ).eval()
            }.kind,
        )
    }
}
