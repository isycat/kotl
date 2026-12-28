package com.isycat.kotl.stdlib.collections

import com.isycat.kotl.Interpreter
import com.isycat.kotl.error.ExecutionLimitException
import com.isycat.kotl.error.LimitKind
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DataType
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.KotlinValueHolder
import com.isycat.kotl.model.LambdaValue
import com.isycat.kotl.model.ListValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter
import com.isycat.kotl.model.compareKotlValues
import com.isycat.kotl.stdlib.MeteredOps

private val POSITION = SourcePosition("Collections", 1, 1)

fun ComparatorValue(comparator: Comparator<Any?>, typeArgument: DataType, symbolTable: SymbolTable) =
    DelegatedValue<Comparator<Any?>>(comparator, ComparatorClass.clazz, listOf(typeArgument), symbolTable)

/**
 * Kotlin's `Comparator<T>` and what makes and uses one: `compareBy`, `thenBy`, `reversed`, `sortedWith`, `maxWith`.
 * Values compare as Kotlin's `compareValues` does: by their own `compareTo`, a null before everything else.
 */
object ComparatorClass {
    val clazz = ProvidedClassDefinition(
        fullQualifiedName = "Comparator",
        typeParameters = listOf(TypeParameter(name = "T", typeUpperBound = null)),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = POSITION,
    )

    private val T = listOf(TypeParameter(name = "T", typeUpperBound = null))
    private val COMPARABLE_T = listOf(TypeParameter(name = "T", typeUpperBound = "Comparable<T>"))
    private const val SELECTOR = "(T) -> Comparable<*>?"

    private fun compareValues(a: Any?, b: Any?): Int = compareKotlValues(a, b)

    /** Reversing wrapper that cancels double-reversal to prevent unbounded wrapper stacking. */
    private class FlatReversedComparator(val base: Comparator<Any?>) : Comparator<Any?> {
        override fun compare(a: Any?, b: Any?): Int = base.compare(b, a)
    }

    /** Depth-bounded metered comparator preventing unbounded wrapper stacking (`reversed`/`then`). */
    private class BoundedComparator(
        val delegate: Comparator<Any?>,
        val depth: Int,
    ) : Comparator<Any?> {
        override fun compare(a: Any?, b: Any?): Int = delegate.compare(a, b)
    }

    private fun wrapDepth(interpreter: Interpreter, comparator: Comparator<Any?>, depth: Int): Comparator<Any?> {
        val maxDepth = interpreter.executionEnvironment.policy.evaluatorDepth
        if (depth > maxDepth) {
            val msg = "comparator chain depth > $maxDepth"
            interpreter.currentInvocation?.abort(LimitKind.EVALUATOR_DEPTH, msg, interpreter.providedCallPosition)
                ?: throw ExecutionLimitException(msg, interpreter.providedCallPosition, LimitKind.EVALUATOR_DEPTH)
        }
        return BoundedComparator(comparator, depth)
    }

    private fun depthOf(c: Comparator<Any?>): Int = if (c is BoundedComparator) c.depth else 1

    private fun unwrapBounded(c: Comparator<Any?>): Comparator<Any?> =
        if (c is BoundedComparator) c.delegate else c

    private fun flatReverse(interpreter: Interpreter, c: Comparator<Any?>): Comparator<Any?> {
        val inner = unwrapBounded(c)
        return if (inner is FlatReversedComparator) {
            wrapDepth(interpreter, inner.base, (depthOf(c) - 1).coerceAtLeast(1))
        } else {
            wrapDepth(interpreter, FlatReversedComparator(inner), depthOf(c) + 1)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun rawComparatorOf(value: Any?): Comparator<Any?> =
        (value as DelegatedValue<Comparator<Any?>>).value

    private fun comparatorOf(value: Any?, interpreter: Interpreter): Comparator<Any?> {
        interpreter.checkHandleActive(value)
        val raw = rawComparatorOf(value)
        return Comparator { a, b ->
            interpreter.checkHandleActive(value)
            interpreter.chargeHostWork(1L)
            raw.compare(a, b)
        }
    }

    private fun selecting(selector: Any?): Comparator<Any?> {
        val lambda = selector as LambdaValue
        return Comparator { a, b -> compareValues(lambda.execute(arrayOf(a)), lambda.execute(arrayOf(b))) }
    }

    private fun comparing(comparison: Any?): Comparator<Any?> {
        val lambda = comparison as LambdaValue
        return Comparator { a, b -> lambda.execute(arrayOf(a, b)) as Int }
    }

    /** The elements of a list, set or range, metered during collection. */
    @Suppress("UNCHECKED_CAST")
    internal fun elementsOf(receiver: Any?, interpreter: Interpreter): List<Any?> {
        val raw = (receiver as KotlinValueHolder<Iterable<*>>).value
        val known = MeteredOps.knownIterableCount(raw)
        if (known != null) {
            interpreter.chargeAllocation(known, 16L, 48L)
        }
        val out = ArrayList<Any?>()
        for (item in raw) {
            interpreter.chargeHostWork(1L)
            if (known == null) {
                interpreter.chargeAllocationWithLength(out.size.toLong() + 1L, 1L, 16L, 0L)
            }
            out += item
        }
        return out
    }

    private fun make(
        name: String,
        returnType: String,
        parameters: List<CustomFunctionParameter>,
        typeParameters: List<TypeParameter> = T,
        receiverType: String? = null,
        modifiers: Set<FunctionModifier> = emptySet(),
        executable: (Interpreter, Any?, List<Any?>, Map<String, DataType>) -> Any?,
    ) = CustomFunctionDefinition(
        receiverType = receiverType,
        functionName = name,
        returnType = returnType,
        parameterTypes = parameters,
        typeParameters = typeParameters,
        modifiers = modifiers,
        executable = { interpreter, receiver, args, typeArgs -> executable(interpreter, receiver, args, typeArgs) },
        position = POSITION,
    )

    private fun comparator(name: String, parameters: List<CustomFunctionParameter>, typeParameters: List<TypeParameter> = T, make: (List<Any?>) -> Comparator<Any?>) =
        make(name, "Comparator<T>", parameters, typeParameters) { interpreter, _, args, typeArgs ->
            ComparatorValue(make(args), typeArgs["T"]!!, interpreter.symbolTable())
        }

    private fun then(
        name: String,
        parameters: List<CustomFunctionParameter>,
        modifiers: Set<FunctionModifier> = emptySet(),
        next: (Interpreter, Comparator<Any?>, List<Any?>) -> Comparator<Any?>,
    ) =
        make(name, "Comparator<T>", parameters, receiverType = "Comparator<T>", modifiers = modifiers) { interpreter, receiver, args, typeArgs ->
            ComparatorValue(next(interpreter, rawComparatorOf(receiver), args), typeArgs["T"]!!, interpreter.symbolTable())
        }

    private val makers = listOf(
        comparator("Comparator", listOf(CustomFunctionParameter("comparison", "(a: T, b: T) -> Int"))) { comparing(it[0]) },
        comparator("compareBy", listOf(CustomFunctionParameter("selector", SELECTOR))) { selecting(it[0]) },
        comparator("compareByDescending", listOf(CustomFunctionParameter("selector", SELECTOR))) { FlatReversedComparator(selecting(it[0])) },
        comparator("naturalOrder", emptyList(), COMPARABLE_T) { Comparator(::compareValues) },
        comparator("reverseOrder", emptyList(), COMPARABLE_T) { FlatReversedComparator(Comparator(::compareValues)) },
    )

    private val chaining = listOf(
        then("thenBy", listOf(CustomFunctionParameter("selector", SELECTOR))) { interp, first, args ->
            wrapDepth(interp, first.then(selecting(args[0])), depthOf(first) + 1)
        },
        then("thenByDescending", listOf(CustomFunctionParameter("selector", SELECTOR))) { interp, first, args ->
            wrapDepth(interp, first.then(FlatReversedComparator(selecting(args[0]))), depthOf(first) + 1)
        },
        then("thenComparator", listOf(CustomFunctionParameter("comparison", "(a: T, b: T) -> Int"))) { interp, first, args ->
            wrapDepth(interp, first.then(comparing(args[0])), depthOf(first) + 1)
        },
        then("then", listOf(CustomFunctionParameter("comparator", "Comparator<T>")), setOf(FunctionModifier.infix)) { interp, first, args ->
            val second = rawComparatorOf(args[0])
            wrapDepth(interp, first.then(second), maxOf(depthOf(first), depthOf(second)) + 1)
        },
        then("thenDescending", listOf(CustomFunctionParameter("comparator", "Comparator<T>"))) { interp, first, args ->
            val second = rawComparatorOf(args[0])
            wrapDepth(interp, first.then(flatReverse(interp, second)), maxOf(depthOf(first), depthOf(second)) + 1)
        },
        then("reversed", emptyList()) { interp, first, _ -> flatReverse(interp, first) },
        make("compare", "Int", listOf(CustomFunctionParameter("a", "T"), CustomFunctionParameter("b", "T")), receiverType = "Comparator<T>") { interpreter, receiver, args, _ ->
            comparatorOf(receiver, interpreter).compare(args[0], args[1])
        },
    )

    /** What takes a comparator: on a list, a set or a range, as Kotlin offers each on an `Iterable`. */
    private val users = listOf("Iterable<T>", "PrimitiveIterable<T>").flatMap { receiver ->
        val by = listOf(CustomFunctionParameter("comparator", "Comparator<T>"))
        listOf(
            make("sortedWith", "List<T>", by, receiverType = receiver) { interpreter, subject, args, typeArgs ->
                val list = elementsOf(subject, interpreter)
                MeteredOps.prechargeCollectionAdd(interpreter, list.size, 0L)
                ListValue(list.sortedWith(comparatorOf(args[0], interpreter)), typeArgs["T"]!!, interpreter.symbolTable())
            },
            make("maxWith", "T", by, receiverType = receiver) { interpreter, subject, args, _ ->
                elementsOf(subject, interpreter).maxWith(comparatorOf(args[0], interpreter))
            },
            make("minWith", "T", by, receiverType = receiver) { interpreter, subject, args, _ ->
                elementsOf(subject, interpreter).minWith(comparatorOf(args[0], interpreter))
            },
            make("maxWithOrNull", "T?", by, receiverType = receiver) { interpreter, subject, args, _ ->
                elementsOf(subject, interpreter).maxWithOrNull(comparatorOf(args[0], interpreter))
            },
            make("minWithOrNull", "T?", by, receiverType = receiver) { interpreter, subject, args, _ ->
                elementsOf(subject, interpreter).minWithOrNull(comparatorOf(args[0], interpreter))
            },
        )
    } + make("sortWith", "Unit", listOf(CustomFunctionParameter("comparator", "Comparator<T>")), receiverType = "MutableList<T>") { interpreter, subject, args, _ ->
        @Suppress("UNCHECKED_CAST")
        (subject as DelegatedValue<MutableList<Any?>>).value.sortWith(comparatorOf(args[0], interpreter))
        Unit
    }

    val functions: List<CustomFunctionDefinition> = makers + chaining + users
}
