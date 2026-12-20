import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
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
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Phase 3A stdlib (`NumbersLibModule`) and Phase 3B (`ArrayLibModule`) conformance, counterexamples, and metering tests. */
class Phase3NumbersAndArraysTest {

    private fun stdlibEnv(policy: SandboxPolicy = SandboxPolicy.defaults()): ExecutionEnvironment =
        ExecutionEnvironment.sandboxed(policy = policy) {
            install(AllStdLibModules(outputToConsoleFunction = {}))
        }

    @Test
    fun numericCompanionConstantsConversionsAndDotBitwise() {
        val interp = interpreter("""
            val iMin = Int.MIN_VALUE
            val iMax = Int.MAX_VALUE
            val sMax = Short.MAX_VALUE.toInt()
            val uMax = UInt.MAX_VALUE
            val ulMax = ULong.MAX_VALUE
            val fNan = Float.NaN.isNaN()
            val fInf = Float.POSITIVE_INFINITY.isInfinite()
            val fFin = 1.5f.isFinite()
            val dInf = Double.NEGATIVE_INFINITY.isInfinite()
            val conv1 = 0x1234.toShort().toInt()
            val conv2 = (-1).toUInt()
            val conv3 = 255.toUByte().toULong()
            val dotShift = 1.shl(4)
            val invZero = 0.inv()
            val invUZero = 0u.inv()
            val chCode = 'A'.code
        """.trimIndent(), executionEnvironment = stdlibEnv())
        interp.eval()
        val st = interp.symbolTable()
        assertEquals(Int.MIN_VALUE, (st.findPropertyByDeclaredName("iMin") as IntValue).value)
        assertEquals(Int.MAX_VALUE, (st.findPropertyByDeclaredName("iMax") as IntValue).value)
        assertEquals(Short.MAX_VALUE.toInt(), (st.findPropertyByDeclaredName("sMax") as IntValue).value)
        assertEquals(UInt.MAX_VALUE, (st.findPropertyByDeclaredName("uMax") as UIntValue).value)
        assertEquals(ULong.MAX_VALUE, (st.findPropertyByDeclaredName("ulMax") as ULongValue).value)
        assertTrue((st.findPropertyByDeclaredName("fNan") as BooleanValue).value)
        assertTrue((st.findPropertyByDeclaredName("fInf") as BooleanValue).value)
        assertTrue((st.findPropertyByDeclaredName("fFin") as BooleanValue).value)
        assertTrue((st.findPropertyByDeclaredName("dInf") as BooleanValue).value)
        assertEquals(0x1234, (st.findPropertyByDeclaredName("conv1") as IntValue).value)
        assertEquals(UInt.MAX_VALUE, (st.findPropertyByDeclaredName("conv2") as UIntValue).value)
        assertEquals(255uL, (st.findPropertyByDeclaredName("conv3") as ULongValue).value)
        assertEquals(16, (st.findPropertyByDeclaredName("dotShift") as IntValue).value)
        assertEquals(-1, (st.findPropertyByDeclaredName("invZero") as IntValue).value)
        assertEquals(UInt.MAX_VALUE, (st.findPropertyByDeclaredName("invUZero") as UIntValue).value)
        assertEquals(65, (st.findPropertyByDeclaredName("chCode") as IntValue).value)
    }

    @Test
    fun primitiveArraysConstructorsOrderAliasingIdentityAndSequences() {
        val interp = interpreter("""
            val orderLog = mutableListOf<Int>()
            val a = IntArray(5) { i ->
                orderLog.add(i)
                (i + 1) * 10
            }
            val zeroed = IntArray(3)
            val alias = a
            val copy = a.copyOf()
            alias[2] = 999
            val sameRef = a === alias
            val eqAlias = a == alias
            val eqCopy = a == copy
            val copyUnchanged = copy[2]
            val aliasMutated = a[2]
            val sameContent = copy contentEquals intArrayOf(10, 20, 30, 40, 50)
            val str = zeroed.contentToString()
            val sliced = copy.sliceArray(1..3).contentToString()
            val filled = IntArray(4)
            filled.fill(7, 1, 3)
            val filledStr = filled.contentToString()

            // First firmware sensor slice pipeline on IntArray
            val samples = IntArray(16) { it * 100 }
            val threshold = 500
            val countAbove = samples.asSequence().filter { it > threshold }.take(8).count()
            val orderText = orderLog.joinToString(",")
        """.trimIndent(), executionEnvironment = stdlibEnv())
        interp.eval()
        val st = interp.symbolTable()
        assertEquals("0,1,2,3,4", (st.findPropertyByDeclaredName("orderText") as StringValue).value)
        assertTrue((st.findPropertyByDeclaredName("sameRef") as BooleanValue).value)
        assertTrue((st.findPropertyByDeclaredName("eqAlias") as BooleanValue).value)
        assertFalse((st.findPropertyByDeclaredName("eqCopy") as BooleanValue).value)
        assertEquals(30, (st.findPropertyByDeclaredName("copyUnchanged") as IntValue).value)
        assertEquals(999, (st.findPropertyByDeclaredName("aliasMutated") as IntValue).value)
        assertTrue((st.findPropertyByDeclaredName("sameContent") as BooleanValue).value)
        assertEquals("[0, 0, 0]", (st.findPropertyByDeclaredName("str") as StringValue).value)
        assertEquals("[20, 30, 40]", (st.findPropertyByDeclaredName("sliced") as StringValue).value)
        assertEquals("[0, 7, 7, 0]", (st.findPropertyByDeclaredName("filledStr") as StringValue).value)
        assertEquals(8, (st.findPropertyByDeclaredName("countAbove") as IntValue).value)
    }

    @Test
    fun allPrimitiveUnsignedAndGenericNullableArraysWork() {
        val interp = interpreter("""
            val ba = ByteArray(3) { (it + 1).toByte() }
            val sa = shortArrayOf(1.toShort(), 2.toShort(), 3.toShort())
            val la = LongArray(2) { it.toLong() + 10L }
            val fa = floatArrayOf(1.5f, 2.5f)
            val da = DoubleArray(2) { it * 0.5 }
            val boa = booleanArrayOf(true, false, true)
            val ca = charArrayOf('k', 'o', 't', 'l')
            val uba = UByteArray(3) { (253 + it).toUByte() }
            val usa = ushortArrayOf(10.toUShort(), 20.toUShort())
            val uia = uintArrayOf(1u, 2u, 3u)
            val ula = ULongArray(2) { (it + 1).toULong() }
            val ga = arrayOf("a", "b", "c")
            val nulls = arrayOfNulls<String>(3)
            nulls[1] = "mid"
            val nonNulls = nulls.filterNotNull()
            val empty = emptyArray<Int>()

            val baSum = ba.asSequence().count()
            val saSum = sa.sum()
            val laSum = la.sum()
            val faSum = fa.sum()
            val daSum = da.sum()
            val boaCount = boa.count { it }
            val caStr = ca.contentToString()
            val ubaSum = uba.sum()
            val usaSum = usa.sum()
            val uiaSum = uia.sum()
            val ulaSum = ula.sum()
            val gaStr = ga.contentToString()
            val nullsStr = nulls.contentToString()
            val nonNullCount = nonNulls.size
            val emptySize = empty.size
        """.trimIndent(), executionEnvironment = stdlibEnv())
        interp.eval()
        val st = interp.symbolTable()
        assertEquals(3, (st.findPropertyByDeclaredName("baSum") as IntValue).value)
        assertEquals(6, (st.findPropertyByDeclaredName("saSum") as IntValue).value)
        assertEquals(21L, (st.findPropertyByDeclaredName("laSum") as LongValue).value)
        assertEquals(4.0f, (st.findPropertyByDeclaredName("faSum") as FloatValue).value)
        assertEquals(0.5, (st.findPropertyByDeclaredName("daSum") as DoubleValue).value)
        assertEquals(2, (st.findPropertyByDeclaredName("boaCount") as IntValue).value)
        assertEquals("[k, o, t, l]", (st.findPropertyByDeclaredName("caStr") as StringValue).value)
        assertEquals(762u, (st.findPropertyByDeclaredName("ubaSum") as UIntValue).value)
        assertEquals(30u, (st.findPropertyByDeclaredName("usaSum") as UIntValue).value)
        assertEquals(6u, (st.findPropertyByDeclaredName("uiaSum") as UIntValue).value)
        assertEquals(3uL, (st.findPropertyByDeclaredName("ulaSum") as ULongValue).value)
        assertEquals("[a, b, c]", (st.findPropertyByDeclaredName("gaStr") as StringValue).value)
        assertEquals("[null, mid, null]", (st.findPropertyByDeclaredName("nullsStr") as StringValue).value)
        assertEquals(1, (st.findPropertyByDeclaredName("nonNullCount") as IntValue).value)
        assertEquals(0, (st.findPropertyByDeclaredName("emptySize") as IntValue).value)
    }

    @Test
    fun arrayCounterexamplesNegativeSizeBoundsAndPreAllocationMetering() {
        val env = stdlibEnv()
        // Negative sizes rejected cleanly
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = IntArray(-1)", executionEnvironment = env).eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = ByteArray(-2)", executionEnvironment = env).eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = Array(-1) { it }", executionEnvironment = env).eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = arrayOfNulls<Int>(-1)", executionEnvironment = env).eval() }

        // Out-of-bounds reads and writes rejected cleanly
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = IntArray(2); val x = a[-1]", executionEnvironment = env).eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = IntArray(2); val x = a[2]", executionEnvironment = env).eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = IntArray(2); a[2] = 1", executionEnvironment = env).eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val a = arrayOf(1, 2); val x = a[3]", executionEnvironment = env).eval() }

        // Huge array sizes MUST fail metering BEFORE host allocation (would OOM if allocated first!)
        val tightEnv = stdlibEnv(
            SandboxPolicy.defaults().narrow {
                allocationBytes = 8_192L
                maxCollectionLength = 1_000
            }
        )
        val allocCases = listOf(
            "val a = IntArray(500_000_000)",
            "val a = LongArray(250_000_000)",
            "val a = ByteArray(1_000_000_000)",
            "val a = UIntArray(500_000_000)",
            "val a = Array(250_000_000) { it }",
            "val a = arrayOfNulls<Int>(250_000_000)",
            "val a = IntArray(4).copyOf(500_000_000)",
        )
        for (src in allocCases) {
            val ex = assertFailsWith<ExecutionLimitException>("Expected pre-allocation limit failure for: $src") {
                interpreter(src, executionEnvironment = tightEnv).eval()
            }
            assertTrue(
                ex.kind == LimitKind.ALLOCATION_BYTES || ex.kind == LimitKind.COLLECTION_LENGTH,
                "Unexpected limit kind ${ex.kind} for: $src",
            )
        }
    }

    @Test
    fun arrayFeatureIdsEmittedByFrontend() {
        val code = """
            val a: IntArray = IntArray(2)
            val b: UIntArray = UIntArray(2)
            val c: Array<String> = arrayOf("x")
        """.trimIndent()
        val view = KotlFrontendV1.checkScript(SourceUnit("arrays.kts", code), stdlibEnv())
        val feats = view.requirements.features.toSet()
        assertTrue("types.int-array" in feats, "Expected types.int-array in $feats")
        assertTrue("types.primitive-array" in feats, "Expected types.primitive-array in $feats")
        assertTrue("types.unsigned-array" in feats, "Expected types.unsigned-array in $feats")
        assertTrue("types.array" in feats, "Expected types.array in $feats")
    }
}
