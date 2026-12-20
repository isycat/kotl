package com.sunnychung.lib.multiplatform.kotlite.stdlib

import com.sunnychung.lib.multiplatform.kotlite.model.BindingContract
import com.sunnychung.lib.multiplatform.kotlite.model.BindingEffect
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxDisposition
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue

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
