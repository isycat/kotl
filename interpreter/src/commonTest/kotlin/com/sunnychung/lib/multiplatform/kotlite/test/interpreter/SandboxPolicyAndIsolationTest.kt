package com.sunnychung.lib.multiplatform.kotlite.test.interpreter

import com.sunnychung.lib.multiplatform.kotlite.Interpreter
import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.Parser
import com.sunnychung.lib.multiplatform.kotlite.SemanticAnalyzer
import com.sunnychung.lib.multiplatform.kotlite.error.EvaluateRuntimeException
import com.sunnychung.lib.multiplatform.kotlite.error.ExecutionLimitException
import com.sunnychung.lib.multiplatform.kotlite.error.LimitKind
import com.sunnychung.lib.multiplatform.kotlite.error.SemanticException
import com.sunnychung.lib.multiplatform.kotlite.lexer.Lexer
import com.sunnychung.lib.multiplatform.kotlite.model.BindingContract
import com.sunnychung.lib.multiplatform.kotlite.model.BindingEffect
import com.sunnychung.lib.multiplatform.kotlite.model.CancellationToken
import com.sunnychung.lib.multiplatform.kotlite.model.ClassInstance
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.CustomFunctionParameter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.ExtensionProperty
import com.sunnychung.lib.multiplatform.kotlite.model.FrontendLimits
import com.sunnychung.lib.multiplatform.kotlite.model.GlobalProperty
import com.sunnychung.lib.multiplatform.kotlite.model.HostAdmissionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.HostProgramCache
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue
import com.sunnychung.lib.multiplatform.kotlite.model.LambdaValue
import com.sunnychung.lib.multiplatform.kotlite.model.LibraryModule
import com.sunnychung.lib.multiplatform.kotlite.model.ListValue
import com.sunnychung.lib.multiplatform.kotlite.model.PolicyDiagnostic
import com.sunnychung.lib.multiplatform.kotlite.model.PolicyDiagnosticKind
import com.sunnychung.lib.multiplatform.kotlite.model.ProvidedClassDefinition
import com.sunnychung.lib.multiplatform.kotlite.model.RuntimeValue
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxDisposition
import com.sunnychung.lib.multiplatform.kotlite.model.SandboxPolicy
import com.sunnychung.lib.multiplatform.kotlite.model.SourcePosition
import com.sunnychung.lib.multiplatform.kotlite.model.StringValue
import com.sunnychung.lib.multiplatform.kotlite.model.TrustMode
import com.sunnychung.lib.multiplatform.kotlite.model.TypeParameter
import com.sunnychung.lib.multiplatform.kotlite.model.UnitValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SandboxPolicyAndIsolationTest {

    @Test
    fun policyNarrowingIsStrictlyMonotonic() {
        val base = SandboxPolicy.defaults().narrow {
            steps = 200_000L
            callDepth = 32
            allocationBytes = 1024L * 1024L
            outputBytes = 4_096L
        }
        val attemptedWidening = base.narrow {
            trustMode = TrustMode.TRUSTED
            steps = 500_000L
            callDepth = 500
            allocationBytes = 64L * 1024L * 1024L
            outputBytes = 1_000_000L
            allowUnsafeRegex = true
            allowAmbientRandom = true
            allowUninterruptibleBindings = true
            sanitizeHostExceptions = false
        }
        assertEquals(TrustMode.SANDBOXED, attemptedWidening.trustMode)
        assertEquals(200_000L, attemptedWidening.steps)
        assertEquals(32, attemptedWidening.callDepth)
        assertEquals(1024L * 1024L, attemptedWidening.allocationBytes)
        assertEquals(4_096L, attemptedWidening.outputBytes)
        assertFalse(attemptedWidening.allowUnsafeRegex)
        assertFalse(attemptedWidening.allowAmbientRandom)
        assertFalse(attemptedWidening.allowUninterruptibleBindings)
        assertTrue(attemptedWidening.sanitizeHostExceptions)
        assertEquals(base.fingerprint, attemptedWidening.fingerprint)

        val narrowed = base.narrow { steps = 50_000L }
        assertEquals(50_000L, narrowed.steps)
        assertNotEquals(base.fingerprint, narrowed.fingerprint)
    }

    @Test
    fun frozenEnvironmentRejectsPostFreezeMutation() {
        val env = ExecutionEnvironment.sandboxed()
        assertTrue(env.isFrozen)
        assertFailsWith<IllegalStateException> {
            env.registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "sneaky",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ -> IntValue(1, interp.symbolTable()) },
                )
            )
        }
    }

    @Test
    fun globalPropertyIsIsolatedAcrossInterpretersAndSemanticAnalysis() {
        var setterCalls = 0
        var lastSetBy = -1
        var hostValue = 10

        val lib = ExecutionEnvironment.trusted {
            registerGlobalProperty(
                GlobalProperty(
                    position = SourcePosition.NONE,
                    declaredName = "sharedCounter",
                    type = "Int",
                    isMutable = true,
                    getter = { interp -> IntValue(hostValue, interp.symbolTable()) },
                    setter = { _, v ->
                        setterCalls++
                        lastSetBy = (v as IntValue).value
                        hostValue = lastSetBy
                    },
                )
            )
        }

        val env1 = lib.forProgram()
        val interp1 = KotliteInterpreter("p1.kts", "sharedCounter = 42\nval r = sharedCounter", env1)
        interp1.eval()
        assertEquals(1, setterCalls)
        assertEquals(42, lastSetBy)

        // Analyzing a second program from the same library must NEVER invoke the live host setter.
        val env2 = lib.forProgram()
        val tree2 = Parser(Lexer("p2.kts", "sharedCounter = 99\nval r = sharedCounter")).script()
        SemanticAnalyzer(tree2, env2).analyze()
        assertEquals(1, setterCalls, "SemanticAnalyzer must not invoke live GlobalProperty setter")

        val interp2 = Interpreter(tree2, env2)
        // Re-running interp1 after interp2 is created must still use interp1's own binding cleanly.
        interp1.reset()
        interp1.eval()
        assertEquals(2, setterCalls)
        assertEquals(42, hostValue)

        interp2.eval()
        assertEquals(3, setterCalls)
        assertEquals(99, hostValue)
    }

    @Test
    fun singletonExtensionPropertiesDoNotCorruptAcrossEnvironments() {
        val envA = ExecutionEnvironment.sandboxed {
            registerGlobalProperty(
                GlobalProperty(SourcePosition.NONE, "extra1", "Int", false, getter = { IntValue(1, it.symbolTable()) })
            )
            registerGlobalProperty(
                GlobalProperty(SourcePosition.NONE, "extra2", "Int", false, getter = { IntValue(2, it.symbolTable()) })
            )
        }
        val envB = ExecutionEnvironment.sandboxed()

        val interpA = KotliteInterpreter("a.kts", "val p = Pair(10, 20)\nval r = p.first + p.second", envA)
        val interpB = KotliteInterpreter("b.kts", "val p = Pair(3, 4)\nval r = p.first + p.second", envB)
        interpA.eval()
        interpB.eval()
        assertEquals(30, (interpA.symbolTable().findPropertyByDeclaredName("r") as IntValue).value)
        assertEquals(7, (interpB.symbolTable().findPropertyByDeclaredName("r") as IntValue).value)

        // Reset and rerun A after B analyzed the same singleton PairClass.properties
        interpA.reset()
        interpA.eval()
        assertEquals(30, (interpA.symbolTable().findPropertyByDeclaredName("r") as IntValue).value)
    }

    @Test
    fun nestedEvaluationInheritsParentLimitsAndRejectsReset() {
        var nestedResult = 0
        lateinit var parentInterp: Interpreter

        val env = ExecutionEnvironment.sandboxed(
            policy = SandboxPolicy.defaults().narrow { steps = 500L }
        ) {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "runNestedUnlimited",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ ->
                        // Even if a callback creates an unlimited trusted environment, parent budget applies.
                        val childEnv = ExecutionEnvironment.trusted()
                        val child = KotliteInterpreter("child.kts", "var i = 0; while (i < 10000) { i++ }; i", childEnv)
                        nestedResult = (child.eval() as IntValue).value
                        IntValue(nestedResult, interp.symbolTable())
                    },
                )
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "tryResetParent",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ ->
                        parentInterp.reset()
                        IntValue(1, interp.symbolTable())
                    },
                )
            )
        }

        val failure1 = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("parent.kts", "runNestedUnlimited()", env).eval()
        }
        assertEquals(LimitKind.STEPS, failure1.kind)
        assertEquals(0, nestedResult)

        parentInterp = KotliteInterpreter("parent2.kts", "tryResetParent()", env)
        val failure2 = assertFailsWith<ExecutionLimitException> {
            parentInterp.eval()
        }
        assertEquals(LimitKind.REENTRY, failure2.kind)
    }

    @Test
    fun abortCannotBeSwallowedByCatchOrFinallyReturn() {
        var hostCleanupCount = 0
        val env = ExecutionEnvironment.sandboxed(
            policy = SandboxPolicy.defaults().narrow { steps = 200L; callDepth = 10 }
        )
        val stepBypassAttempt = """
            fun attempt(): Int {
                try {
                    var i = 0
                    while (true) { i++ }
                    return i
                } catch (e: Throwable) {
                    return 999
                } finally {
                    return 123
                }
            }
            attempt()
        """.trimIndent()
        val err1 = assertFailsWith<ExecutionLimitException> {
            try {
                KotliteInterpreter("abort-step.kts", stepBypassAttempt, env).eval()
            } finally {
                hostCleanupCount++
            }
        }
        assertEquals(LimitKind.STEPS, err1.kind)
        assertEquals(1, hostCleanupCount)

        val callDepthBypassAttempt = """
            var finallyRan = 0
            fun recurse(n: Int): Int {
                try {
                    return recurse(n + 1)
                } finally {
                    finallyRan += 1
                    return 42
                }
            }
            recurse(0)
        """.trimIndent()
        val interp = KotliteInterpreter("abort-depth.kts", callDepthBypassAttempt, env)
        val err2 = assertFailsWith<ExecutionLimitException> {
            interp.eval()
        }
        assertEquals(LimitKind.CALL_DEPTH, err2.kind)
        assertEquals(0, (interp.symbolTable().findPropertyByDeclaredName("finallyRan") as IntValue).value)
    }

    @Test
    fun tryCatchThrowableDoesNotCatchNormalReturn() {
        val code = """
            var finallyRan = 0
            fun f(): Int {
                try {
                    return 77
                } catch (e: Throwable) {
                    return -1
                } finally {
                    finallyRan += 1
                }
            }
            val result = f()
        """.trimIndent()
        val interp = KotliteInterpreter("ret.kts", code, ExecutionEnvironment.sandboxed())
        interp.eval()
        assertEquals(77, (interp.symbolTable().findPropertyByDeclaredName("result") as IntValue).value)
        assertEquals(1, (interp.symbolTable().findPropertyByDeclaredName("finallyRan") as IntValue).value)
    }

    @Test
    fun recursiveClassConstructionRespectsCallDepth() {
        val code = """
            class Boom {
                val child: Boom = Boom()
            }
            Boom()
        """.trimIndent()
        val env = ExecutionEnvironment.sandboxed(SandboxPolicy.defaults().narrow { callDepth = 12 })
        val err = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("boom.kts", code, env).eval()
        }
        assertEquals(LimitKind.CALL_DEPTH, err.kind)
    }

    @Test
    fun disabledApiReachableByConstructorMemberOrHiddenReturnIsDenied() {
        val secretClass = ProvidedClassDefinition(
            position = SourcePosition.NONE,
            fullQualifiedName = "SecretHandle",
            typeParameters = emptyList(),
            isInstanceCreationAllowed = true,
            primaryConstructorParameters = emptyList(),
            constructInstance = { interp, _, _ ->
                ClassInstance(interp.symbolTable(), "SecretHandle", null, emptyList())
            },
            functions = listOf(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "dangerousOp",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ -> IntValue(99, interp.symbolTable()) },
                )
            ),
        )
        // 1. Constructor disabled via constructorFilter
        val noCtorEnv = ExecutionEnvironment.sandboxed(
            constructorFilter = { it.fullQualifiedName != "SecretHandle" },
        ) {
            registerClass(secretClass)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("ctor.kts", "SecretHandle()", noCtorEnv)
        }

        // 2. Member function disabled via functionFilter
        val noMemberEnv = ExecutionEnvironment.sandboxed(
            functionFilter = { it.functionName != "dangerousOp" },
        ) {
            registerClass(secretClass)
        }
        assertFailsWith<SemanticException> {
            KotliteInterpreter("member.kts", "val s = SecretHandle(); s.dangerousOp()", noMemberEnv)
        }

        // 3. Visible function returning a hidden host class is rejected fail-closed
        val leakErr = assertFailsWith<ExecutionLimitException> {
            ExecutionEnvironment.sandboxed(classFilter = { it != "SecretHandle" }) {
                registerClass(secretClass)
                registerFunction(
                    CustomFunctionDefinition(
                        position = SourcePosition.NONE,
                        receiverType = null,
                        functionName = "leakSecret",
                        returnType = "SecretHandle",
                        parameterTypes = emptyList(),
                        executable = { _, _, _, _ -> throw AssertionError("unreachable") },
                    )
                )
            }
        }
        assertEquals(LimitKind.POLICY_DENIED, leakErr.kind)
    }

    @Test
    fun filteredLibraryCreatedAfterPrivilegedRunNeverLeaksSymbolsOrPlans() {
        val privilegedLib = ExecutionEnvironment.trusted {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "adminSecret",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ -> IntValue(777, interp.symbolTable()) },
                )
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "publicHelper",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ -> IntValue(42, interp.symbolTable()) },
                )
            )
        }

        // First run a privileged program so preparedBuiltins is populated on privilegedLib.
        val privProg = privilegedLib.forProgram()
        val privAst = Parser(Lexer("priv.kts", "adminSecret() + publicHelper()")).script()
        SemanticAnalyzer(privAst, privProg).analyze()
        val privInterp = Interpreter(privAst, privProg)
        assertEquals(819, (privInterp.eval() as IntValue).value)

        // Now derive a narrowed, sandboxed environment excluding adminSecret.
        val narrowProg = privilegedLib.forProgram(
            policy = SandboxPolicy.defaults(),
            functionFilter = { it.functionName != "adminSecret" },
        )
        assertEquals(TrustMode.SANDBOXED, narrowProg.policy.trustMode)
        assertNotEquals(privProg.policyFingerprint, narrowProg.policyFingerprint)

        assertFailsWith<SemanticException>("privileged symbol must not leak into narrowed environment") {
            KotliteInterpreter("unpriv.kts", "adminSecret()", narrowProg)
        }
        assertEquals(42, (KotliteInterpreter("ok.kts", "publicHelper()", narrowProg).eval() as IntValue).value)

        // Privileged interpreter must refuse resetting to a narrower authority surface (and vice versa).
        assertFailsWith<IllegalArgumentException> {
            privInterp.reset(privAst, narrowProg)
        }
    }

    @Test
    fun uninterruptibleHostStubIsDeniedInSandbox() {
        val stub = CustomFunctionDefinition(
            position = SourcePosition.NONE,
            receiverType = null,
            functionName = "blockingCall",
            returnType = "Unit",
            parameterTypes = emptyList(),
            executable = { _, _, _, _ -> UnitValue },
        ).withContract(
            BindingContract(
                id = "host.blocking",
                effects = setOf(BindingEffect.UNINTERRUPTIBLE),
                interruptible = false,
                sandboxDisposition = SandboxDisposition.DENIED,
            )
        )

        val err = assertFailsWith<ExecutionLimitException> {
            ExecutionEnvironment.sandboxed {
                registerFunction(stub)
            }
        }
        assertEquals(LimitKind.POLICY_DENIED, err.kind)

        // Installing via a LibraryModule excludes it cleanly and records it in deniedBindingIds.
        val mod = object : LibraryModule("BlockingMod") {
            override val classes: List<ProvidedClassDefinition> = emptyList()
            override val properties: List<ExtensionProperty> = emptyList()
            override val globalProperties: List<GlobalProperty> = emptyList()
            override val functions: List<CustomFunctionDefinition> = listOf(stub)
        }
        val env = ExecutionEnvironment.sandboxed { install(mod) }
        assertTrue("host.blocking" in env.deniedBindingIds)
        assertFailsWith<SemanticException> {
            KotliteInterpreter("block.kts", "blockingCall()", env)
        }
    }

    @Test
    fun escapedObjectAndLambdaHandlesAreRevokedOnResetAndBlockedOutsideInvocation() {
        val env = ExecutionEnvironment.sandboxed()
        val interp = KotliteInterpreter(
            "handles.kts",
            """
                class Item(val id: Int) {
                    override fun toString(): String = "Item-${'$'}id"
                }
                val item = Item(7)
                val fn: () -> Int = { item.id + 1 }
            """.trimIndent(),
            env,
        )
        interp.eval()
        val item = interp.symbolTable().findPropertyByDeclaredName("item") as ClassInstance
        val fn = interp.symbolTable().findPropertyByDeclaredName("fn") as LambdaValue

        // Safe snapshot works without invoking user code.
        assertEquals("Item()", interp.snapshot(item))

        // Direct unguarded reentry outside an active invocation is forbidden in SANDBOXED mode.
        assertEquals(LimitKind.REENTRY, assertFailsWith<ExecutionLimitException> { item.toString() }.kind)
        assertEquals(LimitKind.REENTRY, assertFailsWith<ExecutionLimitException> { fn.execute(emptyArray()) }.kind)

        // Explicit host withInvocation allows metered reentry while the run handle is still active.
        assertEquals("Item-7", interp.withInvocation { item.toString() })
        assertEquals(8, (interp.withInvocation { fn.execute(emptyArray()) } as IntValue).value)

        // Reset revokes all prior handles in O(1).
        interp.reset()
        assertEquals(LimitKind.REVOKED_HANDLE, assertFailsWith<ExecutionLimitException> { interp.withInvocation { item.toString() } }.kind)
        assertEquals(LimitKind.REVOKED_HANDLE, assertFailsWith<ExecutionLimitException> { interp.withInvocation { fn.execute(emptyArray()) } }.kind)
    }

    @Test
    fun hostExceptionNamesAreSanitizedInSandboxedMode() {
        class InternalDatabaseLeakException : Exception("secret")
        val env = ExecutionEnvironment.sandboxed {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "failHost",
                    returnType = "Nothing",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ -> throw InternalDatabaseLeakException() },
                )
            )
        }
        val interp = KotliteInterpreter(
            "san.kts",
            "var seen = \"\"\ntry { failHost() } catch (e: Throwable) { seen = e.name }",
            env,
        )
        interp.eval()
        val seen = (interp.symbolTable().findPropertyByDeclaredName("seen") as StringValue).value
        assertEquals("HostException", seen)
        assertFalse(seen.contains("InternalDatabaseLeakException"))
    }

    @Test
    fun frontendBudgetsRejectDeepNestingAndOversizedInputs() {
        val tight = SandboxPolicy.defaults().narrow {
            frontend {
                maxSourceBytes = 256
                maxTokens = 64
                maxNestingDepth = 10
                maxDeclarations = 5
            }
        }
        val env = ExecutionEnvironment.sandboxed(tight)

        assertEquals(
            LimitKind.FRONTEND_BUDGET,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("big.kts", "val x = 1\n".repeat(40), env)
            }.kind,
        )
        assertEquals(
            LimitKind.FRONTEND_BUDGET,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("deep.kts", "(".repeat(20) + "1" + ")".repeat(20), env)
            }.kind,
        )
        assertEquals(
            LimitKind.FRONTEND_BUDGET,
            assertFailsWith<ExecutionLimitException> {
                KotliteInterpreter("decls.kts", (1..8).joinToString("\n") { "val v$it = $it" }, env)
            }.kind,
        )
    }

    @Test
    fun stringDoublingAndInterpolationRespectAllocationBudget() {
        val env = ExecutionEnvironment.sandboxed(
            SandboxPolicy.defaults().narrow {
                allocationBytes = 8_192L
                steps = 1_000_000L
            }
        )
        val err1 = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("str.kts", "var s = \"abcdefgh\"\nvar i = 0\nwhile (i < 20) { s = s + s; i++ }", env).eval()
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, err1.kind)

        val err2 = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("tmpl.kts", "var s = \"abcdefgh\"\nvar i = 0\nwhile (i < 20) { s = \"\${s}\${s}\"; i++ }", env).eval()
        }
        assertEquals(LimitKind.ALLOCATION_BYTES, err2.kind)
    }

    @Test
    fun cancellationTokenStopsEvaluationPromptly() {
        val token = CancellationToken()
        var ticks = 0
        val env = ExecutionEnvironment.sandboxed {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "tick",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        if (++ticks == 3) token.cancel("stopped by host")
                        UnitValue
                    },
                )
            )
        }
        val err = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("cancel.kts", "while (true) { tick() }", env).eval(token)
        }
        assertEquals(LimitKind.CANCELLED, err.kind)
        assertEquals("stopped by host", err.message)
    }

    @Test
    fun providedCallPositionIsRestoredAcrossNestedCallbacks() {
        val seen = mutableListOf<Int>()
        val env = ExecutionEnvironment.sandboxed {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "outer",
                    returnType = "Unit",
                    parameterTypes = listOf(CustomFunctionParameter("cb", "() -> Unit")),
                    executable = { interp, _, args, _ ->
                        seen += interp.providedCallPosition.index
                        (args[0] as LambdaValue).execute(emptyArray())
                        seen += interp.providedCallPosition.index
                        UnitValue
                    },
                )
            )
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.NONE,
                    receiverType = null,
                    functionName = "inner",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ ->
                        seen += interp.providedCallPosition.index
                        UnitValue
                    },
                )
            )
        }
        val code = "outer {\n    inner()\n}"
        KotliteInterpreter("pos.kts", code, env).eval()
        assertEquals(3, seen.size)
        assertEquals(seen[0], seen[2], "outer providedCallPosition must be restored after nested callback")
        assertNotEquals(seen[0], seen[1])
    }

    @Test
    fun hostProgramCacheEnforcesConcurrentCheckAndByteBudgets() {
        val cache = HostProgramCache<String>(
            HostAdmissionLimits.defaults().narrow {
                maxConcurrentChecks = 1
                maxCacheBytes = 100L
                maxCachedEntries = 2
            }
        )
        val env = ExecutionEnvironment.sandboxed()

        // Concurrent check admission limit
        cache.withCheckPermit {
            assertEquals(
                LimitKind.FRONTEND_BUDGET,
                assertFailsWith<ExecutionLimitException> { cache.withCheckPermit {} }.kind,
            )
        }

        // Pin entry A (60 bytes), insert unpinned B (40 bytes) -> fits (100 bytes).
        assertTrue(cache.put(env, "a.kts", "val a = 1", estimatedBytes = 60L, value = "A", pinned = true))
        assertTrue(cache.put(env, "b.kts", "val b = 2", estimatedBytes = 40L, value = "B", pinned = false))
        assertEquals("A", cache.get(env, "a.kts", "val a = 1"))

        // Inserting C (40 bytes) evicts unpinned B and preserves pinned A.
        assertTrue(cache.put(env, "c.kts", "val c = 3", estimatedBytes = 40L, value = "C", pinned = true))
        assertNull(cache.get(env, "b.kts", "val b = 2"))
        assertEquals("A", cache.get(env, "a.kts", "val a = 1"))
        assertEquals("C", cache.get(env, "c.kts", "val c = 3"))

        // Both A and C are pinned (100 bytes full): admitting D (10 bytes) must fail closed.
        assertFalse(cache.put(env, "d.kts", "val d = 4", estimatedBytes = 10L, value = "D", pinned = false))

        // Different environment fingerprint never collides on identical source.
        val otherEnv = ExecutionEnvironment.sandboxed(SandboxPolicy.defaults().narrow { steps = 999L })
        assertNull(cache.get(otherEnv, "a.kts", "val a = 1"))
    }

    @Test
    fun implicitUnlimitedPolicyHookReportsLegacyConstructorOnly() {
        val diagnostics = mutableListOf<PolicyDiagnostic>()
        val prev = ExecutionEnvironment.implicitUnlimitedPolicyHook
        ExecutionEnvironment.implicitUnlimitedPolicyHook = { diagnostics += it }
        try {
            ExecutionEnvironment()
            ExecutionEnvironment(limits = ExecutionLimits.NONE)
            ExecutionEnvironment(limits = ExecutionLimits(steps = 1000))
            ExecutionEnvironment.sandboxed()
            ExecutionEnvironment.trusted()
        } finally {
            ExecutionEnvironment.implicitUnlimitedPolicyHook = prev
        }
        assertEquals(1, diagnostics.size)
        assertEquals(PolicyDiagnosticKind.IMPLICIT_UNLIMITED_ENVIRONMENT, diagnostics[0].kind)
    }

    @Test
    fun sandboxedFromTrustedEnforcesFiniteDefaultsAndCapabilityFlags() {
        val fromTrusted = ExecutionEnvironment.sandboxed(SandboxPolicy.trusted())
        assertEquals(TrustMode.SANDBOXED, fromTrusted.policy.trustMode)
        assertTrue(fromTrusted.policy.steps < Long.MAX_VALUE)
        assertTrue(fromTrusted.policy.allocationBytes < Long.MAX_VALUE)
        assertTrue(fromTrusted.policy.timeoutMillis < Long.MAX_VALUE)
        assertFalse(fromTrusted.policy.frontendLimits.isUnlimited)
        assertFalse(fromTrusted.policy.allowUnsafeRegex)
        assertFalse(fromTrusted.policy.allowAmbientRandom)
        assertFalse(fromTrusted.policy.allowUninterruptibleBindings)
        assertTrue(fromTrusted.policy.sanitizeHostExceptions)

        // Explicit capability narrowing on a TRUSTED policy must still be honored by permits().
        val restrictedTrusted = SandboxPolicy.trusted().narrow {
            allowUnsafeRegex = false
            allowAmbientRandom = false
            allowUninterruptibleBindings = false
        }
        assertFalse(restrictedTrusted.permits(BindingContract(id = "stdlib.regex.Regex", effects = setOf(BindingEffect.UNINTERRUPTIBLE), interruptible = false, sandboxDisposition = SandboxDisposition.DENIED)))
        assertFalse(restrictedTrusted.permits(BindingContract(id = "stdlib.collections.random", effects = setOf(BindingEffect.NON_DETERMINISTIC))))
        assertFalse(restrictedTrusted.permits(BindingContract(id = "host.block", effects = setOf(BindingEffect.UNINTERRUPTIBLE), interruptible = false)))
        assertTrue(SandboxPolicy.trusted().isRuntimeUnlimited)
    }

    @Test
    fun crossInterpreterReentryInheritsActiveTighterInvocationBudget() {
        val trustedEnv = ExecutionEnvironment.trusted()
        val donor = KotliteInterpreter("donor.kts", "{ while (true) {} }", trustedEnv)
        val donorLambda = donor.eval() as LambdaValue

        val tightEnv = ExecutionEnvironment.sandboxed(SandboxPolicy.defaults().narrow { steps = 300L }) {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.BUILTIN,
                    receiverType = null,
                    functionName = "invokeDonor",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        donorLambda.execute(emptyArray())
                        UnitValue
                    },
                )
            )
        }
        val err = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("caller.kts", "invokeDonor()", tightEnv).eval()
        }
        assertEquals(LimitKind.STEPS, err.kind)
    }

    @Test
    fun resetRejectsPolicyWideningBetweenForProgramSiblings() {
        val lib = ExecutionEnvironment.sandboxed()
        val tight = lib.forProgram(policy = SandboxPolicy.defaults().narrow { steps = 200L; allocationBytes = 4096L })
        val wide = lib.forProgram()

        val ast1 = Parser(Lexer("a.kts", "1 + 2")).script()
        SemanticAnalyzer(ast1, tight).analyze()
        val ast2 = Parser(Lexer("b.kts", "3 + 4")).script()
        SemanticAnalyzer(ast2, wide).analyze()

        val interp = Interpreter(ast1, tight)
        assertEquals(3, (interp.eval() as IntValue).value)
        assertEquals(
            LimitKind.POLICY_DENIED,
            assertFailsWith<ExecutionLimitException> { interp.reset(ast2, wide) }.kind,
        )
    }

    @Test
    fun policyFingerprintDistinguishesFilteredClassMemberFunctions() {
        val handleClass = ProvidedClassDefinition(
            position = SourcePosition.BUILTIN,
            fullQualifiedName = "SecretHandle",
            typeParameters = emptyList(),
            isInstanceCreationAllowed = true,
            primaryConstructorParameters = emptyList(),
            constructInstance = { interp, _, _ ->
                ClassInstance(interp.symbolTable(), "SecretHandle", null, emptyList())
            },
            functions = listOf(
                CustomFunctionDefinition(
                    position = SourcePosition.BUILTIN,
                    receiverType = "SecretHandle",
                    functionName = "dangerousOp",
                    returnType = "Int",
                    parameterTypes = emptyList(),
                    executable = { interp, _, _, _ -> IntValue(99, interp.symbolTable()) },
                )
            ),
        )
        val env1 = ExecutionEnvironment.sandboxed { registerClass(handleClass) }
        val env2 = env1.forProgram(functionFilter = { it.functionName != "dangerousOp" })
        assertNotEquals(env1.policyFingerprint, env2.policyFingerprint)
        assertNotEquals(env1.surfaceFingerprint, env2.surfaceFingerprint)
    }

    @Test
    fun validateVisibleSurfaceRejectsHiddenSuperclassSuperinterfaceAndTypeParamBounds() {
        val hiddenBase = ProvidedClassDefinition(
            position = SourcePosition.BUILTIN,
            fullQualifiedName = "HiddenBase",
            typeParameters = emptyList(),
            isInstanceCreationAllowed = false,
            primaryConstructorParameters = emptyList(),
            constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        )
        val subOfHidden = ProvidedClassDefinition(
            position = SourcePosition.BUILTIN,
            fullQualifiedName = "VisibleChild",
            typeParameters = emptyList(),
            isInstanceCreationAllowed = false,
            primaryConstructorParameters = emptyList(),
            superClassInvocationString = "HiddenBase()",
            constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        )
        assertEquals(
            LimitKind.POLICY_DENIED,
            assertFailsWith<ExecutionLimitException> {
                ExecutionEnvironment.sandboxed(classFilter = { it != "HiddenBase" }) {
                    registerClass(hiddenBase)
                    registerClass(subOfHidden)
                }
            }.kind,
        )

        val boundedByHidden = ProvidedClassDefinition(
            position = SourcePosition.BUILTIN,
            fullQualifiedName = "BoundedBox",
            typeParameters = listOf(TypeParameter("T", "HiddenBase")),
            isInstanceCreationAllowed = false,
            primaryConstructorParameters = emptyList(),
            constructInstance = { _, _, _ -> throw UnsupportedOperationException() },
        )
        assertEquals(
            LimitKind.POLICY_DENIED,
            assertFailsWith<ExecutionLimitException> {
                ExecutionEnvironment.sandboxed(classFilter = { it != "HiddenBase" }) {
                    registerClass(hiddenBase)
                    registerClass(boundedByHidden)
                }
            }.kind,
        )
    }

    @Test
    fun nestedInvocationEnforcesTighterChildTimeoutAndCancellation() {
        val childToken = CancellationToken()
        var hostTicks = 0
        val childEnv = ExecutionEnvironment.sandboxed(
            SandboxPolicy.defaults().narrow {
                steps = 1_000_000L
                timeoutMillis = 5_000L
            }
        ) {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.BUILTIN,
                    receiverType = null,
                    functionName = "tick",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        if (++hostTicks == 10) childToken.cancel("child cancelled")
                        UnitValue
                    },
                )
            )
        }
        val parentEnv = ExecutionEnvironment.trusted {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.BUILTIN,
                    receiverType = null,
                    functionName = "runChild",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        KotliteInterpreter("child.kts", "while (true) { tick() }", childEnv).eval(childToken)
                        UnitValue
                    },
                )
            )
        }
        val err = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("parent.kts", "runChild()", parentEnv).eval()
        }
        assertEquals(LimitKind.CANCELLED, err.kind)
        assertEquals("child cancelled", err.message)

        // Nested child wall-clock timeout inside unlimited parent must fire cleanly.
        val timeoutChildEnv = ExecutionEnvironment.sandboxed(
            SandboxPolicy.defaults().narrow {
                steps = Long.MAX_VALUE
                timeoutMillis = 25L
            }
        )
        val timeoutParentEnv = ExecutionEnvironment.trusted {
            registerFunction(
                CustomFunctionDefinition(
                    position = SourcePosition.BUILTIN,
                    receiverType = null,
                    functionName = "spinChild",
                    returnType = "Unit",
                    parameterTypes = emptyList(),
                    executable = { _, _, _, _ ->
                        KotliteInterpreter("spin.kts", "var i = 0\nwhile (true) { i++ }", timeoutChildEnv).eval()
                        UnitValue
                    },
                )
            )
        }
        val timeoutErr = assertFailsWith<ExecutionLimitException> {
            KotliteInterpreter("parent-timeout.kts", "spinChild()", timeoutParentEnv).eval()
        }
        assertEquals(LimitKind.TIMEOUT, timeoutErr.kind)
    }

    @Test
    fun parserTypeBacktrackingAndNestedLoopsRespectFrontendBudgets() {
        val env = ExecutionEnvironment.sandboxed(
            SandboxPolicy.defaults().narrow {
                frontend {
                    maxNestingDepth = 16
                    maxAstNodes = 500
                }
            }
        )
        // Exponential type() backtracking input must hit maxAstNodes / maxNestingDepth immediately.
        val evilType = "val x: " + "(A<".repeat(12) + "Int" + ">)".repeat(12) + " = 1"
        assertEquals(
            LimitKind.FRONTEND_BUDGET,
            assertFailsWith<ExecutionLimitException> { KotliteInterpreter("evil-type.kts", evilType, env) }.kind,
        )

        // Deeply nested do-while loops must hit maxNestingDepth without host stack overflow.
        val evilLoops = "do ".repeat(25) + "1" + " while (false)".repeat(25)
        assertEquals(
            LimitKind.FRONTEND_BUDGET,
            assertFailsWith<ExecutionLimitException> { KotliteInterpreter("evil-loops.kts", evilLoops, env) }.kind,
        )

        // Deeply nested classes must hit maxNestingDepth.
        val evilClasses = (1..25).joinToString(" ") { "class C$it {" } + "}".repeat(25)
        assertEquals(
            LimitKind.FRONTEND_BUDGET,
            assertFailsWith<ExecutionLimitException> { KotliteInterpreter("evil-classes.kts", evilClasses, env) }.kind,
        )

        // Lambdas and `else if`s nest without an expression or a block of their own.
        for (evil in listOf("{ ".repeat(100_000), "val x = " + "{ ".repeat(100_000), "val x = " + "if (true) 1 else ".repeat(100_000) + "1")) {
            assertEquals(
                LimitKind.FRONTEND_BUDGET,
                assertFailsWith<ExecutionLimitException> {
                    Parser(Lexer("evil.kts", evil), FrontendLimits.unlimited().narrow { maxNestingDepth = 64 }).script()
                }.kind,
            )
        }
    }

    @Test
    fun snapshotBoundsExponentialDagAndLongStrings() {
        val env = ExecutionEnvironment.sandboxed()
        val interp = KotliteInterpreter("dag.kts", "val s = \"a\"\n1", env)
        val leaf = StringValue("x".repeat(1000), interp.symbolTable())
        var node: RuntimeValue = leaf
        repeat(8) {
            node = ListValue(List(64) { node }, node.type(), interp.symbolTable())
        }
        val snap = interp.snapshot(node, maxDepth = 8, maxItems = 64, maxNodes = 64, maxChars = 512)
        assertTrue(snap.length <= 512 + 16, "snapshot exceeded char bound: ${snap.length}")
        assertTrue(snap.contains("<truncated>") || snap.contains("..."))
    }

    @Test
    fun hostProgramCachePreservesUnpinnedEntriesWhenPutCannotFit() {
        val cache = HostProgramCache<String>(
            HostAdmissionLimits.defaults().narrow {
                maxCacheBytes = 100L
                maxCachedEntries = 4
            }
        )
        val env = ExecutionEnvironment.sandboxed()
        assertTrue(cache.put(env, "p.kts", "val p = 1", 80L, "P", pinned = true))
        assertTrue(cache.put(env, "u.kts", "val u = 2", 20L, "U", pinned = false))
        // Cannot fit 50 bytes even if U is evicted (80 pinned + 50 > 100): must refuse WITHOUT evicting U.
        assertFalse(cache.put(env, "big.kts", "val big = 3", 50L, "BIG", pinned = false))
        assertEquals("U", cache.get(env, "u.kts", "val u = 2"))
        assertEquals("P", cache.get(env, "p.kts", "val p = 1"))
    }

    @Test
    fun frozenLibraryIsNotMutatedByDirectScriptAnalysis() {
        val lib = ExecutionEnvironment.sandboxed()
        val fpBefore = lib.policyFingerprint
        assertEquals(10, (KotliteInterpreter("s1.kts", "class A(val v: Int)\nA(10).v", lib).eval() as IntValue).value)
        assertEquals(20, (KotliteInterpreter("s2.kts", "class A(val w: Int)\nA(20).w", lib).eval() as IntValue).value)
        assertEquals(fpBefore, lib.policyFingerprint)
    }

    @Test
    fun platformDefaultSafeCallDepthWorksAndStopsAtBoundary() {
        val defaultDepth = SandboxPolicy.platformDefaultSafeCallDepth()
        val env = ExecutionEnvironment.sandboxed(
            SandboxPolicy.defaults().narrow {
                steps = 500_000L
                callDepth = defaultDepth
            }
        )
        // Depth == defaultDepth - 1 recursion calls succeeds cleanly on JVM, Wasm/d8, and mingwX64.
        val ok = KotliteInterpreter(
            "depth-ok.kts",
            "fun down(n: Int): Int = if (n <= 1) 1 else 1 + down(n - 1)\ndown(${defaultDepth - 1})",
            env,
        )
        assertEquals(defaultDepth - 1, (ok.eval() as IntValue).value)

        // Exceeding defaultDepth stops cleanly with CALL_DEPTH rather than host stack overflow.
        val tooDeep = KotliteInterpreter(
            "depth-fail.kts",
            "fun down(n: Int): Int = if (n <= 0) 0 else 1 + down(n - 1)\ndown(${defaultDepth + 5})",
            env,
        )
        val err = assertFailsWith<ExecutionLimitException> { tooDeep.eval() }
        assertEquals(LimitKind.CALL_DEPTH, err.kind)
    }
}
