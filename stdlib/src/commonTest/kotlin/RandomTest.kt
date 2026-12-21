import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.FloatValue
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.KotlFrontendV1
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.ModuleUnit
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.random.nextLong
import kotlin.random.nextUInt
import kotlin.random.nextULong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class RandomTest {

    private fun evalScript(code: String, allowAmbient: Boolean = false) =
        KotliteInterpreter(
            filename = "random-test.kts",
            code = code,
            executionEnvironment = if (allowAmbient) {
                ExecutionEnvironment.trusted(
                    policy = SandboxPolicy.trusted().narrow {
                        steps = 5_000_000L
                        hostWorkUnits = 5_000_000L
                    },
                ) {
                    install(AllStdLibModules())
                }
            } else {
                ExecutionEnvironment.sandboxed {
                    install(AllStdLibModules())
                }
            },
        ).eval()

    @Test
    fun seededIntAndLongBitExactParityWithKotlinStdlib() {
        val intSeeds = listOf(0, 1, -1, 42, Int.MIN_VALUE, Int.MAX_VALUE)
        for (seed in intSeeds) {
            val expected = buildString {
                val r = Random(seed)
                append(r.nextBits(0)).append(',')
                append(r.nextBits(1)).append(',')
                append(r.nextBits(7)).append(',')
                append(r.nextBits(32)).append(',')
                append(r.nextInt()).append(',')
                append(r.nextInt(16)).append(',')
                append(r.nextInt(100)).append(',')
                append(r.nextInt(-50, 50)).append(',')
                append(r.nextInt(Int.MIN_VALUE, Int.MAX_VALUE)).append(',')
                append(r.nextInt(10..20)).append(',')
                append(r.nextLong()).append(',')
                append(r.nextLong(64L)).append(',')
                append(r.nextLong(1L shl 32)).append(',')
                append(r.nextLong(1L shl 40)).append(',')
                append(r.nextLong(1_000_000_000_000L)).append(',')
                append(r.nextLong(-1000L, 1000L)).append(',')
                append(r.nextLong(100L..200L)).append(',')
                append(r.nextBoolean()).append(',')
                append(r.nextDouble()).append(',')
                append(r.nextDouble(10.0)).append(',')
                append(r.nextDouble(-2.5, 7.5)).append(',')
                append(r.nextFloat()).append(',')
                append(r.nextUInt()).append(',')
                append(r.nextUInt(250u)).append(',')
                append(r.nextUInt(10u, 90u)).append(',')
                append(r.nextULong()).append(',')
                append(r.nextULong(1000uL)).append(',')
                append(r.nextULong(50uL, 500uL))
            }
            val actual = (evalScript(
                """
                    val r = Random($seed)
                    val parts = listOf(
                        r.nextBits(0).toString(),
                        r.nextBits(1).toString(),
                        r.nextBits(7).toString(),
                        r.nextBits(32).toString(),
                        r.nextInt().toString(),
                        r.nextInt(16).toString(),
                        r.nextInt(100).toString(),
                        r.nextInt(-50, 50).toString(),
                        r.nextInt(Int.MIN_VALUE, Int.MAX_VALUE).toString(),
                        r.nextInt(10..20).toString(),
                        r.nextLong().toString(),
                        r.nextLong(64L).toString(),
                        r.nextLong(1L shl 32).toString(),
                        r.nextLong(1L shl 40).toString(),
                        r.nextLong(1_000_000_000_000L).toString(),
                        r.nextLong(-1000L, 1000L).toString(),
                        r.nextLong(100L..200L).toString(),
                        r.nextBoolean().toString(),
                        r.nextDouble().toString(),
                        r.nextDouble(10.0).toString(),
                        r.nextDouble(-2.5, 7.5).toString(),
                        r.nextFloat().toString(),
                        r.nextUInt().toString(),
                        r.nextUInt(250u).toString(),
                        r.nextUInt(10u, 90u).toString(),
                        r.nextULong().toString(),
                        r.nextULong(1000uL).toString(),
                        r.nextULong(50uL, 500uL).toString()
                    )
                    parts.joinToString(",")
                """.trimIndent(),
            ) as StringValue).value
            assertEquals(expected, actual, "Mismatch for Int seed=$seed")
        }

        val longSeeds = listOf(0L, -1L, 42L, 0x123456789ABCDEF0L, Long.MIN_VALUE, Long.MAX_VALUE)
        for (seed in longSeeds) {
            val r = Random(seed)
            val expected = "${r.nextInt()},${r.nextLong()},${r.nextUInt()},${r.nextULong()}"
            val seedExpr = if (seed == Long.MIN_VALUE) "Long.MIN_VALUE" else "${seed}L"
            val actual = (evalScript(
                """
                    val r = Random($seedExpr)
                    "${'$'}{r.nextInt()},${'$'}{r.nextLong()},${'$'}{r.nextUInt()},${'$'}{r.nextULong()}"
                """.trimIndent(),
            ) as StringValue).value
            assertEquals(expected, actual, "Mismatch for Long seed=$seed")
        }
    }

    @Test
    fun nextBytesAndNextUBytesChunkBoundaryParity() {
        val ref = Random(1337)
        val expectedLarge = ref.nextBytes(5000)
        val expectedSlice = ByteArray(10) { 7 }
        ref.nextBytes(expectedSlice, 2, 7)
        val expectedUBytes = ref.nextBytes(12)
        val expectedZero = ref.nextBytes(0)
        val expectedFullBuf = ByteArray(6)
        ref.nextBytes(expectedFullBuf)
        val expectedHalfBuf = ByteArray(6) { 9 }
        ref.nextBytes(expectedHalfBuf, 3)
        val expectedFullUBuf = ByteArray(5)
        ref.nextBytes(expectedFullUBuf)
        val expectedChecksum = expectedLarge.fold(0) { acc, b -> acc * 31 + b.toInt() }
        val expectedSliceStr = expectedSlice.joinToString(",") { it.toString() }
        val expectedUStr = expectedUBytes.joinToString(",") { it.toUByte().toString() }
        val expectedDefaultStr = expectedFullBuf.joinToString(",") + ";" +
            expectedHalfBuf.joinToString(",") + ";" +
            expectedFullUBuf.joinToString(",") { it.toUByte().toString() } + ";" + expectedZero.size

        val actual = (evalScript(
            """
                val r = Random(1337)
                val large = r.nextBytes(5000)
                var checksum = 0
                for (i in 0 until large.size) {
                    checksum = checksum * 31 + large[i].toInt()
                }
                val slice = ByteArray(10) { 7.toByte() }
                val same = r.nextBytes(slice, 2, 7)
                val ub = r.nextUBytes(12)
                val z = r.nextBytes(0)
                val fullBuf = ByteArray(6)
                r.nextBytes(fullBuf)
                val halfBuf = ByteArray(6) { 9.toByte() }
                r.nextBytes(halfBuf, 3)
                val fullUBuf = UByteArray(5)
                r.nextUBytes(fullUBuf)
                val sliceStr = (0 until same.size).map { same[it].toString() }.joinToString(",")
                val uStr = (0 until ub.size).map { ub[it].toString() }.joinToString(",")
                val d1 = (0 until fullBuf.size).map { fullBuf[it].toString() }.joinToString(",")
                val d2 = (0 until halfBuf.size).map { halfBuf[it].toString() }.joinToString(",")
                val d3 = (0 until fullUBuf.size).map { fullUBuf[it].toString() }.joinToString(",")
                val defStr = "${'$'}d1;${'$'}d2;${'$'}d3;${'$'}{z.size}"
                "${'$'}checksum|${'$'}sliceStr|${'$'}uStr|${'$'}defStr"
            """.trimIndent(),
        ) as StringValue).value
        assertEquals("$expectedChecksum|$expectedSliceStr|$expectedUStr|$expectedDefaultStr", actual)
    }

    @Test
    fun deterministicCollectionRangeStringAndArrayHelpers() {
        val ref = Random(99)
        val expList = listOf("a", "b", "c", "d").random(ref)
        val expSet = setOf(10, 20, 30).random(ref)
        val expMut = mutableListOf(1, 2, 3, 4, 5).also { it.shuffle(ref) }
        val expShuffled = listOf(10, 20, 30, 40).shuffled(ref)
        val expRangeShuffled = (1..6).shuffled(ref)
        val expUpcastShuffled = (1..6).shuffled(ref)
        val expIntRange = (5..15).random(ref)
        val expLongRange = (100L..200L).random(ref)
        val expStr = "kotl-random".random(ref)
        val expIntArr = intArrayOf(7, 8, 9, 10).random(ref)
        val expArrShuffle = intArrayOf(1, 2, 3, 4).also { arr ->
            for (i in arr.lastIndex downTo 1) {
                val j = ref.nextInt(i + 1)
                val t = arr[i]; arr[i] = arr[j]; arr[j] = t
            }
        }

        val actual = (evalScript(
            """
                val r = Random(99)
                val vList = listOf("a", "b", "c", "d").random(r)
                val vSet = setOf(10, 20, 30).random(r)
                val mut = mutableListOf(1, 2, 3, 4, 5)
                mut.shuffle(r)
                val sh = listOf(10, 20, 30, 40).shuffled(r)
                val rsh = (1..6).shuffled(r)
                val upcastIter: Iterable<Int> = 1..6
                val ush = upcastIter.shuffled(r)
                val ushSum = ush.sum()
                val vIr = (5..15).random(r)
                val vLr = (100L..200L).random(r)
                val vStr = "kotl-random".random(r)
                val vIa = intArrayOf(7, 8, 9, 10).random(r)
                val ia = intArrayOf(1, 2, 3, 4)
                ia.shuffle(r)
                val emptyNulls = (listOf<Int>().randomOrNull(r) == null) &&
                    ((5..1).randomOrNull(r) == null) &&
                    ("".randomOrNull(r) == null) &&
                    (IntArray(0).randomOrNull(r) == null)
                val mutStr = mut.joinToString(", ", "[", "]")
                val shStr = sh.joinToString(", ", "[", "]")
                val rshStr = rsh.joinToString(", ", "[", "]")
                val ushStr = ush.joinToString(", ", "[", "]")
                "${'$'}vList|${'$'}vSet|${'$'}mutStr|${'$'}shStr|${'$'}rshStr|${'$'}ushStr|${'$'}ushSum|${'$'}vIr|${'$'}vLr|${'$'}vStr|${'$'}vIa|${'$'}{ia.contentToString()}|${'$'}emptyNulls"
            """.trimIndent(),
        ) as StringValue).value

        assertEquals(
            "$expList|$expSet|$expMut|$expShuffled|$expRangeShuffled|$expUpcastShuffled|21|$expIntRange|$expLongRange|$expStr|$expIntArr|${expArrShuffle.contentToString()}|true",
            actual,
        )
    }

    @Test
    fun importKotlinRandomWorksInModuleCompiler() {
        val env = ExecutionEnvironment.sandboxed {
            install(AllStdLibModules())
        }
        val interp = KotlFrontendV1.createModuleInterpreter(
            modules = listOf(
                ModuleUnit(
                    moduleId = "app",
                    sources = listOf(
                        SourceUnit(
                            path = "Main.kt",
                            code = """
                                package demo
                                import kotlin.random.Random
                                import kotlin.random.Random as Rng

                                fun roll(): Int {
                                    val a = Random(7).nextInt(1, 7)
                                    val b = Rng(7).nextInt(1, 7)
                                    return a * 10 + b
                                }
                            """.trimIndent(),
                        ),
                    ),
                ),
            ),
            entryExpression = "demo.roll()",
            environment = env,
        )
        val expectedDie = Random(7).nextInt(1, 7)
        assertEquals(expectedDie * 10 + expectedDie, (interp.eval() as IntValue).value)
    }

    @Test
    fun invalidBoundsAndEmptyReceiversThrowExpectedExceptions() {
        assertFails { evalScript("Random(1).nextInt(0)") }
        assertFails { evalScript("Random(1).nextInt(5, 5)") }
        assertFails { evalScript("Random(1).nextLong(0L)") }
        assertFails { evalScript("Random(1).nextLong(10L, 5L)") }
        assertFails { evalScript("Random(1).nextUInt(0u)") }
        assertFails { evalScript("Random(1).nextULong(0uL)") }
        assertFails { evalScript("Random(1).nextDouble(0.0)") }
        assertFails { evalScript("Random(1).nextBytes(-1)") }
        assertFails { evalScript("Random(1).nextBytes(ByteArray(4), 3, 2)") }
        assertFails { evalScript("Random(1).nextBytes(ByteArray(4), 0, 5)") }
        assertFails { evalScript("listOf<Int>().random(Random(1))") }
        assertFails { evalScript("(5..1).random(Random(1))") }
        assertFails { evalScript("\"\".random(Random(1))") }
        assertFails { evalScript("IntArray(0).random(Random(1))") }
    }

    @Test
    fun ambientCompanionWorksWhenAllowed() {
        val ok = (evalScript(
            """
                val a = Random.nextInt(1, 100)
                val b = Random.Default.nextDouble(0.0, 1.0)
                val c = Random.nextBytes(8)
                val d = Random.nextBoolean()
                val defaultEq = (Random.Default == Random.Default) && (Random(1) != Random(1))
                (a in 1 until 100) && (b >= 0.0 && b < 1.0) && (c.size == 8) && (d || !d) && defaultEq
            """.trimIndent(),
            allowAmbient = true,
        ) as BooleanValue).value
        assertTrue(ok)
    }
}
