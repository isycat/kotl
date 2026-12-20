# Kotl Implementation Progress

Living engineering record for executing [Kotl-design-and-implementation-plan.md](./Kotl-design-and-implementation-plan.md). Any agent resuming this repository must read this file and the linked baseline reports before acting.

---

## 1. Environment & Baseline Snapshot

- **Starting revision**: `3ddf986e9cbc071bc01de1f90daff448c87bcd7c` (`dev` branch)
- **Host OS**: Windows 11 10.0 (`amd64`)
- **Gradle**: `9.4.0` (wrapper pinned in `gradle/wrapper/gradle-wrapper.properties`, configuration cache + build cache + parallel enabled)
- **Kotlin**: `2.4.21` (pluginManagement in `settings.gradle.kts`)
- **JVM**: Oracle JDK `21.0.7` (`21.0.7+8-LTS-245`)
- **Wasm runtime**: Standalone V8 `d8` `15.0.45` (`build/tools/d8/v8-win64-rel-15.0.45/d8.exe`)
- **Local C/C++ toolchains discovered**:
  - MinGW-w64 GCC `9.2.0` (`C:\Users\ellac\.konan\dependencies\msys2-mingw-w64-x86_64-2\bin\gcc.exe`)
  - LLVM Clang `21.1.6` (`C:\Users\ellac\.konan\dependencies\llvm-21-x86_64-windows-essentials-150\bin\clang.exe`)
  - CMake (`E:\Program Files\CMake\bin\cmake.exe`)
  - Pico SDK `1.5.0` (`D:\w\pico-sdk`, via `PICO_SDK_PATH`)
- **Unavailable on this machine (tracked explicitly as hardware/toolchain constraints)**:
  - `arm-none-eabi-gcc` / `arm-none-eabi-objdump` / `arm-none-eabi-size` (not installed in PATH or standard directories; ARM ELF linking with Pico SDK and physical RP2040/RP2350 flashing cannot be executed on hardware unless installed/connected — Clang 21 cross-target object emission and desktop C/sanitizer + simulator verification ARE feasible)
  - ESP-IDF (`IDF_PATH` unset, `idf.py` not installed)
  - Physical RP2040 / RP2350 / ESP32 boards (not attached)
- **Baseline clean test run** (`./gradlew check --parallel -PCICD=GitHubActions --no-daemon`, exit 0):
  - `:interpreter:jvmTest`: 1,039 tests (13 skipped, 0 failures)
  - `:interpreter:wasmJsD8Test`: 1,039 tests (13 skipped, 0 failures)
  - `:interpreter:mingwX64Test`: 1,039 tests (13 skipped, 0 failures)
  - `:stdlib:jvmTest`: 132 tests (1 skipped, 0 failures)
  - `:stdlib:wasmJsD8Test`: 132 tests (1 skipped, 0 failures)
  - `:stdlib:mingwX64Test`: 132 tests (1 skipped, 0 failures)
- **Note on `.gitignore` / workspace**: `.kotlin/` is created by Kotlin Gradle plugin and untracked; always stage explicit file paths in git commits. Note also `AGENTS.md` is not present in the repository; existing repository conventions (concise Kotlin, `kotlin.code.style=official`, `kotlin.test`, no unnecessary dependencies, included-build output isolation in `settings.gradle.kts`, `gradle/publishing.gradle.kts`) are followed directly.

---

## 2. Specification Reconciliation Against Revision `3ddf986`

A thorough audit of `:interpreter`, `:stdlib`, `:stdlib-generator`, `doc/`, and `.github/` revealed the following discrepancies, confirmed defects, security bypasses, and architectural opportunities that shape execution across Phases 0–9.

### 2.1 Confirmed Cross-Program & Environment Isolation Bugs (Must Fix in Phase 1A)
1. **Shared mutable `GlobalProperty` across `forProgram()` and `Interpreter`s** (`ExecutionEnvironment.kt:31`, `GlobalProperty.kt:30-77`): `forProgram()` shallow-copies `globalProperties`. Multiple `Interpreter`s overwrite the same `GlobalProperty.interpreter` reference, routing Program A's reads/writes to Interpreter B. Worse, once any `Interpreter` has attached to a mutable library global, analyzing a *second* program via `forProgram()` causes `SemanticAnalyzer.checkPropertyWriteAccess()` (`SemanticAnalyzer.kt:525`) to invoke the live host `setter` with `SemanticDummyRuntimeValue` during analysis.
2. **Process-wide singleton `ExtensionProperty` mutation** (`ExecutionEnvironment.kt:83-135`, `ExtensionProperty.kt:23-25`, `SemanticAnalyzer.kt:312-315`): `PairClass.properties`, `KPropertyClass.properties`, `IndexedValueClass.properties`, `ThrowableValue.properties`, and `LazyClass.properties` are global singletons whose `transformedName` is mutated in-place by `SemanticAnalyzer.declareBuiltins()`. Two `ExecutionEnvironment`s with different global-property counts or filters overwrite each other's `transformedName`, corrupting analyzed ASTs and racing concurrently.
3. **Stale `builtinsForAnalysis` after mutating a `forProgram()` child** (`ExecutionEnvironment.kt:42, 69, 137-172`): `register*` methods null `preparedBuiltins` but leave `builtinsForAnalysis` intact, causing `SemanticAnalyzer` and `Interpreter` to silently diverge.
4. **Stale `generatedMapping` / `specialFunctionLookupCache` after mutating parent library** (`ExecutionEnvironment.kt:45-46, 70-71, 137-172`): Mutating a library after `forProgram()` nulls `preparedBuiltins` without clearing those caches.
5. **Escaped `ClassInstance` / `LazyBox` / `SequenceValue` / `ComparatorValue` across `Interpreter.reset()`** (`Interpreter.kt:193-208`, `ClassDefinition.kt:93`, `ClassInstance.kt:176-206`): Instances returned by Program A keep `clazz.interpreter = runner`; calling `equals`/`hashCode`/`toString`/`compareTo` or invoking retained lambdas after `runner.reset(programB, envB)` executes Program A's AST against Program B's `globalScope`.
6. **Registration filter bypasses** (`ExecutionEnvironment.kt:14-18, 226-241`, `ProvidedClassDefinition.kt:24, 36`): `functionRegistrationFilter` does not filter `ProvidedClassDefinition.functions` or primitive `compareTo`; constructors cannot be filtered separately; return/parameter types of allowed signatures are not validated against hidden types; `forProgram()` cannot narrow limits or filters.

### 2.2 Confirmed Resource-Limit & Sandbox Escapes (Must Fix in Phase 1B–1C)
1. **`finally` swallows `callDepth` `ExecutionLimitException`** (`Interpreter.kt:1762-1784`): `TryNode.eval()` rethrows `ExecutionLimitException` but still executes `finallyBlock?.eval()`. A `return`/`break`/`continue`/`throw` in `finally` suppresses the limit failure completely.
2. **Empty `for`-loop over built-in iterator executes billions of iterations with 0 `steps`** (`Interpreter.kt:1933-1949, 1897-1910`): Native iterator fast-path calls `BlockNode.eval()` directly (statically dispatched, bypassing `ASTNode.eval()`). `for (i in 1..2_000_000_000) {}` never increments `steps`.
3. **Direct concrete-node `.eval()` calls bypass `ASTNode.eval()`** (`Interpreter.kt:263, 271, 330, 438, 486, 493, 599, 607, 626, 663, 713, 1551, 1632, 1696, 1832, 1928, 1976, 1977`; `Nodes.kt:648` in `LambdaLiteralNode.execute()`): `repeat(2_000_000_000) {}` and empty-lambda host loops execute with 0 `steps`.
4. **Recursive class construction bypasses `callDepth`** (`Interpreter.kt:1093-1251`): `evalCreateClassInstance()` pushes with `isFunctionCall = false` and never checks `limits.callDepth`, causing host `StackOverflowError`.
5. **`catch (e: Throwable)` intercepts `NormalControlFlowException`, `StackOverflowError`, and `OutOfMemoryError`** (`Interpreter.kt:1774-1780`): `try { return 1 } catch (e: Throwable) { 2 }` catches `NormalReturnException`! Host `Error`s and internal class names leak via `Throwable.name`. Also `thrownByScript()` (`Interpreter.kt:237-250`) wraps standard runtime failures as `ThrowableValue` (not `ExceptionValue`) and intercepts internal `IllegalStateException` from `CallStack.pop()`.
6. **Unbounded host stdlib CPU & allocation** (`:stdlib`):
   - `Regex`: catastrophic backtracking ReDoS (`RegexLibModule`) and backreference amplification (`replace`).
   - `PrimitiveIterable`: all 105 generated operations eagerly double-materialize the entire range into two `ArrayList`s before invoking the function (`(1..1_000_000_000).first()` OOMs in 0 steps).
   - `Sequence`: callback-free pipelines over ranges (`(1L..Long.MAX_VALUE).asSequence().count()`) run forever in host Kotlin with 0 steps; materializing terminals (`toList`, `distinct`, `sorted`, `joinToString`, `chunked`, `windowed`) have no size cap.
   - Single-step OOM vectors: `List(size) {}` / `MutableList(size) {}` pre-allocate `ArrayList(size)` before first callback; `ByteArray.copyOf(newSize)`, `String.repeat(n)`, `String.padStart/padEnd(n)`, `String.replace`, `prependIndent`, doubling via `xs += xs` / `b + b`.
   - `IOLibModule`: prints directly to stdout with no byte cap and re-enters user `toString()`.
   - `Random.Default`: `random`, `randomOrNull`, `shuffle`, `shuffled` across `Byte`, `Collections`, `Range`, `Text` use ambient host entropy (non-deterministic).
   - `providedCallPosition` (`Interpreter.kt:218, 1059, 1594`) is not saved/restored across nested host callbacks.
   - No frontend input budgets in `Lexer`/`Parser`/`SemanticAnalyzer` (`Lexer.locationHistory` grows unbounded per character).

### 2.3 Confirmed Existing Correctness Bugs in `:interpreter` and `:stdlib`
1. `NumberValue.kt:10`: `longOp` uses `&&` instead of `||` when checking for `Double`, so `1.0 + 2L` throws `ClassCastException`.
2. `NumberValue.kt:74`: `compareTo` checks only `this is DoubleValue`, so `1 < 1.5` truncates `1.5` to `1L` and returns `false` (asymmetric with `1.5 > 1`).
3. `SemanticAnalyzer.kt:3478, 3481, 3485`: arithmetic type checks inspect `t2` twice (`true + 1.0`, `true + 1L`, `"a" - "b"` pass SA).
4. `SemanticAnalyzer.kt:793`: `b = -128` fails SA because unary minus is omitted in assignment check (unlike initializer check at `:872`).
5. `Lexer.kt:182`: `-2147483648` lexed as `Long` instead of `Int` (existing `FIXME`).
6. Literal override edge cases: `val x: Long = 4` stays `IntegerNode` and is not in `literalsRead` (overriding with `3_000_000_000L` silently truncates to `Int`); `val b: Byte = 12` override checks AST value instead of overridden value.
7. `Parser.literalPositions` is not rolled back during speculative parser backtracking (`Parser.kt:147-154`).
8. `StdLibDelegationCodeGenerator.kt:394-403`: every `List` op (`size`, `get`, `isEmpty`) copies the whole list via `.map { it as RuntimeValue }`; nullable `List<T>?.isNullOrEmpty()` / `orEmpty()` cast `NullValue` non-nullably and crash; `PrimitiveIterable` hardcodes `typeArgs["T"]!!` breaking `associateBy`/`associateWith`/`zip(R)`; `<T, C : Iterable<T>> C.onEach` crashes on `IntRange`; `IntRange`/`LongRange` accessed through `ClosedRange`/`OpenEndRange` fail with `ClassCastException`; `sortedBy`/`binarySearch` miss `nullaware`; `PrimitiveIterableInterface.kt:6, 30` passes wrong clazz and casts primitives as `RuntimeValue`; `Byte` is omitted from `Comparable` (`ExecutionEnvironment.kt:212`).
9. `LazyBox` (`LazyValue.kt:18-24`): retains `initializer` forever after initialization (pinning `Interpreter`) and has no reentrancy/cycle guard.
10. `DataType.kt:469-474`: `FunctionType.isAssignableFrom` checks parameter types covariantly instead of contravariantly.
11. `Parser.kt:2622, 2701`: `data class` and `object` re-parse synthetic source text starting at `index = 0`; `object Foo` remains instantiable via `Foo()`.
12. `TypeNodeExtension.kt:47` (discovered in Phase 0 storage fixtures): substituting a `FunctionTypeNode` into a generic class type parameter (e.g. `Pair<() -> Int, () -> Int>`) throws `IllegalArgumentException: function type node should be a FunctionTypeNode instance`.
13. `Parser.kt:2083, 2064, 2255, 2462` (discovered in Phase 0 storage fixtures): `functionValueParameter()` greedily consumes soft keywords (`data`, `open`, `override`, etc.) even when followed by `:` (breaking valid Kotlin like `fun checksum(data: MutableList<Int>)`), and throws `ParseException` with `position = null` so `Parser.script()` surfaces an unrelated earlier `furthestFailure`.
14. `Lexer.kt:149-158`: `readBlockComment()` loops forever / crashes on unterminated `/*` and does not support nested block comments `/* /* */ */`.
15. `Aggregates.kt:23-52`: `NumberAggregates.numbers()` eagerly materializes ranges (`(1..1_000_000_000).sum()` / `average()`) into one or two full `ArrayList`s in 0 steps.

### 2.4 Hot-Path Allocation Opportunities (Preserve & Improve Without Regressions)
- Every `BlockNode.eval()` / scope allocates a `SymbolTable` with 14 eager maps (including SA-only and root-only maps) and `statements.map { ... }.lastOrNull()`.
- `PrimitiveValue` calls `symbolTable.findScope(0)` on every primitive allocation instead of using cached `symbolTable.rootScope`.
- `NumberValue.compareTo` allocates `Pair<Number, Number>` on every `<`/`>`/`<=`/`>=`; unary `-2.5` allocates 3 values (`IntValue(0)`, result, `signedLiteral`).
- `ExecutionEnvironment` + `Interpreter` MUST preserve `IntValue.literal`, `LongValue.literal`, `DoubleValue.literal`, `DoubleValue.definition`, `literalsRead`, `reset()`, and Wasm 2.4.21 workarounds (`NumberValue.kt:17-18`, `DataType.kt:143-145`).

### 2.5 Documentation & Manifest Verification
- `doc/usermanual/Language.adoc` and `doc/usermanual/Security.adoc` are inherited upstream Kotlite docs and substantially stale (`README.md` also still says JVM & Wasm only, contradicting `build.gradle.kts` which declares Linux/Windows/macOS/iOS native targets).
- `doc/design/kotl-manifest.example.yaml` SHA-256 (`c6294864a850e2c6befa3a1aefbbb473633f1478c5576b130231ab05bb93326c`) and byte spans (`18..62`, `64..137`) were verified programmatically against the exact section 3 `geometry` snippet (138 bytes, LF endings, trailing newline) — exact byte-for-byte match.

---

## 3. Phase Status & Roadmap

| Phase | Status | Summary / Exit Gate |
|---|---|---|
| Spec & Reconciliation | **Done** (`50dc326` + XMM addendum) | Spec, schema, example, and `progress.md` committed; Post-MVP XMM addendum added to spec and dittoSPACE roadmap (`extreme-memory-management-xmm`); all `KOTL-MEM` renamed to `KOTL-XMM` |
| Phase 0 · Baseline | **Done** | `README.md` updated; reusable 10-category corpus (`BehaviorCorpusTest`: 142 stdlib tests across JVM/Wasm/mingwX64); 856-entry `operation-inventory.yaml` with drift check; 12-stage JVM/Wasm 5-process benchmarks + isolated minimal/full Wasm sizes (`204,042` / `295,740` gzip-9 bytes); independent review findings resolved; zero production changes |
| Phase 1 · Host Controls | **Next** | 1A authority snapshot + leak fixes, 1B root invocation/quotas/frontend limits, 1C bypass closures & metered stdlib, 1D `SandboxPolicy` + migration + Security.adoc, benchmarks + review |
| Phase 2 · Shared Frontend | Pending | `CheckedProgram` handoff, versioned public tooling API + separate consumer test, module mode (packages/imports/visibility/forward refs), `core-1` feature registry, extended `literalsRead` + negative deps, benchmarks + review |
| Phase 3 · Language Packs | Pending | 3A Numbers, 3B Storage/Arrays, 3C Declarations, 3D Expressions, 3E Later parity, generated feature matrix, benchmarks + review |
| Phase 4 · Source Ecosystem | Pending | `:source-index` + `:kotl-gradle-plugin`, strict YAML 1.2 + Draft 2020-12 validator, manifest generation + `scopeSha256`/`graphSha256`, publisher verification, TestKit matrix (offline, config cache, locking, all 9 fixtures), review |
| Phase 5 · Native Prototype | Pending | `:compiler`, `:compiler-embedded`, `:board-pico`, typed IR + safe C11 emission + desktop C harness (GCC/Clang + differential tests) + Pico SDK build/size audit (note: physical RP2040 / `arm-none-eabi-gcc` availability documented explicitly), review |
| Phase 6 · Storage Verifier | Pending | 6A closed calls/frames, 6B aliases/captures/retention/checked arithmetic, 6C independent plan validator + post-link ELF/map/stack verifier, negative fixture suite, review |
| Phase 7 · Library Lowering | Pending | Versioned stdlib operation registry, caller-owned returns/extensions/generics/closures, zero-heap sequence pipeline fusion, sensor app from Maven sources JAR, simulator vs desktop C traces, review |
| Phase 8 · RP2040 Qualification | Pending | Unified RP2040 profile, GPIO/ADC/time simulator traces (0/3/4/8/64), app-only vs whole-image ledger, matched C baselines, explicit non-auto flash action, locked offline reproducibility, record hardware validation status, review |
| Phase 9 · Further Targets | Pending | RP2350 Arm profile + evidence, named ESP32/ESP-IDF component profile (app-only scope with named SDK exclusions), final release checklist audit, review |

---

## 4. Architectural Decisions & Deviations Log

- **AD-001 (2026-12-20)**: Preserve all YAML files (manifest, schema, operation inventory, fixtures, CI configs we author) with explicit `---` start, `...` end, LF line endings (`2e 2e 2e 0a`).
- **AD-002 (2026-12-20)**: Keep existing `com.sunnychung.lib.multiplatform.kotlite.*` package names and public `ExecutionLimits(steps, callDepth)` / `KotliteInterpreter(...)` entry points intact for ABI compatibility while introducing versioned `SandboxPolicy` and tooling APIs alongside them.
- **AD-003 (2026-12-20)**: In Phase 0, add standalone-only `:benchmarks`, `:benchmarks:wasm-minimal`, and `:benchmarks:wasm-full` gated by `if (gradle.parent == null)` in `settings.gradle.kts` so benchmark dependencies, Wasm executable targets, and harness code never bloat `:interpreter` or `:stdlib` published artifacts or interfere with `includeBuild` consumers.
- **AD-004 (2026-12-20)**: Per user direction, Extreme Memory Management (XMM — `reclaim`, `borrow`, `surrender`, scoped `surrender`, explicitness flags, `memory:` metadata extension) is tracked on the **Post-MVP Roadmap** (both in `Kotl-design-and-implementation-plan.md` and dittoSPACE `kotl` roadmap `extreme-memory-management-xmm`), not MVP Phases 0–9, while all memory diagnostic codes use `KOTL-XMM-*` throughout.

### Phase 0 Independent Review Summary (All Resolved)
Independent `research` subagent reviewed all Phase 0 artifacts against the specification and caught:
1. `settings.gradle.kts` included `:benchmarks` unconditionally (would break `includeBuild` consumers) -> fixed with `if (gradle.parent == null)`.
2. Full-host Wasm size previously measured `:benchmarks` (including harness) -> added isolated `:benchmarks:wasm-full` (`295,740` gzip-9 bytes vs `300,117` before).
3. `OperationInventoryMain.kt` missed `ClassDefinition` member functions, constructible constructors, primitive `Comparable.compareTo`, and interpreter intrinsics, and misclassified 10 dangerous stdlib operations -> fixed (856 live introspected operations, `deny-or-isolate=6`, `needs-metering=472`, `needs-precharge=140`, `needs-output-cap=3`, `needs-sanitization=1`, `safe-bounded=234`).
4. `BehaviorFixtureRunner.kt` had dead catch/assertion branches, didn't verify `coldEquivalentSource` equality directly, and didn't cover `programGlobals` / `reset(ast, env)` switching -> fixed; added unified CAD parametric plate and 3 storage/aliasing/closure baseline fixtures across 10 `@Test` methods.
5. `BenchmarkWorkloads.kt` conflated `init`/`prepare`/`parse`/`analyze`/`reset` stages, didn't wire `CadEventSink`, and hardcoded `Locale` -> split into 12 isolated stages, wired `CadEventSink` (asserting 8 events/run), used `Locale.ROOT`, bumped JVM warmup to 50, added per-process `allocBytes` medians, and added `inputs.file` + `mustRunAfter` on `:benchmarks:jvmTest`.

---

## 5. Next Actionable Steps

1. Commit Phase 0 cleanly (spec XMM update + Phase 0 baseline corpus, inventory, benchmarks, README, and `progress.md`).
2. Begin **Phase 1 · Make the sandbox policy explicit**:
   - **1A · Freeze authority**: Add `SandboxPolicy` (immutable versioned policy with `defaults()`, `trusted()`, `narrow { ... }`, deterministic policy/environment fingerprint), `ExecutionEnvironment.sandboxed(policy) { ... }` and `ExecutionEnvironment.trusted(...)`, fix all 6 cross-program/singleton/filter isolation bugs (`GlobalProperty` per-interpreter binding, copy-on-register `ExtensionProperty` descriptors, `forProgram()` narrowing & cache invalidation, filtering `ProvidedClassDefinition.functions`/constructors/primitive `compareTo`/hidden types, run-epoch handle revocation across `reset`).
   - **1B · Bound execution**: Add `ExecutionInvocation` root context (monotonic deadline, cancellation token, sticky irrevocable abort, saturating/prevalidated arithmetic for steps, host bulk work units, call depth including constructors & callbacks, output bytes, cumulative logical allocation bytes + per-value caps), bounded host check cache & concurrent-check admission limiter, frontend budgets (bytes, tokens, nesting, declarations, AST nodes, inference work) in `Lexer`/`Parser`/`SemanticAnalyzer`, validated safe call-depth defaults on JVM/Wasm/mingwX64.
   - **1C · Close bypasses**: Sticky abort skips user `finally` in `TryNode.eval()`, exclude `NormalControlFlowException` & host `Error`s from `catch (Throwable)`, sanitize `Throwable.name`, fix `ForNode`/`repeat`/`LambdaLiteralNode` step bypasses, fix recursive constructor `callDepth`, save/restore `providedCallPosition`, meter `SequenceValue` & `NumberAggregates` & generated `PrimitiveIterable`/`Iterable`/`List` views in `:stdlib-generator`, precharge allocating ops (`List(n)`, `MutableList(n)`, `ByteArray.copyOf`, `String.repeat`/`padStart`/`padEnd`/`replace`/`prependIndent`, collection growth), cap `IOLibModule` output, deny `Regex` in default sandboxed policy, fix `LazyBox` cycle guard & clear initializer, enforce invocation context on `equals`/`hashCode`/`toString`/`compareTo` reentry.
   - **1D · Migrate & Verify**: Keep `ExecutionLimits(steps, callDepth)` & `NONE` ABI-compatible, add host-visible diagnostic hook (no stdout printing) for implicit unlimited use, update `doc/usermanual/Security.adoc`, implement all 8 negative sandbox tests across JVM/Wasm/mingwX64, re-run benchmarks + Wasm size checks + operation inventory + independent review, commit, and update `progress.md`.
