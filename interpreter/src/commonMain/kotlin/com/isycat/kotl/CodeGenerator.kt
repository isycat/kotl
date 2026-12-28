package com.isycat.kotl

import com.isycat.kotl.extension.emptyToNull
import com.isycat.kotl.model.ASTNode
import com.isycat.kotl.model.AsOpNode
import com.isycat.kotl.model.AssignmentNode
import com.isycat.kotl.model.BinaryOpNode
import com.isycat.kotl.model.DeclarationsNode
import com.isycat.kotl.model.BlockNode
import com.isycat.kotl.model.BooleanNode
import com.isycat.kotl.model.BreakNode
import com.isycat.kotl.model.CatchNode
import com.isycat.kotl.model.CharNode
import com.isycat.kotl.model.ClassDeclarationNode
import com.isycat.kotl.model.ClassInstanceInitializerNode
import com.isycat.kotl.model.ClassMemberReferenceNode
import com.isycat.kotl.model.ClassParameterNode
import com.isycat.kotl.model.ClassPrimaryConstructorNode
import com.isycat.kotl.model.ContinueNode
import com.isycat.kotl.model.DoWhileNode
import com.isycat.kotl.model.DoubleNode
import com.isycat.kotl.model.FloatNode
import com.isycat.kotl.model.UIntNode
import com.isycat.kotl.model.ULongNode
import com.isycat.kotl.model.ElvisOpNode
import com.isycat.kotl.model.EnumEntryNode
import com.isycat.kotl.model.ForNode
import com.isycat.kotl.model.FunctionCallArgumentNode
import com.isycat.kotl.model.FunctionCallNode
import com.isycat.kotl.model.FunctionDeclarationNode
import com.isycat.kotl.model.FunctionTypeNode
import com.isycat.kotl.model.FunctionValueParameterNode
import com.isycat.kotl.model.IfNode
import com.isycat.kotl.model.ImportDirectiveNode
import com.isycat.kotl.model.IndexOpNode
import com.isycat.kotl.model.InfixFunctionCallNode
import com.isycat.kotl.model.IntegerNode
import com.isycat.kotl.model.KotlinFileNode
import com.isycat.kotl.model.LabelNode
import com.isycat.kotl.model.LambdaLiteralNode
import com.isycat.kotl.model.LongNode
import com.isycat.kotl.model.ModuleProgramNode
import com.isycat.kotl.model.NavigationNode
import com.isycat.kotl.model.NullNode
import com.isycat.kotl.model.PackageHeaderNode
import com.isycat.kotl.model.CallableReferenceNode
import com.isycat.kotl.model.DestructuringDeclarationNode
import com.isycat.kotl.model.KPropertyNode
import com.isycat.kotl.model.PropertyAccessorsNode
import com.isycat.kotl.model.PropertyDeclarationNode
import com.isycat.kotl.model.ReturnNode
import com.isycat.kotl.model.ScriptNode
import com.isycat.kotl.model.SecondaryConstructorNode
import com.isycat.kotl.model.StringFieldIdentifierNode
import com.isycat.kotl.model.StringLiteralNode
import com.isycat.kotl.model.StringNode
import com.isycat.kotl.model.ThrowNode
import com.isycat.kotl.model.TryNode
import com.isycat.kotl.model.TypeAliasDeclarationNode
import com.isycat.kotl.model.TypeNode
import com.isycat.kotl.model.TypeParameterNode
import com.isycat.kotl.model.UnaryOpNode
import com.isycat.kotl.model.ValueNode
import com.isycat.kotl.model.ValueParameterDeclarationNode
import com.isycat.kotl.model.VariableReferenceNode
import com.isycat.kotl.model.WhenConditionNode
import com.isycat.kotl.model.WhenEntryNode
import com.isycat.kotl.model.WhenNode
import com.isycat.kotl.model.WhenSubjectNode
import com.isycat.kotl.model.WhileNode

open class CodeGenerator(protected val node: ASTNode, val isPrintDebugInfo: Boolean = false) {
    var indentLevel = 0

    fun generateCode(): String {
        return node.generate()
    }

    fun debug(s: String): String {
        return if (isPrintDebugInfo) s else ""
    }

    protected fun indent() = " ".repeat(indentLevel * 4)

    protected fun ASTNode.generate(): String
        = when (this) {
            is StringFieldIdentifierNode -> this.generate()
            is AssignmentNode -> this.generate()
            is BinaryOpNode -> this.generate()
            is BlockNode -> this.generate()
            is BooleanNode -> this.generate()
            is CharNode -> this.generate()
            is BreakNode -> this.generate()
            is ClassDeclarationNode -> this.generate()
            is ClassInstanceInitializerNode -> this.generate()
            is ClassMemberReferenceNode -> this.generate()
            is ClassParameterNode -> this.generate()
            is ClassPrimaryConstructorNode -> this.generate()
            is ContinueNode -> this.generate()
            is DoubleNode -> this.generate()
            is FloatNode -> this.generate()
            is FunctionCallArgumentNode -> this.generate()
            is FunctionCallNode -> this.generate()
            is FunctionDeclarationNode -> this.generate()
            is FunctionValueParameterNode -> this.generate()
            is IfNode -> this.generate()
            is IntegerNode -> this.generate()
            is LongNode -> this.generate()
            is UIntNode -> this.generate()
            is ULongNode -> this.generate()
            is NavigationNode -> this.generate()
            is NullNode -> this.generate()
            is KPropertyNode -> "::$name"
            is DestructuringDeclarationNode -> (listOf(holder) + parts).joinToString("\n") { it.generate() }
            is DeclarationsNode -> nodes.joinToString("\n") { it.generate() }
            is TypeAliasDeclarationNode -> "typealias $name = ${targetType.generate()}"
            is SecondaryConstructorNode -> "constructor(${valueParameters.joinToString(", ") { it.generate() }})"
            is CallableReferenceNode -> "${receiver?.name.orEmpty()}::$name"
            is PropertyDeclarationNode -> this.generate()
            is ReturnNode -> this.generate()
            is ScriptNode -> this.generate()
            is FunctionTypeNode -> this.generate()
            is TypeNode -> this.generate()
            is TypeParameterNode -> this.generate()
            is UnaryOpNode -> this.generate()
            is VariableReferenceNode -> this.generate()
            is WhileNode -> this.generate()
            is DoWhileNode -> this.generate()
            is PropertyAccessorsNode -> TODO()
            is ValueNode -> TODO()
            is StringLiteralNode -> this.generate()
            is StringNode -> this.generate()
            is LambdaLiteralNode -> this.generate()
            is AsOpNode -> this.generate()
            is IndexOpNode -> this.generate()
            is InfixFunctionCallNode -> this.generate()
            is ElvisOpNode -> this.generate()
            is ThrowNode -> this.generate()
            is CatchNode -> this.generate()
            is TryNode -> this.generate()
            is WhenConditionNode -> this.generate()
            is WhenEntryNode -> this.generate()
            is WhenNode -> this.generate()
            is WhenSubjectNode -> this.generate()
            is LabelNode -> this.generate()
            is EnumEntryNode -> this.generate()
            is ForNode -> this.generate()
            is ValueParameterDeclarationNode -> this.generate()
            is PackageHeaderNode -> "package $fqName"
            is ImportDirectiveNode -> "import $fqName${if (isStar) ".*" else ""}${alias?.let { " as $it" }.orEmpty()}"
            is KotlinFileNode -> buildString {
                packageHeader?.let { append(it.generate()).append("\n") }
                imports.forEach { append(it.generate()).append("\n") }
                declarations.forEach { append(it.generate()).append("\n") }
            }
            is ModuleProgramNode -> files.joinToString("\n") { it.generate() }
    }

    protected fun AssignmentNode.generate()
        = "${subject.generate()} $operator ${value.generate()}"

    protected fun BinaryOpNode.generate()
        = "(${node1.generate()} $operator ${node2.generate()})"

    protected fun BlockNode.generate()
        = run {
            ++indentLevel
            val s = "{\n${statements.joinToString("") { "${indent()}${it.generate()}\n" }}"
            --indentLevel
            "$s${indent()}}"
        }

    protected fun BooleanNode.generate() = "$value"

    protected fun CharNode.generate() = "'${if (value in setOf('\\', '\'')) "\\$value" else "$value" }'"

    protected fun BreakNode.generate() = "break"

    protected fun ClassDeclarationNode.generate()
        = "${modifiers.joinToString("") { "$it " }}${if (isInterface) "interface" else "class"} $name" +
            (typeParameters.emptyToNull()?.let { parameters -> "<${parameters.joinToString(", ") {it.generate()}}> " } ?: " ") +
            (primaryConstructor?.let { "${it.generate()} " } ?: "") +
            (superInvocations?.let { ": ${it.joinToString(", ") { it.generate()} } " } ?: "") +
            "{\n" + buildString {
                ++indentLevel
                if (enumEntries.isNotEmpty()) {
                    append(indent())
                    append(enumEntries.joinToString(", ") { it.generate() })
                    append(";\n")
                }
                append(declarations.joinToString("") { "${indent()}${it.generate()}\n" })
                --indentLevel
                append(indent(), "}")
            }

    protected fun ClassInstanceInitializerNode.generate()
        = "init ${block.generate()}"

    protected fun ClassMemberReferenceNode.generate() = name

    protected fun ClassParameterNode.generate() = (if (isProperty) {
        if (isMutable) "var " else "val "
    } else "") + parameter.generate() + (if (isPrintDebugInfo) "<$transformedRefNameInBody>" else "")

    protected fun ClassPrimaryConstructorNode.generate()
        = "constructor(" + parameters.joinToString(", ") { it.generate() } + ")"

    protected fun ContinueNode.generate() = "continue"

    protected fun DoubleNode.generate() = "$value"
    protected fun FloatNode.generate() = "${value}f"

    protected fun FunctionCallArgumentNode.generate()
        = (name?.let { "$name = " } ?: "") + value.generate()

    protected fun FunctionCallNode.generate()
        = "${function.generate()}${debug("<f:$functionRefName>")}${if (typeArguments.isNotEmpty()) "<${typeArguments.joinToString(", ") { it.descriptiveName() }}>" else ""}(${arguments.joinToString(", ") { it.generate() }})"

    protected fun FunctionDeclarationNode.generate()
        = "${modifiers.joinToString("") { "$it " }}fun ${if (typeParameters.isNotEmpty()) "<${typeParameters.joinToString(", ") {it.generate()}}> " else ""}${receiver?.let { it.generate() + "." } ?: ""}${transformedRefName ?: name}(${valueParameters.joinToString(", ") { it.generate() }}): ${(returnType as ASTNode).generate()}${body?.let { " ${it.generate()}" } ?: ""}"

    protected fun FunctionValueParameterNode.generate()
        = "${modifiers.joinToString("") { "$it " }}$name${if (isPrintDebugInfo) "<$transformedRefName>" else ""}: ${(type as ASTNode).generate()}${defaultValue?.let { " = ${it.generate()}" } ?: ""}"

    protected fun IfNode.generate()
        = "if (${condition.generate()}) ${trueBlock?.let { it.generate() } ?: ";"}${falseBlock?.let { " else ${it.generate()}" } ?: ""}"

    protected fun IntegerNode.generate() = "$value"
    protected fun LongNode.generate() = "${value}L"
    protected fun UIntNode.generate() = "${value}u"
    protected fun ULongNode.generate() = "${value}uL"

    protected fun NavigationNode.generate() = "${subject.generate()}$operator${member.generate()}"

    protected fun NullNode.generate() = "null"

    protected fun PropertyDeclarationNode.generate()
        = "${if (isMutable) "var" else "val"} $name<$transformedRefName>: ${(type as ASTNode).generate()}${initialValue?.let { " = ${it.generate()}" } ?: ""}${delegate?.let { " by ${it.generate()}" } ?: ""}" +
            (accessors?.getter?.let { "\nget() ${it.generate()}" } ?: "" )+
            (accessors?.setter?.let { "\nset() ${it.generate()}" } ?: "")

    protected fun ReturnNode.generate()
        = "return${if (returnToLabel.isNotEmpty()) "@$returnToLabel" else ""}${value?.let { " ${it.generate()}" } ?: ""}"

    protected fun ScriptNode.generate()
        = nodes.joinToString("") { "${it.generate()}\n" }

    protected fun FunctionTypeNode.generate(): String
        = "${receiverType?.let { "${(it as ASTNode).generate()}." } ?: ""}(${parameterTypes!!.joinToString(", ") {(it as ASTNode).generate()}}) -> ${(returnType as ASTNode).generate()}"

    protected fun TypeNode.generate(): String
        = "$name${arguments?.let { "<${it.joinToString(", ") { (it as ASTNode).generate() }}>" } ?: ""}${if (isNullable) "?" else ""}"

    protected fun TypeParameterNode.generate(): String
        = "$name${typeUpperBound?.let { " : ${it.generate()}" } ?: ""}"

    protected fun UnaryOpNode.generate()
        = "$operator(${node?.let { it.generate() } ?: " "})"

    protected fun VariableReferenceNode.generate()
        = "${ownerRef?.let { "${it.ownerRefName}." } ?: ""}$variableName${debug("<r:$transformedRefName>")}"

    protected fun WhileNode.generate()
        = "while (${condition.generate()})${body?.let { " ${it.generate()}" } ?: ";"}"

    protected fun DoWhileNode.generate()
        = "do ${body?.generate() ?: ""} while (${condition.generate()})"

    protected fun StringNode.generate()
        = "\"${nodes.joinToString("") {
            if (it is StringLiteralNode) {
                it.generate()
            } else {
                "\${${it.generate()}}"
            }
        }}\""

    protected fun StringLiteralNode.generate() = content

    protected fun StringFieldIdentifierNode.generate(): String = (this as VariableReferenceNode).generate()

    protected fun LambdaLiteralNode.generate()
        = debug("<p=${accessedRefs!!.properties}; f=${accessedRefs!!.functions}; c=${accessedRefs!!.classes}>") +
            "${label?.generate() ?: ""}{${valueParameters.joinToString(", ") {it.generate()}}${if (valueParameters.isNotEmpty()) " ->" else ""}\n" +
            run {
                ++indentLevel
                val s = body.statements.joinToString("") { "${indent()}${it.generate()}\n" }
                --indentLevel
                s
            } +
            "${indent()}}"

    protected fun AsOpNode.generate() = "(${expression.generate()} as${if (isNullable) "?" else ""} ${type.generate()})"

    protected fun IndexOpNode.generate() = "${subject.generate()}[${arguments.joinToString(", ") { it.generate() }}]"

    protected fun InfixFunctionCallNode.generate() = "${node1.generate()} $functionName ${node2.generate()}"

    protected fun ElvisOpNode.generate() = "${primaryNode.generate()} ?: ${fallbackNode.generate()}"

    protected fun ThrowNode.generate() = "throw ${value.generate()}"

    protected fun TryNode.generate() = "try ${
        mainBlock.generate()
    }${
        catchBlocks.joinToString(prefix = " ") { it.generate() }
    }${
        finallyBlock?.let { " finally ${it.generate()}" }
    }"

    protected fun CatchNode.generate() = "catch ${block.generate()}"

    protected fun WhenSubjectNode.generate() = buildString {
        append("(")
        if (hasValueDeclaration()) {
            append("val $valueName")
            if (declaredType != null) {
                append(": ")
                append(declaredType.generate())
            }
            if (isPrintDebugInfo) {
                append("<$valueTransformedRefName>")
            }
            append(" = ")
        }
        append(value.generate())
        append(")")
    }

    protected fun WhenConditionNode.generate() = buildString {
        if (testType == WhenConditionNode.TestType.TypeTest) {
            append("is ")
        }
        append(expression.generate())
    }

    protected fun WhenEntryNode.generate() = buildString {
        if (isElseCondition()) {
            append("else")
        } else {
            append(conditions.joinToString(", ") { it.generate() })
        }
        append(" -> ")
        append(body.generate())
    }

    protected fun WhenNode.generate() = buildString {
        append("when ")
        if (subject != null) {
            append(subject.generate())
            append(" ")
        }
        append("{\n")
        ++indentLevel

        entries.forEach {
            append(indent())
            append(it.generate())
            append("\n")
        }

        --indentLevel
        append(indent())
        append("}")
    }

    protected fun LabelNode.generate() = "$label@ "

    protected fun EnumEntryNode.generate() = buildString {
        append(name)
        if (arguments.isNotEmpty()) {
            append("(")
            append(arguments.joinToString(", ") { it.generate() })
            append(")")
        }
    }

    protected fun ForNode.generate() = buildString {
        append("for (")
        if (variables.size == 1) {
            append(variables.single().generate())
        } else {
            append("(")
            append(variables.joinToString(", ") { it.generate() })
            append(")")
        }
        append(" in ${subject.generate()}) ${body.generate()}")
    }

    protected fun ValueParameterDeclarationNode.generate() = buildString {
        append(name)
        if (declaredType != null) {
            append(": ${declaredType.generate()}")
        } else if (isPrintDebugInfo) {
            append("[: ${type.generate()}]")
        }
    }
}
