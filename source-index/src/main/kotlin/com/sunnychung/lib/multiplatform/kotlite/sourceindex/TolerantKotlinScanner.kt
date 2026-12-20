package com.sunnychung.lib.multiplatform.kotlite.sourceindex

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.DeclarationKind
import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SymbolVisibility

/** Resource ceilings enforced by [TolerantKotlinScanner]. */
data class ScanLimits(
    val maxTokens: Int = 250_000,
    val maxNestingDepth: Int = 128,
) {
    init {
        require(maxTokens > 0) { "maxTokens must be positive" }
        require(maxNestingDepth > 0) { "maxNestingDepth must be positive" }
    }
}

/** Raised when a source file exceeds [ScanLimits]. */
class SourceScanLimitException(message: String) : RuntimeException(message)

/** Parsed import directive from a Kotlin source file. */
data class ScannedImport(
    val fqName: String,
    val isStar: Boolean,
    val alias: String?,
    val startChar: Int = 0,
    val endChar: Int = 0,
) {
    val importedSimpleName: String
        get() = alias ?: fqName.substringAfterLast('.')

    val packagePrefix: String
        get() = if (isStar) fqName else fqName.substringBeforeLast('.', "")
}

/** Parameter header extracted for a function or primary constructor. */
data class ScannedParameter(
    val name: String,
    val typeText: String,
    val normalizedType: String,
    val hasDefault: Boolean,
    val defaultExprText: String?,
    val isVararg: Boolean,
)

/** Top-level declaration extracted by [TolerantKotlinScanner] with exact UTF-8 byte spans. */
data class ScannedDeclaration(
    val id: String,
    val moduleId: String,
    val filePath: String,
    val packageName: String,
    val name: String,
    val kind: DeclarationKind,
    val visibility: SymbolVisibility,
    val receiverType: String?,
    val normalizedReceiverType: String? = null,
    val typeParameters: List<String>,
    val parameters: List<ScannedParameter>,
    val returnType: String?,
    val normalizedReturnType: String? = null,
    val modifiers: Set<String>,
    val isExpect: Boolean,
    val isActual: Boolean,
    val isExternal: Boolean,
    val isSuspend: Boolean,
    val startByte: Long,
    val endByte: Long,
    val startChar: Int,
    val endChar: Int,
    val bodyStartByte: Long?,
    val bodyEndByte: Long?,
    val sourceSlice: String,
    val referencedNames: Set<String>,
    val referencedQualifiedTypes: Set<String>,
    val provisionalFeatures: Set<String>,
    val provisionalUnknowns: Set<String>,
    val hasTopLevelInitializerEffect: Boolean,
    val actualModifierSpans: List<IntRange> = emptyList(),
)

/** Scanned summary of a single Kotlin source file. */
data class ScannedFile(
    val moduleId: String,
    val path: String,
    val sha256: String,
    val packageName: String,
    val imports: List<ScannedImport>,
    val declarations: List<ScannedDeclaration>,
    val uncertain: Boolean,
    val uncertaintyReasons: List<String>,
    val tokenCount: Int,
    val byteLength: Long,
) {
    fun toIndexedManifestFile(): ManifestFile {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val manifestDecls = declarations
            .map { d ->
                ManifestDeclaration(
                    id = d.id,
                    start = d.startByte,
                    end = d.endByte,
                    status = ManifestStatus.INDEXED,
                    requirements = ManifestRequirements(
                        features = d.provisionalFeatures.sortedWith(cmp),
                        apiIds = emptyList(),
                        capabilities = emptyList(),
                        unknown = d.provisionalUnknowns.sortedWith(cmp),
                    ),
                    references = emptyList(),
                )
            }
            .sortedWith(
                compareBy<ManifestDeclaration> { it.start }
                    .thenBy { it.end }
                    .thenBy(cmp) { it.id }
            )
        val fileUnknown = LinkedHashSet<String>()
        if (uncertain) {
            uncertaintyReasons.forEach { fileUnknown += "file:$it" }
        }
        val declUnion = ManifestRequirements.unionAll(manifestDecls.map { it.requirements })
        val reqs = if (fileUnknown.isEmpty()) {
            declUnion
        } else {
            declUnion union ManifestRequirements(unknown = fileUnknown.toList())
        }
        return ManifestFile(
            path = path,
            sha256 = sha256,
            status = ManifestStatus.INDEXED,
            requirements = reqs,
            declarations = manifestDecls,
        )
    }
}

/**
 * Bounded, lexer-based tolerant Kotlin source scanner.
 *
 * Understands nested block comments, line comments, escaped strings with nested `${...}`
 * interpolation, raw triple-quoted strings with `${...}` interpolation, char literals,
 * backtick identifiers, modifiers, annotations, and balanced delimiters. Produces exact
 * zero-based half-open UTF-8 byte spans `[startByte, endByte)` and stable module-qualified
 * declaration IDs without regex hacks.
 */
object TolerantKotlinScanner {
    private val MODIFIERS = setOf(
        "public", "internal", "private", "protected",
        "expect", "actual", "suspend", "inline", "noinline", "crossinline",
        "data", "sealed", "enum", "open", "abstract", "final", "override",
        "const", "lateinit", "operator", "infix", "tailrec", "vararg",
        "external", "value", "annotation", "inner", "out", "in", "reified",
    )

    private val DECL_KEYWORDS = setOf("fun", "val", "var", "class", "interface", "object", "typealias")

    private val CONTINUATION_TEXTS = setOf(
        "=", "+", "-", "*", "/", "%", "&&", "||", "==", "!=", "===", "!==",
        "<", ">", "<=", ">=", ".", "?.", "?:", ",", "->", ":", "::",
        "else", "if", "when", "try", "catch", "finally", "in", "!in", "is", "!is", "as", "as?",
    )

    private val KOTLIN_CORE_TYPES = setOf(
        "Any", "Nothing", "Unit",
        "Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char", "String",
        "UByte", "UShort", "UInt", "ULong",
        "Array", "BooleanArray", "ByteArray", "ShortArray", "IntArray", "LongArray",
        "FloatArray", "DoubleArray", "CharArray",
        "UByteArray", "UShortArray", "UIntArray", "ULongArray",
        "Comparable", "Throwable", "Exception", "Pair", "Triple",
        "Number", "CharSequence", "Enum", "Function",
    )

    private val KOTLIN_COLLECTION_TYPES = setOf(
        "Iterable", "MutableIterable", "Collection", "MutableCollection",
        "List", "MutableList", "Set", "MutableSet", "Map", "MutableMap",
        "Iterator", "MutableIterator", "Sequence",
    )

    private val UNSUPPORTED_PLATFORM_PREFIXES = listOf(
        "java.", "javax.", "android.", "androidx.", "sun.", "jdk.", "kotlinx.cinterop.",
    )

    private enum class TokKind {
        IDENT,
        NUMBER,
        STRING,
        CHAR,
        SYMBOL,
    }

    private data class Tok(
        val kind: TokKind,
        val text: String,
        val startChar: Int,
        val endChar: Int,
        val precededByNewline: Boolean,
        val embeddedTokens: List<Tok> = emptyList(),
    )

    fun scan(
        moduleId: String,
        path: String,
        code: String,
        sha256: String = ManifestHashes.sha256Hex(code),
        limits: ScanLimits = ScanLimits(),
    ): ScannedFile {
        val charToByte = buildCharToUtf8ByteOffsets(code)
        val byteLen = charToByte[code.length].toLong()
        val lexResult = lex(code, limits)
        val tokens = lexResult.tokens
        val uncertainties = ArrayList<String>(lexResult.uncertainties)

        var idx = 0
        var packageName = ""
        val imports = ArrayList<ScannedImport>()
        val explicitImportMap = LinkedHashMap<String, String>() // simpleName -> fqName

        // Skip leading @file:... annotations before package/imports
        while (idx < tokens.size && isFileAnnotationAt(tokens, idx)) {
            idx = skipAnnotation(tokens, idx)
        }

        // Parse optional package header
        if (idx < tokens.size && tokens[idx].kind == TokKind.IDENT && tokens[idx].text == "package") {
            idx++
            val parts = ArrayList<String>()
            while (idx < tokens.size && tokens[idx].kind == TokKind.IDENT) {
                parts += stripBackticks(tokens[idx].text)
                idx++
                if (idx < tokens.size && tokens[idx].text == ".") {
                    idx++
                } else {
                    break
                }
            }
            if (idx < tokens.size && tokens[idx].text == ";") idx++
            packageName = parts.joinToString(".")
        }

        // Parse imports (and any interleaved @file:... annotations)
        while (idx < tokens.size) {
            if (isFileAnnotationAt(tokens, idx)) {
                idx = skipAnnotation(tokens, idx)
                continue
            }
            if (tokens[idx].kind == TokKind.IDENT && tokens[idx].text == "import") {
                val impStartChar = tokens[idx].startChar
                idx++
                val parts = ArrayList<String>()
                var isStar = false
                while (idx < tokens.size) {
                    if (tokens[idx].text == "*") {
                        isStar = true
                        idx++
                        break
                    }
                    if (tokens[idx].kind == TokKind.IDENT) {
                        parts += stripBackticks(tokens[idx].text)
                        idx++
                        if (idx < tokens.size && tokens[idx].text == ".") {
                            idx++
                        } else {
                            break
                        }
                    } else {
                        break
                    }
                }
                var alias: String? = null
                if (!isStar && idx + 1 < tokens.size && tokens[idx].text == "as" && tokens[idx + 1].kind == TokKind.IDENT) {
                    alias = stripBackticks(tokens[idx + 1].text)
                    idx += 2
                }
                if (idx < tokens.size && tokens[idx].text == ";") idx++
                val impEndChar = tokens[idx - 1].endChar
                if (parts.isNotEmpty()) {
                    val fq = parts.joinToString(".")
                    val imp = ScannedImport(
                        fqName = fq,
                        isStar = isStar,
                        alias = alias,
                        startChar = impStartChar,
                        endChar = impEndChar,
                    )
                    imports += imp
                    if (!isStar) {
                        explicitImportMap[imp.importedSimpleName] = fq
                    }
                }
            } else {
                break
            }
        }

        // Pre-scan top-level declared type names in this file so unimported same-package types normalize consistently
        val sameFileDeclaredTypes = preScanTopLevelTypeNames(tokens, idx)

        // Parse top-level declarations
        val declarations = ArrayList<ScannedDeclaration>()
        val usedIds = HashSet<String>()

        while (idx < tokens.size) {
            if (tokens[idx].text == ";") {
                idx++
                continue
            }
            if (isFileAnnotationAt(tokens, idx)) {
                idx = skipAnnotation(tokens, idx)
                continue
            }

            val declStartTok = idx
            // Collect annotations & modifiers
            val modifiers = LinkedHashSet<String>()
            while (idx < tokens.size) {
                if (tokens[idx].text == "@") {
                    idx = skipAnnotation(tokens, idx)
                    continue
                }
                val t = tokens[idx]
                if (t.kind == TokKind.IDENT && t.text in MODIFIERS) {
                    modifiers += t.text
                    idx++
                    continue
                }
                // Handle `fun interface`
                if (t.kind == TokKind.IDENT && t.text == "fun" &&
                    idx + 1 < tokens.size && tokens[idx + 1].kind == TokKind.IDENT && tokens[idx + 1].text == "interface"
                ) {
                    modifiers += "fun"
                    idx++
                    continue
                }
                break
            }

            if (idx >= tokens.size) {
                if (modifiers.isNotEmpty()) {
                    uncertainties += "dangling-modifiers"
                }
                break
            }

            val kw = tokens[idx]
            if (kw.kind != TokKind.IDENT || kw.text !in DECL_KEYWORDS) {
                uncertainties += "unexpected-top-level-token:${kw.text}"
                idx = advanceToNextTopLevelBoundary(tokens, idx + 1)
                continue
            }

            val parsed = when (kw.text) {
                "fun" -> parseFunctionDecl(
                    tokens, declStartTok, idx, moduleId, path, packageName,
                    modifiers, explicitImportMap, sameFileDeclaredTypes, imports, code, charToByte, uncertainties,
                )
                "val", "var" -> parsePropertyDecl(
                    tokens, declStartTok, idx, moduleId, path, packageName,
                    modifiers, explicitImportMap, sameFileDeclaredTypes, imports, code, charToByte, uncertainties,
                )
                "class", "interface", "object" -> parseTypeDecl(
                    tokens, declStartTok, idx, moduleId, path, packageName,
                    modifiers, explicitImportMap, sameFileDeclaredTypes, imports, code, charToByte, uncertainties,
                )
                "typealias" -> parseTypeAliasDecl(
                    tokens, declStartTok, idx, moduleId, path, packageName,
                    modifiers, explicitImportMap, sameFileDeclaredTypes, imports, code, charToByte, uncertainties,
                )
                else -> null
            }

            if (parsed == null) {
                uncertainties += "unparseable-declaration:${kw.text}"
                idx = advanceToNextTopLevelBoundary(tokens, idx + 1)
            } else {
                val (decl, nextIdx) = parsed
                val finalDecl = if (usedIds.add(decl.id)) {
                    decl
                } else {
                    val disambiguated = "${decl.id}@${decl.startByte}"
                    usedIds.add(disambiguated)
                    decl.copy(id = disambiguated)
                }
                declarations += finalDecl
                idx = nextIdx
            }
        }

        return ScannedFile(
            moduleId = moduleId,
            path = path,
            sha256 = sha256,
            packageName = packageName,
            imports = imports,
            declarations = declarations,
            uncertain = uncertainties.isNotEmpty(),
            uncertaintyReasons = uncertainties.distinct(),
            tokenCount = tokens.size,
            byteLength = byteLen,
        )
    }

    private fun parseFunctionDecl(
        tokens: List<Tok>,
        declStartIdx: Int,
        kwIdx: Int,
        moduleId: String,
        path: String,
        packageName: String,
        modifiers: Set<String>,
        importMap: Map<String, String>,
        sameFileTypes: Set<String>,
        imports: List<ScannedImport>,
        code: String,
        charToByte: IntArray,
        uncertainties: MutableList<String>,
    ): Pair<ScannedDeclaration, Int>? {
        var i = kwIdx + 1
        val typeParams = ArrayList<String>()
        if (i < tokens.size && tokens[i].text == "<") {
            val (tpList, afterTp) = readTypeParameterNames(tokens, i)
            typeParams += tpList
            i = afterTp
        }

        // Parse optional receiver type (including parenthesized function-type receivers) + function name up to '('
        val openParenIdx = findFunctionParamOpenParen(tokens, i)
        if (openParenIdx <= i) {
            uncertainties += "malformed-fun-header"
            return null
        }

        val nameTok = tokens[openParenIdx - 1]
        if (nameTok.kind != TokKind.IDENT) {
            uncertainties += "missing-fun-name"
            return null
        }
        val name = stripBackticks(nameTok.text)
        val receiverType = if (openParenIdx - 2 >= i && tokens[openParenIdx - 2].text == ".") {
            joinTypeTokens(tokens, i, openParenIdx - 2)
        } else {
            null
        }

        val closeParenIdx = findMatchingDelimiter(tokens, openParenIdx, "(", ")")
        if (closeParenIdx < 0) {
            uncertainties += "unbalanced-fun-params:$name"
            return null
        }
        val params = parseParameterList(tokens, openParenIdx + 1, closeParenIdx, code, importMap, packageName, sameFileTypes, typeParams)
        i = closeParenIdx + 1

        // Optional return type `: ReturnType`
        var returnType: String? = null
        if (i < tokens.size && tokens[i].text == ":") {
            i++
            val retStart = i
            i = skipTypeExpr(tokens, i)
            if (i > retStart) {
                returnType = joinTypeTokens(tokens, retStart, i)
            }
        }

        // Optional `where` clause
        if (i < tokens.size && tokens[i].text == "where") {
            i++
            while (i < tokens.size && tokens[i].text != "{" && tokens[i].text != "=" && !startsTopLevelDecl(tokens, i)) {
                i++
            }
        }

        var bodyStartChar: Int? = null
        var bodyEndChar: Int? = null
        val endIdxExclusive: Int

        if (i < tokens.size && tokens[i].text == "{") {
            val closeBrace = findMatchingDelimiter(tokens, i, "{", "}")
            if (closeBrace < 0) {
                uncertainties += "unbalanced-fun-body:$name"
                return null
            }
            bodyStartChar = tokens[i].startChar
            bodyEndChar = tokens[closeBrace].endChar
            endIdxExclusive = closeBrace + 1
        } else if (i < tokens.size && tokens[i].text == "=") {
            val exprStart = i + 1
            val exprEnd = findExpressionBodyEnd(tokens, exprStart)
            if (exprStart < exprEnd) {
                bodyStartChar = tokens[exprStart].startChar
                bodyEndChar = tokens[exprEnd - 1].endChar
            }
            endIdxExclusive = exprEnd
        } else {
            // Bodyless declaration (e.g. `expect fun foo(x: Int): Int` or `external fun ...`)
            endIdxExclusive = i
        }

        val visibility = extractVisibility(modifiers)
        val declStartChar = tokens[declStartIdx].startChar
        val declEndChar = tokens[endIdxExclusive - 1].endChar
        val startByte = charToByte[declStartChar].toLong()
        val endByte = charToByte[declEndChar].toLong()

        val normReceiver = receiverType?.let { normalizeTypeName(it, importMap, typeParams, packageName, sameFileTypes) }
        val normReturn = returnType?.let { normalizeTypeName(it, importMap, typeParams, packageName, sameFileTypes) }

        val id = buildFunctionId(
            moduleId = moduleId,
            packageName = packageName,
            filePath = path,
            visibility = visibility,
            receiverType = normReceiver,
            typeParams = typeParams,
            name = name,
            params = params,
        )

        val referencedNames = collectIdentifiers(tokens, declStartIdx, endIdxExclusive)
        val qualifiedRefs = collectQualifiedReferences(tokens, declStartIdx, endIdxExclusive, importMap, imports)
        val provisionalFeatures = detectProvisionalFeatures(
            kind = DeclarationKind.FUNCTION,
            modifiers = modifiers,
            receiverType = receiverType,
            typeParams = typeParams,
            params = params,
            returnType = returnType,
            tokens = tokens,
            startIdx = declStartIdx,
            endIdx = endIdxExclusive,
        )
        val provisionalUnknowns = detectProvisionalUnknowns(
            fqName = fqName(packageName, name),
            modifiers = modifiers,
            signatureTypes = buildList {
                normReceiver?.let { add(it) }
                params.forEach { add(it.normalizedType) }
                normReturn?.let { add(it) }
            },
            qualifiedRefs = qualifiedRefs,
            tokens = tokens,
            bodyStartIdx = kwIdx,
            endIdx = endIdxExclusive,
            params = params,
        )

        return ScannedDeclaration(
            id = id,
            moduleId = moduleId,
            filePath = path,
            packageName = packageName,
            name = name,
            kind = DeclarationKind.FUNCTION,
            visibility = visibility,
            receiverType = receiverType,
            normalizedReceiverType = normReceiver,
            typeParameters = typeParams,
            parameters = params,
            returnType = returnType,
            normalizedReturnType = normReturn,
            modifiers = modifiers,
            isExpect = "expect" in modifiers,
            isActual = "actual" in modifiers,
            isExternal = "external" in modifiers,
            isSuspend = "suspend" in modifiers,
            startByte = startByte,
            endByte = endByte,
            startChar = declStartChar,
            endChar = declEndChar,
            bodyStartByte = bodyStartChar?.let { charToByte[it].toLong() },
            bodyEndByte = bodyEndChar?.let { charToByte[it].toLong() },
            sourceSlice = code.substring(declStartChar, declEndChar),
            referencedNames = referencedNames,
            referencedQualifiedTypes = qualifiedRefs,
            provisionalFeatures = provisionalFeatures,
            provisionalUnknowns = provisionalUnknowns,
            hasTopLevelInitializerEffect = false,
            actualModifierSpans = if ("actual" in modifiers) collectActualModifierSpans(tokens, declStartIdx, endIdxExclusive) else emptyList(),
        ) to endIdxExclusive
    }

    private fun parsePropertyDecl(
        tokens: List<Tok>,
        declStartIdx: Int,
        kwIdx: Int,
        moduleId: String,
        path: String,
        packageName: String,
        modifiers: Set<String>,
        importMap: Map<String, String>,
        sameFileTypes: Set<String>,
        imports: List<ScannedImport>,
        code: String,
        charToByte: IntArray,
        uncertainties: MutableList<String>,
    ): Pair<ScannedDeclaration, Int>? {
        var i = kwIdx + 1
        val typeParams = ArrayList<String>()
        if (i < tokens.size && tokens[i].text == "<") {
            val (tpList, afterTp) = readTypeParameterNames(tokens, i)
            typeParams += tpList
            i = afterTp
        }

        // Read receiver? + name
        val nameStart = i
        while (i < tokens.size &&
            tokens[i].text != ":" &&
            tokens[i].text != "=" &&
            tokens[i].text != "by" &&
            tokens[i].text != ";" &&
            !(i > nameStart && tokens[i].precededByNewline)
        ) {
            if (tokens[i].text == "<") {
                val close = findMatchingDelimiter(tokens, i, "<", ">")
                i = if (close >= 0) close + 1 else i + 1
            } else {
                i++
            }
        }
        if (i <= nameStart) {
            uncertainties += "missing-property-name"
            return null
        }
        val nameTok = tokens[i - 1]
        if (nameTok.kind != TokKind.IDENT) {
            uncertainties += "invalid-property-name"
            return null
        }
        val name = stripBackticks(nameTok.text)
        val receiverType = if (i - 2 >= nameStart && tokens[i - 2].text == ".") {
            joinTypeTokens(tokens, nameStart, i - 2)
        } else {
            null
        }

        var propType: String? = null
        if (i < tokens.size && tokens[i].text == ":") {
            i++
            val tStart = i
            i = skipTypeExpr(tokens, i)
            if (i > tStart) {
                propType = joinTypeTokens(tokens, tStart, i)
            }
        }

        var bodyStartChar: Int? = null
        var bodyEndChar: Int? = null
        var hasInit = false
        if (i < tokens.size && (tokens[i].text == "=" || tokens[i].text == "by")) {
            hasInit = true
            val exprStart = i + 1
            val exprEnd = findExpressionBodyEnd(tokens, exprStart)
            if (exprStart < exprEnd) {
                bodyStartChar = tokens[exprStart].startChar
                bodyEndChar = tokens[exprEnd - 1].endChar
            }
            i = exprEnd
        }

        // Optional getter / setter accessors following property header
        while (i < tokens.size) {
            var look = i
            while (look < tokens.size && tokens[look].text in setOf("private", "internal", "public", "protected", "inline")) {
                look++
            }
            if (look < tokens.size && (tokens[look].text == "get" || tokens[look].text == "set") &&
                look + 1 < tokens.size && tokens[look + 1].text == "("
            ) {
                val closeP = findMatchingDelimiter(tokens, look + 1, "(", ")")
                if (closeP < 0) {
                    uncertainties += "unbalanced-accessor:$name"
                    return null
                }
                var aIdx = closeP + 1
                if (aIdx < tokens.size && tokens[aIdx].text == "{") {
                    val closeB = findMatchingDelimiter(tokens, aIdx, "{", "}")
                    if (closeB < 0) {
                        uncertainties += "unbalanced-accessor-body:$name"
                        return null
                    }
                    aIdx = closeB + 1
                } else if (aIdx < tokens.size && tokens[aIdx].text == "=") {
                    aIdx = findExpressionBodyEnd(tokens, aIdx + 1)
                }
                i = aIdx
            } else {
                break
            }
        }

        val visibility = extractVisibility(modifiers)
        val declStartChar = tokens[declStartIdx].startChar
        val declEndChar = tokens[i - 1].endChar
        val startByte = charToByte[declStartChar].toLong()
        val endByte = charToByte[declEndChar].toLong()

        val normReceiver = receiverType?.let { normalizeTypeName(it, importMap, typeParams, packageName, sameFileTypes) }
        val normPropType = propType?.let { normalizeTypeName(it, importMap, typeParams, packageName, sameFileTypes) }

        val id = buildPropertyId(
            moduleId = moduleId,
            packageName = packageName,
            filePath = path,
            visibility = visibility,
            receiverType = normReceiver,
            name = name,
        )

        val referencedNames = collectIdentifiers(tokens, declStartIdx, i)
        val qualifiedRefs = collectQualifiedReferences(tokens, declStartIdx, i, importMap, imports)
        val provisionalFeatures = detectProvisionalFeatures(
            kind = DeclarationKind.PROPERTY,
            modifiers = modifiers,
            receiverType = receiverType,
            typeParams = typeParams,
            params = emptyList(),
            returnType = propType,
            tokens = tokens,
            startIdx = declStartIdx,
            endIdx = i,
        )
        val provisionalUnknowns = detectProvisionalUnknowns(
            fqName = fqName(packageName, name),
            modifiers = modifiers,
            signatureTypes = buildList {
                normReceiver?.let { add(it) }
                normPropType?.let { add(it) }
            },
            qualifiedRefs = qualifiedRefs,
            tokens = tokens,
            bodyStartIdx = kwIdx,
            endIdx = i,
            params = emptyList(),
        )

        return ScannedDeclaration(
            id = id,
            moduleId = moduleId,
            filePath = path,
            packageName = packageName,
            name = name,
            kind = DeclarationKind.PROPERTY,
            visibility = visibility,
            receiverType = receiverType,
            normalizedReceiverType = normReceiver,
            typeParameters = typeParams,
            parameters = emptyList(),
            returnType = propType,
            normalizedReturnType = normPropType,
            modifiers = modifiers,
            isExpect = "expect" in modifiers,
            isActual = "actual" in modifiers,
            isExternal = "external" in modifiers,
            isSuspend = false,
            startByte = startByte,
            endByte = endByte,
            startChar = declStartChar,
            endChar = declEndChar,
            bodyStartByte = bodyStartChar?.let { charToByte[it].toLong() },
            bodyEndByte = bodyEndChar?.let { charToByte[it].toLong() },
            sourceSlice = code.substring(declStartChar, declEndChar),
            referencedNames = referencedNames,
            referencedQualifiedTypes = qualifiedRefs,
            provisionalFeatures = provisionalFeatures,
            provisionalUnknowns = provisionalUnknowns,
            hasTopLevelInitializerEffect = hasInit && receiverType == null,
            actualModifierSpans = if ("actual" in modifiers) collectActualModifierSpans(tokens, declStartIdx, i) else emptyList(),
        ) to i
    }

    private fun parseTypeDecl(
        tokens: List<Tok>,
        declStartIdx: Int,
        kwIdx: Int,
        moduleId: String,
        path: String,
        packageName: String,
        modifiers: Set<String>,
        importMap: Map<String, String>,
        sameFileTypes: Set<String>,
        imports: List<ScannedImport>,
        code: String,
        charToByte: IntArray,
        uncertainties: MutableList<String>,
    ): Pair<ScannedDeclaration, Int>? {
        val kw = tokens[kwIdx].text
        var i = kwIdx + 1
        if (i >= tokens.size || tokens[i].kind != TokKind.IDENT) {
            uncertainties += "missing-type-name:$kw"
            return null
        }
        val name = stripBackticks(tokens[i].text)
        i++

        val typeParams = ArrayList<String>()
        if (i < tokens.size && tokens[i].text == "<") {
            val (tpList, afterTp) = readTypeParameterNames(tokens, i)
            typeParams += tpList
            i = afterTp
        }

        // Optional primary constructor
        var ctorParams: List<ScannedParameter> = emptyList()
        var look = i
        while (look < tokens.size && (tokens[look].text == "@" || tokens[look].text in MODIFIERS)) {
            look = if (tokens[look].text == "@") skipAnnotation(tokens, look) else look + 1
        }
        if (look < tokens.size && tokens[look].text == "constructor") {
            look++
        }
        if (look < tokens.size && tokens[look].text == "(") {
            val closeP = findMatchingDelimiter(tokens, look, "(", ")")
            if (closeP < 0) {
                uncertainties += "unbalanced-ctor-params:$name"
                return null
            }
            ctorParams = parseParameterList(tokens, look + 1, closeP, code, importMap, packageName, sameFileTypes, typeParams)
            i = closeP + 1
        }

        // Optional supertype list `: Foo(...), Bar` and `where` clause
        if (i < tokens.size && tokens[i].text == ":") {
            i++
            while (i < tokens.size && tokens[i].text != "{" && tokens[i].text != ";" && !startsTopLevelDecl(tokens, i)) {
                when (tokens[i].text) {
                    "(" -> {
                        val close = findMatchingDelimiter(tokens, i, "(", ")")
                        if (close < 0) {
                            uncertainties += "unbalanced-super-call:$name"
                            return null
                        }
                        i = close + 1
                    }
                    "<" -> {
                        val close = findMatchingDelimiter(tokens, i, "<", ">")
                        i = if (close >= 0) close + 1 else i + 1
                    }
                    else -> i++
                }
            }
        }
        if (i < tokens.size && tokens[i].text == "where") {
            i++
            while (i < tokens.size && tokens[i].text != "{" && tokens[i].text != ";" && !startsTopLevelDecl(tokens, i)) {
                i++
            }
        }

        var bodyStartChar: Int? = null
        var bodyEndChar: Int? = null
        if (i < tokens.size && tokens[i].text == "{") {
            val closeBrace = findMatchingDelimiter(tokens, i, "{", "}")
            if (closeBrace < 0) {
                uncertainties += "unbalanced-class-body:$name"
                return null
            }
            bodyStartChar = tokens[i].startChar
            bodyEndChar = tokens[closeBrace].endChar
            i = closeBrace + 1
        }

        val kind = when {
            kw == "interface" -> DeclarationKind.INTERFACE
            kw == "object" -> DeclarationKind.OBJECT
            "enum" in modifiers -> DeclarationKind.ENUM_CLASS
            else -> DeclarationKind.CLASS
        }
        val visibility = extractVisibility(modifiers)
        val declStartChar = tokens[declStartIdx].startChar
        val declEndChar = tokens[i - 1].endChar
        val startByte = charToByte[declStartChar].toLong()
        val endByte = charToByte[declEndChar].toLong()

        val id = buildTypeId(moduleId, packageName, path, visibility, name)
        val referencedNames = collectIdentifiers(tokens, declStartIdx, i)
        val qualifiedRefs = collectQualifiedReferences(tokens, declStartIdx, i, importMap, imports)
        val provisionalFeatures = detectProvisionalFeatures(
            kind = kind,
            modifiers = modifiers,
            receiverType = null,
            typeParams = typeParams,
            params = ctorParams,
            returnType = null,
            tokens = tokens,
            startIdx = declStartIdx,
            endIdx = i,
        )
        val provisionalUnknowns = detectProvisionalUnknowns(
            fqName = fqName(packageName, name),
            modifiers = modifiers,
            signatureTypes = ctorParams.map { it.normalizedType },
            qualifiedRefs = qualifiedRefs,
            tokens = tokens,
            bodyStartIdx = kwIdx,
            endIdx = i,
            params = ctorParams,
        )

        return ScannedDeclaration(
            id = id,
            moduleId = moduleId,
            filePath = path,
            packageName = packageName,
            name = name,
            kind = kind,
            visibility = visibility,
            receiverType = null,
            typeParameters = typeParams,
            parameters = ctorParams,
            returnType = null,
            modifiers = modifiers,
            isExpect = "expect" in modifiers,
            isActual = "actual" in modifiers,
            isExternal = "external" in modifiers,
            isSuspend = false,
            startByte = startByte,
            endByte = endByte,
            startChar = declStartChar,
            endChar = declEndChar,
            bodyStartByte = bodyStartChar?.let { charToByte[it].toLong() },
            bodyEndByte = bodyEndChar?.let { charToByte[it].toLong() },
            sourceSlice = code.substring(declStartChar, declEndChar),
            referencedNames = referencedNames,
            referencedQualifiedTypes = qualifiedRefs,
            provisionalFeatures = provisionalFeatures,
            provisionalUnknowns = provisionalUnknowns,
            hasTopLevelInitializerEffect = (kind == DeclarationKind.OBJECT),
            actualModifierSpans = if ("actual" in modifiers) collectActualModifierSpans(tokens, declStartIdx, i) else emptyList(),
        ) to i
    }

    private fun parseTypeAliasDecl(
        tokens: List<Tok>,
        declStartIdx: Int,
        kwIdx: Int,
        moduleId: String,
        path: String,
        packageName: String,
        modifiers: Set<String>,
        importMap: Map<String, String>,
        sameFileTypes: Set<String>,
        imports: List<ScannedImport>,
        code: String,
        charToByte: IntArray,
        uncertainties: MutableList<String>,
    ): Pair<ScannedDeclaration, Int>? {
        var i = kwIdx + 1
        if (i >= tokens.size || tokens[i].kind != TokKind.IDENT) {
            uncertainties += "missing-typealias-name"
            return null
        }
        val name = stripBackticks(tokens[i].text)
        i++
        val typeParams = ArrayList<String>()
        if (i < tokens.size && tokens[i].text == "<") {
            val (tpList, afterTp) = readTypeParameterNames(tokens, i)
            typeParams += tpList
            i = afterTp
        }
        if (i >= tokens.size || tokens[i].text != "=") {
            uncertainties += "malformed-typealias:$name"
            return null
        }
        i++
        val targetStart = i
        i = skipTypeExpr(tokens, i)
        val targetType = if (i > targetStart) joinTypeTokens(tokens, targetStart, i) else null

        val visibility = extractVisibility(modifiers)
        val declStartChar = tokens[declStartIdx].startChar
        val declEndChar = tokens[i - 1].endChar
        val id = buildTypeId(moduleId, packageName, path, visibility, name)
        val referencedNames = collectIdentifiers(tokens, declStartIdx, i)
        val qualifiedRefs = collectQualifiedReferences(tokens, declStartIdx, i, importMap, imports)

        val normTarget = targetType?.let { normalizeTypeName(it, importMap, typeParams, packageName, sameFileTypes) }

        return ScannedDeclaration(
            id = id,
            moduleId = moduleId,
            filePath = path,
            packageName = packageName,
            name = name,
            kind = DeclarationKind.TYPEALIAS,
            visibility = visibility,
            receiverType = null,
            typeParameters = typeParams,
            parameters = emptyList(),
            returnType = targetType,
            normalizedReturnType = normTarget,
            modifiers = modifiers,
            isExpect = "expect" in modifiers,
            isActual = "actual" in modifiers,
            isExternal = "external" in modifiers,
            isSuspend = false,
            startByte = charToByte[declStartChar].toLong(),
            endByte = charToByte[declEndChar].toLong(),
            startChar = declStartChar,
            endChar = declEndChar,
            bodyStartByte = null,
            bodyEndByte = null,
            sourceSlice = code.substring(declStartChar, declEndChar),
            referencedNames = referencedNames,
            referencedQualifiedTypes = qualifiedRefs,
            provisionalFeatures = setOf("syntax.typealias"),
            provisionalUnknowns = detectProvisionalUnknowns(
                fqName = fqName(packageName, name),
                modifiers = modifiers,
                signatureTypes = listOfNotNull(normTarget),
                qualifiedRefs = qualifiedRefs,
                tokens = tokens,
                bodyStartIdx = kwIdx,
                endIdx = i,
                params = emptyList(),
            ),
            hasTopLevelInitializerEffect = false,
            actualModifierSpans = if ("actual" in modifiers) collectActualModifierSpans(tokens, declStartIdx, i) else emptyList(),
        ) to i
    }

    private fun parseParameterList(
        tokens: List<Tok>,
        startIdx: Int,
        endIdxExclusive: Int,
        code: String,
        importMap: Map<String, String>,
        packageName: String,
        sameFileTypes: Set<String>,
        typeParams: List<String>,
    ): List<ScannedParameter> {
        val result = ArrayList<ScannedParameter>()
        var i = startIdx
        while (i < endIdxExclusive) {
            var isVararg = false
            // Skip parameter annotations / modifiers / val / var
            while (i < endIdxExclusive) {
                val t = tokens[i]
                if (t.text == "@") {
                    i = skipAnnotation(tokens, i).coerceAtMost(endIdxExclusive)
                    continue
                }
                if (t.text == "vararg") {
                    isVararg = true
                    i++
                    continue
                }
                if (t.text in MODIFIERS || t.text == "val" || t.text == "var") {
                    i++
                    continue
                }
                break
            }
            if (i >= endIdxExclusive) break
            val pName = stripBackticks(tokens[i].text)
            i++
            var typeText = "Any"
            if (i < endIdxExclusive && tokens[i].text == ":") {
                i++
                val typeStart = i
                i = skipTypeExprBounded(tokens, i, endIdxExclusive)
                if (i > typeStart) {
                    typeText = joinTypeTokens(tokens, typeStart, i)
                }
            }
            var hasDefault = false
            var defaultExprText: String? = null
            if (i < endIdxExclusive && tokens[i].text == "=") {
                hasDefault = true
                i++
                val defStart = i
                var depth = 0
                while (i < endIdxExclusive) {
                    val tx = tokens[i].text
                    when (tx) {
                        "(", "[", "{", "<" -> depth++
                        ")", "]", "}", ">" -> if (depth > 0) depth--
                        "," -> if (depth == 0) break
                    }
                    i++
                }
                if (defStart < i) {
                    defaultExprText = code.substring(tokens[defStart].startChar, tokens[i - 1].endChar).trim()
                }
            }
            if (i < endIdxExclusive && tokens[i].text == ",") i++
            result += ScannedParameter(
                name = pName,
                typeText = typeText,
                normalizedType = normalizeTypeName(typeText, importMap, typeParams, packageName, sameFileTypes),
                hasDefault = hasDefault,
                defaultExprText = defaultExprText,
                isVararg = isVararg,
            )
        }
        return result
    }

    private fun readTypeParameterNames(tokens: List<Tok>, ltIdx: Int): Pair<List<String>, Int> {
        val close = findMatchingDelimiter(tokens, ltIdx, "<", ">")
        if (close < 0) return emptyList<String>() to (ltIdx + 1)
        val names = ArrayList<String>()
        var i = ltIdx + 1
        var depth = 0
        var expectName = true
        while (i < close) {
            val t = tokens[i]
            when (t.text) {
                "<", "(" -> depth++
                ">", ")" -> if (depth > 0) depth--
                "," -> if (depth == 0) expectName = true
                ":" -> if (depth == 0) expectName = false
                else -> if (depth == 0 && expectName && t.kind == TokKind.IDENT && t.text !in MODIFIERS) {
                    names += stripBackticks(t.text)
                    expectName = false
                }
            }
            i++
        }
        return names to (close + 1)
    }

    private fun skipTypeExpr(tokens: List<Tok>, startIdx: Int): Int =
        skipTypeExprBounded(tokens, startIdx, tokens.size)

    private fun skipTypeExprBounded(tokens: List<Tok>, startIdx: Int, limitIdx: Int): Int {
        var i = startIdx
        // Skip modifiers/annotations on type (e.g. `suspend () -> Unit`)
        while (i < limitIdx && (tokens[i].text == "@" || tokens[i].text == "suspend")) {
            i = if (tokens[i].text == "@") skipAnnotation(tokens, i).coerceAtMost(limitIdx) else i + 1
        }
        if (i >= limitIdx) return i
        if (tokens[i].text == "(") {
            val close = findMatchingDelimiter(tokens, i, "(", ")")
            if (close in i until limitIdx) {
                i = close + 1
                if (i < limitIdx && tokens[i].text == "->") {
                    return skipTypeExprBounded(tokens, i + 1, limitIdx)
                }
                if (i < limitIdx && tokens[i].text == "?") i++
                return i
            }
        }
        // Dotted identifier chain + optional generic args + optional nullable `?` + optional function type `.() -> R`
        while (i < limitIdx && tokens[i].kind == TokKind.IDENT) {
            i++
            if (i < limitIdx && tokens[i].text == "<") {
                val close = findMatchingDelimiter(tokens, i, "<", ">")
                if (close in i until limitIdx) i = close + 1
            }
            if (i < limitIdx && tokens[i].text == ".") {
                if (i + 1 < limitIdx && tokens[i + 1].text == "(") {
                    val close = findMatchingDelimiter(tokens, i + 1, "(", ")")
                    if (close in (i + 1) until limitIdx) {
                        i = close + 1
                        if (i < limitIdx && tokens[i].text == "->") {
                            return skipTypeExprBounded(tokens, i + 1, limitIdx)
                        }
                    }
                    break
                }
                i++
            } else {
                break
            }
        }
        if (i < limitIdx && tokens[i].text == "?") i++
        if (i < limitIdx && tokens[i].text == "->") {
            return skipTypeExprBounded(tokens, i + 1, limitIdx)
        }
        return i
    }

    private fun findExpressionBodyEnd(tokens: List<Tok>, startIdx: Int): Int {
        var i = startIdx
        var paren = 0
        var bracket = 0
        var brace = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (paren == 0 && bracket == 0 && brace == 0) {
                if (t.text == ";") return i
                if (i > startIdx && t.precededByNewline) {
                    val prevText = tokens[i - 1].text
                    if (prevText !in CONTINUATION_TEXTS && startsTopLevelDecl(tokens, i)) {
                        return i
                    }
                }
            }
            when (t.text) {
                "(" -> paren++
                ")" -> if (paren > 0) paren--
                "[" -> bracket++
                "]" -> if (bracket > 0) bracket--
                "{" -> brace++
                "}" -> if (brace > 0) brace--
            }
            i++
        }
        return i
    }

    private fun startsTopLevelDecl(tokens: List<Tok>, idx: Int): Boolean {
        if (idx >= tokens.size) return false
        val t = tokens[idx]
        if (t.text == "@") return true
        if (t.kind != TokKind.IDENT) return false
        if (t.text in DECL_KEYWORDS) return true
        if (t.text in MODIFIERS) {
            var j = idx + 1
            while (j < tokens.size && (tokens[j].text in MODIFIERS || tokens[j].text == "@")) {
                j = if (tokens[j].text == "@") skipAnnotation(tokens, j) else j + 1
            }
            return j < tokens.size && tokens[j].kind == TokKind.IDENT && tokens[j].text in DECL_KEYWORDS
        }
        return false
    }

    private fun advanceToNextTopLevelBoundary(tokens: List<Tok>, fromIdx: Int): Int {
        var i = fromIdx
        var brace = 0
        while (i < tokens.size) {
            when (tokens[i].text) {
                "{" -> brace++
                "}" -> if (brace > 0) brace--
            }
            if (brace == 0 && tokens[i].precededByNewline && startsTopLevelDecl(tokens, i)) {
                return i
            }
            i++
        }
        return tokens.size
    }

    private fun isFileAnnotationAt(tokens: List<Tok>, idx: Int): Boolean =
        idx + 2 < tokens.size && tokens[idx].text == "@" && tokens[idx + 1].text == "file" && tokens[idx + 2].text == ":"

    private fun skipAnnotation(tokens: List<Tok>, atIdx: Int): Int {
        var i = atIdx + 1
        // Optional use-site target e.g. `file:`, `get:`
        if (i + 1 < tokens.size && tokens[i].kind == TokKind.IDENT && tokens[i + 1].text == ":") {
            i += 2
        }
        if (i < tokens.size && tokens[i].text == "[") {
            val close = findMatchingDelimiter(tokens, i, "[", "]")
            return if (close >= 0) close + 1 else i + 1
        }
        while (i < tokens.size && tokens[i].kind == TokKind.IDENT) {
            i++
            if (i < tokens.size && tokens[i].text == ".") i++ else break
        }
        if (i < tokens.size && tokens[i].text == "<") {
            val close = findMatchingDelimiter(tokens, i, "<", ">")
            if (close >= 0) i = close + 1
        }
        if (i < tokens.size && tokens[i].text == "(") {
            val close = findMatchingDelimiter(tokens, i, "(", ")")
            if (close >= 0) i = close + 1
        }
        return i
    }

    /**
     * Locates the `(` opening a function's value-parameter list, properly skipping parenthesized
     * function-type receivers such as `fun (() -> Unit).runIt()` or `fun (suspend () -> Int).exec()`.
     */
    private fun findFunctionParamOpenParen(tokens: List<Tok>, startIdx: Int): Int {
        var i = startIdx
        var angle = 0
        while (i < tokens.size) {
            val tx = tokens[i].text
            if (angle == 0) {
                if (tx == "{" || tx == "=" || tx == ";") return -1
                if (tx == "(") {
                    val prevIsFunName = i > startIdx &&
                        tokens[i - 1].kind == TokKind.IDENT &&
                        !(i - 1 == startIdx && tokens[i - 1].text == "suspend")
                    if (prevIsFunName) {
                        return i
                    }
                    // Otherwise this '(' opens a parenthesized function-type receiver; skip balanced '(...)'
                    val close = findMatchingDelimiter(tokens, i, "(", ")")
                    if (close < 0) return -1
                    i = close + 1
                    continue
                }
            }
            when (tx) {
                "<" -> angle++
                ">" -> if (angle > 0) angle--
            }
            i++
        }
        return -1
    }

    private fun preScanTopLevelTypeNames(tokens: List<Tok>, fromIdx: Int): Set<String> {
        val names = LinkedHashSet<String>()
        var i = fromIdx
        var brace = 0
        while (i < tokens.size) {
            val t = tokens[i]
            when (t.text) {
                "{" -> brace++
                "}" -> if (brace > 0) brace--
            }
            if (brace == 0 && t.kind == TokKind.IDENT &&
                t.text in setOf("class", "interface", "object", "typealias") &&
                i + 1 < tokens.size && tokens[i + 1].kind == TokKind.IDENT
            ) {
                names += stripBackticks(tokens[i + 1].text)
            }
            i++
        }
        return names
    }

    /**
     * Collects exact lexer character ranges of `actual` modifier keywords inside a declaration
     * (including nested member `actual` modifiers inside `actual class`/`actual object`),
     * never touching string literals, comments, or value identifiers named `actual`.
     */
    private fun collectActualModifierSpans(tokens: List<Tok>, startIdx: Int, endIdx: Int): List<IntRange> {
        val spans = ArrayList<IntRange>()
        var k = startIdx
        while (k < endIdx) {
            val tok = tokens[k]
            if (tok.kind == TokKind.IDENT && tok.text == "actual" && k + 1 < endIdx) {
                val next = tokens[k + 1]
                val precedesDeclOrModifier = next.text == "@" ||
                    (next.kind == TokKind.IDENT && (next.text in MODIFIERS || next.text in DECL_KEYWORDS || next.text == "constructor"))
                if (precedesDeclOrModifier) {
                    spans += tok.startChar until tok.endChar
                }
            }
            k++
        }
        return spans
    }

    private fun findMatchingDelimiter(tokens: List<Tok>, openIdx: Int, open: String, close: String): Int {
        var depth = 0
        var i = openIdx
        while (i < tokens.size) {
            val tx = tokens[i].text
            if (tx == open) depth++
            else if (tx == close) {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }

    private fun joinTypeTokens(tokens: List<Tok>, start: Int, endExclusive: Int): String =
        buildString {
            for (k in start until endExclusive) {
                val tx = tokens[k].text
                if (k > start) {
                    val prev = tokens[k - 1].text
                    if (tx == "->" || prev == "->" || prev == ",") append(' ')
                    else if (prev == "suspend" || prev == "in" || prev == "out") append(' ')
                }
                append(tx)
            }
        }

    internal fun normalizeTypeName(
        rawType: String,
        importMap: Map<String, String>,
        typeParams: List<String>,
        packageName: String = "",
        samePackageTypes: Set<String> = emptySet(),
    ): String {
        val trimmed = rawType.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.endsWith("?")) {
            return normalizeTypeName(trimmed.dropLast(1), importMap, typeParams, packageName, samePackageTypes) + "?"
        }
        val lt = trimmed.indexOf('<')
        if (lt > 0 && trimmed.endsWith(">")) {
            val base = normalizeTypeName(trimmed.substring(0, lt), importMap, typeParams, packageName, samePackageTypes)
            val inner = splitTopLevelComma(trimmed.substring(lt + 1, trimmed.length - 1))
                .joinToString(",") { arg ->
                    val a = arg.trim()
                    when {
                        a == "*" -> "*"
                        a.startsWith("in ") -> "in " + normalizeTypeName(a.removePrefix("in "), importMap, typeParams, packageName, samePackageTypes)
                        a.startsWith("out ") -> "out " + normalizeTypeName(a.removePrefix("out "), importMap, typeParams, packageName, samePackageTypes)
                        else -> normalizeTypeName(a, importMap, typeParams, packageName, samePackageTypes)
                    }
                }
            return "$base<$inner>"
        }
        if ('(' in trimmed || "->" in trimmed) return trimmed
        if (trimmed in typeParams) return trimmed
        if ('.' in trimmed) return trimmed
        importMap[trimmed]?.let { return it }
        if (trimmed in KOTLIN_CORE_TYPES) return "kotlin.$trimmed"
        if (trimmed in KOTLIN_COLLECTION_TYPES) return "kotlin.collections.$trimmed"
        if (packageName.isNotEmpty() && trimmed in samePackageTypes) return "$packageName.$trimmed"
        return trimmed
    }

    private fun splitTopLevelComma(text: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var start = 0
        for (i in text.indices) {
            when (text[i]) {
                '<', '(' -> depth++
                '>', ')' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    out += text.substring(start, i)
                    start = i + 1
                }
            }
        }
        out += text.substring(start)
        return out
    }

    private fun buildFunctionId(
        moduleId: String,
        packageName: String,
        filePath: String,
        visibility: SymbolVisibility,
        receiverType: String?,
        typeParams: List<String>,
        name: String,
        params: List<ScannedParameter>,
    ): String = buildString {
        append(moduleId).append('#')
        if (packageName.isNotEmpty()) append(packageName).append('.')
        if (visibility == SymbolVisibility.PRIVATE) append(filePath).append("#private.")
        if (receiverType != null) append(receiverType).append('.')
        if (typeParams.isNotEmpty()) append('<').append(typeParams.joinToString(",")).append('>')
        append(name)
        append('(')
        append(params.joinToString(",") { it.normalizedType })
        append(')')
    }

    private fun buildPropertyId(
        moduleId: String,
        packageName: String,
        filePath: String,
        visibility: SymbolVisibility,
        receiverType: String?,
        name: String,
    ): String = buildString {
        append(moduleId).append('#')
        if (packageName.isNotEmpty()) append(packageName).append('.')
        if (visibility == SymbolVisibility.PRIVATE) append(filePath).append("#private.")
        if (receiverType != null) append(receiverType).append('.')
        append(name)
    }

    private fun buildTypeId(
        moduleId: String,
        packageName: String,
        filePath: String,
        visibility: SymbolVisibility,
        name: String,
    ): String = buildString {
        append(moduleId).append('#')
        if (packageName.isNotEmpty()) append(packageName).append('.')
        if (visibility == SymbolVisibility.PRIVATE) append(filePath).append("#private.")
        append(name)
    }

    private fun extractVisibility(modifiers: Set<String>): SymbolVisibility = when {
        "private" in modifiers -> SymbolVisibility.PRIVATE
        "internal" in modifiers -> SymbolVisibility.INTERNAL
        "protected" in modifiers -> SymbolVisibility.PROTECTED
        else -> SymbolVisibility.PUBLIC
    }

    private fun fqName(packageName: String, name: String): String =
        if (packageName.isEmpty()) name else "$packageName.$name"

    private fun stripBackticks(ident: String): String =
        if (ident.length >= 2 && ident.startsWith("`") && ident.endsWith("`")) {
            ident.substring(1, ident.length - 1)
        } else ident

    private fun collectIdentifiers(tokens: List<Tok>, start: Int, endExclusive: Int): Set<String> {
        val names = LinkedHashSet<String>()
        fun collectFrom(list: List<Tok>, from: Int, to: Int) {
            for (k in from until to) {
                val tok = list[k]
                if (tok.kind == TokKind.IDENT) {
                    names += stripBackticks(tok.text)
                }
                if (tok.embeddedTokens.isNotEmpty()) {
                    collectFrom(tok.embeddedTokens, 0, tok.embeddedTokens.size)
                }
            }
        }
        collectFrom(tokens, start, endExclusive)
        return names
    }

    private fun collectQualifiedReferences(
        tokens: List<Tok>,
        start: Int,
        endExclusive: Int,
        importMap: Map<String, String>,
        imports: List<ScannedImport>,
    ): Set<String> {
        val refs = LinkedHashSet<String>()
        fun collectFrom(list: List<Tok>, from: Int, to: Int) {
            var k = from
            while (k < to) {
                val tok = list[k]
                if (tok.embeddedTokens.isNotEmpty()) {
                    collectFrom(tok.embeddedTokens, 0, tok.embeddedTokens.size)
                }
                if (tok.kind == TokKind.IDENT) {
                    val chain = ArrayList<String>()
                    chain += stripBackticks(tok.text)
                    var j = k + 1
                    while (j + 1 < to && list[j].text == "." && list[j + 1].kind == TokKind.IDENT) {
                        chain += stripBackticks(list[j + 1].text)
                        j += 2
                    }
                    if (chain.size >= 2) {
                        refs += chain.joinToString(".")
                    } else {
                        importMap[chain[0]]?.let { refs += it }
                    }
                    k = j
                } else {
                    k++
                }
            }
        }
        collectFrom(tokens, start, endExclusive)
        for (imp in imports) {
            if (imp.isStar && UNSUPPORTED_PLATFORM_PREFIXES.any { imp.fqName.startsWith(it.removeSuffix(".")) }) {
                refs += "${imp.fqName}.*"
            }
        }
        return refs
    }

    private fun detectProvisionalFeatures(
        kind: DeclarationKind,
        modifiers: Set<String>,
        receiverType: String?,
        typeParams: List<String>,
        params: List<ScannedParameter>,
        returnType: String?,
        tokens: List<Tok>,
        startIdx: Int,
        endIdx: Int,
    ): Set<String> {
        val features = LinkedHashSet<String>()
        when (kind) {
            DeclarationKind.CLASS -> {
                if ("data" in modifiers) features += "syntax.data-class"
                else if ("sealed" in modifiers) features += "syntax.sealed-class"
                else if ("value" in modifiers) features += "syntax.value-class"
                else features += "syntax.class"
            }
            DeclarationKind.INTERFACE -> {
                if ("fun" in modifiers) features += "syntax.fun-interface"
                else features += "syntax.interface"
            }
            DeclarationKind.OBJECT -> features += "syntax.object"
            DeclarationKind.ENUM_CLASS -> features += "syntax.enum-class"
            DeclarationKind.TYPEALIAS -> features += "syntax.typealias"
            DeclarationKind.FUNCTION -> {
                if (receiverType != null) features += "syntax.extension-function"
            }
            DeclarationKind.PROPERTY -> {
                if (receiverType != null) features += "syntax.extension-property"
                if ("const" in modifiers) features += "syntax.const-val"
            }
            DeclarationKind.CONSTRUCTOR -> {}
        }
        if ("private" in modifiers || "internal" in modifiers || "protected" in modifiers) {
            features += "syntax.visibility"
        }
        if ("operator" in modifiers) features += "calls.operator-overloading"
        if ("infix" in modifiers) features += "calls.infix"
        if ("inline" in modifiers) features += "calls.inline"
        if ("tailrec" in modifiers) features += "calls.tailrec"
        if (typeParams.isNotEmpty()) features += "types.generics"
        if (params.any { it.hasDefault }) features += "syntax.default-arguments"
        if (params.any { it.isVararg }) features += "syntax.vararg"
        for (p in params) {
            if (p.typeText.endsWith("?")) features += "types.nullable"
            if ("->" in p.typeText) features += "types.function-types"
        }
        if (returnType?.endsWith("?") == true) features += "types.nullable"
        for (k in startIdx until endIdx) {
            val t = tokens[k]
            if (t.kind == TokKind.IDENT) {
                when (t.text) {
                    "when" -> features += "syntax.when"
                    "try", "catch", "throw" -> features += "syntax.try-catch"
                    "by" -> features += "syntax.delegation"
                    "companion" -> features += "syntax.companion-object"
                }
            } else if (t.kind == TokKind.STRING) {
                features += "types.string"
            }
        }
        return features
    }

    private fun detectProvisionalUnknowns(
        fqName: String,
        modifiers: Set<String>,
        signatureTypes: List<String>,
        qualifiedRefs: Set<String>,
        tokens: List<Tok>,
        bodyStartIdx: Int,
        endIdx: Int,
        params: List<ScannedParameter>,
    ): Set<String> {
        val unknowns = LinkedHashSet<String>()
        if ("expect" in modifiers) unknowns += "expect:$fqName"
        if ("external" in modifiers) unknowns += "modifier:external"
        if ("suspend" in modifiers) unknowns += "modifier:suspend"

        val unknownParamNames = HashSet<String>()
        for (p in params) {
            if (UNSUPPORTED_PLATFORM_PREFIXES.any { p.normalizedType.startsWith(it) }) {
                unknowns += "signature:${p.normalizedType}"
                unknownParamNames += p.name
            }
        }
        for (sig in signatureTypes) {
            if (UNSUPPORTED_PLATFORM_PREFIXES.any { sig.startsWith(it) }) {
                unknowns += "signature:$sig"
            }
        }
        for (q in qualifiedRefs) {
            if (UNSUPPORTED_PLATFORM_PREFIXES.any { q.startsWith(it) }) {
                if ("signature:$q" !in unknowns) {
                    unknowns += "unresolved:$q"
                }
            }
        }
        // Detect member calls on parameters of unknown platform types (e.g. `file.writeText(...)`)
        if (unknownParamNames.isNotEmpty()) {
            var k = bodyStartIdx
            while (k + 2 < endIdx) {
                if (tokens[k].kind == TokKind.IDENT &&
                    tokens[k].text in unknownParamNames &&
                    tokens[k + 1].text == "." &&
                    tokens[k + 2].kind == TokKind.IDENT
                ) {
                    unknowns += "unresolved:${tokens[k].text}.${tokens[k + 2].text}"
                }
                k++
            }
        }
        return unknowns
    }

    internal fun buildCharToUtf8ByteOffsets(code: String): IntArray {
        val map = IntArray(code.length + 1)
        var bytePos = 0
        var i = 0
        while (i < code.length) {
            map[i] = bytePos
            val c = code[i].code
            when {
                c < 0x80 -> {
                    bytePos += 1
                    i++
                }
                c < 0x800 -> {
                    bytePos += 2
                    i++
                }
                c in 0xD800..0xDBFF && i + 1 < code.length && code[i + 1].code in 0xDC00..0xDFFF -> {
                    map[i + 1] = bytePos
                    bytePos += 4
                    i += 2
                }
                else -> {
                    bytePos += 3
                    i++
                }
            }
        }
        map[code.length] = bytePos
        return map
    }

    private data class LexResult(
        val tokens: List<Tok>,
        val uncertainties: List<String>,
    )

    private fun lex(code: String, limits: ScanLimits): LexResult = KotlinLexer(code, limits).run()

    private class KotlinLexer(
        private val code: String,
        private val limits: ScanLimits,
    ) {
        private val n: Int = code.length
        private val tokens = ArrayList<Tok>()
        private val uncertainties = ArrayList<String>()
        private var sawNewline = true
        private var nestingDepth = 0
        private var totalTokensEmitted = 0

        fun run(): LexResult {
            var i = 0
            while (i < n) {
                i = scanNextToken(i, tokens, trackDelimiters = true)
            }
            if (nestingDepth != 0) {
                uncertainties += "unbalanced-delimiters"
            }
            return LexResult(tokens, uncertainties)
        }

        private fun addTok(
            target: MutableList<Tok>,
            kind: TokKind,
            start: Int,
            end: Int,
            trackDelimiters: Boolean,
            embedded: List<Tok> = emptyList(),
        ) {
            totalTokensEmitted++
            if (totalTokensEmitted > limits.maxTokens) {
                throw SourceScanLimitException("Source token count exceeds limit ${limits.maxTokens}")
            }
            val text = code.substring(start, end)
            if (trackDelimiters && kind == TokKind.SYMBOL) {
                if (text == "{" || text == "(" || text == "[") {
                    nestingDepth++
                    if (nestingDepth > limits.maxNestingDepth) {
                        throw SourceScanLimitException("Source nesting depth exceeds limit ${limits.maxNestingDepth}")
                    }
                } else if (text == "}" || text == ")" || text == "]") {
                    if (nestingDepth > 0) nestingDepth--
                    else uncertainties += "unmatched-closing:$text"
                }
            }
            target += Tok(kind, text, start, end, sawNewline, embedded)
            sawNewline = false
        }

        private fun scanNextToken(pos: Int, target: MutableList<Tok>, trackDelimiters: Boolean): Int {
            var i = pos
            val c = code[i]
            when {
                c == '\n' -> {
                    sawNewline = true
                    return i + 1
                }
                c == ' ' || c == '\t' || c == '\r' -> {
                    return i + 1
                }
                c == '/' && i + 1 < n && code[i + 1] == '/' -> {
                    i += 2
                    while (i < n && code[i] != '\n') i++
                    return i
                }
                c == '/' && i + 1 < n && code[i + 1] == '*' -> {
                    val start = i
                    i = skipNestedBlockComment(i)
                    if (code.substring(start, i.coerceAtMost(n)).contains('\n')) {
                        sawNewline = true
                    }
                    return i
                }
                c == '"' -> {
                    val start = i
                    val embedded = ArrayList<Tok>()
                    i = if (i + 2 < n && code[i + 1] == '"' && code[i + 2] == '"') {
                        skipRawString(i, embedded)
                    } else {
                        skipRegularString(i, embedded)
                    }
                    addTok(target, TokKind.STRING, start, i.coerceAtMost(n), trackDelimiters, embedded)
                    return i
                }
                c == '\'' -> {
                    val start = i
                    i = skipCharLiteral(i)
                    addTok(target, TokKind.CHAR, start, i.coerceAtMost(n), trackDelimiters)
                    return i
                }
                c == '`' -> {
                    val start = i
                    i++
                    while (i < n && code[i] != '`' && code[i] != '\n') i++
                    if (i < n && code[i] == '`') {
                        i++
                    } else {
                        uncertainties += "unterminated-backtick-identifier"
                    }
                    addTok(target, TokKind.IDENT, start, i, trackDelimiters)
                    return i
                }
                c.isLetter() || c == '_' -> {
                    val start = i
                    i++
                    while (i < n && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                    addTok(target, TokKind.IDENT, start, i, trackDelimiters)
                    return i
                }
                c.isDigit() -> {
                    val start = i
                    i++
                    while (i < n && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                    if (i + 1 < n && code[i] == '.' && code[i + 1].isDigit()) {
                        i += 2
                        while (i < n && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                    }
                    addTok(target, TokKind.NUMBER, start, i, trackDelimiters)
                    return i
                }
                else -> {
                    val start = i
                    val three = if (i + 2 < n) code.substring(i, i + 3) else ""
                    val two = if (i + 1 < n) code.substring(i, i + 2) else ""
                    when {
                        three == "===" || three == "!==" || three == "..<" -> i += 3
                        two in setOf("->", "?.", "?:", "::", "==", "!=", "<=", ">=", "&&", "||", "..", "++", "--", "+=", "-=", "*=", "/=", "%=", "!!") -> i += 2
                        else -> i += 1
                    }
                    addTok(target, TokKind.SYMBOL, start, i, trackDelimiters)
                    return i
                }
            }
        }

        private fun scanInterpolatedBlock(startBraceIdx: Int, embedded: MutableList<Tok>): Int {
            var pos = startBraceIdx + 1
            var depth = 1
            if (nestingDepth + depth > limits.maxNestingDepth) {
                throw SourceScanLimitException("Template interpolation nesting exceeds limit ${limits.maxNestingDepth}")
            }
            while (pos < n && depth > 0) {
                val c = code[pos]
                when {
                    c == '{' -> {
                        depth++
                        if (nestingDepth + depth > limits.maxNestingDepth) {
                            throw SourceScanLimitException("Template interpolation nesting exceeds limit ${limits.maxNestingDepth}")
                        }
                        pos++
                    }
                    c == '}' -> {
                        depth--
                        pos++
                    }
                    else -> {
                        val savedNewline = sawNewline
                        pos = scanNextToken(pos, embedded, trackDelimiters = false)
                        sawNewline = savedNewline
                    }
                }
            }
            if (depth != 0) {
                uncertainties += "unterminated-string-interpolation"
            }
            return pos
        }

        private fun skipRegularString(startQuote: Int, embedded: MutableList<Tok>): Int {
            var pos = startQuote + 1
            while (pos < n) {
                val c = code[pos]
                when {
                    c == '\\' -> pos += 2
                    c == '"' -> return pos + 1
                    c == '\n' -> {
                        uncertainties += "unterminated-string-literal"
                        return pos
                    }
                    c == '$' && pos + 1 < n && code[pos + 1] == '{' -> {
                        pos = scanInterpolatedBlock(pos + 1, embedded)
                    }
                    c == '$' && pos + 1 < n && (code[pos + 1].isLetter() || code[pos + 1] == '_') -> {
                        val idStart = pos + 1
                        var idEnd = idStart + 1
                        while (idEnd < n && (code[idEnd].isLetterOrDigit() || code[idEnd] == '_')) idEnd++
                        embedded += Tok(TokKind.IDENT, code.substring(idStart, idEnd), idStart, idEnd, false)
                        pos = idEnd
                    }
                    else -> pos++
                }
            }
            uncertainties += "unterminated-string-literal"
            return pos
        }

        private fun skipRawString(startQuote: Int, embedded: MutableList<Tok>): Int {
            var pos = startQuote + 3
            while (pos < n) {
                if (code[pos] == '"' && pos + 2 < n && code[pos + 1] == '"' && code[pos + 2] == '"') {
                    var end = pos + 3
                    while (end < n && code[end] == '"') end++
                    return end
                }
                if (code[pos] == '$' && pos + 1 < n && code[pos + 1] == '{') {
                    pos = scanInterpolatedBlock(pos + 1, embedded)
                } else if (code[pos] == '$' && pos + 1 < n && (code[pos + 1].isLetter() || code[pos + 1] == '_')) {
                    val idStart = pos + 1
                    var idEnd = idStart + 1
                    while (idEnd < n && (code[idEnd].isLetterOrDigit() || code[idEnd] == '_')) idEnd++
                    embedded += Tok(TokKind.IDENT, code.substring(idStart, idEnd), idStart, idEnd, false)
                    pos = idEnd
                } else {
                    pos++
                }
            }
            uncertainties += "unterminated-raw-string"
            return pos
        }

        private fun skipCharLiteral(startQuote: Int): Int {
            var pos = startQuote + 1
            while (pos < n) {
                val c = code[pos]
                if (c == '\\') {
                    pos += 2
                } else if (c == '\'') {
                    return pos + 1
                } else if (c == '\n') {
                    uncertainties += "unterminated-char-literal"
                    return pos
                } else {
                    pos++
                }
            }
            uncertainties += "unterminated-char-literal"
            return pos
        }

        private fun skipNestedBlockComment(startSlash: Int): Int {
            var pos = startSlash + 2
            var depth = 1
            while (pos < n && depth > 0) {
                if (code[pos] == '/' && pos + 1 < n && code[pos + 1] == '*') {
                    depth++
                    pos += 2
                } else if (code[pos] == '*' && pos + 1 < n && code[pos + 1] == '/') {
                    depth--
                    pos += 2
                } else {
                    pos++
                }
            }
            if (depth != 0) {
                uncertainties += "unterminated-block-comment"
            }
            return pos
        }
    }
}
