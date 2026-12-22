package com.sunnychung.lib.multiplatform.kotlite

import com.sunnychung.lib.multiplatform.kotlite.error.ExpectTokenMismatchException
import com.sunnychung.lib.multiplatform.kotlite.error.ParseException
import com.sunnychung.lib.multiplatform.kotlite.error.UnexpectedTokenException
import com.sunnychung.lib.multiplatform.kotlite.extension.removeAfterIndex
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.IntegerNode
import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.AsOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.AssignmentNode
import com.sunnychung.lib.multiplatform.kotlite.model.BinaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.BlockNode
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanNode
import com.sunnychung.lib.multiplatform.kotlite.model.BreakNode
import com.sunnychung.lib.multiplatform.kotlite.model.CatchNode
import com.sunnychung.lib.multiplatform.kotlite.model.CharNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstanceInitializerNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassMemberReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassModifier
import com.sunnychung.lib.multiplatform.kotlite.model.ClassParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.ClassPrimaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.ConstructorDelegationKind
import com.sunnychung.lib.multiplatform.kotlite.model.ContinueNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoWhileNode
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleNode
import com.sunnychung.lib.multiplatform.kotlite.model.FloatNode
import com.sunnychung.lib.multiplatform.kotlite.model.UIntNode
import com.sunnychung.lib.multiplatform.kotlite.model.ULongNode
import com.sunnychung.lib.multiplatform.kotlite.model.ElvisOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.EnumEntryNode
import com.sunnychung.lib.multiplatform.kotlite.model.ForNode
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendBudgetTracker
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendLimits
import com.sunnychung.lib.multiplatform.kotlite.model.DeclarationsNode
import com.sunnychung.lib.multiplatform.kotlite.model.DestructuringDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.SearchFunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionBodyFormat
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallArgumentNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.IfNode
import com.sunnychung.lib.multiplatform.kotlite.model.ImportDirectiveNode
import com.sunnychung.lib.multiplatform.kotlite.model.IndexOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.InfixFunctionCallNode
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinFileNode
import com.sunnychung.lib.multiplatform.kotlite.model.LabelNode
import com.sunnychung.lib.multiplatform.kotlite.model.KPropertyNode
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.LongNode
import com.sunnychung.lib.multiplatform.kotlite.model.NavigationNode
import com.sunnychung.lib.multiplatform.kotlite.model.NullNode
import com.sunnychung.lib.multiplatform.kotlite.model.PackageHeaderNode
import com.sunnychung.lib.multiplatform.kotlite.model.CallableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyAccessorsNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyModifier
import com.sunnychung.lib.multiplatform.kotlite.model.ReturnNode
import com.sunnychung.lib.multiplatform.kotlite.model.ScopeType
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SecondaryConstructorNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringFieldIdentifierNode
import com.sunnychung.lib.multiplatform.kotlite.model.StringLiteralNode
import com.sunnychung.lib.multiplatform.kotlite.model.StringNode
import com.sunnychung.lib.multiplatform.kotlite.model.ThrowNode
import com.sunnychung.lib.multiplatform.kotlite.model.Token
import com.sunnychung.lib.multiplatform.kotlite.model.TokenType
import com.sunnychung.lib.multiplatform.kotlite.model.described
import com.sunnychung.lib.multiplatform.kotlite.model.TryNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeAliasDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeVariance
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode
import com.sunnychung.lib.multiplatform.kotlite.model.ValueParameterDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.VariableReferenceNode
import com.sunnychung.lib.multiplatform.kotlite.model.VisibilityModifier
import com.sunnychung.lib.multiplatform.kotlite.model.WhenConditionNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenEntryNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhenSubjectNode
import com.sunnychung.lib.multiplatform.kotlite.model.WhileNode

val VISIBILITY_MODIFIERS = setOf("public", "internal", "private", "protected")

val ACCEPTED_MODIFIERS = setOf(
    "open", "override", "operator", "vararg", "enum", "abstract", "infix", "nullaware", "data", "sealed",
    "const", "lateinit", "companion", "value", "tailrec", "inline", "crossinline", "noinline",
) + VISIBILITY_MODIFIERS

/** Soft modifier keywords that may also appear as variable/parameter names when not preceding a declaration. */
private val SOFT_MODIFIERS = ACCEPTED_MODIFIERS

/** Kotlin's hard keywords, which name nothing a script declares. */
private val HARD_KEYWORDS = setOf(
    "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is", "null",
    "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when",
    "while",
)

/** What a declaration a modifier is written before can start with. */
private val DECLARATION_STARTS = setOf("class", "interface", "object", "fun", "val", "var", "typealias") + ACCEPTED_MODIFIERS

/**
 * Reference grammar: https://kotlinlang.org/spec/syntax-and-grammar.html#grammar-rule-expression
 */
open class Parser(protected val lexer: Lexer) {
    private var frontendBudget: FrontendBudgetTracker? = lexer.frontendBudget

    constructor(lexer: Lexer, frontendLimits: FrontendLimits) : this(lexer) {
        if (!frontendLimits.isUnlimited) {
            val tracker = lexer.frontendBudget ?: FrontendBudgetTracker(frontendLimits).also {
                lexer.attachFrontendBudget(it)
            }
            frontendBudget = tracker
        }
    }

    internal val allTokens = mutableListOf<Token>()
    internal val tokenCharIndexes = mutableListOf<Int>()

    internal var currentToken: Token

    private val literalPositionSet = mutableSetOf<Int>()
    private val literalOffsetStack = mutableListOf<Int>()

    /** The source offsets of the number literals parsed as code, outside strings and comments. */
    val literalPositions: Set<Int> get() = literalPositionSet

    private fun recordLiteralPosition(offset: Int) {
        if (literalPositionSet.add(offset)) {
            literalOffsetStack += offset
        }
    }

    /**
     * Current token index
     */
    internal var tokenIndex = 0

    init {
//        log.v { "Tokens = $allTokens" }
        tokenCharIndexes += lexer.currentCursor()
        currentToken = readToken()
        tokenIndex = 0
    }

    internal fun readToken(): Token {
        if (tokenIndex + 1 < allTokens.size) {
            return allTokens[tokenIndex + 1]
        } else if (allTokens.lastOrNull()?.type == TokenType.EOF) {
            throw IndexOutOfBoundsException()
        }
        return lexer.readToken().also {
            currentToken = it
            allTokens += it
            tokenCharIndexes += lexer.currentCursor()
            ++tokenIndex
        }
    }

    private fun peekNextToken(): Token {
        val originalTokenIndex = tokenIndex
        val t = try {
            readToken()
        } catch (e: Throwable) {
            Token(TokenType.Unknown, "", lexer.makeSourcePosition())
        }
        resetTokenToIndex(originalTokenIndex)
        return t
    }

    private fun peekNextNonNLToken(): Token {
        val originalTokenIndex = tokenIndex
        val t = try {
            var next = readToken()
            while (next.type == TokenType.NewLine) {
                next = readToken()
            }
            next
        } catch (e: Throwable) {
            Token(TokenType.Unknown, "", lexer.makeSourcePosition())
        }
        resetTokenToIndex(originalTokenIndex)
        return t
    }

    private fun lastToken() = allTokens[tokenIndex - 1]

    internal fun resetTokenToIndex(index: Int) {
        val charCutoff = tokenCharIndexes[index]
        while (literalOffsetStack.isNotEmpty() && literalOffsetStack.last() >= charCutoff) {
            literalPositionSet.remove(literalOffsetStack.removeLast())
        }
        tokenIndex = index
        currentToken = allTokens[index]
        lexer.resetCursorTo(tokenCharIndexes[index + 1]) // cursor pointing to start of next token
        // discard already read tokens, because they are invalid after changing mode
        allTokens.removeAfterIndex(index)
        tokenCharIndexes.removeAfterIndex(index + 1)
    }

    private fun switchMode(mode: Lexer.Mode) {
        lexer.switchToMode(mode)
    }

    private fun exitMode() {
        lexer.switchToPreviousMode()
    }

    fun eat(tokenType: TokenType): Token {
        if (currentToken.type != tokenType) throw ExpectTokenMismatchException(tokenType.described(), currentToken.position)
        log.v { "ate $tokenType: ${currentToken.value}" }
        val t = currentToken
        if (t.type != TokenType.EOF) {
            currentToken = readToken()
        }
        return t
    }

    fun eat(tokenType: TokenType, value: Any): Token {
        if (currentToken.type != tokenType || currentToken.value != value) throw ExpectTokenMismatchException("`$value`", currentToken.position)
        log.v { "ate $tokenType $value" }
        val t = currentToken
        currentToken = readToken()
        return t
    }

    fun isCurrentToken(type: TokenType, value: Any) =
        currentToken.type == type && currentToken.value == value

    fun currentTokenExcludingNL(isResetIndex: Boolean = true): Token {
        val originalTokenIndex = tokenIndex
        var t: Token = currentToken
        while (t.type == TokenType.NewLine) {
            t = readToken()
        }
        if (isResetIndex) {
            resetTokenToIndex(originalTokenIndex)
        }
        return t
    }

    fun isCurrentTokenLabel(): Boolean {
        val t = currentToken
        if (t.type != TokenType.Identifier || (t.value as String) in HARD_KEYWORDS) return false
        return parseAndRollback {
            try {
                val next1 = readToken()
                val next2 = readToken()

                next1.`is`(TokenType.Symbol, "@") &&
                    areTokensConsecutive(t, next1) &&
                    (!areTokensConsecutive(next1, next2) ||
                        next2.`is`(TokenType.Symbol, "{") ||
                        (next2.type == TokenType.Identifier && next2.value in setOf("for", "while", "do")))
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun currentTokenExcludingLabel(isResetIndex: Boolean = true): Token {
        val originalTokenIndex = tokenIndex
        var t: Token = currentToken
        while (t.type == TokenType.Identifier && peekNextToken().`is`(TokenType.Symbol, "@") && areTokensConsecutive(t, peekNextToken())) {
            readToken()
            t = readToken()
        }
        if (isResetIndex) {
            resetTokenToIndex(originalTokenIndex)
        }
        return t
    }

    fun isCurrentTokenExcludingNL(type: TokenType, value: Any): Boolean {
        val t = currentTokenExcludingNL()
        return t.type == type && t.value == value
    }

    fun isLastToken(type: TokenType, value: Any): Boolean {
        val t = lastToken()
        return t.type == type && t.value == value
    }

    fun repeatedNL() {
        while (currentToken.type == TokenType.NewLine) {
            eat(TokenType.NewLine)
        }
    }

    fun semi() {
        if (currentToken.type == TokenType.Semicolon) {
            eat(TokenType.Semicolon)
        } else {
            eat(TokenType.NewLine)
        }
        repeatedNL()
    }

    /**
     * semis:
     *     ';' | NL {';' | NL}
     */
    fun semis() {
        if (currentToken.type == TokenType.Semicolon) {
            eat(TokenType.Semicolon)
        } else {
            eat(TokenType.NewLine)
            while (currentToken.type in setOf(TokenType.Semicolon, TokenType.NewLine)) {
                eat(currentToken.type)
            }
        }
    }

    fun isSemi(): Boolean {
        return currentToken.type in setOf(TokenType.Semicolon, TokenType.NewLine)
    }

    fun userDefinedIdentifier(): String {
        val name = eat(TokenType.Identifier)
        return notKeyword(name.value as String, name.position)
    }

    /** [name], which a script declares at [position]: never one of Kotlin's keywords. */
    private fun notKeyword(name: String, position: SourcePosition): String {
        if (name in HARD_KEYWORDS) throw ParseException(position = position, message = "`$name` is a keyword: choose another name")
        return name
    }

    /** The furthest failure a rule swallowed to try another reading: where source that cannot be read most likely goes wrong. */
    private var furthestFailure: ParseException? = null

    /** Records [failure], which a rule swallows to try another reading, unless no other reading avoids it. */
    private fun swallow(failure: ParseException) {
        if (failure.isFinal) throw failure
        if ((failure.position?.index ?: -1) > (furthestFailure?.position?.index ?: -1)) furthestFailure = failure
    }

    fun label(): LabelNode {
        val identifier = eat(TokenType.Identifier)
        val at = eat(TokenType.Symbol, "@")
        if (!areTokensConsecutive(identifier, at)) {
            throw ExpectTokenMismatchException("`@`", identifier.position.let {
                it.copy(col = it.col + (identifier.value as String).length)
            })
        }
        repeatedNL()
        return LabelNode(position = identifier.position, label = identifier.value as String)
    }

    fun <T> tryParse(operation: () -> T): T? {
        val originalIndex = tokenIndex
        val modeStackLastIndex = lexer.mode.lastIndex
        return try {
            operation()
        } catch (failure: ParseException) {
            swallow(failure)
            resetTokenToIndex(originalIndex)
            lexer.mode.removeAfterIndex(modeStackLastIndex)
            null
        }
    }

    /** [read] one level deeper in the frontend budget, where there is one: what recurses here without an expression or block of its own. */
    private inline fun <T> nested(read: () -> T): T {
        val budget = frontendBudget ?: return read()
        budget.enterNesting(currentToken.position)
        try {
            return read()
        } finally {
            budget.exitNesting()
        }
    }

    fun <T> parseAndRollback(operation: () -> T): T {
        val originalIndex = tokenIndex
        val modeStackLastIndex = lexer.mode.lastIndex
        return try {
            operation()
        } finally {
            resetTokenToIndex(originalIndex)
            lexer.mode.removeAfterIndex(modeStackLastIndex)
        }
    }

    fun parenthesizedExpression(): ASTNode {
        eat(TokenType.Operator, "(")
        val node = expression()
        eat(TokenType.Operator, ")")
        return node
    }

    /**
     * unaryPrefix:
     *     annotation
     *     | label
     *     | (prefixUnaryOperator {NL})
     */
    fun unaryPrefix(): ASTNode? { // TODO complete
        if (currentToken.type == TokenType.Operator && currentToken.value in setOf("++", "--", "-", "+", "!")) {
            val t = eat(TokenType.Operator)
            return when (t.value) {
                "++", "--" -> UnaryOpNode(position = t.position, operator = "pre${t.value}", node = null)
                else -> UnaryOpNode(position = t.position, operator = t.value as String, node = null)
            }
        } else if (isCurrentTokenLabel()) {
            return label()
        }
        return null
    }

    /**
     *
     * prefixUnaryExpression:
     *     {unaryPrefix} postfixUnaryExpression
     *
     */
    private fun literalRadixOf(token: Token): Int {
        val code = lexer.code
        val start = token.position.index
        val end = token.endExclusive.index
        if (start >= 0 && start + 1 < end && start + 1 < code.length && code[start] == '0') {
            return when (code[start + 1]) {
                'x', 'X' -> 16
                'b', 'B' -> 2
                else -> 10
            }
        }
        return 10
    }

    private fun hasExplicitLongSuffix(token: Token): Boolean {
        val code = lexer.code
        val end = token.endExclusive.index
        return end > token.position.index && end - 1 < code.length && code[end - 1] == 'L'
    }

    private fun isPostfixSuffixStarter(token: Token): Boolean = when {
        token.type == TokenType.Operator && token.value in setOf(".", "?.", "(", "[", "++", "--", "!") -> true
        token.type == TokenType.Symbol && token.value == "{" -> true
        else -> false
    }

    fun prefixUnaryExpression(): ASTNode {
        val nodes = mutableListOf<UnaryOpNode>()
        var label: LabelNode? = null
        do {
            val curr = unaryPrefix()
            if (curr is UnaryOpNode) {
                if (nodes.isNotEmpty()) {
                    nodes.last().node = curr
                }
                nodes += curr
            } else if (curr is LabelNode) {
                label = curr
            }
        } while (curr != null)
        // Kotlin signed minimum literals: `-2147483648` is Int.MIN_VALUE and `-9223372036854775808[L]` is Long.MIN_VALUE.
        if (nodes.isNotEmpty() && nodes.last().operator == "-") {
            val t = currentToken
            val next = peekNextToken()
            if (!isPostfixSuffixStarter(next)) {
                if (t.type == TokenType.LongMinMagnitude) {
                    eat(TokenType.LongMinMagnitude)
                    recordLiteralPosition(t.position.index)
                    val folded = LongNode(t.position, Long.MIN_VALUE, radix = 10, hasExplicitLongSuffix = t.value as Boolean)
                    nodes.removeAt(nodes.lastIndex)
                    return if (nodes.isNotEmpty()) {
                        nodes.last().node = folded
                        nodes.first()
                    } else {
                        folded
                    }
                } else if (t.type == TokenType.Long && t.value == 2147483648L && literalRadixOf(t) == 10 && !hasExplicitLongSuffix(t)) {
                    eat(TokenType.Long)
                    recordLiteralPosition(t.position.index)
                    val folded = IntegerNode(t.position, Int.MIN_VALUE, radix = 10)
                    nodes.removeAt(nodes.lastIndex)
                    return if (nodes.isNotEmpty()) {
                        nodes.last().node = folded
                        nodes.first()
                    } else {
                        folded
                    }
                }
            }
        }
        val expr = postfixUnaryExpression(label = label)
        if (nodes.isNotEmpty()) {
            nodes.last().node = expr
            return nodes.first()
        } else {
            return expr
        }
    }

    /**
     * postfixUnaryExpression:
     *     primaryExpression {postfixUnarySuffix}
     */
    fun postfixUnaryExpression(label: LabelNode? = null): ASTNode {
        var result = primaryExpression(label) // TODO complete expression
        while (currentTokenExcludingNL().type in setOf(TokenType.Operator, TokenType.Symbol) || isCurrentTokenLabel()) {
            val newResult = postfixUnarySuffix(result)
            if (newResult == result) break
            result = newResult
        }
        return result
    }

    /**
     * navigationSuffix:
     *     memberAccessOperator {NL} (simpleIdentifier | parenthesizedExpression | 'class')
     *
     * memberAccessOperator:
     *     ({NL} '.')
     *     | ({NL} safeNav)
     *     | '::'
     *
     * safeNav:
     *     QUEST_NO_WS '.'
     *
     * QUEST_NO_WS:
     *     '?'
     *
     */
    fun navigationSuffix(subject: ASTNode): NavigationNode {
        repeatedNL()
        val operator = eat(TokenType.Operator)
        if (operator.value !in setOf(".", "?.")) {
            throw UnexpectedTokenException(operator)
        }
        repeatedNL()
        val memberExpression = if (isCurrentToken(TokenType.Operator, "(")) {
            /*
                Use case: https://discuss.kotlinlang.org/t/how-is-parser-able-to-process-function-calls-on-objects-like-a-foo/25579/7

                fun getMember() : Int.() -> Int = { this + 1 }

                fun main() {
                    println(42.(getMember())())
                }

                This will only be supported AFTER lambda is supported
             */
            throw UnsupportedOperationException("Lambda is not supported")
//            parenthesizedExpression()
        } else {
            val t = eat(TokenType.Identifier)
            ClassMemberReferenceNode(position = t.position, t.value as String) // any better node?
        }
        return NavigationNode(operator.position, subject, operator.value as String, memberExpression)
    }

    /**
     * indexingSuffix:
     *     '['
     *     {NL}
     *     expression
     *     {{NL} ',' {NL} expression}
     *     [{NL} ',']
     *     {NL}
     *     ']'
     */
    fun indexingSuffix(subject: ASTNode): IndexOpNode {
        val expressions = mutableListOf<ASTNode>()
        var hasEatenComma = false
        val t = eat(TokenType.Operator, "[")
        repeatedNL()
        expressions += expression()
        repeatedNL()
        if (isCurrentToken(TokenType.Symbol, ",")) {
            eat(TokenType.Symbol, ",")
            hasEatenComma = true
            repeatedNL()
        }
        while (!isCurrentToken(TokenType.Operator, "]")) {
            if (!hasEatenComma) throw ExpectTokenMismatchException("`,`", currentToken.position)
            expressions += expression()
            hasEatenComma = false
            repeatedNL()
            if (isCurrentToken(TokenType.Symbol, ",")) {
                eat(TokenType.Symbol, ",")
                hasEatenComma = true
                repeatedNL()
            }
        }
        eat(TokenType.Operator, "]")
        return IndexOpNode(position = t.position, subject = subject, arguments = expressions)
    }

    /**
     * postfixUnarySuffix:
     *     postfixUnaryOperator
     *     | typeArguments
     *     | callSuffix
     *     | indexingSuffix
     *     | navigationSuffix
     */
    fun postfixUnarySuffix(subject: ASTNode): ASTNode {
        val originalTokenIndex = tokenIndex
        val t = currentToken
        when (val op = t.value as? String) { // TODO complete
            "[" -> return indexingSuffix(subject)
            "++", "--" -> { eat(TokenType.Operator, op); return UnaryOpNode(t.position, subject, "post$op") }
            "!" -> { // this rule prevents conflict with consecutive boolean "Not" operators
                val nextToken = peekNextToken()
                if (nextToken.type == TokenType.Operator && nextToken.value == "!") {
                    eat(TokenType.Operator, op)
                    eat(TokenType.Operator, op)
                    return UnaryOpNode(t.position, subject, "!!")
                }
            }
            "(", "{", "<" -> try {
                return callSuffix(subject)
            } catch (failure: ParseException) {
                swallow(failure)
                resetTokenToIndex(originalTokenIndex)
            }
        }
        if (isDoubleColonAt(t)) {
            return callableReference(receiver = null, boundReceiver = subject)
        }
        if (t.`is`(TokenType.Symbol, "?") && isDoubleColonAt(peekNextToken()) && subject is VariableReferenceNode) {
            eat(TokenType.Symbol, "?")
            return callableReference(receiver = TypeNode(subject.position, subject.variableName, null, isNullable = true))
        }
        if (isCurrentTokenLabel()) {
            try {
                return callSuffix(subject)
            } catch (failure: ParseException) {
                swallow(failure)
                resetTokenToIndex(originalTokenIndex)
            }
        }
        when (currentTokenExcludingNL().value) {
            ".", "?." -> return navigationSuffix(subject)
        }
        return subject
    }

    /**
     * callSuffix:
     *     [typeArguments] (([valueArguments] annotatedLambda) | valueArguments)
     */
    fun callSuffix(subject: ASTNode): FunctionCallNode {
        val position = currentToken.position
        val arguments = mutableListOf<FunctionCallArgumentNode>()
        val typeArguments = if (isCurrentToken(TokenType.Operator, "<")) {
            typeArguments()
        } else emptyList()
        if (isCurrentToken(TokenType.Operator, "(")) {
            arguments += valueArguments()
        }
        val label = if (isCurrentTokenLabel()) {
            label()
        } else null
        if (isCurrentToken(TokenType.Symbol, "{")) {
            val lambda = lambdaLiteral(label = label)
            arguments += FunctionCallArgumentNode(
                position = lambda.position,
                index = arguments.size,
                value = lambda
            )
        } else if (label != null) {
            throw ExpectTokenMismatchException("`{`", currentToken.position)
        }
        return FunctionCallNode(
            function = subject,
            arguments = arguments,
            declaredTypeArguments = typeArguments,
            position = position
        )
    }

    /**
     * valueArguments:
     *     '(' {NL} [valueArgument {{NL} ',' {NL} valueArgument} [{NL} ','] {NL}] ')'
     *
     */
    fun valueArguments(): List<FunctionCallArgumentNode> {
        val arguments = mutableListOf<FunctionCallArgumentNode>()
        var isLastTokenComma = false
        eat(TokenType.Operator, "(")
        repeatedNL()
        while (!isCurrentToken(TokenType.Operator, ")")) {
            if (arguments.isNotEmpty()) {
                if (!isLastTokenComma) throw ExpectTokenMismatchException("`,` or `)`", currentToken.position)
            }
            arguments += valueArgument(index = arguments.size)
            repeatedNL()
            isLastTokenComma = false
            if (isCurrentToken(TokenType.Symbol, ",")) {
                eat(TokenType.Symbol, ",")
                repeatedNL()
                isLastTokenComma = true
            }
        }
        eat(TokenType.Operator, ")")
        return arguments
    }

    /**
     * valueArgument:
     *     [annotation]
     *     {NL}
     *     [simpleIdentifier {NL} '=' {NL}]
     *     ['*']
     *     {NL}
     *     expression
     */
    fun valueArgument(index: Int): FunctionCallArgumentNode {
        repeatedNL()
        val t = currentToken
        val name = if (peekNextToken().type == TokenType.Symbol && peekNextToken().value == "=") {
            val name = userDefinedIdentifier()
            eat(TokenType.Symbol, "=")
            name
        } else null
        repeatedNL()
        val isSpread = if (isCurrentToken(TokenType.Operator, "*")) {
            eat(TokenType.Operator, "*")
            repeatedNL()
            true
        } else false
        val value = expression()
        return FunctionCallArgumentNode(position = t.position, index = index, name = name, value = value, isSpread = isSpread)
    }

    /**
     * assignableExpression:
     *     prefixUnaryExpression
     *     | parenthesizedAssignableExpression
     */
    fun assignableExpression(): ASTNode {
        val currentToken = currentToken
        when (currentToken.type) {
            TokenType.Operator -> {
                if (currentToken.value == "(") {
                    return parenthesizedExpression()
                }
            }
            else -> return prefixUnaryExpression()
        }
        throw UnexpectedTokenException(currentToken)
    }

    /**
     * ifExpression:
     *     'if'
     *     {NL}
     *     '('
     *     {NL}
     *     expression
     *     {NL}
     *     ')'
     *     {NL}
     *     (controlStructureBody | ([controlStructureBody] {NL} [';'] {NL} 'else' {NL} (controlStructureBody | ';')) | ';')
     *
     */
    fun ifExpression(): ASTNode = nested { readIfExpression() }

    private fun readIfExpression(): ASTNode {
        val t = eat(TokenType.Identifier, "if")
        repeatedNL()
        eat(TokenType.Operator, "(")
        repeatedNL()
        val condition = expression()
        repeatedNL()
        eat(TokenType.Operator, ")")
        repeatedNL()
        val trueBlock = if (isCurrentToken(TokenType.Semicolon, ";") || isCurrentToken(TokenType.Identifier, "else")) {
            null
        } else {
            controlStructureBody(ScopeType.If)
        }
        var hasEatSemicolonAfterCondition = if (isCurrentToken(TokenType.Semicolon, ";")) {
            eat(TokenType.Semicolon, ";")
            true
        } else false
        val falseBlock = if (isCurrentTokenExcludingNL(TokenType.Identifier, "else")) {
            repeatedNL()
            eat(TokenType.Identifier, "else")
            repeatedNL()
            if (isCurrentToken(TokenType.Semicolon, ";")) {
                eat(TokenType.Semicolon, ";")
                null
            } else {
                controlStructureBody(ScopeType.If)
            }
        } else null
        if (trueBlock == null && falseBlock == null) {
            if (!hasEatSemicolonAfterCondition) throw ExpectTokenMismatchException("`;`", lastToken().position)
        }
        return IfNode(position = t.position, condition = condition, trueBlock = trueBlock, falseBlock = falseBlock)
    }

    fun stringContentOrExpression(addNode: (ASTNode) -> Unit) {
        when (currentToken.type) {
            TokenType.StringLiteral -> {
                val t = eat(TokenType.StringLiteral)
                addNode(StringLiteralNode(t.position, t.value as String))
            }
            TokenType.StringFieldIdentifier -> {
                val t = eat(TokenType.StringFieldIdentifier)
                addNode(StringFieldIdentifierNode(t.position, t.value as String))
            }
            TokenType.Symbol -> {
                if (currentToken.value == "\${") {
                    switchMode(Lexer.Mode.Main)
                    eat(TokenType.Symbol, "\${")
                    repeatedNL()
                    addNode(expression())
                    repeatedNL()
                    exitMode() // switch mode before reading next token
                    eat(TokenType.Symbol, "}")
                } else {
                    throw UnexpectedTokenException(currentToken)
                }
            }
            else -> throw UnexpectedTokenException(currentToken)
        }
    }

    /**
     *
     * lineStringLiteral:
     *     '"' {lineStringContent | lineStringExpression} '"'
     *
     * lineStringContent:
     *     LineStrText
     *     | LineStrEscapedChar
     *     | LineStrRef
     *
     * lineStringExpression:
     *     '${'
     *     {NL}
     *     expression
     *     {NL}
     *     '}'
     *
     */
    fun lineStringLiteral(): ASTNode {
        val nodes = mutableListOf<ASTNode>()
        switchMode(Lexer.Mode.QuotedString) // switch mode before reading next token
        val t = eat(TokenType.Symbol, "\"")
        while (!isCurrentToken(TokenType.Symbol, "\"")) {
            if (currentToken.type == TokenType.NewLine || currentToken.type == TokenType.EOF) {
                throw ParseException(position = t.position, message = "This string is not closed: end it with `\"`", isFinal = true)
            }
            stringContentOrExpression { nodes += it }
        }
        exitMode()
        eat(TokenType.Symbol, "\"")
        return StringNode(t.position, nodes)
    }

    /**
     * multiLineStringLiteral:
     *     '"""' {multiLineStringContent | multiLineStringExpression | '"'} TRIPLE_QUOTE_CLOSE
     *
     * multiLineStringContent:
     *     MultiLineStrText
     *     | '"'
     *     | MultiLineStrRef
     *
     * multiLineStringExpression:
     *     '${'
     *     {NL}
     *     expression
     *     {NL}
     *     '}'
     */
    fun multiLineStringLiteral(): ASTNode {
        val nodes = mutableListOf<ASTNode>()
        switchMode(Lexer.Mode.MultilineString) // switch mode before reading next token
        val t = eat(TokenType.Symbol, "\"\"\"")
        while (!isCurrentToken(TokenType.Symbol, "\"\"\"")) {
            stringContentOrExpression { nodes += it }
        }
        exitMode()
        eat(TokenType.Symbol, "\"\"\"")
        return StringNode(t.position, nodes)
    }

    /**
     * stringLiteral:
     *     lineStringLiteral
     *     | multiLineStringLiteral
     *
     */
    fun stringLiteral(): ASTNode {
        if (currentToken.type != TokenType.Symbol) throw UnexpectedTokenException(currentToken)
        return when (currentToken.value) {
            "\"" -> lineStringLiteral()
            "\"\"\"" -> multiLineStringLiteral()
            else -> throw UnexpectedTokenException(currentToken)
        }
    }

    /**
     * lambdaLiteral:
     *     '{'
     *     {NL}
     *     [[lambdaParameters] {NL} '->' {NL}]
     *     statements
     *     {NL}
     *     '}'
     *
     * lambdaParameters:
     *     lambdaParameter {{NL} ',' {NL} lambdaParameter} [{NL} ',']
     *
     * lambdaParameter:
     *     variableDeclaration
     *     | (multiVariableDeclaration [{NL} ':' {NL} type])
     *
     */
    fun lambdaLiteral(label: LabelNode? = null): LambdaLiteralNode = nested { readLambdaLiteral(label) }

    private fun readLambdaLiteral(label: LabelNode?): LambdaLiteralNode {
        val parameters = mutableListOf<FunctionValueParameterNode>()
        val destructuredParameters = mutableListOf<ASTNode>()

        val position = eat(TokenType.Symbol, "{").position
        repeatedNL()

        val originalIndex = tokenIndex
        val modeStackLastIndex = lexer.mode.lastIndex
        try {
            var hasEatenComma = false
            while (!isCurrentTokenExcludingNL(TokenType.Symbol, "->")) {
                if (parameters.isNotEmpty() && !hasEatenComma) {
                    throw ExpectTokenMismatchException("`,`", currentToken.position)
                }
                val t = currentToken
                // `{ (a, b), c -> }`: a destructured parameter is held under a name no script can write.
                val names = if (currentToken.type == TokenType.Operator && currentToken.value == "(") multiVariableDeclaration() else null
                val (name, type) = if (names != null) {
                    val holder = "parameter$${t.position.index}"
                    destructuredParameters += destructured(t.position, holder, names)
                    holder to if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
                        repeatedNL()
                        eat(TokenType.Symbol, ":")
                        repeatedNL()
                        type()
                    } else {
                        null
                    }
                } else {
                    variableDeclaration()
                }
                parameters += FunctionValueParameterNode(
                    position = t.position,
                    name = name,
                    declaredType = type,
                    modifiers = emptySet(),
                    defaultValue = null,
                )
                if (isCurrentTokenExcludingNL(TokenType.Symbol, ",")) {
                    repeatedNL()
                    eat(TokenType.Symbol, ",")
                    repeatedNL()
                    hasEatenComma = true
                }
            }
            eat(TokenType.Symbol, "->")
            repeatedNL()
        } catch (failure: ParseException) {
            swallow(failure)
            resetTokenToIndex(originalIndex)
            lexer.mode.removeAfterIndex(modeStackLastIndex)
            parameters.clear()
            destructuredParameters.clear()
        }

        val statements = destructuredParameters + statements()

        repeatedNL()
        eat(TokenType.Symbol, "}")

        return LambdaLiteralNode(
            position = position,
            declaredValueParameters = parameters,
            body = BlockNode(statements, position, ScopeType.FunctionBlock, FunctionBodyFormat.Lambda),
            label = label,
        )
    }

    /**
     *
     * functionLiteral:
     *     lambdaLiteral
     *     | anonymousFunction
     *
     */
    fun functionLiteral(label: LabelNode? = null) = lambdaLiteral(label = label)

    /**
     * catchBlock:
     *     'catch'
     *     {NL}
     *     '('
     *     {annotation}
     *     simpleIdentifier
     *     ':'
     *     type
     *     [{NL} ',']
     *     ')'
     *     {NL}
     *     block
     *
     */
    fun catchBlock(): CatchNode {
        val t = eat(TokenType.Identifier, "catch")
        repeatedNL()
        eat(TokenType.Operator, "(")
        val valueName = userDefinedIdentifier()
        eat(TokenType.Symbol, ":")
        val type = type(isTryParenthesizedType = false)
        eat(TokenType.Operator, ")")
        repeatedNL()
        val catchBlock = block(ScopeType.Catch)
        return CatchNode(position = t.position, valueName = valueName, catchType = type, block = catchBlock)
    }

    /**
     * finallyBlock:
     *     'finally' {NL} block
     *
     */
    fun finallyBlock(): BlockNode {
        eat(TokenType.Identifier, "finally")
        repeatedNL()
        return block(ScopeType.Finally)
    }

    /**
     * tryExpression:
     *     'try' {NL} block (
     *         ( ({NL} catchBlock {{NL} catchBlock}) [{NL} finallyBlock] )
     *         |
     *         ({NL} finallyBlock)
     *     )
     *
     */
    fun tryExpression(): TryNode {
        val t = eat(TokenType.Identifier, "try")
        repeatedNL()
        val mainBlock = block(ScopeType.Try)
        repeatedNL()
        val catchNodes = mutableListOf<CatchNode>()
        if (currentToken.`is`(TokenType.Identifier, "catch")) {
            while (currentTokenExcludingNL().`is`(TokenType.Identifier, "catch")) {
                repeatedNL()
                catchNodes += catchBlock()
            }
        } else {
            if (!currentToken.`is`(TokenType.Identifier, "finally")) {
                throw ExpectTokenMismatchException("`catch` or `finally`", currentToken.position)
            }
        }
        val finallyBlock = if (currentTokenExcludingNL().`is`(TokenType.Identifier, "finally")) {
            repeatedNL()
            finallyBlock()
        } else null
        return TryNode(
            position = t.position,
            mainBlock = mainBlock,
            catchBlocks = catchNodes,
            finallyBlock = finallyBlock,
        )
    }

    /**
     * whenSubject:
     *     '(' [{annotation} {NL} 'val' {NL} variableDeclaration {NL} '=' {NL}] expression ')'
     *
     */
    fun whenSubject(): WhenSubjectNode {
        val t = eat(TokenType.Operator, "(")
        var valueDeclaration: Pair<String, TypeNode?>? = null
        repeatedNL()
        if (currentToken.`is`(TokenType.Identifier, "val")) {
            eat(TokenType.Identifier, "val")
            repeatedNL()
            valueDeclaration = variableDeclaration()
            repeatedNL()
            eat(TokenType.Symbol, "=")
            repeatedNL()
        }
        val expr = expression()
        repeatedNL()
        eat(TokenType.Operator, ")")
        return WhenSubjectNode(
            position = t.position,
            valueName = valueDeclaration?.first,
            declaredType = valueDeclaration?.second,
            value = expr,
        )
    }

    /**
     * whenCondition:
     *     expression
     *     | rangeTest
     *     | typeTest
     *
     * rangeTest:
     *     inOperator {NL} expression
     *
     * typeTest:
     *     isOperator {NL} type
     *
     */
    fun whenCondition(): WhenConditionNode {
        // TODO: rangeTest
        if (
            currentToken.`is`(TokenType.Identifier, "is")
            || (currentToken.`is`(TokenType.Operator, "!") && peekNextToken().`is`(TokenType.Identifier, "is"))
        ) {
            val isNegate = if (currentToken.`is`(TokenType.Operator, "!")) {
                eat(TokenType.Operator, "!")
                true
            } else {
                false
            }
            val t = eat(TokenType.Identifier, "is")
            repeatedNL()
            val type = type()
            return WhenConditionNode(
                position = t.position,
                testType = WhenConditionNode.TestType.TypeTest,
                isNegateResult = isNegate,
                expression = type,
            )
        } else if (
            currentToken.`is`(TokenType.Identifier, "in")
            || (currentToken.`is`(TokenType.Operator, "!") && peekNextToken().`is`(TokenType.Identifier, "in"))
        ) {
            val isNegate = if (currentToken.`is`(TokenType.Operator, "!")) {
                eat(TokenType.Operator, "!")
                true
            } else {
                false
            }
            val t = eat(TokenType.Identifier, "in")
            repeatedNL()
            val expr = expression()
            return WhenConditionNode(
                position = t.position,
                testType = WhenConditionNode.TestType.RangeTest,
                isNegateResult = isNegate,
                expression = expr,
            )
        } else {
            val t = currentToken
            val expr = expression()
            return WhenConditionNode(
                position = t.position,
                testType = WhenConditionNode.TestType.Regular,
                isNegateResult = false,
                expression = expr,
            )
        }
    }

    /**
     *
     * whenEntry:
     *     (whenCondition {{NL} ',' {NL} whenCondition} [{NL} ','] {NL} '->' {NL} controlStructureBody [semi])
     *     | ('else' {NL} '->' {NL} controlStructureBody [semi])
     *
     */
    fun whenEntry(): WhenEntryNode {
        val t = currentToken
        val conditions = if (t.`is`(TokenType.Identifier, "else")) {
            eat(TokenType.Identifier, "else")
            repeatedNL()
            eat(TokenType.Symbol, "->")
            repeatedNL()
            emptyList()
        } else {
            buildList {
                var hasComma = false
                do {
                    if (isNotEmpty() && !hasComma) {
                        throw ExpectTokenMismatchException("`,`", currentToken.position)
                    }
                    add(whenCondition())
                    repeatedNL()
                    hasComma = false
                    if (currentToken.`is`(TokenType.Symbol, ",")) {
                        eat(TokenType.Symbol, ",")
                        repeatedNL()
                        hasComma = true
                    }
                } while (!isCurrentToken(TokenType.Symbol, "->"))
                eat(TokenType.Symbol, "->")
                repeatedNL()
            }
        }
        repeatedNL()
        val body = controlStructureBody(ScopeType.WhenBody)
        if (isSemi()) {
            semi()
        }
        return WhenEntryNode(
            position = t.position,
            conditions = conditions,
            body = body,
        )
    }

    /**
     * whenExpression:
     *     'when'
     *     {NL}
     *     [whenSubject]
     *     {NL}
     *     '{'
     *     {NL}
     *     {whenEntry {NL}}
     *     {NL}
     *     '}'
     */
    fun whenExpression(): WhenNode {
        val t = eat(TokenType.Identifier, "when")
        repeatedNL()
        val subject = if (currentToken.`is`(TokenType.Operator, "(")) {
            whenSubject().also { repeatedNL() }
        } else null
        eat(TokenType.Symbol, "{")
        repeatedNL()
        val entries = mutableListOf<WhenEntryNode>()
        while (!isCurrentTokenExcludingNL(TokenType.Symbol, "}")) {
            entries += whenEntry()
            repeatedNL()
        }
        eat(TokenType.Symbol, "}")
        return WhenNode(
            position = t.position,
            subject = subject,
            entries = entries,
        )
    }

    /**
     * primaryExpression:
     *     parenthesizedExpression
     *     | simpleIdentifier
     *     | literalConstant
     *     | stringLiteral
     *     | callableReference
     *     | functionLiteral
     *     | objectLiteral
     *     | collectionLiteral
     *     | thisExpression
     *     | superExpression
     *     | ifExpression
     *     | whenExpression
     *     | tryExpression
     *     | jumpExpression
     */
    fun primaryExpression(label: LabelNode? = null): ASTNode {
        val currentToken = currentToken
        when (currentToken.type) {
            TokenType.Operator -> {
                if (currentToken.value == "(") {
                    return parenthesizedExpression()
                }
                if (isDoubleColonAt(currentToken)) return callableReference(receiver = null)
            }
            TokenType.Integer -> {
                eat(TokenType.Integer)
                recordLiteralPosition(currentToken.position.index)
                return IntegerNode(currentToken.position, currentToken.value as Int, radix = literalRadixOf(currentToken))
            }
            TokenType.Long -> {
                eat(TokenType.Long)
                recordLiteralPosition(currentToken.position.index)
                return LongNode(
                    currentToken.position,
                    currentToken.value as Long,
                    radix = literalRadixOf(currentToken),
                    hasExplicitLongSuffix = hasExplicitLongSuffix(currentToken),
                )
            }
            TokenType.Float -> {
                eat(TokenType.Float)
                recordLiteralPosition(currentToken.position.index)
                return FloatNode(currentToken.position, currentToken.value as Float)
            }
            TokenType.Double -> {
                eat(TokenType.Double)
                recordLiteralPosition(currentToken.position.index)
                return DoubleNode(currentToken.position, currentToken.value as Double)
            }
            TokenType.UInt -> {
                eat(TokenType.UInt)
                recordLiteralPosition(currentToken.position.index)
                return UIntNode(currentToken.position, currentToken.value as UInt, radix = literalRadixOf(currentToken))
            }
            TokenType.ULong -> {
                eat(TokenType.ULong)
                recordLiteralPosition(currentToken.position.index)
                return ULongNode(currentToken.position, currentToken.value as ULong, radix = literalRadixOf(currentToken))
            }
            TokenType.LongMinMagnitude -> {
                throw ParseException(position = currentToken.position, message = "Long literal `9223372036854775808` is out of range.")
            }
            TokenType.Char -> {
                eat(TokenType.Char)
                return CharNode(currentToken.position, currentToken.value as Char)
            }
            TokenType.Identifier -> {
                when (currentToken.value) {
                    "throw", "return", "break", "continue" -> return jumpExpression()
                    "if" -> return ifExpression()
                    "when" -> return whenExpression()
                    "try" -> return tryExpression()

                    // literal
                    "true" -> { eat(TokenType.Identifier); return BooleanNode(currentToken.position, true) }
                    "false" -> { eat(TokenType.Identifier); return BooleanNode(currentToken.position, false) }
                    "null" -> { eat(TokenType.Identifier); return NullNode }
                }

                val t = eat(TokenType.Identifier)
                if (t.value == "super" && isCurrentToken(TokenType.Operator, "<")) {
                    val superType = tryParse {
                        eat(TokenType.Operator, "<")
                        repeatedNL()
                        val ty = type()
                        repeatedNL()
                        eat(TokenType.Operator, ">")
                        ty
                    }
                    if (superType != null) {
                        return VariableReferenceNode(t.position, "super", superQualifier = superType)
                    }
                }
                return VariableReferenceNode(t.position, t.value as String)
            }
            TokenType.Symbol -> {
                when (currentToken.value) {
                    "\"", "\"\"\"" -> return stringLiteral()
                    "{" -> return functionLiteral(label = label)
                    ":" -> if (isDoubleColonAt(currentToken)) return callableReference(receiver = null)
                }
            }
            // TODO other token types
            else -> Unit
        }
        throw UnexpectedTokenException(currentToken)
    }

    /**
     * disjunction:
     *     conjunction {{NL} '||' {NL} conjunction}
     */
    fun disjunction(): ASTNode {
        var n = conjunction()
        while (isCurrentTokenExcludingNL(TokenType.Operator, "||")) {
            repeatedNL()
            val t = eat(TokenType.Operator, "||")
            repeatedNL()
            val n2 = conjunction()
            n = BinaryOpNode(position = t.position, node1 = n, node2 = n2, operator = "||")
        }
        return n
    }

    /**
     * conjunction:
     *     equality {{NL} '&&' {NL} equality}
     */
    fun conjunction(): ASTNode {
        var n = equality()
        while (isCurrentTokenExcludingNL(TokenType.Operator, "&&")) {
            repeatedNL()
            val t = eat(TokenType.Operator, "&&")
            repeatedNL()
            val n2 = equality()
            n = BinaryOpNode(position = t.position, node1 = n, node2 = n2, operator = "&&")
        }
        return n
    }

    /**
     * equality:
     *     comparison {equalityOperator {NL} comparison}
     */
    fun equality(): ASTNode {
        var n = comparison()
        while (currentToken.type == TokenType.Operator && currentToken.value in setOf("!=", "!==", "==", "===")) {
            val t = eat(TokenType.Operator)
            repeatedNL()
            val n2 = comparison()
            n = BinaryOpNode(position = t.position, node1 = n, node2 = n2, operator = t.value as String)
        }
        return n
    }

    /**
     * comparison:
     *     genericCallLikeComparison {comparisonOperator {NL} genericCallLikeComparison}
     *
     */
    fun comparison(): ASTNode {
        var n = infixOperation()
        while (currentToken.type == TokenType.Operator && currentToken.value in setOf("<", ">", "<=", ">=")) {
            val t = eat(TokenType.Operator)
            repeatedNL()
            val n2 = infixOperation()
            n = BinaryOpNode(position = t.position, node1 = n, node2 = n2, operator = t.value as String)
        }
        return n
    }

    /**
     * infixOperation:
     *     elvisExpression {(inOperator {NL} elvisExpression) | (isOperator {NL} type)}
     *
     * isOperator:
     *     'is'
     *     | NOT_IS
     *
     * NOT_IS:
     *     '!is' (Hidden | NL)
     *
     */
    fun infixOperation(): ASTNode {
        var n = elvisExpression()
        while (
            (currentToken.type == TokenType.Identifier && currentToken.value in setOf("is"))
            || (currentToken.`is`(TokenType.Operator, "!") && peekNextToken().`is`(TokenType.Identifier, "is"))
            || (currentToken.type == TokenType.Identifier && currentToken.value in setOf("in"))
            || (currentToken.`is`(TokenType.Operator, "!") && peekNextToken().`is`(TokenType.Identifier, "in"))
        ) {
            val token = currentToken
            val operatorName = if (currentToken.type == TokenType.Identifier) {
                eat(TokenType.Identifier).value as String
            } else {
                eat(TokenType.Operator, "!")
                "!${eat(TokenType.Identifier).value}"
            }
            repeatedNL()
            val n2 = if (operatorName.contains("is")) {
                type(isParseDottedIdentifiers = true, isIncludeLastIdentifierAsTypeName = true)
            } else {
                elvisExpression()
            }
            n = InfixFunctionCallNode(position = token.position, node1 = n, node2 = n2, functionName = operatorName)
        }
        return n
    }

    /**
     * elvisExpression:
     *     infixFunctionCall {{NL} elvis {NL} infixFunctionCall}
     *
     * elvis:
     *     QUEST_NO_WS ':'
     */
    fun elvisExpression(): ASTNode {
        var n = infixFunctionCall()
        while (isCurrentTokenExcludingNL(TokenType.Operator, "?:")) {
            repeatedNL()
            val t = eat(TokenType.Operator, "?:")
            repeatedNL()
            val n2 = infixFunctionCall()
            n = ElvisOpNode(position = t.position, primaryNode = n, fallbackNode = n2)
        }
        return n
    }

    /**
     * infixFunctionCall:
     *     rangeExpression {simpleIdentifier {NL} rangeExpression}
     */
    fun infixFunctionCall(): ASTNode {
        var n = rangeExpression()
        while (currentToken.type == TokenType.Identifier && currentToken.value !in setOf("else", "is", "!is", "in", "!in", "val", "var", "fun", "class", "for", "while", "do")) {
            val t = eat(TokenType.Identifier)
            repeatedNL()
            val n2 = rangeExpression()
            n = InfixFunctionCallNode(position = t.position, node1 = n, node2 = n2, functionName = t.value as String)
        }
        return n
    }

    /**
     * rangeExpression:
     *     additiveExpression {('..' | '..<') {NL} additiveExpression}
     *
     */
    fun rangeExpression(): ASTNode {
        var n = additiveExpression()
        while (currentToken.type == TokenType.Operator && currentToken.value in setOf("..", "..<")) {
            val t = eat(TokenType.Operator)
            repeatedNL()
            val n2 = additiveExpression()
            n = BinaryOpNode(position = t.position, node1 = n, node2 = n2, operator = t.value as String)
        }
        return n
    }

    /**
     *
     * additiveExpression:
     *     multiplicativeExpression {additiveOperator {NL} multiplicativeExpression}
     *
     */
    fun additiveExpression(): ASTNode {
        var node = multiplicativeExpression() // TODO fix order
        while (currentToken.type == TokenType.Operator && currentToken.value in setOf("+", "-")) {
            val t = currentToken
            eat(TokenType.Operator)
            node = BinaryOpNode(t.position, node, multiplicativeExpression(), t.value.toString())
        }
        return node
    }

    /**
     *
     *
     * multiplicativeExpression:
     *     asExpression {multiplicativeOperator {NL} asExpression}
     *
     *
     */
    fun multiplicativeExpression(): ASTNode {
        var node = asExpression() // TODO fix order
        while (currentToken.type == TokenType.Operator && currentToken.value in setOf("*", "/", "%")) {
            val t = currentToken
            eat(TokenType.Operator)
            node = BinaryOpNode(t.position, node, asExpression(), t.value.toString())
        }
        return node
    }

    /**
     *
     *
     * asExpression:
     *     prefixUnaryExpression {{NL} asOperator {NL} type}
     *
     *
     */
    fun asExpression(): ASTNode {
        fun isCurrentTokenExcludingNLAnAsOperator(): Boolean {
            val token = currentTokenExcludingNL()
            return token.`is`(TokenType.Identifier, "as") || token.`is`(TokenType.Identifier, "as?")
        }

        var node = prefixUnaryExpression()
        while (isCurrentTokenExcludingNLAnAsOperator()) {
            repeatedNL()
            val t = currentToken
            val isNullable = if (isCurrentToken(TokenType.Identifier, "as?")) {
                eat(TokenType.Identifier, "as?")
                true
            } else {
                eat(TokenType.Identifier, "as")
                false
            }
            repeatedNL()
            val type = type()
            node = AsOpNode(position = t.position, isNullable = isNullable, expression = node, type = type)
        }
        return node
    }

    /**
     * expression:
     *     disjunction
     */
    fun expression(): ASTNode {
        val budget = frontendBudget ?: return disjunction()
        val pos = currentToken.position
        budget.chargeAstNode(pos)
        budget.enterNesting(pos)
        return try {
            disjunction()
        } finally {
            budget.exitNesting()
        }
    }

    /**
     * jumpExpression:
     *     ('throw' {NL} expression)
     *     | (('return' | RETURN_AT) [expression])
     *     | 'continue'
     *     | CONTINUE_AT
     *     | 'break'
     *     | BREAK_AT
     */
    fun jumpExpression(): ASTNode {
        val t = eat(TokenType.Identifier)
        when (t.value) {
            "throw" -> {
                repeatedNL()
                val expr = expression()
                return ThrowNode(position = t.position, value = expr)
            }
            "return" -> {
                var label = if (currentToken.`is`(TokenType.Symbol, "@")
                    && peekNextToken().type == TokenType.Identifier
                    && areTokensConsecutive(t, currentToken, peekNextToken())
                ) {
                    eat(TokenType.Symbol, "@")
                    eat(TokenType.Identifier).value as String
                } else ""
                val expr = if (!isSemi() &&
                    !isCurrentToken(TokenType.Symbol, "}") &&
                    !isCurrentToken(TokenType.Identifier, "else") &&
                    !isCurrentToken(TokenType.Operator, ")") &&
                    currentToken.type != TokenType.EOF
                ) {
                    expression()
                } else null
                return ReturnNode(position = t.position, value = expr, returnToLabel = label, returnToAddress = "")
            }
            "break" -> {
                val label = if (currentToken.`is`(TokenType.Symbol, "@")
                    && peekNextToken().type == TokenType.Identifier
                    && areTokensConsecutive(t, currentToken, peekNextToken())
                ) {
                    eat(TokenType.Symbol, "@")
                    eat(TokenType.Identifier).value as String
                } else ""
                return BreakNode(t.position, label, "")
            }
            "continue" -> {
                val label = if (currentToken.`is`(TokenType.Symbol, "@")
                    && peekNextToken().type == TokenType.Identifier
                    && areTokensConsecutive(t, currentToken, peekNextToken())
                ) {
                    eat(TokenType.Symbol, "@")
                    eat(TokenType.Identifier).value as String
                } else ""
                return ContinueNode(t.position, label, "")
            }
        }
        TODO(t.value.toString())
    }

    /**
     * block:
     *     '{'
     *     {NL}
     *     statements
     *     {NL}
     *     '}'
     */
    fun block(type: ScopeType): BlockNode {
        val position = currentToken.position
        val budget = frontendBudget
        budget?.chargeAstNode(position)
        budget?.enterNesting(position)
        return try {
            eat(TokenType.Symbol, "{")
            repeatedNL()
            val statements = statements()
            repeatedNL()
            eat(TokenType.Symbol, "}")
            BlockNode(statements, position, type, FunctionBodyFormat.Block)
        } finally {
            budget?.exitNesting()
        }
    }

    /**
     * controlStructureBody
     * (used by forStatement, whileStatement, doWhileStatement, ifExpression, whenEntry)
     *   : block
     *   | statement
     *   ;
     */
    fun controlStructureBody(type: ScopeType): BlockNode {
        return if (isCurrentToken(TokenType.Symbol, "{")) {
            block(type)
        } else {
            val position = currentToken.position
            BlockNode(listOf(statement()), position, type, FunctionBodyFormat.Statement)
        }
    }

    /**
     * typeArguments:
     *     '<'
     *     {NL}
     *     typeProjection
     *     {{NL} ',' {NL} typeProjection}
     *     [{NL} ',']
     *     {NL}
     *     '>'
     *
     * typeProjection:
     *     ([typeProjectionModifiers] type)
     *     | '*'
     */
    fun typeProjection(): TypeNode {
        var variance = TypeVariance.INVARIANT
        if (currentToken.type == TokenType.Identifier && (currentToken.value == "in" || currentToken.value == "out")) {
            val next = peekNextNonNLToken()
            if (next.type == TokenType.Identifier || next.`is`(TokenType.Operator, "(")) {
                variance = if (currentToken.value == "out") TypeVariance.OUT else TypeVariance.IN
                eat(TokenType.Identifier)
                repeatedNL()
            }
        }
        val t = type()
        return if (variance != TypeVariance.INVARIANT) {
            t.withVariance(variance)
        } else {
            t
        }
    }

    fun typeArguments(): List<TypeNode> {
        val arguments = mutableListOf<TypeNode>()
        eat(TokenType.Operator, "<")
        repeatedNL()
        arguments += typeProjection()
        repeatedNL()
        while (!isCurrentToken(TokenType.Operator, ">")) {
            eat(TokenType.Symbol, ",")
            repeatedNL()
            arguments += typeProjection()
            repeatedNL()
        }
        if (isCurrentToken(TokenType.Symbol, ",")) {
            eat(TokenType.Symbol, ",")
            repeatedNL()
        }
        eat(TokenType.Operator, ">")
        return arguments
    }

    /**
     * typeParameter:
     *     [typeParameterModifiers] {NL} simpleIdentifier [{NL} ':' {NL} type]
     *
     */
    fun typeParameter(): TypeParameterNode {
        repeatedNL()
        val t = currentToken
        var variance = TypeVariance.INVARIANT
        var isReified = false
        while (currentToken.type == TokenType.Identifier && currentToken.value in setOf("reified", "in", "out")) {
            val next = peekNextNonNLToken()
            if (next.type != TokenType.Identifier) break
            when (currentToken.value) {
                "reified" -> {
                    if (isReified) throw ParseException(position = currentToken.position, message = "Duplicate `reified` modifier")
                    isReified = true
                }
                "in" -> {
                    if (variance != TypeVariance.INVARIANT) throw ParseException(position = currentToken.position, message = "Conflicting variance modifiers")
                    variance = TypeVariance.IN
                }
                "out" -> {
                    if (variance != TypeVariance.INVARIANT) throw ParseException(position = currentToken.position, message = "Conflicting variance modifiers")
                    variance = TypeVariance.OUT
                }
            }
            eat(TokenType.Identifier)
            repeatedNL()
        }
        val name = userDefinedIdentifier()
        val typeUpperBound = if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
            repeatedNL()
            eat(TokenType.Symbol, ":")
            repeatedNL()
            type()
        } else null
        return TypeParameterNode(
            position = t.position,
            name = name,
            typeUpperBound = typeUpperBound,
            variance = variance,
            isReified = isReified,
        )
    }

    /**
     * typeParameters:
     *     '<'
     *     {NL}
     *     typeParameter
     *     {{NL} ',' {NL} typeParameter}
     *     [{NL} ',']
     *     {NL}
     *     '>'
     *
     */
    fun typeParameters(): List<TypeParameterNode> {
        val parameters = mutableListOf<TypeParameterNode>()
        eat(TokenType.Operator, "<")
        repeatedNL()
        parameters += typeParameter()
        repeatedNL()
        while (!isCurrentToken(TokenType.Operator, ">")) {
            eat(TokenType.Symbol, ",")
            repeatedNL()
            parameters += typeParameter()
            repeatedNL()
        }
        if (isCurrentToken(TokenType.Symbol, ",")) {
            eat(TokenType.Symbol, ",")
            repeatedNL()
        }
        eat(TokenType.Operator, ">")
        return parameters
    }

    /**
     * nullableType:
     *     (typeReference | parenthesizedType) {NL} (quest {quest})
     *
     * quest:
     *     QUEST_NO_WS
     *     | QUEST_WS
     *
     * typeReference:
     *     userType
     *     | 'dynamic'
     *
     * userType:
     *     simpleUserType {{NL} '.' {NL} simpleUserType}
     *
     * simpleUserType:
     *     simpleIdentifier [{NL} typeArguments]
     *
     */
    fun typeReference(isParseDottedIdentifiers: Boolean = false, isIncludeLastIdentifierAsTypeName: Boolean = false): TypeNode {
        if (isCurrentToken(TokenType.Operator, "*")) {
            val t = eat(TokenType.Operator, "*")
            return TypeNode(t.position, "*", null, false)
        }

        var cursorPosBeforeLastDot: Int? = null
        val nameB = StringBuilder()
        val t = eat(TokenType.Identifier)
        nameB.append(t.value as String)
        while (isParseDottedIdentifiers && isCurrentTokenExcludingNL(TokenType.Operator, ".")) {
            cursorPosBeforeLastDot = tokenIndex
            repeatedNL()
            eat(TokenType.Operator, ".")
            nameB.append(".")
            repeatedNL()
            if (currentToken.type == TokenType.Identifier) {
                nameB.append(eat(TokenType.Identifier).value as String)
            } else {
                resetTokenToIndex(cursorPosBeforeLastDot)
                break
            }
        }
        val name = nameB.toString()
        val argument = if (isCurrentTokenExcludingNL(TokenType.Operator, "<")) {
            typeArguments()
        } else null
        val isNullable = if (isCurrentTokenExcludingNL(TokenType.Symbol, "?")) {
            repeatedNL()
            eat(TokenType.Symbol, "?")
            true
        } else false
        if (!isIncludeLastIdentifierAsTypeName && argument == null && !isNullable && cursorPosBeforeLastDot != null) {
            resetTokenToIndex(cursorPosBeforeLastDot)
            return TypeNode(t.position, name.substringBeforeLast("."), argument, isNullable)
        }
        return TypeNode(t.position, name, argument, isNullable)
    }

    /**
     * functionType:
     *     [receiverType {NL} '.' {NL}]
     *     functionTypeParameters
     *     {NL}
     *     '->'
     *     {NL}
     *     type
     *
     * functionTypeParameters:
     *     '('
     *     {NL}
     *     [parameter | type]
     *     {{NL} ',' {NL} (parameter | type)}
     *     [{NL} ',']
     *     {NL}
     *     ')'
     *
     */
    fun functionType(): FunctionTypeNode {
        frontendBudget?.chargeAstNode(currentToken.position)
        val typeParameters = mutableListOf<TypeNode>()
        val receiverType = if (!currentToken.`is`(TokenType.Operator, "(")) {
            receiverTypeOrIdentifier().first
        } else null
        val t = eat(TokenType.Operator, "(")
        repeatedNL()
        var hasEatenComma = false
        while (!isCurrentTokenExcludingNL(TokenType.Operator, ")")) {
            if (typeParameters.isNotEmpty() && !hasEatenComma) {
                throw ExpectTokenMismatchException("`,`", currentToken.position)
            }

            val originalTokenIndex = tokenIndex
            try {
                eat(TokenType.Identifier)
                repeatedNL()
                eat(TokenType.Symbol, ":")
                repeatedNL()
            } catch (failure: ParseException) {
                swallow(failure)
                resetTokenToIndex(originalTokenIndex)
            }

            typeParameters += type()
            repeatedNL()
            if (isCurrentToken(TokenType.Symbol, ",")) {
                eat(TokenType.Symbol, ",")
                repeatedNL()
                hasEatenComma = true
            }
        }
        eat(TokenType.Operator, ")")

        repeatedNL()
        eat(TokenType.Symbol, "->")
        repeatedNL()
        val returnType = type()

        return FunctionTypeNode(
            position = t.position,
            receiverType = receiverType,
            parameterTypes = typeParameters,
            returnType = returnType,
            isNullable = false,
        )
    }

    /**
     * parenthesizedType:
     *     '('
     *     {NL}
     *     type
     *     {NL}
     *     ')'
     *
     * nullableType:
     *     (typeReference | parenthesizedType) {NL} (quest {quest})
     *
     */
    fun nullableParenthesizedType(): TypeNode {
        eat(TokenType.Operator, "(")
        repeatedNL()
        val type = type(isTryParenthesizedType = false)
        repeatedNL()
        eat(TokenType.Operator, ")")
        val isNullable = if (isCurrentTokenExcludingNL(TokenType.Symbol, "?")) {
            repeatedNL()
            eat(TokenType.Symbol, "?")
            true
        } else false
        return type.copy(isNullable)
    }

    /**
     * type:
     *     [typeModifiers] (functionType | parenthesizedType | nullableType | typeReference | definitelyNonNullableType)
     *
     */
    fun type(isTryParenthesizedType: Boolean = true, isParseDottedIdentifiers: Boolean = true, isIncludeLastIdentifierAsTypeName: Boolean = true): TypeNode {
        val budget = frontendBudget
        val startPos = currentToken.position
        budget?.chargeAstNode(startPos)
        budget?.enterNesting(startPos)
        try {
            val originalTokenIndex = tokenIndex
            if (currentToken.type == TokenType.Identifier) {
                // Most types are plain references. Reading one first avoids a failed function type, whose exception is
                // costly on every platform, and avoids reading each type argument twice per nesting level.
                val reference = typeReference(isParseDottedIdentifiers = isParseDottedIdentifiers, isIncludeLastIdentifierAsTypeName = isIncludeLastIdentifierAsTypeName)
                // Only a receiver, followed by a dot, can still begin a function type.
                if (!isCurrentToken(TokenType.Operator, ".") && !isCurrentToken(TokenType.Operator, "?.")) return reference
                resetTokenToIndex(originalTokenIndex)
            }
            val lastException: Throwable?
            try {
                return functionType()
            } catch (e: ParseException) {
                swallow(e)
                resetTokenToIndex(originalTokenIndex)
                lastException = e
            }
            return when {
                isCurrentToken(TokenType.Operator, "(") ->
                    if (isTryParenthesizedType) {
                        nullableParenthesizedType()
                    } else {
                        throw lastException!!
                    }
                else -> typeReference(isParseDottedIdentifiers = isParseDottedIdentifiers, isIncludeLastIdentifierAsTypeName = isIncludeLastIdentifierAsTypeName)
            }
        } finally {
            budget?.exitNesting()
        }
    }

    /**
     * variableDeclaration:
     *     {annotation} {NL} simpleIdentifier [{NL} ':' {NL} type]
     *
     */
    /** Whether the `val` or `var` at the current token starts a destructuring: `val (`. */
    private fun peekIsDestructuring(): Boolean = peekNextToken().let { it.type == TokenType.Operator && it.value == "(" }

    /** Whether [token], the current one, and the token after it are `::`, written together. */
    private fun isDoubleColonAt(token: Token): Boolean =
        token.value == ":" && lexer.code.getOrNull(token.position.index + 1) == ':'

    /** `::name`, with optional receiver type or bound expression already read. */
    private fun callableReference(receiver: TypeNode?, boundReceiver: ASTNode? = null): CallableReferenceNode {
        // Inside parentheses the lexer reads a colon as an operator, elsewhere as a symbol.
        val colons = eat(currentToken.type, ":")
        eat(currentToken.type, ":")
        val name = eat(TokenType.Identifier)
        return CallableReferenceNode(
            position = boundReceiver?.position ?: receiver?.position ?: colons.position,
            receiver = receiver,
            name = name.value as String,
            boundReceiver = boundReceiver,
        )
    }

    /** `(a, b: T, _)`: the names a destructuring declares in order, each with its type if one is written. */
    fun multiVariableDeclaration(): List<Pair<String, TypeNode?>> {
        eat(TokenType.Operator, "(")
        repeatedNL()
        val names = mutableListOf(variableDeclaration())
        while (isCurrentTokenExcludingNL(TokenType.Symbol, ",")) {
            repeatedNL()
            eat(TokenType.Symbol, ",")
            repeatedNL()
            names += variableDeclaration()
        }
        repeatedNL()
        eat(TokenType.Operator, ")")
        return names
    }

    /**
     * The declarations a destructuring makes of the value in [holder], as Kotlin defines them: each name is a property
     * initialised with `holder.componentN()`, N its place among [names]; a `_` declares nothing.
     */
    fun destructured(position: SourcePosition, holder: String, names: List<Pair<String, TypeNode?>>, isMutable: Boolean = false) =
        names.mapIndexedNotNull { index, (name, type) ->
            if (name == "_") return@mapIndexedNotNull null
            PropertyDeclarationNode(
                position = position,
                name = name,
                declaredModifiers = emptySet(),
                typeParameters = emptyList(),
                receiver = null,
                declaredType = type,
                isMutable = isMutable,
                initialValue = FunctionCallNode(
                    function = NavigationNode(position, VariableReferenceNode(position, holder), ".", ClassMemberReferenceNode(position, "component${index + 1}")),
                    arguments = emptyList(),
                    declaredTypeArguments = emptyList(),
                    position = position,
                    modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
                ),
            )
        }

    /** `val (a, b) = value` or `var (a, b) = value`. */
    fun destructuringDeclaration(): DestructuringDeclarationNode {
        val t = currentToken
        val isMutable = eat(TokenType.Identifier).value == "var"
        repeatedNL()
        val names = multiVariableDeclaration()
        repeatedNL()
        eat(TokenType.Symbol, "=")
        repeatedNL()
        val value = expression()
        val holder = "destructured$${t.position.index}"
        return DestructuringDeclarationNode(
            position = t.position,
            holder = PropertyDeclarationNode(
                position = t.position,
                name = holder,
                declaredModifiers = emptySet(),
                typeParameters = emptyList(),
                receiver = null,
                declaredType = null,
                isMutable = false,
                initialValue = value,
            ),
            parts = destructured(t.position, holder, names, isMutable),
        )
    }

    fun variableDeclaration(): Pair<String, TypeNode?> {
        val name = userDefinedIdentifier()
        val type = if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
            repeatedNL()
            eat(TokenType.Symbol, ":")
            repeatedNL()
            type()
        } else null
        return name to type
    }

    private fun extractVisibility(modifiers: Set<String>, position: SourcePosition): Pair<VisibilityModifier, Set<String>> {
        val visTokens = modifiers.filter { it in VISIBILITY_MODIFIERS }
        if (visTokens.size > 1) {
            throw ParseException(position = position, message = "Conflicting visibility modifiers: ${visTokens.joinToString(", ")}")
        }
        val visibility = when (visTokens.firstOrNull()) {
            null, "public" -> VisibilityModifier.PUBLIC
            "internal" -> VisibilityModifier.INTERNAL
            "private" -> VisibilityModifier.PRIVATE
            "protected" -> VisibilityModifier.PROTECTED
            else -> VisibilityModifier.PUBLIC
        }
        return visibility to (modifiers - VISIBILITY_MODIFIERS)
    }

    fun Set<String>.toPropertyModifiers(position: SourcePosition = currentToken.position) = this.map {
        when (it) {
            "open" -> PropertyModifier.open
            "override" -> PropertyModifier.override
            "const" -> PropertyModifier.const
            "lateinit" -> PropertyModifier.lateinit
            "abstract" -> PropertyModifier.abstract
            else -> throw ParseException(position = position, message = "Modifier `$it` cannot be applied to properties")
        }
    }.toSet()

    private fun isPropertyGetterAhead(isProcessBody: Boolean, allowLeadingSemi: Boolean): Boolean {
        val saved = tokenIndex
        return try {
            repeatedNL()
            if (allowLeadingSemi && currentToken.type == TokenType.Semicolon) {
                eat(TokenType.Semicolon)
                repeatedNL()
            }
            if (!currentToken.`is`(TokenType.Identifier, "get")) return false
            eat(TokenType.Identifier, "get")
            repeatedNL()
            if (!currentToken.`is`(TokenType.Operator, "(")) return false
            eat(TokenType.Operator, "(")
            repeatedNL()
            if (!currentToken.`is`(TokenType.Operator, ")")) return false
            eat(TokenType.Operator, ")")
            if (!isProcessBody) return true
            repeatedNL()
            if (currentToken.`is`(TokenType.Symbol, ":")) {
                eat(TokenType.Symbol, ":")
                repeatedNL()
                type()
                repeatedNL()
            }
            currentToken.`is`(TokenType.Symbol, "{") || currentToken.`is`(TokenType.Symbol, "=")
        } catch (_: Throwable) {
            false
        } finally {
            resetTokenToIndex(saved)
        }
    }

    private fun isPropertySetterAhead(isProcessBody: Boolean, allowLeadingSemi: Boolean): Boolean {
        val saved = tokenIndex
        return try {
            repeatedNL()
            if (allowLeadingSemi && currentToken.type == TokenType.Semicolon) {
                eat(TokenType.Semicolon)
                repeatedNL()
            }
            if (!currentToken.`is`(TokenType.Identifier, "set")) return false
            eat(TokenType.Identifier, "set")
            repeatedNL()
            if (!currentToken.`is`(TokenType.Operator, "(")) return false
            eat(TokenType.Operator, "(")
            repeatedNL()
            if (currentToken.type != TokenType.Identifier || currentToken.value in HARD_KEYWORDS) return false
            eat(TokenType.Identifier)
            repeatedNL()
            if (currentToken.`is`(TokenType.Symbol, ":")) {
                eat(TokenType.Symbol, ":")
                repeatedNL()
                type()
                repeatedNL()
            }
            if (!currentToken.`is`(TokenType.Operator, ")")) return false
            eat(TokenType.Operator, ")")
            if (!isProcessBody) return true
            repeatedNL()
            if (currentToken.`is`(TokenType.Symbol, ":")) {
                eat(TokenType.Symbol, ":")
                repeatedNL()
                type()
                repeatedNL()
            }
            currentToken.`is`(TokenType.Symbol, "{") || currentToken.`is`(TokenType.Symbol, "=")
        } catch (_: Throwable) {
            false
        } finally {
            resetTokenToIndex(saved)
        }
    }

    /**
     * propertyDeclaration:
     *     [modifiers]
     *     ('val' | 'var')
     *     [{NL} typeParameters]
     *     [{NL} receiverType {NL} '.']
     *     ({NL} (multiVariableDeclaration | variableDeclaration))
     *     [{NL} typeConstraints]
     *     [{NL} (('=' {NL} expression) | propertyDelegate)]
     *     [{NL} ';']
     *     {NL}
     *     (([getter] [{NL} [semi] setter]) | ([setter] [{NL} [semi] getter]))
     *
     *
     */
    fun propertyDeclaration(modifiers: Set<String>, isProcessBody: Boolean = true): PropertyDeclarationNode {
        val (visibility, nonVisModifiers) = extractVisibility(modifiers, currentToken.position)
        val modifiers = nonVisModifiers.toPropertyModifiers(currentToken.position)
        val t = currentToken
        val isMutable = eat(TokenType.Identifier).let {
            when (it.value) {
                "val" -> false
                "var" -> true
                else -> throw UnexpectedTokenException(it)
            }
        }
        repeatedNL()
        val typeParameters = if (currentToken.type == TokenType.Operator && currentToken.value == "<") {
            typeParameters()
        } else emptyList()
        val (receiver, name) = receiverTypeAndIdentifier()
        val type = if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
            repeatedNL()
            eat(TokenType.Symbol, ":")
            repeatedNL()
            type()
        } else null

        val initialValue = if (currentToken.type == TokenType.Symbol && currentToken.value == "=") {
            eat(TokenType.Symbol, "=")
            expression()
        } else {
            null
        }
        // propertyDelegate: 'by' {NL} expression
        val delegate = if (initialValue == null && isCurrentTokenExcludingNL(TokenType.Identifier, "by")) {
            repeatedNL()
            eat(TokenType.Identifier, "by")
            repeatedNL()
            expression()
        } else {
            null
        }
//        repeatedNL() // this would cause the NL before the next statement not recognized

        val accessors = if (delegate == null) {
            when {
                isPropertyGetterAhead(isProcessBody = isProcessBody, allowLeadingSemi = true) -> {
                    repeatedNL()
                    if (isSemi()) semi()
                    repeatedNL()
                    val startPos = currentToken.position
                    val getter = getter(type, isProcessBody)
                    if (type == null && initialValue == null && getter.declaredReturnType == null && getter.body?.format != FunctionBodyFormat.Expression) {
                        throw ParseException(position = startPos, message = "Write the type of `$name`: its getter is not an expression")
                    }
                    val setter = if (isPropertySetterAhead(isProcessBody = isProcessBody, allowLeadingSemi = true)) {
                        repeatedNL()
                        if (isSemi()) semi()
                        repeatedNL()
                        if (type == null && initialValue == null && getter.declaredReturnType == null) {
                            throw ParseException(position = currentToken.position, message = "Write the type of `$name`, which has a setter")
                        }
                        setter(type ?: getter.declaredReturnType, isProcessBody)
                    } else null
                    PropertyAccessorsNode(startPos, type ?: getter.declaredReturnType, getter, setter)
                }
                isPropertySetterAhead(isProcessBody = isProcessBody, allowLeadingSemi = true) -> {
                    repeatedNL()
                    if (isSemi()) semi()
                    repeatedNL()
                    val startPos = currentToken.position
                    if (type == null && initialValue == null) {
                        throw ParseException(position = startPos, message = "Type is needed if there is custom accessor")
                    }
                    val setter = setter(type, isProcessBody)
                    val getter = if (isPropertyGetterAhead(isProcessBody = isProcessBody, allowLeadingSemi = true)) {
                        repeatedNL()
                        if (isSemi()) semi()
                        repeatedNL()
                        getter(type, isProcessBody)
                    } else null
                    PropertyAccessorsNode(startPos, type, getter, setter)
                }
                else -> null
            }
        } else null
        return PropertyDeclarationNode(position = t.position, name = name, declaredModifiers = modifiers, typeParameters = typeParameters, receiver = receiver, declaredType = type, isMutable = isMutable, initialValue = initialValue, accessors = accessors, delegate = delegate, visibility = visibility)
    }

    /**
     * getter:
     *     [modifiers] 'get' [{NL} '(' {NL} ')' [{NL} ':' {NL} type] {NL} functionBody]
     *
     */
    fun getter(type: TypeNode?, isProcessBody: Boolean = true): FunctionDeclarationNode {
        val t = eat(TokenType.Identifier, "get")
        repeatedNL()
        eat(TokenType.Operator, "(")
        repeatedNL()
        eat(TokenType.Operator, ")")
        repeatedNL()
        val explicitType = if (isCurrentToken(TokenType.Symbol, ":")) {
            eat(TokenType.Symbol, ":")
            repeatedNL()
            type().also { repeatedNL() }
        } else null
        val body = if (isProcessBody) functionBody() else dummyBlockNode()
        return FunctionDeclarationNode(position = t.position, name = "get", declaredReturnType = explicitType ?: type, valueParameters = emptyList(), body = body)
    }

    /**
     * setter:
     *     [modifiers] 'set' [{NL} '(' {NL} functionValueParameterWithOptionalType [{NL} ','] {NL} ')' [{NL} ':' {NL} type] {NL} functionBody]
     *
     * functionValueParameterWithOptionalType:
     *     [parameterModifiers] parameterWithOptionalType [{NL} '=' {NL} expression]
     *
     * parameterWithOptionalType:
     *     simpleIdentifier {NL} [':' {NL} type]
     *
     */
    fun setter(type: TypeNode?, isProcessBody: Boolean = true): FunctionDeclarationNode {
        val t = eat(TokenType.Identifier, "set")
        repeatedNL()
        eat(TokenType.Operator, "(")
        repeatedNL()
        val parameterName = userDefinedIdentifier()
        repeatedNL()
        val explicitParamType = if (isCurrentToken(TokenType.Symbol, ":")) {
            eat(TokenType.Symbol, ":")
            repeatedNL()
            type().also { repeatedNL() }
        } else null
        eat(TokenType.Operator, ")")
        repeatedNL()
        val returnType = if (isCurrentToken(TokenType.Symbol, ":")) {
            eat(TokenType.Symbol, ":")
            repeatedNL()
            type().also { repeatedNL() }
        } else {
            TypeNode(t.position, "Unit", null, false)
        }
        val body = if (isProcessBody) functionBody() else dummyBlockNode()
        return FunctionDeclarationNode(
            position = t.position,
            name = "set",
            declaredReturnType = returnType,
            valueParameters = listOf(
                FunctionValueParameterNode(t.position, parameterName, explicitParamType ?: type, null, emptySet())
            ),
            body = body
        )
    }

    /**
     * functionValueParameters:
     *     '('
     *     {NL}
     *     [functionValueParameter {{NL} ',' {NL} functionValueParameter} [{NL} ',']]
     *     {NL}
     *     ')'
     *
     *
     */
    fun functionValueParameters(): List<FunctionValueParameterNode> {
        val parameters = mutableListOf<FunctionValueParameterNode>()
        var isLastTokenComma = false
        eat(TokenType.Operator, "(")
        repeatedNL()
        while (currentToken.type == TokenType.Identifier) {
            if (parameters.isNotEmpty()) {
                if (!isLastTokenComma) {
                    throw UnexpectedTokenException(currentToken)
                }
            }
            parameters += functionValueParameter()
            isLastTokenComma = false
            repeatedNL()
            if (currentToken.type == TokenType.Symbol && currentToken.value == ",") {
                eat(TokenType.Symbol, ",")
                repeatedNL()
                isLastTokenComma = true
            }
        }
        eat(TokenType.Operator, ")")
        return parameters
    }

    /**
     * parameter:
     *     simpleIdentifier
     *     {NL}
     *     ':'
     *     {NL}
     *     type
     *
     */
    fun parameter(): Pair<String, TypeNode> {
        val name = userDefinedIdentifier()
        repeatedNL()
        eat(TokenType.Symbol, ":")
        repeatedNL()
        val type = type()
        return name to type
    }

    fun Set<String>.toFunctionValueParameterModifiers(position: SourcePosition = currentToken.position) = this.map {
        when (it) {
            "vararg" -> FunctionValueParameterModifier.vararg
            "crossinline" -> FunctionValueParameterModifier.crossinline
            "noinline" -> FunctionValueParameterModifier.noinline
            else -> throw ParseException(position = position, message = "Modifier `$it` cannot be applied to function value parameters")
        }
    }.toSet()

    /**
     * functionValueParameter:
     *     [parameterModifiers] parameter [{NL} '=' {NL} expression]
     *
     * parameterModifiers:
     *     annotation | parameterModifier {annotation | parameterModifier}
     *
     * parameterModifier:
     *     'vararg'
     *     | 'noinline'
     *     | 'crossinline'
     *
     */
    fun functionValueParameter(): FunctionValueParameterNode {
        val t = currentToken
        val modifiers = modifiers(stopBeforeColon = true).toFunctionValueParameterModifiers(t.position)
        val (name, type) = parameter()
        repeatedNL()
        val defaultValue = if (currentToken.type == TokenType.Symbol && currentToken.value == "=") {
            eat(TokenType.Symbol, "=")
            repeatedNL()
            expression()
        } else null
        return FunctionValueParameterNode(position = t.position, name = name, declaredType = type, defaultValue = defaultValue, modifiers = modifiers)
    }

    /**
     * functionBody:
     *     block
     *     | ('=' {NL} expression)
     */
    fun functionBody(): BlockNode {
        val position = currentToken.position
        if (currentToken.type == TokenType.Symbol && currentToken.value == "=") {
            eat(TokenType.Symbol, "=")
            repeatedNL()
            return BlockNode(listOf(expression()), position, ScopeType.Function, FunctionBodyFormat.Expression)
        } else {
            return block(ScopeType.Function)
        }
    }

    /**
     * receiverType:
     *     [typeModifiers] (parenthesizedType | nullableType | typeReference)
     *
     * nullableType:
     *     (typeReference | parenthesizedType) {NL} (quest {quest})
     *
     * typeReference:
     *     userType
     *     | 'dynamic'
     */
    fun receiverTypeOrIdentifier(): Pair<TypeNode?, String?> {
        // TODO revisit when package is supported
//        val identifiers = mutableListOf<String>()
//        var hasEatenQuestionMark = false
//        var numOfDotsAfterQuestionMark = 0
//        do {
//            if (hasEatenQuestionMark) {
//                ++numOfDotsAfterQuestionMark
//                if (numOfDotsAfterQuestionMark > 1) {
//                    throw ExpectTokenMismatchException("(", currentToken.position)
//                }
//            }
//            if (identifiers.isNotEmpty()) {
//                if (isCurrentToken(TokenType.Operator, "?.")) {
//                    eat(TokenType.Operator, "?.")
//                } else {
//                    eat(TokenType.Operator, ".")
//                }
//            }
//            var identifier = userDefinedIdentifier()
//            repeatedNL()
//            if (isCurrentToken(TokenType.Operator, "?.")) {
//                identifier += "?"
//                hasEatenQuestionMark = true
//            }
//            identifiers += identifier
//        } while (isCurrentToken(TokenType.Operator, ".") || isCurrentToken(TokenType.Operator, "?."))
//        val name = identifiers.removeLast()
//        val receiver = identifiers.takeIf { it.isNotEmpty() }?.joinToString(".")
//        return receiver to name

        val type = if (isCurrentToken(TokenType.Operator, "(")) {
            nullableParenthesizedType()
        } else {
            typeReference(isParseDottedIdentifiers = true)
        }
        val isNullable = if (isCurrentToken(TokenType.Operator, "?.")) {
            eat(TokenType.Operator, "?.")
            true
        } else if (isCurrentToken(TokenType.Operator, ".")) {
            eat(TokenType.Operator, ".")
            false
        } else { // no receiver
            if (!type.arguments.isNullOrEmpty()) {
                throw ParseException(position = type.position, message = "Unexpected `<`")
            }
            if (type.isNullable) {
                throw ParseException(position = type.position, message = "Unexpected `?`")
            }
            return null to notKeyword(type.name, type.position)
        }
        return type.copy(isNullable = isNullable) to null
    }

    fun receiverTypeAndIdentifier(): Pair<TypeNode?, String> {
        val (receiverType, identifier) = receiverTypeOrIdentifier()
        if (receiverType == null) {
            return null to identifier!!
        }
        val name = userDefinedIdentifier()
        return receiverType to name
    }

    fun Set<String>.toFunctionModifiers(position: SourcePosition = currentToken.position) = this.map {
        when (it) {
            "operator" -> FunctionModifier.operator
            "open" -> FunctionModifier.open
            "override" -> FunctionModifier.override
            "abstract" -> FunctionModifier.abstract
            "infix" -> FunctionModifier.infix
            "nullaware" -> FunctionModifier.nullaware
            "tailrec" -> FunctionModifier.tailrec
            "inline" -> FunctionModifier.inline
            else -> throw ParseException(position = position, message = "Modifier `$it` cannot be applied to function")
        }
    }.toSet()

    /**
     *
     * functionDeclaration:
     *     [modifiers]
     *     'fun'
     *     [{NL} typeParameters]
     *     [{NL} receiverType {NL} '.']
     *     {NL}
     *     simpleIdentifier
     *     {NL}
     *     functionValueParameters
     *     [{NL} ':' {NL} type]
     *     [{NL} typeConstraints]
     *     [{NL} functionBody]
     *
     */
    fun functionDeclaration(modifiers: Set<String>, isProcessBody: Boolean = true, isInterface: Boolean = false): FunctionDeclarationNode {
        val (visibility, nonVisModifiers) = extractVisibility(modifiers, currentToken.position)
        val modifiers = nonVisModifiers.toFunctionModifiers(currentToken.position)
        val t = eat(TokenType.Identifier, "fun")
        repeatedNL()
        val typeParameters = if (currentToken.type == TokenType.Operator && currentToken.value == "<") {
            typeParameters()
        } else emptyList()
        val (receiver, name) = receiverTypeAndIdentifier()
        val valueParameters = functionValueParameters()
        repeatedNL()
        val type = if (isCurrentToken(type = TokenType.Symbol, value = ":")) {
            eat(TokenType.Symbol, ":")
            repeatedNL()
            val type = type()
            repeatedNL()
            type
        } else {
            null
        }
        val body = if (!isProcessBody) {
            null
        } else if (isInterface) {
            if (currentToken.`is`(TokenType.Symbol, "{") || currentToken.`is`(TokenType.Symbol, "=")) {
                functionBody()
            } else {
                null
            }
        } else if (FunctionModifier.abstract in modifiers) {
            null
        } else {
            functionBody()
        }
        return FunctionDeclarationNode(
            position = t.position,
            name = name,
            receiver = receiver,
            declaredReturnType = type ?: TypeNode(t.position, "Unit", null, false).takeIf { body == null || body.format == FunctionBodyFormat.Block },
            valueParameters = valueParameters,
            body = body,
            typeParameters = typeParameters,
            declaredModifiers = modifiers,
            visibility = visibility,
        )
    }

    fun dummyBlockNode() = BlockNode(emptyList(), SourcePosition("", 1, 1), ScopeType.Function, FunctionBodyFormat.Block)

    fun Set<String>.toClassParameterModifiers(position: SourcePosition = currentToken.position): List<Any> = this.map {
        when (it) {
            "vararg" -> FunctionValueParameterModifier.vararg
            "open" -> PropertyModifier.open
            "override" -> PropertyModifier.override
            else -> throw ParseException(position = position, message = "Modifier `$it` cannot be applied to class parameter")
        }
    }

    /**
     * classParameter:
     *     [modifiers]
     *     ['val' | 'var']
     *     {NL}
     *     simpleIdentifier
     *     ':'
     *     {NL}
     *     type
     *     [{NL} '=' {NL} expression]
     */
    fun classParameter(): ClassParameterNode {
        val t = currentToken
        val rawModifiers = modifiers(stopBeforeColon = true)
        val (visibility, nonVisModifiers) = extractVisibility(rawModifiers, t.position)
        val modifiers = nonVisModifiers.toClassParameterModifiers(t.position)
        val isMutable = if (currentToken.type == TokenType.Identifier && currentToken.value in setOf("val", "var")) {
            (currentToken.value == "var").also { eat(TokenType.Identifier) }
        } else null
        repeatedNL()
        val name = userDefinedIdentifier()
        eat(TokenType.Symbol, ":")
        repeatedNL()
        val type = type()
        val defaultValue = if (isCurrentTokenExcludingNL(TokenType.Symbol, "=")) {
            repeatedNL()
            eat(TokenType.Symbol, "=")
            repeatedNL()
            expression()
        } else null
        return ClassParameterNode(
            position = t.position,
            isProperty = isMutable != null,
            isMutable = isMutable == true,
            modifiers = modifiers.filterIsInstance<PropertyModifier>().toSet(),
            parameter = FunctionValueParameterNode(
                position = t.position,
                name = name,
                declaredType = type,
                defaultValue = defaultValue,
                modifiers = modifiers.filterIsInstance<FunctionValueParameterModifier>().toSet(),
            ),
            visibility = visibility,
        )
    }

    /**
     * primaryConstructor:
     *     [[modifiers] 'constructor' {NL}] classParameters
     *
     * classParameters:
     *     '('
     *     {NL}
     *     [classParameter {{NL} ',' {NL} classParameter} [{NL} ',']]
     *     {NL}
     *     ')'
     */
    fun primaryConstructor() : ClassPrimaryConstructorNode {
        val t = currentToken
        val parameters = mutableListOf<ClassParameterNode>()
        if (isCurrentToken(TokenType.Identifier, "constructor")) {
            eat(TokenType.Identifier, "constructor")
            repeatedNL()
        }
        eat(TokenType.Operator, "(")
        repeatedNL()
        var hasEatenComma = false
        while (!isCurrentTokenExcludingNL(TokenType.Operator, ")")) {
            if (parameters.isNotEmpty()) {
                if (!hasEatenComma) {
                    throw ExpectTokenMismatchException("`,`", currentToken.position)
                }
            }
            parameters += classParameter()
            repeatedNL()
            hasEatenComma = false
            if (isCurrentToken(TokenType.Symbol, ",")) {
                eat(TokenType.Symbol, ",")
                repeatedNL()
                hasEatenComma = true
            }
        }
        repeatedNL()
        eat(TokenType.Operator, ")")
        return ClassPrimaryConstructorNode(position = t.position, parameters = parameters)
    }

    /**
     * classMemberDeclarations:
     *     {classMemberDeclaration [semis]}
     *
     * classMemberDeclaration:
     *     declaration
     *     | companionObject
     *     | anonymousInitializer
     *     | secondaryConstructor
     *
     * anonymousInitializer:
     *     'init' {NL} block
     */
    fun secondaryConstructor(modifiers: Set<String>): SecondaryConstructorNode {
        val (visibility, nonVis) = extractVisibility(modifiers, currentToken.position)
        if (nonVis.isNotEmpty()) {
            throw ParseException(position = currentToken.position, message = "Modifier `${nonVis.first()}` cannot be applied to constructor")
        }
        val t = eat(TokenType.Identifier, "constructor")
        repeatedNL()
        val params = functionValueParameters()
        var delKind = ConstructorDelegationKind.NONE
        var delArgs: List<FunctionCallArgumentNode> = emptyList()
        if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
            repeatedNL()
            eat(TokenType.Symbol, ":")
            repeatedNL()
            val kw = eat(TokenType.Identifier)
            delKind = when (kw.value) {
                "this" -> ConstructorDelegationKind.THIS
                "super" -> ConstructorDelegationKind.SUPER
                else -> throw ExpectTokenMismatchException("`this` or `super`", kw.position)
            }
            repeatedNL()
            delArgs = valueArguments()
        }
        val body = if (isCurrentTokenExcludingNL(TokenType.Symbol, "{")) {
            repeatedNL()
            block(ScopeType.Function)
        } else {
            null
        }
        return SecondaryConstructorNode(
            position = t.position,
            valueParameters = params,
            delegationKind = delKind,
            delegationArguments = delArgs,
            body = body,
            visibility = visibility,
        )
    }

    fun classMemberDeclarations(isInterface: Boolean): List<ASTNode> {
        val declarations = mutableListOf<ASTNode>()
        while (!isCurrentTokenExcludingNL(TokenType.Symbol, "}")) {
            declarations += if (isCurrentToken(TokenType.Identifier, "init")) {
                val t = eat(TokenType.Identifier, "init")
                repeatedNL()
                val block = block(ScopeType.Initializer)
                ClassInstanceInitializerNode(position = t.position, block = block)
            } else if (isCurrentToken(TokenType.Identifier, "constructor")) {
                secondaryConstructor(emptySet())
            } else {
                declaration(isInterface = isInterface)
            }

            if (isSemi()) {
                semis()
            }
        }
        return declarations
    }

    /**
     * classBody:
     *     '{'
     *     {NL}
     *     classMemberDeclarations
     *     {NL}
     *     '}'
     */
    fun classBody(isInterface: Boolean): List<ASTNode> {
        val budget = frontendBudget
        budget?.enterNesting(currentToken.position)
        return try {
            eat(TokenType.Symbol, "{")
            repeatedNL()
            val declarations = classMemberDeclarations(isInterface = isInterface)
            repeatedNL()
            eat(TokenType.Symbol, "}")
            declarations
        } finally {
            budget?.exitNesting()
        }
    }

    /**
     * delegationSpecifiers:
     *     annotatedDelegationSpecifier {{NL} ',' {NL} annotatedDelegationSpecifier}
     *
     * annotatedDelegationSpecifier:
     *     {annotation} {NL} delegationSpecifier
     *
     * delegationSpecifier:
     *     constructorInvocation
     *     | explicitDelegation
     *     | userType
     *     | functionType
     *     | ('suspend' {NL} functionType)
     *
     */
    fun delegationSpecifiers(): List<ASTNode> {
        return buildList {
            add(constructorInvocationOrUserType())
            while (isCurrentTokenExcludingNL(TokenType.Symbol, ",")) {
                repeatedNL()
                eat(TokenType.Symbol, ",")
                repeatedNL()
                add(constructorInvocationOrUserType())
            }
        }
    }
    /**
     * constructorInvocation:
     *     userType {NL} valueArguments
     *
     */
    fun constructorInvocationOrUserType(): ASTNode {
        val type = typeReference(isParseDottedIdentifiers = true, isIncludeLastIdentifierAsTypeName = true)
        if (!isCurrentTokenExcludingNL(TokenType.Operator, "(")) {
            return type
        }
        repeatedNL()
        val arguments = valueArguments()
        return FunctionCallNode(
            function = type,
            arguments = arguments,
            declaredTypeArguments = type.arguments ?: emptyList(),
            position = currentToken.position,
            isSuperclassConstruction = true,
        )
    }

    /**
     * modifiers:
     *     annotation | modifier {annotation | modifier}
     *
     * modifier:
     *     (classModifier | memberModifier | visibilityModifier | functionModifier | propertyModifier | inheritanceModifier | parameterModifier | platformModifier) {NL}
     *
     */
    fun modifiers(stopBeforeColon: Boolean = false): Set<String> {
        val modifiers = mutableSetOf<String>()
        while (currentToken.type == TokenType.Identifier && currentToken.value in ACCEPTED_MODIFIERS) {
            if (stopBeforeColon && peekNextNonNLToken().`is`(TokenType.Symbol, ":")) {
                break
            }
            modifiers += currentToken.value as String
            eat(TokenType.Identifier)
            repeatedNL()
        }
        return modifiers
    }

    fun Set<String>.toClassModifiers(position: SourcePosition = currentToken.position) = this.map {
        when (it) {
            "open" -> ClassModifier.open
            "enum" -> ClassModifier.enum
            "abstract" -> ClassModifier.abstract
            else -> throw ParseException(position = position, message = "Modifier `$it` cannot be applied to class")
        }
    }.toSet()

    /**
     * enumEntry:
     *     [modifiers {NL}] simpleIdentifier [{NL} valueArguments] [{NL} classBody]
     *
     */
    fun enumEntry(): EnumEntryNode {
        val t = currentToken
        val name = userDefinedIdentifier()
        val valueArguments = if (isCurrentTokenExcludingNL(TokenType.Operator, "(")) {
            repeatedNL()
            valueArguments()
        } else emptyList()
        return EnumEntryNode(position = t.position, name = name, arguments = valueArguments)
    }

    /**
     * enumClassBody:
     *     '{'
     *     {NL}
     *     [enumEntries]
     *     [{NL} ';' {NL} classMemberDeclarations]
     *     {NL}
     *     '}'
     *
     * enumEntries:
     *     enumEntry {{NL} ',' {NL} enumEntry} {NL} [',']
     *
     * @return Pair of enum entries and class member declarations
     */
    fun enumClassBody(): Pair<List<EnumEntryNode>, List<ASTNode>> {
        eat(TokenType.Symbol, "{")
        repeatedNL()
        val enumEntries = buildList {
            while (!currentTokenExcludingNL().let {
                    it.`is`(TokenType.Symbol, ";") || it.`is`(TokenType.Symbol, "}")
                }) {
                var hasComma = false
                add(enumEntry())
                repeatedNL()
                hasComma = false
                if (isCurrentTokenExcludingNL(TokenType.Symbol, ",")) {
                    hasComma = true
                    eat(TokenType.Symbol, ",")
                    repeatedNL()
                }
            }
        }
        val declarations = if (isCurrentTokenExcludingNL(TokenType.Symbol, ";")) {
            repeatedNL()
            eat(TokenType.Symbol, ";")
            repeatedNL()
            classMemberDeclarations(isInterface = false)
        } else {
            emptyList()
        }
        repeatedNL()
        eat(TokenType.Symbol, "}")
        return Pair(enumEntries, declarations)
    }

    /**
     * classDeclaration:
     *     [modifiers]
     *     ('class' | (['fun' {NL}] 'interface'))
     *     {NL}
     *     simpleIdentifier
     *     [{NL} typeParameters]
     *     [{NL} primaryConstructor]
     *     [{NL} ':' {NL} delegationSpecifiers]
     *     [{NL} typeConstraints]
     *     [({NL} classBody) | ({NL} enumClassBody)]
     */
    fun classDeclaration(modifiers: Set<String>): ClassDeclarationNode {
        if (!currentToken.`is`(TokenType.Identifier, "class") && !currentToken.`is`(TokenType.Identifier, "interface")) {
            throw ExpectTokenMismatchException("`class` or `interface`", currentToken.position)
        }
        val t = eat(TokenType.Identifier)
        val isInterface = t.value == "interface"
        val isData = "data" in modifiers
        val isSealed = "sealed" in modifiers
        val isValue = "value" in modifiers
        val isFunInterface = "fun" in modifiers
        val (visibility, nonVisModifiers) = extractVisibility(modifiers, t.position)
        // A sealed class is an abstract one; its subclasses are the script's own, and `when` asks for `else` all the same.
        val modifiers = (nonVisModifiers - "data" - "sealed" - "value" - "fun").toClassModifiers(t.position) +
            if ("sealed" in nonVisModifiers && !isInterface) setOf(ClassModifier.abstract) else emptySet()
        repeatedNL()
        val name = userDefinedIdentifier()
        var token = currentTokenExcludingNL()
        val typeParameters = if (token.`is`(TokenType.Operator, "<")) {
            repeatedNL()
            typeParameters().also { token = currentTokenExcludingNL() }
        } else emptyList()
        val primaryConstructor = if (
            (token.type == TokenType.Identifier && token.value == "constructor")
            || (token.type == TokenType.Operator && token.value == "(")
        ) {
            repeatedNL()
            primaryConstructor().also { token = currentTokenExcludingNL() }
        } else null
        val superInvocations = if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
            repeatedNL()
            eat(TokenType.Symbol, ":")
            repeatedNL()
            delegationSpecifiers()
        } else null
        var declarations: List<ASTNode> = emptyList()
        var enumEntries: List<EnumEntryNode> = emptyList()
        if (isCurrentTokenExcludingNL(TokenType.Symbol, "{")) {
            repeatedNL()
            if (ClassModifier.enum in modifiers) {
                val (enumEntries_, declarations_) = enumClassBody()
                enumEntries = enumEntries_
                declarations = declarations_
            } else {
                declarations = classBody(isInterface = isInterface)
            }
        }
        if (isData) {
            declarations = declarations + dataClassMembers(t.position, name, typeParameters, primaryConstructor, declarations)
        } else if (isValue) {
            declarations = declarations + valueClassMembers(name, typeParameters, primaryConstructor, declarations)
        }
        declarations = declarations.flatMap { if (it is PropertyDeclarationNode && it.delegate != null) delegatedMember(it) else listOf(it) }
        return ClassDeclarationNode(
            position = t.position,
            name = name,
            isInterface = isInterface,
            declaredModifiers = modifiers,
            typeParameters = typeParameters,
            primaryConstructor = primaryConstructor,
            superInvocations = superInvocations,
            declarations = declarations,
            enumEntries = enumEntries,
            visibility = visibility,
            isData = isData,
            isSealed = isSealed,
            isValue = isValue,
            isFunInterface = isFunInterface,
        )
    }

    /** Synthesizes structural `equals`, `hashCode`, and `toString` for a valid `value class` when not user-overridden. */
    private fun valueClassMembers(
        name: String,
        typeParameters: List<TypeParameterNode>,
        constructor: ClassPrimaryConstructorNode?,
        declared: List<ASTNode>,
    ): List<ASTNode> {
        val params = constructor?.parameters.orEmpty()
        if (params.size != 1 || !params[0].isProperty || params[0].isMutable) return emptyList()
        val declaredFns = declared.filterIsInstance<FunctionDeclarationNode>().filter { it.receiver == null }
        val hasEquals = declaredFns.any { fn ->
            fn.name == "equals" && fn.valueParameters.size == 1 &&
                fn.valueParameters[0].declaredType?.let { t -> t.name == "Any" && t.isNullable && t.arguments == null } == true
        }
        val hasToString = declaredFns.any { it.name == "toString" && it.valueParameters.isEmpty() }
        val hasHashCode = declaredFns.any { it.name == "hashCode" && it.valueParameters.isEmpty() }
        val anyType = name + typeParameters.takeIf { it.isNotEmpty() }?.joinToString(", ", "<", ">") { "*" }.orEmpty()
        val propName = params[0].parameter.name
        val propDeclType = params[0].parameter.declaredType
        val isKnownNonNullBuiltin = propDeclType != null && !propDeclType.isNullable && propDeclType.arguments == null &&
            propDeclType.name in setOf("Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char", "UByte", "UShort", "UInt", "ULong", "String") &&
            typeParameters.none { it.name == propDeclType.name }
        val source = buildString {
            append("{\n")
            if (!hasEquals) {
                append("override fun equals(other: Any?): Boolean = other is $anyType && $propName == other.$propName\n")
            }
            if (!hasToString) {
                append("override fun toString(): String = \"$name($propName=\${$propName})\"\n")
            }
            if (!hasHashCode) {
                val hcExpr = if (isKnownNonNullBuiltin) "$propName.hashCode()" else "($propName?.hashCode() ?: 0)"
                append("override fun hashCode(): Int = $hcExpr\n")
            }
            append("}")
        }
        val syntheticLexer = Lexer(lexer.filename, source).also { l -> frontendBudget?.let { l.attachFrontendBudget(it) } }
        return Parser(syntheticLexer).classBody(isInterface = false)
    }

    /**
     * What Kotlin gives a data class: `componentN()` for its properties in order, `copy(...)` taking each as it is,
     * and `equals`, `hashCode` and `toString` of those properties, where the class does not write its own.
     */
    private fun dataClassMembers(
        position: SourcePosition,
        name: String,
        typeParameters: List<TypeParameterNode>,
        constructor: ClassPrimaryConstructorNode?,
        declared: List<ASTNode>,
    ): List<ASTNode> {
        val properties = constructor?.parameters.orEmpty().filter { it.isProperty }
        if (properties.isEmpty()) throw ParseException(position = position, message = "Data class `$name` must have a property in its primary constructor")
        val written = declared.filterIsInstance<FunctionDeclarationNode>().map { it.name }.toSet()
        val type = name + typeParameters.takeIf { it.isNotEmpty() }?.joinToString(", ", "<", ">") { it.name }.orEmpty()
        val anyType = name + typeParameters.takeIf { it.isNotEmpty() }?.joinToString(", ", "<", ">") { "*" }.orEmpty()
        val names = properties.map { it.parameter.name }
        val source = buildString {
            append("{\n")
            names.forEachIndexed { i, property -> append("operator fun component${i + 1}() = $property\n") }
            val parameters = properties.joinToString(", ") { "${it.parameter.name}: ${it.parameter.declaredType!!.descriptiveName()} = this.${it.parameter.name}" }
            append("fun copy($parameters): $type = $type(${names.joinToString(", ")})\n")
            if ("equals" !in written) {
                append("override fun equals(other: Any?): Boolean = other is $anyType")
                names.forEach { append(" && $it == other.$it") }
                append("\n")
            }
            if ("toString" !in written) {
                append("override fun toString(): String = \"$name(${names.joinToString(", ") { "$it=\${$it}" }})\"\n")
            }
            if ("hashCode" !in written) append("override fun hashCode(): Int = toString().hashCode()\n")
            append("}")
        }
        val syntheticLexer = Lexer(lexer.filename, source).also { l -> frontendBudget?.let { l.attachFrontendBudget(it) } }
        return Parser(syntheticLexer).classBody(isInterface = false)
    }

    /**
     * `val x: T by delegate` in a class: each instance keeps the delegate in a member no script can name, and the
     * property's accessors call its `getValue(this, property)` and, for a `var`, `setValue(this, property, value)`.
     * A `val` takes its type from `getValue` where it writes none, as Kotlin's does; a `var` writes it.
     */
    private fun delegatedMember(property: PropertyDeclarationNode): List<ASTNode> {
        val position = property.position
        val type = property.declaredType
        if (type == null && property.isMutable) {
            throw ParseException(position = position, message = "Write the type of the delegated class property `${property.name}`, as `var ${property.name}: Int by ...`")
        }
        val holder = PropertyDeclarationNode(
            position = position,
            name = "${property.name}\$delegate",
            declaredModifiers = emptySet(),
            typeParameters = emptyList(),
            receiver = null,
            declaredType = null,
            isMutable = false,
            initialValue = property.delegate,
        )
        fun call(operator: String, vararg extra: ASTNode) = FunctionCallNode(
            function = NavigationNode(position, VariableReferenceNode(position, holder.name), ".", ClassMemberReferenceNode(position, operator)),
            arguments = (listOf(VariableReferenceNode(position, "this"), KPropertyNode(position, property.name)) + extra)
                .mapIndexed { index, value -> FunctionCallArgumentNode(position = position, index = index, value = value) },
            declaredTypeArguments = emptyList(),
            position = position,
            modifierFilter = SearchFunctionModifier.OperatorFunctionOnly,
        )
        val getter = FunctionDeclarationNode(
            position = position,
            name = "get",
            declaredReturnType = type,
            valueParameters = emptyList(),
            body = BlockNode(listOf(call("getValue")), position, ScopeType.Function, FunctionBodyFormat.Expression),
        )
        val setter = if (property.isMutable) {
            FunctionDeclarationNode(
                position = position,
                name = "set",
                declaredReturnType = TypeNode(position, "Unit", null, false),
                valueParameters = listOf(FunctionValueParameterNode(position, "value", type!!, null, emptySet())),
                body = BlockNode(listOf(call("setValue", VariableReferenceNode(position, "value"))), position, ScopeType.Function, FunctionBodyFormat.Block),
            )
        } else {
            null
        }
        return listOf(holder, property.copy(delegate = null, accessors = PropertyAccessorsNode(position, type, getter, setter)))
    }

    /**
     * `object Name [: supertypes] [classBody]`: a class of that name and its one instance, a `val` of the same name.
     * `companion object [Name] [: supertypes] [classBody]`: companion object inside a class or interface.
     */
    fun objectDeclaration(modifiers: Set<String>): ASTNode {
        val t = eat(TokenType.Identifier, "object")
        val (visibility, nonVisModifiers) = extractVisibility(modifiers, t.position)
        if ("companion" in nonVisModifiers) {
            val extraMods = nonVisModifiers - "companion"
            if (extraMods.isNotEmpty()) {
                throw ParseException(position = t.position, message = "Modifier `${extraMods.first()}` cannot be applied to companion object")
            }
            val name = if (currentToken.type == TokenType.Identifier && currentToken.value !in HARD_KEYWORDS) {
                userDefinedIdentifier()
            } else {
                "Companion"
            }
            val superInvocations = if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
                repeatedNL()
                eat(TokenType.Symbol, ":")
                repeatedNL()
                delegationSpecifiers()
            } else null
            val declarations = if (isCurrentTokenExcludingNL(TokenType.Symbol, "{")) {
                repeatedNL()
                classBody(isInterface = false)
            } else emptyList()
            val desugaredDeclarations = declarations.flatMap {
                if (it is PropertyDeclarationNode && it.delegate != null) delegatedMember(it) else listOf(it)
            }
            return ClassDeclarationNode(
                position = t.position,
                name = name,
                isInterface = false,
                declaredModifiers = emptySet(),
                typeParameters = emptyList(),
                primaryConstructor = null,
                superInvocations = superInvocations,
                declarations = desugaredDeclarations,
                enumEntries = emptyList(),
                visibility = visibility,
                isObject = true,
                isCompanionObject = true,
            )
        }
        repeatedNL()
        val name = userDefinedIdentifier()
        val superInvocations = if (isCurrentTokenExcludingNL(TokenType.Symbol, ":")) {
            repeatedNL()
            eat(TokenType.Symbol, ":")
            repeatedNL()
            delegationSpecifiers()
        } else null
        val declarations = if (isCurrentTokenExcludingNL(TokenType.Symbol, "{")) {
            repeatedNL()
            classBody(isInterface = false)
        } else emptyList()
        val desugaredDeclarations = declarations.flatMap {
            if (it is PropertyDeclarationNode && it.delegate != null) delegatedMember(it) else listOf(it)
        }
        val clazz = ClassDeclarationNode(
            position = t.position,
            name = name,
            isInterface = false,
            declaredModifiers = (nonVisModifiers - "data").toClassModifiers(t.position),
            typeParameters = emptyList(),
            primaryConstructor = null,
            superInvocations = superInvocations,
            declarations = desugaredDeclarations + if ("data" in nonVisModifiers) {
                val syntheticLexer = Lexer(lexer.filename, "{\noverride fun toString(): String = \"$name\"\n}").also { l -> frontendBudget?.let { l.attachFrontendBudget(it) } }
                Parser(syntheticLexer).classBody(isInterface = false)
            } else emptyList(),
            enumEntries = emptyList(),
            visibility = visibility,
            isObject = true,
        )
        val instance = PropertyDeclarationNode(
            position = t.position,
            name = name,
            declaredModifiers = emptySet(),
            typeParameters = emptyList(),
            receiver = null,
            declaredType = TypeNode(t.position, name, null, false),
            isMutable = false,
            initialValue = FunctionCallNode(
                function = VariableReferenceNode(t.position, name),
                arguments = emptyList(),
                declaredTypeArguments = emptyList(),
                position = t.position,
            ),
            visibility = visibility,
        )
        return DeclarationsNode(t.position, listOf(clazz, instance))
    }

    /**
     * typeAlias:
     *     [modifiers] 'typealias' {NL} simpleIdentifier [{NL} typeParameters] {NL} '=' {NL} type
     */
    fun typeAliasDeclaration(modifiers: Set<String>): TypeAliasDeclarationNode {
        val (visibility, nonVisModifiers) = extractVisibility(modifiers, currentToken.position)
        if (nonVisModifiers.isNotEmpty()) {
            throw ParseException(position = currentToken.position, message = "Modifier `${nonVisModifiers.first()}` cannot be applied to typealias")
        }
        val t = eat(TokenType.Identifier, "typealias")
        repeatedNL()
        val name = userDefinedIdentifier()
        repeatedNL()
        val typeParameters = if (currentToken.`is`(TokenType.Operator, "<")) {
            typeParameters().also { repeatedNL() }
        } else {
            emptyList()
        }
        eat(TokenType.Symbol, "=")
        repeatedNL()
        val targetType = type()
        return TypeAliasDeclarationNode(
            position = t.position,
            name = name,
            typeParameters = typeParameters,
            targetType = targetType,
            visibility = visibility,
        )
    }

    /**
     * declaration:
     *     classDeclaration
     *     | objectDeclaration
     *     | functionDeclaration
     *     | propertyDeclaration
     *     | typeAlias
     */
    fun declaration(isInterface: Boolean): ASTNode {
        frontendBudget?.chargeDeclaration(currentToken.position)
        if (currentToken.type != TokenType.Identifier) {
//            throw ParseException("Expected an identifier but missing")
            throw UnexpectedTokenException(currentToken)
        }
        var modifiers: Set<String>? = null
        while (true) {
            when (currentToken.value as String) {
                "val", "var" -> return if (modifiers == null && peekIsDestructuring()) {
                    destructuringDeclaration()
                } else {
                    propertyDeclaration(modifiers ?: emptySet())
                }
                "fun" -> {
                    val nextTok = peekNextNonNLToken()
                    if (nextTok.`is`(TokenType.Identifier, "interface")) {
                        eat(TokenType.Identifier, "fun")
                        repeatedNL()
                        return classDeclaration((modifiers ?: emptySet()) + "fun")
                    }
                    if (nextTok.`is`(TokenType.Identifier, "class")) {
                        throw ParseException(position = currentToken.position, message = "Only interfaces can be declared with `fun` modifier")
                    }
                    return functionDeclaration(modifiers ?: emptySet(), isProcessBody = true, isInterface = isInterface)
                }
                "constructor" -> return secondaryConstructor(modifiers ?: emptySet())
                "class", "interface" -> return classDeclaration(modifiers ?: emptySet())
                "object" -> return objectDeclaration(modifiers ?: emptySet())
                "typealias" -> return typeAliasDeclaration(modifiers ?: emptySet())
                in ACCEPTED_MODIFIERS -> {
                    if (modifiers == null) {
                        modifiers = modifiers()
                    } else {
                        throw UnexpectedTokenException(currentToken)
                    }
                }
                else -> throw UnexpectedTokenException(currentToken)
            }
        }
        throw UnexpectedTokenException(currentToken)
    }

    /**
     * assignment:
     *     ((directlyAssignableExpression '=') | (assignableExpression assignmentAndOperator)) {NL} expression
     *
     * assignmentAndOperator
     * (used by assignment)
     *   : '+='
     *   | '-='
     *   | '*='
     *   | '/='
     *   | '%='
     *   ;
     *
     */
    fun assignment(): ASTNode {
//        val name = userDefinedIdentifier()
        val subject = assignableExpression()
        if (currentToken.type != TokenType.Symbol || currentToken.value !in setOf("=", "+=", "-=", "*=", "/=", "%=")) {
            throw ExpectTokenMismatchException("`=`", currentToken.position)
        }
        val operator = eat(TokenType.Symbol).value as String
        repeatedNL()
        val expr = expression()
        return AssignmentNode(subject = subject, operator = operator, value = expr)
    }

    /**
     * whileStatement:
     *     'while'
     *     {NL}
     *     '('
     *     expression
     *     ')'
     *     {NL}
     *     (controlStructureBody | ';')
     */
    fun whileStatement(label: LabelNode? = null): WhileNode {
        val t = eat(TokenType.Identifier, "while")
        repeatedNL()
        eat(TokenType.Operator, "(")
        repeatedNL()
        val condition = expression()
        repeatedNL()
        eat(TokenType.Operator, ")")
        repeatedNL()
        val loopBody = if (isCurrentToken(TokenType.Semicolon, ";")) {
            eat(TokenType.Semicolon, ";")
            null
        } else {
            controlStructureBody(ScopeType.While)
        }
        return WhileNode(position = t.position, condition = condition, body = loopBody, label = label)
    }

    /**
     * doWhileStatement:
     *     'do'
     *     {NL}
     *     [controlStructureBody]
     *     {NL}
     *     'while'
     *     {NL}
     *     '('
     *     expression
     *     ')'
     */
    fun doWhileStatement(label: LabelNode? = null): DoWhileNode {
        val t = eat(TokenType.Identifier, "do")
        repeatedNL()
        val body = controlStructureBody(ScopeType.DoWhile)
        repeatedNL()
        eat(TokenType.Identifier, "while")
        repeatedNL()
        eat(TokenType.Operator, "(")
        val condition = expression()
        eat(TokenType.Operator, ")")
        return DoWhileNode(position = t.position, condition = condition, body = body, label = label)
    }

    /**
     * forStatement:
     *     'for'
     *     {NL}
     *     '('
     *     {annotation}
     *     (variableDeclaration | multiVariableDeclaration)
     *     'in'
     *     expression
     *     ')'
     *     {NL}
     *     [controlStructureBody]
     */
    fun forStatement(label: LabelNode? = null): ForNode {
        val t = eat(TokenType.Identifier, "for")
        repeatedNL()
        eat(TokenType.Operator, "(")
        val varToken = currentToken
        // `for ((a, b) in pairs)`: the element is held under a name no script can write, and destructured in the body.
        val names = if (currentToken.type == TokenType.Operator && currentToken.value == "(") multiVariableDeclaration() else null
        val (varName, varType) = if (names != null) "element$${varToken.position.index}" to null else variableDeclaration()
        eat(TokenType.Identifier, "in")
        val expr = expression()
        eat(TokenType.Operator, ")")
        repeatedNL()
        val loopBody = controlStructureBody(ScopeType.For) // intended to be mandatory. no point to allow infinite loops
        return ForNode(
            position = t.position,
            variables = listOf(ValueParameterDeclarationNode(varToken.position, varName, varType)),
            subject = expr,
            body = names?.let { loopBody.copy(statements = destructured(varToken.position, varName, it) + loopBody.statements) } ?: loopBody,
            label = label,
        )
    }

    /**
     * loopStatement:
     *     forStatement
     *     | whileStatement
     *     | doWhileStatement
     */
    fun loopStatement(label: LabelNode? = null): ASTNode {
        if (currentToken.type != TokenType.Identifier) throw UnexpectedTokenException(currentToken)
        val budget = frontendBudget
        budget?.enterNesting(currentToken.position)
        return try {
            when (currentToken.value) {
                "for" -> forStatement(label)
                "while" -> whileStatement(label)
                "do" -> doWhileStatement(label)
                else -> TODO()
            }
        } finally {
            budget?.exitNesting()
        }
    }

    private fun isSoftModifierDeclarationStart(): Boolean {
        val lead = currentToken.value as? String ?: return false
        val sameLineNext = peekNextToken()
        if (sameLineNext.type == TokenType.Identifier && sameLineNext.value in DECLARATION_STARTS) {
            return true
        }
        if (sameLineNext.type != TokenType.NewLine) {
            return false
        }
        // Across a newline, only treat soft modifiers as starting a declaration when the
        // eventual declaration keyword is legally compatible with the leading modifier.
        val saved = tokenIndex
        return try {
            val seenMods = mutableListOf(lead)
            var t = readToken()
            while (t.type == TokenType.NewLine || (t.type == TokenType.Identifier && t.value in ACCEPTED_MODIFIERS)) {
                if (t.type == TokenType.Identifier) {
                    seenMods += t.value as String
                }
                t = readToken()
            }
            if (t.type != TokenType.Identifier) return false
            val declKw = t.value as String
            when (declKw) {
                "class" -> seenMods.all { it in setOf("open", "enum", "abstract", "data", "sealed", "value") || it in VISIBILITY_MODIFIERS }
                "interface" -> seenMods.all { it in setOf("open", "abstract", "sealed") || it in VISIBILITY_MODIFIERS }
                "object" -> seenMods.all { it in setOf("data", "companion") || it in VISIBILITY_MODIFIERS }
                "fun" -> {
                    var next = readToken()
                    while (next.type == TokenType.NewLine) next = readToken()
                    if (next.`is`(TokenType.Identifier, "interface")) {
                        seenMods.all { it in VISIBILITY_MODIFIERS }
                    } else {
                        seenMods.all { it in setOf("open", "override", "operator", "abstract", "infix", "nullaware", "tailrec", "inline") || it in VISIBILITY_MODIFIERS }
                    }
                }
                "val", "var" -> seenMods.all { it in setOf("open", "override", "const", "lateinit", "abstract") || it in VISIBILITY_MODIFIERS }
                "typealias" -> seenMods.all { it in VISIBILITY_MODIFIERS }
                else -> false
            }
        } catch (_: Throwable) {
            false
        } finally {
            resetTokenToIndex(saved)
        }
    }

    /**
     * statement:
     *     {label | annotation} (declaration | assignment | loopStatement | expression)
     */
    fun statement(): ASTNode { // TODO complete
        frontendBudget?.chargeAstNode(currentToken.position)
        if (isCurrentTokenLabel()) {
            val saved = tokenIndex
            val lbl = label()
            repeatedNL()
            if (currentToken.type == TokenType.Identifier && currentToken.value in setOf("for", "while", "do")) {
                return loopStatement(lbl)
            }
            resetTokenToIndex(saved)
        }
        if (currentToken.type == TokenType.Identifier) {
            when (currentToken.value) {
                "interface" -> return declaration(isInterface = true)
                in SOFT_MODIFIERS -> if (isSoftModifierDeclarationStart()) {
                    return declaration(isInterface = false)
                }
                "val", "var", "fun", "class", "object", "typealias" -> return declaration(isInterface = false)
                "for", "while", "do" -> return loopStatement()
            }
        }
        val tokenPos = tokenIndex
        return try {
            assignment()
        } catch (failure: ParseException) {
            swallow(failure)
            resetTokenToIndex(tokenPos)
            expression()
        }
    }

    /**
     * statements:
     *     [statement {semis statement}] [semis]
     *
     */
    fun statements(): List<ASTNode> {
        val result = mutableListOf<ASTNode>()
        var isLastTokenSemi = false
        while (!isCurrentToken(type = TokenType.Symbol, value = "}")) {
            if (result.isNotEmpty()) {
                if (!isLastTokenSemi) {
                    throw UnexpectedTokenException(currentToken)
                }
            }
            result += statement()
            isLastTokenSemi = false
            while (currentToken.type in setOf(TokenType.Semicolon, TokenType.NewLine)) {
                semis()
                isLastTokenSemi = true
            }
        }
        return result
    }

    /**
     * script:
     *     [shebangLine]
     *     {NL}
     *     {fileAnnotation}
     *     packageHeader
     *     importList
     *     {statement semi}
     *     EOF
     */
    /** The script; where it cannot be read, the failure that reads furthest into it, the most likely mistake. */
    fun script(): ScriptNode = try {
        readScript()
    } catch (failure: ParseException) {
        val furthest = furthestFailure
        throw if (furthest != null && (furthest.position?.index ?: -1) > (failure.position?.index ?: -1)) furthest else failure
    }

    private fun readScript(): ScriptNode { // TODO complete
        val nodes = mutableListOf<ASTNode>()
        val t = currentToken
//        do {
//            val curr = statement()
//            if (curr != null) {
//                nodes += curr
//                semi()
//            }
//        } while (curr != null)
        while (isSemi()) {
            semis()
        }
        while (currentToken.type != TokenType.EOF) {
            nodes += statement()
            if (currentToken.type in setOf(TokenType.Semicolon, TokenType.NewLine)) {
                semi()
            } else if (currentToken.type != TokenType.EOF) {
                // As in Kotlin, statements are apart: a line break or `;` between them.
                throw UnexpectedTokenException(currentToken)
            }
        }
        eat(TokenType.EOF)
        return ScriptNode(position = t.position, nodes = nodes)
    }

    /** Parses a Kotlin module file (`package`, `import`, and top-level declarations only; bare expressions are rejected). */
    fun kotlinFile(moduleId: String, path: String): KotlinFileNode = try {
        readKotlinFile(moduleId, path)
    } catch (failure: ParseException) {
        val furthest = furthestFailure
        throw if (furthest != null && (furthest.position?.index ?: -1) > (failure.position?.index ?: -1)) furthest else failure
    }

    private fun readDottedIdentifiers(): List<String> {
        val parts = mutableListOf<String>()
        parts += userDefinedIdentifier()
        while (isCurrentToken(TokenType.Operator, ".")) {
            val saved = tokenIndex
            eat(TokenType.Operator, ".")
            if (currentToken.`is`(TokenType.Operator, "*")) {
                resetTokenToIndex(saved)
                break
            }
            parts += userDefinedIdentifier()
        }
        return parts
    }

    private fun readKotlinFile(moduleId: String, path: String): KotlinFileNode {
        val filePos = currentToken.position
        while (isSemi()) semis()

        val packageHeader = if (isCurrentToken(TokenType.Identifier, "package")) {
            val pos = currentToken.position
            eat(TokenType.Identifier, "package")
            repeatedNL()
            val segments = readDottedIdentifiers()
            if (currentToken.type != TokenType.EOF) {
                if (!isSemi()) {
                    throw ExpectTokenMismatchException("newline or `;` after package header", currentToken.position)
                }
                semi()
            }
            while (isSemi()) semis()
            PackageHeaderNode(pos, segments)
        } else null

        val imports = mutableListOf<ImportDirectiveNode>()
        while (isCurrentToken(TokenType.Identifier, "import")) {
            val pos = currentToken.position
            eat(TokenType.Identifier, "import")
            repeatedNL()
            val fqPath = readDottedIdentifiers()
            var isStar = false
            var alias: String? = null
            if (isCurrentToken(TokenType.Operator, ".")) {
                eat(TokenType.Operator, ".")
                eat(TokenType.Operator, "*")
                isStar = true
            } else if (isCurrentToken(TokenType.Identifier, "as")) {
                eat(TokenType.Identifier, "as")
                repeatedNL()
                alias = userDefinedIdentifier()
            }
            imports += ImportDirectiveNode(pos, fqPath, isStar, alias)
            if (currentToken.type != TokenType.EOF) {
                if (!isSemi()) {
                    throw ExpectTokenMismatchException("newline or `;` after import directive", currentToken.position)
                }
                semi()
            }
            while (isSemi()) semis()
        }

        val declarations = mutableListOf<ASTNode>()
        while (currentToken.type != TokenType.EOF) {
            if (currentToken.type != TokenType.Identifier) {
                throw ParseException(position = currentToken.position, message = "Top-level statements are not allowed in Kotlin module files; expected a declaration")
            }
            val tokenVal = currentToken.value as String
            if (tokenVal !in setOf("class", "interface", "object", "fun", "val", "var", "typealias") && tokenVal !in ACCEPTED_MODIFIERS) {
                throw ParseException(position = currentToken.position, message = "Top-level statements are not allowed in Kotlin module files; unexpected `$tokenVal`")
            }
            declarations += declaration(isInterface = (tokenVal == "interface"))
            if (currentToken.type in setOf(TokenType.Semicolon, TokenType.NewLine)) {
                semi()
            } else if (currentToken.type != TokenType.EOF) {
                throw UnexpectedTokenException(currentToken)
            }
            while (isSemi()) semis()
        }
        eat(TokenType.EOF)
        return KotlinFileNode(
            position = filePos,
            moduleId = moduleId,
            path = path,
            packageHeader = packageHeader,
            imports = imports,
            declarations = declarations,
        )
    }

    /**
     * @return list of FunctionDeclarationNode and PropertyDeclarationNode
     */
    fun libHeaderFile(): List<ASTNode> {
        val result = mutableListOf<ASTNode>()
        var modifiers: Set<String>? = null
        while (currentTokenExcludingNL().type != TokenType.EOF) {
            repeatedNL()
            if (isCurrentToken(TokenType.Identifier, "val") || isCurrentToken(TokenType.Identifier, "var")) {
                result += propertyDeclaration(modifiers ?: emptySet(), isProcessBody = false)
                modifiers = null
            } else if (isCurrentToken(TokenType.Identifier, "fun")) {
                result += functionDeclaration(modifiers ?: emptySet(), isProcessBody = false)
                modifiers = null
            } else if (currentToken.type == TokenType.Identifier && currentToken.value in ACCEPTED_MODIFIERS) {
                modifiers = modifiers()
            }
        }
        eat(TokenType.EOF)
        return result
    }


}

private fun Token.`is`(type: TokenType, value: Any) = this.type == type && this.value == value

private fun areTokensConsecutive(vararg tokens: Token): Boolean {
    val first = tokens.first()
    var expectedCol = first.position.col + (first.value as String).length
    var i = 1
    while (i < tokens.size) {
        if (tokens[i].position.lineNum != first.position.lineNum || tokens[i].position.col != expectedCol) {
            return false
        }
        expectedCol += (tokens[i].value as String).length
        ++i
    }
    return true
}
