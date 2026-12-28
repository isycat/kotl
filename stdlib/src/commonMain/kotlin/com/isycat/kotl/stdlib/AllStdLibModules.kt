package com.isycat.kotl.stdlib

import com.isycat.kotl.model.MultipleLibModules

class AllStdLibModules(outputToConsoleFunction: (String) -> Unit = { print(it) }) : MultipleLibModules(
    name = "AllStdlib",
    modules = listOf(
        CoreLibModule(),
        NumbersLibModule(),
        object : IOLibModule() {
            override fun outputToConsole(output: String) {
                outputToConsoleFunction(output)
            }
        },
        CollectionsLibModule(),
        TextLibModule(),
        RegexLibModule(),
        MathLibModule(),
        ByteLibModule(),
        RangeLibModule(),
        ArrayLibModule(),
        StringBuilderLibModule(),
        ResultLibModule(),
        RandomLibModule(),
    )
)
