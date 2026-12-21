package com.sunnychung.lib.multiplatform.kotlite.compiler.storage

import com.sunnychung.lib.multiplatform.kotlite.tooling.v1.SourceSpan

/**
 * Abstract heap / storage location tracked by the Phase 6B alias, capture, lifetime, and effect
 * engine. Preserves mutable object identity across aliases and conservative CFG joins.
 */
sealed interface AbstractLoc {
    val locId: String
    val scope: StorageScopeKind
    val ownerFunctionId: String?

    data class LocalSlot(
        override val ownerFunctionId: String,
        val name: String,
    ) : AbstractLoc {
        override val locId: String = "local:$ownerFunctionId:$name"
        override val scope: StorageScopeKind = StorageScopeKind.LOCAL_FRAME
    }

    data class ParamSlot(
        override val ownerFunctionId: String,
        val paramIndex: Int,
        val name: String,
    ) : AbstractLoc {
        override val locId: String = "param:$ownerFunctionId:$paramIndex:$name"
        override val scope: StorageScopeKind = StorageScopeKind.CALLER_SLOT
    }

    data class StaticGlobal(
        val globalId: String,
    ) : AbstractLoc {
        override val locId: String = "global:$globalId"
        override val scope: StorageScopeKind = StorageScopeKind.STATIC_STARTUP
        override val ownerFunctionId: String? = null
    }

    data class AllocSite(
        val siteId: String,
        override val ownerFunctionId: String,
        override val scope: StorageScopeKind,
        val mutable: Boolean,
        val span: SourceSpan,
        val commonOwnerGroup: String? = null,
    ) : AbstractLoc {
        override val locId: String = siteId
    }

    data class FieldLoc(
        val baseSiteId: String,
        val fieldName: String,
        override val scope: StorageScopeKind,
        override val ownerFunctionId: String?,
    ) : AbstractLoc {
        override val locId: String = "field:$baseSiteId.$fieldName"
    }

    data class CapturedCell(
        val cellId: String,
        override val ownerFunctionId: String,
        override val scope: StorageScopeKind,
        val mutable: Boolean,
        val sizeBytes: Long,
        val span: SourceSpan,
    ) : AbstractLoc {
        override val locId: String = "cell:$cellId"
    }

    data class CallbackSlot(
        val slotId: String,
        val ownerScope: StorageScopeKind,
        val maxRegistrations: Int,
        val span: SourceSpan,
    ) : AbstractLoc {
        override val locId: String = "callback:$slotId"
        override val scope: StorageScopeKind = ownerScope
        override val ownerFunctionId: String? = null
    }

    data class PendingHandle(
        val handleId: String,
        val poolId: String,
        val maxLive: Int,
        override val ownerFunctionId: String,
        val span: SourceSpan,
    ) : AbstractLoc {
        override val locId: String = "handle:$handleId"
        override val scope: StorageScopeKind = StorageScopeKind.LOCAL_FRAME
    }
}

sealed interface EffectOp {
    val span: SourceSpan

    data class Alloc(
        val siteId: String,
        val destVar: String,
        val scope: StorageScopeKind,
        val elementCount: Long?, // null => unbounded element count (KOTL-XMM-005)
        val elementHeaderBytes: Long = 0L,
        val elementPayloadMaxBytes: Long? = 4L, // null with hasVariablePayload => KOTL-XMM-009
        val hasVariablePayload: Boolean = false,
        val headerBytes: Long = 0L,
        val capturedCellBytes: Long = 0L,
        val transientCopyBytes: Long = 0L,
        val alignmentBytes: Long = 4L,
        val mutable: Boolean = true,
        val zeroInitializedOnReuse: Boolean = false,
        val inFunctionFrame: Boolean = true,
        val commonOwnerGroup: String? = null,
        val description: String = "",
        override val span: SourceSpan,
    ) : EffectOp

    data class Alias(
        val destVar: String,
        val sourceVar: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class Read(
        val targetVar: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class Write(
        val targetVar: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class FieldStore(
        val ownerVar: String,
        val fieldName: String,
        val valueVar: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class StoreGlobal(
        val globalId: String,
        val valueVar: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class LoadGlobal(
        val destVar: String,
        val globalId: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class CreateCapturedCell(
        val cellId: String,
        val destVar: String,
        val scope: StorageScopeKind,
        val sizeBytes: Long,
        val mutable: Boolean = true,
        override val span: SourceSpan,
    ) : EffectOp

    data class InvokeSyncClosure(
        val closureName: String,
        val capturedVars: List<String>,
        val mutatesCaptures: Boolean,
        override val span: SourceSpan,
    ) : EffectOp

    data class RegisterCallback(
        val slotId: String,
        val callbackName: String,
        val slotOwnerScope: StorageScopeKind,
        val capturedVars: List<String>,
        val retainedBufferVars: List<String> = emptyList(),
        val previousReleaseProven: Boolean = false,
        override val span: SourceSpan,
    ) : EffectOp

    data class DeregisterCallback(
        val slotId: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class AcquireSlot(
        val handleId: String,
        val poolId: String,
        val maxLive: Int,
        override val span: SourceSpan,
    ) : EffectOp

    data class ReleaseSlot(
        val handleId: String,
        override val span: SourceSpan,
    ) : EffectOp

    data class Call(
        val calleeId: String,
        val argVars: List<String>,
        val destVar: String?,
        val contextTag: String? = null,
        override val span: SourceSpan,
    ) : EffectOp

    data class OpaqueCall(
        val targetDescription: String,
        val argVars: List<String>,
        override val span: SourceSpan,
    ) : EffectOp

    data class NativeCall(
        val bindingId: String,
        val argVars: List<String>,
        val destVar: String? = null,
        val hasCompletionProof: Boolean = false,
        override val span: SourceSpan,
    ) : EffectOp
}

sealed interface EffectTerminator {
    val span: SourceSpan

    data class Goto(val targetBlockId: Int, override val span: SourceSpan) : EffectTerminator
    data class Branch(val trueBlockId: Int, val falseBlockId: Int, override val span: SourceSpan) : EffectTerminator
    data class Return(val valueVar: String?, override val span: SourceSpan) : EffectTerminator
    data class FaultExit(val reason: String, override val span: SourceSpan) : EffectTerminator
    data class CancelExit(val reason: String, override val span: SourceSpan) : EffectTerminator
    data class Switch(val targetBlockIds: List<Int>, override val span: SourceSpan) : EffectTerminator
}

data class EffectBlock(
    val id: Int,
    val label: String,
    val ops: List<EffectOp>,
    val terminator: EffectTerminator,
)

data class EffectGlobal(
    val id: String,
    val sizeBytes: Long,
    val alignmentBytes: Long = 4L,
    val mutable: Boolean = true,
    val span: SourceSpan,
)

data class EffectFunction(
    val id: String,
    val name: String,
    val paramNames: List<String>,
    val blocks: List<EffectBlock>,
    val isEntry: Boolean = false,
    val callerResultSlotBytes: Long? = null,
    val span: SourceSpan,
)

data class EffectModule(
    val entryFunctionId: String,
    val globals: List<EffectGlobal> = emptyList(),
    val functions: List<EffectFunction>,
)

data class EffectVerificationResult(
    val analysis: StorageAnalysisResult,
    val aliasedMutableSites: Map<String, Set<String>>,
    val detectedIntraFrameCycles: List<List<String>>,
    val functionContextCounts: Map<String, Int>,
)

/**
 * Shared CFG reachability & Tarjan SCC loop decomposition supporting BOTH natural loops and
 * irreducible multi-entry loops soundly (H1).
 */
internal data class CfgLoopAnalysis(
    val reachableIds: Set<Int>,
    val loopBlocks: Set<Int>,
    val loopBackEdges: Set<Pair<Int, Int>>,
    val loopGroupByBlock: Map<Int, String>,
)

internal object CfgLoopDetector {

    fun analyze(
        entryId: Int,
        allBlockIds: List<Int>,
        succs: Map<Int, List<Int>>,
    ): CfgLoopAnalysis {
        val validSet = allBlockIds.toSet()
        if (entryId !in validSet) {
            return CfgLoopAnalysis(emptySet(), emptySet(), emptySet(), emptyMap())
        }

        // 1. Restrict strictly to blocks reachable from entryId
        val reachable = LinkedHashSet<Int>()
        val bfs = ArrayDeque<Int>()
        reachable += entryId
        bfs.addLast(entryId)
        while (bfs.isNotEmpty()) {
            val u = bfs.removeFirst()
            for (v in succs[u].orEmpty()) {
                if (v in validSet && reachable.add(v)) {
                    bfs.addLast(v)
                }
            }
        }

        // Precompute predecessor adjacency list once in O(B + E)
        val preds = LinkedHashMap<Int, MutableList<Int>>(reachable.size * 2)
        for (u in reachable) {
            for (v in succs[u].orEmpty()) {
                if (v in reachable) {
                    preds.getOrPut(v) { mutableListOf() }.add(u)
                }
            }
        }

        // 2. Compute Tarjan SCCs on reachable CFG; any SCC with size > 1 or self-loop is a loop!
        val loopBlocks = LinkedHashSet<Int>()
        val loopBackEdges = LinkedHashSet<Pair<Int, Int>>()
        val loopGroupByBlock = LinkedHashMap<Int, String>()

        fun decomposeSubgraph(nodes: Set<Int>, prefix: String) {
            val sccs = tarjanSccs(nodes, succs)
            for ((idx, scc) in sccs.withIndex()) {
                val isLoop = scc.size > 1 || (scc.size == 1 && scc[0] in succs[scc[0]].orEmpty())
                if (!isLoop) continue
                val sccSet = scc.toSet()
                val groupTag = "${prefix}scc_${scc.min()}_$idx"
                for (u in scc) {
                    loopBlocks += u
                    loopGroupByBlock[u] = groupTag
                    for (v in succs[u].orEmpty()) {
                        if (v in sccSet) {
                            loopBackEdges += u to v
                        }
                    }
                }
                // Identify nested inner loops by removing entry headers (nodes with incoming edges from outside sccSet, or entryId)
                val headers = scc.filter { u ->
                    u == entryId || preds[u].orEmpty().any { p -> p !in sccSet }
                }.toSet()
                val innerNodes = sccSet - headers
                if (innerNodes.isNotEmpty() && headers.isNotEmpty()) {
                    decomposeSubgraph(innerNodes, "${groupTag}/")
                }
            }
        }

        decomposeSubgraph(reachable, "")
        return CfgLoopAnalysis(
            reachableIds = reachable,
            loopBlocks = loopBlocks,
            loopBackEdges = loopBackEdges,
            loopGroupByBlock = loopGroupByBlock,
        )
    }

    private fun tarjanSccs(nodes: Set<Int>, succs: Map<Int, List<Int>>): List<List<Int>> {
        var idx = 0
        val indexMap = HashMap<Int, Int>()
        val lowlink = HashMap<Int, Int>()
        val stack = ArrayDeque<Int>()
        val onStack = HashSet<Int>()
        val result = mutableListOf<List<Int>>()

        fun strongConnect(v: Int) {
            indexMap[v] = idx
            lowlink[v] = idx
            idx++
            stack.addLast(v)
            onStack += v

            for (w in succs[v].orEmpty()) {
                if (w !in nodes) continue
                if (w !in indexMap) {
                    strongConnect(w)
                    lowlink[v] = minOf(lowlink.getValue(v), lowlink.getValue(w))
                } else if (w in onStack) {
                    lowlink[v] = minOf(lowlink.getValue(v), indexMap.getValue(w))
                }
            }

            if (lowlink[v] == indexMap[v]) {
                val comp = mutableListOf<Int>()
                while (true) {
                    val w = stack.removeLast()
                    onStack.remove(w)
                    comp += w
                    if (w == v) break
                }
                result += comp.reversed()
            }
        }

        for (n in nodes) {
            if (n !in indexMap) strongConnect(n)
        }
        return result
    }
}

/**
 * Phase 6B Alias, Capture, Retention, Cycle, Replaceable-Slot, Nested-Payload & Context-Sensitive
 * Summary Engine (hardened for C2, H1, H2, H3, M1, M2).
 */
object AliasAndEffectEngine {

    private data class EffectSummaryExt(
        val summary: FunctionStorageSummary,
        val activeCallbackSlotsOnExit: Map<String, Set<Pair<String, SourceSpan>>>,
        val deregisteredCallbackSlots: Set<String>,
        val mayRegisterBeforeMustClear: Map<String, Set<Pair<String, SourceSpan>>> = emptyMap(),
        val mustClearBeforeExit: Set<String> = emptySet(),
    )

    private val SAFE_ACCESS_CODES = setOf(
        StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
        StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
    )
    private val RECLAMATION_CODES = setOf(
        StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
        StorageDiagnosticCodes.CROSS_LIFETIME_REFERENCE_CYCLE,
        StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
        StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
    )
    private val CAPACITY_CODES = setOf(
        StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
        StorageDiagnosticCodes.NESTED_UNBOUNDED_PAYLOAD,
        StorageDiagnosticCodes.STORAGE_ARITHMETIC_OVERFLOW,
        StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
    )

    internal fun reverseTopologicalOrder(
        reachableFns: Collection<String>,
        directCallees: Map<String, Set<String>>,
    ): List<String> {
        val visited = HashSet<String>(reachableFns.size * 2)
        val order = ArrayList<String>(reachableFns.size)
        fun dfs(fid: String) {
            if (!visited.add(fid)) return
            for (callee in directCallees[fid].orEmpty()) {
                if (callee in reachableFns) dfs(callee)
            }
            order.add(fid)
        }
        for (fid in reachableFns) {
            dfs(fid)
        }
        return order
    }

    fun analyze(
        module: EffectModule,
        budgets: StorageBudgetConfig = StorageBudgetConfig(),
        contracts: Map<String, StorageBindingContract> = StandardStorageContracts.ALL,
        compilerFlags: List<String> = budgets.compilerFlags,
        skipPlanAndFingerprints: Boolean = false,
    ): EffectVerificationResult {
        val diagnostics = mutableListOf<StorageDiagnostic>()
        val fnById = module.functions.associateBy { it.id }
        val globalById = module.globals.associateBy { it.id }

        val entryFn = fnById[module.entryFunctionId]
        if (entryFn == null) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                span = null,
                summary = "Entry function '${module.entryFunctionId}' not found in EffectModule",
                remediationHint = "Provide a valid closed entry function.",
            )
            return EffectVerificationResult(
                analysis = StorageAnalysisResult(false, null, emptyList(), diagnostics),
                aliasedMutableSites = emptyMap(),
                detectedIntraFrameCycles = emptyList(),
                functionContextCounts = emptyMap(),
            )
        }

        // Precompute reachable blocks & SCC loop decomposition for every function (H1)
        val loopInfoByFn = LinkedHashMap<String, CfgLoopAnalysis>()
        for (fn in module.functions) {
            loopInfoByFn[fn.id] = analyzeEffectLoops(fn)
        }

        // 1. Build closed call graph (strictly over reachable blocks!), detect opaque calls, unmodeled bindings, and recursion.
        val callGraphEdges = mutableListOf<CallGraphEdge>()
        val directCallees = LinkedHashMap<String, MutableSet<String>>()
        val reachableFns = LinkedHashSet<String>()
        val callPathToFn = LinkedHashMap<String, List<String>>()

        val bfs = ArrayDeque<String>()
        reachableFns += entryFn.id
        callPathToFn[entryFn.id] = listOf(entryFn.name)
        bfs.addLast(entryFn.id)

        while (bfs.isNotEmpty()) {
            val fid = bfs.removeFirst()
            val fn = fnById.getValue(fid)
            val loopInfo = loopInfoByFn.getValue(fid)
            val callees = directCallees.getOrPut(fid) { LinkedHashSet() }
            for (blk in fn.blocks) {
                if (blk.id !in loopInfo.reachableIds) continue
                val inLoop = blk.id in loopInfo.loopBlocks
                for (op in blk.ops) {
                    when (op) {
                        is EffectOp.OpaqueCall -> {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                span = op.span,
                                summary = "Opaque or unresolved call '${op.targetDescription}'",
                                callPath = callPathToFn.getValue(fid) + op.targetDescription,
                                remediationHint = "Replace dynamic/opaque call with a closed direct call or modeled contract.",
                            )
                        }
                        is EffectOp.Call -> {
                            val target = fnById[op.calleeId]
                            if (target == null) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                    span = op.span,
                                    summary = "Call to unresolved function '${op.calleeId}'",
                                    callPath = callPathToFn.getValue(fid) + op.calleeId,
                                    remediationHint = "Ensure all reachable callees are present in the closed compilation unit.",
                                )
                            } else {
                                callees += target.id
                                callGraphEdges += CallGraphEdge(
                                    callerId = fid,
                                    calleeId = target.id,
                                    isIntrinsic = false,
                                    callSiteSpan = op.span,
                                    inLoop = inLoop,
                                )
                                if (reachableFns.add(target.id)) {
                                    callPathToFn[target.id] = callPathToFn.getValue(fid) + target.name
                                    bfs.addLast(target.id)
                                }
                            }
                        }
                        is EffectOp.NativeCall -> {
                            val contract = contracts[op.bindingId]
                            if (contract == null || !contract.modeled) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.UNMODELED_NATIVE_BINDING,
                                    span = op.span,
                                    summary = "Unmodeled native binding '${op.bindingId}' cannot be proven bounded",
                                    callPath = callPathToFn.getValue(fid) + op.bindingId,
                                    remediationHint = "Register a reviewed, modeled StorageBindingContract for '${op.bindingId}' with explicit retention and stack bounds.",
                                )
                            } else if (contract.allocatesNativeHeap) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.UNMODELED_NATIVE_BINDING,
                                    span = op.span,
                                    summary = "Native binding '${op.bindingId}' performs unbounded native heap allocation",
                                    originDetail = "contract '${contract.bindingId}' v${contract.contractVersion} declares allocatesNativeHeap=true",
                                    callPath = callPathToFn.getValue(fid) + op.bindingId,
                                    remediationHint = "Use caller-provided bounded storage instead of native heap allocation in the strict profile.",
                                )
                            } else {
                                callGraphEdges += CallGraphEdge(
                                    callerId = fid,
                                    calleeId = op.bindingId,
                                    isIntrinsic = true,
                                    callSiteSpan = op.span,
                                    inLoop = inLoop,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        // Detect direct or mutual recursion (KOTL-XMM-003)
        detectRecursion(reachableFns, directCallees, fnById, callPathToFn, diagnostics)

        // 2. Context-sensitive fixed-point summary & alias/effect verification
        val contextsByFn = LinkedHashMap<String, LinkedHashSet<String>>()
        val summariesExt = LinkedHashMap<String, EffectSummaryExt>()
        val originsBySiteId = LinkedHashMap<String, AllocationOrigin>()
        val allocScopeBySiteId = LinkedHashMap<String, AbstractLoc.AllocSite>()
        val aliasedMutableSites = LinkedHashMap<String, MutableSet<String>>()
        val referenceEdges = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
        val siteOriginDesc = LinkedHashMap<String, String>()
        val siteLivePoints = LinkedHashMap<String, Set<Int>>()
        val siteLiveRanges = LinkedHashMap<String, Pair<Int, Int>>()

        // Account static globals first
        for (g in module.globals) {
            try {
                val alignedSize = StorageMath.checkedAlignUp(g.sizeBytes, g.alignmentBytes, g.span, "global '${g.id}'")
                val origin = AllocationOrigin(
                    siteId = "global:${g.id}",
                    functionId = "<static>",
                    blockId = null,
                    stmtIndex = null,
                    span = g.span,
                    scope = StorageScopeKind.STATIC_STARTUP,
                    elementCount = 1L,
                    elementSizeBytes = g.sizeBytes,
                    headerBytes = 0L,
                    transitivePayloadBytes = 0L,
                    alignmentBytes = g.alignmentBytes,
                    totalBytes = alignedSize,
                    zeroInitializedOnReuse = false,
                    inFunctionFrame = false,
                    description = "static global ${g.id}",
                )
                originsBySiteId[origin.siteId] = origin
                allocScopeBySiteId[origin.siteId] = AbstractLoc.AllocSite(
                    siteId = origin.siteId,
                    ownerFunctionId = "<static>",
                    scope = StorageScopeKind.STATIC_STARTUP,
                    mutable = g.mutable,
                    span = g.span,
                    commonOwnerGroup = "<static>",
                )
                siteOriginDesc[origin.siteId] = "static global '${g.id}' at ${g.span.file}:${g.span.line}"
            } catch (ex: StorageOverflowException) {
                diagnostics += ex.diagnostic.copy(siteId = "global:${g.id}")
            }
        }

        val pendingContexts = ArrayDeque<Pair<String, List<String>>>()
        val initialSig = entryFn.paramNames.map { "entry_arg" }
        contextsByFn.getOrPut(entryFn.id) { LinkedHashSet() }.add(initialSig.joinToString(","))
        pendingContexts.addLast(entryFn.id to initialSig)

        var limitExceeded = false
        var iteration = 0

        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            summariesExt[fid] = EffectSummaryExt(
                summary = FunctionStorageSummary(
                    functionId = fid,
                    kotlinName = fn.name,
                    contextCount = 1,
                    returnAliasOrigins = emptySet(),
                    retainedParamIndices = emptySet(),
                    writtenLocations = emptySet(),
                    capturedCells = emptySet(),
                    allocationSiteIds = emptyList(),
                    callbackMultiplicity = emptyMap(),
                    acquiredResources = emptySet(),
                    releasedResources = emptySet(),
                    ownFrameBytes = 0L,
                    peakScratchBytes = 0L,
                    transitiveFrameBytes = 0L,
                    outputMaxBytes = fn.callerResultSlotBytes,
                    hasFailureEdges = false,
                    usesCallerResultSlot = fn.callerResultSlotBytes != null,
                ),
                activeCallbackSlotsOnExit = emptyMap(),
                deregisteredCallbackSlots = emptySet(),
            )
        }

        // Discover concrete call contexts up to `budgets.maxContextsPerFunction`
        while (pendingContexts.isNotEmpty() && !limitExceeded) {
            iteration++
            if (iteration > budgets.maxFixpointIterations) {
                limitExceeded = true
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                    span = entryFn.span,
                    summary = "Context-sensitive analysis exceeded maxFixpointIterations (${budgets.maxFixpointIterations})",
                    remediationHint = "Simplify mutually dependent call contexts or increase analysis context cap only after auditing bounds.",
                )
                break
            }
            val (fid, ctxArgs) = pendingContexts.removeFirst()
            val fn = fnById[fid] ?: continue
            val loopInfo = loopInfoByFn.getValue(fid)
            for (blk in fn.blocks) {
                if (blk.id !in loopInfo.reachableIds) continue
                for (op in blk.ops) {
                    if (op is EffectOp.Call && op.calleeId in fnById) {
                        val ctxKey = (op.argVars + listOfNotNull(op.contextTag) + ctxArgs.take(2)).joinToString("|")
                        val set = contextsByFn.getOrPut(op.calleeId) { LinkedHashSet() }
                        if (ctxKey !in set) {
                            if (set.size >= budgets.maxContextsPerFunction) {
                                limitExceeded = true
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                                    span = op.span,
                                    summary = "Call-context budget exceeded for '${op.calleeId}' (limit ${budgets.maxContextsPerFunction})",
                                    callPath = (callPathToFn[fid] ?: listOf(fn.name)) + op.calleeId,
                                    remediationHint = "Widened to unknown and failed closed; reduce polymorphic call-context explosion or specialize call sites.",
                                )
                                break
                            }
                            set += ctxKey
                            pendingContexts.addLast(op.calleeId to op.argVars)
                        }
                    }
                }
                if (limitExceeded) break
            }
        }

        // Monotone CFG fixed-point interprocedural summary computation (C2)
        // Traverse in reverse topological order (callees before callers) so acyclic summaries converge in 1 pass.
        val summaryOrder = reverseTopologicalOrder(reachableFns, directCallees)
        var summaryChanged = true
        var fixIter = 0
        while (summaryChanged && !limitExceeded) {
            fixIter++
            if (fixIter > budgets.maxFixpointIterations) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                    span = entryFn.span,
                    summary = "Summary fixed-point iteration exceeded limit (${budgets.maxFixpointIterations})",
                    remediationHint = "Widened to unknown and failed closed; ensure call and alias summaries converge monotonically.",
                )
                break
            }
            summaryChanged = false

            for (fid in summaryOrder) {
                val fn = fnById.getValue(fid)
                val (passSummary, converged) = summarizeFunctionMonotone(
                    fn = fn,
                    loopInfo = loopInfoByFn.getValue(fid),
                    summaries = summariesExt,
                    contracts = contracts,
                    contextCount = contextsByFn[fid]?.size ?: 1,
                    budgets = budgets,
                )
                if (!converged) {
                    limitExceeded = true
                    diagnostics += StorageDiagnostic(
                        code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                        span = fn.span,
                        summary = "Intraprocedural summary CFG fixed-point in '${fn.name}' exceeded limit (${budgets.maxFixpointIterations})",
                        callPath = callPathToFn[fid] ?: listOf(fn.name),
                        remediationHint = "Simplify alias flow inside '${fn.name}'.",
                    )
                    break
                }
                if (passSummary != summariesExt[fid]) {
                    summariesExt[fid] = passSummary
                    summaryChanged = true
                }
            }
        }

        val summaries = LinkedHashMap<String, FunctionStorageSummary>()
        for ((k, v) in summariesExt) summaries[k] = v.summary

        // Final verification pass over every reachable function
        for (fid in reachableFns) {
            val fn = fnById.getValue(fid)
            val callPath = callPathToFn[fid] ?: listOf(fn.name)
            verifyFunctionEffects(
                fn = fn,
                loopInfo = loopInfoByFn.getValue(fid),
                callPath = callPath,
                fnById = fnById,
                globalById = globalById,
                summariesExt = summariesExt,
                contracts = contracts,
                budgets = budgets,
                originsBySiteId = originsBySiteId,
                allocScopeBySiteId = allocScopeBySiteId,
                aliasedMutableSites = aliasedMutableSites,
                referenceEdges = referenceEdges,
                siteOriginDesc = siteOriginDesc,
                siteLivePoints = siteLivePoints,
                siteLiveRanges = siteLiveRanges,
                diagnostics = diagnostics,
            )
        }

        // 3. Cross-lifetime reference cycle verification (KOTL-XMM-007)
        val intraFrameCycles = verifyReferenceCycles(
            referenceEdges = referenceEdges,
            allocScopeBySiteId = allocScopeBySiteId,
            siteOriginDesc = siteOriginDesc,
            diagnostics = diagnostics,
        )

        if (skipPlanAndFingerprints) {
            return EffectVerificationResult(
                analysis = StorageAnalysisResult(
                    passed = diagnostics.isEmpty(),
                    plan = null,
                    siteReports = emptyList(),
                    diagnostics = diagnostics,
                ),
                aliasedMutableSites = aliasedMutableSites.mapValues { it.value.toSet() },
                detectedIntraFrameCycles = intraFrameCycles,
                functionContextCounts = contextsByFn.mapValues { it.value.size },
            )
        }

        // 4. Region layout, conflict-free scratch packing (H2), transitive scratch & stack peaks (H3), and exact budgets!
        val regions = mutableListOf<PlannedRegion>()
        val plannedAllocations = mutableListOf<PlannedAllocation>()
        val siteReports = mutableListOf<StorageSiteReport>()

        var peakStaticBytes = 0L
        var peakScratchBytes = 0L
        var maxEstimatedIrFrameBytes = 0L

        val staticSites = originsBySiteId.values.filter { it.scope == StorageScopeKind.STATIC_STARTUP }
        val nonStaticByFn = originsBySiteId.values
            .filter { it.scope != StorageScopeKind.STATIC_STARTUP }
            .groupBy { it.functionId }

        try {
            // Static region
            var staticCursor = 0L
            var staticMaxAlign = 1L
            for (origin in staticSites) {
                staticCursor = StorageMath.checkedAlignUp(staticCursor, origin.alignmentBytes, origin.span, "static region offset")
                val offset = staticCursor
                staticCursor = StorageMath.checkedAdd(staticCursor, origin.totalBytes, origin.span, "static region size")
                staticMaxAlign = maxOf(staticMaxAlign, origin.alignmentBytes)
                plannedAllocations += PlannedAllocation(
                    siteId = origin.siteId,
                    scope = origin.scope,
                    region = "static_data",
                    regionKind = StorageRegionKind.STATIC_DATA,
                    offsetBytes = offset,
                    sizeBytes = origin.totalBytes,
                    alignmentBytes = origin.alignmentBytes,
                    liveStartPoint = 0,
                    liveEndPoint = Int.MAX_VALUE,
                    reusableSlotGroup = null,
                    ownerFunctionId = origin.functionId,
                    span = origin.span,
                    zeroInitializedOnReuse = false,
                    inFunctionFrame = false,
                )
            }
            peakStaticBytes = staticCursor
            if (staticSites.isNotEmpty() || peakStaticBytes > 0L) {
                regions += PlannedRegion(
                    name = "static_data",
                    kind = StorageRegionKind.STATIC_DATA,
                    ownerFunctionId = null,
                    sizeBytes = peakStaticBytes,
                    alignmentBytes = staticMaxAlign,
                    capacityLimitBytes = budgets.maxStaticRamBytes,
                    inFunctionFrame = false,
                )
            }
            if (peakStaticBytes > budgets.maxStaticRamBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = staticSites.lastOrNull()?.span,
                    summary = "Static RAM requirement ($peakStaticBytes bytes) exceeds budget (${budgets.maxStaticRamBytes} bytes) by ${peakStaticBytes - budgets.maxStaticRamBytes} byte(s)",
                    remediationHint = "Reduce static global state or raise maxStaticRamBytes if board RAM allows.",
                    siteId = staticSites.lastOrNull()?.siteId,
                )
            }

            // Per-function local frame & conflict-free scratch packing (H2)
            val ownFrameBytesByFn = LinkedHashMap<String, Long>()
            val ownScratchBytesByFn = LinkedHashMap<String, Long>()
            for (fid in reachableFns) {
                val fn = fnById.getValue(fid)
                val fnOrigins = nonStaticByFn[fid].orEmpty()
                val scratchOrigins = fnOrigins.filter { it.scope == StorageScopeKind.ITERATION_SCRATCH }
                val frameOrigins = fnOrigins.filter { it.scope != StorageScopeKind.ITERATION_SCRATCH }

                var frameCursor = 0L
                var frameAlign = 1L
                for (origin in frameOrigins) {
                    frameCursor = StorageMath.checkedAlignUp(frameCursor, origin.alignmentBytes, origin.span, "frame offset in '$fid'")
                    val offset = frameCursor
                    frameCursor = StorageMath.checkedAdd(frameCursor, origin.totalBytes, origin.span, "frame size in '$fid'")
                    frameAlign = maxOf(frameAlign, origin.alignmentBytes)
                    val (lStart, lEnd) = siteLiveRanges[origin.siteId] ?: (0 to 1)
                    val regionKind = when (origin.scope) {
                        StorageScopeKind.CALLER_SLOT -> StorageRegionKind.CALLER_SLOT
                        StorageScopeKind.ENCLOSED_OBJECT -> StorageRegionKind.ENCLOSED_STORAGE
                        else -> StorageRegionKind.LOCAL_FRAME
                    }
                    plannedAllocations += PlannedAllocation(
                        siteId = origin.siteId,
                        scope = origin.scope,
                        region = "frame:$fid",
                        regionKind = regionKind,
                        offsetBytes = offset,
                        sizeBytes = origin.totalBytes,
                        alignmentBytes = origin.alignmentBytes,
                        liveStartPoint = lStart,
                        liveEndPoint = lEnd,
                        reusableSlotGroup = null,
                        ownerFunctionId = fid,
                        span = origin.span,
                        zeroInitializedOnReuse = origin.zeroInitializedOnReuse,
                        inFunctionFrame = origin.inFunctionFrame,
                    )
                }

                // H2: Sound interval-graph packing checking ALL placed occupants overlapping [candOff, candOff + size)!
                var scratchRegionSize = 0L
                var scratchAlign = 1L
                val placedScratch = mutableListOf<Pair<PlannedAllocation, Set<Int>>>()

                for (origin in scratchOrigins) {
                    val livePts = siteLivePoints[origin.siteId].orEmpty()
                    val (lStart, lEnd) = siteLiveRanges[origin.siteId] ?: (0 to 1)

                    val candidates = sortedSetOf(0L)
                    for ((prev, _) in placedScratch) {
                        val prevEnd = StorageMath.checkedAdd(prev.offsetBytes, prev.sizeBytes, origin.span, "scratch candidate end")
                        candidates += StorageMath.checkedAlignUp(prevEnd, origin.alignmentBytes, origin.span, "scratch candidate align")
                    }

                    var chosenOffset: Long? = null
                    for (cand in candidates) {
                        if (cand % origin.alignmentBytes != 0L) continue
                        val candEnd = StorageMath.checkedAdd(cand, origin.totalBytes, origin.span, "scratch candidate range")
                        val conflicts = placedScratch.any { (prev, prevPts) ->
                            val prevEnd = StorageMath.checkedAdd(prev.offsetBytes, prev.sizeBytes, origin.span, "placed scratch end")
                            val bytesOverlap = origin.totalBytes > 0L && prev.sizeBytes > 0L && cand < prevEnd && prev.offsetBytes < candEnd
                            if (!bytesOverlap) {
                                false
                            } else {
                                val intervalOverlap = !(lEnd < prev.liveStartPoint || prev.liveEndPoint < lStart)
                                val ptsOverlap = livePts.any { it in prevPts }
                                intervalOverlap || ptsOverlap
                            }
                        }
                        if (!conflicts) {
                            chosenOffset = cand
                            break
                        }
                    }

                    val offset = chosenOffset ?: StorageMath.checkedAlignUp(scratchRegionSize, origin.alignmentBytes, origin.span, "scratch fallback")
                    val endOffset = StorageMath.checkedAdd(offset, origin.totalBytes, origin.span, "scratch end")
                    if (endOffset > scratchRegionSize) scratchRegionSize = endOffset
                    scratchAlign = maxOf(scratchAlign, origin.alignmentBytes)

                    val alloc = PlannedAllocation(
                        siteId = origin.siteId,
                        scope = origin.scope,
                        region = "scratch:$fid",
                        regionKind = StorageRegionKind.ITERATION_SCRATCH,
                        offsetBytes = offset,
                        sizeBytes = origin.totalBytes,
                        alignmentBytes = origin.alignmentBytes,
                        liveStartPoint = lStart,
                        liveEndPoint = lEnd,
                        reusableSlotGroup = "scratch_grp_$offset",
                        ownerFunctionId = fid,
                        span = origin.span,
                        zeroInitializedOnReuse = true,
                        inFunctionFrame = origin.inFunctionFrame,
                    )
                    placedScratch += alloc to livePts
                    plannedAllocations += alloc
                }

                if (frameCursor > 0L) {
                    regions += PlannedRegion(
                        name = "frame:$fid",
                        kind = StorageRegionKind.LOCAL_FRAME,
                        ownerFunctionId = fid,
                        sizeBytes = frameCursor,
                        alignmentBytes = frameAlign,
                        capacityLimitBytes = budgets.maxStackBytes,
                        inFunctionFrame = true,
                    )
                }
                if (scratchRegionSize > 0L) {
                    val anyInFrame = scratchOrigins.any { it.inFunctionFrame }
                    regions += PlannedRegion(
                        name = "scratch:$fid",
                        kind = StorageRegionKind.ITERATION_SCRATCH,
                        ownerFunctionId = fid,
                        sizeBytes = scratchRegionSize,
                        alignmentBytes = scratchAlign,
                        capacityLimitBytes = budgets.maxScratchBytes,
                        inFunctionFrame = anyInFrame,
                    )
                }

                val inFrameScratch = if (scratchOrigins.any { it.inFunctionFrame }) scratchRegionSize else 0L
                val ownFrame = StorageMath.checkedAdd(frameCursor, inFrameScratch, fn.span, "own frame '$fid'")
                ownFrameBytesByFn[fid] = ownFrame
                ownScratchBytesByFn[fid] = scratchRegionSize
            }

            // H3: Compute BOTH transitive call-path peak frame AND transitive call-path peak scratch across DAG!
            val transitiveFrame = LinkedHashMap<String, Long>()
            val transitiveScratch = LinkedHashMap<String, Long>()

            fun computeTransitiveFrame(fid: String, visiting: MutableSet<String>): Long {
                transitiveFrame[fid]?.let { return it }
                if (!visiting.add(fid)) return ownFrameBytesByFn[fid] ?: 0L
                var maxCallee = 0L
                for (callee in directCallees[fid].orEmpty()) {
                    val cBytes = computeTransitiveFrame(callee, visiting)
                    if (cBytes > maxCallee) maxCallee = cBytes
                }
                val fn = fnById[fid]
                val loopInfo = loopInfoByFn[fid]
                if (fn != null && loopInfo != null) {
                    for (blk in fn.blocks) {
                        if (blk.id !in loopInfo.reachableIds) continue
                        for (op in blk.ops) {
                            if (op is EffectOp.NativeCall) {
                                val c = contracts[op.bindingId]
                                if (c != null && c.stackBytes > maxCallee) {
                                    maxCallee = c.stackBytes
                                }
                            }
                        }
                    }
                }
                visiting.remove(fid)
                val total = StorageMath.checkedAdd(ownFrameBytesByFn[fid] ?: 0L, maxCallee, fn?.span, "transitive frame '$fid'")
                transitiveFrame[fid] = total
                return total
            }

            fun computeTransitiveScratch(fid: String, visiting: MutableSet<String>): Long {
                transitiveScratch[fid]?.let { return it }
                if (!visiting.add(fid)) return ownScratchBytesByFn[fid] ?: 0L
                var maxCallee = 0L
                for (callee in directCallees[fid].orEmpty()) {
                    val cBytes = computeTransitiveScratch(callee, visiting)
                    if (cBytes > maxCallee) maxCallee = cBytes
                }
                visiting.remove(fid)
                val total = StorageMath.checkedAdd(ownScratchBytesByFn[fid] ?: 0L, maxCallee, fnById[fid]?.span, "transitive scratch '$fid'")
                transitiveScratch[fid] = total
                return total
            }

            for (fid in reachableFns) {
                val tf = computeTransitiveFrame(fid, mutableSetOf())
                val ts = computeTransitiveScratch(fid, mutableSetOf())
                val cur = summaries.getValue(fid)
                summaries[fid] = cur.copy(
                    ownFrameBytes = ownFrameBytesByFn[fid] ?: 0L,
                    peakScratchBytes = ts,
                    transitiveFrameBytes = tf,
                )
            }
            maxEstimatedIrFrameBytes = transitiveFrame[entryFn.id] ?: 0L
            peakScratchBytes = transitiveScratch[entryFn.id] ?: 0L

            if (peakScratchBytes > budgets.maxScratchBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = entryFn.span,
                    summary = "Peak transitive scratch storage ($peakScratchBytes bytes) exceeds budget (${budgets.maxScratchBytes} bytes) by ${peakScratchBytes - budgets.maxScratchBytes} byte(s)",
                    remediationHint = "Reduce temporary scratch allocation size or split non-overlapping lifetimes.",
                )
            }
            if (maxEstimatedIrFrameBytes > budgets.maxStackBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = entryFn.span,
                    summary = "Estimated peak call-graph stack frame ($maxEstimatedIrFrameBytes bytes) exceeds budget (${budgets.maxStackBytes} bytes) by ${maxEstimatedIrFrameBytes - budgets.maxStackBytes} byte(s)",
                    remediationHint = "Reduce local frame allocations or call depth.",
                )
            }

            val dedicatedScratch = regions
                .filter { it.kind == StorageRegionKind.ITERATION_SCRATCH && !it.inFunctionFrame }
                .fold(0L) { acc, r -> StorageMath.checkedAdd(acc, r.sizeBytes, entryFn.span, "dedicated scratch sum") }
            val totalRam = StorageMath.checkedAdd(
                StorageMath.checkedAdd(peakStaticBytes, dedicatedScratch, entryFn.span, "total RAM"),
                maxEstimatedIrFrameBytes,
                entryFn.span,
                "total RAM",
            )
            if (totalRam > budgets.maxTotalRamBytes) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                    span = entryFn.span,
                    summary = "Total RAM requirement ($totalRam bytes) exceeds budget (${budgets.maxTotalRamBytes} bytes) by ${totalRam - budgets.maxTotalRamBytes} byte(s)",
                    remediationHint = "Reduce static data, scratch buffers, or call-stack footprint.",
                )
            }
        } catch (ex: StorageOverflowException) {
            diagnostics += ex.diagnostic
        }

        // M2: Match site diagnostics STRICTLY by explicit `diag.siteId == origin.siteId`!
        val plannedBySite = plannedAllocations.associateBy { it.siteId }
        val diagsBySiteId = LinkedHashMap<String, MutableList<StorageDiagnostic>>()
        for (d in diagnostics) {
            val sid = d.siteId
            if (sid != null) diagsBySiteId.getOrPut(sid) { mutableListOf() }.add(d)
        }
        val hasError = diagnostics.isNotEmpty()
        for (origin in originsBySiteId.values) {
            val p = plannedBySite[origin.siteId]
            val regionKind = p?.regionKind ?: when (origin.scope) {
                StorageScopeKind.STATIC_STARTUP -> StorageRegionKind.STATIC_DATA
                StorageScopeKind.ITERATION_SCRATCH -> StorageRegionKind.ITERATION_SCRATCH
                StorageScopeKind.CALLER_SLOT -> StorageRegionKind.CALLER_SLOT
                StorageScopeKind.ENCLOSED_OBJECT -> StorageRegionKind.ENCLOSED_STORAGE
                StorageScopeKind.LOCAL_FRAME -> StorageRegionKind.LOCAL_FRAME
            }
            val budgetLimit = when (regionKind) {
                StorageRegionKind.STATIC_DATA -> budgets.maxStaticRamBytes
                StorageRegionKind.ITERATION_SCRATCH -> budgets.maxScratchBytes
                else -> budgets.maxStackBytes
            }
            val siteDiags = diagsBySiteId[origin.siteId].orEmpty()
            val safeDiag = siteDiags.firstOrNull { it.code in SAFE_ACCESS_CODES }
            val reclDiag = siteDiags.firstOrNull { it.code in RECLAMATION_CODES }
            val capDiag = siteDiags.firstOrNull { it.code in CAPACITY_CODES }
            val safeOk = safeDiag == null
            val reclOk = reclDiag == null
            val capOk = origin.totalBytes <= budgetLimit && capDiag == null
            val reclKind = when (origin.scope) {
                StorageScopeKind.STATIC_STARTUP -> "firmware-lifetime static state"
                StorageScopeKind.ITERATION_SCRATCH -> "loop back-edge reusable scratch (zero-reinitialized)"
                StorageScopeKind.CALLER_SLOT -> "caller-provided result slot"
                StorageScopeKind.ENCLOSED_OBJECT -> "bounded enclosed owner scope"
                StorageScopeKind.LOCAL_FRAME -> "function scope exit"
            }
            siteReports += StorageSiteReport(
                origin = origin,
                planned = p,
                obligations = SiteObligations(
                    safeAccess = SafeAccessObligation(
                        siteId = origin.siteId,
                        satisfied = safeOk,
                        evidence = if (safeOk) "All borrows & aliases contained within ${origin.scope}" else safeDiag.summary,
                        violationCode = if (safeOk) null else safeDiag.code,
                    ),
                    reclamation = ReclamationObligation(
                        siteId = origin.siteId,
                        satisfied = reclOk,
                        reclamationKind = reclKind,
                        evidence = if (reclOk) "Proven reclaimed via $reclKind" else reclDiag.summary,
                        violationCode = if (reclOk) null else reclDiag.code,
                    ),
                    capacity = CapacityObligation(
                        siteId = origin.siteId,
                        region = regionKind,
                        requiredBytes = origin.totalBytes,
                        budgetBytes = budgetLimit,
                        satisfied = capOk,
                        evidence = "${origin.totalBytes} / $budgetLimit bytes (elements=${origin.elementCount}, payload=${origin.transitivePayloadBytes}B, align=${origin.alignmentBytes}B)",
                        violationCode = if (capOk) null else (capDiag?.code ?: StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED),
                    ),
                ),
            )
        }

        val irFp = effectModuleFingerprint(module)
        val profileFp = StorageFingerprints.targetProfileSha256(budgets)
        val flagsFp = StorageFingerprints.compilerFlagsFingerprint(compilerFlags)
        val contractsFp = StorageFingerprints.contractsFingerprint(contracts)
        val verified = !hasError

        val planFp = StorageFingerprints.computePlanFingerprint(
            planVersion = 1,
            irFingerprintSha256 = irFp,
            targetProfileSha256 = profileFp,
            compilerFlagsFingerprint = flagsFp,
            contractsFingerprint = contractsFp,
            regions = regions,
            allocations = plannedAllocations,
            functionSummaries = summaries,
            callGraphEdges = callGraphEdges,
            peakStaticBytes = peakStaticBytes,
            peakScratchBytes = peakScratchBytes,
            maxEstimatedIrFrameBytes = maxEstimatedIrFrameBytes,
            obligationsVerified = verified,
        )

        val plan = if (verified) {
            StoragePlan(
                planVersion = 1,
                irFingerprintSha256 = irFp,
                targetProfileSha256 = profileFp,
                compilerFlagsFingerprint = flagsFp,
                contractsFingerprint = contractsFp,
                regions = regions,
                allocations = plannedAllocations,
                functionSummaries = summaries.toMap(),
                callGraphEdges = callGraphEdges,
                peakStaticBytes = peakStaticBytes,
                peakScratchBytes = peakScratchBytes,
                maxEstimatedIrFrameBytes = maxEstimatedIrFrameBytes,
                obligationsVerified = true,
                planFingerprintSha256 = planFp,
            )
        } else null

        return EffectVerificationResult(
            analysis = StorageAnalysisResult(
                passed = verified,
                plan = plan,
                siteReports = siteReports,
                diagnostics = diagnostics,
            ),
            aliasedMutableSites = aliasedMutableSites.mapValues { it.value.toSet() },
            detectedIntraFrameCycles = intraFrameCycles,
            functionContextCounts = contextsByFn.mapValues { it.value.size },
        )
    }

    /**
     * M1: Collision-free, length-prefixed binary SHA-256 fingerprint over complete [EffectModule].
     */
    fun effectModuleFingerprint(module: EffectModule): String {
        val h = CanonicalHashBuilder("kotl.effect-ir.v2")
        h.writeString(module.entryFunctionId)
        h.writeInt(module.globals.size)
        for (g in module.globals) {
            h.writeString(g.id)
            h.writeLong(g.sizeBytes)
            h.writeLong(g.alignmentBytes)
            h.writeBool(g.mutable)
            h.writeSpan(g.span)
        }
        h.writeInt(module.functions.size)
        for (fn in module.functions) {
            h.writeString(fn.id)
            h.writeString(fn.name)
            h.writeStringList(fn.paramNames)
            h.writeBool(fn.isEntry)
            h.writeNullableLong(fn.callerResultSlotBytes)
            h.writeSpan(fn.span)
            h.writeInt(fn.blocks.size)
            for (b in fn.blocks) {
                h.writeInt(b.id)
                h.writeString(b.label)
                h.writeInt(b.ops.size)
                for (op in b.ops) encodeEffectOp(h, op)
                encodeEffectTerminator(h, b.terminator)
            }
        }
        return h.digestHex()
    }

    private fun encodeEffectOp(h: CanonicalHashBuilder, op: EffectOp) {
        h.writeSpan(op.span)
        when (op) {
            is EffectOp.Alloc -> {
                h.writeByte(1)
                h.writeString(op.siteId)
                h.writeString(op.destVar)
                h.writeString(op.scope.name)
                h.writeNullableLong(op.elementCount)
                h.writeLong(op.elementHeaderBytes)
                h.writeNullableLong(op.elementPayloadMaxBytes)
                h.writeBool(op.hasVariablePayload)
                h.writeLong(op.headerBytes)
                h.writeLong(op.capturedCellBytes)
                h.writeLong(op.transientCopyBytes)
                h.writeLong(op.alignmentBytes)
                h.writeBool(op.mutable)
                h.writeBool(op.zeroInitializedOnReuse)
                h.writeBool(op.inFunctionFrame)
                h.writeNullableString(op.commonOwnerGroup)
                h.writeString(op.description)
            }
            is EffectOp.Alias -> { h.writeByte(2); h.writeString(op.destVar); h.writeString(op.sourceVar) }
            is EffectOp.Read -> { h.writeByte(3); h.writeString(op.targetVar) }
            is EffectOp.Write -> { h.writeByte(4); h.writeString(op.targetVar) }
            is EffectOp.FieldStore -> { h.writeByte(5); h.writeString(op.ownerVar); h.writeString(op.fieldName); h.writeString(op.valueVar) }
            is EffectOp.StoreGlobal -> { h.writeByte(6); h.writeString(op.globalId); h.writeString(op.valueVar) }
            is EffectOp.LoadGlobal -> { h.writeByte(7); h.writeString(op.destVar); h.writeString(op.globalId) }
            is EffectOp.CreateCapturedCell -> {
                h.writeByte(8)
                h.writeString(op.cellId)
                h.writeString(op.destVar)
                h.writeString(op.scope.name)
                h.writeLong(op.sizeBytes)
                h.writeBool(op.mutable)
            }
            is EffectOp.InvokeSyncClosure -> {
                h.writeByte(9)
                h.writeString(op.closureName)
                h.writeStringList(op.capturedVars)
                h.writeBool(op.mutatesCaptures)
            }
            is EffectOp.RegisterCallback -> {
                h.writeByte(10)
                h.writeString(op.slotId)
                h.writeString(op.callbackName)
                h.writeString(op.slotOwnerScope.name)
                h.writeStringList(op.capturedVars)
                h.writeStringList(op.retainedBufferVars)
                h.writeBool(op.previousReleaseProven)
            }
            is EffectOp.DeregisterCallback -> { h.writeByte(11); h.writeString(op.slotId) }
            is EffectOp.AcquireSlot -> { h.writeByte(12); h.writeString(op.handleId); h.writeString(op.poolId); h.writeInt(op.maxLive) }
            is EffectOp.ReleaseSlot -> { h.writeByte(13); h.writeString(op.handleId) }
            is EffectOp.Call -> {
                h.writeByte(14)
                h.writeString(op.calleeId)
                h.writeStringList(op.argVars)
                h.writeNullableString(op.destVar)
                h.writeNullableString(op.contextTag)
            }
            is EffectOp.OpaqueCall -> { h.writeByte(15); h.writeString(op.targetDescription); h.writeStringList(op.argVars) }
            is EffectOp.NativeCall -> {
                h.writeByte(16)
                h.writeString(op.bindingId)
                h.writeStringList(op.argVars)
                h.writeNullableString(op.destVar)
                h.writeBool(op.hasCompletionProof)
            }
        }
    }

    private fun encodeEffectTerminator(h: CanonicalHashBuilder, t: EffectTerminator) {
        h.writeSpan(t.span)
        when (t) {
            is EffectTerminator.Goto -> { h.writeByte(1); h.writeInt(t.targetBlockId) }
            is EffectTerminator.Branch -> { h.writeByte(2); h.writeInt(t.trueBlockId); h.writeInt(t.falseBlockId) }
            is EffectTerminator.Return -> { h.writeByte(3); h.writeNullableString(t.valueVar) }
            is EffectTerminator.FaultExit -> { h.writeByte(4); h.writeString(t.reason) }
            is EffectTerminator.CancelExit -> { h.writeByte(5); h.writeString(t.reason) }
            is EffectTerminator.Switch -> {
                h.writeByte(6)
                h.writeInt(t.targetBlockIds.size)
                for (tid in t.targetBlockIds) h.writeInt(tid)
            }
        }
    }

    internal fun analyzeEffectLoops(fn: EffectFunction): CfgLoopAnalysis {
        if (fn.blocks.isEmpty()) {
            return CfgLoopAnalysis(emptySet(), emptySet(), emptySet(), emptyMap())
        }
        val blockIds = fn.blocks.map { it.id }
        val succs = LinkedHashMap<Int, List<Int>>()
        for (b in fn.blocks) {
            succs[b.id] = when (val t = b.terminator) {
                is EffectTerminator.Goto -> listOf(t.targetBlockId)
                is EffectTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                is EffectTerminator.Switch -> t.targetBlockIds
                else -> emptyList()
            }
        }
        return CfgLoopDetector.analyze(blockIds.first(), blockIds, succs)
    }

    /**
     * C2: Monotone CFG forward union fixed-point function summary computation.
     * Never overwrites/erases aliases across branches (`if/else`), propagates `RETAIN`/`PINNED_DMA`
     * param modes AND `FieldStore` into global or parameter fields, AND propagates active callback slots!
     */
    private fun summarizeFunctionMonotone(
        fn: EffectFunction,
        loopInfo: CfgLoopAnalysis,
        summaries: Map<String, EffectSummaryExt>,
        contracts: Map<String, StorageBindingContract>,
        contextCount: Int,
        budgets: StorageBudgetConfig,
    ): Pair<EffectSummaryExt, Boolean> {
        val reachableBlocks = fn.blocks.filter { it.id in loopInfo.reachableIds }
        if (reachableBlocks.isEmpty()) {
            return EffectSummaryExt(
                summary = FunctionStorageSummary(
                    functionId = fn.id,
                    kotlinName = fn.name,
                    contextCount = contextCount.coerceAtMost(budgets.maxContextsPerFunction),
                    returnAliasOrigins = emptySet(),
                    retainedParamIndices = emptySet(),
                    writtenLocations = emptySet(),
                    capturedCells = emptySet(),
                    allocationSiteIds = emptyList(),
                    callbackMultiplicity = emptyMap(),
                    acquiredResources = emptySet(),
                    releasedResources = emptySet(),
                    ownFrameBytes = 0L,
                    peakScratchBytes = 0L,
                    transitiveFrameBytes = 0L,
                    outputMaxBytes = fn.callerResultSlotBytes,
                    hasFailureEdges = false,
                    usesCallerResultSlot = fn.callerResultSlotBytes != null,
                ),
                activeCallbackSlotsOnExit = emptyMap(),
                deregisteredCallbackSlots = emptySet(),
            ) to true
        }

        val entryId = reachableBlocks.first().id
        val initPts = LinkedHashMap<String, Set<String>>()
        fn.paramNames.forEachIndexed { idx, p -> initPts[p] = setOf("param:$idx") }

        val inPts = LinkedHashMap<Int, LinkedHashMap<String, LinkedHashSet<String>>>()
        val inCb = LinkedHashMap<Int, Map<String, Set<Pair<String, SourceSpan>>>>()
        val inMustCleared = LinkedHashMap<Int, Set<String>>()
        val outMustCleared = LinkedHashMap<Int, Set<String>>()
        val inMayRegBeforeClear = LinkedHashMap<Int, Map<String, Set<Pair<String, SourceSpan>>>>()
        val outMayRegBeforeClear = LinkedHashMap<Int, Map<String, Set<Pair<String, SourceSpan>>>>()
        inPts[entryId] = LinkedHashMap<String, LinkedHashSet<String>>().also { m ->
            for ((k, v) in initPts) m[k] = LinkedHashSet(v)
        }
        inCb[entryId] = emptyMap()
        inMustCleared[entryId] = emptySet()
        inMayRegBeforeClear[entryId] = emptyMap()

        fun joinStringMapInto(
            target: LinkedHashMap<String, LinkedHashSet<String>>,
            src: Map<String, Set<String>>,
        ): Boolean {
            var modified = false
            for ((k, v) in src) {
                if (v.isEmpty()) continue
                val existing = target[k]
                if (existing == null) {
                    target[k] = LinkedHashSet(v)
                    modified = true
                } else if (existing.addAll(v)) {
                    modified = true
                }
            }
            return modified
        }

        fun joinCbMap(
            a: Map<String, Set<Pair<String, SourceSpan>>>?,
            b: Map<String, Set<Pair<String, SourceSpan>>>,
        ): Map<String, Set<Pair<String, SourceSpan>>> {
            if (a == null) return b
            if (b.isEmpty()) return a
            val res = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
            for ((k, v) in a) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b) res.getOrPut(k) { LinkedHashSet() }.addAll(v)
            return res
        }

        fun meetMustSet(a: Set<String>?, b: Set<String>): Set<String> =
            if (a == null) b else if (a.isEmpty() || b.isEmpty()) emptySet() else (a intersect b)

        var changed = true
        var iter = 0
        while (changed && iter < budgets.maxFixpointIterations) {
            changed = false
            iter++
            for (blk in reachableBlocks) {
                val curPts = inPts[blk.id] ?: continue
                val curCb = inCb[blk.id].orEmpty()
                val pts = LinkedHashMap<String, Set<String>>(curPts.size * 2)
                for ((k, v) in curPts) {
                    if (v.isNotEmpty()) pts[k] = v
                }
                val cb = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
                for ((k, v) in curCb) cb[k] = v.toMutableSet()
                val mustCleared = LinkedHashSet<String>(inMustCleared[blk.id].orEmpty())
                val mayRegBefore = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
                for ((k, v) in inMayRegBeforeClear[blk.id].orEmpty()) mayRegBefore[k] = v.toMutableSet()

                for (op in blk.ops) {
                    when (op) {
                        is EffectOp.Alloc -> pts[op.destVar] = setOf(op.siteId)
                        is EffectOp.Alias -> {
                            val srcPts = pts[op.sourceVar]
                            if (srcPts.isNullOrEmpty()) pts.remove(op.destVar) else pts[op.destVar] = srcPts
                        }
                        is EffectOp.LoadGlobal -> pts[op.destVar] = setOf("global:${op.globalId}")
                        is EffectOp.CreateCapturedCell -> pts[op.destVar] = setOf("cell:${op.cellId}")
                        is EffectOp.RegisterCallback -> {
                            if (op.slotId !in mustCleared && !op.previousReleaseProven) {
                                mayRegBefore.getOrPut(op.slotId) { LinkedHashSet() }.add(op.callbackName to op.span)
                            }
                            if (op.previousReleaseProven) {
                                cb[op.slotId] = linkedSetOf(op.callbackName to op.span)
                            } else {
                                cb.getOrPut(op.slotId) { LinkedHashSet() }.add(op.callbackName to op.span)
                            }
                            mustCleared.remove(op.slotId)
                        }
                        is EffectOp.DeregisterCallback -> {
                            cb.remove(op.slotId)
                            mustCleared.add(op.slotId)
                        }
                        is EffectOp.Call -> {
                            val cExt = summaries[op.calleeId]
                            if (cExt != null) {
                                if (op.destVar != null) {
                                    val destSet = LinkedHashSet<String>()
                                    for (ra in cExt.summary.returnAliasOrigins) {
                                        if (ra.startsWith("param:")) {
                                            val idx = ra.removePrefix("param:").toInt()
                                            op.argVars.getOrNull(idx)?.let { destSet.addAll(pts[it].orEmpty()) }
                                        } else {
                                            destSet += ra
                                        }
                                    }
                                    if (destSet.isEmpty()) pts.remove(op.destVar) else pts[op.destVar] = destSet
                                }
                                for ((slot, entries) in cExt.mayRegisterBeforeMustClear) {
                                    if (slot !in mustCleared) {
                                        mayRegBefore.getOrPut(slot) { LinkedHashSet() }.addAll(entries)
                                    }
                                }
                                for (dSlot in cExt.mustClearBeforeExit) {
                                    cb.remove(dSlot)
                                    mustCleared.add(dSlot)
                                }
                                for ((slot, entries) in cExt.activeCallbackSlotsOnExit) {
                                    cb.getOrPut(slot) { LinkedHashSet() }.addAll(entries)
                                    mustCleared.remove(slot)
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                val nextCb: Map<String, Set<Pair<String, SourceSpan>>> = if (cb.isEmpty()) emptyMap() else cb.mapValues { it.value.toSet() }
                val nextMustCleared = if (mustCleared.isEmpty()) emptySet() else mustCleared.toSet()
                val nextMayRegBefore: Map<String, Set<Pair<String, SourceSpan>>> = if (mayRegBefore.isEmpty()) emptyMap() else mayRegBefore.mapValues { it.value.toSet() }
                outMustCleared[blk.id] = nextMustCleared
                outMayRegBeforeClear[blk.id] = nextMayRegBefore
                val succs = when (val t = blk.terminator) {
                    is EffectTerminator.Goto -> listOf(t.targetBlockId)
                    is EffectTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                    is EffectTerminator.Switch -> t.targetBlockIds
                    else -> emptyList()
                }
                for (s in succs) {
                    if (s !in loopInfo.reachableIds) continue
                    val targetPts = inPts[s]
                    val ptsChanged = if (targetPts == null) {
                        val m = LinkedHashMap<String, LinkedHashSet<String>>(pts.size * 2)
                        for ((k, v) in pts) {
                            if (v.isNotEmpty()) m[k] = LinkedHashSet(v)
                        }
                        inPts[s] = m
                        true
                    } else {
                        joinStringMapInto(targetPts, pts)
                    }
                    val mCb = joinCbMap(inCb[s], nextCb)
                    val mMust = meetMustSet(inMustCleared[s], nextMustCleared)
                    val mMayReg = joinCbMap(inMayRegBeforeClear[s], nextMayRegBefore)
                    if (ptsChanged || mCb != inCb[s] || mMust != inMustCleared[s] || mMayReg != inMayRegBeforeClear[s]) {
                        inCb[s] = mCb
                        inMustCleared[s] = mMust
                        inMayRegBeforeClear[s] = mMayReg
                        changed = true
                    }
                }
            }
        }
        val converged = !changed

        // Collect converged summary facts monotonically across all reachable blocks
        val returnAliases = LinkedHashSet<String>()
        val retainedParams = LinkedHashSet<Int>()
        val written = LinkedHashSet<String>()
        val captures = LinkedHashSet<String>()
        val allocSites = LinkedHashSet<String>()
        val cbMult = LinkedHashMap<String, Int>()
        val acquired = LinkedHashSet<String>()
        val released = LinkedHashSet<String>()
        val exitCb = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
        val deregSlots = LinkedHashSet<String>()
        val totalMayRegBeforeClear = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
        var exitMustCleared: Set<String>? = null
        var hasFailure = false

        for (blk in reachableBlocks) {
            val pts = LinkedHashMap<String, Set<String>>(inPts[blk.id].orEmpty())
            val cb = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
            for ((k, v) in inCb[blk.id].orEmpty()) cb[k] = v.toMutableSet()
            for ((k, v) in outMayRegBeforeClear[blk.id].orEmpty()) {
                totalMayRegBeforeClear.getOrPut(k) { LinkedHashSet() }.addAll(v)
            }

            for (op in blk.ops) {
                when (op) {
                    is EffectOp.Alloc -> {
                        allocSites += op.siteId
                        pts[op.destVar] = setOf(op.siteId)
                    }
                    is EffectOp.Alias -> pts[op.destVar] = pts[op.sourceVar].orEmpty()
                    is EffectOp.Write -> written.addAll(pts[op.targetVar].orEmpty())
                    is EffectOp.FieldStore -> {
                        written += "field:${op.ownerVar}.${op.fieldName}"
                        // C2: Propagate FieldStore parameter retention into global or another parameter's field!
                        val ownerOrigins = pts[op.ownerVar].orEmpty()
                        val ownerEscapesOrIsParam = ownerOrigins.any { it.startsWith("global:") || it.startsWith("param:") }
                        if (ownerEscapesOrIsParam) {
                            for (loc in pts[op.valueVar].orEmpty()) {
                                if (loc.startsWith("param:")) {
                                    retainedParams += loc.removePrefix("param:").toInt()
                                }
                            }
                        }
                    }
                    is EffectOp.StoreGlobal -> {
                        written += "global:${op.globalId}"
                        for (loc in pts[op.valueVar].orEmpty()) {
                            if (loc.startsWith("param:")) {
                                retainedParams += loc.removePrefix("param:").toInt()
                            }
                        }
                    }
                    is EffectOp.LoadGlobal -> pts[op.destVar] = setOf("global:${op.globalId}")
                    is EffectOp.CreateCapturedCell -> {
                        captures += op.cellId
                        pts[op.destVar] = setOf("cell:${op.cellId}")
                    }
                    is EffectOp.InvokeSyncClosure -> {
                        if (op.mutatesCaptures) {
                            for (cv in op.capturedVars) written.addAll(pts[cv].orEmpty())
                        }
                    }
                    is EffectOp.RegisterCallback -> {
                        cbMult[op.slotId] = (cbMult[op.slotId] ?: 0) + 1
                        cb.getOrPut(op.slotId) { LinkedHashSet() }.add(op.callbackName to op.span)
                        for (v in op.capturedVars + op.retainedBufferVars) {
                            for (loc in pts[v].orEmpty()) {
                                if (loc.startsWith("param:")) {
                                    retainedParams += loc.removePrefix("param:").toInt()
                                }
                            }
                        }
                    }
                    is EffectOp.DeregisterCallback -> {
                        deregSlots += op.slotId
                        cb.remove(op.slotId)
                    }
                    is EffectOp.AcquireSlot -> acquired += op.handleId
                    is EffectOp.ReleaseSlot -> released += op.handleId
                    is EffectOp.Call -> {
                        val cExt = summaries[op.calleeId]
                        if (cExt != null) {
                            val cSum = cExt.summary
                            for (rp in cSum.retainedParamIndices) {
                                val av = op.argVars.getOrNull(rp) ?: continue
                                for (loc in pts[av].orEmpty()) {
                                    if (loc.startsWith("param:")) retainedParams += loc.removePrefix("param:").toInt()
                                }
                            }
                            for ((slot, cnt) in cSum.callbackMultiplicity) {
                                cbMult[slot] = (cbMult[slot] ?: 0) + cnt
                            }
                            for (dSlot in cExt.mustClearBeforeExit) {
                                deregSlots += dSlot
                                cb.remove(dSlot)
                            }
                            for ((slot, entries) in cExt.activeCallbackSlotsOnExit) {
                                cb.getOrPut(slot) { LinkedHashSet() }.addAll(entries)
                            }
                            if (op.destVar != null) {
                                val destSet = LinkedHashSet<String>()
                                for (ra in cSum.returnAliasOrigins) {
                                    if (ra.startsWith("param:")) {
                                        val idx = ra.removePrefix("param:").toInt()
                                        op.argVars.getOrNull(idx)?.let { destSet.addAll(pts[it].orEmpty()) }
                                    } else {
                                        destSet += ra
                                    }
                                }
                                pts[op.destVar] = destSet
                            }
                            if (cSum.hasFailureEdges) hasFailure = true
                        }
                    }
                    is EffectOp.NativeCall -> {
                        val c = contracts[op.bindingId]
                        if (c != null) {
                            if (c.mayFault) hasFailure = true
                            // C2: Check BOTH retainedParamIndices AND paramModes in {RETAIN, PINNED_DMA}!
                            for (i in op.argVars.indices) {
                                val mode = c.paramModes.getOrNull(i) ?: ParamAccessMode.READ
                                val retains = i in c.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA
                                if (retains) {
                                    val av = op.argVars[i]
                                    for (loc in pts[av].orEmpty()) {
                                        if (loc.startsWith("param:")) retainedParams += loc.removePrefix("param:").toInt()
                                    }
                                }
                            }
                        }
                    }
                    is EffectOp.Read, is EffectOp.OpaqueCall -> Unit
                }
            }
            when (val t = blk.terminator) {
                is EffectTerminator.Return -> {
                    if (t.valueVar != null) returnAliases.addAll(pts[t.valueVar].orEmpty())
                    for ((slot, entries) in cb) exitCb.getOrPut(slot) { LinkedHashSet() }.addAll(entries)
                    val blkMustCleared = outMustCleared[blk.id].orEmpty() - cb.keys
                    exitMustCleared = if (exitMustCleared == null) blkMustCleared else (exitMustCleared intersect blkMustCleared)
                }
                is EffectTerminator.FaultExit, is EffectTerminator.CancelExit -> hasFailure = true
                is EffectTerminator.Goto, is EffectTerminator.Branch, is EffectTerminator.Switch -> Unit
            }
        }

        val finalMustCleared = (exitMustCleared ?: emptySet()) - exitCb.keys
        val result = EffectSummaryExt(
            summary = FunctionStorageSummary(
                functionId = fn.id,
                kotlinName = fn.name,
                contextCount = contextCount.coerceAtMost(budgets.maxContextsPerFunction),
                returnAliasOrigins = returnAliases,
                retainedParamIndices = retainedParams,
                writtenLocations = written,
                capturedCells = captures,
                allocationSiteIds = allocSites.toList(),
                callbackMultiplicity = cbMult,
                acquiredResources = acquired,
                releasedResources = released,
                ownFrameBytes = 0L,
                peakScratchBytes = 0L,
                transitiveFrameBytes = 0L,
                outputMaxBytes = fn.callerResultSlotBytes,
                hasFailureEdges = hasFailure,
                usesCallerResultSlot = fn.callerResultSlotBytes != null,
            ),
            activeCallbackSlotsOnExit = exitCb.mapValues { it.value.toSet() },
            deregisteredCallbackSlots = finalMustCleared,
            mayRegisterBeforeMustClear = totalMayRegBeforeClear.mapValues { it.value.toSet() },
            mustClearBeforeExit = finalMustCleared,
        )
        return result to converged
    }

    private fun verifyFunctionEffects(
        fn: EffectFunction,
        loopInfo: CfgLoopAnalysis,
        callPath: List<String>,
        fnById: Map<String, EffectFunction>,
        globalById: Map<String, EffectGlobal>,
        summariesExt: Map<String, EffectSummaryExt>,
        contracts: Map<String, StorageBindingContract>,
        budgets: StorageBudgetConfig,
        originsBySiteId: MutableMap<String, AllocationOrigin>,
        allocScopeBySiteId: MutableMap<String, AbstractLoc.AllocSite>,
        aliasedMutableSites: MutableMap<String, MutableSet<String>>,
        referenceEdges: MutableMap<String, MutableSet<Pair<String, SourceSpan>>>,
        siteOriginDesc: MutableMap<String, String>,
        siteLivePoints: MutableMap<String, Set<Int>>,
        siteLiveRanges: MutableMap<String, Pair<Int, Int>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val reachableBlocks = fn.blocks.filter { it.id in loopInfo.reachableIds }
        if (reachableBlocks.isEmpty()) return
        val blockById = reachableBlocks.associateBy { it.id }

        // Linear program points for reachable blocks
        val pointOf = HashMap<Pair<Int, Int>, Int>()
        var nextPoint = 0
        for (blk in reachableBlocks) {
            for (idx in blk.ops.indices) {
                pointOf[blk.id to idx] = nextPoint++
            }
            pointOf[blk.id to blk.ops.size] = nextPoint++
        }

        // 1. Validate every allocation site & tag innermost loop SCC owner group (H2)
        val allocOpsByLoc = mutableListOf<Triple<Int, Int, EffectOp.Alloc>>()
        for (blk in reachableBlocks) {
            val inLoop = blk.id in loopInfo.loopBlocks
            val loopGroup = loopInfo.loopGroupByBlock[blk.id]
            for ((opIdx, op) in blk.ops.withIndex()) {
                when (op) {
                    is EffectOp.Alloc -> {
                        allocOpsByLoc += Triple(blk.id, opIdx, op)
                        val pt = pointOf.getValue(blk.id to opIdx)
                        val existingRange = siteLiveRanges[op.siteId]
                        siteLiveRanges[op.siteId] = if (existingRange == null) pt to pt else minOf(existingRange.first, pt) to maxOf(existingRange.second, pt)

                        if (op.elementCount == null || op.elementCount < 0L) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.UNBOUNDED_ALLOCATION,
                                span = op.span,
                                summary = "Unbounded element count for allocation '${op.siteId}'",
                                originDetail = "${op.destVar} has no static upper bound on element count at ${op.span.file}:${op.span.line}",
                                callPath = callPath,
                                remediationHint = "Use a fixed compile-time capacity bound.",
                                siteId = op.siteId,
                            )
                            continue
                        }
                        if (op.hasVariablePayload && op.elementPayloadMaxBytes == null) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.NESTED_UNBOUNDED_PAYLOAD,
                                span = op.span,
                                summary = "Bounded container '${op.siteId}' (${op.elementCount} elements) holds variable-size elements with no per-element byte bound",
                                originDetail = "${op.destVar} allocates ${op.elementCount} variable-payload element(s) at ${op.span.file}:${op.span.line} with unbounded transitive payload bytes",
                                callPath = callPath,
                                remediationHint = "Specify an explicit per-element maximum byte length (e.g., bounded String/ByteArray capacity) so transitive payload bytes are finite.",
                                siteId = op.siteId,
                            )
                            continue
                        }
                        try {
                            val elemPayload = op.elementPayloadMaxBytes ?: 0L
                            val rawElem = StorageMath.checkedAdd(op.elementHeaderBytes, elemPayload, op.span, "element size '${op.siteId}'")
                            val alignedElem = if (rawElem == 0L) 0L else StorageMath.checkedAlignUp(rawElem, op.alignmentBytes, op.span, "element alignment '${op.siteId}'")
                            val backingBytes = StorageMath.checkedMul(op.elementCount, alignedElem, op.span, "backing buffer '${op.siteId}'")
                            val transitivePayload = StorageMath.checkedMul(op.elementCount, elemPayload, op.span, "transitive payload '${op.siteId}'")
                            var total = StorageMath.checkedAdd(op.headerBytes, backingBytes, op.span, "container header + backing '${op.siteId}'")
                            total = StorageMath.checkedAdd(total, op.capturedCellBytes, op.span, "captured cell bytes '${op.siteId}'")
                            total = StorageMath.checkedAdd(total, op.transientCopyBytes, op.span, "transient copy bytes '${op.siteId}'")
                            total = StorageMath.checkedAlignUp(total, op.alignmentBytes, op.span, "total alignment '${op.siteId}'")

                            val effectiveScope = if (inLoop && op.scope == StorageScopeKind.LOCAL_FRAME) {
                                StorageScopeKind.ITERATION_SCRATCH
                            } else {
                                op.scope
                            }

                            // H2: Innermost loop SCC tag distinguishes inner-loop vs outer-loop vs frame scopes!
                            val ownerGroup = op.commonOwnerGroup ?: when (effectiveScope) {
                                StorageScopeKind.ITERATION_SCRATCH -> "loop:${fn.id}:${loopGroup ?: "blk_${blk.id}"}"
                                StorageScopeKind.LOCAL_FRAME -> "frame:${fn.id}"
                                StorageScopeKind.STATIC_STARTUP -> "<static>"
                                StorageScopeKind.ENCLOSED_OBJECT -> "enclosed:${fn.id}:${op.siteId}"
                                StorageScopeKind.CALLER_SLOT -> "caller:${fn.id}"
                            }

                            val origin = AllocationOrigin(
                                siteId = op.siteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = opIdx,
                                span = op.span,
                                scope = effectiveScope,
                                elementCount = op.elementCount,
                                elementSizeBytes = alignedElem,
                                headerBytes = op.headerBytes,
                                transitivePayloadBytes = transitivePayload,
                                alignmentBytes = op.alignmentBytes,
                                totalBytes = total,
                                zeroInitializedOnReuse = op.zeroInitializedOnReuse || effectiveScope == StorageScopeKind.ITERATION_SCRATCH,
                                inFunctionFrame = op.inFunctionFrame,
                                description = op.description.ifEmpty { "${op.destVar} (${op.elementCount} x ${alignedElem}B)" },
                            )
                            originsBySiteId[op.siteId] = origin
                            allocScopeBySiteId[op.siteId] = AbstractLoc.AllocSite(
                                siteId = op.siteId,
                                ownerFunctionId = fn.id,
                                scope = effectiveScope,
                                mutable = op.mutable,
                                span = op.span,
                                commonOwnerGroup = ownerGroup,
                            )
                            siteOriginDesc[op.siteId] = "${op.destVar} comes from ${origin.description} at ${op.span.file}:${op.span.line}"
                        } catch (ex: StorageOverflowException) {
                            diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = op.siteId)
                        }
                    }
                    is EffectOp.CreateCapturedCell -> {
                        val cellSiteId = "cell:${op.cellId}"
                        try {
                            val total = StorageMath.checkedAlignUp(op.sizeBytes, budgets.pointerAlignmentBytes, op.span, "captured cell '${op.cellId}'")
                            val origin = AllocationOrigin(
                                siteId = cellSiteId,
                                functionId = fn.id,
                                blockId = blk.id,
                                stmtIndex = opIdx,
                                span = op.span,
                                scope = op.scope,
                                elementCount = 1L,
                                elementSizeBytes = op.sizeBytes,
                                headerBytes = 0L,
                                transitivePayloadBytes = 0L,
                                alignmentBytes = budgets.pointerAlignmentBytes,
                                totalBytes = total,
                                inFunctionFrame = op.scope != StorageScopeKind.STATIC_STARTUP,
                                description = "shared captured cell '${op.cellId}'",
                            )
                            originsBySiteId[cellSiteId] = origin
                            allocScopeBySiteId[cellSiteId] = AbstractLoc.AllocSite(
                                siteId = cellSiteId,
                                ownerFunctionId = fn.id,
                                scope = op.scope,
                                mutable = op.mutable,
                                span = op.span,
                                commonOwnerGroup = if (op.scope == StorageScopeKind.STATIC_STARTUP) "<static>" else "frame:${fn.id}",
                            )
                            siteOriginDesc[cellSiteId] = "captured cell '${op.cellId}' at ${op.span.file}:${op.span.line}"
                        } catch (ex: StorageOverflowException) {
                            diagnostics += ex.diagnostic.copy(callPath = callPath, siteId = cellSiteId)
                        }
                    }
                    else -> Unit
                }
            }
        }

        // 2. Monotone forward dataflow (H2: set-valued activeCallbacks, mayHeld union + mustHeld intersection!)
        data class FlowState(
            val pts: Map<String, Set<AbstractLoc>>,
            val activeCallbacks: Map<String, Set<Pair<String, SourceSpan>>>,
            val mayHeld: Map<String, Set<Pair<String, SourceSpan>>>,
            val mustHeld: Set<String>,
        )

        val initPts = LinkedHashMap<String, Set<AbstractLoc>>()
        fn.paramNames.forEachIndexed { idx, p ->
            initPts[p] = setOf(AbstractLoc.ParamSlot(fn.id, idx, p))
        }
        val entryState = FlowState(initPts, emptyMap(), emptyMap(), emptySet())

        val inState = LinkedHashMap<Int, FlowState>()
        val outState = LinkedHashMap<Int, FlowState>()
        val entryId = reachableBlocks.first().id
        inState[entryId] = entryState

        fun joinStates(a: FlowState?, b: FlowState): FlowState {
            if (a == null) return b
            val mergedPts = LinkedHashMap<String, MutableSet<AbstractLoc>>()
            for ((k, v) in a.pts) mergedPts.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b.pts) mergedPts.getOrPut(k) { LinkedHashSet() }.addAll(v)

            val mergedCb = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
            for ((k, v) in a.activeCallbacks) mergedCb.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b.activeCallbacks) mergedCb.getOrPut(k) { LinkedHashSet() }.addAll(v)

            val mergedMay = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
            for ((k, v) in a.mayHeld) mergedMay.getOrPut(k) { LinkedHashSet() }.addAll(v)
            for ((k, v) in b.mayHeld) mergedMay.getOrPut(k) { LinkedHashSet() }.addAll(v)

            val mergedMust = a.mustHeld intersect b.mustHeld

            return FlowState(
                pts = mergedPts.mapValues { it.value.toSet() },
                activeCallbacks = mergedCb.mapValues { it.value.toSet() },
                mayHeld = mergedMay.mapValues { it.value.toSet() },
                mustHeld = mergedMust,
            )
        }

        val ptsBeforeOp = HashMap<Pair<Int, Int>, Map<String, Set<AbstractLoc>>>()

        fun stepBlock(blk: EffectBlock, start: FlowState, recordErrors: Boolean): FlowState {
            val pts = LinkedHashMap<String, MutableSet<AbstractLoc>>()
            for ((k, v) in start.pts) pts[k] = v.toMutableSet()
            val activeCb = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
            for ((k, v) in start.activeCallbacks) activeCb[k] = v.toMutableSet()
            val mayHeld = LinkedHashMap<String, MutableSet<Pair<String, SourceSpan>>>()
            for ((k, v) in start.mayHeld) mayHeld[k] = v.toMutableSet()
            val mustHeld = LinkedHashSet<String>(start.mustHeld)

            fun touchLive(locs: Set<AbstractLoc>, pt: Int) {
                for (loc in locs) {
                    if (loc is AbstractLoc.AllocSite) {
                        val cur = siteLiveRanges[loc.siteId]
                        siteLiveRanges[loc.siteId] = if (cur == null) pt to pt else minOf(cur.first, pt) to maxOf(cur.second, pt)
                    }
                }
            }

            for ((opIdx, op) in blk.ops.withIndex()) {
                val pt = pointOf.getValue(blk.id to opIdx)
                if (recordErrors) {
                    ptsBeforeOp[blk.id to opIdx] = pts.mapValues { it.value.toSet() }
                }
                when (op) {
                    is EffectOp.Alloc -> {
                        val siteLoc = allocScopeBySiteId[op.siteId]
                        if (siteLoc != null) {
                            pts[op.destVar] = linkedSetOf(siteLoc)
                            if (siteLoc.mutable) {
                                aliasedMutableSites.getOrPut(siteLoc.siteId) { LinkedHashSet() }.add(op.destVar)
                            }
                        }
                    }
                    is EffectOp.Alias -> {
                        val srcLocs = pts[op.sourceVar].orEmpty()
                        pts[op.destVar] = srcLocs.toMutableSet()
                        touchLive(srcLocs, pt)
                        for (loc in srcLocs) {
                            if (loc is AbstractLoc.AllocSite && loc.mutable) {
                                aliasedMutableSites.getOrPut(loc.siteId) { LinkedHashSet() }.add(op.destVar)
                            }
                        }
                    }
                    is EffectOp.Read -> touchLive(pts[op.targetVar].orEmpty(), pt)
                    is EffectOp.Write -> {
                        val locs = pts[op.targetVar].orEmpty()
                        touchLive(locs, pt)
                        for (loc in locs) {
                            if (loc is AbstractLoc.AllocSite && loc.mutable) {
                                aliasedMutableSites.getOrPut(loc.siteId) { LinkedHashSet() }.add(op.targetVar)
                            }
                        }
                    }
                    is EffectOp.LoadGlobal -> {
                        if (recordErrors && op.globalId !in globalById) {
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                span = op.span,
                                summary = "Load from undeclared global '${op.globalId}'",
                                callPath = callPath,
                                remediationHint = "Declare static global '${op.globalId}' in the module globals list.",
                            )
                        }
                        val gLoc = allocScopeBySiteId["global:${op.globalId}"] ?: AbstractLoc.StaticGlobal(op.globalId)
                        pts[op.destVar] = linkedSetOf(gLoc)
                    }
                    is EffectOp.CreateCapturedCell -> {
                        val cellLoc = allocScopeBySiteId["cell:${op.cellId}"]
                        if (cellLoc != null) pts[op.destVar] = linkedSetOf(cellLoc)
                    }
                    is EffectOp.FieldStore -> {
                        val ownerLocs = pts[op.ownerVar].orEmpty()
                        val valueLocs = pts[op.valueVar].orEmpty()
                        touchLive(ownerLocs, pt)
                        touchLive(valueLocs, pt)
                        for (oLoc in ownerLocs) {
                            val oSiteId = when (oLoc) {
                                is AbstractLoc.AllocSite -> oLoc.siteId
                                is AbstractLoc.StaticGlobal -> "global:${oLoc.globalId}"
                                is AbstractLoc.ParamSlot -> oLoc.locId
                                else -> continue
                            }
                            for (vLoc in valueLocs) {
                                if (vLoc is AbstractLoc.AllocSite) {
                                    referenceEdges.getOrPut(oSiteId) { LinkedHashSet() }.add(vLoc.siteId to op.span)
                                    // H2: Check lifetime containment EVEN within the same function (e.g. ITERATION_SCRATCH -> LOCAL_FRAME or ParamSlot)!
                                    if (recordErrors && isLongerLived(oLoc.scope, vLoc.scope)) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                            span = op.span,
                                            summary = "${op.ownerVar}.${op.fieldName} = ${op.valueVar}",
                                            originDetail = siteOriginDesc[vLoc.siteId] ?: "${op.valueVar} comes from ${vLoc.siteId}",
                                            retentionDetail = "${op.ownerVar}.${op.fieldName} (${oLoc.scope}) outlives ${vLoc.scope} storage",
                                            callPath = callPath,
                                            remediationHint = "Use a bounded array with an explicit full case, or consume the value before its scope exits.",
                                            siteId = vLoc.siteId,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is EffectOp.StoreGlobal -> {
                        val valueLocs = pts[op.valueVar].orEmpty()
                        touchLive(valueLocs, pt)
                        if (recordErrors) {
                            if (op.globalId !in globalById) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.OPAQUE_OR_UNRESOLVED_CALL,
                                    span = op.span,
                                    summary = "Store to undeclared global '${op.globalId}'",
                                    callPath = callPath,
                                    remediationHint = "Declare static global '${op.globalId}' in the module globals list.",
                                )
                            }
                            for (vLoc in valueLocs) {
                                if (vLoc.scope == StorageScopeKind.LOCAL_FRAME || vLoc.scope == StorageScopeKind.ITERATION_SCRATCH) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = op.span,
                                        summary = "${op.globalId} = ${op.valueVar}",
                                        originDetail = siteOriginDesc[vLoc.locId] ?: "${op.valueVar} comes from ${vLoc.locId}",
                                        retentionDetail = "${op.globalId} survives the next iteration through static global '${op.globalId}'",
                                        callPath = callPath,
                                        remediationHint = "Use a bounded static buffer with explicit capacity checks, or consume '${op.valueVar}' before the scope exits.",
                                        siteId = vLoc.locId,
                                    )
                                }
                            }
                        }
                    }
                    is EffectOp.InvokeSyncClosure -> {
                        for (cv in op.capturedVars) touchLive(pts[cv].orEmpty(), pt)
                    }
                    is EffectOp.RegisterCallback -> {
                        val allRetained = op.capturedVars + op.retainedBufferVars
                        for (v in allRetained) touchLive(pts[v].orEmpty(), pt)
                        if (recordErrors) {
                            val prevSet = activeCb[op.slotId].orEmpty()
                            if (prevSet.isNotEmpty() && !op.previousReleaseProven) {
                                val prev = prevSet.first()
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
                                    span = op.span,
                                    summary = "Overwritten callback registration on '${op.slotId}' without release/deregistration proof",
                                    originDetail = "previous callback '${prev.first}' registered at ${prev.second.file}:${prev.second.line} still retains captured buffer/state",
                                    retentionDetail = "registering '${op.callbackName}' overwrites '${op.slotId}' without a proven release or deregistration path",
                                    callPath = callPath,
                                    remediationHint = "Explicitly deregister and release the prior callback registration before registering a replacement.",
                                )
                            }
                            for (v in allRetained) {
                                for (loc in pts[v].orEmpty()) {
                                    if (isLongerLived(op.slotOwnerScope, loc.scope)) {
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                            span = op.span,
                                            summary = "Callback '${op.callbackName}' registered on '${op.slotId}' captures shorter-lived reference '$v'",
                                            originDetail = siteOriginDesc[loc.locId] ?: "$v originates from ${loc.locId} (${loc.scope})",
                                            retentionDetail = "callback slot '${op.slotId}' (${op.slotOwnerScope}) outlives ${loc.scope}",
                                            callPath = callPath,
                                            remediationHint = "Store callback-captured state in a proven bounded owner whose lifetime encloses '${op.slotId}'.",
                                            siteId = loc.locId,
                                        )
                                    }
                                }
                            }
                        }
                        if (op.previousReleaseProven) {
                            activeCb[op.slotId] = linkedSetOf(op.callbackName to op.span)
                        } else {
                            activeCb.getOrPut(op.slotId) { LinkedHashSet() }.add(op.callbackName to op.span)
                        }
                    }
                    is EffectOp.DeregisterCallback -> {
                        activeCb.remove(op.slotId)
                    }
                    is EffectOp.AcquireSlot -> {
                        if (recordErrors) {
                            val prevSet = mayHeld[op.handleId].orEmpty()
                            if (prevSet.isNotEmpty()) {
                                val prev = prevSet.first()
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
                                    span = op.span,
                                    summary = "Replaceable slot '${op.handleId}' re-acquired without releasing prior hold",
                                    originDetail = "slot '${op.handleId}' from pool '${prev.first}' acquired at ${prev.second.file}:${prev.second.line} was not released before re-entry",
                                    callPath = callPath,
                                    remediationHint = "Release slot '${op.handleId}' on all loop/control paths before re-acquiring.",
                                )
                            }
                            val liveInPool = mayHeld.values.count { entries -> entries.any { it.first == op.poolId } } + 1
                            if (liveInPool > op.maxLive) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.STORAGE_CAPACITY_EXCEEDED,
                                    span = op.span,
                                    summary = "Pool '${op.poolId}' live slot count ($liveInPool) exceeds maxLive (${op.maxLive})",
                                    callPath = callPath,
                                    remediationHint = "Release an existing slot or increase the bounded pool capacity.",
                                )
                            }
                        }
                        mayHeld.getOrPut(op.handleId) { LinkedHashSet() }.add(op.poolId to op.span)
                        mustHeld += op.handleId
                    }
                    is EffectOp.ReleaseSlot -> {
                        // H2: Check `mustHeld` (intersection!) so conditional double-release or release-of-possibly-unheld slot fails closed!
                        if (recordErrors && op.handleId !in mustHeld) {
                            val detail = if (op.handleId in mayHeld) {
                                "slot '${op.handleId}' is only held on some incoming control-flow paths (possible double-release or unheld release)"
                            } else {
                                "slot '${op.handleId}' is not held at this release point"
                            }
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
                                span = op.span,
                                summary = "Double release or release of unheld slot '${op.handleId}'",
                                originDetail = detail,
                                callPath = callPath,
                                remediationHint = "Ensure each acquired slot handle is definitely held on all incoming paths and released exactly once.",
                            )
                        }
                        mayHeld.remove(op.handleId)
                        mustHeld.remove(op.handleId)
                    }
                    is EffectOp.Call -> {
                        for (av in op.argVars) touchLive(pts[av].orEmpty(), pt)
                        val calleeExt = summariesExt[op.calleeId]
                        if (calleeExt != null) {
                            val calleeSum = calleeExt.summary
                            if (recordErrors) {
                                for (rp in calleeSum.retainedParamIndices) {
                                    val av = op.argVars.getOrNull(rp) ?: continue
                                    for (loc in pts[av].orEmpty()) {
                                        if (loc.scope == StorageScopeKind.LOCAL_FRAME || loc.scope == StorageScopeKind.ITERATION_SCRATCH) {
                                            diagnostics += StorageDiagnostic(
                                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                                span = op.span,
                                                summary = "${op.calleeId}($av)",
                                                originDetail = siteOriginDesc[loc.locId] ?: "$av comes from ${loc.locId}",
                                                retentionDetail = "$av is retained beyond its ${loc.scope} scope by '${op.calleeId}'",
                                                callPath = callPath + (fnById[op.calleeId]?.name ?: op.calleeId),
                                                remediationHint = "Use a bounded static buffer with an explicit full case, or consume '$av' before the scope exits.",
                                                siteId = loc.locId,
                                            )
                                        }
                                    }
                                }
                                // C5: Sound interprocedural overwritten callback check using mayRegisterBeforeMustClear!
                                for ((slotId, calleeEntries) in calleeExt.mayRegisterBeforeMustClear) {
                                    val alreadyActive = activeCb[slotId].orEmpty()
                                    if (alreadyActive.isNotEmpty()) {
                                        val prev = alreadyActive.first()
                                        val nextCb = calleeEntries.first()
                                        diagnostics += StorageDiagnostic(
                                            code = StorageDiagnosticCodes.OVERWRITTEN_CALLBACK_RETENTION,
                                            span = op.span,
                                            summary = "Call to '${op.calleeId}' may register callback on active slot '$slotId' before any guaranteed deregistration",
                                            originDetail = "previous callback '${prev.first}' at ${prev.second.file}:${prev.second.line} overwritten by '${nextCb.first}'",
                                            callPath = callPath + (fnById[op.calleeId]?.name ?: op.calleeId),
                                            remediationHint = "Deregister '$slotId' on all paths before calling '${op.calleeId}'.",
                                        )
                                    }
                                }
                            }
                            for (dSlot in calleeExt.mustClearBeforeExit) {
                                activeCb.remove(dSlot)
                            }
                            for ((slotId, calleeEntries) in calleeExt.activeCallbackSlotsOnExit) {
                                activeCb.getOrPut(slotId) { LinkedHashSet() }.addAll(calleeEntries)
                            }
                            if (op.destVar != null) {
                                val resSet = LinkedHashSet<AbstractLoc>()
                                for (ra in calleeSum.returnAliasOrigins) {
                                    if (ra.startsWith("param:")) {
                                        val idx = ra.removePrefix("param:").toInt()
                                        op.argVars.getOrNull(idx)?.let { resSet.addAll(pts[it].orEmpty()) }
                                    } else {
                                        allocScopeBySiteId[ra]?.let { resSet += it }
                                    }
                                }
                                pts[op.destVar] = resSet
                            }
                        }
                    }
                    is EffectOp.NativeCall -> {
                        for (av in op.argVars) touchLive(pts[av].orEmpty(), pt)
                        val contract = contracts[op.bindingId]
                        if (recordErrors && contract != null && contract.modeled && !contract.allocatesNativeHeap) {
                            if (contract.requiresCompletionProof && !op.hasCompletionProof) {
                                diagnostics += StorageDiagnostic(
                                    code = StorageDiagnosticCodes.ALIAS_OR_RETENTION_CONTRACT_VIOLATION,
                                    span = op.span,
                                    summary = "Native call '${op.bindingId}' requires completion/cancellation proof",
                                    originDetail = "contract '${contract.bindingId}' v${contract.contractVersion} sets requiresCompletionProof=true",
                                    callPath = callPath + op.bindingId,
                                    remediationHint = "Await completion or prove cancellation before the call's scope exits.",
                                )
                            }
                            for (i in op.argVars.indices) {
                                val mode = contract.paramModes.getOrNull(i) ?: ParamAccessMode.READ
                                val retained = i in contract.retainedParamIndices || mode == ParamAccessMode.RETAIN || mode == ParamAccessMode.PINNED_DMA
                                if (retained) {
                                    val av = op.argVars[i]
                                    for (loc in pts[av].orEmpty()) {
                                        if (mode == ParamAccessMode.PINNED_DMA && loc.scope != StorageScopeKind.STATIC_STARTUP && !op.hasCompletionProof) {
                                            diagnostics += StorageDiagnostic(
                                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                                span = op.span,
                                                summary = "DMA binding '${op.bindingId}' retains non-pinned ${loc.scope} buffer '$av'",
                                                originDetail = siteOriginDesc[loc.locId] ?: "$av comes from ${loc.locId}",
                                                retentionDetail = "device retains pointer after '${op.bindingId}' returns",
                                                callPath = callPath + op.bindingId,
                                                remediationHint = "Use pinned static storage with bounded pending operations and explicit completion/cancellation proof.",
                                                siteId = loc.locId,
                                            )
                                        } else if ((loc.scope == StorageScopeKind.LOCAL_FRAME || loc.scope == StorageScopeKind.ITERATION_SCRATCH) && !op.hasCompletionProof) {
                                            diagnostics += StorageDiagnostic(
                                                code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                                span = op.span,
                                                summary = "Native call '${op.bindingId}' retains ${loc.scope} argument '$av'",
                                                originDetail = siteOriginDesc[loc.locId] ?: "$av comes from ${loc.locId}",
                                                callPath = callPath + op.bindingId,
                                                remediationHint = "Provide pinned storage or prove synchronous completion before scope exit.",
                                                siteId = loc.locId,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    is EffectOp.OpaqueCall -> Unit
                }
            }

            if (recordErrors) {
                ptsBeforeOp[blk.id to blk.ops.size] = pts.mapValues { it.value.toSet() }
                when (val term = blk.terminator) {
                    is EffectTerminator.Return -> {
                        if (term.valueVar != null) {
                            val retLocs = pts[term.valueVar].orEmpty()
                            val endPt = pointOf.getValue(blk.id to blk.ops.size)
                            touchLive(retLocs, endPt)
                            for (loc in retLocs) {
                                if (loc is AbstractLoc.AllocSite &&
                                    (loc.scope == StorageScopeKind.LOCAL_FRAME || loc.scope == StorageScopeKind.ITERATION_SCRATCH)
                                ) {
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                                        span = term.span,
                                        summary = "return ${term.valueVar} escapes ${loc.scope} storage",
                                        originDetail = siteOriginDesc[loc.siteId] ?: "${term.valueVar} comes from ${loc.siteId}",
                                        retentionDetail = "returning a reference to ${fn.name}'s local frame without a caller-provided result slot would dangle",
                                        callPath = callPath,
                                        remediationHint = "Allocate in a caller-provided result slot (CALLER_SLOT) or consume within '${fn.name}'.",
                                        siteId = loc.siteId,
                                    )
                                }
                            }
                        }
                        for ((handleId, infos) in mayHeld) {
                            val info = infos.first()
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
                                span = term.span,
                                summary = "Replaceable slot '$handleId' (pool '${info.first}') is not released before normal return",
                                originDetail = "slot '$handleId' acquired at ${info.second.file}:${info.second.line}",
                                retentionDetail = "normal exit path in '${fn.name}' abandons slot '$handleId'",
                                callPath = callPath,
                                remediationHint = "Ensure slot '$handleId' is returned to pool '${info.first}' on every exit path.",
                            )
                        }
                    }
                    is EffectTerminator.FaultExit -> {
                        for ((handleId, infos) in mayHeld) {
                            val info = infos.first()
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
                                span = term.span,
                                summary = "Replaceable slot '$handleId' (pool '${info.first}') is leaked on failure path (${term.reason})",
                                originDetail = "slot '$handleId' acquired at ${info.second.file}:${info.second.line}",
                                retentionDetail = "failure edge '${term.reason}' in '${fn.name}' exits without releasing '$handleId'",
                                callPath = callPath,
                                remediationHint = "Release slot '$handleId' before taking failure path '${term.reason}'.",
                            )
                        }
                    }
                    is EffectTerminator.CancelExit -> {
                        for ((handleId, infos) in mayHeld) {
                            val info = infos.first()
                            diagnostics += StorageDiagnostic(
                                code = StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
                                span = term.span,
                                summary = "Replaceable slot '$handleId' (pool '${info.first}') is leaked on cancellation path (${term.reason})",
                                originDetail = "slot '$handleId' acquired at ${info.second.file}:${info.second.line}",
                                retentionDetail = "cancellation edge '${term.reason}' in '${fn.name}' exits without releasing '$handleId'",
                                callPath = callPath,
                                remediationHint = "Release slot '$handleId' on cancellation cleanup before exiting.",
                            )
                        }
                    }
                    is EffectTerminator.Goto -> {
                        if ((blk.id to term.targetBlockId) in loopInfo.loopBackEdges) {
                            for ((handleId, infos) in mayHeld) {
                                if (blk.ops.any { it is EffectOp.AcquireSlot && it.handleId == handleId }) {
                                    val info = infos.first()
                                    diagnostics += StorageDiagnostic(
                                        code = StorageDiagnosticCodes.FORGOTTEN_REPLACEABLE_SLOT,
                                        span = term.span,
                                        summary = "Replaceable slot '$handleId' (pool '${info.first}') crosses loop back-edge without release",
                                        originDetail = "slot '$handleId' acquired at ${info.second.file}:${info.second.line}",
                                        callPath = callPath,
                                        remediationHint = "Release slot '$handleId' before continuing to the next loop iteration.",
                                    )
                                }
                            }
                        }
                    }
                    is EffectTerminator.Branch, is EffectTerminator.Switch -> Unit
                }
            }

            return FlowState(
                pts = pts.mapValues { it.value.toSet() },
                activeCallbacks = activeCb.mapValues { it.value.toSet() },
                mayHeld = mayHeld.mapValues { it.value.toSet() },
                mustHeld = mustHeld.toSet(),
            )
        }

        // Fixed-point forward flow (monotone!)
        var changed = true
        var iter = 0
        val maxIters = budgets.maxFixpointIterations
        while (changed && iter < maxIters) {
            changed = false
            iter++
            for (blk in reachableBlocks) {
                val curIn = inState[blk.id] ?: continue
                val curOut = stepBlock(blk, curIn, recordErrors = false)
                if (curOut != outState[blk.id]) {
                    outState[blk.id] = curOut
                    changed = true
                }
                val succs = when (val t = blk.terminator) {
                    is EffectTerminator.Goto -> listOf(t.targetBlockId)
                    is EffectTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                    is EffectTerminator.Switch -> t.targetBlockIds
                    else -> emptyList()
                }
                for (s in succs) {
                    if (s !in blockById) continue
                    val prevIn = inState[s]
                    val joined = joinStates(prevIn, curOut)
                    if (joined != prevIn) {
                        inState[s] = joined
                        changed = true
                    }
                }
            }
        }
        if (changed) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                span = fn.span,
                summary = "Alias/effect dataflow in '${fn.name}' exceeded maxFixpointIterations ($maxIters)",
                callPath = callPath,
                remediationHint = "Simplify loop alias graph so fixed-point converges within analysis limits.",
            )
        }

        // Final diagnostic recording pass using converged input states
        for (blk in reachableBlocks) {
            val curIn = inState[blk.id] ?: continue
            stepBlock(blk, curIn, recordErrors = true)
        }

        // 3. H2: Backward liveness + loop back-edge survival checks for EffectOp.Alloc!
        val liveInBlk = LinkedHashMap<Int, Set<String>>()
        val liveOutBlk = LinkedHashMap<Int, Set<String>>()
        for (b in reachableBlocks) {
            liveInBlk[b.id] = emptySet()
            liveOutBlk[b.id] = emptySet()
        }

        fun opUses(op: EffectOp): Set<String> = when (op) {
            is EffectOp.Alias -> setOf(op.sourceVar)
            is EffectOp.Read -> setOf(op.targetVar)
            is EffectOp.Write -> setOf(op.targetVar)
            is EffectOp.FieldStore -> setOf(op.ownerVar, op.valueVar)
            is EffectOp.StoreGlobal -> setOf(op.valueVar)
            is EffectOp.InvokeSyncClosure -> op.capturedVars.toSet()
            is EffectOp.RegisterCallback -> (op.capturedVars + op.retainedBufferVars).toSet()
            is EffectOp.Call -> op.argVars.toSet()
            is EffectOp.OpaqueCall -> op.argVars.toSet()
            is EffectOp.NativeCall -> op.argVars.toSet()
            else -> emptySet()
        }

        fun opDef(op: EffectOp): String? = when (op) {
            is EffectOp.Alloc -> op.destVar
            is EffectOp.Alias -> op.destVar
            is EffectOp.LoadGlobal -> op.destVar
            is EffectOp.CreateCapturedCell -> op.destVar
            is EffectOp.Call -> op.destVar
            is EffectOp.NativeCall -> op.destVar
            else -> null
        }

        var lChanged = true
        var lIter = 0
        while (lChanged && lIter < maxIters) {
            lChanged = false
            lIter++
            for (blk in reachableBlocks.asReversed()) {
                val out = LinkedHashSet<String>()
                val succs = when (val t = blk.terminator) {
                    is EffectTerminator.Goto -> listOf(t.targetBlockId)
                    is EffectTerminator.Branch -> listOf(t.trueBlockId, t.falseBlockId)
                    is EffectTerminator.Switch -> t.targetBlockIds
                    else -> emptyList()
                }
                for (s in succs) out.addAll(liveInBlk[s].orEmpty())
                val cur = LinkedHashSet(out)
                val term = blk.terminator
                if (term is EffectTerminator.Return && term.valueVar != null) cur += term.valueVar
                for (op in blk.ops.asReversed()) {
                    opDef(op)?.let { cur.remove(it) }
                    cur.addAll(opUses(op))
                }
                if (out != liveOutBlk[blk.id] || cur != liveInBlk[blk.id]) {
                    liveOutBlk[blk.id] = out
                    liveInBlk[blk.id] = cur
                    lChanged = true
                }
            }
        }
        if (lChanged) {
            diagnostics += StorageDiagnostic(
                code = StorageDiagnosticCodes.ANALYSIS_LIMIT_EXCEEDED,
                span = fn.span,
                summary = "Effect backward liveness in '${fn.name}' exceeded maxFixpointIterations ($maxIters)",
                callPath = callPath,
                remediationHint = "Simplify CFG loop structure.",
            )
        }

        val liveBeforeOp = HashMap<Pair<Int, Int>, Set<String>>()
        val liveAfterOp = HashMap<Pair<Int, Int>, Set<String>>()
        for (blk in reachableBlocks) {
            val cur = LinkedHashSet<String>(liveOutBlk[blk.id].orEmpty())
            val term = blk.terminator
            if (term is EffectTerminator.Return && term.valueVar != null) cur += term.valueVar
            for (i in blk.ops.indices.reversed()) {
                liveAfterOp[blk.id to i] = HashSet(cur)
                opDef(blk.ops[i])?.let { cur.remove(it) }
                cur.addAll(opUses(blk.ops[i]))
                liveBeforeOp[blk.id to i] = HashSet(cur)
            }
        }

        val fnSitePts = LinkedHashMap<String, MutableSet<Int>>()
        for ((bid, idx, alloc) in allocOpsByLoc) {
            val pt = pointOf.getValue(bid to idx)
            fnSitePts.getOrPut(alloc.siteId) { LinkedHashSet() }.add(pt)
            // Check if ANY live-before variable already aliases `alloc.siteId` at re-allocation across loop back-edge!
            val beforeLive = liveBeforeOp[bid to idx].orEmpty()
            val beforePts = ptsBeforeOp[bid to idx].orEmpty()
            val survivingVar = beforeLive.firstOrNull { v ->
                beforePts[v].orEmpty().any { it is AbstractLoc.AllocSite && it.siteId == alloc.siteId }
            }
            if (survivingVar != null) {
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.ESCAPING_STORAGE_REFERENCE,
                    span = alloc.span,
                    summary = "Loop allocation '${alloc.siteId}' is still aliased by '$survivingVar' across loop back-edge",
                    originDetail = siteOriginDesc[alloc.siteId] ?: "${alloc.destVar} comes from ${alloc.siteId}",
                    retentionDetail = "reference '$survivingVar' survives into the next iteration before prior storage is reclaimed",
                    callPath = callPath,
                    remediationHint = "Consume or overwrite all references to '${alloc.siteId}' before loop re-entry.",
                    siteId = alloc.siteId,
                )
            }
        }

        for (blk in reachableBlocks) {
            for (i in blk.ops.indices) {
                val pt = pointOf.getValue(blk.id to i)
                val ptsHere = ptsBeforeOp[blk.id to i].orEmpty()
                val liveVars = liveBeforeOp[blk.id to i].orEmpty() + liveAfterOp[blk.id to i].orEmpty()
                for (v in liveVars) {
                    for (loc in ptsHere[v].orEmpty()) {
                        if (loc is AbstractLoc.AllocSite && loc.ownerFunctionId == fn.id) {
                            fnSitePts.getOrPut(loc.siteId) { LinkedHashSet() }.add(pt)
                        }
                    }
                }
            }
        }
        for ((siteId, ptsSet) in fnSitePts) {
            siteLivePoints[siteId] = ptsSet
            if (ptsSet.isNotEmpty()) {
                val cur = siteLiveRanges[siteId]
                val lo = minOf(ptsSet.min(), cur?.first ?: ptsSet.min())
                val hi = maxOf(ptsSet.max(), cur?.second ?: ptsSet.max())
                siteLiveRanges[siteId] = lo to hi
            }
        }
    }

    private fun verifyReferenceCycles(
        referenceEdges: Map<String, Set<Pair<String, SourceSpan>>>,
        allocScopeBySiteId: Map<String, AbstractLoc.AllocSite>,
        siteOriginDesc: Map<String, String>,
        diagnostics: MutableList<StorageDiagnostic>,
    ): List<List<String>> {
        val nodes = LinkedHashSet<String>()
        nodes.addAll(referenceEdges.keys)
        for (targets in referenceEdges.values) {
            for ((t, _) in targets) nodes += t
        }

        var indexCounter = 0
        val indexMap = HashMap<String, Int>()
        val lowlink = HashMap<String, Int>()
        val stack = ArrayDeque<String>()
        val onStack = HashSet<String>()
        val sccs = mutableListOf<List<String>>()

        fun strongConnect(v: String) {
            indexMap[v] = indexCounter
            lowlink[v] = indexCounter
            indexCounter++
            stack.addLast(v)
            onStack += v

            for ((w, _) in referenceEdges[v].orEmpty()) {
                if (w !in indexMap) {
                    strongConnect(w)
                    lowlink[v] = minOf(lowlink.getValue(v), lowlink.getValue(w))
                } else if (w in onStack) {
                    lowlink[v] = minOf(lowlink.getValue(v), indexMap.getValue(w))
                }
            }

            if (lowlink[v] == indexMap[v]) {
                val component = mutableListOf<String>()
                while (true) {
                    val w = stack.removeLast()
                    onStack.remove(w)
                    component += w
                    if (w == v) break
                }
                val isSelfLoop = component.size == 1 && referenceEdges[v].orEmpty().any { it.first == v }
                if (component.size > 1 || isSelfLoop) {
                    sccs += component.reversed()
                }
            }
        }

        for (n in nodes) {
            if (n !in indexMap) strongConnect(n)
        }

        val intraFrameCycles = mutableListOf<List<String>>()
        for (cycle in sccs) {
            val sites = cycle.mapNotNull { allocScopeBySiteId[it] }
            val distinctScopes = sites.map { it.scope }.toSet()
            val distinctOwnerGroups = sites.map { it.commonOwnerGroup }.toSet()
            val sameBoundedOwner = sites.size == cycle.size &&
                distinctOwnerGroups.size == 1 &&
                distinctOwnerGroups.single() != null &&
                distinctScopes.size == 1 &&
                distinctScopes.single() in setOf(
                    StorageScopeKind.LOCAL_FRAME,
                    StorageScopeKind.ITERATION_SCRATCH,
                    StorageScopeKind.ENCLOSED_OBJECT,
                )

            if (sameBoundedOwner) {
                intraFrameCycles += cycle
            } else {
                val edgeSpan = cycle.firstNotNullOfOrNull { src ->
                    referenceEdges[src].orEmpty().firstOrNull { it.first in cycle }?.second
                } ?: sites.firstOrNull()?.span
                val cycleDesc = (cycle + cycle.first()).joinToString(" -> ")
                val scopeBreakdown = cycle.joinToString(", ") { id ->
                    val s = allocScopeBySiteId[id]
                    "$id(${s?.scope ?: "UNKNOWN"}, owner=${s?.commonOwnerGroup ?: "none"})"
                }
                val primarySiteId = cycle.firstOrNull { it in allocScopeBySiteId }
                diagnostics += StorageDiagnostic(
                    code = StorageDiagnosticCodes.CROSS_LIFETIME_REFERENCE_CYCLE,
                    span = edgeSpan,
                    summary = "Cross-lifetime reference cycle detected: $cycleDesc",
                    originDetail = cycle.firstOrNull()?.let { siteOriginDesc[it] },
                    retentionDetail = "cycle spans incompatible lifetimes without a proven common bounded owner: $scopeBreakdown",
                    remediationHint = "Break the cycle with a bounded index/handle or enclose all cyclic nodes inside one common bounded owner.",
                    siteId = primarySiteId,
                )
            }
        }
        return intraFrameCycles
    }

    private fun isLongerLived(owner: StorageScopeKind, value: StorageScopeKind): Boolean {
        fun rank(s: StorageScopeKind): Int = when (s) {
            StorageScopeKind.ITERATION_SCRATCH -> 1
            StorageScopeKind.LOCAL_FRAME -> 2
            StorageScopeKind.ENCLOSED_OBJECT -> 3
            StorageScopeKind.CALLER_SLOT -> 4
            StorageScopeKind.STATIC_STARTUP -> 5
        }
        return rank(owner) > rank(value)
    }

    private fun detectRecursion(
        reachableFns: Set<String>,
        directCallees: Map<String, Set<String>>,
        fnById: Map<String, EffectFunction>,
        callPathToFn: Map<String, List<String>>,
        diagnostics: MutableList<StorageDiagnostic>,
    ) {
        val state = HashMap<String, Int>()
        val stack = mutableListOf<String>()

        fun dfs(u: String) {
            state[u] = 1
            stack += u
            for (v in directCallees[u].orEmpty()) {
                when (state[v] ?: 0) {
                    1 -> {
                        val idx = stack.indexOf(v)
                        val cycle = stack.subList(idx, stack.size) + v
                        val fn = fnById[u]
                        diagnostics += StorageDiagnostic(
                            code = StorageDiagnosticCodes.UNPROVEN_RECURSION,
                            span = fn?.span,
                            summary = "Unbounded recursion detected without proven tailrec transformation: ${cycle.joinToString(" -> ")}",
                            callPath = (callPathToFn[v] ?: listOf(v)) + cycle.drop(1),
                            remediationHint = "Convert recursion to an explicit loop or a proven tailrec loop.",
                        )
                    }
                    0 -> dfs(v)
                }
            }
            stack.removeAt(stack.lastIndex)
            state[u] = 2
        }

        for (fid in reachableFns) {
            if ((state[fid] ?: 0) == 0) dfs(fid)
        }
    }
}
