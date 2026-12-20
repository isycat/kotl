package com.sunnychung.lib.multiplatform.kotlite.model

data class Token(val type: TokenType, val value: Any, val position: SourcePosition, val endExclusive: SourcePosition) {
    constructor(type: TokenType, value: Any, position: SourcePosition) : this(type, value, position, position.copy(index = position.index + value.toString().length))
}

/** The token as a reader of the source names it: "`)`", "a line break", "the end of the script". */
fun Token.described(): String = when (type) {
    TokenType.EOF -> "the end of the script"
    TokenType.NewLine -> "a line break"
    else -> "`$value`"
}

/** What a token of [this] type is to a reader of the source: "a name", "a number". */
fun TokenType.described(): String = when (this) {
    TokenType.Identifier -> "a name"
    TokenType.Integer, TokenType.Long, TokenType.Float, TokenType.Double, TokenType.UInt, TokenType.ULong, TokenType.LongMinMagnitude -> "a number"
    TokenType.Char -> "a character"
    TokenType.StringLiteral, TokenType.StringFieldIdentifier -> "a string"
    TokenType.NewLine -> "a line break"
    TokenType.Semicolon -> "`;`"
    TokenType.EOF -> "the end of the script"
    TokenType.Operator -> "an operator"
    TokenType.Symbol -> "a symbol"
    TokenType.Comment -> "a comment"
    TokenType.Unknown -> "something else"
}
