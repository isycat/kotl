package com.sunnychung.lib.multiplatform.kotlite.stdlib.generator

import com.sunnychung.lib.multiplatform.kotlite.CodeGenerator
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.extension.resolveGenericParameterTypeToUpperBound
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionTypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.PropertyDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.TypeNode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterNode
import com.sunnychung.lib.multiplatform.kotlite.model.isPrimitive
import com.sunnychung.lib.multiplatform.kotlite.model.isPrimitiveWithValue

internal val isDebug: Boolean = false

internal class StdLibDelegationCodeGenerator(val name: String, val code: String, val outputPackage: String, val config: KotliteModuleConfig) {
    val parser = Parser(Lexer(name, code))
    val extensionProperties: List<PropertyDeclarationNode>
    val functionInterfaces: List<FunctionDeclarationNode>

    init {
        val parsed = parser.libHeaderFile()
        extensionProperties = parsed.filterIsInstance<PropertyDeclarationNode>()
        functionInterfaces = parsed.filterIsInstance<FunctionDeclarationNode>()
    }

    init {
        if (name.any { !it.isJavaIdentifierPart() }) {
            throw IllegalArgumentException("Provided name should be a valid String that can be included as a part of a Kotlin identifier")
        }
    }

    fun generate(): String {
        return """
/** Generated code. DO NOT MODIFY! Changes to this file will be overwritten. **/

package $outputPackage

import com.sunnychung.lib.multiplatform.kotlite.model.AnyType
import com.sunnychung.lib.multiplatform.kotlite.model.BindingContract
import com.sunnychung.lib.multiplatform.kotlite.model.BindingEffect
import com.sunnychung.lib.multiplatform.kotlite.model.BooleanValue
import com.sunnychung.lib.multiplatform.kotlite.model.ByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.ComparableRuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.CharValue
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.DelegatedValue
import com.sunnychung.lib.multiplatform.kotlite.model.DoubleValue
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FloatValue
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionType
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.IterableValue
import com.sunnychung.lib.multiplatform.kotlite.model.IteratorClass
import com.sunnychung.lib.multiplatform.kotlite.model.IteratorValue
import com.sunnychung.lib.multiplatform.kotlite.model.KotlinValueHolder
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.ListClass
import com.sunnychung.lib.multiplatform.kotlite.model.ListValue
import com.sunnychung.lib.multiplatform.kotlite.model.LongValue
import com.sunnychung.lib.multiplatform.kotlite.model.NothingType
import com.sunnychung.lib.multiplatform.kotlite.model.NullValue
import com.sunnychung.lib.multiplatform.kotlite.model.ObjectType
import com.sunnychung.lib.multiplatform.kotlite.model.PairClass
import com.sunnychung.lib.multiplatform.kotlite.model.PairValue
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveIterableValue
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveIteratorValue
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveType
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveTypeName
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxDisposition
import com.sunnychung.lib.multiplatform.kotlite.model.ShortValue
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameterType
import com.sunnychung.lib.multiplatform.kotlite.model.UByteValue
import com.sunnychung.lib.multiplatform.kotlite.model.UIntValue
import com.sunnychung.lib.multiplatform.kotlite.model.ULongValue
import com.sunnychung.lib.multiplatform.kotlite.model.UShortValue
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.UnitType
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import com.sunnychung.lib.multiplatform.kotlite.util.wrapPrimitiveValueAsRuntimeValue

${config.imports.joinToString("") { "import $it\n" } }

${config.typeAliases.toList().joinToString { "typealias ${it.first} = ${it.second}\n" }}

abstract class Abstract${name}LibModule : LibraryModule("$name") {
    override val classes = emptyList<ProvidedClassDefinition>()

    override val properties = listOf<ExtensionProperty>(${extensionProperties.joinToString("") { "\n${it.generate(SourcePosition(name, it.position.lineNum, it.position.col), indent(8))},\n" }}
    )
    
    override val globalProperties = emptyList<GlobalProperty>()
    
    override val functions = listOf<CustomFunctionDefinition>(${functionInterfaces.joinToString("") { "\n${it.generate(SourcePosition(name, it.position.lineNum, it.position.col), indent(8))},\n" }}
    )
}
"""
    }

    fun FunctionDeclarationNode.generate(position: SourcePosition, indent: String): String {
        with (ScopedDelegationCodeGenerator(
            moduleName = this@StdLibDelegationCodeGenerator.name,
            typeParameterNodes = typeParameters,
            isNullAware = modifiers.contains(FunctionModifier.nullaware),
        )) {
            return generate(position, indent)
        }
    }

    fun PropertyDeclarationNode.generate(position: SourcePosition, indent: String): String {
        with (ScopedDelegationCodeGenerator(
            moduleName = this@StdLibDelegationCodeGenerator.name,
            typeParameterNodes = typeParameters,
            isNullAware = false,
        )) {
            return generate(position, indent)
        }
    }
}

internal class ScopedDelegationCodeGenerator(
    private val moduleName: String,
    private val typeParameterNodes: List<TypeParameterNode>,
    private val isNullAware: Boolean,
) {

    val typeParameters = typeParameterNodes.associate {
        it.name to (it.typeUpperBound ?: TypeNode(SourcePosition.NONE, "Any", null, true))
    }

    val typeParametersUsedIn = mutableMapOf<String, String>()

//    private fun resolveTypeParameterNodeRetainTypeParameters(node: TypeNode): TypeNode {
//        if (typeParameters.containsKey(node.name) && node.arguments == null) {
//            return TypeNode(node.position, node.name, TypeNode(node.position, node.name, null, false))
//        }
//        return TypeNode(node.position, node.name, node.arguments?.map { resolveTypeParameterNodeRetainTypeParameters(it) }, node.isNullable)
//    }

    val typeParameterNodesRetainTypeParameters = typeParameterNodes.map { TypeParameterNode(
        it.position, it.name, if (it.typeUpperBound == null && typeParameters.containsKey(it.name)) {
            TypeNode(SourcePosition.NONE, it.name, null, false)
        } else {
//            it.typeUpperBound?.let { resolveTypeParameterNodeRetainTypeParameters(it) }
            it.typeUpperBound
        }
    ) }

    fun resolve(type: TypeNode): TypeNode {
        return type.resolveGenericParameterTypeToUpperBound(typeParameterNodes)
    }

    fun resolveForWrap(type: TypeNode): TypeNode {
        return type.resolveGenericParameterTypeToUpperBound(typeParameterNodes, isKeepTypeParameter = true)
    }

    fun FunctionDeclarationNode.generate(position: SourcePosition, indent: String): String {
        if (receiver != null && receiver!!.name in this@ScopedDelegationCodeGenerator.typeParameters) {
            // receiver itself is a type parameter
            typeParametersUsedIn[receiver!!.name] = "receiver"
        }
        valueParameters.forEachIndexed { index, it ->
            if (it.type.name in this@ScopedDelegationCodeGenerator.typeParameters) {
                typeParametersUsedIn[it.type.name] = "args[$index]"
            }
        }

        val (prechargeCode, prechargedAllocation) = generatePrecharge(this)
        val (customCallExpr, customHandlesAllocation) = generateMeteredCall(this)
        val postChargeCode = generatePostCharge(this, prechargedAllocation || customHandlesAllocation)
        val callExpr = customCallExpr ?: "${
            if (receiver != null) {
                if (receiver!!.name.endsWith(".Companion")) {
                    "${receiver!!.name}."
                } else {
                    "unwrappedReceiver."
                }
            } else ""
        }$name(${
            if (valueParameters.size == 1 && valueParameters.first().modifiers.contains(FunctionValueParameterModifier.vararg)) {
                "*${valueParameters.first().name}_.${
                    if (valueParameters.first().type.name == "Byte") {
                        "toByteArray()"
                    } else {
                        "toTypedArray()"
                    }
                }"
            } else {
                valueParameters.joinToString(", ") { it.name + "_" }
            }
        })"
        val contractSuffix = generateContractSuffix(this)

        return """CustomFunctionDefinition(
    receiverType = ${receiver?.let { "\"${it.descriptiveName().escape()}\"" } ?: "null"},
    functionName = "${name.escape()}",
    returnType = "${returnType.descriptiveName()}",
    parameterTypes = listOf(${if (valueParameters.isNotEmpty()) "\n${valueParameters.joinToString("") { "${it.generate(indent(8))},\n" }}${indent(4)}" else ""}),
    typeParameters = ${if (typeParameters.isEmpty()) "emptyList()" else "listOf(${typeParameters.joinToString("") {
        "\n${it.generate(indent(8))}," }
    }\n${indent(4)})"},
    modifiers = setOf<FunctionModifier>(${modifiers.filter { it != FunctionModifier.nullaware }.joinToString(", ") {
        "FunctionModifier.${it.name}" }
    }),
    executable = { interpreter, receiver, args, typeArgs ->
        ${
            if (receiver != null && !receiver!!.name.endsWith(".Companion")) {
                "val unwrappedReceiver = ${unwrap("receiver", receiver!!)}"
            } else ""
        }
    ${valueParameters.mapIndexed { i, it ->
            "${indent(4)}val ${it.name}_ = ${unwrap("args[$i]", it.type, it.modifiers.contains(FunctionValueParameterModifier.vararg))}\n"
        }.joinToString("")}${if (prechargeCode.isNotEmpty()) "\n${indent(8)}$prechargeCode" else ""}
        val result = $callExpr${if (postChargeCode.isNotEmpty()) "\n${indent(8)}$postChargeCode" else ""}
        ${wrap("result", returnType)}
    },
    position = SourcePosition(filename = "${position.filename}", lineNum = ${position.lineNum}, col = ${position.col}),
)$contractSuffix""".prependIndent(indent)
    }

    private fun generateContractSuffix(fn: FunctionDeclarationNode): String {
        if (moduleName == "Regex") {
            return ".withContract(BindingContract(id = \"stdlib.regex.${fn.name}\", effects = setOf(BindingEffect.UNINTERRUPTIBLE), interruptible = false, sandboxDisposition = SandboxDisposition.DENIED))"
        }
        if (fn.name in setOf("random", "randomOrNull", "shuffle", "shuffled")) {
            return ".withContract(BindingContract(id = \"stdlib.${moduleName.lowercase()}.${fn.name}\", effects = setOf(BindingEffect.NON_DETERMINISTIC), sandboxDisposition = SandboxDisposition.ALLOWED))"
        }
        return ""
    }

    private fun generateMeteredCall(fn: FunctionDeclarationNode): Pair<String?, Boolean> {
        val recv = fn.receiver?.name
        val paramTypes = fn.valueParameters.map { it.type.name }
        val paramNames = fn.valueParameters.map { it.name }
        return when {
            moduleName == "Core" && recv == null && fn.name == "repeat" && fn.valueParameters.size == 2 ->
                "MeteredOps.meteredRepeat(interpreter, times_, action_)" to true
            recv == "String" && fn.name == "indexOf" && paramTypes == listOf("String", "Int", "Boolean") ->
                "MeteredOps.meteredIndexOf(interpreter, unwrappedReceiver, string_, startIndex_, ignoreCase_)" to true
            recv == "String" && fn.name == "lastIndexOf" && paramTypes == listOf("String", "Int", "Boolean") ->
                "MeteredOps.meteredLastIndexOf(interpreter, unwrappedReceiver, string_, startIndex_, ignoreCase_)" to true
            recv == "String" && fn.name == "contains" && paramTypes == listOf("String", "Boolean") ->
                "MeteredOps.meteredContains(interpreter, unwrappedReceiver, other_, ignoreCase_)" to true
            recv == "String" && fn.name == "replace" && paramTypes == listOf("String", "String", "Boolean") ->
                "MeteredOps.meteredReplaceString(interpreter, unwrappedReceiver, oldValue_, newValue_, ignoreCase_)" to true
            recv == "String" && fn.name == "replaceFirst" && paramTypes == listOf("String", "String", "Boolean") ->
                "MeteredOps.meteredReplaceFirstString(interpreter, unwrappedReceiver, oldValue_, newValue_, ignoreCase_)" to true
            (recv == "Iterable" || recv == "PrimitiveIterable") && fn.name == "joinToString" && paramNames.size == 6 ->
                "MeteredOps.meteredJoinToString(interpreter, unwrappedReceiver, separator_, prefix_, postfix_, limit_, truncated_, transform_)" to true
            recv == "ByteArray" && fn.name == "joinToString" && paramNames.size == 6 ->
                "MeteredOps.meteredByteArrayJoinToString(interpreter, unwrappedReceiver, separator_, prefix_, postfix_, limit_, truncated_, transform_)" to true
            recv == "List" && fn.name == "asReversed" && paramNames.isEmpty() ->
                "MeteredOps.flatReversed(unwrappedReceiver)" to true
            recv == "List" && fn.name == "subList" && paramNames == listOf("fromIndex", "toIndex") ->
                "MeteredOps.flatSubList(unwrappedReceiver, fromIndex_, toIndex_)" to true
            recv == "List" && fn.receiver?.isNullable == true && fn.name == "orEmpty" && paramNames.isEmpty() ->
                "MeteredOps.flatOrEmptyList(unwrappedReceiver)" to true
            recv == "Set" && fn.receiver?.isNullable == true && fn.name == "orEmpty" && paramNames.isEmpty() ->
                "MeteredOps.meteredOrEmptySet(interpreter, unwrappedReceiver)" to true
            else -> null to false
        }
    }

    /** Returns `(kotlinCode, prechargedAllocation)` for a generated function. */
    private fun generatePrecharge(fn: FunctionDeclarationNode): Pair<String, Boolean> {
        val recv = fn.receiver?.name
        val recvNullable = fn.receiver?.isNullable == true
        val paramNames = fn.valueParameters.map { it.name }
        val paramTypes = fn.valueParameters.map { it.type.name }
        return when {
            recv == null && (fn.name == "List" || fn.name == "MutableList") && paramNames.firstOrNull() == "size" ->
                "MeteredOps.prechargeListInit(interpreter, size_)" to true
            recv == "ByteArray" && fn.name == "asList" ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeListInit(interpreter, unwrappedReceiver.size)" to true
            recv == "ByteArray" && fn.name == "copyOf" && paramNames.isEmpty() ->
                "MeteredOps.prechargeByteArray(interpreter, unwrappedReceiver.size); MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to true
            recv == "ByteArray" && fn.name == "copyOf" && paramNames == listOf("newSize") ->
                "MeteredOps.prechargeByteArray(interpreter, newSize_); MeteredOps.prechargeLinearWork(interpreter, newSize_.coerceAtLeast(0))" to true
            recv == "ByteArray" && fn.name == "copyOfRange" ->
                "MeteredOps.prechargeByteArrayLong(interpreter, toIndex_.toLong() - fromIndex_.toLong()); MeteredOps.prechargeLinearWork(interpreter, (toIndex_ - fromIndex_).coerceAtLeast(0))" to true
            recv == "ByteArray" && fn.name == "plus" && paramTypes == listOf("Byte") ->
                "MeteredOps.prechargeByteArrayLong(interpreter, unwrappedReceiver.size.toLong() + 1L); MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to true
            recv == "ByteArray" && fn.name == "plus" && paramTypes == listOf("ByteArray") ->
                "MeteredOps.prechargeByteArrayLong(interpreter, unwrappedReceiver.size.toLong() + elements_.size.toLong()); MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size + elements_.size)" to true
            recv == "ByteArray" && fn.name in setOf("reversedArray", "sortedArray", "sortedArrayDescending", "toList", "toSet", "reversed", "sorted", "sortedDescending", "decodeToString") ->
                if (fn.name.startsWith("sorted")) {
                    "MeteredOps.prechargeSortWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeByteArray(interpreter, unwrappedReceiver.size)" to true
                } else {
                    "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeByteArray(interpreter, unwrappedReceiver.size)" to true
                }
            recv == "ByteArray" && fn.name in setOf("map", "mapIndexed", "drop", "dropLast", "take", "takeLast") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeListInit(interpreter, unwrappedReceiver.size)" to true
            recv == "ByteArray" && fn.name == "contentToString" ->
                "unwrappedReceiver?.let { MeteredOps.prechargeLinearWork(interpreter, it.size); MeteredOps.prechargeStringChars(interpreter, it.size.toLong() * 6L + 2L) }" to true
            recv == "ByteArray" && fn.name in setOf("sort", "sortDescending") ->
                "MeteredOps.prechargeSortWork(interpreter, unwrappedReceiver.size)" to false
            recv == "ByteArray" && fn.name in setOf("fill", "reverse", "sum", "average", "max", "min", "indexOf", "indexOfFirst", "indexOfLast", "firstOrNull", "forEach", "forEachIndexed", "onEach", "onEachIndexed", "contentEquals", "contentHashCode") ->
                (if (recvNullable) "unwrappedReceiver?.let { MeteredOps.prechargeLinearWork(interpreter, it.size) }" else "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)") to false
            recv == "MutableList" && fn.name in setOf("sort", "sortDescending", "sortBy", "sortByDescending") ->
                "MeteredOps.prechargeSortWork(interpreter, unwrappedReceiver.size)" to false
            recv == "MutableList" && fn.name in setOf("fill", "removeAt") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to false
            (recv == "Iterable" || recv == "PrimitiveIterable") && fn.name in setOf("sorted", "sortedDescending", "sortedBy", "sortedByDescending") ->
                "MeteredOps.prechargeIterableSort(interpreter, unwrappedReceiver)" to true
            (recv == "Iterable" || recv == "PrimitiveIterable") && fn.name == "windowed" ->
                "MeteredOps.prechargeWindowed(interpreter, unwrappedReceiver, size_, step_, partialWindows_)" to true
            (recv == "Iterable" || recv == "PrimitiveIterable") && fn.name == "chunked" ->
                "MeteredOps.prechargeChunked(interpreter, unwrappedReceiver, size_)" to true
            (recv == "Iterable" || recv == "PrimitiveIterable") && fn.name in setOf("toList", "toMutableList", "toSet", "toMutableSet", "reversed", "map", "mapIndexed", "mapNotNull", "filter", "filterNot", "filterIndexed", "distinct", "distinctBy", "groupBy", "associate", "associateBy", "associateWith", "partition", "zip", "zipWithNext", "take", "drop", "takeLast", "dropLast") ->
                "MeteredOps.prechargeIterableMaterialize(interpreter, unwrappedReceiver)" to true
            recv == "Collection" && fn.name == "toByteArray" ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeByteArray(interpreter, unwrappedReceiver.size)" to true
            recv == "String" && fn.name == "encodeToByteArray" ->
                "MeteredOps.prechargeLinearWork(interpreter, (endIndex_ - startIndex_).coerceAtLeast(0)); MeteredOps.prechargeUtf8Encode(interpreter, (endIndex_.toLong() - startIndex_.toLong()).coerceAtLeast(0L))" to true
            recv == "String" && fn.name == "repeat" ->
                "MeteredOps.prechargeRepeatString(interpreter, unwrappedReceiver.length, n_)" to true
            recv == "String" && (fn.name == "padStart" || fn.name == "padEnd") ->
                "MeteredOps.prechargePadString(interpreter, unwrappedReceiver.length, length_); MeteredOps.prechargeLinearWork(interpreter, length_.coerceAtLeast(unwrappedReceiver.length))" to true
            recv == "String" && fn.name in setOf("replaceRange", "replaceAfter", "replaceAfterLast", "replaceBefore", "replaceBeforeLast") && "replacement" in paramNames ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.length); MeteredOps.prechargeStringChars(interpreter, unwrappedReceiver.length.toLong() + replacement_.length.toLong())" to true
            recv == "String" && fn.name == "prependIndent" ->
                "MeteredOps.prechargePrependIndent(interpreter, unwrappedReceiver, indent_)" to true
            recv == "String" && fn.name == "replace" && paramTypes.take(2) == listOf("Char", "Char") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.length); MeteredOps.prechargeStringChars(interpreter, unwrappedReceiver.length.toLong())" to true
            recv == "String" && fn.name in setOf("lowercase", "uppercase", "reversed", "trim", "trimStart", "trimEnd", "drop", "dropLast", "dropWhile", "dropLastWhile", "take", "takeLast", "takeWhile", "takeLastWhile", "substring", "substringAfter", "substringAfterLast", "substringBefore", "substringBeforeLast", "removePrefix", "removeSuffix", "removeSurrounding", "removeRange", "filter", "filterIndexed", "filterNot", "commonPrefixWith", "commonSuffixWith") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.length); MeteredOps.prechargeStringChars(interpreter, unwrappedReceiver.length.toLong())" to true
            recv == "String" && fn.name == "contains" && paramTypes.firstOrNull() == "Char" ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.length)" to false
            recv == "String" && fn.name in setOf("compareTo", "equals", "startsWith", "endsWith", "isBlank", "isNotBlank", "isNullOrBlank", "forEach", "forEachIndexed", "all", "any", "none", "indexOfFirst", "indexOfLast", "toInt", "toIntOrNull", "toDouble", "toDoubleOrNull") ->
                (if (recvNullable) "unwrappedReceiver?.let { MeteredOps.prechargeLinearWork(interpreter, it.length) }" else "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.length)") to false
            // In-place mutators: enforce maxCollectionLength while charging linear O(addedCount) bytes (not O(N^2)).
            recv == "MutableCollection" && (fn.name == "add" || (fn.name == "plusAssign" && paramTypes == listOf("T"))) ->
                "MeteredOps.prechargeInPlaceGrowth(interpreter, unwrappedReceiver.size, 1L, 16L)" to true
            recv == "MutableCollection" && (fn.name == "addAll" || (fn.name == "plusAssign" && paramTypes == listOf("Iterable"))) ->
                "MeteredOps.prechargeInPlaceGrowth(interpreter, unwrappedReceiver.size, if (elements_ is Collection<*>) elements_.size.toLong() else 1L, 16L)" to true
            recv == "MutableCollection" && fn.name in setOf("remove", "removeAll", "retainAll", "minusAssign", "clear") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to false
            recv == "MutableSet" && fn.name == "add" ->
                "MeteredOps.prechargeInPlaceGrowth(interpreter, unwrappedReceiver.size, 1L, 32L)" to true
            recv == "MutableSet" && fn.name == "addAll" ->
                "MeteredOps.prechargeInPlaceGrowth(interpreter, unwrappedReceiver.size, elements_.size.toLong(), 32L)" to true
            recv == "MutableSet" && fn.name in setOf("removeAll", "retainAll", "clear") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to false
            recv == "MutableMap" && (fn.name == "put" || fn.name == "set" || fn.name == "getOrPut" || (fn.name == "plusAssign" && paramNames == listOf("pair"))) ->
                "MeteredOps.prechargeInPlaceGrowth(interpreter, unwrappedReceiver.size, 1L, 32L)" to true
            recv == "MutableMap" && (fn.name == "putAll" || (fn.name == "plusAssign" && paramNames == listOf("pairs"))) ->
                "MeteredOps.prechargeInPlaceGrowth(interpreter, unwrappedReceiver.size, pairs_.size.toLong(), 32L)" to true
            recv == "MutableMap" && fn.name in setOf("clear", "minusAssign") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to false
            // Copying collection/map/set operations
            recv == "Iterable" && (fn.name == "plus" || fn.name == "plusElement") && paramTypes == listOf("T") ->
                "if (unwrappedReceiver is Collection<*>) MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, 1L)" to true
            recv == "Iterable" && fn.name == "plus" && paramTypes == listOf("List") ->
                "if (unwrappedReceiver is Collection<*>) MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, elements_.size.toLong())" to true
            recv == "Set" && (fn.name == "plus" || fn.name == "plusElement") && paramTypes == listOf("T") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, 1L)" to true
            recv == "Set" && fn.name == "plus" && paramTypes == listOf("Iterable") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, if (elements_ is Collection<*>) elements_.size.toLong() else 1L)" to true
            recv == "Set" && fn.name in setOf("minus", "minusElement") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, 0L)" to true
            recv == "Set" && fn.name == "containsAll" ->
                "MeteredOps.prechargeLinearWork(interpreter, elements_.size)" to false
            recv == "Map" && fn.name == "plus" && paramNames == listOf("pair") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, 1L)" to true
            recv == "Map" && fn.name == "plus" && paramNames == listOf("pairs") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, pairs_.size.toLong())" to true
            recv == "Map" && fn.name in setOf("minus", "toMap", "toMutableMap", "toList", "filter", "filterKeys", "filterNot", "filterValues", "map", "mapKeys", "mapNotNull", "mapValues", "flatMap") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, 0L)" to true
            recv == "Map" && fn.name in setOf("containsValue", "all", "any", "none", "count", "forEach", "onEach", "onEachIndexed", "firstNotNullOf", "firstNotNullOfOrNull", "maxBy", "maxByOrNull", "maxOf", "maxOfOrNull", "minBy", "minByOrNull", "minOf", "minOfOrNull") ->
                "MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size)" to false
            else -> "" to false
        }
    }

    private fun generatePostCharge(fn: FunctionDeclarationNode, alreadyChargedAllocation: Boolean): String {
        if (alreadyChargedAllocation) return ""
        if (fn.name in setOf("asReversed", "subList")) return ""
        return when (fn.returnType.name) {
            "List", "MutableList", "Set", "MutableSet", "Map", "MutableMap", "String", "ByteArray" ->
                "MeteredOps.chargeResult(interpreter, result)"
            else -> ""
        }
    }

    // kotlin value -> Interpreter runtime value
    fun wrap(variableName: String, _type: TypeNode): String {
        val isTypeATypeParameter = typeParametersUsedIn.containsKey(_type.name)
        val type = resolveForWrap(_type)

        fun TypeNode.toDataTypeCode(): String {
            return if (typeParameters.containsKey(this.name)) {
                "typeArgs[\"${this.name}\"]!!.copyOf(isNullable = ${this.isNullable})"
            } else if (this.name == "Comparable") {
                val arg = this.arguments!!.first()
                arg.toDataTypeCode()
            } else if (this.isPrimitiveWithValue()) {
                "interpreter.symbolTable().${if (this.isNullable) "Nullable" else ""}${this.name}Type"
            } else if (this.isPrimitive()) {
                "${this.name}Type(isNullable = ${this.isNullable})"
            } else {
                "ObjectType(${this.name}Class.clazz, listOf<DataType>(${this.arguments?.joinToString(", ") { it.toDataTypeCode() } ?: ""}), superTypes = emptyList())"
            }
        }

        val typeArgs = { hasCommaPrefix: Boolean ->
            val type = if (isTypeATypeParameter) {
                type
            } else {
                _type
            }
            type.arguments.let { typeArgs ->
                if (typeArgs.isNullOrEmpty()) {
                    ""
                } else {
                    (if (hasCommaPrefix) ", " else "") + typeArgs.joinToString(", ") {
                        it.toDataTypeCode()
                    }
                }
            } + " /* _t = ${_type.descriptiveName()}; t.name = ${type.name}; t = ${type.descriptiveName()} */"
        }
        val symbolTableArg = if (type.isPrimitiveWithValue() || !type.isPrimitive()) {
            ", symbolTable = interpreter.symbolTable()"
        } else ""
        val translatedTypeName = when (type.name) {
            "Collection" -> "ListValue"
            else -> "${type.name}Value"
        }
        val wrappedValue = if (type.name == "Any" || (typeParameters.containsKey(type.name) && typeParameters[type.name]!!.name == "Any")) {
            "it as RuntimeValue"
        } else if (type.name == "Nothing") {
            "it"
        } else if (isTypeATypeParameter) {
            "DelegatedValue<${type.name}${if (type.arguments?.isNotEmpty() == true) "<${type.arguments!!.joinToString(", ") { "RuntimeValue" }}>" else ""}>(it, (${typeParametersUsedIn[_type.name]}.type() as ObjectType).clazz, listOf<DataType>(${typeArgs(false)})$symbolTableArg)"
        } else {
            "$translatedTypeName(it${typeArgs(true)}$symbolTableArg)"
        }
        val preMap = when (type.name) { // TODO change hardcoded conversions to more generic handling
            "Map", "MutableMap" -> {
                when (type.arguments?.get(1)?.name) {
                    "List" -> "?.mapValues { ListValue(it.value, ${_type.arguments!!.get(1)!!.arguments!!.get(0)!!.toDataTypeCode()}$symbolTableArg) }"
                    else -> ""
                }
            }
            "MapEntry" -> {
                if (isNullAware) {
                    "?.toRuntimeValue()"
                } else {
                    ""
                }
            }
            "List", "MutableList", "Set", "MutableSet", "Iterable" -> {
                (if (isNullAware) {
                    "?.map { it.toRuntimeValue() }"
                } else "") +
                when (val subtypeName = type.arguments?.get(0)?.name) {
                    "Pair" -> "?.map { PairValue(it, ${_type.arguments!!.get(0)!!.arguments!!.get(0)!!.toDataTypeCode()}, ${_type.arguments!!.get(0)!!.arguments!!.get(1)!!.toDataTypeCode()}$symbolTableArg) }"
//                    "String" -> "?.map { StringValue(it$symbolTableArg) }"
//                    "KDateTimeFormat" -> "?.map { KDateTimeFormatValue(it$symbolTableArg) }"
//                    else -> ""
                    "Any" -> ""
                    else -> if (!typeParameters.containsKey(subtypeName) && subtypeName !in setOf("Comparable")) {
                        "?.map { ${subtypeName}Value(it$symbolTableArg) }"
                    } else {
                        ""
                    }
                } + when (type.name) {
                    "List" -> ""
                    "MutableList" -> "?.toMutableList()"
                    "Set" -> "?.toSet()"
                    "MutableSet" -> "?.toMutableSet()"
                    else -> ""
                }
            }
            "Pair" -> {
                ".let { " +
                        when (type.arguments?.get(0)?.name) {
                            "List" -> "ListValue(it.first, ${_type.arguments!!.get(0)!!.arguments!!.get(0)!!.toDataTypeCode()}$symbolTableArg)"
                            else -> "it.first"
                        } +
                        " to " +
                        when (type.arguments?.get(1)?.name) {
                            "List" -> "ListValue(it.second, ${_type.arguments!!.get(1)!!.arguments!!.get(0)!!.toDataTypeCode()}$symbolTableArg)"
                            else -> "it.second"
                        } +
                        " }"
            }
            "Iterator" -> {
                debug { "Iterator wrap -> ${_type.descriptiveName()}" }
                when (_type.arguments!!.get(0)!!.name) {
                    "MapEntry" -> ".let { it.wrap(${_type.arguments!!.get(0)!!.arguments!!.get(0)!!.toDataTypeCode()}, ${_type.arguments!!.get(0)!!.arguments!!.get(1)!!.toDataTypeCode()}$symbolTableArg) }"
                    "Byte" -> ".let { it.wrap(${symbolTableArg.removePrefix(", ")}) }"
                    else -> ""
                }
            }
            "Collection" -> {
                ".toList()"
            }
            else -> ""
        }
        return when (type.name) {
            "Unit" -> "UnitValue"
            "Comparable" -> "$variableName ?: NullValue"
            else -> "$variableName$preMap?.let { $wrappedValue } ?: NullValue"
        }
    }

    // Interpreter runtime value -> kotlin value
    fun unwrapOne(variableName: String, _type: TypeNode): String {
        val type = resolve(_type)
        val question = if (type.isNullable) "?" else ""
        val unwrapNullable = if (type.isNullable) {
            ".toNullable()"
        } else {
            ""
        }
        return if (type is FunctionTypeNode) {
            generateLambda(variableName, _type as FunctionTypeNode, 4)
        } else if (type.name == "Unit") {
            "Unit"
        } else if (type.name == "Any") {
            "$variableName as RuntimeValue".let {
                if (isNullAware && type.isNullable) {
                    "($it)$unwrapNullable"
                } else it
            }
        } else if (type.name == "Comparable") {
            if (isNullAware && type.isNullable) {
                "(if ($variableName === NullValue) null else $variableName as ComparableRuntimeValue<Comparable<Any>, Any>)"
            } else {
                "$variableName as ComparableRuntimeValue<Comparable<Any>, Any>"
            }
        } else {
            if (type.isPrimitive()) {
                "($variableName as$question ${type.name}Value)$question.value"
            } else {
                val postMap = when (type.name) {
//                    "Comparable" -> "$question.let { makeComparable(it as Comparable<Any>) }"
                    else -> " as ${type.name}${
                        type.arguments?.let {
                            "<${it.joinToString(", ") {
                                if (it.name == "Comparable") {
                                    "ComparableRuntimeValue<Comparable<Any>, Any>"
                                } else if (it.isPrimitiveWithValue()) {
                                    "${it.name}Value"
                                } else {
                                    "RuntimeValue"
                                } +
                                    if (isNullAware && it.isNullable) {
                                        "?"
                                    } else {
                                        ""
                                    }
                            }}>"
                        } ?: ""
                    }$question"
                }

                "($variableName as$question KotlinValueHolder<*>)$question.value$postMap"
            }
        }
    }

    fun unwrap(variableName: String, type: TypeNode, isVararg: Boolean = false): String {
        return if (isVararg) {
            "($variableName as KotlinValueHolder<List<RuntimeValue>>).value.map { ${unwrapOne("it", type)} }"
        } else if (type.name == "List") {
            val elemExpr = unwrapOne("it", type.arguments!!.first())
            if (type.isNullable) {
                "($variableName as? KotlinValueHolder<List<*>>)?.value?.let { raw -> meterList(raw, interpreter) { $elemExpr } }"
            } else {
                "meterList(($variableName as KotlinValueHolder<List<*>>).value, interpreter) { $elemExpr }"
            }
        } else if (type.name == "Collection") {
            val elemExpr = unwrapOne("it", type.arguments!!.first())
            if (type.isNullable) {
                "($variableName as? KotlinValueHolder<Collection<*>>)?.value?.let { raw -> meterCollection(raw, interpreter) { $elemExpr } }"
            } else {
                "meterCollection(($variableName as KotlinValueHolder<Collection<*>>).value, interpreter) { $elemExpr }"
            }
        } else if (type.name == "Iterable") {
            val elemExpr = unwrapOne("it", type.arguments!!.first())
            if (type.isNullable) {
                "($variableName as? KotlinValueHolder<Iterable<*>>)?.value?.let { raw -> meterIterable(raw, interpreter) { $elemExpr } }"
            } else {
                "meterIterable(($variableName as KotlinValueHolder<Iterable<*>>).value, interpreter) { $elemExpr }"
            }
        } else if (type.name == "PrimitiveIterable") {
            val elemType = type.arguments!!.first()
            val elemTypeArgKey = elemType.name
            val elemExpr = unwrapOne("it", elemType)
            "meterPrimitiveIterable(($variableName as KotlinValueHolder<Iterable<*>>).value, typeArgs[\"$elemTypeArgKey\"]!!, interpreter) { $elemExpr }"
        } else {
            unwrapOne(variableName, type)
        }
    }

    fun unwrapValueType(type: TypeNode): String {
        fun replace(type: TypeNode): TypeNode {
            // TODO don't hardcode
            if (type.name == "Any") {
                return TypeNode(SourcePosition.NONE, "RuntimeValue", null, isNullAware && type.isNullable)
            } else if (type.name in typeParameters.keys) {
                return replace(typeParameters[type.name]!!)
            }
            return TypeNode(
                position = SourcePosition.NONE,
                name = type.name,
                arguments = type.arguments?.map { replace(it) },
                isNullable = type.isNullable,
                transformedRefName = type.transformedRefName,
            )
        }
        return replace(type).descriptiveName()
    }

    fun generateLambda(variableName: String, type: FunctionTypeNode, indent: Int): String {
        val question = if (type.isNullable) "?" else ""
        return """($variableName as$question LambdaValue)$question.let { lambda -> { ${type.parameterTypes!!.mapIndexed { i, it -> "arg$i: ${unwrapValueType(it)}" }.joinToString(", ")} ${if (!type.parameterTypes!!.isEmpty()) "->" else ""}
${type.parameterTypes!!.mapIndexed { i, it -> "        val wa$i = ${wrap("arg$i", it)}" }.joinToString("\n")}

        val result = lambda.execute(arrayOf(${type.parameterTypes!!.indices.joinToString(", ") { "wa$it" }}))
        ${unwrap("result", type.returnType!!)}
    } }""".prependIndent(indent(indent)).trimStart()
    }

    fun FunctionValueParameterNode.generate(indent: String): String {
        return """${indent}CustomFunctionParameter(name = "$name", type = "${type.descriptiveName()}"${
            if (defaultValue != null) {
                ", defaultValueExpression = \"${CodeGenerator(defaultValue!!, isPrintDebugInfo = false).generateCode().escape()}\""
            } else ""
        }${
            if (modifiers.isNotEmpty()) {
                ", modifiers = setOf(${modifiers.joinToString(", ") { "\"$it\"" }})"
            } else ""
        })"""
    }

    fun TypeParameterNode.generate(indent: String): String {
        return """${indent}TypeParameter(name = "$name", typeUpperBound = ${typeUpperBound?.let { "\"${it.descriptiveName()}\"" } ?: "null"})"""
    }

    fun PropertyDeclarationNode.generate(position: SourcePosition, indent: String): String {
        val isReceiverNullable = receiver!!.isNullable
        val receiverQuestion = if (isReceiverNullable) "?" else ""

        return """ExtensionProperty(
    declaredName = "${name.escape()}",
    typeParameters = listOf<TypeParameter>(${typeParameters.joinToString("") {
        "\n${it.generate(indent(8))},"
    }}
    ${indent(4)}),
    receiver = "${receiver!!.descriptiveName().escape()}",
    type = "${type.descriptiveName().escape()}",
    getter = ${accessors?.getter?.let { """{ interpreter, receiver, typeArgs ->
        ${
            if (!receiver!!.name.endsWith(".Companion")) {
                "val unwrappedReceiver = ${unwrap("receiver", receiver!!)}"
            } else ""
        }${
            if (receiver!!.name == "Map" && (name == "keys" || name == "values")) {
                "\n        MeteredOps.prechargeLinearWork(interpreter, unwrappedReceiver.size); MeteredOps.prechargeCollectionAdd(interpreter, unwrappedReceiver.size, 0L)"
            } else ""
        }
        val result = ${if (receiver!!.name.endsWith(".Companion")) receiver!!.name else "unwrappedReceiver"}.$name
        ${wrap("result", type)}
    }""" } ?: "null"},
    setter = ${accessors?.setter?.let { """{ interpreter, receiver, value, typeArgs ->
        ${
            if (!receiver!!.name.endsWith(".Companion")) {
                "val unwrappedReceiver = ${unwrap("receiver", receiver!!)}"
            } else ""
        }
        val unwrappedValue = ${unwrap("value", type)}
        ${if (receiver!!.name.endsWith(".Companion")) receiver!!.name else "unwrappedReceiver"}.$name = unwrappedValue
    }""" } ?: "null"},
)""".prependIndent(indent)
    }
}

internal fun debug(message: () -> String) {
    if (isDebug) {
        println(message())
    }
}

internal fun indent(n: Int) = " ".repeat(n)

internal fun String.escape() =
    this
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
