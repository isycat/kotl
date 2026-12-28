package com.isycat.kotl.stdlib

import com.isycat.kotl.Interpreter
import com.isycat.kotl.error.ExecutionLimitException
import com.isycat.kotl.error.LimitKind
import com.isycat.kotl.model.AnyType
import com.isycat.kotl.model.BindingContract
import com.isycat.kotl.model.BindingEffect
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.DelegatedValue
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.FunctionModifier
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.KotlinValueHolder
import com.isycat.kotl.model.LibraryModule
import com.isycat.kotl.model.ListValue
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SandboxDisposition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.SymbolTable
import com.isycat.kotl.model.TypeParameter
import com.isycat.kotl.stdlib.array.UByteArrayStorage
import com.isycat.kotl.stdlib.array.UByteArrayValue
import com.isycat.kotl.stdlib.array.UIntArrayStorage
import com.isycat.kotl.stdlib.array.ULongArrayStorage
import com.isycat.kotl.stdlib.array.UShortArrayStorage
import com.isycat.kotl.stdlib.byte.ByteArrayValue
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.random.nextLong
import kotlin.random.nextUInt
import kotlin.random.nextULong

private val RANDOM_POS = SourcePosition("Random", 1, 1)

/**
 * Pure value holder for a Kotl `Random` instance carrying zero [Interpreter] references.
 * [isAmbient] marks `Random.Default` so ambient host entropy remains gated by
 * `SandboxPolicy.allowAmbientRandom` even if passed across host/program boundaries.
 */
class RandomStorage(
    val rng: Random,
    val isAmbient: Boolean = false,
)

private class RandomDelegatedValue(
    storage: RandomStorage,
    symbolTable: SymbolTable,
) : DelegatedValue<RandomStorage>(
    value = storage,
    clazz = RandomClass.clazz,
    typeArguments = emptyList(),
    symbolTable = symbolTable,
) {
    override fun equals(other: Any?): Boolean =
        other is DelegatedValue<*> && (other.value as? RandomStorage)?.rng === value.rng

    override fun hashCode(): Int = value.rng.hashCode()
}

fun RandomValue(
    value: Random,
    symbolTable: SymbolTable,
    isAmbient: Boolean = (value === Random.Default),
): DelegatedValue<RandomStorage> = RandomDelegatedValue(
    storage = RandomStorage(value, isAmbient || value === Random.Default),
    symbolTable = symbolTable,
)

object RandomClass {
    val clazz: ProvidedClassDefinition = ProvidedClassDefinition(
        fullQualifiedName = "Random",
        typeParameters = emptyList(),
        isInstanceCreationAllowed = false,
        primaryConstructorParameters = emptyList(),
        constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        position = RANDOM_POS,
        functions = listOf(
            CustomFunctionDefinition(
                position = RANDOM_POS,
                receiverType = null,
                functionName = "equals",
                returnType = "Boolean",
                modifiers = setOf(FunctionModifier.override),
                parameterTypes = listOf(CustomFunctionParameter(name = "other", type = "Any?")),
                executable = { _, receiver, args, _ ->
                    val a = (receiver as KotlinValueHolder<*>).value as RandomStorage
                    val b = (args[0] as? KotlinValueHolder<*>)?.value as? RandomStorage
                    b != null && a.rng === b.rng
                },
            ),
            CustomFunctionDefinition(
                position = RANDOM_POS,
                receiverType = null,
                functionName = "hashCode",
                returnType = "Int",
                modifiers = setOf(FunctionModifier.override),
                parameterTypes = emptyList(),
                executable = { _, receiver, _, _ ->
                    val s = (receiver as KotlinValueHolder<*>).value as RandomStorage
                    s.rng.hashCode()
                },
            ),
        ),
    )
}

/**
 * Kotlin `kotlin.random.Random` standard library module.
 *
 * Security & determinism model:
 * - Seeded `Random(seed: Int)` and `Random(seed: Long)` use Kotlin's deterministic XorWow PRNG
 *   with zero ambient host entropy, so they are **allowed by default** in `ExecutionEnvironment.sandboxed()`.
 * - Ambient `Random.Default` and `Random.Companion.next*()` read host entropy and are tagged with
 *   `BindingEffect.NON_DETERMINISTIC`, so they are **denied by default** unless `allowAmbientRandom = true`
 *   (or `TrustMode.TRUSTED`).
 * - Bulk operations (`nextBytes`, `nextUBytes`, `shuffle`, `shuffled`) precharge allocation and
 *   collection limits and meter host work in interruptible chunks.
 */
class RandomLibModule : LibraryModule("Random") {
    private fun ambientContract(op: String) = BindingContract(
        id = "stdlib.random.default.$op",
        effects = setOf(BindingEffect.NON_DETERMINISTIC),
        sandboxDisposition = SandboxDisposition.ALLOWED,
    )

    private fun checkAmbientAllowed(interpreter: Interpreter, op: String) {
        if (!interpreter.executionEnvironment.policy.allowAmbientRandom) {
            throw ExecutionLimitException(
                "Ambient random operation `$op` is denied by sandbox policy (use seeded Random(seed) instead)",
                interpreter.providedCallPosition,
                LimitKind.POLICY_DENIED,
            )
        }
    }

    private fun unwrapRandom(interpreter: Interpreter, value: Any?, op: String): Random {
        val storage = (value as KotlinValueHolder<*>).value as RandomStorage
        if (storage.isAmbient || storage.rng === Random.Default) {
            checkAmbientAllowed(interpreter, op)
        }
        return storage.rng
    }

    private fun checkByteRange(fromIndex: Int, toIndex: Int, size: Int) {
        if (fromIndex !in 0..size || toIndex !in 0..size) {
            throw IllegalArgumentException("fromIndex ($fromIndex) or toIndex ($toIndex) are out of range: 0..$size.")
        }
        if (fromIndex > toIndex) {
            throw IllegalArgumentException("fromIndex ($fromIndex) must be not greater than toIndex ($toIndex).")
        }
    }

    /**
     * Fills `dest[fromIndex until toIndex]` using Kotlin stdlib's exact 32-bit word + trailing
     * `nextBits(rem * 8)` algorithm in 4096-byte metered chunks so large fills stay interruptible
     * while remaining bit-identical (including PRNG state advancement) to `rng.nextBytes(dest, fromIndex, toIndex)`.
     */
    private fun fillBytesMetered(interpreter: Interpreter, rng: Random, dest: ByteArray, fromIndex: Int, toIndex: Int) {
        if (!interpreter.isMetered) {
            rng.nextBytes(dest, fromIndex, toIndex)
            return
        }
        val count = toIndex - fromIndex
        var i = fromIndex
        val fullEnd = fromIndex + (count and 3.inv())
        while (i < fullEnd) {
            val chunkEnd = i + (fullEnd - i).coerceAtMost(4096)
            interpreter.chargeHostWork((chunkEnd - i).toLong())
            while (i < chunkEnd) {
                val v = rng.nextInt()
                dest[i] = v.toByte()
                dest[i + 1] = (v ushr 8).toByte()
                dest[i + 2] = (v ushr 16).toByte()
                dest[i + 3] = (v ushr 24).toByte()
                i += 4
            }
        }
        val rem = toIndex - i
        if (rem > 0) {
            interpreter.chargeHostWork(rem.toLong())
        }
        val tail = rng.nextBits(rem * 8)
        for (k in 0 until rem) {
            dest[i + k] = (tail ushr (k * 8)).toByte()
        }
    }

    private fun <T> shuffleListMetered(interpreter: Interpreter, list: MutableList<T>, rng: Random) {
        val n = list.size
        if (n <= 1) return
        if (!interpreter.isMetered) {
            list.shuffle(rng)
            return
        }
        var work = 0L
        for (i in n - 1 downTo 1) {
            if (++work >= 256L) {
                interpreter.chargeHostWork(work)
                work = 0L
            }
            val j = rng.nextInt(i + 1)
            val tmp = list[i]
            list[i] = list[j]
            list[j] = tmp
        }
        if (work > 0L) {
            interpreter.chargeHostWork(work)
        }
    }

    private inline fun shuffleIndexedMetered(
        interpreter: Interpreter,
        size: Int,
        rng: Random,
        swap: (Int, Int) -> Unit,
    ) {
        if (size <= 1) return
        val metered = interpreter.isMetered
        var work = 0L
        for (i in size - 1 downTo 1) {
            if (metered && ++work >= 256L) {
                interpreter.chargeHostWork(work)
                work = 0L
            }
            val j = rng.nextInt(i + 1)
            swap(i, j)
        }
        if (metered && work > 0L) {
            interpreter.chargeHostWork(work)
        }
    }

    private fun buildRandomOperations(
        receiverType: String,
        isAmbient: Boolean,
        resolveRng: (Interpreter, Any?, String) -> Random,
    ): List<CustomFunctionDefinition> {
        fun wrap(opName: String, def: CustomFunctionDefinition): CustomFunctionDefinition =
            if (isAmbient) def.withContract(ambientContract(opName)) else def

        return listOf(
            wrap(
                "nextBits",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextBits",
                    returnType = "Int",
                    parameterTypes = listOf(CustomFunctionParameter("bitCount", "Int")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextBits")
                        rng.nextBits(args[0] as Int)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextInt",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextInt")
                        rng.nextInt()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextInt",
                    returnType = "Int",
                    parameterTypes = listOf(CustomFunctionParameter("until", "Int")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextInt")
                        rng.nextInt(args[0] as Int)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextInt",
                    returnType = "Int",
                    parameterTypes = listOf(
                        CustomFunctionParameter("from", "Int"),
                        CustomFunctionParameter("until", "Int"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextInt")
                        rng.nextInt(args[0] as Int, args[1] as Int)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextInt",
                    returnType = "Int",
                    parameterTypes = listOf(CustomFunctionParameter("range", "IntRange")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextInt")
                        val range = (args[0] as KotlinValueHolder<*>).value as IntRange
                        rng.nextInt(range)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextLong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextLong",
                    returnType = "Long",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextLong")
                        rng.nextLong()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextLong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextLong",
                    returnType = "Long",
                    parameterTypes = listOf(CustomFunctionParameter("until", "Long")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextLong")
                        rng.nextLong(args[0] as Long)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextLong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextLong",
                    returnType = "Long",
                    parameterTypes = listOf(
                        CustomFunctionParameter("from", "Long"),
                        CustomFunctionParameter("until", "Long"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextLong")
                        rng.nextLong(args[0] as Long, args[1] as Long)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextLong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextLong",
                    returnType = "Long",
                    parameterTypes = listOf(CustomFunctionParameter("range", "LongRange")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextLong")
                        val range = (args[0] as KotlinValueHolder<*>).value as LongRange
                        rng.nextLong(range)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextBoolean",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextBoolean",
                    returnType = "Boolean",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextBoolean")
                        rng.nextBoolean()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextDouble",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextDouble",
                    returnType = "Double",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextDouble")
                        rng.nextDouble()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextDouble",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextDouble",
                    returnType = "Double",
                    parameterTypes = listOf(CustomFunctionParameter("until", "Double")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextDouble")
                        rng.nextDouble(args[0] as Double)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextDouble",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextDouble",
                    returnType = "Double",
                    parameterTypes = listOf(
                        CustomFunctionParameter("from", "Double"),
                        CustomFunctionParameter("until", "Double"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextDouble")
                        rng.nextDouble(args[0] as Double, args[1] as Double)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextFloat",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextFloat",
                    returnType = "Float",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextFloat")
                        rng.nextFloat()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextBytes",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextBytes",
                    returnType = "ByteArray",
                    parameterTypes = listOf(CustomFunctionParameter("size", "Int")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextBytes")
                        val size = args[0] as Int
                        MeteredOps.prechargeByteArray(interpreter, size)
                        val bytes = ByteArray(size)
                        fillBytesMetered(interpreter, rng, bytes, 0, size)
                        ByteArrayValue(bytes, interpreter.symbolTable())
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextBytes",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextBytes",
                    returnType = "ByteArray",
                    parameterTypes = listOf(
                        CustomFunctionParameter("array", "ByteArray"),
                        CustomFunctionParameter("fromIndex", "Int", defaultValueExpression = "0"),
                        CustomFunctionParameter("toIndex", "Int", defaultValueExpression = "array.size"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextBytes")
                        val bytes = (args[0] as KotlinValueHolder<*>).value as ByteArray
                        val fromIndex = args[1] as Int
                        val toIndex = args[2] as Int
                        checkByteRange(fromIndex, toIndex, bytes.size)
                        fillBytesMetered(interpreter, rng, bytes, fromIndex, toIndex)
                        args[0]
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextUInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextUInt",
                    returnType = "UInt",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextUInt")
                        rng.nextUInt()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextUInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextUInt",
                    returnType = "UInt",
                    parameterTypes = listOf(CustomFunctionParameter("until", "UInt")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextUInt")
                        rng.nextUInt(args[0] as UInt)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextUInt",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextUInt",
                    returnType = "UInt",
                    parameterTypes = listOf(
                        CustomFunctionParameter("from", "UInt"),
                        CustomFunctionParameter("until", "UInt"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextUInt")
                        rng.nextUInt(args[0] as UInt, args[1] as UInt)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextULong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextULong",
                    returnType = "ULong",
                    parameterTypes = emptyList(),
                    executable = { interpreter, receiver, _, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextULong")
                        rng.nextULong()
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextULong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextULong",
                    returnType = "ULong",
                    parameterTypes = listOf(CustomFunctionParameter("until", "ULong")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextULong")
                        rng.nextULong(args[0] as ULong)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextULong",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextULong",
                    returnType = "ULong",
                    parameterTypes = listOf(
                        CustomFunctionParameter("from", "ULong"),
                        CustomFunctionParameter("until", "ULong"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextULong")
                        rng.nextULong(args[0] as ULong, args[1] as ULong)
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextUBytes",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextUBytes",
                    returnType = "UByteArray",
                    parameterTypes = listOf(CustomFunctionParameter("size", "Int")),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextUBytes")
                        val size = args[0] as Int
                        MeteredOps.prechargeByteArray(interpreter, size)
                        val bytes = ByteArray(size)
                        fillBytesMetered(interpreter, rng, bytes, 0, size)
                        UByteArrayValue(UByteArrayStorage(bytes), interpreter.symbolTable())
                    },
                    position = RANDOM_POS,
                ),
            ),
            wrap(
                "nextUBytes",
                CustomFunctionDefinition(
                    receiverType = receiverType,
                    functionName = "nextUBytes",
                    returnType = "UByteArray",
                    parameterTypes = listOf(
                        CustomFunctionParameter("array", "UByteArray"),
                        CustomFunctionParameter("fromIndex", "Int", defaultValueExpression = "0"),
                        CustomFunctionParameter("toIndex", "Int", defaultValueExpression = "array.size"),
                    ),
                    executable = { interpreter, receiver, args, _ ->
                        val rng = resolveRng(interpreter, receiver, "nextUBytes")
                        val storage = (args[0] as KotlinValueHolder<*>).value as UByteArrayStorage
                        val fromIndex = args[1] as Int
                        val toIndex = args[2] as Int
                        checkByteRange(fromIndex, toIndex, storage.data.size)
                        fillBytesMetered(interpreter, rng, storage.data, fromIndex, toIndex)
                        args[0]
                    },
                    position = RANDOM_POS,
                ),
            ),
        )
    }

    private inline fun <reified S : Any> arrayRandomFunctions(
        arrayType: String,
        elemType: String,
        crossinline sizeOf: (S) -> Int,
        crossinline getAt: (S, Int) -> Any?,
        crossinline swapAt: (S, Int, Int) -> Unit,
    ): List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            receiverType = arrayType,
            functionName = "random",
            returnType = elemType,
            parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
            executable = { interpreter, receiver, args, _ ->
                val arr = (receiver as KotlinValueHolder<*>).value as S
                val rng = unwrapRandom(interpreter, args[0], "$arrayType.random")
                val n = sizeOf(arr)
                if (n == 0) throw NoSuchElementException("Array is empty.")
                getAt(arr, rng.nextInt(n))
            },
            position = RANDOM_POS,
        ),
        CustomFunctionDefinition(
            receiverType = arrayType,
            functionName = "randomOrNull",
            returnType = "$elemType?",
            parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
            executable = { interpreter, receiver, args, _ ->
                val arr = (receiver as KotlinValueHolder<*>).value as S
                val n = sizeOf(arr)
                val rng = unwrapRandom(interpreter, args[0], "$arrayType.randomOrNull")
                if (n == 0) null else getAt(arr, rng.nextInt(n))
            },
            position = RANDOM_POS,
        ),
        CustomFunctionDefinition(
            receiverType = arrayType,
            functionName = "shuffle",
            returnType = "Unit",
            parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
            executable = { interpreter, receiver, args, _ ->
                val arr = (receiver as KotlinValueHolder<*>).value as S
                val rng = unwrapRandom(interpreter, args[0], "$arrayType.shuffle")
                shuffleIndexedMetered(interpreter, sizeOf(arr), rng) { i, j -> swapAt(arr, i, j) }
                Unit
            },
            position = RANDOM_POS,
        ),
    )

    override val classes: List<ProvidedClassDefinition> = listOf(RandomClass.clazz)

    override val globalProperties: List<GlobalProperty> = emptyList()

    override val properties: List<ExtensionProperty> = listOf(
        ExtensionProperty(
            declaredName = "Default",
            receiver = "Random.Companion",
            type = "Random",
            getter = { interpreter, _, _ ->
                checkAmbientAllowed(interpreter, "Random.Default")
                interpreter.chargeAllocation(1L, 16L, 16L)
                RandomValue(Random.Default, interpreter.symbolTable(), isAmbient = true)
            },
        ).withContract(ambientContract("Default")),
    )

    override val functions: List<CustomFunctionDefinition> =
        // 1. Deterministic seeded Random factory functions (sandbox-safe by default)
        listOf(
            CustomFunctionDefinition(
                receiverType = null,
                functionName = "Random",
                returnType = "Random",
                parameterTypes = listOf(CustomFunctionParameter("seed", "Int")),
                executable = { interpreter, _, args, _ ->
                    interpreter.chargeAllocation(1L, 24L, 32L)
                    RandomValue(Random(args[0] as Int), interpreter.symbolTable(), isAmbient = false)
                },
                position = RANDOM_POS,
            ),
            CustomFunctionDefinition(
                receiverType = null,
                functionName = "Random",
                returnType = "Random",
                parameterTypes = listOf(CustomFunctionParameter("seed", "Long")),
                executable = { interpreter, _, args, _ ->
                    interpreter.chargeAllocation(1L, 24L, 32L)
                    RandomValue(Random(args[0] as Long), interpreter.symbolTable(), isAmbient = false)
                },
                position = RANDOM_POS,
            ),
        ) +
            // 2. Instance methods on Random
            buildRandomOperations(
                receiverType = "Random",
                isAmbient = false,
                resolveRng = { interpreter, receiver, op -> unwrapRandom(interpreter, receiver, "Random.$op") },
            ) +
            // 3. Companion methods on Random.Companion (ambient host entropy -> gated by allowAmbientRandom)
            buildRandomOperations(
                receiverType = "Random.Companion",
                isAmbient = true,
                resolveRng = { interpreter, _, op ->
                    checkAmbientAllowed(interpreter, "Random.$op")
                    Random.Default
                },
            ) +
            // 4. Deterministic collection, range, string, and array overloads taking explicit Random
            listOf(
                CustomFunctionDefinition(
                    receiverType = "Collection<T>",
                    functionName = "random",
                    returnType = "T",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val col = (receiver as KotlinValueHolder<*>).value as Collection<Any?>
                        val rng = unwrapRandom(interpreter, args[0], "Collection.random")
                        if (col.isEmpty()) throw NoSuchElementException("Collection is empty.")
                        val idx = rng.nextInt(col.size)
                        if (col is List<Any?>) {
                            col[idx]
                        } else {
                            if (interpreter.isMetered) interpreter.chargeHostWork(idx.toLong() + 1L)
                            col.elementAt(idx)
                        }
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "Collection<T>",
                    functionName = "randomOrNull",
                    returnType = "T?",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val col = (receiver as KotlinValueHolder<*>).value as Collection<Any?>
                        val rng = unwrapRandom(interpreter, args[0], "Collection.randomOrNull")
                        if (col.isEmpty()) {
                            null
                        } else {
                            val idx = rng.nextInt(col.size)
                            if (col is List<Any?>) {
                                col[idx]
                            } else {
                                if (interpreter.isMetered) interpreter.chargeHostWork(idx.toLong() + 1L)
                                col.elementAt(idx)
                            }
                        }
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "MutableList<T>",
                    functionName = "shuffle",
                    returnType = "Unit",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val list = (receiver as KotlinValueHolder<*>).value as MutableList<Any?>
                        val rng = unwrapRandom(interpreter, args[0], "MutableList.shuffle")
                        shuffleListMetered(interpreter, list, rng)
                        Unit
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "Iterable<T>",
                    functionName = "shuffled",
                    returnType = "List<T>",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, typeArgs ->
                        val raw = (receiver as KotlinValueHolder<*>).value as Iterable<*>
                        val rng = unwrapRandom(interpreter, args[0], "Iterable.shuffled")
                        val elemType = typeArgs["T"] ?: AnyType(isNullable = true)
                        MeteredOps.prechargeIterableMaterialize(interpreter, raw, elementBytes = 8L)
                        val knownCount = MeteredOps.knownIterableCount(raw)
                        val initialCap = knownCount?.coerceIn(0L, 65_536L)?.toInt() ?: 16
                        val copy = ArrayList<Any?>(initialCap)
                        val st = interpreter.symbolTable()
                        if (interpreter.isMetered) {
                            var work = 0L
                            for (elem in raw) {
                                if (++work >= 256L) {
                                    interpreter.chargeHostWork(work)
                                    work = 0L
                                }
                                if (knownCount == null) {
                                    interpreter.chargeAllocationWithLength(copy.size.toLong() + 1L, 1L, 8L, 0L)
                                }
                                copy.add(elem)
                            }
                            if (work > 0L) interpreter.chargeHostWork(work)
                        } else {
                            for (elem in raw) {
                                copy.add(elem)
                            }
                        }
                        shuffleListMetered(interpreter, copy, rng)
                        ListValue(copy, elemType, st)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "PrimitiveIterable<T>",
                    functionName = "shuffled",
                    returnType = "List<T>",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, typeArgs ->
                        val raw = (receiver as KotlinValueHolder<*>).value as Iterable<*>
                        val rng = unwrapRandom(interpreter, args[0], "PrimitiveIterable.shuffled")
                        val elemType = typeArgs["T"] ?: AnyType(isNullable = true)
                        MeteredOps.prechargeIterableMaterialize(interpreter, raw, elementBytes = 16L)
                        val knownCount = MeteredOps.knownIterableCount(raw)
                        val knownSize = knownCount?.coerceIn(0L, 65_536L)?.toInt() ?: 16
                        val copy = ArrayList<Any?>(knownSize)
                        val st = interpreter.symbolTable()
                        if (interpreter.isMetered) {
                            var work = 0L
                            for (elem in raw) {
                                if (++work >= 256L) {
                                    interpreter.chargeHostWork(work)
                                    work = 0L
                                }
                                if (knownCount == null) {
                                    interpreter.chargeAllocationWithLength(copy.size.toLong() + 1L, 1L, 16L, 0L)
                                }
                                copy.add(elem)
                            }
                            if (work > 0L) interpreter.chargeHostWork(work)
                        } else {
                            for (elem in raw) {
                                copy.add(elem)
                            }
                        }
                        shuffleListMetered(interpreter, copy, rng)
                        ListValue(copy, elemType, st)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "IntRange",
                    functionName = "random",
                    returnType = "Int",
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        val range = (receiver as KotlinValueHolder<*>).value as IntRange
                        val rng = unwrapRandom(interpreter, args[0], "IntRange.random")
                        range.random(rng)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "IntRange",
                    functionName = "randomOrNull",
                    returnType = "Int?",
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        val range = (receiver as KotlinValueHolder<*>).value as IntRange
                        val rng = unwrapRandom(interpreter, args[0], "IntRange.randomOrNull")
                        range.randomOrNull(rng)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "LongRange",
                    functionName = "random",
                    returnType = "Long",
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        val range = (receiver as KotlinValueHolder<*>).value as LongRange
                        val rng = unwrapRandom(interpreter, args[0], "LongRange.random")
                        range.random(rng)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "LongRange",
                    functionName = "randomOrNull",
                    returnType = "Long?",
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        val range = (receiver as KotlinValueHolder<*>).value as LongRange
                        val rng = unwrapRandom(interpreter, args[0], "LongRange.randomOrNull")
                        range.randomOrNull(rng)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "String",
                    functionName = "random",
                    returnType = "Char",
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        val s = receiver as String
                        val rng = unwrapRandom(interpreter, args[0], "String.random")
                        s.random(rng)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "String",
                    functionName = "randomOrNull",
                    returnType = "Char?",
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        val s = receiver as String
                        val rng = unwrapRandom(interpreter, args[0], "String.randomOrNull")
                        s.randomOrNull(rng)
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "Array<T>",
                    functionName = "random",
                    returnType = "T",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val arr = (receiver as KotlinValueHolder<*>).value as Array<Any?>
                        val rng = unwrapRandom(interpreter, args[0], "Array.random")
                        if (arr.isEmpty()) throw NoSuchElementException("Array is empty.")
                        arr[rng.nextInt(arr.size)]
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "Array<T>",
                    functionName = "randomOrNull",
                    returnType = "T?",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val arr = (receiver as KotlinValueHolder<*>).value as Array<Any?>
                        val rng = unwrapRandom(interpreter, args[0], "Array.randomOrNull")
                        if (arr.isEmpty()) null else arr[rng.nextInt(arr.size)]
                    },
                    position = RANDOM_POS,
                ),
                CustomFunctionDefinition(
                    receiverType = "Array<T>",
                    functionName = "shuffle",
                    returnType = "Unit",
                    typeParameters = listOf(TypeParameter("T", null)),
                    parameterTypes = listOf(CustomFunctionParameter("random", "Random")),
                    executable = { interpreter, receiver, args, _ ->
                        @Suppress("UNCHECKED_CAST")
                        val arr = (receiver as KotlinValueHolder<*>).value as Array<Any?>
                        val rng = unwrapRandom(interpreter, args[0], "Array.shuffle")
                        shuffleIndexedMetered(interpreter, arr.size, rng) { i, j ->
                            val tmp = arr[i]; arr[i] = arr[j]; arr[j] = tmp
                        }
                        Unit
                    },
                    position = RANDOM_POS,
                ),
            ) +
            arrayRandomFunctions<ByteArray>(
                "ByteArray", "Byte",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<ShortArray>(
                "ShortArray", "Short",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<IntArray>(
                "IntArray", "Int",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<LongArray>(
                "LongArray", "Long",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<FloatArray>(
                "FloatArray", "Float",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<DoubleArray>(
                "DoubleArray", "Double",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<BooleanArray>(
                "BooleanArray", "Boolean",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<CharArray>(
                "CharArray", "Char",
                sizeOf = { it.size },
                getAt = { a, i -> a[i] },
                swapAt = { a, i, j -> val t = a[i]; a[i] = a[j]; a[j] = t },
            ) +
            arrayRandomFunctions<UByteArrayStorage>(
                "UByteArray", "UByte",
                sizeOf = { it.data.size },
                getAt = { a, i -> a.data[i].toUByte() },
                swapAt = { a, i, j -> val t = a.data[i]; a.data[i] = a.data[j]; a.data[j] = t },
            ) +
            arrayRandomFunctions<UShortArrayStorage>(
                "UShortArray", "UShort",
                sizeOf = { it.data.size },
                getAt = { a, i -> a.data[i].toUShort() },
                swapAt = { a, i, j -> val t = a.data[i]; a.data[i] = a.data[j]; a.data[j] = t },
            ) +
            arrayRandomFunctions<UIntArrayStorage>(
                "UIntArray", "UInt",
                sizeOf = { it.data.size },
                getAt = { a, i -> a.data[i].toUInt() },
                swapAt = { a, i, j -> val t = a.data[i]; a.data[i] = a.data[j]; a.data[j] = t },
            ) +
            arrayRandomFunctions<ULongArrayStorage>(
                "ULongArray", "ULong",
                sizeOf = { it.data.size },
                getAt = { a, i -> a.data[i].toULong() },
                swapAt = { a, i, j -> val t = a.data[i]; a.data[i] = a.data[j]; a.data[j] = t },
            )
}
