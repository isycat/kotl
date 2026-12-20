package com.sunnychung.lib.multiplatform.kotlite.util

import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.model.ClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.ClassModifier
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionDeclarationNode
import com.sunnychung.lib.multiplatform.kotlite.model.FunctionModifier
import com.sunnychung.lib.multiplatform.kotlite.model.SemanticAnalyzerSymbolTable
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition

class ClassSemanticAnalyzer(val symbolTable: SemanticAnalyzerSymbolTable, val position: SourcePosition, val classDefinition: ClassDefinition) {

    private var hasAbstractMembers = false
    private val abstractMemberNames = mutableListOf<String>()

    private val classMemberResolver = ClassMemberResolver.create(symbolTable, classDefinition, null)!!

    private fun isSubtypeOf(sub: ClassDefinition, sup: ClassDefinition): Boolean {
        if (sub.fullQualifiedName == sup.fullQualifiedName) return true
        if (sup.fullQualifiedName == "Any") return true
        return sub.isSubclassOf(sup)
    }

    private fun collectAllTypes(): List<ClassDefinition> {
        val result = mutableListOf<ClassDefinition>()
        val visited = mutableSetOf<String>()
        fun visitType(clazz: ClassDefinition) {
            if (!visited.add(clazz.fullQualifiedName)) return
            result += clazz
            clazz.superClass?.let { visitType(it) }
            clazz.superInterfaces.forEach { visitType(it) }
        }
        visitType(classDefinition)
        return result
    }

    /**
     * This function assumes all member FunctionDeclarationNode#visit() and
     * corresponding ClassDeclarationNode#visit() have been called
     */
    @Throws(SemanticException::class)
    fun check() {
        val allTypes = collectAllTypes()
        checkMethods(allTypes)
        checkProperties(allTypes)

        if (hasAbstractMembers && !classDefinition.isInterface && ClassModifier.abstract !in classDefinition.modifiers) {
            val detail = abstractMemberNames.firstOrNull()?.let { " (missing implementation for `$it`)" } ?: ""
            throw SemanticException(position, "Class ${classDefinition.fullQualifiedName} must be marked as abstract, because it contains an abstract member$detail")
        }
    }

    private data class MethodEntry(
        val owner: ClassDefinition,
        val func: FunctionDeclarationNode,
        val isAbstract: Boolean,
    )

    private fun checkMethods(allTypes: List<ClassDefinition>) {
        val entriesBySig = linkedMapOf<String, MutableList<MethodEntry>>()
        for (owner in allTypes) {
            for (func in owner.getMemberFunctionsDeclaredInThisClass().values) {
                val resolvedFunc = classMemberResolver.resolveTypes(func, owner.fullQualifiedName)
                val paramSig = resolvedFunc.resolvedValueParameterTypes.joinToString(",") { p ->
                    val pType = p.declaredType ?: p.type
                    val expanded = try {
                        symbolTable.expandUserTypeAlias(pType)
                    } catch (_: Throwable) {
                        pType
                    }
                    expanded.descriptiveName()
                }
                val sigKey = "${func.name}($paramSig)"
                val isAbstract = FunctionModifier.abstract in func.modifiers || func.body == null
                entriesBySig.getOrPut(sigKey) { mutableListOf() } += MethodEntry(owner, func, isAbstract)
            }
        }

        for ((_, entries) in entriesBySig) {
            val ownEntry = entries.firstOrNull { it.owner.fullQualifiedName == classDefinition.fullQualifiedName }
            if (ownEntry != null) {
                if (ownEntry.isAbstract) {
                    hasAbstractMembers = true
                    abstractMemberNames += ownEntry.func.name
                }
                continue
            }

            val maximal = entries.filter { e ->
                entries.none { other ->
                    other.owner.fullQualifiedName != e.owner.fullQualifiedName && isSubtypeOf(other.owner, e.owner)
                }
            }
            val concreteMax = maximal.filter { !it.isAbstract }
            val abstractMax = maximal.filter { it.isAbstract }

            when {
                concreteMax.size > 1 -> {
                    val sources = concreteMax.map { it.owner.fullQualifiedName }.distinct().joinToString(" and ")
                    throw SemanticException(
                        position,
                        "Class `${classDefinition.fullQualifiedName}` inherits conflicting defaults for `${entries.first().func.name}` from $sources; override explicitly",
                    )
                }
                concreteMax.size == 1 -> {
                    val concrete = concreteMax.single()
                    if (concrete.owner.isInterface && abstractMax.isNotEmpty()) {
                        val sources = (listOf(concrete.owner.fullQualifiedName) + abstractMax.map { it.owner.fullQualifiedName }).distinct().joinToString(" and ")
                        throw SemanticException(
                            position,
                            "Class `${classDefinition.fullQualifiedName}` inherits conflicting defaults for `${entries.first().func.name}` from $sources; override explicitly",
                        )
                    }
                }
                else -> {
                    if (abstractMax.isNotEmpty()) {
                        hasAbstractMembers = true
                        abstractMemberNames += entries.first().func.name
                    }
                }
            }
        }
    }

    private data class PropertyEntry(
        val owner: ClassDefinition,
        val name: String,
        val isAbstract: Boolean,
    )

    private fun checkProperties(allTypes: List<ClassDefinition>) {
        val entriesByName = linkedMapOf<String, MutableList<PropertyEntry>>()
        for (owner in allTypes) {
            for (propName in owner.getDeclaredMemberPropertyTypes().keys) {
                val isAbstract = owner.isAbstractProperty(propName)
                entriesByName.getOrPut(propName) { mutableListOf() } += PropertyEntry(owner, propName, isAbstract)
            }
        }

        for ((propName, entries) in entriesByName) {
            val ownEntry = entries.firstOrNull { it.owner.fullQualifiedName == classDefinition.fullQualifiedName }
            if (ownEntry != null) {
                if (ownEntry.isAbstract) {
                    hasAbstractMembers = true
                    abstractMemberNames += propName
                }
                continue
            }

            val maximal = entries.filter { e ->
                entries.none { other ->
                    other.owner.fullQualifiedName != e.owner.fullQualifiedName && isSubtypeOf(other.owner, e.owner)
                }
            }
            val concreteMax = maximal.filter { !it.isAbstract }
            val abstractMax = maximal.filter { it.isAbstract }

            when {
                concreteMax.size > 1 -> {
                    val sources = concreteMax.map { it.owner.fullQualifiedName }.distinct().joinToString(" and ")
                    throw SemanticException(
                        position,
                        "Class `${classDefinition.fullQualifiedName}` inherits conflicting defaults for `$propName` from $sources; override explicitly",
                    )
                }
                concreteMax.size == 1 -> {
                    val concrete = concreteMax.single()
                    if (concrete.owner.isInterface && abstractMax.isNotEmpty()) {
                        val sources = (listOf(concrete.owner.fullQualifiedName) + abstractMax.map { it.owner.fullQualifiedName }).distinct().joinToString(" and ")
                        throw SemanticException(
                            position,
                            "Class `${classDefinition.fullQualifiedName}` inherits conflicting defaults for `$propName` from $sources; override explicitly",
                        )
                    }
                }
                else -> {
                    if (abstractMax.isNotEmpty()) {
                        hasAbstractMembers = true
                        abstractMemberNames += propName
                    }
                }
            }
        }
    }
}
