package com.isycat.kotl.test.interpreter

import com.isycat.kotl.error.EvaluateRuntimeException
import com.isycat.kotl.error.OperatorMismatchException
import com.isycat.kotl.error.ParseException
import com.isycat.kotl.error.SemanticException
import com.isycat.kotl.error.TypeMismatchException
import com.isycat.kotl.model.ExecutionEnvironment
import com.isycat.kotl.tooling.v1.KotlFrontendV1
import com.isycat.kotl.tooling.v1.SourceUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Phase 3A conformance and counterexample tests for numeric literals, widths, operators, shifts, IEEE 754, and identity equality. */
class Phase3NumbersTest {

    @Test
    fun hexBinaryUnderscoreAndSuffixLiterals() {
        val interp = interpreter("""
            val h1 = 0xFF_EC
            val h2 = 0X7FFF_FFFF
            val h3 = 0x8000_0000
            val h4 = 0x10L
            val b1 = 0b1010_0101
            val b2 = 0B1111_0000L
            val f1 = 1.5f
            val f2 = 2F
            val f3 = 1_000.25_0e-2f
            val u1 = 42u
            val u2 = 0xFFFF_FFFFu
            val u3 = 0b1100_0011U
            val ul1 = 1uL
            val ul2 = 0xFFFF_FFFF_FFFF_FFFFUL
            val ul3 = 4_294_967_296u
            val hexF = 0x1f
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals(0xFF_EC, (st.findPropertyByDeclaredName("h1") as Int))
        assertEquals(0x7FFF_FFFF, (st.findPropertyByDeclaredName("h2") as Int))
        assertEquals(0x8000_0000L, (st.findPropertyByDeclaredName("h3") as Long))
        assertEquals(0x10L, (st.findPropertyByDeclaredName("h4") as Long))
        assertEquals(0b1010_0101, (st.findPropertyByDeclaredName("b1") as Int))
        assertEquals(0b1111_0000L, (st.findPropertyByDeclaredName("b2") as Long))
        assertEquals(1.5f, (st.findPropertyByDeclaredName("f1") as Float))
        assertEquals(2.0f, (st.findPropertyByDeclaredName("f2") as Float))
        assertEquals(10.0025f, (st.findPropertyByDeclaredName("f3") as Float))
        assertEquals(42u, (st.findPropertyByDeclaredName("u1") as UInt))
        assertEquals(UInt.MAX_VALUE, (st.findPropertyByDeclaredName("u2") as UInt))
        assertEquals(0b1100_0011u, (st.findPropertyByDeclaredName("u3") as UInt))
        assertEquals(1uL, (st.findPropertyByDeclaredName("ul1") as ULong))
        assertEquals(ULong.MAX_VALUE, (st.findPropertyByDeclaredName("ul2") as ULong))
        assertEquals(4_294_967_296uL, (st.findPropertyByDeclaredName("ul3") as ULong))
        assertEquals(31, (st.findPropertyByDeclaredName("hexF") as Int))
    }

    @Test
    fun signedMinimumLiteralsMatchKotlinTypes() {
        val interp = interpreter("""
            val intMin: Int = -2147483648
            val posAsLong: Long = 2147483648
            val explicitLong: Long = -2147483648L
            val parenLong: Long = -(2147483648)
            val longMinSuffix: Long = -9223372036854775808L
            val longMinPlain: Long = -9223372036854775808
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals(Int.MIN_VALUE, (st.findPropertyByDeclaredName("intMin") as Int))
        assertEquals(2147483648L, (st.findPropertyByDeclaredName("posAsLong") as Long))
        assertEquals(-2147483648L, (st.findPropertyByDeclaredName("explicitLong") as Long))
        assertEquals(-2147483648L, (st.findPropertyByDeclaredName("parenLong") as Long))
        assertEquals(Long.MIN_VALUE, (st.findPropertyByDeclaredName("longMinSuffix") as Long))
        assertEquals(Long.MIN_VALUE, (st.findPropertyByDeclaredName("longMinPlain") as Long))

        // Positive 9223372036854775808 and parenthesized -(9223372036854775808L) are out of range.
        assertFailsWith<ParseException> { interpreter("val x = 9223372036854775808L") }
        assertFailsWith<ParseException> { interpreter("val x = 9223372036854775808") }
        assertFailsWith<ParseException> { interpreter("val x = -(9223372036854775808L)") }
        assertFailsWith<TypeMismatchException> { interpreter("val x: Int = -(2147483648)") }
        assertFailsWith<TypeMismatchException> { interpreter("val x: Int = -2147483648L") }
    }

    @Test
    fun invalidLiteralSuffixesAndUnderscoresAreRejected() {
        val invalid = listOf(
            "val x = 1l",
            "val x = 1Lu",
            "val x = 1LU",
            "val x = 1lu",
            "val x = 1ul",
            "val x = 1Ul",
            "val x = 1fL",
            "val x = 1d",
            "val x = 1D",
            "val x = 1.0L",
            "val x = 1.0u",
            "val x = 1.0d",
            "val x = 0x",
            "val x = 0b",
            "val x = 0x_1",
            "val x = 0b_1",
            "val x = 0xFF_",
            "val x = 0b10_",
            "val x = 0b2",
            "val x = 0x1G",
            "val x = 0b1f",
            "val x = 1e50f",
            "val x = 18446744073709551616uL",
            "val x = 0x8000_0000_0000_0000",
            "val x = 1_L",
            "val x = 1_",
        )
        for (src in invalid) {
            assertFailsWith<Exception>("Expected failure for: $src") {
                interpreter(src)
            }
        }
    }

    @Test
    fun literalCoercionsAndBoundsAndLiteralsRead() {
        val interp = interpreter("""
            val sMin: Short = -32768
            val sMax: Short = 32767
            val ubMin: UByte = 0u
            val ubMax: UByte = 255u
            val usMin: UShort = 0u
            val usMax: UShort = 65535u
            val ulFromUInt: ULong = 123u
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals(Short.MIN_VALUE, (st.findPropertyByDeclaredName("sMin") as Short))
        assertEquals(Short.MAX_VALUE, (st.findPropertyByDeclaredName("sMax") as Short))
        assertEquals(0u.toUByte(), (st.findPropertyByDeclaredName("ubMin") as UByte))
        assertEquals(UByte.MAX_VALUE, (st.findPropertyByDeclaredName("ubMax") as UByte))
        assertEquals(0u.toUShort(), (st.findPropertyByDeclaredName("usMin") as UShort))
        assertEquals(UShort.MAX_VALUE, (st.findPropertyByDeclaredName("usMax") as UShort))
        assertEquals(123uL, (st.findPropertyByDeclaredName("ulFromUInt") as ULong))

        // Out-of-range narrow coercions must fail type checking.
        assertFailsWith<TypeMismatchException> { interpreter("val s: Short = 32768") }
        assertFailsWith<TypeMismatchException> { interpreter("val s: Short = -32769") }
        assertFailsWith<TypeMismatchException> { interpreter("val b: UByte = 256u") }
        assertFailsWith<TypeMismatchException> { interpreter("val s: UShort = 65536u") }

        // literalsRead must track coerced Short/UByte/UShort/ULong literals.
        val view = KotlFrontendV1.checkScript(
            SourceUnit("coerced.kts", "val s: Short = 100\nval ub: UByte = 200u\nval ul: ULong = 5u"),
            ExecutionEnvironment(),
        )
        assertEquals(3, view.literalsRead.size)
    }

    @Test
    fun signedAndUnsignedPromotionAndOperatorTypeSafety() {
        val interp = interpreter("""
            val b1: Byte = 100
            val b2: Byte = 50
            val byteSum: Int = b1 + b2
            val s1: Short = 30000
            val s2: Short = 10000
            val shortSum: Int = s1 + s2
            val doublePlusLong: Double = 1.0 + 2L
            val longPlusDouble: Double = 2L + 1.0
            val floatPlusLong: Float = 1.5f + 2L
            val floatPlusDouble: Double = 1.5f + 2.25
            val cmpMixed1: Boolean = 1 < 1.5
            val cmpMixed2: Boolean = 1.5 > 1
            val cmpMixed3: Boolean = 1 < 1.5f
            val cmpLongExact: Boolean = 9223372036854775807L > 9223372036854775806L

            val uWrapUnder: UInt = 0u - 1u
            val uWrapOver: UInt = 4294967295u + 1u
            val uDivHighBit: UInt = 0xFFFF_FFFFu / 2u
            val uRemHighBit: UInt = 0xFFFF_FFFFu % 10u
            val ulWrapUnder: ULong = 0uL - 1uL
            val ub1: UByte = 200u
            val ub2: UByte = 100u
            val ubyteSum: UInt = ub1 + ub2
            val uCmp: Boolean = 0xFFFF_FFFFu > 1u
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals(150, (st.findPropertyByDeclaredName("byteSum") as Int))
        assertEquals(40000, (st.findPropertyByDeclaredName("shortSum") as Int))
        assertEquals(3.0, (st.findPropertyByDeclaredName("doublePlusLong") as Double))
        assertEquals(3.0, (st.findPropertyByDeclaredName("longPlusDouble") as Double))
        assertEquals(3.5f, (st.findPropertyByDeclaredName("floatPlusLong") as Float))
        assertEquals(3.75, (st.findPropertyByDeclaredName("floatPlusDouble") as Double))
        assertTrue((st.findPropertyByDeclaredName("cmpMixed1") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("cmpMixed2") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("cmpMixed3") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("cmpLongExact") as Boolean))
        assertEquals(UInt.MAX_VALUE, (st.findPropertyByDeclaredName("uWrapUnder") as UInt))
        assertEquals(0u, (st.findPropertyByDeclaredName("uWrapOver") as UInt))
        assertEquals(0x7FFF_FFFFu, (st.findPropertyByDeclaredName("uDivHighBit") as UInt))
        assertEquals(5u, (st.findPropertyByDeclaredName("uRemHighBit") as UInt))
        assertEquals(ULong.MAX_VALUE, (st.findPropertyByDeclaredName("ulWrapUnder") as ULong))
        assertEquals(300u, (st.findPropertyByDeclaredName("ubyteSum") as UInt))
        assertTrue((st.findPropertyByDeclaredName("uCmp") as Boolean))

        // Regressions fixed from Phase 0 audit & signed/unsigned isolation
        assertFailsWith<OperatorMismatchException> { interpreter("val x = true + 1.0") }
        assertFailsWith<OperatorMismatchException> { interpreter("val x = true + 1L") }
        assertFailsWith<OperatorMismatchException> { interpreter("""val x = "a" - "b" """) }
        assertFailsWith<OperatorMismatchException> { interpreter("val x = 1u + 1") }
        assertFailsWith<OperatorMismatchException> { interpreter("val x = 1u < 1") }
        assertFailsWith<OperatorMismatchException> { interpreter("val x = 1u == 1") }
        assertFailsWith<SemanticException> { interpreter("val x = -1u") }
        assertFailsWith<SemanticException> { interpreter("val x = +1u") }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val x = 1u / 0u").eval() }
        assertFailsWith<EvaluateRuntimeException> { interpreter("val x = 1uL % 0uL").eval() }
    }

    @Test
    fun incDecPreservesNarrowAndUnsignedWidthsWithWrapping() {
        val interp = interpreter("""
            var b: Byte = 127
            b++
            var s: Short = -32768
            s--
            var ub: UByte = 255u
            ub++
            var us: UShort = 0u
            us--
            var u: UInt = 0u
            --u
            var f: Float = 1.5f
            val fOld = f++
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals((-128).toByte(), (st.findPropertyByDeclaredName("b") as Byte))
        assertEquals(32767.toShort(), (st.findPropertyByDeclaredName("s") as Short))
        assertEquals(0u.toUByte(), (st.findPropertyByDeclaredName("ub") as UByte))
        assertEquals(UShort.MAX_VALUE, (st.findPropertyByDeclaredName("us") as UShort))
        assertEquals(UInt.MAX_VALUE, (st.findPropertyByDeclaredName("u") as UInt))
        assertEquals(1.5f, (st.findPropertyByDeclaredName("fOld") as Float))
        assertEquals(2.5f, (st.findPropertyByDeclaredName("f") as Float))
    }

    @Test
    fun shiftsAndBitwiseMatchKotlinBitWidthMasking() {
        val interp = interpreter("""
            val s1 = 1 shl 3
            val s2 = 1 shl 32
            val s3 = 1 shl 33
            val s4 = 1 shl -1
            val s5 = -16 shr 2
            val s6 = -1 ushr 1
            val s7 = 1L shl 64
            val s8 = 1L shl 63
            val s9 = -1L ushr 1
            val u1 = 1u shl 31
            val u2 = 0x8000_0000u shr 1
            val u3 = 1uL shl 63
            val bAnd = 0xF0 and 0x3C
            val bOr = 0xF0 or 0x0F
            val bXor = 0xFF xor 0x0F
            val boolXor = true xor true
            val boolOr = false or true
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals(8, (st.findPropertyByDeclaredName("s1") as Int))
        assertEquals(1 shl 32, (st.findPropertyByDeclaredName("s2") as Int))
        assertEquals(1 shl 33, (st.findPropertyByDeclaredName("s3") as Int))
        assertEquals(1 shl -1, (st.findPropertyByDeclaredName("s4") as Int))
        assertEquals(-16 shr 2, (st.findPropertyByDeclaredName("s5") as Int))
        assertEquals(-1 ushr 1, (st.findPropertyByDeclaredName("s6") as Int))
        assertEquals(1L shl 64, (st.findPropertyByDeclaredName("s7") as Long))
        assertEquals(1L shl 63, (st.findPropertyByDeclaredName("s8") as Long))
        assertEquals(-1L ushr 1, (st.findPropertyByDeclaredName("s9") as Long))
        assertEquals(1u shl 31, (st.findPropertyByDeclaredName("u1") as UInt))
        assertEquals(0x8000_0000u shr 1, (st.findPropertyByDeclaredName("u2") as UInt))
        assertEquals(1uL shl 63, (st.findPropertyByDeclaredName("u3") as ULong))
        assertEquals(0x30, (st.findPropertyByDeclaredName("bAnd") as Int))
        assertEquals(0xFF, (st.findPropertyByDeclaredName("bOr") as Int))
        assertEquals(0xF0, (st.findPropertyByDeclaredName("bXor") as Int))
        assertFalse((st.findPropertyByDeclaredName("boolXor") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("boolOr") as Boolean))

        // UInt does not have ushr in Kotlin.
        assertFailsWith<SemanticException> { interpreter("val bad = 1u ushr 1") }
    }

    @Test
    fun ieee754NanSignedZeroAndTotalOrderCompareTo() {
        val interp = interpreter("""
            val dNan = 0.0 / 0.0
            val dPosInf = 1.0 / 0.0
            val dNegZero = -0.0
            val dPosZero = 0.0
            val dNanEq = dNan == dNan
            val dNanNe = dNan != dNan
            val dNanLt = dNan < 1.0
            val dNanLe = dNan <= dPosInf
            val dNanGt = dNan > 1.0
            val dNanGe = dNan >= dNan
            val dZeroEq = dNegZero == dPosZero
            val dZeroLt = dNegZero < dPosZero
            val dZeroCmp = dNegZero.compareTo(dPosZero)
            val dNanCmpSelf = dNan.compareTo(dNan)
            val dNanCmpInf = dNan.compareTo(dPosInf)
            val dAnyNanEq = (dNan as Any) == (dNan as Any)
            val dAnyZeroEq = (dNegZero as Any) == (dPosZero as Any)

            val fNan = 0.0f / 0.0f
            val fNegZero = -0.0f
            val fPosZero = 0.0f
            val fNanEq = fNan == fNan
            val fZeroEq = fNegZero == fPosZero
            val fZeroCmp = fNegZero.compareTo(fPosZero)
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertFalse((st.findPropertyByDeclaredName("dNanEq") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("dNanNe") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("dNanLt") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("dNanLe") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("dNanGt") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("dNanGe") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("dZeroEq") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("dZeroLt") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("dZeroCmp") as Int) < 0)
        assertEquals(0, (st.findPropertyByDeclaredName("dNanCmpSelf") as Int))
        assertTrue((st.findPropertyByDeclaredName("dNanCmpInf") as Int) > 0)
        assertTrue((st.findPropertyByDeclaredName("dAnyNanEq") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("dAnyZeroEq") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("fNanEq") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("fZeroEq") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("fZeroCmp") as Int) < 0)
    }

    @Test
    fun identityEqualityAndFeatureEmissions() {
        val code = """
            data class Box(val v: Int)
            val a = Box(1)
            val b = Box(1)
            val c = a
            val structuralEq = a == b
            val sameRef = a === c
            val diffRef = a === b
            val diffNotSame = a !== b
            val hexMask: UInt = (0x0Fu shl 2) and 0b1111_0000u
            val half: Short = 42
            val gain: Float = 0.5f
        """.trimIndent()
        val interp = interpreter(code)
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertTrue((st.findPropertyByDeclaredName("structuralEq") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("sameRef") as Boolean))
        assertFalse((st.findPropertyByDeclaredName("diffRef") as Boolean))
        assertTrue((st.findPropertyByDeclaredName("diffNotSame") as Boolean))
        assertEquals(0x30u, (st.findPropertyByDeclaredName("hexMask") as UInt))

        val view = KotlFrontendV1.checkScript(SourceUnit("phase3a.kts", code), ExecutionEnvironment())
        val feats = view.requirements.features.toSet()
        assertTrue("syntax.hex-literal" in feats, "Expected syntax.hex-literal in $feats")
        assertTrue("syntax.binary-literal" in feats, "Expected syntax.binary-literal in $feats")
        assertTrue("types.short" in feats, "Expected types.short in $feats")
        assertTrue("types.float" in feats, "Expected types.float in $feats")
        assertTrue("types.uint" in feats, "Expected types.uint in $feats")
        assertTrue("calls.shifts" in feats, "Expected calls.shifts in $feats")
        assertTrue("calls.bitwise" in feats, "Expected calls.bitwise in $feats")
        assertTrue("checks.identity-equality" in feats, "Expected checks.identity-equality in $feats")
    }

    @Test
    fun writeOnlyIndexSetOperatorDoesNotRequireGet() {
        val interp = interpreter("""
            class WriteOnlySink {
                var lastIndex = -1
                var lastValue = -1
                operator fun set(index: Int, value: Int) {
                    lastIndex = index
                    lastValue = value
                }
            }
            val sink = WriteOnlySink()
            sink[3 + 1] = 99
            val idx = sink.lastIndex
            val value = sink.lastValue
        """.trimIndent())
        interp.eval()
        val st = interp.callStack.currentSymbolTable()
        assertEquals(4, (st.findPropertyByDeclaredName("idx") as Int))
        assertEquals(99, (st.findPropertyByDeclaredName("value") as Int))
    }
}
