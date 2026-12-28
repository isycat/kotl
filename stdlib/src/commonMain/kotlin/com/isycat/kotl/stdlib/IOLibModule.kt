package com.isycat.kotl.stdlib

import com.isycat.kotl.model.BindingContract
import com.isycat.kotl.model.BindingEffect
import com.isycat.kotl.model.CustomFunctionDefinition
import com.isycat.kotl.model.CustomFunctionParameter
import com.isycat.kotl.model.ExtensionProperty
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.LibraryModule
import com.isycat.kotl.model.ProvidedClassDefinition
import com.isycat.kotl.model.SandboxDisposition
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.model.UnitValue

open class IOLibModule : LibraryModule("IO") {
    override val classes: List<ProvidedClassDefinition> = emptyList()

    override val properties: List<ExtensionProperty> = emptyList()

    override val globalProperties: List<GlobalProperty> = emptyList()

    private val outputContract = BindingContract(
        id = "stdlib.io.output",
        effects = setOf(BindingEffect.WRITE_OUTPUT),
        sandboxDisposition = SandboxDisposition.METERED,
    )

    override val functions: List<CustomFunctionDefinition> = listOf(
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "println",
            returnType = "Unit",
            parameterTypes = emptyList(),
            executable = { interpreter, receiver, args, typeArgs ->
                interpreter.chargeOutput("\n")
                outputToConsole("\n")
                UnitValue
            },
            position = SourcePosition(name, 1, 1),
        ).withContract(outputContract),
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "println",
            returnType = "Unit",
            parameterTypes = listOf(CustomFunctionParameter("message", "Any?")),
            executable = { interpreter, receiver, args, typeArgs ->
                val message = args[0]
                val rendered = "${message.convertToString()}\n"
                interpreter.chargeOutput(rendered)
                outputToConsole(rendered)
                UnitValue
            },
            position = SourcePosition(name, 1, 1),
        ).withContract(outputContract),
        CustomFunctionDefinition(
            receiverType = null,
            functionName = "print",
            returnType = "Unit",
            parameterTypes = listOf(CustomFunctionParameter("message", "Any?")),
            executable = { interpreter, receiver, args, typeArgs ->
                val message = args[0]
                val rendered = message.convertToString()
                interpreter.chargeOutput(rendered)
                outputToConsole(rendered)
                UnitValue
            },
            position = SourcePosition(name, 2, 1),
        ).withContract(outputContract),
    )

    open fun outputToConsole(output: String) {
        print(output)
    }
}
