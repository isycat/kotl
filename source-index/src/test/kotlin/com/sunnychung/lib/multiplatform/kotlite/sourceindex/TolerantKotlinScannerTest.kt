package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TolerantKotlinScannerTest {

    @Test
    fun handlesNestedCommentsStringInterpolationRawStringsAndBackticks() {
        val src = """
            package demo

            /* outer /* nested comment with fun fake() {} and "unclosed */ still comment */
            fun greet(name: String): String {
                val fakeKeyword = "suspend fun notADecl() {}"
                val nested = "hi ${"$"}{helper("a ${"$"}{1 + 2} }")}"
                val raw = ${"\"\"\""}
                    fun alsoFake() {}
                    ${"$"}{rawHelper()}
                ${"\"\"\""}
                return nested + raw + fakeKeyword
            }

            fun `my helper`(x: Int = 1): Int = x
        """.trimIndent() + "\n"

        val scanned = TolerantKotlinScanner.scan("mod:demo:1.0", "Demo.kt", src)
        assertFalse(scanned.uncertain, "Unexpected uncertainty: ${scanned.uncertaintyReasons}")
        assertEquals("demo", scanned.packageName)
        assertEquals(2, scanned.declarations.size)

        val greet = scanned.declarations[0]
        assertEquals("greet", greet.name)
        assertFalse(greet.isSuspend, "String literal containing 'suspend' must not mark function suspend")
        assertTrue("helper" in greet.referencedNames, "Expected interpolation identifier 'helper'")
        assertTrue("rawHelper" in greet.referencedNames, "Expected raw-string interpolation identifier 'rawHelper'")

        val myHelper = scanned.declarations[1]
        assertEquals("my helper", myHelper.name)
        assertEquals(1, myHelper.parameters.size)
        assertTrue(myHelper.parameters[0].hasDefault)
        assertEquals("1", myHelper.parameters[0].defaultExprText)
    }

    @Test
    fun computesExactUtf8ByteSpansWithMultibyteUnicodeCharacters() {
        // Multi-byte UTF-8 comment before declarations: "é" = 2 bytes, "中" = 3 bytes, "😀" = 4 bytes
        val src = "package p\n// é中😀\nfun ok(x: Int): Int = x + 1\n"
        val rawBytes = src.toByteArray(Charsets.UTF_8)
        val scanned = TolerantKotlinScanner.scan("g:a:1.0", "U.kt", src)
        assertEquals(1, scanned.declarations.size)
        val d = scanned.declarations.single()
        val sliced = String(rawBytes, d.startByte.toInt(), (d.endByte - d.startByte).toInt(), Charsets.UTF_8)
        assertEquals("fun ok(x: Int): Int = x + 1", sliced)
    }

    @Test
    fun detectsExpectActualAndMarksMalformedBracesUncertain() {
        val kmp = """
            package kmp
            expect fun platformId(): String
            actual fun platformId(): String = "kotl"
        """.trimIndent() + "\n"
        val scannedKmp = TolerantKotlinScanner.scan("g:kmp:1.0", "Kmp.kt", kmp)
        assertFalse(scannedKmp.uncertain)
        assertEquals(2, scannedKmp.declarations.size)
        assertTrue(scannedKmp.declarations[0].isExpect)
        assertTrue(scannedKmp.declarations[1].isActual)

        val broken = "package bad\nfun oops(x: Int) {\n    if (x > 0) {\n        return\n"
        val scannedBroken = TolerantKotlinScanner.scan("g:bad:1.0", "Bad.kt", broken)
        assertTrue(scannedBroken.uncertain)
        assertTrue(scannedBroken.uncertaintyReasons.isNotEmpty())
    }

    @Test
    fun handlesFunctionTypeReceiversMalformedFunAndExactActualModifierSpans() {
        val src = """
            package rx
            fun (() -> Unit).runIt(): Int = 1
            actual class Box {
                actual fun label(): String = "actual inside string"
            }
        """.trimIndent() + "\n"
        val scanned = TolerantKotlinScanner.scan("g:rx:1.0", "Rx.kt", src)
        assertFalse(scanned.uncertain, "Unexpected uncertainty: ${scanned.uncertaintyReasons}")
        assertEquals(2, scanned.declarations.size)

        val runIt = scanned.declarations[0]
        assertEquals("runIt", runIt.name)
        assertEquals("(() -> Unit)", runIt.normalizedReceiverType)

        val box = scanned.declarations[1]
        assertEquals("Box", box.name)
        assertTrue(box.isActual)
        // Two actual modifiers: top-level `actual class Box` and nested `actual fun label`, NOT the string literal!
        assertEquals(2, box.actualModifierSpans.size)
        for (span in box.actualModifierSpans) {
            assertEquals("actual", src.substring(span))
        }

        // Malformed anonymous-like top-level `fun (x: Int) = x` must NOT emit a bogus `fun(...)` declaration
        val malformed = "package bad\nfun (x: Int) = x\n"
        val scannedMalformed = TolerantKotlinScanner.scan("g:bad:1.0", "Malformed.kt", malformed)
        assertTrue(scannedMalformed.declarations.none { it.name == "fun" || it.name.isBlank() })
    }
}
