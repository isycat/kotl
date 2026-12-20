package com.sunnychung.lib.multiplatform.kotlite.sourceindex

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

/**
 * Parses and validates Kotl manifest documents through three strict layers:
 * 1. [StrictYaml12.parseManifest] (wire framing, limits, anti-injection subset, duplicate keys)
 * 2. [Draft202012Validator] (bundled YAML-encoded Draft 2020-12 schema)
 * 3. Semantic invariants & integrity binding beyond JSON Schema.
 */
object ManifestValidator {

    fun parseAndValidate(
        bytes: ByteArray,
        limits: YamlLimits = YamlLimits(),
        expectedBinding: ExpectedComponentBinding? = null,
        schemaValidator: Draft202012Validator = Draft202012Validator.BUNDLED_MANIFEST_VALIDATOR,
    ): KotlManifest {
        val rootNode = StrictYaml12.parseManifest(bytes, limits)
        val schemaViolations = schemaValidator.validate(rootNode)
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
        schemaValidator: Draft202012Validator = Draft202012Validator.BUNDLED_MANIFEST_VALIDATOR,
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

        if (manifest.format != MANIFEST_FORMAT_VERSION) {
            errors += "Unsupported manifest format ${manifest.format} (expected $MANIFEST_FORMAT_VERSION)"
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
            val queue = ArrayDeque<String>()
            for (rootId in check.rootIds) {
                val decl = allDeclById[rootId]
                if (decl == null) {
                    errors += "Check '${check.profile}' rootId '$rootId' does not exist in this variant"
                } else {
                    if (isPrivateDeclarationId(rootId)) {
                        errors += "Check '${check.profile}' rootId '$rootId' references a private declaration"
                    }
                    if (check.result == CheckResultStatus.PASSED) {
                        if (decl.status != ManifestStatus.CHECKED) {
                            errors += "Passing check '${check.profile}' includes non-checked rootId '$rootId'"
                        }
                        if (visitedClosure.add(rootId)) {
                            queue.addLast(rootId)
                        }
                    }
                }
            }
            // Verify ALL local declarations transitively reachable from passing check roots are checked
            while (queue.isNotEmpty()) {
                val currentId = queue.removeFirst()
                val currentDecl = allDeclById[currentId] ?: continue
                for (ref in currentDecl.references) {
                    val localTarget = allDeclById[ref]
                    if (localTarget != null) {
                        if (localTarget.status != ManifestStatus.CHECKED) {
                            errors += "Passing check '${check.profile}' transitively references unchecked local declaration '$ref' from '$currentId'"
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

        if (errors.isNotEmpty()) {
            throw ManifestValidationException(errors)
        }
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
        )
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
