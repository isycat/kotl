package com.isycat.kotl.model

import com.isycat.kotl.Interpreter
import com.isycat.kotl.Parser
import com.isycat.kotl.SemanticAnalyzer
import com.isycat.kotl.annotation.ModifyByAnalyzer
import com.isycat.kotl.error.IdentifierClassifier
import com.isycat.kotl.lexer.Lexer

class GlobalProperty(
    val position: SourcePosition,
    val declaredName: String,
    val type: String,
    val isMutable: Boolean,
    val getter: ((interpreter: Interpreter) -> Any?)? = null,
    val setter: ((interpreter: Interpreter, value: Any?) -> Unit)? = null,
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
        // Return/store a per-interpreter accessor without mutating shared library state across interpreters.
        accessor = createAccessor(boundInterpreter = interpreter, resolvedType = resolvedType)
    }

    internal fun createInterpreterAccessor(interpreter: Interpreter): RuntimeValueAccessor {
        val resolvedType = interpreter.symbolTable().assertToDataType(typeNode!!)
        return createAccessor(boundInterpreter = interpreter, resolvedType = resolvedType)
    }

    private fun createAccessor(boundInterpreter: Interpreter?, resolvedType: DataType): RuntimeValueAccessor =
        object : RuntimeValueAccessor {
            override val type: DataType = resolvedType

            override fun assign(z: Interpreter?, value: Any?) {
                if (value is SemanticDummyRuntimeValue) return
                val target = z ?: boundInterpreter ?: return
                val fn = setter
                    ?: throw NotImplementedError("Setter is not implemented for the global property `$declaredName`")
                target.invokeHostGlobalSetter(value, fn)
            }

            override fun read(z: Interpreter?): Any? {
                val target = z ?: boundInterpreter
                    ?: throw IllegalStateException("Global property `$declaredName` is not attached to an interpreter")
                val fn = getter
                    ?: throw NotImplementedError("Getter is not implemented for the global property `$declaredName`")
                return target.invokeHostGlobalGetter(fn)
            }
        }
}
