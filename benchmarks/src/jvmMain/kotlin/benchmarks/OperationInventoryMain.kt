package benchmarks

import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionValueParameterModifier
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.ScopeType
import com.sunnychung.lib.multiplatform.kotlite.model.ScriptNode
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.SymbolTable
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractByteLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractCollectionsLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractCoreLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractMathLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractRangeLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractRegexLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.AbstractTextLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.ArrayLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.ByteLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.CollectionsLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.CoreLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.IOLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.MathLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.NumbersLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.RandomLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.RangeLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.RegexLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.ResultLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.StringBuilderLibModule
import com.sunnychung.lib.multiplatform.kotlite.stdlib.TextLibModule
import java.io.File

/**
 * Introspects the live `:interpreter` base library (including member functions, constructors, and interpreter-synthesized
 * built-ins) and all `:stdlib` modules (distinguishing generated header delegations from handwritten implementations),
 * rendering a deterministic, explicitly terminated YAML 1.2 operation inventory (`doc/design/operation-inventory.yaml`).
 */
object OperationInventoryGenerator {

    data class InventoryEntry(
        val id: String,
        val module: String,
        val origin: String,
        val kind: String,
        val signature: String,
        val externalEffects: List<String>,
        val allocation: String,
        val output: String,
        val callbacks: List<String>,
        val retainedState: String,
        val uninterruptibleWork: String,
        val currentMetering: String,
        val sandboxStatus: String,
        val knownIssues: List<String>,
    )

    private val randomNames = setOf("random", "randomOrNull", "shuffle", "shuffled")
    private val sortingNames = setOf(
        "sorted", "sortedDescending", "sortedBy", "sortedByDescending", "sortedWith",
        "sort", "sortDescending", "sortBy", "sortByDescending", "sortWith",
        "sortedArray", "sortedArrayDescending",
    )
    private val objectHashOps = setOf(
        "contains", "containsAll", "containsKey", "containsValue", "indexOf", "lastIndexOf",
        "remove", "removeAll", "retainAll", "minus", "minusElement", "minusAssign",
        "distinct", "distinctBy", "toSet", "toMutableSet", "toMap", "toMutableMap",
        "mapOf", "mutableMapOf", "setOf", "mutableSetOf", "setOfNotNull",
        "intersect", "subtract", "union", "groupBy", "associate", "associateBy", "associateWith",
        "get", "put", "putAll", "getOrElse", "getOrPut", "getValue",
        "plus", "plusAssign", "filter", "filterNot", "filterKeys", "filterValues", "mapKeys", "mapValues",
        "buildSet", "buildMap",
    )
    private val objectCompareOps = setOf(
        "sorted", "sortedDescending", "sort", "sortDescending",
        "max", "min", "maxOrNull", "minOrNull", "maxOf", "minOf", "maxOfOrNull", "minOfOrNull",
        "binarySearch", "binarySearchBy", "compareTo",
        "naturalOrder", "reverseOrder", "compareBy", "compareByDescending", "thenBy", "thenByDescending",
    )
    private val comparatorConsumerOps = setOf(
        "compare", "sortedWith", "sortWith", "maxWith", "minWith", "maxWithOrNull", "minWithOrNull",
    )
    private val mutatingCollectionOps = setOf(
        "add", "addAll", "clear", "remove", "removeAll", "retainAll", "removeAt",
        "removeFirst", "removeFirstOrNull", "removeLast", "removeLastOrNull",
        "fill", "set", "shuffle", "sort", "sortBy", "sortByDescending", "sortDescending", "sortWith",
        "put", "putAll", "getOrPut", "plusAssign", "minusAssign", "reverse",
    )
    private val throwableClasses = setOf("Throwable", "Exception", "NullPointerException", "TypeCastException")

    private fun fnSig(fn: CustomFunctionDefinition): String {
        val tp = if (fn.typeParameters.isEmpty()) "" else "<" + fn.typeParameters.joinToString(", ") {
            if (it.typeUpperBound != null) "${it.name}:${it.typeUpperBound}" else it.name
        } + "> "
        val recv = fn.receiverType?.let { "$it." } ?: ""
        val params = fn.parameterTypes.joinToString(", ") {
            val vararg = if ("vararg" in it.modifiers) "vararg " else ""
            "$vararg${it.type}"
        }
        return "$tp$recv${fn.functionName}($params): ${fn.returnType}"
    }

    private fun fnNodeSig(owner: String?, fnNode: FunctionDeclarationNode): String {
        val tp = if (fnNode.typeParameters.isEmpty()) "" else "<" + fnNode.typeParameters.joinToString(", ") {
            val ub = it.typeUpperBound
            if (ub != null) "${it.name}:${ub.descriptiveName()}" else it.name
        } + "> "
        val recv = owner?.let { "$it." } ?: fnNode.receiver?.descriptiveName()?.let { "$it." } ?: ""
        val params = fnNode.valueParameters.joinToString(", ") { p ->
            val vararg = if (FunctionValueParameterModifier.vararg in p.modifiers) "vararg " else ""
            "$vararg${p.type.descriptiveName()}"
        }
        return "$tp$recv${fnNode.name}($params): ${fnNode.returnType.descriptiveName()}"
    }

    private fun propSig(prop: ExtensionProperty): String {
        val mut = if (prop.setter != null) "var" else "val"
        return "$mut ${prop.receiver}.${prop.declaredName}: ${prop.type}"
    }

    private fun globalSig(prop: GlobalProperty): String {
        val mut = if (prop.isMutable) "var" else "val"
        return "$mut ${prop.declaredName}: ${prop.type}"
    }

    private fun classSig(clazz: ClassDefinition): String {
        val kind = if (clazz.isInterface) "interface" else "class"
        val tp = if (clazz.typeParameters.isEmpty()) "" else "<" + clazz.typeParameters.joinToString(", ") { it.name } + ">"
        val ctor = if (clazz.isInstanceCreationAllowed) " [constructible]" else ""
        return "$kind ${clazz.fullQualifiedName}$tp$ctor"
    }

    fun collectEntries(): List<InventoryEntry> {
        val entries = mutableListOf<InventoryEntry>()

        // 1. Base library from :interpreter (attached through SemanticAnalyzer so memberFunctionsForSA is populated)
        val baseEnv = ExecutionEnvironment()
        val baseAnalyzer = SemanticAnalyzer(ScriptNode(SourcePosition.BUILTIN, emptyList()), baseEnv)
        val baseScope = baseAnalyzer.builtinSymbolTable
        val baseClasses = baseEnv.getBuiltinClasses(baseScope)
            .filter { !it.fullQualifiedName.endsWith("?") && !it.fullQualifiedName.endsWith(".Companion") }
            .distinctBy { it.fullQualifiedName }

        baseClasses.forEach { clazz ->
            val issues = mutableListOf<String>()
            if (clazz.fullQualifiedName == "Byte") {
                issues += "missing-comparable-superinterface"
            }
            if (clazz.fullQualifiedName == "PrimitiveIterable") {
                issues += "PrimitiveIterableValue-uses-Iterable-clazz"
            }
            val isThrowable = clazz.fullQualifiedName in throwableClasses
            entries += InventoryEntry(
                id = "Base#class:${clazz.fullQualifiedName}",
                module = "Base",
                origin = "base-library",
                kind = "class",
                signature = classSig(clazz),
                externalEffects = listOf("none"),
                allocation = when {
                    isThrowable -> "linear-input"
                    clazz.isInstanceCreationAllowed -> "o1"
                    else -> "none"
                },
                output = "none",
                callbacks = listOf("none"),
                retainedState = when (clazz.fullQualifiedName) {
                    "Iterator", "PrimitiveIterator" -> "mutable-iterator"
                    else -> "none"
                },
                uninterruptibleWork = if (isThrowable) "linear" else "none",
                currentMetering = if (isThrowable) "call-depth-bounded" else "none",
                sandboxStatus = "safe-bounded",
                knownIssues = issues,
            )

            // Explicit constructor entry for every constructible base class
            if (clazz.isInstanceCreationAllowed) {
                val ctorParams = clazz.primaryConstructor?.parameters?.joinToString(", ") { it.parameter.type.descriptiveName() }.orEmpty()
                val ctorSig = "${clazz.fullQualifiedName}($ctorParams): ${clazz.fullQualifiedName}"
                entries += InventoryEntry(
                    id = "Base#ctor:$ctorSig",
                    module = "Base",
                    origin = "base-library",
                    kind = "constructor",
                    signature = ctorSig,
                    externalEffects = listOf("none"),
                    allocation = if (isThrowable) "linear-input" else "o1",
                    output = "none",
                    callbacks = listOf("none"),
                    retainedState = "none",
                    uninterruptibleWork = if (isThrowable) "linear" else "none",
                    currentMetering = "call-depth-and-filter-checked",
                    sandboxStatus = "safe-bounded",
                    knownIssues = emptyList(),
                )
            }

            // Introspect actual member functions registered on the analyzed ClassDefinition
            val analyzedClass = baseScope.findClass(clazz.fullQualifiedName)?.first
            analyzedClass?.getMemberFunctionsDeclaredInThisClass()?.values?.forEach { fnNode ->
                val sig = fnNodeSig(clazz.fullQualifiedName, fnNode)
                val isPrimitiveCompare = fnNode.name == "compareTo" && clazz.fullQualifiedName in setOf("Int", "Double", "Long", "Boolean", "String", "Char")
                val cb = when (fnNode.name) {
                    "equals", "hashCode" -> listOf("object-protocol-equals-hash")
                    "toString" -> listOf("object-protocol-toString")
                    "compareTo" -> if (isPrimitiveCompare) listOf("none") else listOf("object-protocol-compare")
                    else -> listOf("none")
                }
                entries += InventoryEntry(
                    id = "Base#member:$sig",
                    module = "Base",
                    origin = "base-library",
                    kind = "member-function",
                    signature = sig,
                    externalEffects = listOf("none"),
                    allocation = if (fnNode.name == "toString") "linear-input" else "o1",
                    output = "none",
                    callbacks = cb,
                    retainedState = "none",
                    uninterruptibleWork = if (clazz.fullQualifiedName == "String" && fnNode.name == "compareTo") "linear" else "none",
                    currentMetering = if (isPrimitiveCompare) "filter-checked" else "reentry-and-budget-metered",
                    sandboxStatus = if (isPrimitiveCompare) "safe-bounded" else "metered-and-reviewed",
                    knownIssues = emptyList(),
                )
            }
        }

        // Interpreter-synthesized built-ins not registered through ExecutionEnvironment lists
        listOf(
            InventoryEntry(
                id = "Base#intrinsic:<A, B> A.to(B): Pair<A, B>",
                module = "Base",
                origin = "base-library",
                kind = "intrinsic",
                signature = "<A, B> infix A.to(B): Pair<A, B>",
                externalEffects = listOf("none"),
                allocation = "o1",
                output = "none",
                callbacks = listOf("none"),
                retainedState = "none",
                uninterruptibleWork = "none",
                currentMetering = "ast-steps-only",
                sandboxStatus = "safe-bounded",
                knownIssues = emptyList(),
            ),
            InventoryEntry(
                id = "Base#intrinsic:Enum.Companion.valueOf(String): E",
                module = "Base",
                origin = "base-library",
                kind = "intrinsic",
                signature = "<E> Enum.Companion.valueOf(String): E",
                externalEffects = listOf("none"),
                allocation = "o1",
                output = "none",
                callbacks = listOf("none"),
                retainedState = "none",
                uninterruptibleWork = "none",
                currentMetering = "ast-steps-only",
                sandboxStatus = "safe-bounded",
                knownIssues = emptyList(),
            ),
            InventoryEntry(
                id = "Base#intrinsic:Enum.Companion.entries: List<E>",
                module = "Base",
                origin = "base-library",
                kind = "intrinsic",
                signature = "<E> val Enum.Companion.entries: List<E>",
                externalEffects = listOf("none"),
                allocation = "linear-input",
                output = "collection-bounded",
                callbacks = listOf("none"),
                retainedState = "none",
                uninterruptibleWork = "linear",
                currentMetering = "allocation-precharged",
                sandboxStatus = "precharged-and-reviewed",
                knownIssues = emptyList(),
            ),
            InventoryEntry(
                id = "Base#intrinsic:String.plus(Any?): String",
                module = "Base",
                origin = "base-library",
                kind = "intrinsic",
                signature = "operator String.plus(Any?): String / string-template",
                externalEffects = listOf("none"),
                allocation = "linear-input",
                output = "string-bounded",
                callbacks = listOf("object-protocol-toString"),
                retainedState = "none",
                uninterruptibleWork = "linear",
                currentMetering = "allocation-precharged-and-reentry-metered",
                sandboxStatus = "precharged-and-reviewed",
                knownIssues = emptyList(),
            ),
        ).forEach { entries += it }

        baseEnv.getExtensionProperties(baseScope).forEach { prop ->
            val sig = propSig(prop)
            val isThrowableName = prop.receiver == "Throwable" && prop.declaredName == "name"
            entries += InventoryEntry(
                id = "Base#ext-prop:$sig",
                module = "Base",
                origin = "base-library",
                kind = "extension-property",
                signature = sig,
                externalEffects = listOf("none"),
                allocation = "o1",
                output = "none",
                callbacks = listOf("none"),
                retainedState = "none",
                uninterruptibleWork = "none",
                currentMetering = if (isThrowableName) "sanitized-in-sandbox" else "descriptor-isolated",
                sandboxStatus = if (isThrowableName) "sanitized-and-reviewed" else "safe-bounded",
                knownIssues = emptyList(),
            )
        }

        baseEnv.getBuiltinFunctions(baseScope).forEach { fnNode ->
            val sig = fnNodeSig(null, fnNode)
            val isWithIndex = fnNode.name == "withIndex"
            val isStackTrace = fnNode.name == "stackTraceToString"
            val issues = mutableListOf<String>()
            entries += InventoryEntry(
                id = "Base#fn:$sig",
                module = "Base",
                origin = "base-library",
                kind = "function",
                signature = sig,
                externalEffects = listOf("none"),
                allocation = if (isWithIndex || isStackTrace) "linear-input" else "o1",
                output = when {
                    isWithIndex -> "collection-bounded"
                    isStackTrace -> "string-bounded"
                    else -> "none"
                },
                callbacks = listOf("none"),
                retainedState = if (fnNode.name == "iterator") "mutable-iterator" else "none",
                uninterruptibleWork = if (isWithIndex || isStackTrace) "linear" else "none",
                currentMetering = when {
                    isStackTrace -> "allocation-precharged"
                    isWithIndex -> "iterator-metered"
                    else -> "ast-steps"
                },
                sandboxStatus = if (isStackTrace) "precharged-and-reviewed" else if (isWithIndex) "metered-and-reviewed" else "safe-bounded",
                knownIssues = issues,
            )
        }

        // 2. All :stdlib modules with generated vs handwritten origin tracking
        val fullStdlibEnv = ExecutionEnvironment().apply {
            install(com.sunnychung.lib.multiplatform.kotlite.stdlib.AllStdLibModules(outputToConsoleFunction = {}))
        }
        val fullStdlibScope = SemanticAnalyzer(ScriptNode(SourcePosition.BUILTIN, emptyList()), fullStdlibEnv).builtinSymbolTable

        val modulePairs: List<Pair<LibraryModule, LibraryModule?>> = listOf(
            CoreLibModule() to object : AbstractCoreLibModule() {},
            NumbersLibModule() to null,
            IOLibModule() to null,
            CollectionsLibModule() to object : AbstractCollectionsLibModule() {},
            TextLibModule() to object : AbstractTextLibModule() {},
            RegexLibModule() to object : AbstractRegexLibModule() {},
            MathLibModule() to object : AbstractMathLibModule() {},
            ByteLibModule() to object : AbstractByteLibModule() {},
            RangeLibModule() to object : AbstractRangeLibModule() {},
            ArrayLibModule() to null,
            StringBuilderLibModule() to null,
            ResultLibModule() to null,
            RandomLibModule() to null,
        )

        modulePairs.forEach { (module, generatedBase) ->
            val generatedPropSigs = generatedBase?.properties?.map(::propSig)?.toSet().orEmpty()
            val generatedFnSigs = generatedBase?.functions?.map(::fnSig)?.toSet().orEmpty()

            module.classes.forEach { clazz ->
                entries += classifyClass(module.name, clazz)
                if (clazz.isInstanceCreationAllowed) {
                    val ctorParams = clazz.primaryConstructor?.parameters?.joinToString(", ") { it.parameter.type.descriptiveName() }.orEmpty()
                    val ctorSig = "${clazz.fullQualifiedName}($ctorParams): ${clazz.fullQualifiedName}"
                    val isRegexCtor = clazz.fullQualifiedName == "Regex"
                    val isSbCtor = clazz.fullQualifiedName == "StringBuilder"
                    entries += InventoryEntry(
                        id = "${module.name}#ctor:$ctorSig",
                        module = module.name,
                        origin = "handwritten",
                        kind = "constructor",
                        signature = ctorSig,
                        externalEffects = if (isRegexCtor) listOf("host-regex-engine") else listOf("none"),
                        allocation = if (isSbCtor) "precharged-or-metered" else "linear-input",
                        output = "none",
                        callbacks = listOf("none"),
                        retainedState = when {
                            isRegexCtor -> "compiled-regex"
                            isSbCtor -> "mutable-buffer"
                            else -> "none"
                        },
                        uninterruptibleWork = if (isSbCtor) "none" else "linear",
                        currentMetering = when {
                            isRegexCtor -> "denied-by-policy"
                            isSbCtor -> "allocation-precharged-and-metered"
                            else -> "call-depth-and-filter-checked"
                        },
                        sandboxStatus = when {
                            isRegexCtor -> "denied-by-default-sandbox"
                            isSbCtor -> "precharged-and-reviewed"
                            else -> "safe-bounded"
                        },
                        knownIssues = if (isRegexCtor) listOf("host-regex-compilation-and-ReDoS-risk") else emptyList(),
                    )
                }
                // Introspect any ProvidedClassDefinition member functions if declared
                fullStdlibScope.findClass(clazz.fullQualifiedName)?.first
                    ?.getMemberFunctionsDeclaredInThisClass()?.values?.forEach { fnNode ->
                        val sig = fnNodeSig(clazz.fullQualifiedName, fnNode)
                        val isSbToString = clazz.fullQualifiedName == "StringBuilder" && fnNode.name == "toString"
                        val isResultToString = clazz.fullQualifiedName == "Result" && fnNode.name == "toString"
                        val isResultEqOrHash = clazz.fullQualifiedName == "Result" && fnNode.name in setOf("equals", "hashCode")
                        entries += InventoryEntry(
                            id = "${module.name}#member:$sig",
                            module = module.name,
                            origin = "handwritten",
                            kind = "member-function",
                            signature = sig,
                            externalEffects = listOf("none"),
                            allocation = if (isSbToString || isResultToString) "linear-input" else "o1",
                            output = if (isSbToString || isResultToString) "string-bounded" else "none",
                            callbacks = when {
                                isResultToString -> listOf("object-protocol-toString")
                                isResultEqOrHash -> listOf("object-protocol-equals-hash")
                                else -> listOf("none")
                            },
                            retainedState = "none",
                            uninterruptibleWork = if (isSbToString || isResultToString) "linear" else "none",
                            currentMetering = if (isSbToString || isResultToString) "allocation-precharged-and-metered" else "filter-checked",
                            sandboxStatus = if (isSbToString || isResultToString) "precharged-and-reviewed" else "metered-and-reviewed",
                            knownIssues = emptyList(),
                        )
                    }
            }
            module.globalProperties.forEach { gp ->
                val sig = globalSig(gp)
                entries += InventoryEntry(
                    id = "${module.name}#global:$sig",
                    module = module.name,
                    origin = "handwritten",
                    kind = "global-property",
                    signature = sig,
                    externalEffects = listOf("none"),
                    allocation = "o1",
                    output = "none",
                    callbacks = listOf("none"),
                    retainedState = "none",
                    uninterruptibleWork = "none",
                    currentMetering = "per-interpreter-isolated",
                    sandboxStatus = "safe-bounded",
                    knownIssues = emptyList(),
                )
            }
            module.properties.forEach { prop ->
                val sig = propSig(prop)
                val origin = if (sig in generatedPropSigs) "generated" else "handwritten"
                entries += classifyExtensionProperty(module.name, origin, prop, sig)
            }
            module.functions.forEach { fn ->
                val sig = fnSig(fn)
                val origin = if (sig in generatedFnSigs) "generated" else "handwritten"
                entries += classifyFunction(module.name, origin, fn, sig)
            }
        }

        val seenIds = mutableMapOf<String, Int>()
        return entries.sortedWith(compareBy<InventoryEntry> { it.module }.thenBy { it.kind }.thenBy { it.id }).map { entry ->
            val count = seenIds.merge(entry.id, 1, Int::plus)!!
            if (count == 1) entry else entry.copy(
                id = "${entry.id}#dup$count",
                knownIssues = (entry.knownIssues + "duplicate-overload-signature").distinct(),
            )
        }
    }

    private fun classifyClass(module: String, clazz: ProvidedClassDefinition): InventoryEntry {
        val name = clazz.fullQualifiedName
        val effects = if (name == "Regex") listOf("host-regex-engine") else listOf("none")
        val retained = when (name) {
            "MutableCollection", "MutableList", "MutableMap", "MutableSet", "MapEntry" -> "mutable-collection"
            "ByteArray", "ShortArray", "IntArray", "LongArray", "FloatArray", "DoubleArray", "BooleanArray", "CharArray",
            "UByteArray", "UShortArray", "UIntArray", "ULongArray", "Array" -> "mutable-array"
            "StringBuilder" -> "mutable-buffer"
            "Random" -> "mutable-prng-state"
            "Sequence", "Lazy", "Comparator" -> "pinned-interpreter-closure"
            "Regex" -> "compiled-regex"
            else -> "none"
        }
        val issues = mutableListOf<String>()
        if (name == "Regex") issues += "host-regex-compilation-and-ReDoS-risk"
        return InventoryEntry(
            id = "$module#class:$name",
            module = module,
            origin = "handwritten",
            kind = "class",
            signature = classSig(clazz),
            externalEffects = effects,
            allocation = if (clazz.isInstanceCreationAllowed) "linear-input" else "none",
            output = "none",
            callbacks = listOf("none"),
            retainedState = retained,
            uninterruptibleWork = if (name == "Regex") "linear" else "none",
            currentMetering = if (name == "Regex") "denied-by-policy" else "run-handle-revoked-on-reset",
            sandboxStatus = if (name == "Regex") "denied-by-default-sandbox" else "safe-bounded",
            knownIssues = issues,
        )
    }

    private fun classifyExtensionProperty(
        module: String,
        origin: String,
        prop: ExtensionProperty,
        sig: String,
    ): InventoryEntry {
        val recv = prop.receiver
        val name = prop.declaredName
        val isLazyValue = recv.startsWith("Lazy<") && name == "value"
        val isMapView = recv.startsWith("Map<") && (name == "keys" || name == "values")
        val isAmbientRandomProp = recv == "Random.Companion" && name == "Default"
        val callbacks = if (isLazyValue) listOf("deferred-lambda") else listOf("none")
        val alloc = if (isMapView) "linear-input" else "o1"
        val issues = mutableListOf<String>()
        return InventoryEntry(
            id = "$module#ext-prop:$sig",
            module = module,
            origin = origin,
            kind = "extension-property",
            signature = sig,
            externalEffects = if (isAmbientRandomProp) listOf("host-random") else listOf("none"),
            allocation = alloc,
            output = "none",
            callbacks = callbacks,
            retainedState = "none",
            uninterruptibleWork = "none",
            currentMetering = when {
                isAmbientRandomProp -> "denied-by-policy"
                isLazyValue -> "cycle-guarded-and-invocation-metered"
                isMapView -> "allocation-precharged-and-metered"
                else -> "o1-zero-copy"
            },
            sandboxStatus = when {
                isAmbientRandomProp -> "denied-by-default-sandbox"
                isMapView -> "precharged-and-reviewed"
                isLazyValue -> "metered-and-reviewed"
                else -> "safe-bounded"
            },
            knownIssues = issues,
        )
    }

    private fun classifyFunction(
        module: String,
        origin: String,
        fn: CustomFunctionDefinition,
        sig: String,
    ): InventoryEntry {
        val name = fn.functionName
        val recv = fn.receiverType.orEmpty()
        val hasLambdaParam = fn.parameterTypes.any { it.type.contains("->") }
        val isPrimitiveIterable = recv.startsWith("PrimitiveIterable")
        val isSequence = recv.startsWith("Sequence") || fn.returnType.startsWith("Sequence")
        val isSequenceRecv = recv.startsWith("Sequence")
        val isListGeneratedRecv = origin == "generated" && (recv.startsWith("List<") || recv.startsWith("Iterable<") || recv.startsWith("Collection<"))
        val hasListGeneratedParam = origin == "generated" && fn.parameterTypes.any {
            it.type.startsWith("List<") || it.type.startsWith("Iterable<") || it.type.startsWith("Collection<") || it.type.startsWith("PrimitiveIterable<")
        }
        val isO1ProgressionReversed = name == "reversed" && (recv == "IntProgression" || recv == "LongProgression" || recv.startsWith("Comparator"))
        val isO1PairToList = module == "Core" && name == "toList" && recv.startsWith("Pair<")
        val isO1CharCase = module == "Text" && recv == "Char" && (name == "lowercase" || name == "uppercase")
        val isO1RangeContains = module == "Range" && (recv == "IntRange" || recv == "LongRange") && name == "contains"
        val isO1SequenceWrapper = isSequenceRecv && (name == "plus" || name == "iterator")
        val isLazyGetValue = module == "Core" && recv.startsWith("Lazy<") && name == "getValue"
        val isComparatorConsumer = module == "Collections" && name in comparatorConsumerOps
        val isComparableRangeOp = module == "Range" && (recv.startsWith("ClosedRange<") || recv.startsWith("OpenEndRange<")) && (name == "contains" || name == "isEmpty")
        val isMutableHashWrite = module == "Collections" && (
            (recv.startsWith("MutableSet<") && name in setOf("add", "addAll")) ||
                (recv.startsWith("MutableMap<") && name in setOf("set", "put", "putAll", "getOrPut"))
            )
        val isMutableAddAll = module == "Collections" && name == "addAll"
        val isByteArraySliceOrCopy = module == "Byte" && recv == "ByteArray" && name in setOf("copyOf", "drop", "dropLast", "take", "takeLast")
        val isStringLinearAlloc = module == "Text" && (recv == "String" || recv == "String?") && name in setOf(
            "commonPrefixWith", "commonSuffixWith", "drop", "dropLast", "take", "takeLast",
        )
        val isStringLinearScanOrParse = module == "Text" && (recv == "String" || recv == "String?") && name in setOf(
            "isBlank", "isNotBlank", "isNullOrBlank", "compareTo", "equals", "startsWith", "endsWith",
            "toInt", "toIntOrNull", "toDouble", "toDoubleOrNull",
        )
        val isAggregate = module == "Collections" && origin == "handwritten" && !isSequenceRecv && name in setOf("sum", "average")
        val isBuilder = module == "Collections" && name in setOf("buildList", "buildSet", "buildMap")
        val isSequenceBuffering = isSequenceRecv && name in setOf("sorted", "sortedBy")

        val isSbAppend = module == "StringBuilder" && name in setOf("append", "appendLine")
        val isSbCtor = module == "StringBuilder" && name == "StringBuilder"
        val isAmbientRandomFn = (name in randomNames && fn.parameterTypes.none { it.type == "Random" }) ||
            (module == "Random" && recv == "Random.Companion")
        val isRandomBytesAlloc = module == "Random" && name in setOf("nextBytes", "nextUBytes") && fn.parameterTypes.firstOrNull()?.type == "Int"
        val isRandomBytesFill = module == "Random" && name in setOf("nextBytes", "nextUBytes") && fn.parameterTypes.firstOrNull()?.type != "Int"
        val isDeterministicShuffle = module == "Random" && name == "shuffle"
        val isDeterministicShuffled = module == "Random" && name == "shuffled"
        val isRandomNextOp = module == "Random" && (recv == "Random" || recv == "Random.Companion")
        val isCollectionRandomOp = module == "Random" && recv == "Collection<T>" && name in setOf("random", "randomOrNull")
        val effects = mutableListOf<String>()
        if (module == "IO") effects += "console-output"
        if (isAmbientRandomFn) effects += "host-random"
        if (module == "Regex") effects += "host-regex-engine"
        if (name in mutatingCollectionOps || isSbAppend || isRandomBytesFill || isRandomNextOp ||
            (module in setOf("Byte", "Array") && name in setOf("set", "fill", "reverse", "sort", "sortDescending"))
        ) {
            effects += "host-mutation"
        }
        if (effects.isEmpty()) effects += "none"

        val callbacks = mutableListOf<String>()
        if (isLazyGetValue) {
            callbacks += "deferred-lambda"
        } else if (hasLambdaParam) {
            if (name in setOf("lazy", "withDefault", "Comparator", "compareBy", "compareByDescending", "thenBy", "thenByDescending", "thenComparator") ||
                (isSequence && fn.returnType.startsWith("Sequence"))
            ) {
                callbacks += "deferred-lambda"
            } else {
                callbacks += "direct-lambda"
            }
        }
        if (isComparatorConsumer) {
            callbacks += "direct-lambda"
        }
        if ((name in objectHashOps && (module == "Collections" || isSequence) && !isO1SequenceWrapper) || isMutableHashWrite) {
            callbacks += "object-protocol-equals-hash"
        }
        if ((name in objectCompareOps && module in setOf("Collections", "Range")) || isComparableRangeOp) {
            callbacks += "object-protocol-compare"
        }
        val invokesToString = when {
            module == "IO" && fn.parameterTypes.isNotEmpty() -> true
            isSbAppend && fn.parameterTypes.isNotEmpty() -> true
            module == "Core" && name == "error" -> true
            module == "Core" && name in setOf("check", "require", "checkNotNull", "requireNotNull") && hasLambdaParam -> true
            name == "joinToString" && !hasLambdaParam -> true
            else -> false
        }
        if (invokesToString) {
            callbacks += "object-protocol-toString"
        }
        val finalCallbacks = if (callbacks.isEmpty()) listOf("none") else callbacks.distinct()

        val allocation = when {
            isO1ProgressionReversed || isO1PairToList || isO1CharCase || isO1RangeContains || isO1SequenceWrapper -> "o1"
            isAggregate -> "o1-streaming"
            isSbCtor -> if (fn.parameterTypes.any { it.type == "Int" }) "precharged-param" else if (fn.parameterTypes.any { it.type == "String" }) "linear-input" else "precharged-or-metered"
            isSbAppend -> "precharged-or-metered"
            isRandomBytesAlloc -> "precharged-param"
            isDeterministicShuffled -> "precharged-or-metered"
            name in setOf("List", "MutableList", "ByteArray", "ShortArray", "IntArray", "LongArray", "FloatArray", "DoubleArray", "BooleanArray", "CharArray", "UByteArray", "UShortArray", "UIntArray", "ULongArray", "Array", "arrayOfNulls", "repeat", "padStart", "padEnd", "copyOf") && fn.parameterTypes.any { it.type == "Int" } -> "precharged-param"
            name in setOf("windowed", "replace", "replaceFirst", "prependIndent", "joinToString", "flatMap", "flatMapIndexed") -> "precharged-or-metered"
            isSequenceBuffering || isBuilder || isMutableAddAll || isByteArraySliceOrCopy || isStringLinearAlloc -> "linear-input"
            isComparatorConsumer && name != "compare" -> "linear-input"
            name in setOf(
                "toList", "toMutableList", "toSet", "toMutableSet", "toMap", "toMutableMap", "asList",
                "copyOfRange", "reversed", "reversedArray", "sortedArray", "sortedArrayDescending",
                "plus", "plusElement", "minus", "minusElement",
                "map", "mapIndexed", "mapNotNull", "mapIndexedNotNull",
                "filter", "filterNot", "filterIndexed", "filterNotNull", "filterKeys", "filterValues", "mapKeys", "mapValues",
                "chunked", "distinct", "distinctBy", "groupBy", "associate", "associateBy", "associateWith",
                "partition", "zip", "zipWithNext", "unzip", "union", "intersect", "subtract",
                "runningFold", "runningFoldIndexed", "runningReduce", "scan", "scanIndexed", "shuffled",
                "encodeToByteArray", "decodeToString", "contentToString", "sliceArray",
                "substring", "substringBefore", "substringAfter", "substringBeforeLast", "substringAfterLast",
                "removePrefix", "removeSuffix", "removeSurrounding", "removeRange", "replaceRange",
                "replaceBefore", "replaceAfter", "replaceBeforeLast", "replaceAfterLast",
                "trim", "trimStart", "trimEnd", "lowercase", "uppercase", "toByteArray",
            ) -> "linear-input"
            name in setOf("listOf", "mutableListOf", "listOfNotNull", "mapOf", "mutableMapOf", "setOf", "mutableSetOf", "setOfNotNull", "byteArrayOf", "shortArrayOf", "intArrayOf", "longArrayOf", "floatArrayOf", "doubleArrayOf", "booleanArrayOf", "charArrayOf", "ubyteArrayOf", "ushortArrayOf", "uintArrayOf", "ulongArrayOf", "arrayOf", "sequenceOf") -> "linear-input"
            else -> "o1"
        }

        val output = when {
            module == "IO" -> "console-capped"
            isSbAppend -> "string-bounded"
            isO1CharCase || isO1PairToList || isO1ProgressionReversed || isO1SequenceWrapper -> "none"
            fn.returnType == "String" && allocation in setOf("precharged-param", "precharged-or-metered", "linear-input") -> "string-bounded"
            allocation in setOf("precharged-param", "precharged-or-metered", "linear-input") &&
                (fn.returnType.startsWith("List") || fn.returnType.startsWith("MutableList") ||
                    fn.returnType.startsWith("Set") || fn.returnType.startsWith("MutableSet") ||
                    fn.returnType.startsWith("Map") || fn.returnType.startsWith("MutableMap") ||
                    fn.returnType == "ByteArray" || fn.returnType.endsWith("Array") || fn.returnType.startsWith("Array<") || isSequenceBuffering) -> "collection-bounded"
            else -> "none"
        }

        val retained = when {
            fn.returnType.startsWith("Sequence") || name == "lazy" || name == "withDefault" || fn.returnType.startsWith("Comparator") -> "run-scoped-closure"
            fn.returnType == "Regex" -> "compiled-regex"
            fn.returnType == "StringBuilder" -> "mutable-buffer"
            fn.returnType == "Random" -> "mutable-prng-state"
            fn.returnType.startsWith("Mutable") -> "mutable-collection"
            fn.returnType == "ByteArray" || fn.returnType.endsWith("Array") || fn.returnType.startsWith("Array<") -> "mutable-array"
            fn.returnType.startsWith("Iterator") -> "mutable-iterator"
            else -> "none"
        }

        val uninterruptible = when {
            isO1ProgressionReversed || isO1PairToList || isO1CharCase || isO1RangeContains || isO1SequenceWrapper -> "none"
            module == "Regex" && name in setOf("matches", "replace", "replaceFirst") -> "exponential-redos"
            name in sortingNames -> "n-log-n"
            name in setOf("distinct", "distinctBy", "toSet", "toMutableSet", "groupBy", "union", "intersect", "subtract") && module == "Collections" -> "metered-iteration"
            module == "Text" && name in setOf("replace", "replaceFirst", "indexOf", "lastIndexOf", "contains") -> "linear-string-op"
            isStringLinearScanOrParse || isStringLinearAlloc || isByteArraySliceOrCopy || isMutableAddAll || isBuilder || isRandomBytesFill || isDeterministicShuffle || isCollectionRandomOp -> "linear"
            isComparatorConsumer && name != "compare" -> "linear"
            allocation in setOf("precharged-param", "precharged-or-metered", "linear-input") ||
                name in setOf(
                    "forEach", "forEachIndexed", "all", "any", "none", "count", "find", "findLast",
                    "first", "firstOrNull", "last", "lastOrNull", "single", "singleOrNull",
                    "fold", "foldIndexed", "foldRight", "foldRightIndexed", "reduce", "reduceIndexed", "reduceOrNull",
                    "sum", "average", "sumOf", "max", "min", "maxOrNull", "minOrNull",
                    "maxBy", "minBy", "maxByOrNull", "minByOrNull", "maxOf", "minOf", "maxOfOrNull", "minOfOrNull",
                    "contains", "containsAll", "indexOf", "indexOfFirst", "indexOfLast", "lastIndexOf",
                    "elementAt", "elementAtOrElse", "elementAtOrNull", "repeat", "fill", "reverse",
                    "contentEquals", "contentHashCode",
                ) -> "linear"
            else -> "none"
        }

        val metering = when {
            module == "Regex" || isAmbientRandomFn -> "denied-by-policy"
            module == "IO" -> "output-bytes-precharged"
            allocation in setOf("precharged-param", "precharged-or-metered") || isSequenceBuffering || isMutableAddAll -> "allocation-precharged-and-metered"
            isSequence || isPrimitiveIterable || isListGeneratedRecv || hasListGeneratedParam || isAggregate || isComparatorConsumer || name == "repeat" || name in sortingNames || isRandomBytesFill || isDeterministicShuffle || isCollectionRandomOp -> "host-work-and-allocation-metered"
            isLazyGetValue -> "cycle-guarded-and-invocation-metered"
            hasLambdaParam -> "callback-and-invocation-metered"
            else -> "ast-steps"
        }

        val sandboxStatus = when {
            module == "Regex" || isAmbientRandomFn -> "denied-by-default-sandbox"
            module == "IO" -> "output-capped-and-reviewed"
            allocation in setOf("precharged-param", "precharged-or-metered") || isSequenceBuffering || isMutableAddAll -> "precharged-and-reviewed"
            uninterruptible != "none" || finalCallbacks != listOf("none") -> "metered-and-reviewed"
            else -> "safe-bounded"
        }

        val issues = mutableListOf<String>()
        if (isSequenceRecv && name in setOf("sortedBy", "maxBy", "minBy")) issues += "selector-invoked-twice-per-comparison"
        if (module == "Byte" && name == "asList") issues += "eagerly-boxes-all-bytes-not-a-view"

        return InventoryEntry(
            id = "$module#fn:$sig",
            module = module,
            origin = origin,
            kind = "function",
            signature = sig,
            externalEffects = effects,
            allocation = allocation,
            output = output,
            callbacks = finalCallbacks,
            retainedState = retained,
            uninterruptibleWork = uninterruptible,
            currentMetering = metering,
            sandboxStatus = sandboxStatus,
            knownIssues = issues.distinct(),
        )
    }

    private fun q(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        return "\"$escaped\""
    }

    private fun inlineList(items: List<String>): String =
        if (items.isEmpty()) "[]" else "[" + items.joinToString(", ") { q(it) } + "]"

    fun renderYaml(entries: List<InventoryEntry> = collectEntries()): String = buildString {
        append("---\n")
        append("format: 1\n")
        append("inventoryVersion: \"phase1-sandbox-1\"\n")
        append("summary:\n")
        append("  totalOperations: ${entries.size}\n")
        append("  byModule:\n")
        entries.groupingBy { it.module }.eachCount().toSortedMap().forEach { (mod, count) ->
            append("    ${q(mod)}: $count\n")
        }
        append("  byOrigin:\n")
        entries.groupingBy { it.origin }.eachCount().toSortedMap().forEach { (orig, count) ->
            append("    ${q(orig)}: $count\n")
        }
        append("  byKind:\n")
        entries.groupingBy { it.kind }.eachCount().toSortedMap().forEach { (k, count) ->
            append("    ${q(k)}: $count\n")
        }
        append("  bySandboxStatus:\n")
        entries.groupingBy { it.sandboxStatus }.eachCount().toSortedMap().forEach { (st, count) ->
            append("    ${q(st)}: $count\n")
        }
        append("  unknowns:\n")
        append("    - \"host-custom-bindings: must declare explicit BindingContract when registered in sandboxed environments\"\n")
        append("    - \"host-gc-retained-memory: logical allocation quota is conservative and cannot measure exact host GC retention or blocking native calls\"\n")
        append("    - \"regex-platform-divergence: Regex is denied by default in SandboxPolicy.defaults() because host engines differ and cannot be interrupted\"\n")
        append("operations:\n")
        entries.forEach { e ->
            append("  - id: ${q(e.id)}\n")
            append("    module: ${q(e.module)}\n")
            append("    origin: ${q(e.origin)}\n")
            append("    kind: ${q(e.kind)}\n")
            append("    signature: ${q(e.signature)}\n")
            append("    externalEffects: ${inlineList(e.externalEffects)}\n")
            append("    allocation: ${q(e.allocation)}\n")
            append("    output: ${q(e.output)}\n")
            append("    callbacks: ${inlineList(e.callbacks)}\n")
            append("    retainedState: ${q(e.retainedState)}\n")
            append("    uninterruptibleWork: ${q(e.uninterruptibleWork)}\n")
            append("    currentMetering: ${q(e.currentMetering)}\n")
            append("    sandboxStatus: ${q(e.sandboxStatus)}\n")
            append("    knownIssues: ${inlineList(e.knownIssues)}\n")
        }
        append("...\n")
    }

    fun writeTo(file: File): Int {
        val entries = collectEntries()
        file.parentFile?.mkdirs()
        file.writeBytes(renderYaml(entries).toByteArray(Charsets.UTF_8))
        return entries.size
    }
}

fun main(args: Array<String>) {
    val target = File(args.firstOrNull() ?: "doc/design/operation-inventory.yaml")
    val count = OperationInventoryGenerator.writeTo(target)
    println("Wrote $count operation inventory entries to ${target.path}")
}
