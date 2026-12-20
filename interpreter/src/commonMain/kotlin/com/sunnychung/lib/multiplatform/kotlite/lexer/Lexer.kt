package com.sunnychung.lib.multiplatform.kotlite.lexer

import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.extension.compareString
import com.sunnychung.lib.multiplatform.kotlite.extension.removeAfterIndex
import com.sunnychung.lib.multiplatform.kotlite.log
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendBudgetTracker
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendLimits
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.Token
import com.sunnychung.lib.multiplatform.kotlite.model.TokenType

private val NON_IDENTIFIER_CHARACTERS = setOf('+', '-', '*', '/', '%', '(', ')', '=', ',', ':', ';', '{', '}', '[', ']', '<', '>', '!', '|', '&', '.', '?', '"', '@', '\n', '\\')

object BuiltinFilename {
    val BUILTIN = "<Built-in>"
    val GLOBAL = "<Global>"
}

open class Lexer(val filename: String, val code: String, val isParseComment: Boolean = false) {
    internal var frontendBudget: FrontendBudgetTracker? = null
        private set

    constructor(
        filename: String,
        code: String,
        isParseComment: Boolean = false,
        frontendLimits: FrontendLimits,
    ) : this(filename, code, isParseComment) {
        attachFrontendLimits(frontendLimits)
    }

    internal fun attachFrontendLimits(limits: FrontendLimits) {
        if (!limits.isUnlimited) {
            attachFrontendBudget(FrontendBudgetTracker(limits))
        }
    }

    internal fun attachFrontendBudget(tracker: FrontendBudgetTracker) {
        frontendBudget = tracker
        tracker.checkSourceBytes(code, filename)
    }

    private var pos: Int = 0
    private var lineNum = 1
    private var col = 1
    private var locationHistory = mutableListOf(SourcePosition(filename, 1, 1, 0)) // TODO optimize
    val mode = mutableListOf(Mode.Main)

    fun switchToMode(mode: Mode) {
        this.mode += mode
    }

    fun switchToPreviousMode() {
        this.mode.removeLast()
    }

    fun currentMode() = mode.last()

    fun currentCursor() = pos

    internal inline fun currentChar() = if (pos < code.length) code[pos] else null

    internal inline fun nextChar(howMany: Int = 1) = if (pos + howMany < code.length) code[pos + howMany] else null

    internal fun advanceChar(): Char? {
        if (pos < code.length) {
            if (currentChar() == '\n') {
                ++lineNum
                col = 1
            } else {
                ++col
            }
            ++pos
            locationHistory += SourcePosition(filename, lineNum, col, pos)
        }
        return if (pos < code.length) code[pos] else null
    }

    internal fun backward() {
        if (pos > 0) {
            --pos
            lineNum = locationHistory[pos].lineNum
            col = locationHistory[pos].col
            locationHistory.removeLast()
        }
    }

    fun resetCursorTo(index: Int) {
        log.v { "lexer reset to $index" }
        pos = index
        locationHistory.removeAfterIndex(pos)
        lineNum = locationHistory[pos].lineNum
        col = locationHistory[pos].col
    }

    internal fun makeSourcePosition() = SourcePosition(filename = filename, lineNum = lineNum, col = col, index = pos)

    internal fun makeNextCharSourcePosition(): SourcePosition {
        advanceChar()
        return try {
            makeSourcePosition()
        } finally {
            backward()
        }
    }

    internal fun Char.isIdentifierChar() = !isWhitespace() && this !in NON_IDENTIFIER_CHARACTERS

    internal fun Char.isFieldIdentifierChar() = isIdentifierChar() && this !in setOf('$')

    /** Digits, with underscores between them as Kotlin allows (`1_000`): the digits alone. */
    internal fun readDigits(): String {
        val sb = StringBuilder()
        while (true) {
            val c = currentChar() ?: break
            when {
                c.isDigit() -> sb.append(c)
                c == '_' && sb.isNotEmpty() && isDigitAfterUnderscores() -> Unit
                else -> break
            }
            advanceChar()
        }
        return sb.toString()
    }

    private fun isDigitAfterUnderscores(): Boolean {
        var ahead = 0
        while (nextChar(ahead) == '_') ++ahead
        return nextChar(ahead)?.isDigit() == true
    }

    /** Whether an exponent starts here: `e` or `E`, an optional sign, then a digit. */
    private fun isExponentAhead(): Boolean {
        if (currentChar() != 'e' && currentChar() != 'E') return false
        val sign = if (nextChar() == '+' || nextChar() == '-') 1 else 0
        return nextChar(1 + sign)?.isDigit() == true
    }

    internal fun readIdentifier(): String {
        val sb = StringBuilder()
        while (currentChar()?.isIdentifierChar() == true) {
            sb.append(currentChar()!!)
            advanceChar()
        }
        if (sb.toString() == "as" && currentChar() == '?') {
            sb.append(currentChar()!!)
            advanceChar()
        }
        backward()
        return sb.toString()
    }

    internal fun readFieldIdentifier(): String {
        val sb = StringBuilder()
        while (currentChar()?.isFieldIdentifierChar() == true) {
            sb.append(currentChar()!!)
            advanceChar()
        }
        backward()
        return sb.toString()
    }

    internal fun readLine(): String {
        val sb = StringBuilder()
        while (currentChar() !in setOf(null, '\n')) {
            sb.append(currentChar()!!)
            advanceChar()
        }
        backward() // preserve new line token
        return sb.toString()
    }

    internal fun readBlockComment(): String {
        val startPos = makeSourcePosition()
        val sb = StringBuilder()
        var depth = 0
        while (currentChar() != null) {
            val c = currentChar()!!
            val next = nextChar()
            if (c == '/' && next == '*') {
                depth++
                sb.append("/*")
                advanceChar()
                advanceChar()
            } else if (c == '*' && next == '/') {
                depth--
                sb.append("*/")
                advanceChar()
                if (depth == 0) {
                    return sb.toString()
                }
                advanceChar()
            } else {
                sb.append(c)
                advanceChar()
            }
        }
        throw ParseException(message = "Unterminated block comment", position = startPos)
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun Char.isBinaryDigit(): Boolean =
        this == '0' || this == '1'

    private fun Char.isNumberSuffixTailChar(): Boolean =
        this.isLetterOrDigit() || this == '_'

    private fun readRadixDigits(isDigitChar: (Char) -> Boolean, radixName: String, startPos: SourcePosition): String {
        val first = currentChar()
        if (first == null || !isDigitChar(first)) {
            throw ParseException(position = startPos, message = "Invalid $radixName literal: expected a digit after prefix.")
        }
        val sb = StringBuilder()
        var lastWasUnderscore = false
        while (true) {
            val c = currentChar() ?: break
            when {
                isDigitChar(c) -> {
                    sb.append(c)
                    lastWasUnderscore = false
                }
                c == '_' -> {
                    lastWasUnderscore = true
                }
                else -> break
            }
            advanceChar()
        }
        if (lastWasUnderscore) {
            throw ParseException(position = makeSourcePosition(), message = "Invalid trailing underscore in $radixName literal.")
        }
        return sb.toString()
    }

    private fun readIntegerSuffix(position: SourcePosition, allowFloat: Boolean): String {
        val c = currentChar() ?: return ""
        return when (c) {
            'f', 'F' -> {
                if (!allowFloat) {
                    throw ParseException(position = position, message = "Floating-point suffix `$c` is not valid on this literal.")
                }
                advanceChar()
                if (currentChar()?.isNumberSuffixTailChar() == true) {
                    throw ParseException(position = makeSourcePosition(), message = "Invalid number literal suffix.")
                }
                "f"
            }
            'L' -> {
                advanceChar()
                if (currentChar()?.isNumberSuffixTailChar() == true) {
                    throw ParseException(position = makeSourcePosition(), message = "Invalid Long literal suffix.")
                }
                "L"
            }
            'u', 'U' -> {
                advanceChar()
                val isULong = currentChar() == 'L'
                if (isULong) advanceChar()
                if (currentChar()?.isNumberSuffixTailChar() == true) {
                    throw ParseException(position = makeSourcePosition(), message = "Invalid unsigned literal suffix.")
                }
                if (isULong) "uL" else "u"
            }
            'l' -> throw ParseException(position = makeSourcePosition(), message = "Use uppercase `L` instead of `l` for Long literals.")
            'd', 'D' -> throw ParseException(position = makeSourcePosition(), message = "Suffix `$c` is not valid in Kotlin number literals.")
            else -> {
                if (!allowFloat) {
                    if (c.isNumberSuffixTailChar()) {
                        throw ParseException(position = makeSourcePosition(), message = "Invalid character `$c` in integer literal.")
                    }
                    ""
                } else {
                    when {
                        c == '_' -> {
                            var ahead = 0
                            while (nextChar(ahead) == '_') ahead++
                            val after = nextChar(ahead)
                            if (after != null && (after.isLetterOrDigit() || after == '.')) {
                                throw ParseException(position = makeSourcePosition(), message = "Invalid underscore in number literal.")
                            }
                            ""
                        }
                        c == 'e' || c == 'E' -> {
                            val next = nextChar()
                            if (next != null && (next.isNumberSuffixTailChar() || next == '+' || next == '-')) {
                                throw ParseException(position = makeSourcePosition(), message = "Invalid exponent in number literal.")
                            }
                            ""
                        }
                        c.isNumberSuffixTailChar() -> {
                            throw ParseException(position = makeSourcePosition(), message = "Invalid character `$c` in number literal.")
                        }
                        else -> ""
                    }
                }
            }
        }
    }

    internal fun readNumber(): Token {
        try {
            val position = makeSourcePosition()
            if (currentChar() == '0' && (nextChar() == 'x' || nextChar() == 'X' || nextChar() == 'b' || nextChar() == 'B')) {
                val isHex = nextChar() == 'x' || nextChar() == 'X'
                val radix = if (isHex) 16 else 2
                val radixName = if (isHex) "hexadecimal" else "binary"
                advanceChar() // eat '0'
                advanceChar() // eat 'x'/'b'
                val digits = readRadixDigits(
                    isDigitChar = if (isHex) { ch -> ch.isHexDigit() } else { ch -> ch.isBinaryDigit() },
                    radixName = radixName,
                    startPos = position,
                )
                val suffix = readIntegerSuffix(position, allowFloat = false)
                val uVal = digits.toULongOrNull(radix)
                    ?: throw ParseException(position = makeSourcePosition(), message = "Number `$digits` ($radixName) is out of range.")
                return when (suffix) {
                    "uL" -> Token(TokenType.ULong, uVal, position, makeSourcePosition())
                    "u" -> if (uVal > UInt.MAX_VALUE.toULong()) {
                        Token(TokenType.ULong, uVal, position, makeSourcePosition())
                    } else {
                        Token(TokenType.UInt, uVal.toUInt(), position, makeSourcePosition())
                    }
                    "L" -> {
                        if (uVal > Long.MAX_VALUE.toULong()) {
                            throw ParseException(position = makeSourcePosition(), message = "Long `$digits` ($radixName) is out of range.")
                        }
                        Token(TokenType.Long, uVal.toLong(), position, makeSourcePosition())
                    }
                    else -> {
                        if (uVal > Long.MAX_VALUE.toULong()) {
                            throw ParseException(position = makeSourcePosition(), message = "Number `$digits` ($radixName) is out of range.")
                        } else if (uVal > Int.MAX_VALUE.toULong()) {
                            Token(TokenType.Long, uVal.toLong(), position, makeSourcePosition())
                        } else {
                            Token(TokenType.Integer, uVal.toInt(), position, makeSourcePosition())
                        }
                    }
                }
            }

            val number = readDigits()
            val fraction = if (currentChar() == '.' && nextChar()?.isDigit() == true) {
                advanceChar() // eat the '.'
                ".${readDigits()}"
            } else {
                ""
            }
            val exponent = if (isExponentAhead()) {
                val sign = nextChar()?.takeIf { it == '+' || it == '-' }?.toString() ?: ""
                advanceChar() // eat the 'e'
                if (sign.isNotEmpty()) advanceChar()
                "e$sign${readDigits()}"
            } else {
                ""
            }
            if (fraction.isNotEmpty() || exponent.isNotEmpty()) {
                val written = "$number$fraction$exponent"
                when (val c = currentChar()) {
                    'f', 'F' -> {
                        advanceChar()
                        if (currentChar()?.isNumberSuffixTailChar() == true) {
                            throw ParseException(position = makeSourcePosition(), message = "Invalid float literal suffix.")
                        }
                        val value = written.toFloatOrNull()?.takeIf { it.isFinite() }
                            ?: throw ParseException(position = makeSourcePosition(), message = "Float `$written` is out of range.")
                        return Token(TokenType.Float, value, position, makeSourcePosition())
                    }
                    'L', 'l', 'u', 'U', 'd', 'D' ->
                        throw ParseException(position = makeSourcePosition(), message = "Invalid suffix `$c` on floating-point literal `$written`.")
                    else -> {
                        if (c != null && c.isNumberSuffixTailChar()) {
                            throw ParseException(position = makeSourcePosition(), message = "Invalid suffix `$c` on floating-point literal `$written`.")
                        }
                        val value = written.toDoubleOrNull()?.takeIf { it.isFinite() }
                            ?: throw ParseException(position = makeSourcePosition(), message = "Double `$written` is out of range.")
                        return Token(TokenType.Double, value, position, makeSourcePosition())
                    }
                }
            }

            val suffix = readIntegerSuffix(position, allowFloat = true)
            if (suffix == "f") {
                val value = number.toFloatOrNull()?.takeIf { it.isFinite() }
                    ?: throw ParseException(position = makeSourcePosition(), message = "Float `$number` is out of range.")
                return Token(TokenType.Float, value, position, makeSourcePosition())
            }
            if (suffix == "u" || suffix == "uL") {
                val uVal = number.toULongOrNull()
                    ?: throw ParseException(position = makeSourcePosition(), message = "Unsigned integer `$number` is out of range.")
                return if (suffix == "uL" || uVal > UInt.MAX_VALUE.toULong()) {
                    Token(TokenType.ULong, uVal, position, makeSourcePosition())
                } else {
                    Token(TokenType.UInt, uVal.toUInt(), position, makeSourcePosition())
                }
            }

            val stripped = number.trimStart('0').ifEmpty { "0" }
            if (stripped == "9223372036854775808") {
                return Token(TokenType.LongMinMagnitude, suffix == "L", position, makeSourcePosition())
            }
            val uVal = number.toULongOrNull()
            if (uVal == null || uVal > Long.MAX_VALUE.toULong()) {
                throw ParseException(position = makeSourcePosition(), message = "Number `$number` is too big.")
            }
            return if (suffix == "L" || uVal > Int.MAX_VALUE.toULong()) {
                Token(TokenType.Long, uVal.toLong(), position, makeSourcePosition())
            } else {
                Token(TokenType.Integer, uVal.toInt(), position, makeSourcePosition())
            }
        } finally {
            backward()
        }
    }

    fun readChar(isDecodeSurrogatePair: Boolean): String {
        val read = if (currentChar() == '\\') {
            advanceChar()
            when (currentChar()) {
                't' -> '\t'
                'b' -> '\b'
                'r' -> '\r'
                'n' -> '\n'
                '\'' -> '\''
                '"' -> '"'
                '\\' -> '\\'
                '$' -> '$'
                'u' -> {
                    val hex = (1..4).map { advanceChar() }.joinToString("")
                    var code = hex.toInt(16)
                    if (isDecodeSurrogatePair && code in (0xD800 .. 0xDFFF)) { // surrogates
                        if (advanceChar() != '\\' || advanceChar() != 'u') throw ParseException(position = makeSourcePosition(), message = "Expect another \\u for a surrogate pair")
                        val lowSurrogateHex = (1..4).map { advanceChar() }.joinToString("")
                        val lowSurrogateCode = lowSurrogateHex.toInt(16)
                        // decode according to https://en.wikipedia.org/wiki/UTF-16#Examples
                        code = ((code - 0xD800) * 0x400) + (lowSurrogateCode - 0xDC00) + 0x10000
                    }
                    hexToUtf8String(code)
                }
                else -> throw ParseException(position = makeSourcePosition(), message = "Unsupported escape \\${currentChar()}")
            }
        } else {
            currentChar()
        }
        return read.toString()
    }

    internal fun readStringContent(): Token {
        val sb = StringBuilder()
        val position = makeSourcePosition()
        // A quoted string ends on its line: a line break in it is where it was left open.
        while (currentChar() !in setOf('"', '$', '\n', null)) {
            sb.append(readChar(isDecodeSurrogatePair = true))
            advanceChar()
        }
        try {
            return Token(TokenType.StringLiteral, sb.toString(), position, makeSourcePosition())
        } finally {
            backward()
        }
    }

    internal fun readMultilineStringContent(): Token {
        val sb = StringBuilder()
        val position = makeSourcePosition()
        while (currentChar() !in setOf('"', '$', null)) {
            sb.append(currentChar())
            advanceChar()
        }
        try {
            return Token(TokenType.StringLiteral, sb.toString(), position, makeSourcePosition())
        } finally {
            backward()
        }
    }

    fun readToken(): Token {
        frontendBudget?.chargeToken(makeSourcePosition())
        while (currentChar() != null) {
            val c = currentChar()!!
            try {
                when (mode.last()) {
                    Mode.Main -> when {
                        c in setOf('\n') -> return Token(TokenType.NewLine, c.toString(), makeSourcePosition(), makeNextCharSourcePosition())
                        c.isWhitespace() -> continue
                        c.isDigit() -> return readNumber()
                        c in setOf('(', ')', '[', ']') -> return Token(TokenType.Operator, c.toString(), makeSourcePosition(), makeNextCharSourcePosition())
                        c in setOf('+', '-', '*', '/', '%') -> {
                            val position = makeSourcePosition()
                            if (nextChar() == '=') {
                                advanceChar()
                                return Token(TokenType.Symbol, "$c=", position, makeNextCharSourcePosition())
                            }
                            when (val withNextChar = "$c${nextChar()}") {
                                "++", "--" -> {
                                    advanceChar()
                                    return Token(TokenType.Operator, withNextChar, position, makeNextCharSourcePosition())
                                }

                                "->" -> {
                                    advanceChar()
                                    return Token(TokenType.Symbol, withNextChar, position, makeNextCharSourcePosition())
                                }

                                "//" -> {
//                                    advanceChar()
                                    val s = readLine()
                                    if (isParseComment) {
                                        return Token(TokenType.Comment, s, position, makeNextCharSourcePosition())
                                    }
                                    continue // discard
                                }

                                "/*" -> {
//                                    advanceChar()
                                    val s = readBlockComment()
                                    if (isParseComment) {
                                        return Token(TokenType.Comment, s, position, makeNextCharSourcePosition())
                                    }
                                    continue // discard
                                }
                            }
                            return Token(TokenType.Operator, c.toString(), position, makeNextCharSourcePosition())
                        }

                        c in setOf('|', '&') -> {
                            val position = makeSourcePosition()
                            when (val withNextChar = "$c${nextChar()}") {
                                "||", "&&" -> {
                                    advanceChar()
                                    return Token(TokenType.Operator, withNextChar, position, makeNextCharSourcePosition())
                                }
                            }
//                        return Token(TokenType.Operator, c.toString(), position)
                            throw ParseException(position = makeSourcePosition(), message = "Operator `$c` is not supported")
                        }

                        c in setOf('.', '?') -> {
                            val position = makeSourcePosition()
                            when (val withNextChar = "$c${nextChar()}") {
                                "?.", "?:" -> {
                                    advanceChar()
                                    return Token(TokenType.Operator, withNextChar, position, makeNextCharSourcePosition())
                                }
                                ".." -> {
                                    var op = withNextChar
                                    advanceChar()
                                    if (nextChar() == '<') {
                                        advanceChar()
                                        op += "<"
                                    }
                                    return Token(TokenType.Operator, op, position, makeNextCharSourcePosition())
                                }
                            }
                            if (c == '.') {
                                return Token(TokenType.Operator, c.toString(), position, makeNextCharSourcePosition())
                            }
                            return Token(TokenType.Symbol, c.toString(), position, makeNextCharSourcePosition())
                        }

                        c in setOf('<', '>', '=', '!') -> {
                            val position = makeSourcePosition()
                            val token = if (nextChar() == '=') {
                                advanceChar()
                                if ((c == '=' || c == '!') && nextChar() == '=') {
                                    advanceChar()
                                    "$c=="
                                } else {
                                    "$c="
                                }
                            } else {
                                "$c"
                            }
                            if (token == "=") {
                                return Token(TokenType.Symbol, token, position, makeNextCharSourcePosition())
                            } else {
                                return Token(TokenType.Operator, token, position, makeNextCharSourcePosition())
                            }
                        }

                        c == '\'' -> {
                            val position = makeSourcePosition()
                            advanceChar()
                            val char = readChar(isDecodeSurrogatePair = false).first()
                            if (advanceChar() != '\'') {
                                throw ParseException(position = makeSourcePosition(), message = "Invalid char literal")
                            }
                            return Token(TokenType.Char, char, position, makeSourcePosition())
                        }

                        c == '"' -> {
                            val position = makeSourcePosition()
                            return if (nextChar() == '"' && nextChar(howMany = 2) == '"') {
                                advanceChar()
                                advanceChar()
                                Token(TokenType.Symbol, "\"\"\"", position, makeNextCharSourcePosition())
                            } else {
                                Token(TokenType.Symbol, "$c", position, makeNextCharSourcePosition())
                            }
                        }

                        c in setOf(':', ',', '{', '}', '@') -> return Token(
                            TokenType.Symbol,
                            c.toString(),
                            makeSourcePosition(),
                            makeNextCharSourcePosition(),
                        )

                        c in setOf(';') -> return Token(TokenType.Semicolon, c.toString(), makeSourcePosition(), makeNextCharSourcePosition())
                        c.isIdentifierChar() -> {
                            val position = makeSourcePosition()
                            val identifier = readIdentifier()
                            return Token(
                                TokenType.Identifier,
                                identifier,
                                position,
                                makeNextCharSourcePosition(),
                            )
                        }
                    }

                    Mode.QuotedString -> return when {
                        c == '$' && nextChar() == '{' -> {
                            val position = makeSourcePosition()
                            advanceChar()
                            Token(TokenType.Symbol, "\${", position, makeNextCharSourcePosition())
                        }
                        c == '$' -> {
                            val position = makeSourcePosition()
                            if (advanceChar() != '"') {
                                val identifier = readFieldIdentifier()
                                Token(
                                    TokenType.StringFieldIdentifier,
                                    identifier,
                                    position,
                                    makeNextCharSourcePosition(),
                                )
                            } else {
                                backward()
                                Token(TokenType.StringLiteral, "$", position, makeNextCharSourcePosition())
                            }
                        }
                        c == '"' -> Token(TokenType.Symbol, "$c", makeSourcePosition(), makeNextCharSourcePosition())
                        c == '\n' -> Token(TokenType.NewLine, "$c", makeSourcePosition(), makeNextCharSourcePosition())
                        else -> readStringContent()
                    }

                    Mode.MultilineString -> return when {
                        c == '$' && nextChar() == '{' -> {
                            val position = makeSourcePosition()
                            advanceChar()
                            Token(TokenType.Symbol, "\${", position, makeNextCharSourcePosition())
                        }
                        c == '$' -> {
                            val position = makeSourcePosition()
                            if (advanceChar() != '"') {
                                val identifier = readFieldIdentifier()
                                Token(
                                    TokenType.StringFieldIdentifier,
                                    identifier,
                                    position,
                                    makeNextCharSourcePosition(),
                                )
                            } else {
                                backward()
                                Token(TokenType.StringLiteral, "$", position, makeNextCharSourcePosition())
                            }
                        }
                        c == '"' && nextChar() == '"' && nextChar(howMany = 2) == '"' ->
                            Token(TokenType.Symbol, "\"\"\"", makeSourcePosition(), makeSourcePosition()).let {
                                advanceChar()
                                advanceChar()
                                it.copy(endExclusive = makeNextCharSourcePosition())
                            }
                        c == '"' -> Token(TokenType.StringLiteral, "$c", makeSourcePosition(), makeNextCharSourcePosition())
                        else -> readMultilineStringContent()
                    }
                }
            } finally {
                advanceChar()
            }
        }
        return Token(TokenType.EOF, '\u0000', makeSourcePosition(), makeSourcePosition())
    }

    /**
     * For testing use only
     */
    fun readAllTokens(): List<Token> {
        val result = mutableListOf<Token>()
        do {
            val t = readToken()
            result += t
        } while (t.type != TokenType.EOF)
        return result
    }

    enum class Mode {
        Main, QuotedString, MultilineString
    }
}

@OptIn(ExperimentalStdlibApi::class) // this opt-in is only for logging
fun hexToUtf8String(code: Int): String {
    log.v { "hexToUtf8String(${code.toHexString()})" }
    // convert to bytes according to https://en.wikipedia.org/wiki/UTF-8#Encoding
    val bytes = when {
        code <= 0x007F -> byteArrayOf(code.toByte())
        code <= 0x07FF -> byteArrayOf(
            ((code shr 6) or 0b110_00000).toByte(),
            ((code and 0b00_111111) or 0b10_000000).toByte()
        )
        code <= 0xFFFF -> byteArrayOf(
            ((code shr 12) or 0b1110_0000).toByte(),
            (((code shr 6) and 0b111111) or 0b10_000000).toByte(),
            ((code and 0b111111) or 0b10_000000).toByte(),
        )
        code <= 0x10FFFF -> byteArrayOf(
            ((code shr 18) or 0b11110_000).toByte(),
            (((code shr 12) and 0b111111) or 0b10_000000).toByte(),
            (((code shr 6) and 0b111111) or 0b10_000000).toByte(),
            ((code and 0b111111) or 0b10_000000).toByte(),
        )
        else -> throw RuntimeException("Unsupported unicode character \\u${code.toHexString()}")
    }
    return bytes.decodeToString()
}
