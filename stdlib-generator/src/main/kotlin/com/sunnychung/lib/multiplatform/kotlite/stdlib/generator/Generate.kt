package com.sunnychung.lib.multiplatform.kotlite.stdlib.generator

import java.io.File

/** What a module's generated delegations need beyond its declarations: imports, and type aliases to resolve. */
data class KotliteModuleConfig(
    val imports: List<String> = emptyList(),
    val typeAliases: Map<String, String> = emptyMap(),
)

private const val STDLIB = "com.sunnychung.lib.multiplatform.kotlite.stdlib"

private val CONFIGS = mapOf(
    "Regex" to KotliteModuleConfig(imports = listOf("$STDLIB.regex.RegexClass", "$STDLIB.regex.RegexValue")),
    "Collections" to KotliteModuleConfig(
        imports = listOf(
            "MutableListValue", "MapValue", "MutableMapValue", "MapEntryIterator", "MapEntryValue", "SetValue",
            "MutableSetValue", "wrap", "MutableListClass", "MapClass", "MutableMapClass", "MapEntryClass", "SetClass",
            "MutableSetClass",
        ).map { "$STDLIB.collections.$it" },
        typeAliases = mapOf("MapEntry<K, V>" to "Map.Entry<K, V>"),
    ),
    "Core" to KotliteModuleConfig(),
    "Math" to KotliteModuleConfig(imports = listOf("kotlin.math.*")),
    "Byte" to KotliteModuleConfig(imports = listOf("$STDLIB.byte.ByteArrayValue", "$STDLIB.byte.wrap", "$STDLIB.collections.SetValue")),
    "Range" to KotliteModuleConfig(
        imports = listOf(
            "ClosedRangeValue", "OpenEndRangeValue", "IntProgressionValue", "IntRangeValue", "LongProgressionValue", "LongRangeValue",
        ).map { "$STDLIB.range.$it" },
    ),
)

/** Writes `Abstract<Name>LibModule.kt` into the second argument's folder for each `<Name>.kt` in the first's. */
fun main(args: Array<String>) {
    val (headers, output) = args.map(::File)
    output.deleteRecursively()
    output.mkdirs()
    headers.listFiles { file -> file.extension == "kt" }.orEmpty().sortedBy { it.name }.forEach { header ->
        val name = header.nameWithoutExtension
        val code = StdLibDelegationCodeGenerator(
            name = name,
            code = header.readText(),
            outputPackage = STDLIB,
            config = CONFIGS[name] ?: KotliteModuleConfig(),
        ).generate()
        File(output, "Abstract${name}LibModule.kt").writeText(code)
    }
}
