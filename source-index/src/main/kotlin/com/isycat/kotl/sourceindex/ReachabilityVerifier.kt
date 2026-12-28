package com.isycat.kotl.sourceindex

import com.isycat.kotl.error.ExecutionLimitException
import com.isycat.kotl.error.ParseException
import com.isycat.kotl.error.SemanticException
import com.isycat.kotl.model.SourcePosition
import com.isycat.kotl.tooling.v1.CheckedProgramView
import com.isycat.kotl.tooling.v1.DeclarationKind
import com.isycat.kotl.tooling.v1.DeclarationRecord
import com.isycat.kotl.tooling.v1.KotlFrontendV1
import com.isycat.kotl.tooling.v1.ModuleUnit
import com.isycat.kotl.tooling.v1.SourceUnit
import com.isycat.kotl.tooling.v1.SymbolVisibility

/** Severity of a dependency verification diagnostic. */
enum class DependencyDiagnosticSeverity {
    ERROR,
    WARNING,
}

/**
 * Actionable diagnostic naming exact coordinates, file/span, requesting call path, unavailable
 * feature/API/capability, selected variant, and considered alternatives.
 */
data class DependencyDiagnostic(
    val code: String,
    val severity: DependencyDiagnosticSeverity,
    val moduleId: String,
    val variant: String?,
    val file: String?,
    val startByte: Long?,
    val endByte: Long?,
    val line: Int?,
    val col: Int?,
    val callPath: List<String>,
    val unavailableItem: String?,
    val targetProfile: String,
    val consideredAlternatives: List<String>,
    val message: String,
) {
    fun format(): String = buildString {
        append('[').append(code).append("] ")
        append(message)
        append(" (module=").append(moduleId)
        variant?.let { append(", variant=").append(it) }
        file?.let {
            append(", file=").append(it)
            if (line != null && col != null) append(':').append(line).append(':').append(col)
            if (startByte != null && endByte != null) append(" [bytes ").append(startByte).append("..").append(endByte).append(')')
        }
        append(", profile=").append(targetProfile)
        if (callPath.isNotEmpty()) append(", callPath=").append(callPath.joinToString(" -> "))
        unavailableItem?.let { append(", unavailable=").append(it) }
        if (consideredAlternatives.isNotEmpty()) append(", alternatives=").append(consideredAlternatives.joinToString(", "))
        append(')')
    }
}

/** Verification mode: selective demand-driven reachability vs full unfiltered reference mode. */
enum class VerificationMode {
    SELECTIVE,
    FULL_REFERENCE,
}

/** Policy governing how optional published manifest hints are validated during verification. */
data class ManifestHintPolicy(
    val verifyHints: Boolean = true,
    val failOnIntegrityMismatch: Boolean = true,
)

/** Input module with scanned source summaries, digests, licenses, and optional manifest hint. */
data class IndexedModuleInput(
    val moduleId: String,
    val variant: String = "jvm-sources",
    val archiveSha256: String,
    val sourceSets: List<String> = listOf("main"),
    val selectionReason: String = "direct",
    val dependencies: List<String> = emptyList(),
    val files: List<SourceFileEntry>,
    val scannedFiles: List<ScannedFile>,
    val licenses: List<LicenseEntry> = emptyList(),
    val optionalManifestBytes: ByteArray? = null,
    val missingSourceReason: String? = null,
    val hasClassFilesOnly: Boolean = false,
    val hasJavaFiles: Boolean = false,
    val consideredAlternatives: List<String> = emptyList(),
)

/** Result of application consumption verification. */
data class ConsumptionVerificationResult(
    val success: Boolean,
    val mode: VerificationMode,
    val profileId: String,
    val profileSha256: String,
    val graphSha256: String,
    val checkedProgram: CheckedProgramView?,
    val approvedBundle: ApprovedModuleBundle?,
    val includedDeclarationIds: Set<String>,
    val excludedDeclarationIds: Set<String>,
    val fullBodiesAnalyzed: Int,
    val diagnostics: List<DependencyDiagnostic>,
)

/** Result of library publication verification producing a finalized [KotlManifest]. */
data class PublicationVerificationResult(
    val success: Boolean,
    val profileId: String,
    val scope: CheckScope,
    val method: CheckMethod,
    val checkRecord: ManifestCheck?,
    val manifest: KotlManifest?,
    val fullBodiesAnalyzed: Int,
    val diagnostics: List<DependencyDiagnostic>,
)

/**
 * Demand-driven reachability and compatibility verifier backed by [KotlFrontendV1].
 *
 * Supports:
 * 1. Application consumption mode ([verifyConsumption]): selective work-queue reachability that
 *    preserves Kotlin overload resolution, competing overloads, and relevant top-level initializers,
 *    plus a full-analysis reference mode ([VerificationMode.FULL_REFERENCE]) for parity testing.
 * 2. Publication verification mode ([verifyPublication]): verifies ALL exported public API roots
 *    (or explicitly requested `selected-api` roots), including default parameter expressions,
 *    constructors, extension receivers, and internal transitive dependencies, optionally executing
 *    library test snippets in the sandboxed interpreter, and emitting a validated [KotlManifest].
 */
object ReachabilityVerifier {

    private val KOTLIN_OPERATOR_NAMES = setOf(
        "plus", "minus", "times", "div", "rem", "rangeTo", "rangeUntil",
        "unaryPlus", "unaryMinus", "not", "inc", "dec",
        "contains", "get", "set", "invoke",
        "plusAssign", "minusAssign", "timesAssign", "divAssign", "remAssign",
        "equals", "compareTo", "iterator", "hasNext", "next",
        "getValue", "setValue", "provideDelegate",
        "component1", "component2", "component3", "component4", "component5",
    )

    /**
     * Verifies an application [consumerModuleId] and its resolved [modules] against [profile].
     */
    fun verifyConsumption(
        consumerModuleId: String,
        modules: List<IndexedModuleInput>,
        profile: CompatibilityProfile,
        entryExpression: String? = null,
        mode: VerificationMode = VerificationMode.SELECTIVE,
        hintPolicy: ManifestHintPolicy = ManifestHintPolicy(),
    ): ConsumptionVerificationResult {
        val diagnostics = ArrayList<DependencyDiagnostic>()
        val moduleById = modules.associateBy { it.moduleId }
        if (consumerModuleId !in moduleById) {
            return failConsumption(
                mode, profile, "",
                listOf(
                    diag(
                        code = "MISSING_CONSUMER_MODULE",
                        moduleId = consumerModuleId,
                        profile = profile.id,
                        message = "Consumer module '$consumerModuleId' not found in resolved graph",
                    )
                ),
            )
        }

        // 1. Validate optional manifest hints & reject missing/JAR-only source dependencies
        val hintValidation = validateModuleHintsAndSources(modules, profile, hintPolicy)
        diagnostics += hintValidation.diagnostics
        if (diagnostics.any { it.severity == DependencyDiagnosticSeverity.ERROR }) {
            return failConsumption(mode, profile, "", diagnostics)
        }

        val topo = topologicalOrder(modules, moduleById, profile.id)
        if (topo.cycleDiagnostic != null) {
            diagnostics += topo.cycleDiagnostic
            return failConsumption(mode, profile, "", diagnostics)
        }
        val orderedModules = topo.ordered
        val visibleModulesByMod = computeVisibleModules(orderedModules)
        val allDeclsById = LinkedHashMap<String, Pair<IndexedModuleInput, ScannedDeclaration>>()
        for (mod in orderedModules) {
            for (sf in mod.scannedFiles) {
                for (d in sf.declarations) {
                    allDeclsById[d.id] = mod to d
                }
            }
        }

        // 2. Determine reachable declaration set & call paths
        val closure = if (mode == VerificationMode.FULL_REFERENCE) {
            fullClosure(orderedModules)
        } else {
            computeSelectiveClosure(
                rootModuleIds = listOf(consumerModuleId),
                explicitRootDeclIds = null,
                entryExpression = entryExpression,
                orderedModules = orderedModules,
                moduleById = moduleById,
                visibleModulesByMod = visibleModulesByMod,
            )
        }

        val excludedDeclIds = allDeclsById.keys - closure.includedDeclIds

        // 3. Check KMP expect/actual completeness on all reachable declarations
        val expectErrors = verifyExpectActual(
            orderedModules = orderedModules,
            includedDeclIds = closure.includedDeclIds,
            callPaths = closure.callPaths,
            profile = profile,
        )
        if (expectErrors.isNotEmpty()) {
            diagnostics += expectErrors
            return failConsumption(mode, profile, "", diagnostics, closure.includedDeclIds, excludedDeclIds)
        }

        // 4. Materialize filtered ModuleUnits (preserving exact original line numbers & offsets!)
        val filtered = materializeModules(
            orderedModules = orderedModules,
            touchedModules = closure.touchedModules,
            fullKeepModules = if (mode == VerificationMode.FULL_REFERENCE) orderedModules.map { it.moduleId }.toSet() else setOf(consumerModuleId),
            includedDeclIds = closure.includedDeclIds,
        )

        val env = profile.createEnvironment()
        val graphSha = computeConsumptionGraphSha(
            orderedModules = filtered.includedModuleInputs,
            profile = profile,
            envFingerprint = env.policyFingerprint,
            mode = mode,
        )

        // 5. Run KotlFrontendV1.checkModules
        val checkedView = try {
            KotlFrontendV1.checkModules(
                modules = filtered.moduleUnits,
                environment = env,
                entryExpression = entryExpression,
            )
        } catch (e: ParseException) {
            diagnostics += mapFrontendFailure(
                code = "PARSE_ERROR",
                pos = e.position,
                message = e.detail.ifEmpty { e.message ?: "Parse failure" },
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return failConsumption(mode, profile, graphSha, diagnostics, closure.includedDeclIds, excludedDeclIds)
        } catch (e: SemanticException) {
            diagnostics += mapFrontendFailure(
                code = "SEMANTIC_ERROR",
                pos = e.position,
                message = e.detail.ifEmpty { e.message ?: "Semantic failure" },
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return failConsumption(mode, profile, graphSha, diagnostics, closure.includedDeclIds, excludedDeclIds)
        } catch (e: ExecutionLimitException) {
            diagnostics += mapFrontendFailure(
                code = "FRONTEND_LIMIT_OR_POLICY",
                pos = e.position,
                message = e.message ?: "Frontend policy/budget exceeded",
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return failConsumption(mode, profile, graphSha, diagnostics, closure.includedDeclIds, excludedDeclIds)
        } catch (e: RuntimeException) {
            diagnostics += mapFrontendFailure(
                code = "SEMANTIC_ERROR",
                pos = null,
                message = e.message ?: e::class.simpleName ?: "Frontend check failed",
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return failConsumption(mode, profile, graphSha, diagnostics, closure.includedDeclIds, excludedDeclIds)
        }

        // 6. Enforce profile feature set, capability grants, zero unknowns, and published v2 memory contracts
        val policyErrors = checkProgramAgainstProfile(
            checkedView = checkedView,
            orderedModules = orderedModules,
            callPaths = closure.callPaths,
            profile = profile,
        )
        val memoryContractErrors = verifyPublishedMemoryContractsForModules(
            parsedManifestsByModule = hintValidation.parsedManifestsByModule,
            checkedView = checkedView,
            orderedModules = orderedModules,
            callPaths = closure.callPaths,
            profile = profile,
        )
        if (policyErrors.isNotEmpty() || memoryContractErrors.isNotEmpty()) {
            diagnostics += policyErrors
            diagnostics += memoryContractErrors
            return failConsumption(
                mode = mode,
                profile = profile,
                graphSha = graphSha,
                diagnostics = diagnostics,
                included = closure.includedDeclIds,
                excluded = excludedDeclIds,
                checkedView = checkedView,
            )
        }

        val bundle = buildApprovedBundle(
            profile = profile,
            envFingerprint = env.policyFingerprint,
            graphSha = graphSha,
            filtered = filtered,
        )

        return ConsumptionVerificationResult(
            success = true,
            mode = mode,
            profileId = profile.id,
            profileSha256 = profile.profileSha256,
            graphSha256 = graphSha,
            checkedProgram = checkedView,
            approvedBundle = bundle,
            includedDeclarationIds = closure.includedDeclIds,
            excludedDeclarationIds = excludedDeclIds,
            fullBodiesAnalyzed = checkedView.declarations.size,
            diagnostics = diagnostics,
        )
    }

    /**
     * Verifies a library [libraryModuleId] for publication under [profile] and [scope], producing
     * a validated [KotlManifest] carrying the finalized [ManifestCheck] entry.
     */
    fun verifyPublication(
        libraryModuleId: String,
        modules: List<IndexedModuleInput>,
        profile: CompatibilityProfile,
        scope: CheckScope = CheckScope.PUBLIC_API,
        selectedRootIds: List<String> = emptyList(),
        testSnippets: List<String> = emptyList(),
        producer: ManifestProducer = ManifestProducer(),
        hintPolicy: ManifestHintPolicy = ManifestHintPolicy(),
        includeMemoryMetadata: Boolean = true,
        conditionalAssumptions: List<String> = emptyList(),
        resultStatus: CheckResultStatus = if (conditionalAssumptions.isEmpty()) CheckResultStatus.PASSED else CheckResultStatus.CONDITIONAL,
    ): PublicationVerificationResult {
        val diagnostics = ArrayList<DependencyDiagnostic>()
        val moduleById = modules.associateBy { it.moduleId }
        val libMod = moduleById[libraryModuleId]
            ?: return PublicationVerificationResult(
                success = false,
                profileId = profile.id,
                scope = scope,
                method = if (testSnippets.isEmpty()) CheckMethod.STATIC else CheckMethod.STATIC_AND_EXECUTED,
                checkRecord = null,
                manifest = null,
                fullBodiesAnalyzed = 0,
                diagnostics = listOf(
                    diag(
                        code = "MISSING_LIBRARY_MODULE",
                        moduleId = libraryModuleId,
                        profile = profile.id,
                        message = "Library module '$libraryModuleId' not found",
                    )
                ),
            )

        val method = if (testSnippets.isEmpty()) CheckMethod.STATIC else CheckMethod.STATIC_AND_EXECUTED

        // Validate sources & hints across graph
        val hintValidation = validateModuleHintsAndSources(modules, profile, hintPolicy)
        diagnostics += hintValidation.diagnostics
        if (diagnostics.any { it.severity == DependencyDiagnosticSeverity.ERROR }) {
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        }

        // Reject uncertain files in the published library itself
        for (sf in libMod.scannedFiles) {
            if (sf.uncertain) {
                diagnostics += diag(
                    code = "UNCERTAIN_SOURCE_SYNTAX",
                    moduleId = libMod.moduleId,
                    variant = libMod.variant,
                    file = sf.path,
                    profile = profile.id,
                    message = "Published file '${sf.path}' has uncertain syntax boundaries: ${sf.uncertaintyReasons.joinToString(", ")}",
                )
            }
        }
        if (diagnostics.any { it.severity == DependencyDiagnosticSeverity.ERROR }) {
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        }

        val libDeclsById = LinkedHashMap<String, ScannedDeclaration>()
        for (sf in libMod.scannedFiles) {
            for (d in sf.declarations) {
                libDeclsById[d.id] = d
            }
        }

        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val rootIds: List<String> = when (scope) {
            CheckScope.PUBLIC_API -> {
                libDeclsById.values
                    .filter { it.visibility == SymbolVisibility.PUBLIC }
                    .map { it.id }
                    .distinct()
                    .sortedWith(cmp)
            }
            CheckScope.SELECTED_API -> {
                if (selectedRootIds.isEmpty()) {
                    diagnostics += diag(
                        code = "EMPTY_SELECTED_API",
                        moduleId = libMod.moduleId,
                        variant = libMod.variant,
                        profile = profile.id,
                        message = "selected-api scope requires at least one root declaration ID",
                    )
                    return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
                }
                for (reqId in selectedRootIds) {
                    val found = libDeclsById[reqId]
                    if (found == null) {
                        diagnostics += diag(
                            code = "MISSING_PROMISED_ROOT",
                            moduleId = libMod.moduleId,
                            variant = libMod.variant,
                            profile = profile.id,
                            unavailableItem = reqId,
                            message = "Promised selected-api root '$reqId' does not exist in '${libMod.moduleId}'",
                        )
                    } else if (found.visibility == SymbolVisibility.PRIVATE) {
                        diagnostics += diag(
                            code = "PRIVATE_PROMISED_ROOT",
                            moduleId = libMod.moduleId,
                            variant = libMod.variant,
                            file = found.filePath,
                            startByte = found.startByte,
                            endByte = found.endByte,
                            profile = profile.id,
                            unavailableItem = reqId,
                            message = "Promised selected-api root '$reqId' cannot be private",
                        )
                    }
                }
                if (diagnostics.any { it.severity == DependencyDiagnosticSeverity.ERROR }) {
                    return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
                }
                selectedRootIds.distinct().sortedWith(cmp)
            }
        }

        if (rootIds.isEmpty()) {
            diagnostics += diag(
                code = "EMPTY_PUBLIC_API",
                moduleId = libMod.moduleId,
                variant = libMod.variant,
                profile = profile.id,
                message = "Library '${libMod.moduleId}' exports no public declarations to verify",
            )
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        }

        val topo = topologicalOrder(modules, moduleById, profile.id)
        if (topo.cycleDiagnostic != null) {
            diagnostics += topo.cycleDiagnostic
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        }
        val orderedModules = topo.ordered
        val visibleModulesByMod = computeVisibleModules(orderedModules)

        val closure = if (scope == CheckScope.PUBLIC_API) {
            // Public API verifies ALL declarations in the library + transitive dependency closure
            computeSelectiveClosure(
                rootModuleIds = listOf(libraryModuleId),
                explicitRootDeclIds = libDeclsById.keys,
                entryExpression = null,
                orderedModules = orderedModules,
                moduleById = moduleById,
                visibleModulesByMod = visibleModulesByMod,
            )
        } else {
            computeSelectiveClosure(
                rootModuleIds = emptyList(),
                explicitRootDeclIds = rootIds.toSet(),
                entryExpression = null,
                orderedModules = orderedModules,
                moduleById = moduleById,
                visibleModulesByMod = visibleModulesByMod,
            )
        }

        val expectErrors = verifyExpectActual(
            orderedModules = orderedModules,
            includedDeclIds = closure.includedDeclIds,
            callPaths = closure.callPaths,
            profile = profile,
        )
        if (expectErrors.isNotEmpty()) {
            diagnostics += expectErrors
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        }

        val filtered = materializeModules(
            orderedModules = orderedModules,
            touchedModules = closure.touchedModules,
            fullKeepModules = if (scope == CheckScope.PUBLIC_API) setOf(libraryModuleId) else emptySet(),
            includedDeclIds = closure.includedDeclIds,
        )

        val env = profile.createEnvironment()
        val checkedView = try {
            KotlFrontendV1.checkModules(modules = filtered.moduleUnits, environment = env)
        } catch (e: ParseException) {
            diagnostics += mapFrontendFailure(
                code = "PUBLICATION_PARSE_ERROR",
                pos = e.position,
                message = e.detail.ifEmpty { e.message ?: "Parse failure in promised API" },
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        } catch (e: SemanticException) {
            diagnostics += mapFrontendFailure(
                code = "PUBLICATION_SEMANTIC_ERROR",
                pos = e.position,
                message = e.detail.ifEmpty { e.message ?: "Semantic failure in promised API" },
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        } catch (e: ExecutionLimitException) {
            diagnostics += mapFrontendFailure(
                code = "PUBLICATION_POLICY_ERROR",
                pos = e.position,
                message = e.message ?: "Policy violation in promised API",
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        } catch (e: RuntimeException) {
            diagnostics += mapFrontendFailure(
                code = "PUBLICATION_SEMANTIC_ERROR",
                pos = null,
                message = e.message ?: e::class.simpleName ?: "Frontend check failed in promised API",
                orderedModules = orderedModules,
                callPaths = closure.callPaths,
                profile = profile,
            )
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, 0, diagnostics)
        }

        val policyErrors = checkProgramAgainstProfile(
            checkedView = checkedView,
            orderedModules = orderedModules,
            callPaths = closure.callPaths,
            profile = profile,
        )
        val memoryContractErrors = verifyPublishedMemoryContractsForModules(
            parsedManifestsByModule = hintValidation.parsedManifestsByModule,
            checkedView = checkedView,
            orderedModules = orderedModules,
            callPaths = closure.callPaths,
            profile = profile,
        )
        if (policyErrors.isNotEmpty() || memoryContractErrors.isNotEmpty()) {
            diagnostics += policyErrors
            diagnostics += memoryContractErrors
            return PublicationVerificationResult(false, profile.id, scope, method, null, null, checkedView.declarations.size, diagnostics)
        }

        // Optional execution of library test snippets in sandboxed interpreter
        for ((idx, snippet) in testSnippets.withIndex()) {
            try {
                val execEnv = profile.createEnvironment()
                val snippetView = KotlFrontendV1.checkModules(
                    modules = filtered.moduleUnits,
                    environment = execEnv,
                    entryExpression = snippet,
                )
                val snippetPolicyErrors = checkProgramAgainstProfile(
                    checkedView = snippetView,
                    orderedModules = orderedModules,
                    callPaths = closure.callPaths,
                    profile = profile,
                )
                if (snippetPolicyErrors.isNotEmpty()) {
                    diagnostics += snippetPolicyErrors
                    return PublicationVerificationResult(false, profile.id, scope, method, null, null, checkedView.declarations.size, diagnostics)
                }
                val interp = KotlFrontendV1.createModuleInterpreter(
                    modules = filtered.moduleUnits,
                    environment = execEnv,
                    entryExpression = snippet,
                )
                interp.eval()
            } catch (e: Throwable) {
                diagnostics += diag(
                    code = "PUBLICATION_TEST_EXECUTION_FAILED",
                    moduleId = libMod.moduleId,
                    variant = libMod.variant,
                    profile = profile.id,
                    message = "Library test snippet #$idx failed under profile '${profile.id}': ${e.message}",
                )
                return PublicationVerificationResult(false, profile.id, scope, method, null, null, checkedView.declarations.size, diagnostics)
            }
        }

        // Build verified ManifestCheck + finalized KotlManifest
        val scopeSha = ManifestHashes.computeScopeSha256(scope.wireValue, rootIds)
        val graphRecords = buildList {
            add(GraphInputRecord("root-archive", libMod.moduleId, libMod.variant, libMod.archiveSha256))
            for (dep in orderedModules) {
                if (dep.moduleId != libMod.moduleId && dep.moduleId in closure.touchedModules) {
                    add(GraphInputRecord("dependency-source", dep.moduleId, dep.variant, dep.archiveSha256))
                }
            }
            add(
                GraphInputRecord(
                    kind = "environment",
                    id = profile.id,
                    variant = profile.registryId,
                    sha256 = ManifestHashes.sha256Hex(env.policyFingerprint),
                )
            )
            add(
                GraphInputRecord(
                    kind = "verification-options",
                    id = scope.wireValue,
                    variant = method.wireValue,
                    sha256 = ManifestHashes.sha256Hex(
                        "${scope.wireValue}|${method.wireValue}|${profile.allowedCapabilities.sorted().joinToString(",")}"
                    ),
                )
            )
        }
        val graphSha = ManifestHashes.computeGraphSha256(
            compiler = producer.compiler,
            language = producer.language,
            registry = profile.registryId,
            profileSha256 = profile.profileSha256,
            scopeSha256 = scopeSha,
            records = graphRecords,
        )

        val sortedAssumptions = conditionalAssumptions.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sortedWith(cmp)
        val checkEntry = ManifestCheck(
            profile = profile.id,
            profileSha256 = profile.profileSha256,
            scope = scope,
            rootIds = rootIds,
            scopeSha256 = scopeSha,
            graphSha256 = graphSha,
            method = method,
            result = resultStatus,
            assumptions = sortedAssumptions,
        )

        val manifest = buildManifestFromVerification(
            libMod = libMod,
            checkedView = checkedView,
            checkedDeclIds = closure.includedDeclIds,
            checks = listOf(checkEntry),
            producer = producer,
            includeMemoryMetadata = includeMemoryMetadata,
        )
        ManifestValidator.validateInvariants(
            manifest = manifest,
            expectedBinding = ExpectedComponentBinding(
                coordinates = libMod.moduleId,
                variant = libMod.variant,
                archiveSha256 = libMod.archiveSha256,
                fileBytesByPath = libMod.files.associate { it.path to it.bytes },
            ),
        )

        return PublicationVerificationResult(
            success = true,
            profileId = profile.id,
            scope = scope,
            method = method,
            checkRecord = checkEntry,
            manifest = manifest,
            fullBodiesAnalyzed = checkedView.declarations.size,
            diagnostics = diagnostics,
        )
    }

    /**
     * Generates a discovery-only `indexed` manifest (with `checks: []`) for a library without
     * publication promises.
     */
    fun buildDiscoveryManifest(
        libMod: IndexedModuleInput,
        producer: ManifestProducer = ManifestProducer(),
    ): KotlManifest {
        val manifestFiles = libMod.scannedFiles.map { it.toIndexedManifestFile() }
        val raw = KotlManifest(
            format = MANIFEST_FORMAT_VERSION,
            registry = MANIFEST_REGISTRY_CORE_1,
            producer = producer,
            component = ManifestComponent(
                coordinates = libMod.moduleId,
                variant = libMod.variant,
                sourceSets = libMod.sourceSets,
                archiveSha256 = libMod.archiveSha256,
            ),
            status = ManifestStatus.INDEXED,
            requirements = ManifestRequirements.EMPTY,
            dependencies = libMod.dependencies,
            files = manifestFiles,
            checks = emptyList(),
        )
        val canonical = ManifestEmitter.canonicalize(raw)
        ManifestValidator.validateInvariants(
            manifest = canonical,
            expectedBinding = ExpectedComponentBinding(
                coordinates = libMod.moduleId,
                variant = libMod.variant,
                archiveSha256 = libMod.archiveSha256,
                fileBytesByPath = libMod.files.associate { it.path to it.bytes },
            ),
        )
        return canonical
    }

    /**
     * Merges multiple verified publication check entries (e.g. from multiple promised profiles) into
     * one canonical, validated [KotlManifest].
     */
    fun finalizeManifestWithChecks(
        libMod: IndexedModuleInput,
        checkedView: CheckedProgramView?,
        checkedDeclIds: Set<String>,
        checks: List<ManifestCheck>,
        producer: ManifestProducer = ManifestProducer(),
        includeMemoryMetadata: Boolean = true,
    ): KotlManifest {
        val manifest = if (checkedView != null) {
            buildManifestFromVerification(libMod, checkedView, checkedDeclIds, checks, producer, includeMemoryMetadata)
        } else {
            buildDiscoveryManifest(libMod, producer)
        }
        ManifestValidator.validateInvariants(
            manifest = manifest,
            expectedBinding = ExpectedComponentBinding(
                coordinates = libMod.moduleId,
                variant = libMod.variant,
                archiveSha256 = libMod.archiveSha256,
                fileBytesByPath = libMod.files.associate { it.path to it.bytes },
            ),
        )
        return manifest
    }

    private fun buildManifestFromVerification(
        libMod: IndexedModuleInput,
        checkedView: CheckedProgramView,
        checkedDeclIds: Set<String>,
        checks: List<ManifestCheck>,
        producer: ManifestProducer,
        includeMemoryMetadata: Boolean = true,
    ): KotlManifest {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        // Match CheckedProgramView declarations back to scanned declarations by (file, name, startOffset)
        val checkedRecordsByFile = checkedView.declarations
            .filter { it.moduleId == libMod.moduleId }
            .groupBy { it.file }

        // Map (moduleId, frontendId) -> canonical manifest declaration ID for collision-free translation.
        // Member declarations (methods/properties inside top-level classes) map to their enclosing top-level
        // declaration ID and aggregate their direct requirements/references into it.
        val frontendIdToManifestId = LinkedHashMap<Pair<String, String>, String>()
        val recordsByManifestId = LinkedHashMap<String, MutableList<DeclarationRecord>>()
        val allLibDecls = libMod.scannedFiles.flatMap { it.declarations }
        val libPkgTypes = declaredTypesByPackage(libMod)

        for (sf in libMod.scannedFiles) {
            val fileChecked = checkedRecordsByFile[sf.path].orEmpty()
            for (sd in sf.declarations) {
                val matched = matchCheckedRecord(sd, fileChecked)
                if (matched != null) {
                    frontendIdToManifestId[libMod.moduleId to matched.id] = sd.id
                    recordsByManifestId.getOrPut(sd.id) { ArrayList() }.add(matched)
                }
            }
            // Attach member records (contained within a top-level declaration's char span) to their owner
            for (dr in fileChecked) {
                if ((libMod.moduleId to dr.id) in frontendIdToManifestId) continue
                val owner = sf.declarations.firstOrNull { sd ->
                    dr.span.startOffset in sd.startChar..sd.endChar
                }
                if (owner != null) {
                    frontendIdToManifestId[libMod.moduleId to dr.id] = owner.id
                    recordsByManifestId.getOrPut(owner.id) { ArrayList() }.add(dr)
                }
            }
        }
        // Map external checked declarations strictly keyed by (moduleId, id)
        val externalModuleByFrontendId = LinkedHashMap<String, MutableSet<String>>()
        for (dr in checkedView.declarations) {
            if (dr.moduleId != libMod.moduleId) {
                frontendIdToManifestId.putIfAbsent(dr.moduleId to dr.id, "${dr.moduleId}#${dr.id}")
                externalModuleByFrontendId.getOrPut(dr.id) { LinkedHashSet() }.add(dr.moduleId)
            }
        }

        fun resolveRefToManifestId(refId: String): String? {
            frontendIdToManifestId[libMod.moduleId to refId]?.let { return it }
            val extMods = externalModuleByFrontendId[refId].orEmpty()
            val singleMod = extMods.singleOrNull()
                ?: extMods.firstOrNull { it in libMod.dependencies }
                ?: extMods.firstOrNull()
            return singleMod?.let { frontendIdToManifestId[it to refId] }
        }

        val manifestFiles = libMod.scannedFiles.map { sf ->
            val decls = sf.declarations.map { sd ->
                val isChecked = sd.id in checkedDeclIds
                val matchedRecords = if (isChecked) {
                    recordsByManifestId[sd.id].orEmpty().ifEmpty {
                        // If this is an `expect` stub whose paired `actual` was compiled, reuse the `actual`'s records
                        if (sd.isExpect) {
                            val pairedActual = allLibDecls.firstOrNull {
                                it.isActual && matchesExpectActual(sd, it, libPkgTypes)
                            }
                            pairedActual?.let { recordsByManifestId[it.id].orEmpty() }.orEmpty()
                        } else emptyList()
                    }
                } else emptyList()
                if (matchedRecords.isNotEmpty()) {
                    val refs = matchedRecords
                        .flatMap { it.directReferences }
                        .mapNotNull { refId -> resolveRefToManifestId(refId) }
                        .filter { it != sd.id }
                        .distinct()
                        .sortedWith(cmp)
                    val features = matchedRecords.flatMap { it.directFeatures }.distinct().sortedWith(cmp)
                    val apiIds = matchedRecords.flatMap { it.directApiIds }.distinct().sortedWith(cmp)
                    val caps = matchedRecords.flatMap { it.directCapabilities }.distinct().sortedWith(cmp)
                    val unknowns = matchedRecords.flatMap { it.unknownFacts }.distinct().sortedWith(cmp)
                    ManifestDeclaration(
                        id = sd.id,
                        start = sd.startByte,
                        end = sd.endByte,
                        status = ManifestStatus.CHECKED,
                        requirements = ManifestRequirements(
                            features = features,
                            apiIds = apiIds,
                            capabilities = caps,
                            unknown = unknowns,
                        ),
                        references = refs,
                    )
                } else if (isChecked) {
                    ManifestDeclaration(
                        id = sd.id,
                        start = sd.startByte,
                        end = sd.endByte,
                        status = ManifestStatus.CHECKED,
                        requirements = ManifestRequirements(
                            features = sd.provisionalFeatures.sortedWith(cmp),
                            apiIds = emptyList(),
                            capabilities = emptyList(),
                            unknown = emptyList(),
                        ),
                        references = emptyList(),
                    )
                } else {
                    ManifestDeclaration(
                        id = sd.id,
                        start = sd.startByte,
                        end = sd.endByte,
                        status = ManifestStatus.INDEXED,
                        requirements = ManifestRequirements(
                            features = sd.provisionalFeatures.sortedWith(cmp),
                            apiIds = emptyList(),
                            capabilities = emptyList(),
                            unknown = sd.provisionalUnknowns.sortedWith(cmp),
                        ),
                        references = emptyList(),
                    )
                }
            }
            val fileAllChecked = decls.all { it.status == ManifestStatus.CHECKED } && !sf.uncertain
            ManifestFile(
                path = sf.path,
                sha256 = sf.sha256,
                status = if (fileAllChecked) ManifestStatus.CHECKED else ManifestStatus.INDEXED,
                requirements = ManifestRequirements.EMPTY,
                declarations = decls,
            )
        }
        val allChecked = manifestFiles.all { it.status == ManifestStatus.CHECKED }
        val memoryMetadata: ManifestMemoryMetadata? = if (includeMemoryMetadata) {
            val libFunctionIds = checkedView.declarations
                .filter { it.moduleId == libMod.moduleId && it.kind == DeclarationKind.FUNCTION }
                .map { it.id }
                .toSet()
            val libEffects = checkedView.memoryEffects.filterKeys { it in libFunctionIds }
            ManifestMemoryMetadata.fromFrontendEffects(libEffects)
        } else {
            null
        }
        val raw = KotlManifest(
            format = if (memoryMetadata != null) MANIFEST_FORMAT_VERSION_V2 else MANIFEST_FORMAT_VERSION,
            registry = MANIFEST_REGISTRY_CORE_1,
            producer = producer,
            component = ManifestComponent(
                coordinates = libMod.moduleId,
                variant = libMod.variant,
                sourceSets = libMod.sourceSets,
                archiveSha256 = libMod.archiveSha256,
            ),
            status = if (allChecked) ManifestStatus.CHECKED else ManifestStatus.INDEXED,
            requirements = ManifestRequirements.EMPTY,
            dependencies = libMod.dependencies,
            files = manifestFiles,
            checks = checks,
            memory = memoryMetadata,
        )
        return ManifestEmitter.canonicalize(raw)
    }

    private fun matchCheckedRecord(
        scanned: ScannedDeclaration,
        candidates: List<DeclarationRecord>,
    ): DeclarationRecord? {
        val byName = candidates.filter { it.name == scanned.name && it.kind == scanned.kind }
        if (byName.isEmpty()) return null
        if (byName.size == 1) return byName.single()
        // Disambiguate overloads by closest source span within declaration char range
        return byName.firstOrNull { it.span.startOffset in scanned.startChar..scanned.endChar }
            ?: byName.minByOrNull { kotlin.math.abs(it.span.startOffset - scanned.startChar) }
    }

    private data class HintValidationResult(
        val diagnostics: List<DependencyDiagnostic>,
        val parsedManifestsByModule: Map<String, KotlManifest>,
    )

    private fun validateModuleHintsAndSources(
        modules: List<IndexedModuleInput>,
        profile: CompatibilityProfile,
        hintPolicy: ManifestHintPolicy,
    ): HintValidationResult {
        val diagnostics = ArrayList<DependencyDiagnostic>()
        val parsedManifests = LinkedHashMap<String, KotlManifest>()
        for (mod in modules) {
            if (mod.files.isEmpty() && mod.hasJavaFiles) {
                diagnostics += diag(
                    code = "JAVA_ONLY_SOURCE",
                    moduleId = mod.moduleId,
                    variant = mod.variant,
                    profile = profile.id,
                    alternatives = mod.consideredAlternatives,
                    message = "Dependency '${mod.moduleId}' contains Java (.java) sources and no Kotlin (.kt) sources; " +
                        "Java sources cannot be analyzed or executed by Kotl",
                )
                continue
            }
            if (mod.missingSourceReason != null || (mod.files.isEmpty() && mod.hasClassFilesOnly)) {
                diagnostics += diag(
                    code = "MISSING_SOURCE",
                    moduleId = mod.moduleId,
                    variant = mod.variant,
                    profile = profile.id,
                    alternatives = mod.consideredAlternatives,
                    message = "Missing Kotlin source for '${mod.moduleId}' " +
                        "(${mod.missingSourceReason ?: "JAR-only binary artifact"}; binary execution is forbidden)",
                )
                continue
            }
            if (hintPolicy.verifyHints && mod.optionalManifestBytes != null) {
                val binding = ExpectedComponentBinding(
                    coordinates = mod.moduleId,
                    variant = mod.variant,
                    archiveSha256 = mod.archiveSha256,
                    fileBytesByPath = mod.files.associate { it.path to it.bytes },
                )
                try {
                    val parsed = ManifestValidator.parseAndValidate(
                        bytes = mod.optionalManifestBytes,
                        expectedBinding = binding,
                    )
                    parsedManifests[mod.moduleId] = parsed
                } catch (e: ManifestIntegrityException) {
                    if (hintPolicy.failOnIntegrityMismatch) {
                        diagnostics += diag(
                            code = "MANIFEST_INTEGRITY_FAILURE",
                            moduleId = mod.moduleId,
                            variant = mod.variant,
                            profile = profile.id,
                            message = "Manifest integrity violation for '${mod.moduleId}': ${e.message}",
                        )
                    } else {
                        diagnostics += diag(
                            code = "MANIFEST_HINT_IGNORED",
                            severity = DependencyDiagnosticSeverity.WARNING,
                            moduleId = mod.moduleId,
                            variant = mod.variant,
                            profile = profile.id,
                            message = "Ignoring mismatched manifest hint for '${mod.moduleId}' and reanalyzing source: ${e.message}",
                        )
                    }
                } catch (e: RuntimeException) {
                    // Malformed, stale, forged, or limit-exceeding optional manifest hint
                    diagnostics += diag(
                        code = "MANIFEST_HINT_IGNORED",
                        severity = DependencyDiagnosticSeverity.WARNING,
                        moduleId = mod.moduleId,
                        variant = mod.variant,
                        profile = profile.id,
                        message = "Ignoring invalid/untrusted manifest hint for '${mod.moduleId}' and reanalyzing source: ${e.message}",
                    )
                }
            }
        }
        return HintValidationResult(diagnostics = diagnostics, parsedManifestsByModule = parsedManifests)
    }

    private fun verifyPublishedMemoryContractsForModules(
        parsedManifestsByModule: Map<String, KotlManifest>,
        checkedView: CheckedProgramView,
        orderedModules: List<IndexedModuleInput>,
        callPaths: Map<String, List<String>>,
        profile: CompatibilityProfile,
    ): List<DependencyDiagnostic> {
        if (parsedManifestsByModule.isEmpty()) return emptyList()
        val errors = ArrayList<DependencyDiagnostic>()
        for (mod in orderedModules) {
            val parsedManifest = parsedManifestsByModule[mod.moduleId] ?: continue
            val publishedMemory = parsedManifest.memory ?: continue
            val modFnDecls = checkedView.declarations.filter {
                it.moduleId == mod.moduleId && it.kind == DeclarationKind.FUNCTION
            }
            val modDeclById = modFnDecls.associateBy { it.id }
            val modActualEffects = checkedView.memoryEffects.filterKeys { it in modDeclById }
            val checkedFnIds: Set<String>? = if (parsedManifest.status == ManifestStatus.CHECKED) {
                null
            } else {
                val checkedByFile = parsedManifest.files.associate { f ->
                    f.path to f.declarations.filter { it.status == ManifestStatus.CHECKED }
                }
                val ids = HashSet<String>()
                for (fnDecl in modFnDecls) {
                    val fileChecked = checkedByFile[fnDecl.file].orEmpty()
                    val matchesChecked = fileChecked.any { md ->
                        val mdSuffix = md.id.substringAfter('#', md.id)
                        md.id == fnDecl.id || mdSuffix == fnDecl.id ||
                            mdSuffix.replace("kotlin.", "") == fnDecl.id.replace("kotlin.", "")
                    }
                    if (matchesChecked) ids += fnDecl.id
                }
                ids
            }
            val violations = ManifestValidator.verifyPublishedMemoryContracts(
                published = publishedMemory,
                actual = modActualEffects,
                checkedFunctionIds = checkedFnIds,
            )
            for (v in violations) {
                val decl = modDeclById[v.functionId]
                    ?: v.functionId.indexOf('#').takeIf { it > 0 && it < v.functionId.lastIndex }
                        ?.let { modDeclById[v.functionId.substring(it + 1)] }
                errors += diag(
                    code = "MEMORY_CONTRACT_MISMATCH",
                    severity = DependencyDiagnosticSeverity.ERROR,
                    moduleId = mod.moduleId,
                    variant = mod.variant,
                    file = decl?.file,
                    line = decl?.span?.line,
                    col = decl?.span?.col,
                    callPath = decl?.let { findCallPathForDecl(it, callPaths) }.orEmpty(),
                    unavailableItem = if (v.parameterName != null) "${v.functionId}#${v.parameterName}" else v.functionId,
                    profile = profile.id,
                    alternatives = mod.consideredAlternatives,
                    message = v.message,
                )
            }
        }
        return errors
    }

    private data class ClosureResult(
        val includedDeclIds: Set<String>,
        val touchedModules: Set<String>,
        val callPaths: Map<String, List<String>>,
    )

    private fun fullClosure(orderedModules: List<IndexedModuleInput>): ClosureResult {
        val ids = LinkedHashSet<String>()
        val mods = LinkedHashSet<String>()
        val paths = LinkedHashMap<String, List<String>>()
        for (mod in orderedModules) {
            mods += mod.moduleId
            for (sf in mod.scannedFiles) {
                for (d in sf.declarations) {
                    ids += d.id
                    paths[d.id] = listOf(d.id)
                }
            }
        }
        return ClosureResult(ids, mods, paths)
    }

    private fun computeSelectiveClosure(
        rootModuleIds: List<String>,
        explicitRootDeclIds: Set<String>?,
        entryExpression: String?,
        orderedModules: List<IndexedModuleInput>,
        moduleById: Map<String, IndexedModuleInput>,
        visibleModulesByMod: Map<String, Set<String>>,
    ): ClosureResult {
        val fileByKey = LinkedHashMap<Pair<String, String>, ScannedFile>()
        val declById = LinkedHashMap<String, Pair<ScannedFile, ScannedDeclaration>>()
        // (moduleId, packageName, name) -> list of visible (non-private) declarations
        val visibleByModPkgName = LinkedHashMap<Triple<String, String, String>, MutableList<ScannedDeclaration>>()
        // (moduleId, packageName) -> list of visible operator declarations
        val operatorsByModPkg = LinkedHashMap<Pair<String, String>, MutableList<ScannedDeclaration>>()
        // (moduleId, packageName) -> all declarations in that package (for sealed-hierarchy expansion)
        val declsByModPkg = LinkedHashMap<Pair<String, String>, MutableList<ScannedDeclaration>>()
        val pkgTypesByMod = orderedModules.associate { it.moduleId to declaredTypesByPackage(it) }

        for (mod in orderedModules) {
            for (sf in mod.scannedFiles) {
                fileByKey[mod.moduleId to sf.path] = sf
                for (d in sf.declarations) {
                    declById[d.id] = sf to d
                    declsByModPkg.getOrPut(mod.moduleId to sf.packageName) { ArrayList() }.add(d)
                    if (d.visibility != SymbolVisibility.PRIVATE) {
                        visibleByModPkgName
                            .getOrPut(Triple(mod.moduleId, sf.packageName, d.name)) { ArrayList() }
                            .add(d)
                        if ("operator" in d.modifiers || d.name in KOTLIN_OPERATOR_NAMES) {
                            operatorsByModPkg
                                .getOrPut(mod.moduleId to sf.packageName) { ArrayList() }
                                .add(d)
                        }
                    }
                }
            }
        }

        val included = LinkedHashSet<String>()
        val touchedFiles = LinkedHashSet<Pair<String, String>>()
        val touchedModules = LinkedHashSet<String>()
        val callPaths = LinkedHashMap<String, List<String>>()
        val queue = ArrayDeque<String>()

        fun enqueue(decl: ScannedDeclaration, fromPath: List<String>) {
            if (included.add(decl.id)) {
                callPaths[decl.id] = fromPath + decl.id
                touchedModules += decl.moduleId
                queue.addLast(decl.id)
            }
        }

        /**
         * Progressively resolves a dotted FQN (e.g. `pkg.Color.RED`, `pkg.Obj.helper`, `pkg.Outer.Inner`,
         * or star-import owner `pkg.Obj`) across `.` boundaries so owning top-level declarations are always enqueued.
         */
        fun enqueueProgressiveFqn(
            fqName: String,
            consumerModId: String,
            visibleMods: Set<String>,
            viaPath: List<String>,
        ) {
            val segments = fqName.split('.')
            if (segments.isEmpty()) return
            for (splitIdx in segments.lastIndex downTo 0) {
                val pkg = if (splitIdx == 0) "" else segments.subList(0, splitIdx).joinToString(".")
                val sym = segments[splitIdx]
                for (vm in visibleMods) {
                    val candidates = visibleByModPkgName[Triple(vm, pkg, sym)].orEmpty()
                    for (c in candidates) {
                        if (c.visibility == SymbolVisibility.PUBLIC || vm == consumerModId) {
                            enqueue(c, viaPath)
                        }
                    }
                }
            }
        }

        fun touchFile(sf: ScannedFile, viaPath: List<String>) {
            touchedModules += sf.moduleId
            if (!touchedFiles.add(sf.moduleId to sf.path)) return
            // If scanner could not prove declaration boundaries, include the ENTIRE file conservatively!
            if (sf.uncertain) {
                for (d in sf.declarations) enqueue(d, viaPath)
                return
            }
            // Any top-level initializer / object in a touched file executes on file init -> MUST be included!
            for (d in sf.declarations) {
                if (d.hasTopLevelInitializerEffect) {
                    enqueue(d, viaPath)
                }
            }
            // Imports in this file bring ALL candidate overloads & nested owners (e.g. Color.RED, Obj.*) into scope!
            val visibleMods = visibleModulesByMod[sf.moduleId].orEmpty()
            for (imp in sf.imports) {
                enqueueProgressiveFqn(imp.fqName, sf.moduleId, visibleMods, viaPath)
            }
        }

        // Seed roots
        for (rootModId in rootModuleIds) {
            val rootMod = moduleById[rootModId] ?: continue
            touchedModules += rootModId
            for (sf in rootMod.scannedFiles) {
                touchFile(sf, listOf(rootModId))
                for (d in sf.declarations) {
                    enqueue(d, emptyList())
                }
            }
        }
        if (explicitRootDeclIds != null) {
            for (id in explicitRootDeclIds) {
                val (sf, d) = declById[id] ?: continue
                touchFile(sf, listOf(id))
                enqueue(d, emptyList())
            }
        }
        if (!entryExpression.isNullOrBlank()) {
            val entryScan = TolerantKotlinScanner.scan(
                moduleId = "<entry>",
                path = "<entry>",
                code = "fun __entry__() = $entryExpression",
            )
            val entryNames = entryScan.declarations.flatMap { it.referencedNames }.toSet()
            val entryQualified = entryScan.declarations.flatMap { it.referencedQualifiedTypes }.toSet()
            val rootModId = rootModuleIds.lastOrNull()
            if (rootModId != null) {
                val visibleMods = visibleModulesByMod[rootModId].orEmpty()
                for ((key, decls) in visibleByModPkgName) {
                    if (key.first in visibleMods && key.third in entryNames) {
                        for (c in decls) {
                            if (c.visibility == SymbolVisibility.PUBLIC || key.first == rootModId) {
                                enqueue(c, listOf("<entry>"))
                            }
                        }
                    }
                }
                for (q in entryQualified) {
                    enqueueProgressiveFqn(q, rootModId, visibleMods, listOf("<entry>"))
                }
                // Include visible operators so operator expressions in entryExpression resolve identically
                for ((modPkg, ops) in operatorsByModPkg) {
                    if (modPkg.first in visibleMods) {
                        for (op in ops) {
                            if (op.visibility == SymbolVisibility.PUBLIC || modPkg.first == rootModId) {
                                enqueue(op, listOf("<entry>"))
                            }
                        }
                    }
                }
            }
        }

        // Fixed-point work-queue expansion
        while (queue.isNotEmpty()) {
            val currentId = queue.removeFirst()
            val (sf, decl) = declById[currentId] ?: continue
            val currentPath = callPaths[currentId] ?: listOf(currentId)
            touchFile(sf, currentPath)

            val visibleMods = visibleModulesByMod[sf.moduleId].orEmpty()
            val refNames = decl.referencedNames

            // 1. Same-file declarations matching any referenced name (including private helpers & ALL overloads!)
            for (sibling in sf.declarations) {
                if (sibling.name in refNames || "operator" in sibling.modifiers || sibling.name in KOTLIN_OPERATOR_NAMES) {
                    enqueue(sibling, currentPath)
                }
            }

            // 2. Same-package declarations across visible modules (ALL overloads & extensions!)
            for (vm in visibleMods) {
                for (name in refNames) {
                    val cands = visibleByModPkgName[Triple(vm, sf.packageName, name)].orEmpty()
                    for (c in cands) {
                        if (c.visibility == SymbolVisibility.PUBLIC || vm == sf.moduleId) {
                            enqueue(c, currentPath)
                        }
                    }
                }
                for (op in operatorsByModPkg[vm to sf.packageName].orEmpty()) {
                    if (op.visibility == SymbolVisibility.PUBLIC || vm == sf.moduleId) {
                        enqueue(op, currentPath)
                    }
                }
            }

            // 3. Explicit & star imports in this file (with progressive owner resolution)
            for (imp in sf.imports) {
                if (imp.isStar) {
                    enqueueProgressiveFqn(imp.fqName, sf.moduleId, visibleMods, currentPath)
                    for (vm in visibleMods) {
                        for (name in refNames) {
                            val cands = visibleByModPkgName[Triple(vm, imp.fqName, name)].orEmpty()
                            for (c in cands) {
                                if (c.visibility == SymbolVisibility.PUBLIC || vm == sf.moduleId) {
                                    enqueue(c, currentPath)
                                }
                            }
                        }
                        for (op in operatorsByModPkg[vm to imp.fqName].orEmpty()) {
                            if (op.visibility == SymbolVisibility.PUBLIC || vm == sf.moduleId) {
                                enqueue(op, currentPath)
                            }
                        }
                    }
                } else {
                    val targetName = imp.fqName.substringAfterLast('.')
                    if (imp.importedSimpleName in refNames ||
                        targetName in refNames ||
                        targetName in KOTLIN_OPERATOR_NAMES ||
                        imp.importedSimpleName in KOTLIN_OPERATOR_NAMES
                    ) {
                        enqueueProgressiveFqn(imp.fqName, sf.moduleId, visibleMods, currentPath)
                    }
                }
            }

            // 4. Fully-qualified references without imports (e.g. `geometry.clamp(x)` or `pkg.Color.RED`)
            for (q in decl.referencedQualifiedTypes) {
                enqueueProgressiveFqn(q, sf.moduleId, visibleMods, currentPath)
            }

            // 5. Sealed class/interface hierarchy closure: enqueue all same-package/module subclasses
            if ("sealed" in decl.modifiers &&
                (decl.kind == DeclarationKind.CLASS || decl.kind == DeclarationKind.INTERFACE)
            ) {
                for (candidate in declsByModPkg[decl.moduleId to sf.packageName].orEmpty()) {
                    if (candidate.id != decl.id && decl.name in candidate.referencedNames) {
                        enqueue(candidate, currentPath)
                    }
                }
            }

            // 6. If a touched declaration is an `expect`, also enqueue ALL matching `actual`s in the same module
            if (decl.isExpect) {
                val mod = moduleById[decl.moduleId]
                val pkgTypes = pkgTypesByMod[decl.moduleId].orEmpty()
                mod?.scannedFiles?.forEach { otherSf ->
                    otherSf.declarations
                        .filter { it.isActual && matchesExpectActual(decl, it, pkgTypes) }
                        .forEach { enqueue(it, currentPath) }
                }
            }
        }

        return ClosureResult(
            includedDeclIds = included,
            touchedModules = touchedModules,
            callPaths = callPaths,
        )
    }

    private fun declaredTypesByPackage(mod: IndexedModuleInput): Map<String, Set<String>> {
        val map = LinkedHashMap<String, MutableSet<String>>()
        for (sf in mod.scannedFiles) {
            for (d in sf.declarations) {
                if (d.kind == DeclarationKind.CLASS ||
                    d.kind == DeclarationKind.INTERFACE ||
                    d.kind == DeclarationKind.OBJECT ||
                    d.kind == DeclarationKind.ENUM_CLASS ||
                    d.kind == DeclarationKind.TYPEALIAS
                ) {
                    map.getOrPut(sf.packageName) { LinkedHashSet() }.add(d.name)
                }
            }
        }
        return map
    }

    private fun verifyExpectActual(
        orderedModules: List<IndexedModuleInput>,
        includedDeclIds: Set<String>,
        callPaths: Map<String, List<String>>,
        profile: CompatibilityProfile,
    ): List<DependencyDiagnostic> {
        val errors = ArrayList<DependencyDiagnostic>()
        for (mod in orderedModules) {
            val allDecls = mod.scannedFiles.flatMap { it.declarations }
            val actuals = allDecls.filter { it.isActual }
            val pkgTypes = declaredTypesByPackage(mod)
            for (d in allDecls) {
                if (d.isExpect && d.id in includedDeclIds) {
                    val matches = actuals.filter { matchesExpectActual(d, it, pkgTypes) }
                    when {
                        matches.isEmpty() -> {
                            errors += diag(
                                code = "UNRESOLVED_EXPECT",
                                moduleId = mod.moduleId,
                                variant = mod.variant,
                                file = d.filePath,
                                startByte = d.startByte,
                                endByte = d.endByte,
                                callPath = callPaths[d.id].orEmpty(),
                                unavailableItem = d.id,
                                profile = profile.id,
                                alternatives = mod.consideredAlternatives,
                                message = "Unresolved KMP expect declaration '${d.id}' in module '${mod.moduleId}': " +
                                    "no compatible actual found in selected source sets ${mod.sourceSets}",
                            )
                        }
                        matches.size > 1 -> {
                            errors += diag(
                                code = "AMBIGUOUS_ACTUAL",
                                moduleId = mod.moduleId,
                                variant = mod.variant,
                                file = d.filePath,
                                startByte = d.startByte,
                                endByte = d.endByte,
                                callPath = callPaths[d.id].orEmpty(),
                                unavailableItem = d.id,
                                profile = profile.id,
                                alternatives = matches.map { it.id },
                                message = "Ambiguous KMP actual declarations for '${d.id}' in module '${mod.moduleId}': " +
                                    "found ${matches.size} matching actuals (${matches.joinToString(", ") { it.filePath }})",
                            )
                        }
                    }
                }
            }
        }
        return errors
    }

    private fun canonicalizeInModulePkg(
        rawNormalized: String?,
        packageName: String,
        pkgTypes: Map<String, Set<String>>,
        typeParams: List<String>,
    ): String? {
        if (rawNormalized == null) return null
        val samePkg = pkgTypes[packageName].orEmpty()
        return TolerantKotlinScanner.normalizeTypeName(
            rawType = rawNormalized,
            importMap = emptyMap(),
            typeParams = typeParams,
            packageName = packageName,
            samePackageTypes = samePkg,
        )
    }

    private fun matchesExpectActual(
        expectDecl: ScannedDeclaration,
        actualDecl: ScannedDeclaration,
        pkgTypes: Map<String, Set<String>>,
    ): Boolean {
        if (expectDecl.packageName != actualDecl.packageName ||
            expectDecl.name != actualDecl.name ||
            expectDecl.kind != actualDecl.kind ||
            expectDecl.parameters.size != actualDecl.parameters.size
        ) {
            return false
        }
        val pkg = expectDecl.packageName
        val expRecv = canonicalizeInModulePkg(expectDecl.normalizedReceiverType ?: expectDecl.receiverType, pkg, pkgTypes, expectDecl.typeParameters)
        val actRecv = canonicalizeInModulePkg(actualDecl.normalizedReceiverType ?: actualDecl.receiverType, pkg, pkgTypes, actualDecl.typeParameters)
        if (expRecv != actRecv) return false

        val expParams = expectDecl.parameters.map {
            canonicalizeInModulePkg(it.normalizedType, pkg, pkgTypes, expectDecl.typeParameters)
        }
        val actParams = actualDecl.parameters.map {
            canonicalizeInModulePkg(it.normalizedType, pkg, pkgTypes, actualDecl.typeParameters)
        }
        if (expParams != actParams) return false

        val expRet = canonicalizeInModulePkg(expectDecl.normalizedReturnType ?: expectDecl.returnType, pkg, pkgTypes, expectDecl.typeParameters)
        val actRet = canonicalizeInModulePkg(actualDecl.normalizedReturnType ?: actualDecl.returnType, pkg, pkgTypes, actualDecl.typeParameters)
        // If both declare explicit return types, they must match
        if (expRet != null && actRet != null && expRet != actRet) return false
        return true
    }

    private data class MaterializedModules(
        val moduleUnits: List<ModuleUnit>,
        val includedModuleInputs: List<IndexedModuleInput>,
    )

    private fun materializeModules(
        orderedModules: List<IndexedModuleInput>,
        touchedModules: Set<String>,
        fullKeepModules: Set<String>,
        includedDeclIds: Set<String>,
    ): MaterializedModules {
        val units = ArrayList<ModuleUnit>()
        val keptInputs = ArrayList<IndexedModuleInput>()
        val keptIds = HashSet<String>()
        val moduleById = orderedModules.associateBy { it.moduleId }

        // Collect names of all included operator declarations across modules so explicit operator imports are preserved
        val includedOperatorNames = LinkedHashSet<String>(KOTLIN_OPERATOR_NAMES)
        for (mod in orderedModules) {
            for (sf in mod.scannedFiles) {
                for (d in sf.declarations) {
                    if (d.id in includedDeclIds && "operator" in d.modifiers) {
                        includedOperatorNames += d.name
                    }
                }
            }
        }

        // Helper preserving transitive edges across elided intermediate modules
        fun collectKeptTransitiveDeps(directDeps: List<String>): List<String> {
            val result = LinkedHashSet<String>()
            val visited = HashSet<String>()
            val q = ArrayDeque<String>()
            for (d in directDeps) {
                if (visited.add(d)) q.addLast(d)
            }
            while (q.isNotEmpty()) {
                val cur = q.removeFirst()
                if (cur in keptIds) {
                    result += cur
                } else {
                    moduleById[cur]?.dependencies?.forEach { next ->
                        if (visited.add(next)) q.addLast(next)
                    }
                }
            }
            return result.toList()
        }

        for (mod in orderedModules) {
            if (mod.moduleId !in touchedModules) continue
            val allDecls = mod.scannedFiles.flatMap { it.declarations }
            val pkgTypes = declaredTypesByPackage(mod)
            val matchedActualIds = HashSet<String>()
            val matchedExpectIds = HashSet<String>()
            for (exp in allDecls.filter { it.isExpect && it.id in includedDeclIds }) {
                val act = allDecls.firstOrNull { it.isActual && matchesExpectActual(exp, it, pkgTypes) }
                if (act != null) {
                    matchedExpectIds += exp.id
                    matchedActualIds += act.id
                }
            }

            val sourceByPath = mod.files.associateBy { it.path }
            val sources = ArrayList<SourceUnit>()
            for (sf in mod.scannedFiles) {
                val rawEntry = sourceByPath[sf.path] ?: continue
                val keepFullFile = (mod.moduleId in fullKeepModules || sf.uncertain) &&
                    sf.declarations.none { it.id in matchedExpectIds || it.id in matchedActualIds }
                val includedInFile = sf.declarations.filter {
                    it.id in includedDeclIds && it.id !in matchedExpectIds
                }

                if (mod.moduleId !in fullKeepModules && !sf.uncertain && includedInFile.isEmpty()) {
                    continue
                }

                val finalCode = if (keepFullFile) {
                    rawEntry.text
                } else {
                    filterKotlinSourcePreservingLines(
                        originalCode = rawEntry.text,
                        scannedFile = sf,
                        includedDecls = includedInFile,
                        stripActualIds = matchedActualIds,
                        preserveOperatorImportNames = includedOperatorNames,
                    )
                }
                sources += SourceUnit(
                    path = sf.path,
                    code = finalCode,
                    sha256 = ManifestHashes.sha256Hex(finalCode),
                )
            }
            if (sources.isNotEmpty() || mod.moduleId in fullKeepModules) {
                val remappedDeps = collectKeptTransitiveDeps(mod.dependencies)
                keptIds += mod.moduleId
                keptInputs += mod
                units += ModuleUnit(
                    moduleId = mod.moduleId,
                    sources = sources,
                    dependencies = remappedDeps,
                )
            }
        }
        return MaterializedModules(units, keptInputs)
    }

    /**
     * Replaces excluded declarations, unused explicit imports, and matched `actual` modifiers with
     * spaces strictly using lexer token character spans while preserving every `\n` and `\r`,
     * keeping exact original line numbers and byte offsets for every included declaration.
     */
    internal fun filterKotlinSourcePreservingLines(
        originalCode: String,
        scannedFile: ScannedFile,
        includedDecls: List<ScannedDeclaration>,
        stripActualIds: Set<String>,
        preserveOperatorImportNames: Set<String>,
    ): String {
        val chars = originalCode.toCharArray()
        val includedIds = includedDecls.map { it.id }.toSet()
        val includedRefs = includedDecls.flatMap { it.referencedNames }.toSet()

        fun blankRange(start: Int, end: Int) {
            val s = start.coerceIn(0, chars.size)
            val e = end.coerceIn(s, chars.size)
            for (i in s until e) {
                if (chars[i] != '\n' && chars[i] != '\r') {
                    chars[i] = ' '
                }
            }
        }

        // Blank out excluded declarations and lexer-located `actual` modifier spans (including nested member `actual`)
        for (decl in scannedFile.declarations) {
            if (decl.id !in includedIds) {
                blankRange(decl.startChar, decl.endChar)
            } else if (decl.id in stripActualIds) {
                for (span in decl.actualModifierSpans) {
                    blankRange(span.first, span.last + 1)
                }
            }
        }

        // Blank out explicit import directives using exact lexer spans, NEVER removing operator imports!
        for (imp in scannedFile.imports) {
            if (imp.isStar) continue
            val simple = imp.importedSimpleName
            val targetName = imp.fqName.substringAfterLast('.')
            if (simple in includedRefs || simple in preserveOperatorImportNames || targetName in preserveOperatorImportNames) continue
            if (imp.endChar > imp.startChar) {
                blankRange(imp.startChar, imp.endChar)
            }
        }

        return String(chars)
    }

    internal fun checkProgramAgainstProfile(
        checkedView: CheckedProgramView,
        orderedModules: List<IndexedModuleInput>,
        callPaths: Map<String, List<String>>,
        profile: CompatibilityProfile,
    ): List<DependencyDiagnostic> {
        val errors = ArrayList<DependencyDiagnostic>()
        val modById = orderedModules.associateBy { it.moduleId }
        val registry = KotlFrontendV1.coreFeatureRegistry
        val allowedFeatures = profile.allowedFeatureBitSet(registry)

        for (decl in checkedView.declarations) {
            val mod = modById[decl.moduleId]
            val requiredFeatures = registry.compact(decl.directFeatures)
            val missingFeatures = registry.missing(requiredFeatures, allowedFeatures)
            for (feat in missingFeatures) {
                errors += diag(
                    code = "UNSUPPORTED_FEATURE",
                    moduleId = decl.moduleId,
                    variant = mod?.variant,
                    file = decl.file,
                    line = decl.span.line,
                    col = decl.span.col,
                    callPath = findCallPathForDecl(decl, callPaths),
                    unavailableItem = feat,
                    profile = profile.id,
                    alternatives = mod?.consideredAlternatives.orEmpty(),
                    message = "Declaration '${decl.id}' requires feature '$feat' which is not supported by profile '${profile.id}'",
                )
            }
            for (cap in decl.directCapabilities) {
                if (cap !in profile.allowedCapabilities) {
                    errors += diag(
                        code = "DENIED_CAPABILITY",
                        moduleId = decl.moduleId,
                        variant = mod?.variant,
                        file = decl.file,
                        line = decl.span.line,
                        col = decl.span.col,
                        callPath = findCallPathForDecl(decl, callPaths),
                        unavailableItem = cap,
                        profile = profile.id,
                        alternatives = mod?.consideredAlternatives.orEmpty(),
                        message = "Declaration '${decl.id}' requires capability '$cap' which is not granted by profile '${profile.id}'",
                    )
                }
            }
            val allowedApis = profile.allowedApiIds
            if (allowedApis != null) {
                for (apiId in decl.directApiIds) {
                    if (apiId !in allowedApis) {
                        errors += diag(
                            code = "UNSUPPORTED_API",
                            moduleId = decl.moduleId,
                            variant = mod?.variant,
                            file = decl.file,
                            line = decl.span.line,
                            col = decl.span.col,
                            callPath = findCallPathForDecl(decl, callPaths),
                            unavailableItem = apiId,
                            profile = profile.id,
                            alternatives = mod?.consideredAlternatives.orEmpty(),
                            message = "Declaration '${decl.id}' requires API '$apiId' which is not allowed by profile '${profile.id}'",
                        )
                    }
                }
            }
            for (unk in decl.unknownFacts) {
                errors += diag(
                    code = "UNKNOWN_REQUIREMENT",
                    moduleId = decl.moduleId,
                    variant = mod?.variant,
                    file = decl.file,
                    line = decl.span.line,
                    col = decl.span.col,
                    callPath = findCallPathForDecl(decl, callPaths),
                    unavailableItem = unk,
                    profile = profile.id,
                    alternatives = mod?.consideredAlternatives.orEmpty(),
                    message = "Declaration '${decl.id}' has unresolved/unknown requirement '$unk'",
                )
            }
        }
        // Program-level enforcement covering entryExpression and file-level headers
        val programModId = checkedView.modules.lastOrNull()?.moduleId ?: "<program>"
        val programMissingFeatures = registry.missing(
            registry.compact(checkedView.requirements.features),
            allowedFeatures,
        )
        for (feat in programMissingFeatures) {
            if (errors.none { it.code == "UNSUPPORTED_FEATURE" && it.unavailableItem == feat }) {
                errors += diag(
                    code = "UNSUPPORTED_FEATURE",
                    moduleId = programModId,
                    profile = profile.id,
                    unavailableItem = feat,
                    message = "Program requires feature '$feat' which is not supported by profile '${profile.id}'",
                )
            }
        }
        for (cap in checkedView.requirements.capabilities) {
            if (cap !in profile.allowedCapabilities && errors.none { it.code == "DENIED_CAPABILITY" && it.unavailableItem == cap }) {
                errors += diag(
                    code = "DENIED_CAPABILITY",
                    moduleId = programModId,
                    profile = profile.id,
                    unavailableItem = cap,
                    message = "Program requires capability '$cap' which is not granted by profile '${profile.id}'",
                )
            }
        }
        val programAllowedApis = profile.allowedApiIds
        if (programAllowedApis != null) {
            for (apiId in checkedView.requirements.apiIds) {
                if (apiId !in programAllowedApis && errors.none { it.code == "UNSUPPORTED_API" && it.unavailableItem == apiId }) {
                    errors += diag(
                        code = "UNSUPPORTED_API",
                        moduleId = programModId,
                        profile = profile.id,
                        unavailableItem = apiId,
                        message = "Program requires API '$apiId' which is not allowed by profile '${profile.id}'",
                    )
                }
            }
        }
        for (unk in checkedView.requirements.unknown) {
            if (errors.none { it.code == "UNKNOWN_REQUIREMENT" && it.unavailableItem == unk }) {
                errors += diag(
                    code = "UNKNOWN_REQUIREMENT",
                    moduleId = programModId,
                    profile = profile.id,
                    unavailableItem = unk,
                    message = "Program has unresolved/unknown requirement '$unk'",
                )
            }
        }
        return errors
    }

    private fun findCallPathForDecl(decl: DeclarationRecord, callPaths: Map<String, List<String>>): List<String> {
        callPaths["${decl.moduleId}#${decl.id}"]?.let { return it }
        return callPaths.entries.firstOrNull { (k, _) ->
            k.startsWith("${decl.moduleId}#") && k.contains(decl.name)
        }?.value ?: listOf("${decl.moduleId}#${decl.id}")
    }

    private fun mapFrontendFailure(
        code: String,
        pos: SourcePosition?,
        message: String,
        orderedModules: List<IndexedModuleInput>,
        callPaths: Map<String, List<String>>,
        profile: CompatibilityProfile,
    ): DependencyDiagnostic {
        val fileName = pos?.filename?.takeIf { it.isNotEmpty() }
        var matchedMod: IndexedModuleInput? = null
        var matchedDecl: ScannedDeclaration? = null
        if (fileName != null) {
            for (mod in orderedModules) {
                val sf = mod.scannedFiles.firstOrNull { it.path == fileName }
                if (sf != null) {
                    matchedMod = mod
                    val offset = pos.index
                    matchedDecl = sf.declarations.firstOrNull { offset in it.startChar..it.endChar }
                        ?: sf.declarations.firstOrNull()
                    break
                }
            }
        }
        val path = matchedDecl?.let { callPaths[it.id] } ?: emptyList()
        return diag(
            code = code,
            moduleId = matchedMod?.moduleId ?: "<program>",
            variant = matchedMod?.variant,
            file = fileName,
            startByte = matchedDecl?.startByte,
            endByte = matchedDecl?.endByte,
            line = pos?.lineNum?.takeIf { it > 0 },
            col = pos?.col?.takeIf { it > 0 },
            callPath = path,
            unavailableItem = extractUnavailableFromMessage(message),
            profile = profile.id,
            alternatives = matchedMod?.consideredAlternatives.orEmpty(),
            message = message,
        )
    }

    private fun extractUnavailableFromMessage(message: String): String? {
        val backtick = Regex("`([^`]+)`").find(message)
        if (backtick != null) return backtick.groupValues[1]
        val singleQuote = Regex("'([^']+)'").find(message)
        if (singleQuote != null) return singleQuote.groupValues[1]
        return null
    }

    private fun computeConsumptionGraphSha(
        orderedModules: List<IndexedModuleInput>,
        profile: CompatibilityProfile,
        envFingerprint: String,
        mode: VerificationMode,
    ): String {
        val scopeSha = ManifestHashes.computeScopeSha256(
            scope = "consumption:${mode.name.lowercase()}",
            rootIds = orderedModules.map { it.moduleId },
        )
        val records = buildList {
            for (mod in orderedModules) {
                add(GraphInputRecord("module-source", mod.moduleId, mod.variant, mod.archiveSha256))
            }
            add(
                GraphInputRecord(
                    kind = "environment",
                    id = profile.id,
                    variant = profile.registryId,
                    sha256 = ManifestHashes.sha256Hex(envFingerprint),
                )
            )
        }
        return ManifestHashes.computeGraphSha256(
            compiler = DEFAULT_PRODUCER_COMPILER,
            language = DEFAULT_PRODUCER_LANGUAGE,
            registry = profile.registryId,
            profileSha256 = profile.profileSha256,
            scopeSha256 = scopeSha,
            records = records,
        )
    }

    private fun buildApprovedBundle(
        profile: CompatibilityProfile,
        envFingerprint: String,
        graphSha: String,
        filtered: MaterializedModules,
    ): ApprovedModuleBundle {
        val inputById = filtered.includedModuleInputs.associateBy { it.moduleId }
        val bundledModules = filtered.moduleUnits.map { unit ->
            val inp = inputById.getValue(unit.moduleId)
            BundledModule(
                moduleId = unit.moduleId,
                variant = inp.variant,
                archiveSha256 = inp.archiveSha256,
                sourceSets = inp.sourceSets,
                selectionReason = inp.selectionReason,
                dependencies = unit.dependencies,
                licenses = inp.licenses.map { BundledLicense(it.path, it.sha256) },
                sources = unit.sources.map { src ->
                    BundledSource(
                        path = src.path,
                        sha256 = src.sha256 ?: ManifestHashes.sha256Hex(src.code),
                        code = src.code,
                    )
                },
            )
        }
        return ApprovedModuleBundle(
            profileId = profile.id,
            profileSha256 = profile.profileSha256,
            environmentFingerprint = envFingerprint,
            graphSha256 = graphSha,
            modules = bundledModules,
        )
    }

    private data class TopoResult(
        val ordered: List<IndexedModuleInput>,
        val cycleDiagnostic: DependencyDiagnostic?,
    )

    private fun topologicalOrder(
        modules: List<IndexedModuleInput>,
        byId: Map<String, IndexedModuleInput>,
        profileId: String,
    ): TopoResult {
        val visited = HashSet<String>()
        val visiting = ArrayList<String>()
        val visitingSet = HashSet<String>()
        val out = ArrayList<IndexedModuleInput>(modules.size)
        var cycleDiag: DependencyDiagnostic? = null

        fun dfs(id: String) {
            if (cycleDiag != null || id in visited) return
            if (!visitingSet.add(id)) {
                val startIdx = visiting.indexOf(id).coerceAtLeast(0)
                val cyclePath = visiting.subList(startIdx, visiting.size) + id
                cycleDiag = diag(
                    code = "DEPENDENCY_CYCLE",
                    moduleId = id,
                    callPath = cyclePath,
                    profile = profileId,
                    message = "Cyclic module dependency detected: ${cyclePath.joinToString(" -> ")}",
                )
                return
            }
            visiting.add(id)
            val mod = byId[id]
            if (mod != null) {
                for (dep in mod.dependencies) {
                    dfs(dep)
                    if (cycleDiag != null) return
                }
            }
            visiting.removeAt(visiting.lastIndex)
            visitingSet.remove(id)
            visited.add(id)
            if (mod != null) out += mod
        }
        for (m in modules) {
            dfs(m.moduleId)
            if (cycleDiag != null) return TopoResult(emptyList(), cycleDiag)
        }
        return TopoResult(out, null)
    }

    private fun computeVisibleModules(
        ordered: List<IndexedModuleInput>,
    ): Map<String, Set<String>> {
        val visible = LinkedHashMap<String, Set<String>>()
        for (m in ordered) {
            val set = LinkedHashSet<String>()
            set += m.moduleId
            for (dep in m.dependencies) {
                visible[dep]?.let { set += it }
            }
            visible[m.moduleId] = set
        }
        return visible
    }

    private fun failConsumption(
        mode: VerificationMode,
        profile: CompatibilityProfile,
        graphSha: String,
        diagnostics: List<DependencyDiagnostic>,
        included: Set<String> = emptySet(),
        excluded: Set<String> = emptySet(),
        checkedView: CheckedProgramView? = null,
    ): ConsumptionVerificationResult = ConsumptionVerificationResult(
        success = false,
        mode = mode,
        profileId = profile.id,
        profileSha256 = profile.profileSha256,
        graphSha256 = graphSha,
        checkedProgram = checkedView,
        approvedBundle = null,
        includedDeclarationIds = included,
        excludedDeclarationIds = excluded,
        fullBodiesAnalyzed = checkedView?.declarations?.size ?: 0,
        diagnostics = diagnostics,
    )

    private fun diag(
        code: String,
        severity: DependencyDiagnosticSeverity = DependencyDiagnosticSeverity.ERROR,
        moduleId: String,
        variant: String? = null,
        file: String? = null,
        startByte: Long? = null,
        endByte: Long? = null,
        line: Int? = null,
        col: Int? = null,
        callPath: List<String> = emptyList(),
        unavailableItem: String? = null,
        profile: String,
        alternatives: List<String> = emptyList(),
        message: String,
    ): DependencyDiagnostic = DependencyDiagnostic(
        code = code,
        severity = severity,
        moduleId = moduleId,
        variant = variant,
        file = file,
        startByte = startByte,
        endByte = endByte,
        line = line,
        col = col,
        callPath = callPath,
        unavailableItem = unavailableItem,
        targetProfile = profile,
        consideredAlternatives = alternatives,
        message = message,
    )
}
