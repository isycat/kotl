package com.isycat.kotl.stdlib

import com.isycat.kotl.model.DoubleValue
import com.isycat.kotl.model.GlobalProperty
import com.isycat.kotl.model.SourcePosition
import kotlin.math.E
import kotlin.math.PI

class MathLibModule : AbstractMathLibModule() {
    override val globalProperties: List<GlobalProperty> = super.globalProperties +
        listOf(
            GlobalProperty(
                position = SourcePosition("Math", 1, 1),
                declaredName = "E",
                type = "Double",
                isMutable = false,
                getter = { interpreter -> DoubleValue(E, interpreter.symbolTable()) },
            ),

            GlobalProperty(
                position = SourcePosition("Math", 1, 1),
                declaredName = "PI",
                type = "Double",
                isMutable = false,
                getter = { interpreter -> DoubleValue(PI, interpreter.symbolTable()) },
            ),
        )
}
