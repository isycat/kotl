package com.sunnychung.lib.multiplatform.kotlite.sourceindex

/**
 * Reproducible serializer for [KotlManifest] producing explicitly terminated LF-only YAML 1.2
 * in stable schema key order with zero timestamps or host-specific paths.
 */
object ManifestEmitter {

    /**
     * Returns a canonically sorted copy of [manifest] with exact aggregate requirement unions
     * and recomputed check `scopeSha256` values.
     */
    fun canonicalize(manifest: KotlManifest): KotlManifest {
        val cmp = ManifestHashes.UNSIGNED_UTF8_COMPARATOR
        val canonicalFiles = manifest.files
            .sortedWith(compareBy(cmp) { it.path })
            .map { file ->
                val canonicalDecls = file.declarations
                    .map { decl ->
                        decl.copy(
                            requirements = decl.requirements.normalized(),
                            references = decl.references.distinct().sortedWith(cmp),
                        )
                    }
                    .sortedWith(
                        compareBy<ManifestDeclaration> { it.start }
                            .thenBy { it.end }
                            .thenBy(cmp) { it.id }
                    )
                val fileReqs = if (canonicalDecls.isNotEmpty()) {
                    val declUnion = ManifestRequirements.unionAll(canonicalDecls.map { it.requirements })
                    val fileOnlyUnknown = file.requirements.unknown.filter { it.startsWith("file:") }
                    if (fileOnlyUnknown.isEmpty()) declUnion
                    else declUnion union ManifestRequirements(unknown = fileOnlyUnknown)
                } else {
                    file.requirements.normalized()
                }
                file.copy(
                    requirements = fileReqs,
                    declarations = canonicalDecls,
                )
            }
        val moduleReqs = ManifestRequirements.unionAll(canonicalFiles.map { it.requirements })
        val canonicalChecks = manifest.checks
            .map { check ->
                val sortedRoots = check.rootIds.distinct().sortedWith(cmp)
                check.copy(
                    rootIds = sortedRoots,
                    scopeSha256 = ManifestHashes.computeScopeSha256(check.scope.wireValue, sortedRoots),
                    assumptions = check.assumptions.distinct().sortedWith(cmp),
                )
            }
            .distinctBy { Triple(it.profile, it.scope, it.scopeSha256) }
            .sortedWith(
                compareBy<ManifestCheck, String>(cmp) { it.profile }
                    .thenBy(cmp) { it.scope.wireValue }
                    .thenBy(cmp) { it.scopeSha256 }
            )
        val canonicalMemory = manifest.memory?.canonicalized()
        val effectiveFormat = if (canonicalMemory != null) MANIFEST_FORMAT_VERSION_V2 else manifest.format
        return manifest.copy(
            format = effectiveFormat,
            component = manifest.component.copy(
                sourceSets = manifest.component.sourceSets.distinct().sortedWith(cmp),
            ),
            requirements = moduleReqs,
            dependencies = manifest.dependencies.distinct().sortedWith(cmp),
            files = canonicalFiles,
            checks = canonicalChecks,
            memory = canonicalMemory,
        )
    }

    /** Converts [manifest] to a [YamlNode.Mapping] in exact schema key order. */
    fun toYamlNode(manifest: KotlManifest): YamlNode.Mapping {
        val root = LinkedHashMap<String, YamlNode>()
        root["format"] = YamlNode.IntValue(manifest.format.toLong())
        root["registry"] = YamlNode.StringValue(manifest.registry)
        root["producer"] = YamlNode.Mapping(
            linkedMapOf(
                "compiler" to YamlNode.StringValue(manifest.producer.compiler),
                "language" to YamlNode.StringValue(manifest.producer.language),
            )
        )
        root["component"] = YamlNode.Mapping(
            linkedMapOf(
                "coordinates" to YamlNode.StringValue(manifest.component.coordinates),
                "variant" to YamlNode.StringValue(manifest.component.variant),
                "sourceSets" to stringSeq(manifest.component.sourceSets),
                "archiveSha256" to YamlNode.StringValue(manifest.component.archiveSha256),
            )
        )
        root["status"] = YamlNode.StringValue(manifest.status.wireValue)
        root["requirements"] = requirementsNode(manifest.requirements)
        root["dependencies"] = stringSeq(manifest.dependencies)
        root["files"] = YamlNode.Sequence(manifest.files.map { fileNode(it) })
        root["checks"] = YamlNode.Sequence(manifest.checks.map { checkNode(it) })
        manifest.memory?.let { mem ->
            root["memory"] = memoryNode(mem)
        }
        return YamlNode.Mapping(root)
    }

    /** Emits [manifest] as reproducible, explicitly terminated LF-only YAML 1.2 text. */
    fun emit(manifest: KotlManifest): String = StrictYaml12.emit(toYamlNode(manifest))

    /** Emits [manifest] as exact UTF-8 bytes ending with `2e 2e 2e 0a`. */
    fun emitBytes(manifest: KotlManifest): ByteArray = StrictYaml12.emitBytes(toYamlNode(manifest))

    private fun requirementsNode(req: ManifestRequirements): YamlNode.Mapping = YamlNode.Mapping(
        linkedMapOf(
            "features" to stringSeq(req.features),
            "apiIds" to stringSeq(req.apiIds),
            "capabilities" to stringSeq(req.capabilities),
            "unknown" to stringSeq(req.unknown),
        )
    )

    private fun declarationNode(decl: ManifestDeclaration): YamlNode.Mapping = YamlNode.Mapping(
        linkedMapOf(
            "id" to YamlNode.StringValue(decl.id),
            "start" to YamlNode.IntValue(decl.start),
            "end" to YamlNode.IntValue(decl.end),
            "status" to YamlNode.StringValue(decl.status.wireValue),
            "requirements" to requirementsNode(decl.requirements),
            "references" to stringSeq(decl.references),
        )
    )

    private fun fileNode(file: ManifestFile): YamlNode.Mapping = YamlNode.Mapping(
        linkedMapOf(
            "path" to YamlNode.StringValue(file.path),
            "sha256" to YamlNode.StringValue(file.sha256),
            "status" to YamlNode.StringValue(file.status.wireValue),
            "requirements" to requirementsNode(file.requirements),
            "declarations" to YamlNode.Sequence(file.declarations.map { declarationNode(it) }),
        )
    )

    private fun checkNode(check: ManifestCheck): YamlNode.Mapping = YamlNode.Mapping(
        linkedMapOf(
            "profile" to YamlNode.StringValue(check.profile),
            "profileSha256" to YamlNode.StringValue(check.profileSha256),
            "scope" to YamlNode.StringValue(check.scope.wireValue),
            "rootIds" to stringSeq(check.rootIds),
            "scopeSha256" to YamlNode.StringValue(check.scopeSha256),
            "graphSha256" to YamlNode.StringValue(check.graphSha256),
            "method" to YamlNode.StringValue(check.method.wireValue),
            "result" to YamlNode.StringValue(check.result.wireValue),
            "assumptions" to stringSeq(check.assumptions),
        )
    )

    private fun memoryNode(memory: ManifestMemoryMetadata): YamlNode.Mapping {
        val fnEntries = LinkedHashMap<String, YamlNode>(memory.functions.size)
        for ((fnId, fnEffect) in memory.functions) {
            val paramEntries = LinkedHashMap<String, YamlNode>(fnEffect.parameters.size)
            for ((paramName, paramEffect) in fnEffect.parameters) {
                paramEntries[paramName] = YamlNode.Mapping(
                    linkedMapOf(
                        "access" to YamlNode.StringValue(paramEffect.access),
                        "retained" to YamlNode.BoolValue(paramEffect.retained),
                        "consumed" to YamlNode.BoolValue(paramEffect.consumed),
                    )
                )
            }
            val fnMap = LinkedHashMap<String, YamlNode>()
            fnMap["parameters"] = YamlNode.Mapping(paramEntries)
            if (fnEffect.returnAliases.isNotEmpty()) {
                fnMap["returns"] = YamlNode.Mapping(
                    linkedMapOf(
                        "aliases" to stringSeq(fnEffect.returnAliases),
                    )
                )
            }
            fnEntries[fnId] = YamlNode.Mapping(fnMap)
        }
        return YamlNode.Mapping(
            linkedMapOf(
                "functions" to YamlNode.Mapping(fnEntries),
            )
        )
    }

    private fun stringSeq(values: List<String>): YamlNode.Sequence =
        YamlNode.Sequence(values.map { YamlNode.StringValue(it) })
}
