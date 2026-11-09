package com.sunnychung.lib.multiplatform.kotlite.model

/**
 * The parameter each argument of a call goes to, as Kotlin matches them: a named argument to the parameter of its name;
 * a lambda written last to the last parameter, where that parameter does not take the arguments around it; every other
 * argument by its position, those from the vararg parameter's position on to the vararg, which takes any number of
 * them (parameters after a vararg are passed by name or, the last one, as a lambda written last). An argument that names
 * no parameter maps to -1.
 */
fun argumentParameters(
    argumentNames: List<String?>,
    isLastArgumentLambda: Boolean,
    parameterNames: List<String>,
    varargIndex: Int,
): IntArray = IntArray(argumentNames.size) { i ->
    val name = argumentNames[i]
    when {
        name != null -> parameterNames.indexOf(name)
        i == argumentNames.lastIndex && isLastArgumentLambda && parameterNames.lastIndex != varargIndex -> parameterNames.lastIndex
        varargIndex in 0..i -> varargIndex
        else -> i
    }
}

/** The position of the vararg parameter among [parameters], or -1. */
fun varargIndexOf(parameters: List<FunctionValueParameterNode>): Int =
    parameters.indexOfFirst { FunctionValueParameterModifier.vararg in it.modifiers }
