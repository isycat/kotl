package com.isycat.kotl.error

import com.isycat.kotl.model.SourcePosition

class DuplicateIdentifierException(position: SourcePosition, val name: String, val classifier: IdentifierClassifier) :
    SemanticException(position, "The ${classifier.toString().lowercase()} `$name` has been declared repeatedly")

enum class IdentifierClassifier {
    Property, Function, Class, TypeAlias, TypeResolution
}
