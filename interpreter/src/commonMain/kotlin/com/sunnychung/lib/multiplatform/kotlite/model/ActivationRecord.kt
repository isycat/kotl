package com.sunnychung.lib.multiplatform.kotlite.model

class ActivationRecord(
    val functionFullQualifiedName: String?,
    val scopeType: ScopeType,
    val callPosition: SourcePosition,
    val isFunctionCall: Boolean,
    private val parent: ActivationRecord?,
    private val scopeLevel: Int,
    val countsTowardCallDepth: Boolean = isFunctionCall,
) {
    val symbolTable: SymbolTable = SymbolTable(
        scopeLevel = scopeLevel,
        scopeName = functionFullQualifiedName ?: "<anonymous>",
        scopeType = scopeType,
        parentScope = parent?.symbolTable
    )
}
