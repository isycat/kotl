package com.isycat.kotl.sourceindex

import com.isycat.kotl.tooling.v1.FunctionMemoryEffectV1
import com.isycat.kotl.tooling.v1.MemoryAccessKind
import java.util.Locale

/** Raised when a manifest fails schema validation or semantic invariant verification. */
open class ManifestValidationException(
    val errors: List<String>,
    message: String = errors.joinToString("; "),
) : RuntimeException(message)

/**
 * Raised when a manifest's component coordinates, variant, archive digest, or source file digest
 * mismatches the expected resolved artifact. Must NEVER be silently downgraded.
 */
class ManifestIntegrityException(
    message: String,
) : ManifestValidationException(listOf(message), message)

/** Expected artifact identity against which a manifest is bound during validation. */
data class ExpectedComponentBinding(
    val coordinates: String,
    val variant: String? = null,
    val archiveSha256: String? = null,
    val fileBytesByPath: Map<String, ByteArray>? = null,
)

/** Category of a mismatch where published v2 memory metadata weakens actual inferred safety effects. */
enum class MemoryContractViolationKind {
    WEAKER_ACCESS,
    UNDECLARED_RETENTION,
    UNDECLARED_CONSUMPTION,
    OMITTED_RETURN_ALIAS,
    MISSING_PARAMETER_CONTRACT,
    MISSING_FUNCTION_CONTRACT,
}

/** Single published-vs-actual memory-effect violation detected by [ManifestValidator.verifyPublishedMemoryContracts]. */
data class MemoryContractViolation(
    val functionId: String,
    val parameterName: String?,
    val kind: MemoryContractViolationKind,
    val publishedValue: String,
    val actualValue: String,
    val message: String,
)

/** Category of a compatibility-relevant memory-effect change between two manifest versions. */
enum class MemoryContractChangeKind {
    ACCESS_CHANGED,
    RETENTION_CHANGED,
    CONSUMPTION_CHANGED,
    RETURN_ALIAS_ADDED,
    RETURN_ALIAS_REMOVED,
    PARAMETER_ADDED,
    PARAMETER_REMOVED,
    FUNCTION_ADDED,
    FUNCTION_REMOVED,
}

/** Single compatibility diff entry emitted by [ManifestValidator.diffMemoryContracts]. */
data class MemoryContractChange(
    val code: String = "MEMORY_CONTRACT_CHANGED",
    val functionId: String,
    val parameterName: String?,
    val kind: MemoryContractChangeKind,
    val breaking: Boolean,
    val previousValue: String?,
    val currentValue: String?,
    val message: String,
)

/**
 * Parses and validates Kotl manifest documents (format 1 and format 2) through three strict layers:
 * 1. [StrictYaml12] (wire framing, limits, anti-injection subset, duplicate keys; format 1 strictly
 *    forbids all booleans while format 2 permits only lowercase YAML 1.2 `true`/`false`)
 * 2. [Draft202012Validator] (bundled YAML-encoded Draft 2020-12 v1 or v2 schema)
 * 3. Semantic invariants, XMM memory-effect contract verification, and integrity binding beyond JSON Schema.
 */
object ManifestValidator {

    fun parseAndValidate(
        bytes: ByteArray,
        limits: YamlLimits = YamlLimits(),
        expectedBinding: ExpectedComponentBinding? = null,
        schemaValidator: Draft202012Validator? = null,
    ): KotlManifest {
        val rootNode = StrictYaml12.parseManifestV2(bytes, limits)
        val rootMap = rootNode as? YamlNode.Mapping
        val formatVal = (rootMap?.get("format") as? YamlNode.IntValue)?.value
        val isV2 = formatVal == MANIFEST_FORMAT_VERSION_V2.toLong()
        if (!isV2 || schemaValidator === Draft202012Validator.BUNDLED_MANIFEST_VALIDATOR) {
            val boolPath = findFirstBoolPath(rootNode, "")
            if (boolPath != null) {
                throw StrictYamlException(
                    "Boolean scalar at '$boolPath' is forbidden in manifest format ${formatVal ?: MANIFEST_FORMAT_VERSION} (quote it if a string)"
                )
            }
        }
        val effectiveValidator = schemaValidator ?: if (isV2) {
            Draft202012Validator.BUNDLED_MANIFEST_V2_VALIDATOR
        } else {
            Draft202012Validator.BUNDLED_MANIFEST_VALIDATOR
        }
        val schemaViolations = effectiveValidator.validate(rootNode)
        if (schemaViolations.isNotEmpty()) {
            throw ManifestValidationException(schemaViolations.map { it.toString() })
        }
        val manifest = decodeManifest(rootNode as YamlNode.Mapping)
        validateInvariants(manifest, expectedBinding)
        return manifest
    }

    fun parseAndValidate(
        text: String,
        limits: YamlLimits = YamlLimits(),
        expectedBinding: ExpectedComponentBinding? = null,
        schemaValidator: Draft202012Validator? = null,
    ): KotlManifest = parseAndValidate(
        bytes = text.toByteArray(Charsets.UTF_8),
        limits = limits,
        expectedBinding = expectedBinding,
        schemaValidator = schemaValidator,
    )

    /** Enforces all semantic invariants and component digest bindings on an in-memory [manifest]. */
    fun validateInvariants(
        manifest: KotlManifest,
        expectedBinding: ExpectedComponentBinding? = null,
    ) {
        // 1. Hard integrity binding checks first (never downgraded)
        if (expectedBinding != null) {
            if (manifest.component.coordinates != expectedBinding.coordinates) {
                throw ManifestIntegrityException(
                    "Manifest coordinates '${manifest.component.coordinates}' do not match expected '${expectedBinding.coordinates}'"
                )
            }
            if (expectedBinding.variant != null && manifest.component.variant != expectedBinding.variant) {
                throw ManifestIntegrityException(
                    "Manifest variant '${manifest.component.variant}' does not match expected '${expectedBinding.variant}'"
                )
            }
            if (expectedBinding.archiveSha256 != null && manifest.component.archiveSha256 != expectedBinding.archiveSha256) {
                throw ManifestIntegrityException(
                    "Manifest archiveSha256 '${manifest.component.archiveSha256}' does not match resolved archive '${expectedBinding.archiveSha256}'"
                )
            }
            if (expectedBinding.fileBytesByPath != null) {
                val manifestPaths = manifest.files.map { it.path }.toSet()
                val expectedPaths = expectedBinding.fileBytesByPath.keys
                val omitted = expectedPaths - manifestPaths
                if (omitted.isNotEmpty()) {
                    throw ManifestIntegrityException(
                        "Manifest for '${manifest.component.coordinates}' omits archive source files: ${omitted.sorted().joinToString(", ")}"
                    )
                }
                for (file in manifest.files) {
                    val actualBytes = expectedBinding.fileBytesByPath[file.path]
                        ?: throw ManifestIntegrityException(
                            "Manifest file '${file.path}' is absent from resolved archive for '${manifest.component.coordinates}'"
                        )
                    val actualSha = ManifestHashes.sha256Hex(actualBytes)
                    if (actualSha != file.sha256) {
                        throw ManifestIntegrityException(
                            "Manifest sha256 '${file.sha256}' for '${file.path}' does not match actual bytes '$actualSha'"
                        )
                    }
                    for (decl in file.declarations) {
                        if (decl.end > actualBytes.size.toLong()) {
                            throw ManifestIntegrityException(
                                "Declaration '${decl.id}' span [${decl.start}, ${decl.end}) exceeds file '${file.path}' length ${actualBytes.size}"
                            )
                        }
                    }
                }
            }
        }

        val errors = ArrayList<String>()
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR

        fun checkSortedUnique(items: List<String>, label: String) {
            for (i in 1 until items.size) {
                val c = cmp.compare(items[i - 1], items[i])
                if (c == 0) errors += "$label contains duplicate entry '${items[i]}'"
                else if (c > 0) errors += "$label is not sorted in unsigned UTF-8 byte order ('${items[i - 1]}' > '${items[i]}')"
            }
        }

        fun checkRequirementsSorted(req: ManifestRequirements, label: String) {
            checkSortedUnique(req.features, "$label.features")
            checkSortedUnique(req.apiIds, "$label.apiIds")
            checkSortedUnique(req.capabilities, "$label.capabilities")
            checkSortedUnique(req.unknown, "$label.unknown")
        }

        if (manifest.format != MANIFEST_FORMAT_VERSION && manifest.format != MANIFEST_FORMAT_VERSION_V2) {
            errors += "Unsupported manifest format ${manifest.format} (expected $MANIFEST_FORMAT_VERSION or $MANIFEST_FORMAT_VERSION_V2)"
        }
        if (manifest.format == MANIFEST_FORMAT_VERSION && manifest.memory != null) {
            errors += "Manifest format $MANIFEST_FORMAT_VERSION must not contain 'memory' metadata (requires format $MANIFEST_FORMAT_VERSION_V2)"
        }
        if (!ManifestHashes.isValidSha256Hex(manifest.component.archiveSha256)) {
            errors += "Invalid component.archiveSha256 '${manifest.component.archiveSha256}'"
        }
        if (manifest.files.isEmpty()) {
            errors += "Manifest must contain at least one file entry"
        }
        checkSortedUnique(manifest.component.sourceSets, "component.sourceSets")
        checkSortedUnique(manifest.dependencies, "dependencies")
        checkRequirementsSorted(manifest.requirements, "requirements")

        // 2. Files ordering, safe relative paths, declarations ordering, globally unique IDs
        val allDeclById = LinkedHashMap<String, ManifestDeclaration>()
        val seenFilePaths = HashSet<String>()
        val seenLowerPaths = HashMap<String, String>()
        var prevPath: String? = null

        for (file in manifest.files) {
            if (!isSafeRelativePath(file.path)) {
                errors += "Unsafe manifest file path '${file.path}'"
            }
            if (!ManifestHashes.isValidSha256Hex(file.sha256)) {
                errors += "Invalid sha256 '${file.sha256}' for file '${file.path}'"
            }
            if (!seenFilePaths.add(file.path)) {
                errors += "Duplicate manifest file path '${file.path}'"
            }
            val lowerPath = file.path.lowercase(Locale.ROOT)
            val existingCasePath = seenLowerPaths.put(lowerPath, file.path)
            if (existingCasePath != null && existingCasePath != file.path) {
                errors += "Case-insensitive file path collision in manifest: '$existingCasePath' vs '${file.path}'"
            }
            if (prevPath != null && cmp.compare(prevPath, file.path) >= 0) {
                errors += "Manifest files are not strictly ordered by path ('$prevPath' >= '${file.path}')"
            }
            prevPath = file.path

            checkRequirementsSorted(file.requirements, "files['${file.path}'].requirements")

            var prevDecl: ManifestDeclaration? = null
            for (decl in file.declarations) {
                if (decl.start < 0 || decl.end <= decl.start) {
                    errors += "Declaration '${decl.id}' has invalid or zero-length span [${decl.start}, ${decl.end})"
                }
                if (decl.id in allDeclById) {
                    errors += "Duplicate declaration ID '${decl.id}' across variant"
                } else {
                    allDeclById[decl.id] = decl
                }
                if (prevDecl != null) {
                    val spanOrder = compareValuesBy(
                        prevDecl,
                        decl,
                        { it.start },
                        { it.end },
                    ).let { if (it != 0) it else cmp.compare(prevDecl.id, decl.id) }
                    if (spanOrder >= 0) {
                        errors += "Declarations in '${file.path}' are not ordered by (start, end, id): '${prevDecl.id}' before '${decl.id}'"
                    }
                }
                prevDecl = decl

                checkRequirementsSorted(decl.requirements, "declaration['${decl.id}'].requirements")
                checkSortedUnique(decl.references, "declaration['${decl.id}'].references")

                if (decl.status == ManifestStatus.CHECKED && decl.requirements.unknown.isNotEmpty()) {
                    errors += "Checked declaration '${decl.id}' must not have unknown requirements: ${decl.requirements.unknown}"
                }
            }

            // File status completeness
            if (file.status == ManifestStatus.CHECKED) {
                if (file.requirements.unknown.isNotEmpty()) {
                    errors += "Checked file '${file.path}' must not have unknown requirements"
                }
                val unchecked = file.declarations.firstOrNull { it.status != ManifestStatus.CHECKED }
                if (unchecked != null) {
                    errors += "Checked file '${file.path}' contains non-checked declaration '${unchecked.id}'"
                }
            }

            // File aggregate requirement union
            if (file.declarations.isNotEmpty()) {
                val declUnion = ManifestRequirements.unionAll(file.declarations.map { it.requirements })
                val fileOnlyUnknown = file.requirements.unknown.filter { it.startsWith("file:") }
                val expectedFileReqs = if (fileOnlyUnknown.isEmpty() || file.status == ManifestStatus.CHECKED) {
                    declUnion
                } else {
                    declUnion union ManifestRequirements(unknown = fileOnlyUnknown)
                }
                if (file.requirements != expectedFileReqs) {
                    errors += "File '${file.path}' requirements do not match aggregate union of its declarations " +
                        "(expected $expectedFileReqs, actual ${file.requirements})"
                }
            }
        }

        // 3. Checked declaration references must resolve locally or be valid external module-qualified IDs
        val declaredDeps = manifest.dependencies.toSet()
        for ((declId, decl) in allDeclById) {
            if (decl.status == ManifestStatus.CHECKED) {
                for (ref in decl.references) {
                    if (ref in allDeclById) continue
                    val hashIdx = ref.indexOf('#')
                    if (hashIdx <= 0 || hashIdx == ref.lastIndex) {
                        errors += "Checked declaration '$declId' has invalid/unresolved reference '$ref'"
                    } else {
                        val refModule = ref.substring(0, hashIdx)
                        if (refModule == manifest.component.coordinates) {
                            errors += "Checked declaration '$declId' references missing local declaration '$ref'"
                        } else if (refModule !in declaredDeps && !isKnownDependencyCoordinate(refModule, declaredDeps)) {
                            errors += "Checked declaration '$declId' references undeclared dependency '$refModule' in '$ref'"
                        }
                    }
                }
            }
        }

        // 4. Module aggregate requirement union & status completeness
        val expectedModuleReqs = ManifestRequirements.unionAll(manifest.files.map { it.requirements })
        if (manifest.requirements != expectedModuleReqs) {
            errors += "Module requirements do not match aggregate union of files " +
                "(expected $expectedModuleReqs, actual ${manifest.requirements})"
        }
        if (manifest.status == ManifestStatus.CHECKED) {
            if (manifest.requirements.unknown.isNotEmpty()) {
                errors += "Checked manifest must not have unknown requirements"
            }
            val uncheckedFile = manifest.files.firstOrNull { it.status != ManifestStatus.CHECKED }
            if (uncheckedFile != null) {
                errors += "Checked manifest contains non-checked file '${uncheckedFile.path}'"
            }
        }

        // 5. Check entries ordering, roots, transitive local completeness, and SHA-256 verification
        var prevCheck: ManifestCheck? = null
        for (check in manifest.checks) {
            if (!ManifestHashes.isValidSha256Hex(check.profileSha256)) {
                errors += "Check '${check.profile}' has invalid profileSha256 '${check.profileSha256}'"
            }
            if (!ManifestHashes.isValidSha256Hex(check.scopeSha256)) {
                errors += "Check '${check.profile}' has invalid scopeSha256 '${check.scopeSha256}'"
            }
            if (!ManifestHashes.isValidSha256Hex(check.graphSha256)) {
                errors += "Check '${check.profile}' has invalid graphSha256 '${check.graphSha256}'"
            }
            if (prevCheck != null) {
                val order = cmp.compare(prevCheck.profile, check.profile).let {
                    if (it != 0) it else cmp.compare(prevCheck.scope.wireValue, check.scope.wireValue)
                }.let {
                    if (it != 0) it else cmp.compare(prevCheck.scopeSha256, check.scopeSha256)
                }
                if (order >= 0) {
                    errors += "Checks are not strictly ordered by (profile, scope, scopeSha256): " +
                        "(${prevCheck.profile}, ${prevCheck.scope.wireValue}, ${prevCheck.scopeSha256}) before " +
                        "(${check.profile}, ${check.scope.wireValue}, ${check.scopeSha256})"
                }
            }
            prevCheck = check

            if (check.rootIds.isEmpty()) {
                errors += "Check '${check.profile}/${check.scope.wireValue}' must have non-empty rootIds"
            }
            checkSortedUnique(check.rootIds, "checks['${check.profile}'].rootIds")
            checkSortedUnique(check.assumptions, "checks['${check.profile}'].assumptions")

            val visitedClosure = HashSet<String>()
            val requiresCheckedClosure = check.result == CheckResultStatus.PASSED || check.result == CheckResultStatus.CONDITIONAL
            if (check.result == CheckResultStatus.CONDITIONAL && check.assumptions.isEmpty()) {
                errors += "Conditional check '${check.profile}' must declare at least one assumption"
            }
            val queue = ArrayDeque<String>()
            for (rootId in check.rootIds) {
                val decl = allDeclById[rootId]
                if (decl == null) {
                    errors += "Check '${check.profile}' rootId '$rootId' does not exist in this variant"
                } else {
                    if (isPrivateDeclarationId(rootId)) {
                        errors += "Check '${check.profile}' rootId '$rootId' references a private declaration"
                    }
                    if (requiresCheckedClosure) {
                        if (decl.status != ManifestStatus.CHECKED) {
                            errors += "Check '${check.profile}' (${check.result.wireValue}) includes non-checked rootId '$rootId'"
                        }
                        if (visitedClosure.add(rootId)) {
                            queue.addLast(rootId)
                        }
                    }
                }
            }
            // Verify ALL local declarations transitively reachable from passing/conditional check roots are checked
            while (queue.isNotEmpty()) {
                val currentId = queue.removeFirst()
                val currentDecl = allDeclById[currentId] ?: continue
                for (ref in currentDecl.references) {
                    val localTarget = allDeclById[ref]
                    if (localTarget != null) {
                        if (localTarget.status != ManifestStatus.CHECKED) {
                            errors += "Check '${check.profile}' (${check.result.wireValue}) transitively references unchecked local declaration '$ref' from '$currentId'"
                        }
                        if (visitedClosure.add(ref)) {
                            queue.addLast(ref)
                        }
                    }
                }
            }
            val expectedScopeSha = ManifestHashes.computeScopeSha256(check.scope.wireValue, check.rootIds)
            if (check.scopeSha256 != expectedScopeSha) {
                errors += "Check '${check.profile}' scopeSha256 '${check.scopeSha256}' does not match recomputed '$expectedScopeSha'"
            }
        }

        // 6. Optional format-2 XMM memory metadata ordering, access enum, and alias invariants
        manifest.memory?.let { mem ->
            val fnIds = mem.functions.keys.toList()
            for (fnId in fnIds) {
                if (fnId.isEmpty()) {
                    errors += "memory.functions contains an empty function key"
                }
            }
            checkSortedUnique(fnIds, "memory.functions")
            for ((fnId, fnEffect) in mem.functions) {
                val paramNames = fnEffect.parameters.keys.toList()
                for (paramName in paramNames) {
                    if (paramName.isEmpty()) {
                        errors += "memory.functions['$fnId'].parameters contains an empty parameter name"
                    }
                }
                checkSortedUnique(paramNames, "memory.functions['$fnId'].parameters")
                for ((paramName, paramEffect) in fnEffect.parameters) {
                    if (paramEffect.access !in ManifestMemoryMetadata.VALID_ACCESS_VALUES) {
                        errors += "memory.functions['$fnId'].parameters['$paramName'].access has invalid value '${paramEffect.access}' " +
                            "(expected one of ${ManifestMemoryMetadata.VALID_ACCESS_VALUES.sorted()})"
                    }
                }
                for (alias in fnEffect.returnAliases) {
                    if (alias.isEmpty()) {
                        errors += "memory.functions['$fnId'].returns.aliases contains an empty alias"
                    }
                }
                checkSortedUnique(fnEffect.returnAliases, "memory.functions['$fnId'].returns.aliases")
            }
        }

        if (errors.isNotEmpty()) {
            throw ManifestValidationException(errors)
        }
    }

    /**
     * Verifies published v2 [published] memory contracts against frontend-inferred [actual] effects.
     *
     * Published metadata may be conservative (stricter than actual), but must NEVER weaken safety:
     * rejects any function present in both [published] and [actual] where published metadata claims
     * weaker access (`none` < `read` < `write`), claims `retained = false` while actual is `true`,
     * claims `consumed = false` while actual is `true`, omits a parameter carrying non-empty effects,
     * omits any alias present in `actual.returnAliases`, or omits a checked function from
     * `published.functions` when [actual] infers non-trivial memory effects.
     */
    fun verifyPublishedMemoryContracts(
        published: ManifestMemoryMetadata,
        actual: Map<String, FunctionMemoryEffectV1>,
        checkedFunctionIds: Set<String>? = null,
    ): List<MemoryContractViolation> {
        val violations = ArrayList<MemoryContractViolation>()
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val matchedActualKeys = HashSet<String>()
        for (pubFnId in published.functions.keys.sortedWith(cmp)) {
            val matchedKey = when {
                pubFnId in actual -> pubFnId
                else -> resolveUnqualifiedActualKey(pubFnId, actual)
            } ?: continue
            matchedActualKeys += matchedKey
            val actualFn = actual.getValue(matchedKey)
            val pubFn = published.functions.getValue(pubFnId)
            for (paramName in actualFn.parameters.keys.sortedWith(cmp)) {
                val actualParam = actualFn.parameters.getValue(paramName)
                val pubParam = pubFn.parameters[paramName]
                if (pubParam == null) {
                    if (actualParam.access != MemoryAccessKind.NONE || actualParam.retained || actualParam.consumed) {
                        violations += MemoryContractViolation(
                            functionId = pubFnId,
                            parameterName = paramName,
                            kind = MemoryContractViolationKind.MISSING_PARAMETER_CONTRACT,
                            publishedValue = "<omitted>",
                            actualValue = "access=${actualParam.access.wireValue},retained=${actualParam.retained},consumed=${actualParam.consumed}",
                            message = "Published memory metadata for '$pubFnId' omits parameter '$paramName' " +
                                "which actually has access=${actualParam.access.wireValue}, retained=${actualParam.retained}, consumed=${actualParam.consumed}",
                        )
                    }
                    continue
                }
                if (accessRank(pubParam.access) < accessRank(actualParam.access.wireValue)) {
                    violations += MemoryContractViolation(
                        functionId = pubFnId,
                        parameterName = paramName,
                        kind = MemoryContractViolationKind.WEAKER_ACCESS,
                        publishedValue = pubParam.access,
                        actualValue = actualParam.access.wireValue,
                        message = "Published memory metadata for '$pubFnId' parameter '$paramName' claims weaker access " +
                            "'${pubParam.access}' while actual source performs '${actualParam.access.wireValue}'",
                    )
                }
                if (!pubParam.retained && actualParam.retained) {
                    violations += MemoryContractViolation(
                        functionId = pubFnId,
                        parameterName = paramName,
                        kind = MemoryContractViolationKind.UNDECLARED_RETENTION,
                        publishedValue = "false",
                        actualValue = "true",
                        message = "Published memory metadata for '$pubFnId' parameter '$paramName' claims retained=false " +
                            "while actual source retains '$paramName'",
                    )
                }
                if (!pubParam.consumed && actualParam.consumed) {
                    violations += MemoryContractViolation(
                        functionId = pubFnId,
                        parameterName = paramName,
                        kind = MemoryContractViolationKind.UNDECLARED_CONSUMPTION,
                        publishedValue = "false",
                        actualValue = "true",
                        message = "Published memory metadata for '$pubFnId' parameter '$paramName' claims consumed=false " +
                            "while actual source consumes ownership of '$paramName'",
                    )
                }
            }
            val pubAliases = pubFn.returnAliases.toSet()
            for (actualAlias in actualFn.returnAliases.sortedWith(cmp)) {
                if (actualAlias !in pubAliases) {
                    violations += MemoryContractViolation(
                        functionId = pubFnId,
                        parameterName = null,
                        kind = MemoryContractViolationKind.OMITTED_RETURN_ALIAS,
                        publishedValue = pubFn.returnAliases.joinToString(","),
                        actualValue = actualAlias,
                        message = "Published memory metadata for '$pubFnId' omits return alias '$actualAlias' inferred from actual source",
                    )
                }
            }
        }
        // L4: Flag checked functions omitted from published memory metadata when actual source has non-trivial effects
        for (actualFnId in actual.keys.sortedWith(cmp)) {
            if (actualFnId in matchedActualKeys) continue
            if (checkedFunctionIds != null && actualFnId !in checkedFunctionIds) continue
            val actualFn = actual.getValue(actualFnId)
            val hasNonTrivialEffect = actualFn.returnAliases.isNotEmpty() ||
                actualFn.parameters.values.any { p ->
                    p.access != MemoryAccessKind.NONE || p.retained || p.consumed
                }
            if (hasNonTrivialEffect) {
                val summary = summarizeActualFunctionEffect(actualFn)
                violations += MemoryContractViolation(
                    functionId = actualFnId,
                    parameterName = null,
                    kind = MemoryContractViolationKind.MISSING_FUNCTION_CONTRACT,
                    publishedValue = "<omitted>",
                    actualValue = summary,
                    message = "Published memory metadata omits function '$actualFnId' which has non-trivial memory effects ($summary)",
                )
            }
        }
        return violations
    }

    /**
     * Computes deterministic compatibility-relevant memory-contract differences between [previous]
     * and [current] manifest versions, emitting [MemoryContractChange] entries (`MEMORY_CONTRACT_CHANGED`)
     * for ownership, retention, mutation, and return-alias changes.
     */
    fun diffMemoryContracts(
        previous: ManifestMemoryMetadata?,
        current: ManifestMemoryMetadata?,
    ): List<MemoryContractChange> {
        val prevFns = previous?.functions.orEmpty()
        val currFns = current?.functions.orEmpty()
        if (prevFns == currFns) return emptyList()

        val changes = ArrayList<MemoryContractChange>()
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val allFnIds = (prevFns.keys + currFns.keys).sortedWith(cmp)

        for (fnId in allFnIds) {
            val prevFn = prevFns[fnId]
            val currFn = currFns[fnId]
            when {
                prevFn == null && currFn != null -> {
                    changes += MemoryContractChange(
                        functionId = fnId,
                        parameterName = null,
                        kind = MemoryContractChangeKind.FUNCTION_ADDED,
                        breaking = false,
                        previousValue = null,
                        currentValue = "present",
                        message = "Memory contract added for function '$fnId'",
                    )
                }
                prevFn != null && currFn == null -> {
                    changes += MemoryContractChange(
                        functionId = fnId,
                        parameterName = null,
                        kind = MemoryContractChangeKind.FUNCTION_REMOVED,
                        breaking = true,
                        previousValue = "present",
                        currentValue = null,
                        message = "Memory contract removed for function '$fnId'",
                    )
                }
                prevFn != null && currFn != null -> {
                    val allParams = (prevFn.parameters.keys + currFn.parameters.keys).sortedWith(cmp)
                    for (paramName in allParams) {
                        val prevP = prevFn.parameters[paramName]
                        val currP = currFn.parameters[paramName]
                        when {
                            prevP == null && currP != null -> {
                                val breaking = currP.retained || currP.consumed || accessRank(currP.access) > 0
                                changes += MemoryContractChange(
                                    functionId = fnId,
                                    parameterName = paramName,
                                    kind = MemoryContractChangeKind.PARAMETER_ADDED,
                                    breaking = breaking,
                                    previousValue = null,
                                    currentValue = "access=${currP.access},retained=${currP.retained},consumed=${currP.consumed}",
                                    message = "Memory contract added parameter '$paramName' on '$fnId' " +
                                        "(access=${currP.access}, retained=${currP.retained}, consumed=${currP.consumed})",
                                )
                            }
                            prevP != null && currP == null -> {
                                changes += MemoryContractChange(
                                    functionId = fnId,
                                    parameterName = paramName,
                                    kind = MemoryContractChangeKind.PARAMETER_REMOVED,
                                    breaking = true,
                                    previousValue = "access=${prevP.access},retained=${prevP.retained},consumed=${prevP.consumed}",
                                    currentValue = null,
                                    message = "Memory contract removed parameter '$paramName' on '$fnId'",
                                )
                            }
                            prevP != null && currP != null -> {
                                if (prevP.access != currP.access) {
                                    val breaking = accessRank(currP.access) > accessRank(prevP.access)
                                    changes += MemoryContractChange(
                                        functionId = fnId,
                                        parameterName = paramName,
                                        kind = MemoryContractChangeKind.ACCESS_CHANGED,
                                        breaking = breaking,
                                        previousValue = prevP.access,
                                        currentValue = currP.access,
                                        message = "Memory access for '$fnId' parameter '$paramName' changed from '${prevP.access}' to '${currP.access}'",
                                    )
                                }
                                if (prevP.retained != currP.retained) {
                                    val breaking = !prevP.retained && currP.retained
                                    changes += MemoryContractChange(
                                        functionId = fnId,
                                        parameterName = paramName,
                                        kind = MemoryContractChangeKind.RETENTION_CHANGED,
                                        breaking = breaking,
                                        previousValue = prevP.retained.toString(),
                                        currentValue = currP.retained.toString(),
                                        message = "Retention contract for '$fnId' parameter '$paramName' changed from ${prevP.retained} to ${currP.retained}",
                                    )
                                }
                                if (prevP.consumed != currP.consumed) {
                                    val breaking = !prevP.consumed && currP.consumed
                                    changes += MemoryContractChange(
                                        functionId = fnId,
                                        parameterName = paramName,
                                        kind = MemoryContractChangeKind.CONSUMPTION_CHANGED,
                                        breaking = breaking,
                                        previousValue = prevP.consumed.toString(),
                                        currentValue = currP.consumed.toString(),
                                        message = "Ownership consumption contract for '$fnId' parameter '$paramName' changed from ${prevP.consumed} to ${currP.consumed}",
                                    )
                                }
                            }
                        }
                    }
                    val prevAliases = prevFn.returnAliases.toSet()
                    val currAliases = currFn.returnAliases.toSet()
                    for (added in (currAliases - prevAliases).sortedWith(cmp)) {
                        changes += MemoryContractChange(
                            functionId = fnId,
                            parameterName = null,
                            kind = MemoryContractChangeKind.RETURN_ALIAS_ADDED,
                            breaking = true,
                            previousValue = null,
                            currentValue = added,
                            message = "Return alias '$added' added to '$fnId'",
                        )
                    }
                    for (removed in (prevAliases - currAliases).sortedWith(cmp)) {
                        changes += MemoryContractChange(
                            functionId = fnId,
                            parameterName = null,
                            kind = MemoryContractChangeKind.RETURN_ALIAS_REMOVED,
                            breaking = false,
                            previousValue = removed,
                            currentValue = null,
                            message = "Return alias '$removed' removed from '$fnId'",
                        )
                    }
                }
            }
        }
        return changes
    }

    private fun accessRank(access: String): Int = when (access) {
        MemoryAccessKind.NONE.wireValue -> 0
        MemoryAccessKind.READ.wireValue -> 1
        MemoryAccessKind.WRITE.wireValue -> 2
        else -> -1
    }

    private fun resolveUnqualifiedActualKey(
        pubFnId: String,
        actual: Map<String, FunctionMemoryEffectV1>,
    ): String? {
        val hashIdx = pubFnId.indexOf('#')
        if (hashIdx <= 0 || hashIdx >= pubFnId.lastIndex) return null
        val unqualified = pubFnId.substring(hashIdx + 1)
        return if (unqualified in actual) unqualified else null
    }

    private fun summarizeActualFunctionEffect(effect: FunctionMemoryEffectV1): String {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val parts = ArrayList<String>()
        for (pName in effect.parameters.keys.sortedWith(cmp)) {
            val p = effect.parameters.getValue(pName)
            if (p.access != MemoryAccessKind.NONE || p.retained || p.consumed) {
                parts += "$pName(access=${p.access.wireValue},retained=${p.retained},consumed=${p.consumed})"
            }
        }
        if (effect.returnAliases.isNotEmpty()) {
            parts += "returnAliases=[${effect.returnAliases.sortedWith(cmp).joinToString(",")}]"
        }
        return parts.joinToString("; ")
    }

    private fun findFirstBoolPath(node: YamlNode, path: String): String? = when (node) {
        is YamlNode.BoolValue -> path.ifEmpty { "/" }
        is YamlNode.Mapping -> {
            var found: String? = null
            for ((k, v) in node.entries) {
                found = findFirstBoolPath(v, "$path/$k")
                if (found != null) break
            }
            found
        }
        is YamlNode.Sequence -> {
            var found: String? = null
            for ((idx, item) in node.items.withIndex()) {
                found = findFirstBoolPath(item, "$path/$idx")
                if (found != null) break
            }
            found
        }
        is YamlNode.StringValue, is YamlNode.IntValue -> null
    }

    internal fun isPrivateDeclarationId(id: String): Boolean {
        val symbolPart = id.substringAfter('#', id)
        return symbolPart.contains("#private.") || symbolPart.contains("\$private")
    }

    private fun isKnownDependencyCoordinate(refModule: String, declaredDeps: Set<String>): Boolean {
        // Match group:artifact or group:artifact:version prefixes if coordinates differ only by version
        if (refModule in declaredDeps) return true
        val parts = refModule.split(':')
        if (parts.size >= 2) {
            val ga = "${parts[0]}:${parts[1]}"
            return declaredDeps.any { it == ga || it.startsWith("$ga:") }
        }
        return false
    }

    private fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || path.startsWith("\\")) return false
        if ('\\' in path || '\u0000' in path) return false
        if (path.length >= 2 && path[1] == ':') return false
        val segments = path.split('/')
        return segments.none { it.isEmpty() || it == "." || it == ".." }
    }

    private fun decodeManifest(root: YamlNode.Mapping): KotlManifest {
        val producerMap = root.reqMap("producer")
        val componentMap = root.reqMap("component")
        return KotlManifest(
            format = root.reqInt("format").toInt(),
            registry = root.reqStr("registry"),
            producer = ManifestProducer(
                compiler = producerMap.reqStr("compiler"),
                language = producerMap.reqStr("language"),
            ),
            component = ManifestComponent(
                coordinates = componentMap.reqStr("coordinates"),
                variant = componentMap.reqStr("variant"),
                sourceSets = componentMap.reqStrList("sourceSets"),
                archiveSha256 = componentMap.reqStr("archiveSha256"),
            ),
            status = ManifestStatus.fromWire(root.reqStr("status")),
            requirements = decodeRequirements(root.reqMap("requirements")),
            dependencies = root.reqStrList("dependencies"),
            files = root.reqSeq("files").map { decodeFile(it as YamlNode.Mapping) },
            checks = root.reqSeq("checks").map { decodeCheck(it as YamlNode.Mapping) },
            memory = (root["memory"] as? YamlNode.Mapping)?.let { decodeMemoryMetadata(it) },
        )
    }

    private fun decodeMemoryMetadata(map: YamlNode.Mapping): ManifestMemoryMetadata {
        val fnsMap = map.reqMap("functions")
        val functions = LinkedHashMap<String, ManifestFunctionMemoryEffect>(fnsMap.entries.size)
        for ((fnId, rawFn) in fnsMap.entries) {
            val fnMap = rawFn as? YamlNode.Mapping
                ?: throw ManifestValidationException(listOf("Memory function entry '$fnId' must be an object"))
            val paramsMap = fnMap.reqMap("parameters")
            val parameters = LinkedHashMap<String, ManifestParameterMemoryEffect>(paramsMap.entries.size)
            for ((paramName, rawParam) in paramsMap.entries) {
                val pMap = rawParam as? YamlNode.Mapping
                    ?: throw ManifestValidationException(listOf("Memory parameter '$paramName' in '$fnId' must be an object"))
                parameters[paramName] = ManifestParameterMemoryEffect(
                    access = pMap.reqStr("access"),
                    retained = pMap.reqBool("retained"),
                    consumed = pMap.reqBool("consumed"),
                )
            }
            val returnsMap = fnMap["returns"] as? YamlNode.Mapping
            val returnAliases = returnsMap?.reqStrList("aliases").orEmpty()
            functions[fnId] = ManifestFunctionMemoryEffect(
                parameters = parameters,
                returnAliases = returnAliases,
            )
        }
        return ManifestMemoryMetadata(functions = functions)
    }

    private fun decodeRequirements(map: YamlNode.Mapping): ManifestRequirements = ManifestRequirements(
        features = map.reqStrList("features"),
        apiIds = map.reqStrList("apiIds"),
        capabilities = map.reqStrList("capabilities"),
        unknown = map.reqStrList("unknown"),
    )

    private fun decodeFile(map: YamlNode.Mapping): ManifestFile = ManifestFile(
        path = map.reqStr("path"),
        sha256 = map.reqStr("sha256"),
        status = ManifestStatus.fromWire(map.reqStr("status")),
        requirements = decodeRequirements(map.reqMap("requirements")),
        declarations = map.reqSeq("declarations").map { decodeDeclaration(it as YamlNode.Mapping) },
    )

    private fun decodeDeclaration(map: YamlNode.Mapping): ManifestDeclaration = ManifestDeclaration(
        id = map.reqStr("id"),
        start = map.reqInt("start"),
        end = map.reqInt("end"),
        status = ManifestStatus.fromWire(map.reqStr("status")),
        requirements = decodeRequirements(map.reqMap("requirements")),
        references = map.reqStrList("references"),
    )

    private fun decodeCheck(map: YamlNode.Mapping): ManifestCheck = ManifestCheck(
        profile = map.reqStr("profile"),
        profileSha256 = map.reqStr("profileSha256"),
        scope = CheckScope.fromWire(map.reqStr("scope")),
        rootIds = map.reqStrList("rootIds"),
        scopeSha256 = map.reqStr("scopeSha256"),
        graphSha256 = map.reqStr("graphSha256"),
        method = CheckMethod.fromWire(map.reqStr("method")),
        result = CheckResultStatus.fromWire(map.reqStr("result")),
        assumptions = map.reqStrList("assumptions"),
    )

    private fun YamlNode.Mapping.reqStr(key: String): String =
        (this[key] as? YamlNode.StringValue)?.value
            ?: throw ManifestValidationException(listOf("Missing or non-string field '$key'"))

    private fun YamlNode.Mapping.reqInt(key: String): Long =
        (this[key] as? YamlNode.IntValue)?.value
            ?: throw ManifestValidationException(listOf("Missing or non-integer field '$key'"))

    private fun YamlNode.Mapping.reqBool(key: String): Boolean =
        (this[key] as? YamlNode.BoolValue)?.value
            ?: throw ManifestValidationException(listOf("Missing or non-boolean field '$key'"))

    private fun YamlNode.Mapping.reqMap(key: String): YamlNode.Mapping =
        (this[key] as? YamlNode.Mapping)
            ?: throw ManifestValidationException(listOf("Missing or non-object field '$key'"))

    private fun YamlNode.Mapping.reqSeq(key: String): List<YamlNode> =
        (this[key] as? YamlNode.Sequence)?.items
            ?: throw ManifestValidationException(listOf("Missing or non-array field '$key'"))

    private fun YamlNode.Mapping.reqStrList(key: String): List<String> =
        reqSeq(key).map {
            (it as? YamlNode.StringValue)?.value
                ?: throw ManifestValidationException(listOf("Non-string element in '$key'"))
        }
}
