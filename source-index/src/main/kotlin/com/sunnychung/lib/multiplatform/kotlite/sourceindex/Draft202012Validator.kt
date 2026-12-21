package com.sunnychung.lib.multiplatform.kotlite.sourceindex

/** Single schema validation error with JSON-Pointer-like [path] and human-readable [message]. */
data class SchemaViolation(
    val path: String,
    val message: String,
) {
    override fun toString(): String = "$path: $message"
}

/** Raised when a schema itself is invalid or attempts forbidden remote `$ref` retrieval. */
class SchemaSecurityException(message: String) : RuntimeException(message)

/**
 * Local-only JSON Schema Draft 2020-12 validator operating directly on [YamlNode] trees parsed
 * by [StrictYaml12].
 *
 * Resolves only local `#/$defs/<name>` references within the trusted bundled schema and strictly
 * forbids any remote `$ref` or network retrieval.
 */
class Draft202012Validator(
    private val rootSchema: YamlNode.Mapping,
) {
    private val defs: Map<String, YamlNode.Mapping>

    init {
        val schemaUri = (rootSchema["\$schema"] as? YamlNode.StringValue)?.value
        if (schemaUri != null && schemaUri != DRAFT_2020_12_URI) {
            throw SchemaSecurityException("Unsupported \$schema URI '$schemaUri' (expected '$DRAFT_2020_12_URI')")
        }
        val rawDefs = rootSchema["\$defs"]
        val parsedDefs = LinkedHashMap<String, YamlNode.Mapping>()
        if (rawDefs != null) {
            val map = rawDefs as? YamlNode.Mapping
                ?: throw SchemaSecurityException("\$defs must be an object mapping")
            for ((k, v) in map.entries) {
                parsedDefs[k] = v as? YamlNode.Mapping
                    ?: throw SchemaSecurityException("\$defs/$k must be a schema object")
            }
        }
        defs = parsedDefs
        // Pre-validate all $ref targets so remote refs are rejected immediately.
        verifySchemaRefs(rootSchema)
    }

    /** Validates [instance] against this schema, returning all [SchemaViolation]s (empty if valid). */
    fun validate(instance: YamlNode): List<SchemaViolation> {
        val violations = ArrayList<SchemaViolation>()
        validateNode(instance, rootSchema, path = "", refDepth = 0, violations = violations)
        return violations
    }

    private fun verifySchemaRefs(schema: YamlNode.Mapping) {
        val ref = schema["\$ref"]
        if (ref != null) {
            val refStr = (ref as? YamlNode.StringValue)?.value
                ?: throw SchemaSecurityException("\$ref must be a string")
            resolveLocalRef(refStr)
        }
        (schema["properties"] as? YamlNode.Mapping)?.entries?.values?.forEach {
            if (it is YamlNode.Mapping) verifySchemaRefs(it)
        }
        (schema["items"] as? YamlNode.Mapping)?.let { verifySchemaRefs(it) }
        (schema["additionalProperties"] as? YamlNode.Mapping)?.let { verifySchemaRefs(it) }
        (schema["\$defs"] as? YamlNode.Mapping)?.entries?.values?.forEach {
            if (it is YamlNode.Mapping) verifySchemaRefs(it)
        }
    }

    private fun resolveLocalRef(ref: String): YamlNode.Mapping {
        if (!ref.startsWith("#/\$defs/")) {
            throw SchemaSecurityException(
                "Forbidden \$ref '$ref': only local '#/${'$'}defs/<name>' references are permitted (remote retrieval disabled)"
            )
        }
        val name = ref.removePrefix("#/\$defs/")
        if (name.isEmpty() || '/' in name) {
            throw SchemaSecurityException("Unsupported local \$ref path '$ref'")
        }
        return defs[name] ?: throw SchemaSecurityException("Unresolved local \$ref '$ref'")
    }

    private fun validateNode(
        node: YamlNode,
        schema: YamlNode.Mapping,
        path: String,
        refDepth: Int,
        violations: MutableList<SchemaViolation>,
    ) {
        val ptr = path.ifEmpty { "/" }

        // Resolve local $ref first
        val refNode = schema["\$ref"]
        if (refNode != null) {
            if (refDepth >= MAX_REF_DEPTH) {
                throw SchemaSecurityException("Cyclic or overly deep \$ref chain at $ptr")
            }
            val refStr = (refNode as? YamlNode.StringValue)?.value
                ?: throw SchemaSecurityException("\$ref must be a string")
            val target = resolveLocalRef(refStr)
            validateNode(node, target, path, refDepth + 1, violations)
        }

        // const
        schema["const"]?.let { expected ->
            if (node != expected) {
                violations += SchemaViolation(ptr, "Expected constant $expected but found $node")
            }
        }

        // enum
        (schema["enum"] as? YamlNode.Sequence)?.let { allowed ->
            if (node !in allowed.items) {
                violations += SchemaViolation(ptr, "Value $node is not in allowed enum ${allowed.items}")
            }
        }

        // type
        (schema["type"] as? YamlNode.StringValue)?.let { typeNode ->
            val ok = when (typeNode.value) {
                "object" -> node is YamlNode.Mapping
                "array" -> node is YamlNode.Sequence
                "string" -> node is YamlNode.StringValue
                "integer" -> node is YamlNode.IntValue
                "boolean" -> node is YamlNode.BoolValue
                else -> throw SchemaSecurityException("Unsupported schema type '${typeNode.value}'")
            }
            if (!ok) {
                violations += SchemaViolation(ptr, "Expected type '${typeNode.value}' but found ${nodeTypeName(node)}")
                return
            }
        }

        when (node) {
            is YamlNode.StringValue -> validateString(node.value, schema, ptr, violations)
            is YamlNode.IntValue -> validateInteger(node.value, schema, ptr, violations)
            is YamlNode.Sequence -> validateArray(node, schema, path, refDepth, violations)
            is YamlNode.Mapping -> validateObject(node, schema, path, refDepth, violations)
            is YamlNode.BoolValue -> {}
        }
    }

    private fun validateString(
        value: String,
        schema: YamlNode.Mapping,
        ptr: String,
        violations: MutableList<SchemaViolation>,
    ) {
        (schema["minLength"] as? YamlNode.IntValue)?.let { minLen ->
            val codePoints = value.codePointCount(0, value.length)
            if (codePoints < minLen.value) {
                violations += SchemaViolation(ptr, "String length $codePoints is less than minLength ${minLen.value}")
            }
        }
        (schema["pattern"] as? YamlNode.StringValue)?.let { pat ->
            val regex = compileEcma262Regex(pat.value)
            if (!regex.containsMatchIn(value)) {
                violations += SchemaViolation(ptr, "String '$value' does not match pattern '${pat.value}'")
            }
        }
    }

    /**
     * Compiles a Draft 2020-12 ECMA-262 regular expression enforcing strict end-of-input anchoring
     * (`$` rewritten to `\z` outside character classes so trailing `\n` never falsely matches).
     */
    private fun compileEcma262Regex(pattern: String): Regex {
        val sb = StringBuilder(pattern.length + 4)
        var inCharClass = false
        var escaped = false
        for (i in pattern.indices) {
            val c = pattern[i]
            if (escaped) {
                sb.append(c)
                escaped = false
                continue
            }
            when (c) {
                '\\' -> {
                    sb.append(c)
                    escaped = true
                }
                '[' -> {
                    inCharClass = true
                    sb.append(c)
                }
                ']' -> {
                    inCharClass = false
                    sb.append(c)
                }
                '$' -> if (inCharClass) sb.append(c) else sb.append("\\z")
                '^' -> if (inCharClass) sb.append(c) else sb.append("\\A")
                else -> sb.append(c)
            }
        }
        return Regex(sb.toString())
    }

    private fun validateInteger(
        value: Long,
        schema: YamlNode.Mapping,
        ptr: String,
        violations: MutableList<SchemaViolation>,
    ) {
        (schema["minimum"] as? YamlNode.IntValue)?.let { minVal ->
            if (value < minVal.value) {
                violations += SchemaViolation(ptr, "Integer $value is less than minimum ${minVal.value}")
            }
        }
    }

    private fun validateArray(
        seq: YamlNode.Sequence,
        schema: YamlNode.Mapping,
        path: String,
        refDepth: Int,
        violations: MutableList<SchemaViolation>,
    ) {
        val ptr = path.ifEmpty { "/" }
        (schema["minItems"] as? YamlNode.IntValue)?.let { minItems ->
            if (seq.items.size < minItems.value) {
                violations += SchemaViolation(ptr, "Array has ${seq.items.size} items, fewer than minItems ${minItems.value}")
            }
        }
        (schema["uniqueItems"] as? YamlNode.BoolValue)?.let { unique ->
            if (unique.value) {
                val seen = HashSet<YamlNode>(seq.items.size)
                for ((idx, item) in seq.items.withIndex()) {
                    if (!seen.add(item)) {
                        violations += SchemaViolation("$path/$idx", "Duplicate item violates uniqueItems: true")
                    }
                }
            }
        }
        (schema["items"] as? YamlNode.Mapping)?.let { itemSchema ->
            for ((idx, item) in seq.items.withIndex()) {
                validateNode(item, itemSchema, "$path/$idx", refDepth, violations)
            }
        }
    }

    private fun validateObject(
        obj: YamlNode.Mapping,
        schema: YamlNode.Mapping,
        path: String,
        refDepth: Int,
        violations: MutableList<SchemaViolation>,
    ) {
        val ptr = path.ifEmpty { "/" }
        (schema["required"] as? YamlNode.Sequence)?.let { req ->
            for (item in req.items) {
                val reqKey = (item as? YamlNode.StringValue)?.value ?: continue
                if (reqKey !in obj.entries) {
                    violations += SchemaViolation(ptr, "Missing required property '$reqKey'")
                }
            }
        }
        val properties = (schema["properties"] as? YamlNode.Mapping)?.entries.orEmpty()
        val additionalProps = schema["additionalProperties"]
        for ((key, value) in obj.entries) {
            val childPath = "$path/${escapePointer(key)}"
            val propSchema = properties[key] as? YamlNode.Mapping
            if (propSchema != null) {
                validateNode(value, propSchema, childPath, refDepth, violations)
            } else {
                when (additionalProps) {
                    is YamlNode.BoolValue -> if (!additionalProps.value) {
                        violations += SchemaViolation(childPath, "Additional property '$key' is not allowed")
                    }
                    is YamlNode.Mapping -> validateNode(value, additionalProps, childPath, refDepth, violations)
                    else -> {}
                }
            }
        }
    }

    private fun escapePointer(segment: String): String =
        segment.replace("~", "~0").replace("/", "~1")

    private fun nodeTypeName(node: YamlNode): String = when (node) {
        is YamlNode.Mapping -> "object"
        is YamlNode.Sequence -> "array"
        is YamlNode.StringValue -> "string"
        is YamlNode.IntValue -> "integer"
        is YamlNode.BoolValue -> "boolean"
    }

    companion object {
        const val DRAFT_2020_12_URI: String = "https://json-schema.org/draft/2020-12/schema"
        const val BUNDLED_MANIFEST_SCHEMA_RESOURCE: String =
            "/com/sunnychung/lib/multiplatform/kotlite/sourceindex/kotl-manifest.schema.yaml"
        const val BUNDLED_MANIFEST_V2_SCHEMA_RESOURCE: String =
            "/com/sunnychung/lib/multiplatform/kotlite/sourceindex/kotl-manifest-v2.schema.yaml"
        private const val MAX_REF_DEPTH: Int = 16

        private fun loadBundledValidator(resourcePath: String): Draft202012Validator {
            val stream = Draft202012Validator::class.java.getResourceAsStream(resourcePath)
                ?: error("Missing bundled manifest schema resource: $resourcePath")
            val bytes = stream.use { it.readBytes() }
            val node = StrictYaml12.parseSchema(bytes) as? YamlNode.Mapping
                ?: error("Bundled manifest schema root must be a YAML mapping: $resourcePath")
            return Draft202012Validator(node)
        }

        /** Lazily parsed, verified bundled Draft 2020-12 validator for Kotl Manifest format 1. */
        val BUNDLED_MANIFEST_VALIDATOR: Draft202012Validator by lazy {
            loadBundledValidator(BUNDLED_MANIFEST_SCHEMA_RESOURCE)
        }

        /** Lazily parsed, verified bundled Draft 2020-12 validator for Kotl Manifest format 2 (with XMM `memory:` metadata). */
        val BUNDLED_MANIFEST_V2_VALIDATOR: Draft202012Validator by lazy {
            loadBundledValidator(BUNDLED_MANIFEST_V2_SCHEMA_RESOURCE)
        }
    }
}
