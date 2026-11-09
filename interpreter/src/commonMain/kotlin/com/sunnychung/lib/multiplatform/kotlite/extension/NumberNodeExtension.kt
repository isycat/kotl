package com.sunnychung.lib.multiplatform.kotlite.extension

import com.sunnychung.lib.multiplatform.kotlite.model.ASTNode
import com.sunnychung.lib.multiplatform.kotlite.model.DataType
import com.sunnychung.lib.multiplatform.kotlite.model.IntegerNode
import com.sunnychung.lib.multiplatform.kotlite.model.PrimitiveTypeName
import com.sunnychung.lib.multiplatform.kotlite.model.UnaryOpNode

/** The signed value an integer literal writes, as `4` or `-4`; null for anything else. */
fun integerLiteralOf(valueNode: ASTNode?): Int? = when (valueNode) {
    is IntegerNode -> valueNode.value
    is UnaryOpNode -> (valueNode.node as? IntegerNode)?.value?.let { value ->
        when (valueNode.operator) {
            "+" -> value
            "-" -> -value
            else -> null
        }
    }
    else -> null
}

fun isValidIntegerLiteralAssignToByte(valueNode: ASTNode?, subjectType: DataType): Boolean {
    if (!(subjectType isPrimitiveTypeOf PrimitiveTypeName.Byte)) return false
    return integerLiteralOf(valueNode)?.let { it in Byte.MIN_VALUE..Byte.MAX_VALUE } == true
}

/** Whether [valueNode] is an integer literal a `Long` takes as Kotlin types it: `val count: Long = 4`. */
fun isValidIntegerLiteralAssignToLong(valueNode: ASTNode?, subjectType: DataType): Boolean =
    subjectType isPrimitiveTypeOf PrimitiveTypeName.Long && integerLiteralOf(valueNode) != null
