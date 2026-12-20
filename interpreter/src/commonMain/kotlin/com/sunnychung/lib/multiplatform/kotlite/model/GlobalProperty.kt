package com.sunnychung.lib.multiplatform.kotlite.model

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.annotation.ModifyByAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.IdentifierClassifier
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer

class GlobalProperty(
    val position: SourcePosition,
    val declaredName: String,
    val type: String,
    val isMutable: Boolean,
    val getter: ((interpreter: Interpreter) -> RuntimeValue)? = null,
    val setter: ((interpreter: Interpreter, value: RuntimeValue) -> Unit)? = null,
) {
    internal var typeNode: TypeNode? = null

    init {
        if (getter == null && setter == null) {
            throw IllegalArgumentException("Missing getter or setter")
        }
        if (!isMutable && getter == null) {
            throw IllegalArgumentException("Missing getter")
        }
        typeNode = Parser(Lexer(position.filename, type)).type()
    }

    internal @ModifyByAnalyzer var transformedName: String? = null
    internal var dataType: DataType? = null
    internal var interpreter: Interpreter? = null
    internal lateinit var accessor: RuntimeValueAccessor
        private set

    var contract: BindingContract? = null
        internal set

    fun withContract(contract: BindingContract): GlobalProperty =
        copyDescriptor().also { it.contract = contract }

    internal fun copyDescriptor(): GlobalProperty = GlobalProperty(
        position = position,
        declaredName = declaredName,
        type = type,
        isMutable = isMutable,
        getter = getter,
        setter = setter,
    ).also {
        it.contract = contract
        it.transformedName = transformedName
    }

    fun attachToSemanticAnalyzer(semanticAnalyzer: SemanticAnalyzer) {
        with (semanticAnalyzer) {
            generateTransformedName()
            dataType = currentScope.assertToDataType(typeNode!!)
            currentScope.registerTransformedSymbol(
                position = position,
                identifierClassifier = IdentifierClassifier.Property,
                transformedName = transformedName!!,
                originalName = declaredName,
            )
        }
        accessor = createAccessor(boundInterpreter = null, resolvedType = dataType!!)
    }

    fun attachToInterpreter(interpreter: Interpreter) {
        val resolvedType = interpreter.symbolTable().assertToDataType(typeNode!!)
        interpreter.symbolTable().registerTransformedSymbol(
            position = position,
            identifierClassifier = IdentifierClassifier.Property,
            transformedName = transformedName!!,
            originalName = declaredName,
        )
        // Return/store a per-interpreter accessor without mutating shared library state across interpreters.
        accessor = createAccessor(boundInterpreter = interpreter, resolvedType = resolvedType)
    }

    internal fun createInterpreterAccessor(interpreter: Interpreter): RuntimeValueAccessor {
        val resolvedType = interpreter.symbolTable().assertToDataType(typeNode!!)
        interpreter.symbolTable().registerTransformedSymbol(
            position = position,
            identifierClassifier = IdentifierClassifier.Property,
            transformedName = transformedName!!,
            originalName = declaredName,
        )
        return createAccessor(boundInterpreter = interpreter, resolvedType = resolvedType)
    }

    private fun createAccessor(boundInterpreter: Interpreter?, resolvedType: DataType): RuntimeValueAccessor =
        object : RuntimeValueAccessor {
            override val type: DataType = resolvedType

            override fun assign(z: Interpreter?, value: RuntimeValue) {
                if (value is SemanticDummyRuntimeValue) return
                val target = z ?: boundInterpreter ?: return
                setter?.invoke(target, value)
                    ?: throw NotImplementedError("Setter is not implemented for the global property `$declaredName`")
            }

            override fun read(z: Interpreter?): RuntimeValue {
                val target = z ?: boundInterpreter
                    ?: throw IllegalStateException("Global property `$declaredName` is not attached to an interpreter")
                return getter?.invoke(target)
                    ?: throw NotImplementedError("Getter is not implemented for the global property `$declaredName`")
            }
        }
}
