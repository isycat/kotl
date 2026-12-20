# Kotl design and implementation plan

**Engineering handoff** · 20 December 2026 · [isycat/kotl at 3ddf986](https://github.com/isycat/kotl/tree/3ddf986e9cbc071bc01de1f90daff448c87bcd7c)

Kotl should remain a lightweight, sandboxed Kotlin interpreter as it gains a firmware compiler. Every embedded program must also work in the interpreter under equivalent bindings. The host controls authority, and the target determines how resource limits are enforced.

The first section is proposed README copy. The remaining sections specify the design, delivery gates and compatibility format. The firmware backend and new Gradle APIs are proposals.

## Contents

1. [Project description](#project-description)
2. [Language and runtime design](#language-and-runtime-design)
3. [Source dependencies and compatibility](#source-dependencies-and-compatibility)
4. [Phased implementation plan](#phased-implementation-plan)
5. [YAML manifest example](#yaml-manifest-example)
6. [YAML manifest schema](#yaml-manifest-schema)
7. [Addendum — Extreme Memory Management (XMM)](#addendum--extreme-memory-management-xmm)

---

## Project description

Kotl is a small, statically checked subset of Kotlin for sandboxed scripting inside an application. The application chooses which operations a script can perform. Script authors use familiar Kotlin functions, classes, lambdas, null safety and collections.

dittoCAD uses Kotl to evaluate designs in the app. A host can prepare its library once, check a script and run it repeatedly as inputs change. Keeping that edit–run cycle fast, including in a browser, is a core design constraint.

### What Kotl is for

- **Give users a familiar scripting language.** Prefer Kotlin syntax and standard library names. Document differences and report unsupported code at its source.
- **Keep the host in control.** Expose selected functions, properties and types. A script gets no ambient access to the host classpath, filesystem or network.
- **Keep execution lightweight.** Share checked libraries, keep each program's state separate and avoid paying for optional features in the common path.
- **Make behavior portable.** The interpreter defines how Kotl programs behave. The proposed embedded compiler must run the same code under stricter resource constraints.

Kotl does not promise to compile every Kotlin program or load arbitrary JVM libraries. A host binding can grant substantial authority. Install only the operations a script needs.

### Run a script in a host

The current API retains the original Kotlite package names. This example uses the base environment and explicit evaluation limits.

```kotlin
import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionLimits
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue

fun checkScript() {
    val env = ExecutionEnvironment(
        limits = ExecutionLimits(steps = 10_000, callDepth = 32)
    )
    val program = KotliteInterpreter(
        filename = "area.kts",
        code = """
            fun area(width: Int, height: Int) = width * height
            area(6, 7)
        """.trimIndent(),
        executionEnvironment = env
    )
    check((program.eval() as IntValue).value == 42)
}
```

**Before accepting untrusted scripts**, review all installed modules, including work delegated to the host. Today the default execution limits are effectively unlimited. The two settings above limit evaluated nodes and nested calls. They do not cap parsing, memory, wall time or the cost of a single host call. Use an independently terminable, resource-limited worker or process when the threat model requires hard isolation.

### Current implementation

The Gradle build contains `:interpreter`, `:stdlib` and `:stdlib-generator`. The interpreter and library declare JVM, Wasm/JS, Linux x64 and Arm64, Windows x64, macOS x64 and Arm64, iOS Arm64 and Arm64 simulator targets. These targets run the interpreter. See the [interpreter build](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/build.gradle.kts) and [library build](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/build.gradle.kts) for the exact matrix.

Run the JVM and standalone V8 tests with the Gradle wrapper.

```sh
./gradlew :interpreter:jvmTest :interpreter:wasmJsD8Test :stdlib:jvmTest :stdlib:wasmJsD8Test
```

CI also runs `./gradlew check --parallel -PCICD=GitHubActions` on Linux, Windows and macOS. Target availability depends on the build host.

### Proposed work

The [design](#language-and-runtime-design) and [implementation plan](#phased-implementation-plan) describe stronger resource controls, compatible Kotlin source dependencies from Maven repositories and a Gradle target for compiling firmware for RP2040, RP2350 and ESP32 devices. These features are proposals. There is no MCU backend in this revision.

The aim is to run a program against simulated devices through the interpreter, then compile it with bounded storage and link only the code it needs. Firmware authors should not have to learn a second language or a memory-management API.

### Origins

Kotl is a fork of [Kotlite](https://github.com/sunny-chung/kotlite) by Sunny Chung, under the [MIT license](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/LICENSE). The [inherited manual](https://github.com/isycat/kotl/tree/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/doc/usermanual) and [upstream documentation](https://sunny-chung.github.io/kotlite/) describe an earlier feature set. Some differences, especially language features, supported hosts and execution limits, are substantial. Consult the fork's [interpreter tests](https://github.com/isycat/kotl/tree/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonTest/kotlin/com/sunnychung/lib/multiplatform/kotlite/test) and [standard library tests](https://github.com/isycat/kotl/tree/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/src/commonTest/kotlin) for current examples.

---

## Language and runtime design

### Decision

Keep Kotl a small, sandboxed Kotlin scripting language. Add firmware compilation as a Gradle target of that language. A device build may reject a program that needs more memory, authority or platform support than the target offers. **It must never accept a language feature that the interpreter cannot execute.** Every supported device operation needs a corresponding interpreter binding, which may be a deterministic simulation.

The first useful release should let a developer test a sensor loop in a JVM or browser host, consume an ordinary Kotlin source library without its author's involvement and compile the same program for an RP2040. The release must also leave a dittoCAD user free to edit a number and immediately rerun an already checked script. A dependency resolver, whole-program analysis and a C toolchain have no place in that edit path.

This document uses **must** for release conditions and **proposed** for changeable API names, thresholds and staging. Section 1 describes the inspected revision. Everything after it is design work. Code using new APIs is illustrative.

| Reader | Start here |
|---|---|
| Embedding Kotl in an app | [Policy](#3-policy-and-targets), [interpreter](#4-interpreter-and-sandbox) |
| Extending the language | [Shared semantics](#2-language-contract), [frontend](#5-frontend-and-language-work) |
| Building or publishing libraries | [Source dependencies](#6-source-dependencies) and [metadata](#source-dependencies-and-compatibility) |
| Building firmware | [Native compilation](#7-native-compilation), [storage](#8-storage-and-lifetimes), [board support](#9-board-support-and-simulation) |
| Reviewing a release | [Performance](#10-performance-and-evidence) and [release gates](#release-checklist) |

### 1. Baseline and constraints

The current [settings](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/settings.gradle.kts) include three projects. [`:interpreter`](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/build.gradle.kts) and [`:stdlib`](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/build.gradle.kts) run on JVM, Wasm/JS and selected Kotlin/Native hosts. `:stdlib-generator` generates Kotlin delegations from [headers](https://github.com/isycat/kotl/tree/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/src/kotlinheader). Some operations are implemented by hand, including [lazy sequences](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/stdlib/collections/SequenceValue.kt). Host Kotlin/Native support says nothing about a bare-metal runtime.

| Existing implementation | Consequence for the design |
|---|---|
| [Kotlite.kt][entry] parses a script, calls `SemanticAnalyzer.analyze()`, then gives the same tree to `Interpreter`. | Add a checked-program boundary here. Keep the existing convenience function and script-result behavior. |
| [ExecutionEnvironment][env] registers the base library and filters host declarations. `forProgram()` reuses prepared built-ins and copies mappings into a program environment. | Share immutable definitions across compatible programs. Never share mutable program globals, callback captures or budgets. |
| [ExecutionLimits][limits] defaults to `Long.MAX_VALUE` steps and `Int.MAX_VALUE` call depth. [Interpreter][interp] counts nodes and active calls, rethrows limit failures ahead of script catches and supports `reset`. | Preserve explicit host control. Add a sandbox preset and migrate defaults deliberately. The existing controls do not bound native operations, memory or frontend work. |
| The [analyzer][sem] exposes `literalsRead`. [Embedding tests][embedding] cover changing literals, positions, fresh program state, shared libraries and execution limits. | A value used to select an overload, fold a constant or size storage is a dependency of the decision. Reusing the wrong decision is a correctness bug. |
| [Parser][parser], analyzer and tests already support lambdas, extension properties, data classes, objects, delegation, destructuring, some smart casts and sealed declarations. | Keep these. Sealed syntax alone does not give a closed hierarchy or exhaustive `when` checking. Do not copy the inherited feature table into a new specification. |
| The [installed modules][modules] delegate work to host implementations, including regular expressions, text and collections. | A cheap AST call can trigger expensive work or callbacks. An instruction counter alone cannot isolate hostile code. |

The old [security notes](https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/doc/usermanual/Security.adoc) still describe an earlier runtime. Replace their resource section when the defaults change. Do not describe a proposed control as protection delivered today.

### 2. Language contract

1. **One source language.** A construct enters the supported set only with parsing, analysis, interpreter behavior, diagnostics and conformance tests. Host-specific functionality enters through explicit bindings. No compiler-only keywords, alternate collection types, ownership syntax or required annotations.
2. **Preserve Kotlin behavior within the supported subset.** Explicitly record differences in overload selection, evaluation order, numeric operations, nullability, identity, equality, delegation, mutation, errors and initialization. Reject an unsupported case rather than silently reinterpret it. An interpreter bug is fixed with a regression test on both paths.
3. **Scope the equivalence claim.** For identical inputs, binding results and scheduled events, supported executions must agree on values, effects, failure points and observable order. Wall time, physical addresses, interpreter step counts and the cost of representation are outside this comparison. Give hardware timing, nondeterminism and floating-point exceptions an explicit contract before admitting them.
4. **No ambient authority.** A dependency, import, profile or manifest cannot grant a capability. A library executes under its caller's restrictions. The application owns the grants.
5. **No hidden memory API.** The compiler chooses storage. A failed proof produces a diagnostic with the escape path, bound or missing contract. A user annotation cannot assert away a failed check.
6. **Keep the default interpreter small.** A host that evaluates a single script needs no Gradle, Maven client, embedded IR, proof machinery, platform SDKs or native compiler.

Out of scope for the first release are binary compatibility with arbitrary Kotlin libraries, Java source compilation, dynamic class loading, arbitrary reflection, raw memory access from scripts, transparent compiler plugins, a scheduler for unrestricted concurrency and a hard real-time guarantee. The first target assumes a single cooperative application thread. Reentrant callbacks and asynchronous device access require separately verified contracts.

#### A program to keep working

This proposed application uses one ordinary source function and two target bindings. The same file is used by simulation and firmware. `readAdc` and `writeLed` are supplied by the selected board library.

```kotlin
fun countAbove(samples: IntArray, threshold: Int): Int =
    samples.asSequence().filter { it > threshold }.take(8).count()

fun main() {
    val samples = IntArray(64)
    while (true) {
        for (i in 0 until samples.size) samples[i] = readAdc()
        writeLed(countAbove(samples, 2048) >= 4)
    }
}
```

A simulator can stop after a scripted number of writes. A trusted firmware image can run indefinitely. For this call site a compiler should plan storage for 64 integers, eliminate temporary pipeline objects and stop the filter after the eighth match. The loop must still perform all 64 ADC reads. Moving input reads into the short-circuiting pipeline would change observable behavior. Add a second test with a predicate that increments a counter.

### 3. Policy and targets

Use four independent concepts. The resolved policy is immutable, versioned and printed by a diagnostic task.

| Concept | Authority | Examples |
|---|---|---|
| Supported features | Language version, implementation and target intersect | Unsigned operations, floating point, exceptions, recursion |
| Capabilities | Explicit host registration or board binding set, narrowed by consumer policy | Geometry, GPIO pins, clock, output channel |
| Resource ceilings | Host or board maximum, narrowed by application and current invocation | Step count, nesting, stack, static bytes, output |
| Enforcement | Target implements a check, produces evidence, or rejects | Runtime meter, verified bound, guard with defined failure |

A chip description provides memory regions and ABI. A board profile subtracts only reservations owned outside the application, such as bootloader, radio, system task and SDK buffers. Assign ownership of each stack and interrupt reserve explicitly. An application-owned reservation stays in the application ledger and is never subtracted again as overhead. A deployment chooses its remaining budget. A board name alone cannot determine a safe stack size. Per-field precedence is intersection for sets and minimum for like units. A child cannot widen a parent. Distinguish inherit, finite and explicitly unlimited. Reject negative, overflowing and conflicting options, unknown feature IDs and unsupported enforcement modes at configuration time.

**Proposed configuration**, with intentionally illustrative limits and DSL names.

```kotlin
kotl {
    embedded {
        rp2040 {
            limits {
                stackBytes = 8 * 1024
                applicationRamBytes = 128 * 1024
            }
            features {
                recursion = false
                exceptions = false
            }
        }
    }
}
```

Here `applicationRamBytes` includes the application stack allotment. The smaller stack limit is a sublimit. The configuration must fit each linker region after board reservations. Never add nested totals twice. Store resolved policy, versions, enforcement decisions and their origins in the build report.

| Question | Sandboxed interpreter | Trusted simulation | Embedded release |
|---|---|---|---|
| Can a loop run forever? | Finite budget and cancellation | Harness chooses event/time budget | Yes, if resources are bounded |
| How deep can calls go? | Logical depth and host-safe ceiling | Host ceiling plus target validation | Bound actual bytes on every stack |
| How is allocation controlled? | Precharge logical quotas and isolate as needed | Check the target plan separately from host usage | Static storage, verified reusable frames, no implicit heap |
| Who provides devices? | No implicit devices | Registered fakes | Explicit ABI wrappers and SDK |
| Can counters disappear? | Only in explicitly trusted mode, subject to enclosing budget | Only where host policy permits | No step counter unless requested and supported |
| What does failure mean? | Abort this invocation, report to host | Record outcome and stop harness | Defined target failure or build rejection |

A bounds or null check may disappear only when its condition is proven. Kotlin integer wrapping, narrowing and shifts are language semantics. A switch cannot make them undefined. Disabling exceptions rejects unsupported reachable exception behavior. It cannot turn a caught failure into an unchecked native access. Watchdogs cover liveness at the system level and cannot replace memory safety.

### 4. Interpreter and sandbox

#### Threat model

Treat the script, literal updates, input data, source dependencies and their metadata as untrusted. Trust the embedding application, reviewed adapters, compiler distribution, chosen build scripts and configured toolchain. Distinguish a cooperative in-process resource budget from containment of a malicious program. A synchronous host function can block without consulting the meter. If hard limits are required, run evaluation and potentially parsing in a separately terminable execution context with relevant OS or platform limits. A browser worker gives a termination boundary but does not by itself establish a hard per-script memory ceiling.

#### Authority and data flow

- Resolve fully qualified names, aliases, star imports, extension receivers, method references and generated calls against the same filtered namespace. Names cannot escape into the JVM classpath, browser globals, dynamic libraries, a network resolver or filesystem.
- Filter members, constructors, accessors, operators, globals and returned objects as well as top-level registration. Reject a visible signature that exposes a hidden host type without an approved wrapper. Keep opaque handles scoped to a program and validate their lifetime on use. Do not return raw host objects.
- Freeze a snapshot before analysis. Key checked results by the allowed symbol surface and binding contracts. A privileged plan must fail to bind under a narrower policy. Keep per-run values, counters and mutable library state out of shared caches. Revocation invalidates handles and pending callbacks.
- A binding declares provided symbols, permitted effects, value conversion, cost model, callback behavior and cancellation support. Examples of effects include reading a named input, writing a pin and appending to a bounded output. Metadata describes needs. Only the trusted host supplies the actual operations.
- Treat calls back through `equals`, `hashCode`, `compareTo`, `toString`, getters, delegates, iterators and callbacks as user execution. This includes host logging, sorting and map lookup. Prefer a bounded value snapshot for results. Reentry without a valid invocation context is forbidden.

#### Execution limits and migration

Preserve the current public `ExecutionLimits(steps, callDepth)` entry point and explicit `NONE` for trusted hosts. Introduce a versioned host policy for additional fields instead of silently changing a public data class constructor and its generated ABI. Keep the old entry point as an adapter. Document exactly which fields it supplies and how they intersect with host ceilings. Benchmark before picking shipped numbers.

1. Add `Sandboxed` and `Trusted` host factories. The sandboxed factory requires finite defaults, a small module set and reviewed adapters. A caller may narrow a preset. Only the root host can deliberately opt into a broader trusted policy.
2. In a transition release, preserve the current no-argument behavior, publish a migration notice and provide a host-visible diagnostic for implicit unlimited use. No printing from inside the library.
3. In the next announced breaking release, make the no-argument environment finite. Preserve an explicit trusted configuration. Pin exact defaults per supported runtime in tests, including their maximum safe call depth. A trusted caller may disable a logical meter, but cannot override a parent or make a physically unsafe stack safe.

| Resource | Proposed unit and charge point | Failure case to test |
|---|---|---|
| Source and analysis | Bytes, tokens, nesting, declarations, AST nodes, candidate and inference work before expansion | Deep syntax and overload explosion stop before host stack exhaustion |
| Evaluation | Existing evaluated-node steps plus separately versioned bulk work units | One host-backed operation cannot hide an unbounded traversal |
| Calls | Active script calls, callback reentry and independent evaluator nesting guard | Recursive getters and deep expressions cannot overflow the host |
| Allocation | Cumulative logical bytes requested per invocation, plus per-value length and persistent-state caps | Oversized array, huge string, collection growth and accumulated small objects |
| Output | Encoded bytes, events and queued callbacks before enqueue | Printing, diagnostics and callback storms stay bounded |
| Cancellation | Monotonic deadline and cancellation token checked at controlled intervals and host boundaries | Timeout in library iteration, callback or non-returning host adapter |

Use saturating or prevalidated arithmetic. For `n` elements at width `w` and header `h`, first reject invalid factors and `remaining < h`, then require `n <= (remaining - h) / w` before allocating. Account for transient growth, copying, boxing and encoding. A logical allocation quota is deliberately conservative. It cannot claim to measure exact retained host memory or GC overhead. Long-lived host storage needs a separate live quota and an explicit release policy.

Limit active checks, queued invocations, cache bytes and retained program state per host and per tenant. Admission covers decompression, indexing and cache misses before evaluation starts. Reserve space before constructing a checked result, account for pinned entries, evict unpinned entries under a bounded policy and reject new work if the budget cannot be met. Repeated distinct small scripts must not grow an unbounded cache. Never trust a tenant-provided cache key.

#### Example host configuration

The proposed API keeps trusted configuration outside the script. These numbers illustrate units and precedence. They are not recommended defaults.

```kotlin
val policy = SandboxPolicy.defaults().narrow {
    steps = 500_000L
    callDepth = 48
    allocationBytes = 2L * 1024 * 1024
    outputBytes = 8_192
}
val library = ExecutionEnvironment.sandboxed(policy) {
    install(approvedGeometry)
}
val program = library.forProgram()
```

If the root ceiling is 200,000 steps, the request for 500,000 still yields 200,000. The host can inspect the effective policy before accepting a script. A Gradle-selected interpreter profile declares the maximum compiled support and names allowed binding contracts. A consuming environment may narrow that profile at runtime. It cannot grant an absent operation through a property, import or metadata file.

#### Metering without a slow common path

Create one invocation object per top-level run. Share its remaining budget, abort state and deadline across nested evaluation, lazy iteration and synchronous callbacks. An asynchronously retained callback needs a bounded owner, revocation and an explicit host event budget. Forbid scheduling an unmetered continuation. A new top-level run may replenish per-run counters only after the previous invocation is closed. `reset` must not launder a nested budget.

Precharge operations with known costs. For data-dependent operations, iterate in bounded chunks and charge per input consumed, including skipped elements. A terminal call such as `generateSequence { 1 }.filter { false }.take(1).firstOrNull()` can do infinite work while emitting nothing. Use metered implementations or deny a binding in the sandbox if cost cannot be interrupted or bounded. Regex engines, large sorts, native parsing and output deserve specific review. Include generated delegations and handwritten functions in the same inventory.

A limit violation sets an irrevocable aborted flag. No user catch, return in `finally`, host exception adapter, recursive callback or reset may convert it to success. Stop user execution on abort, including further user cleanup. Release host-owned resources in trusted, bounded cleanup, then return a structured host diagnostic. Ordinary language exceptions still run normal `finally` semantics. Existing tests for uncatchable limits are a starting point, not evidence for every exit path.

Keep the evaluator synchronous. Compute binding adapters and numeric operations during checking, reuse prepared built-ins, avoid per-node allocation, and batch expensive clock reads with a documented polling bound. Dispatch to trusted or metered bulk implementations at binding time. Do not duplicate the whole evaluator to shave a branch without measurements. Instrumented and uninstrumented paths must pass the same semantic corpus below the limits.

### 5. Frontend and language work

#### Keep two paths through one frontend

| Stage | Live script | Library or firmware build |
|---|---|---|
| Input | Existing script and explicit environment | Source graph, stable module IDs, files and profile |
| Parsing | Preserve the script grammar and last-expression result | Index headers, imports, declarations and body ranges |
| Resolution | Current interpreter path with cached bindings | Module visibility, cross-file resolution and reachable bodies |
| Checked output | Existing analyzed tree and a lightweight view | Same semantics plus typed facts and dependencies |
| Consumer | Immediate interpretation | Interpretation, simulation or separate native lowering |

First introduce an internal `CheckedProgram` view in `:interpreter`. Retain the public `KotliteInterpreter` factory, AST positions and `reset` behavior. Record resolved declaration IDs, types, implicit calls, substitutions, dispatch candidates, captures, literal dependencies and a fingerprint of the environment. Avoid attaching heavyweight analysis structures to every node. Let build-only visitors request side tables. Never serialize host closures, raw host objects or mutable symbol tables.

Keep the implementation internal. A separate Gradle module cannot consume Kotlin `internal` declarations. Expose a narrow, explicitly versioned public tooling interface in `:interpreter` for the JVM compiler. Let the in-module adapter export immutable records and IDs, with a compatibility test using a separately compiled consumer and no friend-module privileges. Do not expose mutable AST or symbol-table objects through that interface. Extract a shared frontend module only after tracing dependencies on `RuntimeValue`, `ExecutionEnvironment` and mutating analyzer state. Keep the interpreter independent of that build-time compiler. No forced IR construction, Gradle scanning or on-disk manifest write during live evaluation. Every artifact-producing Kotl compilation emits metadata. An in-memory interpreter check exposes equivalent facts on demand without filesystem access.

Use a separate module compilation mode for ordinary `.kt` files. Resolve declarations before bodies, declarations in a dependency cycle as a group, and top-level initialization according to the supported Kotlin rules. Preserve lexical scope, `internal` module boundaries, file-private declarations, shadowing and ambiguity. Reject a cycle when initialization order or recursive inference cannot be determined. Do not concatenate dependency files into one script. A firmware application has a single approved `main` entry plus declared callbacks. Keep the existing script API and return value for hosts.

#### Fast reruns

Base cache identity on module identity, canonical file identity, grammar and compiler version, structural source, classpath and overload candidates, registry snapshot and relevant policy. Retain the existing fast in-memory path for an unchanged script. A literal edit may reuse a tree only if the host can map the new literal to the original source safely, its token shape and type remain valid, and no dependent decision changes. Recheck if the sign, suffix, range, offsets or parse boundaries may differ.

For example, changing a threshold from 20 to 21 can be a cheap rerun. Changing `const val N = 64` to 65 must invalidate any folded code, array bound, call specialization and downstream RAM certificate that used it. Track dependencies per file and literal, including additional reads performed by optimizers. When uncertain, reanalyze. Test repeated edits against clean parses and ensure line/column reporting stays correct after edits.

#### Feature backlog

Restore familiar APIs in the interpreter first. The table gives order within a track. A separate [plan](#phased-implementation-plan) sequences the work across tracks.

| Work | Required semantics and tests | Scope |
|---|---|---|
| Numeric and binary support | `Short`, `Float`, unsigned widths, hex/binary, legal suffixes, separators, conversions, shifts, bitwise operations. Test mixed operands, expected types, range errors, signed minima, overflow, NaN and signed zero. | First device track |
| Arrays | All primitive families including unsigned, `Array<T>`, factories and nullable elements. Native host backing where safe, exact bounds, identity, aliasing, initializer order and equality. Meter before allocation. | Start with `IntArray`, retain `ByteArray` |
| Modules | Packages, imports and aliases, visibility, forward references, `const val` and `typealias`. Preserve deterministic overload sets and precise source spans. | Source dependency prerequisite |
| Hardware abstractions | Interface properties and default methods, companion objects, backing fields, secondary constructors, `lateinit`, sealed and enum exhaustiveness. Reject conflicting defaults and use before initialization. | Prioritize interfaces and closed hierarchies |
| Idiomatic calls | Implicit lambda labels, labelled loops, `invoke`, `inc`, `dec`, spread, function interfaces, overloaded references. Evaluate an indexed receiver and index exactly once on update. | Stage by compatibility impact |
| Static specialization | `tailrec`, `inline`, `crossinline`, `noinline`, `reified`, value classes and variance. Validate restrictions, non-local returns and boxing. Respect type information at each call. | Optional for initial firmware |
| Library depth | Specialized arrays, collections, builders, bounded strings, ranges, `Result` and durations. Reuse existing sequence APIs. | Add operations against real programs |
| Advanced features | Suspension, `sequence { yield(...) }`, general asynchronous execution, reflection and annotation processors. | Deferred. No global change to synchronous evaluation. |

Resolve primitive arithmetic once where possible. Retain a correct fallback for runtime-dependent dispatch and custom numeric types in host embeddings. Do not implement mixed arithmetic through a growing chain of type checks on every addition. Explicit `inline` is a language feature. Internal inlining is an optimization available without that keyword. Tail-call elimination must still meter progress.

For each addition, add positive and negative parser tests, semantic tests, execution tests, diagnostics and the corresponding feature registry entry. Generate the supported-feature table from these fixtures. An existing Kotlin library that uses unsupported syntax must receive a precise result, never accidental reinterpretation as another Kotlin expression.

#### Standard library contracts

Reuse `:stdlib-generator` and the existing [headers](https://github.com/isycat/kotl/tree/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/src/kotlinheader) for signatures where practical. Attach a stable ID to each overload, including extension and dispatch receivers. Give handwritten implementations the same registry. Each approved operation needs interpreter behavior, effects, work and output bounds, retention rules, permitted failure modes and, if available, native lowering. Keep authority-granting details in separately reviewed host or SDK adapters. Ordinary libraries cannot self-declare trusted effects.

| Example | What the implementation must know |
|---|---|
| `Iterable.map` | One result per input if successful. Result objects can retain input references. The lambda can escape values or make calls. |
| `Iterable.filter` | At most the input count, but an eager result is observable before the next operation. |
| `Sequence.map` | Lazy. The sequence retains the source and transform, including captures. |
| `Sequence.take(n)` | For valid `n`, bounds output. It does not bound the number of upstream attempts after filtering. |
| `distinct`, `sorted`, `windowed` | Charge keys, comparison work, materialization, window buffers and output copies as applicable. |
| `firstOrNull`, `let`, `also` | Model aliases and callback effects, including an escaped receiver. |
| `StringBuilder(capacity)` and `ArrayList(capacity)` | Initial capacity is a hint. It is never a proof of maximum occupancy. |
| `readAdc`, `writeLed` | Explicit effect, ABI, ordering, execution context, stack bound and simulator behavior. |

Do not silently fuse eager `filter().map()` into one pass. A throwing or stateful transform can observe the change in order. Fuse lazy operations only when consumption, side effects, repeated iteration, short-circuiting and failure order agree. Preserve UTF-16 code-unit behavior for Kotlin string indexing and bound encoded bytes separately at device boundaries.

### 6. Source dependencies

**Decision.** Accept ordinary Kotlin sources from Maven repositories without requiring changes from their authors. Gradle resolves versions and artifacts on the development machine. Only checked source modules enter the interpreter or compiler. A live script cannot add a repository, execute a plugin or download a library.

The [metadata and resolution specification](#source-dependencies-and-compatibility) defines the manifest, fast path, fallback, task inputs, publication checks and caching rules. The user-facing syntax follows ordinary Gradle dependency declarations.

```kotlin
repositories { mavenCentral() }

dependencies {
    implementation("com.example:geometry:1.2.0")
}
```

The coordinate is illustrative. In a dedicated Kotl application plugin, `implementation` is a declarable bucket. In an existing JVM or KMP project, use an explicit Kotl source-set bucket or a selected configuration as the input. Avoid changing how unrelated Kotlin/Java compilations resolve dependencies.

**Example.** A library exports `geometry.distance` and `geometry.exportToFile`. The latter uses JVM I/O. If the unused export can be safely indexed and excluded, a device may call `distance`. If a candidate with an unknown signature could change overload selection, the compiler must resolve it or reject the call. If initialization or a reachable callback uses the JVM routine, reject and show the path. Deleting files until a call compiles is unsound.

Firmware requires the full source of every application and library implementation used by the program, including transitive defaults, delegates, initializers, inline bodies and callbacks. The Kotlin standard API surface is supplied by versioned Kotl implementations, with source or reviewed intrinsic lowering for each operation. Compiler intrinsics, startup code, SDKs and explicitly trusted adapters are listed separately in the firmware report. Opaque binaries cannot silently satisfy ordinary Kotl dependencies.

### 7. Native compilation

The first backend is a host JVM tool emitting freestanding C11 plus an explicit board integration unit. Use the vendor toolchain for layout, machine code, debug information and linking. Do not ship the interpreter, a Kotlin/Native runtime, Gradle, a symbol registry or a library loader on the MCU.

| Pass | Output and hard requirement |
|---|---|
| Root selection | Application entry, required initializers, vector table, interrupts, exported ABI entry points, callbacks and required runtime hooks. An unresolved indirect target blocks the strict build. |
| Typed lowering | Basic blocks with explicit temporaries, evaluation order, null branches, error exits, aliases, calls and source spans. Lower overloads and extensions to their resolved symbols. |
| Specialization | Instantiate reachable generic bodies on demand. Devirtualize proven targets. Keep closed dispatch for multiple candidates. Detect unbounded recursive specialization and cap work with diagnostics. |
| Optimization | Evaluate safe constants, inline small hot calls, fuse eligible pipelines and remove unreachable code. Never move volatile I/O, change initializer order or erase a possible observable failure. |
| Storage planning | Compute summaries, ranges and lifetimes on the resulting graph. Reject unknown bounds and escapes. Recheck after any pass that changes allocations or calls. |
| C emission | Emit only reachable code and data plus needed helpers. Produce symbol-to-source maps and a list of external obligations. Carry no unresolved language operations into C. |
| Link and audit | Apply the board linker script and SDK build. Verify the final image, including roots kept by the linker, helper routines, memory regions and stack evidence. |

#### C semantics that must be explicit

- Preserve Kotlin left-to-right argument evaluation and short-circuiting with sequenced statements. C argument evaluation order cannot encode that promise. Never duplicate a getter, delegate, register read or increment.
- Define fixed-width integer operations with safe unsigned arithmetic, explicit narrowing and representation conversions for the selected ABI. Handle signed division overflow, division by zero, negative and oversized shifts, and sign extension deliberately. Do not rely on C signed overflow or implementation-defined right shifts.
- Specify `Float` and `Double` widths, rounding, overflow on conversion, NaN, signed zero, comparisons and boxing before enabling a board. Disable unsafe math rewrites. Separate optional math-library tolerance from language-level exact results. Show software floating-point helper costs in reports.
- Maintain reference identity and aliasing even for data classes. `copy` is shallow. Flatten only if identity and mutation remain equivalent. Use tagged nullable primitives or a proven spare representation. Preserve all valid values.
- Emit checked indexing and null failure paths. A first profile without catchable exceptions supports a defined terminal fault with source mapping for admitted uncaught failures. Reject reachable handlers or cleanup behavior the backend cannot implement. No unsafe C fallthrough.
- Keep C aliasing, object lifetimes, alignment and volatile access valid. Unsafe ABI details live in reviewed wrappers. Never turn a script integer into a device address.

#### Size is an acceptance condition

At the Kotl level, eliminate unreachable functions, overloads, classes, metadata, unused type instantiations and primitives. Deduplicate specializations only when layout, behavior and observable identity agree. At the C level, test size optimization, per-function and per-data sections, LTO and linker garbage collection where supported. Explicitly retain vector tables, SDK registration tables and callbacks that the static call graph misses.

For each release archive the ELF, map, disassembly or symbol listing, section sizes, toolchain versions and retained-symbol explanations. Compare a minimal C application and equivalent Kotl firmware built with the same startup, SDK, flags, logging, assertions and observable I/O. Adding an unused dependency with no required initialization should add zero loadable bytes. Check named symbols and section deltas, since LTO can hide symbol names. A no-float blink must not pull in software floating point, formatting, generic collections, a GC or a Kotl heap. Report vendor-imposed baseline code separately.

### 8. Storage and lifetimes

#### Exact promise for the strict profile

For every accepted execution under the declared input, binding and concurrency contracts, **Kotl-managed application storage has a finite verified bound and no allocation can be abandoned across repeated work**. References must never outlive their storage. Failure to establish any obligation is a build error. Arbitrarily long execution is allowed.

Start with a restriction that makes the guarantee tractable. Permit static application state and bounded, automatically reclaimed call or iteration storage. No general application allocator, implicit heap fallback, tracing GC, ARC, explicit release APIs or user-written regions. A fixed amount of intentional application state can remain reachable for the firmware lifetime. This does not prove that the developer intended to retain each datum. It also does not establish that an external driver is leak-free.

Track three separate obligations. Bounded storage alone would still allow a program to lose all slots in a fixed pool.

| Obligation | Evidence |
|---|---|
| Safe access | Every borrow is valid through last use, including callback, failure and asynchronous completion paths. |
| Reclamation | Every temporary has a scope exit or a proven reusable slot on all relevant paths. Replacement cannot silently consume another slot forever. |
| Capacity | Peak simultaneous storage, including transient copies, fits all applicable budgets. Inputs and callbacks cannot invalidate the bound. |

#### Analysis algorithm

1. Build a control-flow and call graph. Include implicit calls, possible dynamic dispatch, defaults, early returns, loop exits and supported error paths. A trusted binding needs an explicit summary. Unknown retention or reentry fails closed.
2. Give every allocation site and reference an origin. Track abstract locations, fields, liveness, possible aliases, captured variables and writes. Start with conservative unions at joins. Preserve object identity for mutable objects even when two values compare equal.
3. Compute summaries for each function and concrete call context as needed. Record return aliases, retained arguments, writes, captures, allocation shapes, callback multiplicity, resources acquired and released, peak scratch, output bounds and failure edges. Iterate to a fixed point across mutually dependent functions. Widen uncertainty to unknown and diagnose rather than guessing a size.
4. Infer sizes from constants, input contracts, range checks and collection operations. Track element count and transitive payload bytes separately. Use checked arithmetic and include alignment, backing buffers, captured cells, object headers and intermediate copies. A list of eight strings is not bounded in bytes without a length bound.
5. Assign storage to the shortest safe scope. Local frames, caller-provided results, enclosed storage, startup objects and reusable iteration scratch are candidates. A callee returning a newly created value can write to a caller slot. A callee returning a parameter must preserve its alias. Never copy a reference silently to make a lifetime error disappear.
6. Verify all control-flow joins and loop back edges. Reuse storage only after the last possible use. Any state carried across iterations needs a fixed representation and a proof of reuse or reclamation. Promoting each iteration's escaped object to static storage is invalid. The same test applies to repeated reconnects and event handlers.
7. Emit the plan and an independent validation walk over the lowered graph. Verify offsets, overlaps, alignment, lifetimes, access modes and bounds. Check actual stack and memory layout after native code generation. If a transformation invalidates the plan, rerun verification.

A conservative first version can reject a safe program. It must not issue a successful report with an unverified path. Preserve the counterexample or first missing fact in the diagnostic.

#### Where ordinary Kotlin succeeds or fails

| Code pattern | Decision |
|---|---|
| `IntArray(64)` used inside a loop, no retained references | Reuse a slot each iteration. Preserve fresh zero initialization. |
| `val b = a` followed by `a[0] = 3` | Both names see the change. They cannot be independent struct copies. |
| `samples.forEach { sum += it }` | Share the captured mutable cell. Inline or use a bounded synchronous closure. |
| Two callbacks capturing the same mutable local | Both must see the same cell. Require proven registration lifetimes and storage or reject. |
| Returning a lazy sequence over local storage | Extend storage only with a proven bounded owner. Otherwise reject at the retaining operation. |
| `while (true) { history.add(read()) }` | Reject, even if `history` has initial capacity 16. A bounded ring expressed with an array and index is valid. |
| `list.clear()` every iteration | Prove release of backing references and all retained payloads. Escaped elements require independent lifetimes. |
| A cycle of references entirely within a frame | May be reclaimed together. Reject a cross-lifetime cycle unless the entire group has a proven common owner. |
| Device retains a pointer after `send` returns | Require pinned storage, bounded pending operations and completion/cancellation evidence. Otherwise reject. |

Example failure for a callback that stores a buffer in an unbounded queue.

```text
KOTL-XMM-004  readings.kt:17  pending.add(frame)
  frame comes from ByteArray(128) at readings.kt:14
  pending survives the next iteration through Controller.pending
  no upper bound was found for outstanding frames
  call path: main -> poll -> enqueue
  Use a bounded array with an explicit full case, or consume the frame before the next poll.
```

Later versions may add compiler-managed slots for replaceable objects. Require proof of the maximum live count and slot return on failure, cancellation, overwritten registrations and normal completion. Reject stale aliases, double release and exhaustion. Reserve this work until fixed storage ships.

#### Stack and whole-image evidence

An IR estimate is insufficient. Verify exact post-optimization function frames or a defensible upper bound for the toolchain and flags used. Combine call paths, return addresses, alignment, interrupt entry, nested interrupts, interrupt handlers, callback reentry, SDK frames and any task or core stacks. Include generated helpers. Reject unbounded recursion and unresolved indirect calls. Convert proven tail recursion to loops. A call-depth setting alone cannot certify bytes.

A board accounting ledger must assign every byte exactly once per region. Count initialized data in flash and its RAM destination, zeroed data in RAM, reserved stacks, scratch outside those stacks, driver buffers, DMA restrictions, boot requirements and margin. Within one stack, combine live caller and callee frames and take the maximum of exclusive branches. Sum simultaneously live stacks. Do not add a compiler scratch slot twice if already in a frame.

Proposed example for **one fictitious 128 KiB application allocation after board reservations**. These are arithmetic examples, not RP2040 measurements.

| Item | Bytes |
|---|---:|
| Static application data, excluding separately placed scratch and stacks | 24,576 |
| Dedicated temporary storage | 4,096 |
| Main stack reservation, verified peak 5,632 | 8,192 |
| Separate interrupt stack reservation, only if actually configured | 2,048 |
| Total reserved | 38,912 |
| Unassigned application headroom | 92,160 |

Validate actual linker placement and per-region limits. A global total does not prove a DMA buffer fits its accessible bank. LTO can invalidate pre-link stack records. If usable post-LTO evidence is unavailable, choose a verifiable build mode or refuse the strict badge. Hardware high-water measurements corroborate a bound and cannot prove it.

### 9. Board support and simulation

| First implementations | Integration | Conditions |
|---|---|---|
| Desktop C harness | Compile and run generated C with fake bindings and sanitizers | Differential test target, no assertion about MCU stack or timing |
| RP2040 | Pico SDK, single core, polling GPIO/ADC and timers | First strict target. No radio, second core or general async callbacks initially. |
| RP2350 | Separate Pico SDK profile for one selected architecture, initially Arm | New ABI, startup, stack and placement evidence. Treat RISC-V as a separate port. |
| ESP32 | Pin a specific chip, ABI and ESP-IDF component build | Distinguish application storage guarantees from SDK/RTOS, Wi-Fi and TCP/IP allocations. No bare-metal or whole-device claim for that profile. |

Each binding pairs a Kotl declaration with a trusted host adapter, a deterministic simulator, an optional native wrapper and a versioned contract. Declare argument ownership, lengths, error behavior, alignment, side effects, stack use, thread or ISR context, reentry, blocking, retention, output and resource limits. Inspect native code or use independently justified bounds. Unknown effects remain ineligible for a strict build. A native binary supplied by a Maven dependency cannot register itself.

The initial driver model copies small inputs synchronously and delivers events through a bounded queue on the main loop. Constrain queue depth, overflow behavior, ordering, deadlines and callback deregistration. Add direct ISR code only after proving allocation, reentrancy, critical-section and stack safety. Pin sharing and device access are board grants, not properties of an import.

A simulator accepts board profile, checked application, input trace, fake clock and stop condition. Capture ordered input reads, writes, exceptions and callback registration/removal. Replay identical traces on desktop C and hardware where possible. Compare observable outputs and event order. The simulator may run the embedded verifier on the host beforehand and inspect planned high-water marks. Its managed heap usage cannot certify device RAM, timing or interrupt safety.

Release reports must label three scopes separately. Identify verified Kotl storage, trusted integration assumptions and unverified external behavior. A profile demanding whole-image bounds fails if any linked component has unknown resource use. A deliberately narrower SDK-hosted profile may ship an application-only result with the excluded components named. It cannot inherit a whole-image label.

### 10. Performance and evidence

Measure the current fork before changing its hot paths. Keep workloads, checksums, target versions, warmup, sample sizes and raw measurements in version control or attached CI artifacts. Pin runner class, JVM, Kotlin, compiler flags, V8 and SDK versions. Avoid comparing cross-machine wall times.

| Workload | Evidence to collect |
|---|---|
| Empty host, small script and full library | Wasm raw and compressed bytes, initialization, first check, first run, prepared-library reuse and retained state |
| Interactive CAD-like loop | Numeric operations, operator overloads, custom numbers, geometry callbacks, repeated literal edits, reset and cold-parse equivalence |
| Collections and higher-order calls | Primitive backing vs wrappers, map/filter/sequence pipelines, closures, callback reentry and allocations per run |
| Sandboxed abuse | Huge dimensions, deep syntax, long filters, output flooding and cancellation latency including host calls |
| Dependency builds | Cold scan vs indexed lookup, version conflicts, bytes read, analysis work, no-change build and one-body edit |
| Firmware | ELF loadable bytes by region, linked symbols, static RAM, stack proof, observed high-water, cycles per sample and comparison with C |

Proposed initial regression policy, to calibrate in phase 0: on stable runners use five fresh processes, fixed warmup and at least 30 measured iterations per process for warm workloads. Record p50 and p95 plus spread, cold starts separately. Investigate sustained regressions above 5% median or 10% p95 on existing workloads, or above 2% compressed Wasm growth for the minimal host. Confirm on a second independent run against the same revision baseline. Require an explicit rationale or fix before merging confirmed regressions. Publish absolute timings alongside percentages. Adjust noisy thresholds using measured baseline variance and a reviewed change. Do not quietly move the baseline.

Use exact gates where possible. No new per-node allocation in the plain evaluator, no stale rerun, no authority gained through caching, no device backend dependencies in the runtime artifact, and no loadable growth for a deliberately unused library. A matched C comparison is a regression tool, not a promise of byte-for-byte identical output for every program.

### 11. Tradeoffs and decision points

| Decision | Why | Revisit when |
|---|---|---|
| Keep the existing interpreter tree | Preserves warm scripts and avoids paying for compilation in the browser | Profiling shows shared IR improves both paths without startup or size cost |
| Use a C backend initially | Reuse vendor SDKs, debuggers and linker scripts | C semantics or post-link evidence block supported use cases |
| Use conservative storage inference | A small verified subset is easier to audit than an unrestricted managed object graph | Representative programs fail on bounded replaceable state |
| Prefer source compatibility to library opt-in | Ordinary Kotlin authors do not need a new build | A library needs approved device bindings or publication guarantees |
| Delay suspension and unrestricted concurrency | Persistent frames and reentry change lifetime and metering assumptions | A synchronous interpreter baseline and bounded scheduler model exist |

Before calling a target stable, decide and record its exact failure semantics, supported primitives and APIs, cap values, ABI, post-link verification method and excluded SDK components. Publish a generated feature matrix with executable fixtures. Make all compatibility and performance claims traceable to a versioned report.

### References

Source links point to the inspected Kotl revision. The following references describe the underlying APIs and semantics, not an existing Kotl backend.

- [Kotlin numbers](https://kotlinlang.org/docs/numbers.html), [inline functions](https://kotlinlang.org/docs/inline-functions.html), [sequences](https://kotlinlang.org/docs/sequences.html) and [overload resolution](https://kotlinlang.org/spec/overload-resolution.html).
- [Uncontrolled resource consumption, CWE-400](https://cwe.mitre.org/data/definitions/400.html).
- [GCC optimization options](https://gcc.gnu.org/onlinedocs/gcc/Optimize-Options.html), [GCC developer options](https://gcc.gnu.org/onlinedocs/gcc/Developer-Options.html) and [GNU ld options](https://sourceware.org/binutils/docs/ld/Options.html).
- [Pico C/C++ SDK](https://www.raspberrypi.com/documentation/microcontrollers/c_sdk.html), [ESP-IDF build system](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/api-guides/build-system.html) and [Espressif Wi-Fi buffer behavior](https://docs.espressif.com/projects/esp-idf/en/stable/esp32/api-guides/wifi-driver/wifi-performance-and-power-save.html).

[entry]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/Kotlite.kt
[env]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/model/ExecutionEnvironment.kt
[limits]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/model/ExecutionLimits.kt
[interp]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/Interpreter.kt
[sem]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/SemanticAnalyzer.kt
[parser]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/Parser.kt
[embedding]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/interpreter/src/commonTest/kotlin/com/sunnychung/lib/multiplatform/kotlite/test/interpreter/EmbeddingTest.kt
[modules]: https://github.com/isycat/kotl/blob/3ddf986e9cbc071bc01de1f90daff448c87bcd7c/stdlib/src/commonMain/kotlin/com/sunnychung/lib/multiplatform/kotlite/stdlib/AllStdLibModules.kt

---

## Source dependencies and compatibility

### Contract

A Kotlin library can work unchanged if its required source, language features and API calls fit the selected environment. The compiler discovers requirements automatically. A publisher may promise support for particular profiles and verify those promises before publishing. Consumers can always use compatible unlabelled sources.

Keep four results separate.

| Result | What it establishes | What it cannot establish |
|---|---|---|
| Indexed | Names, signatures or possible features discovered in source | Correct overloads, complete effects or compatibility |
| Feature match | A requirement set fits the target's feature set at the recorded versions | Compiler correctness, capability grants, termination or RAM bounds |
| Publication verified | A producer checked a specific API surface under named assumptions | That an application with different inputs, versions or grants will pass |
| Application verified | The consumer checked the selected source graph, bindings and target | Any excluded host, device or SDK behavior |

No consumer should need a fork of a pure Kotlin utility library just to try it. No third-party metadata can waive local checks. A source scan may be substantially cheaper than semantic compilation. Measure that claim on real workloads.

### 1. Gradle and Maven resolution

Gradle runs in a trusted developer or CI build. Runtime programs never receive the resolver or project credentials.

1. **Declare.** In a Kotl-only project use the standard `implementation` and `api` conventions where appropriate. In a mixed project use `kotlImplementation` or a dedicated source-set configuration. Use a separate resolvable graph per target and keep publication variants consumable-only. Respect version catalogs, dependency constraints, exclusions, platforms, locking and repository content filters.
2. **Resolve the graph first.** Pick the appropriate component variants and versions through Gradle. Record component coordinates, selected variant attributes, dependencies and capabilities. Include dependencies needed to analyze implementations, even when absent from the exposed API. Do not mix JVM, native and common variants indiscriminately.
3. **Choose source artifacts for those components.** Prefer an explicit matching Kotl source variant, then a compatible KMP common source set with all required shared ancestors, then ordinary Kotlin sources, including Maven's `sources` classifier. A consumer-pinned local substitution may deliberately override a component and must appear in the report. Require the exact selected version. Reject ties, source conflicts and missing required source with actionable diagnostics.
4. **Read hints early.** Fetch optional `kotl` metadata for the exact publication and variant where available. A preflight compatibility report can use it without downloading all source. It is advisory until verified against the resolved artifact. No published manifest is required.
5. **Validate and index sources.** Treat archives and manifests as data. Build a deterministic namespace per module. Preserve source paths and license/notice files. Do not run downloaded build scripts, processors or compiler plugins. Never fall back to executing a JAR, KLIB or a dependency-supplied native helper.
6. **Compile the closure.** Require the complete source of all reachable code, including transitive dependencies. A dependency whose implementation is unreachable can be omitted only if the compiler has sufficient declarations to prove it cannot affect resolution or initialization. Missing information is a failure, even if a simple name search finds no uses.
7. **Package.** A host gets approved source bundles and indexes or checked in-memory programs with compatible bindings. A device gets reachable machine code and required data. Keep generated metadata, sources and reports outside the firmware image unless a deployment explicitly requests a debug payload.

#### Handling real publications

For components exposing documentation variants, use a Gradle artifact view with `withVariantReselection()` and attributes for documentation and sources. Restate any required matching attributes when reselecting. Look up results by selected component and variant, never filename order. An artifact view reselects artifacts on an existing graph. It does not repair selection of the wrong dependency graph.

Maven POM-only publications may expose a classifier without a declared documentation variant. Use an explicit, non-transitive classifier lookup pinned to the already selected component. Do not resolve an independent floating version. Treat missing optional metadata differently from missing source, malformed archives, failed verification or repository failures. Do not mask failures with blanket lenient resolution. Test the behavior with a local repository and the project's pinned Gradle wrapper.

KMP root and target publications can differ. Select compatible source sets using known metadata, module identity and the source layout. Preserve `dependsOn` relationships. A shared `expect` declaration requires a compatible, explicitly selected `actual` or a reviewed Kotl binding with the exact modeled contract. Reject unknown layouts, absent actuals, multiple candidates or opaque generated declarations when needed. A `commonMain` folder is a useful clue, not proof.

Allow a JVM-published archive containing portable Kotlin. Reject required Java implementations, unavailable JVM classes, reflection, unresolved generated code and language or plugin transformations that Kotl cannot reproduce. The user can publish generated Kotlin sources explicitly. If a library depends on ordinary Kotlin standard APIs, resolve them to known Kotl API IDs, never the host classpath. A foreign namesake cannot impersonate a built-in.

#### Build integrity

- Lock the dependency graph and verify hashes or signatures under consumer-controlled policy. Ensure verification covers source archives, optional indexes actually used and fallback classifier artifacts. Locking a version alone does not pin the bytes. Do not trust a hash solely because the same publisher supplied it in a manifest.
- Enforce limits on compressed and expanded bytes, expansion ratio, entry count, path length, parse depth, tokens and analysis work. Reject traversal, absolute paths, links, duplicate normalized paths and case collisions. Prefer streaming entry readers with no extraction. Validate UTF-8. Store only safe relative paths.
- Build inputs cannot direct the resolver to arbitrary URLs or repositories. Sanitize generated identifiers, diagnostics, filenames, debug paths and string literals before passing them to build tools. Pass arguments directly, never through an interpolated shell. Keep compiler and toolchain execution isolated from runtime hosts.
- Record origin, version, selected source sets, substitutions, artifact digests, license/notice paths and linked usage. Review applicable redistribution obligations before shipping. Keep offline builds reproducible from verified caches.
- In an interactive host, a library is installed by the embedding application. Script imports select only visible declarations from those modules. A package name or a published capability requirement never authorizes I/O.

### 2. Fast feature discovery

Give language features stable string identifiers such as `syntax.destructuring`, `types.uint` and `calls.operator-invoke`. Maintain a versioned registry with implications, semantic revisions and fixture IDs. A wire identifier must never be reused for a different meaning. Compact each registry into a bitset locally. Numeric bit positions are meaningful only within one registry mapping.

Separate syntactic features, Kotlin API overload IDs and external capability requirements. In the example registry, functions over `Int`, primitive comparisons, literals and `if` belong to the baseline. An empty feature set for `clamp` therefore means no additional features. For example, `a + b` may be a primitive operation or a call to a user-defined function. The token alone cannot identify its effects. A string containing the word `suspend` is not a suspend declaration.

| Input | Fast work | Next action |
|---|---|---|
| Verified local cache hit | Compare digest, versions, context and required sets | Reuse unchanged facts only in their recorded scope |
| Matching published metadata | Read module summary, then relevant files and declarations | Use hints for planning and diagnostics, verify source locally |
| No metadata | Bounded lexer and declaration-header pass with body spans | Persist provisional facts, defer full body checks |
| Stale or unknown schema | Ignore incompatible optimization data | Regenerate locally from verified source |
| Unknown feature or ambiguous syntax | Mark affected facts unknown | Resolve with the full frontend or fail where required |
| Corrupt or mismatched trusted artifact | Record an integrity failure | Stop under verification policy, never silently downgrade |

A version-compatible declaration summary supports the cheap calculation below.

```kotlin
val missing = requirements.features - target.features
val unavailable = requirements.apiIds - availableApiIds
val denied = requirements.capabilities - grants
```

An empty difference yields a **candidate**. A nonempty difference on a module union signals where to narrow the search. Only a verified, necessary requirement in scope justifies rejecting the program. A producer can overstate as well as understate its needs. Do not discard overloads or reject useful declarations based on untrusted negative hints.

A full artifact compilation must emit metadata for what it actually checks. A fast scan records partial information, never a false empty requirement list. A live evaluation must not incur a whole-library serialization pass. An ordinary archive can be indexed and cached after first use without publication changes.

### 3. Declaration reachability

A library contains the following code.

```kotlin
package geometry

fun clamp(x: Int): Int = if (x < 0) 0 else x

fun save(x: Int, file: java.io.File) {
    file.writeText(x.toString())
}
```

If a caller imports only `clamp`, accept it once the unsupported signature is safely isolated. Changing `save` to another `clamp` overload, adding a top-level initializer with required effects, or introducing a conflicting imported extension can change the answer. Preserve Kotlin overload semantics even when a candidate's implementation is unsupported.

Use a work queue keyed by module, stable declaration ID, substitution and relevant context.

1. Index package, visibility, receiver, name, type parameters, argument names, defaults, enclosing scopes and annotations that affect semantics. Keep spans for bodies and initializers. A tolerant scanner must understand strings, interpolation, nested comments and braces. If it cannot prove the declaration boundary, parse the containing unit fully or fail.
2. Resolve a request against **all** relevant candidates, including inaccessible or unsupported ones where needed to diagnose correctly. Demand inferred types, constants or bodies if signature resolution requires them. Never use a skipped body to hide uncertainty about a signature.
3. Add selected calls, property accessors, operator conventions, delegates, implicit constructors, initializers, default arguments actually used, destructuring, captured values, inline expansions, function references, callbacks and virtual targets. Include implicit equality, hashing and text conversion.
4. Iterate to a fixed point across modules. Track negative lookups and candidate sets so a newly added overload invalidates earlier selection. Unknown dynamic targets, missing sources and unmodeled initializers close the fast path.
5. Validate only the required closure for application consumption. Publication verification starts separately at all declared API roots. Tree shaking happens after semantic obligations are known.

A rejection should identify the exact dependency version, file and span, requesting call path, unavailable language feature or API, selected target and whether another variant was considered.

### 4. Manifest format

Use a versioned, explicitly terminated UTF-8 YAML sidecar. A plain Maven publication can attach `geometry-1.2.0-kotl.yaml` with classifier `kotl` and extension `yaml`. Gradle Module Metadata can describe a dedicated optional outgoing variant. Keep the sources JAR consumable by conventional tools. Do not replace the ordinary binary artifact or modify unrelated consumers' dependency attributes.

#### Wire format

Each manifest and schema file contains **one YAML 1.2 document**. Require a standalone `---` first line and a standalone `...` final line, each followed by LF. The final bytes are `2e 2e 2e 0a` in hex. No BOM, missing terminator, trailing content, second document or implicit end at EOF. Use a parser that reports explicit document start/end events. A suffix check alone cannot distinguish markers from scalar content or detect concatenation.

```yaml
---
format: 1
registry: "core-1"
...
```

This fragment demonstrates framing only. A complete manifest includes the required fields below.

- Parse untrusted sidecars as plain mappings with unique string keys, sequences, strings and non-negative decimal integers only. Reject duplicate keys before conversion to maps. Reject anchors, aliases, merges, explicit tags, directives, non-string keys, nulls and implicit object, date or timestamp construction. Quote string values on output, especially versions, coordinates, feature IDs and digests. Do not coerce ambiguous scalars.
- Check download and decompressed sizes before parsing. Initial reader ceilings proposed for format 1 are 8 MiB of UTF-8, depth 32, 250,000 nodes and 64 KiB per scalar. Enforce these during streaming, before building a tree. Treat larger optional hints as unavailable and fall back to bounded source indexing. Do not downgrade integrity failures.
- Validate the resulting data with the bundled YAML-encoded Draft 2020-12 schema. Only the trusted schema may define validation rules. It uses local fragment references. Resolve the standard vocabulary locally and forbid remote schema retrieval. Schema validators cannot establish stream boundaries, uniqueness of raw mapping keys, source honesty or semantic correctness.
- Keep output reproducible. Use LF, stable schema key order, lexicographically sorted unique sets, files ordered by relative path, declarations ordered by span then ID, checks ordered by profile and scope. No timestamps, local paths or host-specific IDs. Hash distributed archives and source files as exact bytes. Never use reserialized YAML as the identity of a semantic set.

The [schema](#yaml-manifest-schema) and [example](#yaml-manifest-example) are a concrete first draft for a **single source variant**. Multiple variants require distinct identities and attachment names. The example is a synthetic publication, not a claim that the library exists. It describes a checked `clamp` plus an indexed JVM-only function. The source digest and spans refer to the exact geometry snippet in section 3, with LF endings and a final newline. The archive digest represents a synthetic single-entry ZIP. The schema checks shape. The consumer must also enforce the invariants below.

| Field | Rule |
|---|---|
| `format`, `registry`, `producer` | Major format and registry versions are independent of compiler, language and library versions. Unknown major formats trigger local reconstruction. |
| `component` | Match resolved coordinates, selected source variant and exact archive digest. Record distributed source-set identities. |
| `files` | Relative unambiguous paths, digest of exact source bytes, direct requirement union, status and declarations. Spans are zero-based, half-open UTF-8 byte ranges into those bytes. Convert to host source offsets explicitly. |
| `declarations` | Stable module-qualified ID with receiver, owner, parameter types, type-parameter shape and disambiguation for overloads. Private/local IDs include their scope. No dependence on absolute paths or compiler-generated counters across builds. |
| `requirements` | Sorted unique direct features, overload IDs, capability IDs and unresolved facts. Aggregate conservatively at file and module level, including initializers and generated declarations. |
| `references` | Direct edges for resolved declarations using module-qualified IDs. Missing edges under partial analysis are unknown. Compute transitive obligations in the selected graph. |
| `dependencies` | Publication-level dependency coordinates for diagnostics. Trust the Gradle graph for selection. Record resolved variants and digests in the consumer lock report. |
| `checks` | Claims with profile revision and digest, API scope, explicit `rootIds`, input graph digest and result. Profiles define what each check means. Never carry grants or executable code here. |

Require globally unique declaration IDs per variant, valid ordered spans within files, no duplicate YAML keys, bounded nesting and file sizes, resolvable checked edges and exact aggregate unions for the recorded direct facts. A fully checked record has no unknowns in its claimed scope. `indexed` records may contain only candidates. A checked body may still be incompatible with a particular profile. Bind publication claims to all compiler, dependency and profile inputs. Keep the authoritative validation report local to the consumer.

For both `public-api` and `selected-api`, require `rootIds` to enumerate the sorted exported declaration IDs in scope, including overloads. Recompute the public set for a whole-API claim. A selected claim covers only its listed roots and their required closure. Claim roots come from the release configuration. Requirements are still discovered automatically. The publisher must fail if those IDs disappear. Reject empty, unsorted, duplicate, private or unresolved roots. Changing the promised root set requires a new scope digest. A consumer's selective use of an unlabelled library needs no publication claim.

For `scopeSha256`, feed SHA-256 the UTF-8 scope name followed by each ID in unsigned UTF-8 byte order. Prefix **each** string, including the scope, with its byte length as an unsigned 32-bit big-endian integer. Hash profile bytes exactly as distributed under the versioned profile definition. For `graphSha256` use the same length-prefixed encoding over a domain string `kotl-graph-v1`, the producer compiler and language versions, registry ID, profile digest and scope digest, followed by sorted, length-prefixed input records. Each record contains four individually length-prefixed strings for kind, stable component or contract ID, variant and lowercase SHA-256 hex. Include the root archive, selected transitive sources, binding contracts and verification options. Sort records by the bytes of their contents before adding the outer length. Never include a digest of the final sidecar in its own inputs.

For large libraries, consider a future content-addressed declaration index referenced by a small module summary. Do not add a remote fetch mechanism to the interpreter. Measure parse cost and file size before adding a second encoding.

### 5. Build cache and task graph

Make task dependencies explicit. Inputs are provider-backed, outputs live under the owning project's build directory, and tasks never resolve repositories during configuration. Preserve the repository's included-build output isolation. Run TestKit on the actual wrapper version. Avoid caching absolute paths, credentials, running environment instances or callback closures.

| Proposed task or stage | Key inputs | Output and invalidation |
|---|---|---|
| Resolve through Gradle providers | Requested coordinates, repository policy, locks and attributes | Selected variants and verified artifacts. Re-resolve graph changes. |
| `indexKotlSources` | Archive/file digests, selected source sets, scanner and grammar versions | Reusable headers, spans, direct feature candidates and file hashes |
| `checkKotl<Profile>` | Indexes, visible symbols, dependency graph, feature/API registry and compiler | Checked declarations, dispatch targets, diagnostics and automatic manifest facts |
| `generateKotlMetadata` | Source artifact, checked facts, producer, selected variant and all promised verification reports | Deterministic sidecar. No self-referential digest. |
| `verifyKotlCompatibility` | Profile definitions, release API roots, checked facts, dependency and binding contracts | Per-profile report. Fail on incomplete promises. |
| `publish…` | Ordinary publication, sources, completed checks and finalized manifest | Attach verified sidecar to the matching publication only |
| `compileKotl<Board>` / `linkKotl<Board>` | Full application closure, ABI, board policy, SDK, compiler, linker and flags | C, binary, map and verification evidence. No reuse after a changed assumption. |

Avoid a task cycle. Produce direct facts and the source archive first. Compute compatibility reports from the same immutable facts. Finalize the outgoing sidecar with those reports only after verification. Make the final packaging task depend on verification for promised targets. Neither source packaging nor verification reads the finalized sidecar it produces. Never include a sidecar in the archive whose digest it records.

An unchanged archive can reuse an index across targets. A checked result must include the visible overload set, dependency ABI and body facts used, semantics version, grants, registered host API fingerprints and assumptions. An embedded proof additionally keys on all referenced bodies, bounds, optimization decisions, board, binding contracts, ABI and pinned tools. Cache the cheap layers broadly and the expensive decisions conservatively. Do not conflate reusable facts with reusable authority.

### 6. Pre-publication verification

The author's only optional declaration is intended support. A proposed configuration for an interpreter library is shown below.

```kotlin
kotl {
    compatibility {
        interpreter("sandbox-v1")
    }
}
```

1. Collect every externally consumable declaration of the promised source variant, including exported extension receivers, public constructors, default values, inline bodies, inherited members and their transitive implementations. Include internal code reachable from those roots.
2. Check against the frozen interpreter profile and its approved API inventory. Exercise library tests in the interpreter on JVM and Wasm where promised. Do not run arbitrary remote library tests on consumers' machines. Record whether a check is static, executed or both.
3. Reject unknown facts, missing code and undeclared capability requirements in the promised surface. A module-wide promise fails even if the incompatible function is unused by a sample application. For explicitly narrower claims name the selected API surface and record its digest. Require consumer analysis outside it.
4. For generic or device libraries publish conditional requirements, such as input lengths, binding needs and unsupported substitutions. A library alone cannot certify maximum stack or memory for every consuming application. Perform those checks at final specialization and link.
5. Wire checks into `check` and relevant Maven publication tasks, including local publishing and direct publication task invocation. Verify before any upload for that publication. Build source and metadata artifacts from identical inputs. Fail publication on a broken promise. A library without promises still generates discovery metadata.

A publisher's trusted CI can issue useful compatibility evidence. Anyone can also handcraft an identical YAML file. No manifest field, including `checks`, authorizes a binding, skips memory verification or makes unverified source executable.

### Dependency references

- [YAML 1.2.2](https://yaml.org/spec/1.2.2/) and [Draft 2020-12 schema vocabulary](https://json-schema.org/draft/2020-12). Both files in this proposal are explicitly terminated YAML.
- Gradle [artifact views](https://docs.gradle.org/current/userguide/artifact_views.html), [variant selection](https://docs.gradle.org/current/userguide/variant_aware_resolution.html), [Maven Publish](https://docs.gradle.org/current/userguide/publishing_maven.html), [locking](https://docs.gradle.org/current/userguide/dependency_locking.html) and [dependency verification](https://docs.gradle.org/current/userguide/dependency_verification.html).
- [Apache Maven Source Plugin](https://maven.apache.org/plugins/maven-source-plugin/jar-mojo.html).
- Kotlin [multiplatform publication setup](https://kotlinlang.org/docs/multiplatform/multiplatform-publish-lib-setup.html) and [expected and actual declarations](https://kotlinlang.org/docs/multiplatform/multiplatform-expect-actual.html).

---

## Phased implementation plan

### Delivery strategy

Ship independent improvements to the interpreter before depending on an MCU backend. Prove a tiny native program on real hardware early. Require a verified slice of the language before promising full device support. Phase numbers express dependencies, not calendar estimates. Use the first measurements to size subsequent work.

| Phase | Requires | Exit artifact | Release policy |
|---|---|---|---|
| 0 · Baseline | Existing fork | Reproducible corpus, sandbox inventory and baseline report | Documentation and tests only |
| 1 · Host controls | 0 | Policy snapshot, bounded sandbox preset, adapter inventory | Opt-in preset. Keep old ABI. |
| 2 · Frontend | 0, policy identity from 1 | Checked program view, modules, versioned feature facts | Existing script API stays available |
| 3 · Language | 2, metering from 1 | Interpreter conformance packs for device work | Ship feature by feature |
| 4 · Source ecosystem | 2 | Gradle resolver, automatic manifests and publisher verification | Opt-in Gradle plugin |
| 5 · Native prototype | 2, integer operations from 3A and IntArray from 3B | Desktop C and RP2040 smoke application | Experimental, no general safety claims |
| 6 · Storage verifier | 2, selected 3, 5 | Independently checked layout and bounds for a restricted subset | Reject unsupported paths |
| 7 · Library lowering | 3A and 3B subset below, 4, 6 | Shared-source sensor application with collections and closures | Experimental board builds |
| 8 · RP2040 release | Required gates of 1–7 | Verified firmware, simulator, flash and RAM evidence | First strict profile candidate |
| 9 · Further targets | 8 | RP2350 evidence, then named ESP32/ESP-IDF profile | Each target qualifies independently |

**First firmware language slice.** Require scalar `Int` and `Boolean`, integer comparisons and arithmetic, functions, loops and `until`, local mutations, the module subset of phase 2, `IntArray` construction and indexed reads/writes from 3B, plus `IntArray.asSequence()`, `filter`, `take`, `count` and synchronous capturing lambdas in phase 7. These are the minimum to demonstrate the sensor example. The remaining numerical and array families, 3C–3E and other library operations ship independently when qualified. No target may advertise those features early.

After phase 2, module/dependency work and interpreter feature packs can proceed independently. Begin the native spike as soon as the integer and call subset works. Run a paper storage analysis on the same fixtures while prototyping C generation. Do not wait for all language restorations to attempt a device build.

### 0. Establish the baseline

**Scope** · Existing `:interpreter`, `:stdlib`, `:stdlib-generator`, `doc` and CI.

1. Adopt the [README](#project-description) description. Keep the upstream license and distinguish interpreter hosts from proposed firmware targets. Retain the old manual as historical until its claims have executable coverage.
2. Run the existing suite from a clean checkout. Preserve the current multi-OS matrix and record wrapper, compiler and V8 versions. Capture a run from a pinned CI runner for later comparison.
3. Add a fixture loader for source, host inputs, allowed symbols, expected value or failure, source position and observable events. Seed it from `EmbeddingTest`, `DataObjectSealedTest`, `SmartCastTest`, `SequenceTest`, `OperatorFunctionTest` and `LazyAndMemberDelegationTest`. Add a small, redistributable CAD-like workload with literal updates and a custom numeric binding.
4. Benchmark cold initialization, parsing, semantic analysis, checked-tree reset, repeated evaluation, prepared libraries, collection operations and host calls separately. Keep fixture checksums, p50, p95, allocation measurements where supported and raw/compressed Wasm sizes for minimal and full hosts.
5. Inventory all gated operations in generated headers and handwritten modules. Mark external effects, allocations, output, callbacks, retained state, uninterruptible work and current metering. Track unknowns explicitly.

```sh
./gradlew :interpreter:jvmTest :interpreter:wasmJsD8Test :stdlib:jvmTest :stdlib:wasmJsD8Test
./gradlew check --parallel -PCICD=GitHubActions
```

**Exit** · CI produces the reference results and a diffable operation inventory. No change to existing application behavior. The benchmark protocol and proposed thresholds in [design section 10](#10-performance-and-evidence) are calibrated or replaced with documented evidence.

### 1. Make the sandbox policy explicit

**Scope** · `ExecutionEnvironment.kt`, `ExecutionLimits.kt`, `Interpreter.kt`, `CallStack.kt`, lexer/parser/analyzer entry points and all host adapters.

**1A. Freeze authority.** Add an immutable snapshot of visible declarations and versioned host contracts. Preserve legacy registration entry points. Expose a builder or factory for new environments. Copy or freeze each mapping before sharing it through `forProgram()`. Separate the reusable definition of a library from per-program state. A profile change produces a new identity and invalidates incompatible checked results.

**1B. Bound execution.** Set a bounded per-host cache budget and a limit on simultaneous checks. Introduce a root invocation object, monotonic deadline, cancellation, sticky abort and checked arithmetic for quotas. Count AST work, host-side work, calls, output and cumulative logical allocation separately. Share the invocation across callbacks and nested evaluation. Add compiler input budgets before lexing and inference. Validate safe host-depth defaults on every supported host, including Wasm and Windows.

**1C. Close bypasses.** Apply precharges to arrays, list/map creation, string construction and hidden copies. Charge iteration, comparisons, sorting and lazy consumption per input or bounded chunk. Review generated delegations before enabling them in the sandbox. Deny an unsafe adapter or run it in a properly isolated boundary. Audit callback handles, including consumers retaining results after evaluation.

**1D. Migrate.** Ship finite sandbox and explicitly trusted factories. Keep a documented compatibility adapter for existing `ExecutionLimits` callers. Add a migration guide and host-facing warning for implicit unlimited operation. Change no-argument defaults only in the announced breaking release after measuring ordinary workloads. Pin the selected defaults in fixtures. Update `doc/usermanual/Security.adoc` as each behavior ships.

| Test | Required outcome |
|---|---|
| Nested evaluation tries a fresh environment or `reset` | Parent limits remain effective, or reentry is rejected |
| Script catches an abort or returns from `finally` | Host still gets a terminal abort, trusted cleanup runs once |
| Disabled API reachable by alias, extension, constructor or a returned value | Denied before unauthorized use |
| Filtered library created after a privileged run | No privileged symbol, cached plan, mutable state or callback leaks |
| Huge allocation, overflowing dimension or repeated small copies | Charge fails before corresponding allocation |
| One terminal consumes an infinite source without emitting | Work limit or cancellation stops it |
| Host sorts script values or formats a script object | Comparator or `toString` execution shares the budget |
| Uninterruptible host stub | Sandbox refuses it or the isolated execution context is terminated |

**Exit** · Every sandbox-exposed operation has a reviewed policy. All negative cases run on JVM and Wasm, with native-host tests where available. Explicitly document limits of in-process memory accounting. A performance regression cannot be hidden by weakening enforcement.

### 2. Establish the shared frontend

**Scope** · Keep `KotliteInterpreter` working. Add a checked view in `:interpreter` before extracting modules.

1. Factor the parse/check handoff in `Kotlite.kt` into one internal operation shared by the existing factory and tooling. Preserve the fast direct evaluation path and source positions.
2. Provide resolved call targets, type substitutions, implicit operations, symbol identity, feature use and dependency information to build-time visitors. Store expensive facts on demand. Keep side tables scoped to a compilation.
3. Implement module/file scopes, packages, imports, aliases, visibility and forward-reference indexing in module mode. Preserve script ordering and final-expression behavior. Detect ambiguous star imports, conflicting modules and unsupported initialization cycles.
4. Version a feature registry, with conformance fixture IDs. Emit direct requirements for artifact compilations. Extend `literalsRead` tracking to constant folding, specialization and bound proofs. Add negative lookup dependencies for overload caches.
5. Decide whether to extract `:frontend`. Extract only if shared code can depend on declaration interfaces without pulling in execution/runtime values or leaking new ABI. Keep the compiler consuming a narrow view otherwise.

**Exit** · Fresh and reused analyses agree after changes to numeric type, shape, suffix, literal values, import sets and host filters. An unchanged live script constructs no firmware IR. A two-file library can be interpreted without a classloader or Gradle at runtime.

### 3. Restore Kotlin features in testable packs

Each pack lands in the interpreter before the embedded matrix advertises it. Use small independent changes so any regression can be bisected.

| Pack | First deliverable | Required counterexamples |
|---|---|---|
| 3A · Numbers | Binary and hex literals, legal separators and suffixes, shifts, bitwise operations, `Short`, `Float` and unsigned widths | Invalid suffixes, narrow overflow, sign bits, oversized shifts, NaN and signed zero. Compare valid cases with standard Kotlin. |
| 3B · Storage | `IntArray`, then other primitive arrays, unsigned arrays, generic arrays and factories | Negative sizes, invalid indices, nullable values, initializer order, alias mutation, metering before allocation |
| 3C · Declarations | `const val`, `typealias`, interface properties and defaults, companion objects, backing fields and sealed exhaustiveness | Stale folded literal, conflicting defaults, missing enum case, illegal visibility or initialization cycle |
| 3D · Expressions | Implicit lambda labels, labelled loops, `invoke`, `inc`, `dec`, spread and callable references | Side-effecting receiver evaluated twice, ambiguous overload, invalid non-local return |
| 3E · Later parity | Value classes, `tailrec`, inline control flow, variance, SAM conversion, secondary constructors and selected additional APIs | Boxing identity, invalid variance, recursive calls outside tail position, runaway overload search |

Use a generic-operation fallback for existing custom host numbers. Benchmark dominant `Int`/`Double` and geometry operations separately. Restore Kotlin `inline` semantics only when non-local exits and capture restrictions work in the interpreter. No suspension requirement for phase 8.

**Per-pack exit** · Each enabled feature has an identifier, parser, analyzer, interpreter, diagnostic and fixture coverage. Produce a generated matrix with separate interpreter and firmware columns. A feature accepted by the interpreter may still give a specific unsupported-target diagnostic.

### 4. Deliver automatic dependency support

**Proposed modules** · `:source-index` for host-side indexing, `:kotl-gradle-plugin` for orchestration and a small shared metadata model. Do not add a Gradle dependency to the interpreter. Follow the [resolution specification](#source-dependencies-and-compatibility).

**4A. Index and consume.** Build a bounded source archive reader, declaration scanner and dependency work queue. Resolve source variants and Maven classifier fallbacks against locked selected versions. Distinguish an optional missing manifest from a required missing implementation. Export approved modules for execution in JVM and Wasm hosts offline. Capture the reason each source was selected.

**4B. Generate.** Emit the versioned YAML manifest automatically for source and artifact builds. Verify the [schema](#yaml-manifest-schema) and [fixture](#yaml-manifest-example). Validate digest binding, canonical IDs, spans, direct edges, aggregate requirements, completeness and profile context outside the schema. Persist local indexes for ordinary libraries. Keep a full-analysis reference mode.

**4C. Verify promises.** Introduce interpreter publication profiles first. Start verification from all published API roots, including defaults and implicit operations. Produce the final sidecar after checks. Wire `check`, `publishToMavenLocal` and direct repository publish tasks. Exercise the fork's existing publication workflow without altering unrelated publications. Use a disposable file-backed Maven repository for integration tests.

**4D. Cache and measure.** Add TestKit coverage for configuration-cache reuse, no-change builds, dependency locks, reproducible metadata, Gradle offline mode and included builds running concurrently. A no-change run must not unpack or parse unchanged archives. A single changed body should invalidate its affected closure and proofs. Measure actual archive reads and full-body counts as well as time.

| Local repository fixture | Expected result |
|---|---|
| Plain Kotlin sources with no Kotl metadata | Successful check and cached local index |
| POM-only classifier and a transitive version conflict | Exact source for the version Gradle actually selected |
| Portable function plus unrelated JVM-only function | Portable import succeeds. Whole-library interpreter promise fails. |
| Competing overload, unknown signature or relevant JVM initializer | No false success from skipped code |
| KMP common code with missing actual | Precise failure naming the unresolved declaration |
| Missing generated Kotlin, JAR-only dependency or source with trusted digest mismatch | No binary execution or silent resolution fallback |
| Malformed, stale, forged or incomplete feature hint | Reanalyze safely or reject under integrity policy |
| Malformed paths, excessive expansion, duplicate IDs, missing YAML terminator, extra documents, unsafe tags, aliases or repeated keys | Bounded failure before use |
| Public API compatible except for a default expression | Publication fails before uploading the promised artifacts |

**Exit** · Unmodified sources work end to end. Cached and uncached results match the reference analysis on all fixtures. A declaration proven unreachable can be excluded. No resolution, plugin execution or repository access occurs in an interpreter invocation.

### 5. Produce the smallest native program

**Proposed modules** · `:compiler` on JVM, `:compiler-embedded` for verification and C emission, and a small `:board-pico` integration. Keep boundaries internal until two targets validate them.

1. Lower constants, typed arithmetic, branches, direct calls, bounded locals, `IntArray` operations and an infinite polling loop. Use an explicit allowlist. Reject everything else, including unresolved calls.
2. Implement fixed-width C helpers, explicit evaluation order, source maps and reachable symbol output. Generate a desktop executable with a deterministic GPIO stub. Run semantic comparisons with the interpreter and sanitizers on supported hosts.
3. Connect the Pico SDK through its supported build flow. Build a minimal nonconstant GPIO example and the equivalent handwritten C. Use the same startup, flags, log configuration and linker script. Record ELF, map, symbols and section sizes.
4. Flash a test RP2040 and observe a known output pattern in a hardware fixture. Confirm that unused imports and an unrelated library add zero loadable bytes. Archive failures as well as successes.

**Exit** · The same source produces matching simulated and physical traces for the supported operations. A host-only pass cannot satisfy the hardware gate. No general memory-safety claim and no production publication from this prototype.

### 6. Prove storage bounds

Build the [analysis in design section 8](#8-storage-and-lifetimes) in three steps.

- **6A · Closed calls and frames.** Record liveness, errors, loop back edges and caller-provided results. Admit static state and bounded scratch only. Reject opaque calls, recursion without a proven transformation and escaping locals. Emit a per-site report with source locations.
- **6B · Aliases and effects.** Add mutable references, shared captures, retention summaries, a finite set of call contexts and checked adapter contracts. Verify actual lifetime containment. Use conservative unknowns and reject work that exceeds analysis limits.
- **6C · Independent checks.** Implement a separate plan validator over the lowered graph and a post-link verifier. Check ABI layout, section placement, alignment, actual stack evidence, ISR overhead, board reservations and stale plan fingerprints. Reject a modified plan or unverified binary.

Generate negative fixtures for each invalid escape, overwritten callback, mixed lifetime cycle, forgotten slot, nested unbounded payload, unmodeled native allocation and overlapping live slot. Test exact capacity and one byte over. Include long-running event loops with a stable live set. Test that release builds with different optimization flags must revalidate.

**Exit** · Every accepted path has a valid plan and evidence in the stated scope. All deliberately corrupted plans and missing evidence fail closed. Archive a human-readable report and machine-readable inputs for each fixture. Runtime stress and sanitizers supplement the checks.

### 7. Make idiomatic Kotl fit

1. Introduce a versioned operation registry for `:stdlib-generator` and handwritten modules. Map each overload to exact types, interpreter behavior, work cost, retention, failure semantics and optional lowering. No implementation fallback through host reflection.
2. Add caller-owned returns, direct extensions, operators, nullable lowering and specialized generics. Expand closures from noncapturing to synchronous captures to bounded registered callbacks. Check shared captured variables across two lambdas.
3. Specialize collection storage. Prove bounds for `map`, `filter`, `take` and terminal operations. Demand backing storage for results that escape. Support repeated traversal of reusable sequences and preserve single-use restrictions. Keep a slow reference lowering in tests.
4. Add string literals, bounded formatting and direct output only where semantics allow. Include Unicode and mutable input fixtures. Reject implicit truncation and dangling DMA references.
5. Compile the [sensor application](#a-program-to-keep-working) with a pure calculation imported from an ordinary Maven sources JAR. Compare simulator and desktop C for every input trace. Include the same negative tests through direct sources and published dependencies.

**Exit** · No mandatory memory-management annotations or custom collection APIs. Hardware-specific calls go through simulator-backed contracts. The hot loop emits no heap calls, closure allocation or generic iterator machinery for the fused fixture. Eager pipelines preserve observable order.

### 8. Qualify RP2040

- Pin the chip, board, SDK, compiler and linker. Document one supported core, memory map, entry points and reservations. Ship profiles for the simulator and native build from one definition.
- Cover GPIO, polled ADC and fake time. Exercise 0, 3, 4, 8 and 64 qualifying samples per batch, threshold equality and repeated batches. Assert 64 reads, one write per batch and the expected LED state, with no accumulation.
- Compare application-only and whole-image reports. Require complete evidence for the claimed strict scope. Test watchdog/reset behavior separately. Block release on unexplained SDK heap calls, unknown indirect targets or stack paths in scope.
- Record matched C baselines for blink, scalar arithmetic, callbacks and a sequence pipeline. Attach link maps, stack evidence, source positions and hardware traces. Add a public minimal example plus diagnostics for one rejected program.
- Keep flashing a separate, explicit Gradle action. Normal compilation, testing or publication must never flash a connected board.

**Exit** · All release checks below pass on a clean locked build and on a second offline build. A change to source, target profile, runtime contracts or toolchain invalidates the appropriate evidence.

### 9. Qualify each further target

**RP2350.** Reuse the Pico adapter behind a distinct profile. Start on one Arm target. Re-run numeric, alignment, interrupt, DMA, stack and size tests. A RISC-V build needs its own ABI and evidence.

**ESP32.** Choose and name a specific chip and ESP-IDF release. Generate a component and set task stack limits using the actual SDK units. Account for RTOS stacks, radio and network buffers, driver callbacks, memory capabilities and backpressure. Exercise reconnects and repeated callbacks under load. Present SDK heap use separately. Do not extrapolate whole-image leak freedom from application-only proofs.

**Later decisions.** Add direct interrupt callbacks, bounded asynchronous I/O, multi-core support, replaceable storage and suspension only with explicit ownership, scheduling, cancellation and interpreter semantics. A synchronous program must not pay for a future continuation system.

### Release checklist

| Gate | Review evidence | Stop condition |
|---|---|---|
| Language parity | Same fixtures and traces in interpreter and compiler, Kotlin oracle for the supported subset | Silent semantic difference or compiler-only feature |
| Sandbox | Negative tests, adapter inventory, policy migration and per-host limits | Authority gained, unmetered unsafe sandbox operation or abort bypass |
| Responsiveness | Baseline comparison for JVM and Wasm, native host checks | Confirmed unreviewed regression, stale literal reuse or backend pulled into runtime |
| Dependencies | Clean, incremental and offline resolution plus publication tests | Guessing an overload, executing downloaded code or relying on unverified metadata |
| Memory | Verified layout, call paths, loops, stack, linker regions and named trusted assumptions | Unknown bound or failure to reclaim storage in claimed scope |
| Firmware | Matched C baseline, size ledger, retained roots, physical trace | Unused payload growth, missing callback or unverified target |
| Documentation | Generated matrix, examples, migration advice and known exclusions | Claims exceed demonstrated behavior |

### First pull requests

1. README and design documents, with status and attribution.
2. Reusable behavior corpus and benchmark harness without production changes.
3. Operation inventory, host policy snapshots and tests for cross-environment cache isolation.
4. Root budget and sticky abort with nested evaluation and callback tests.
5. Frontend input limits and metered standard library adapters, split by module.
6. Checked-program handoff and artifact metadata visitor, preserving the warm script path.
7. Module headers and visibility, followed by the independent language, dependency and native tracks.

Keep experimental targets opt-in until they meet their gates. If a target fails qualification, disable that target or operation without weakening interpreter protections or changing existing script semantics.

---

## YAML manifest example

Save the following block as `kotl-manifest.example.yaml`, including the opening and closing document markers and the final newline.

```yaml
---
format: 1
registry: "core-1"
producer:
  compiler: "kotl-example-1"
  language: "kotl-1"
component:
  coordinates: "com.example:geometry:1.2.0"
  variant: "jvm-sources"
  sourceSets:
    - "main"
  archiveSha256: "dfcfd2e078075dcf991b58b176e75885927fcd5dd442d39d2dd2de4885b47925"
status: "indexed"
requirements:
  features: []
  apiIds: []
  capabilities: []
  unknown:
    - "signature:java.io.File"
    - "unresolved:file.writeText"
dependencies: []
files:
  - path: "src/geometry/Example.kt"
    sha256: "c6294864a850e2c6befa3a1aefbbb473633f1478c5576b130231ab05bb93326c"
    status: "indexed"
    requirements:
      features: []
      apiIds: []
      capabilities: []
      unknown:
        - "signature:java.io.File"
        - "unresolved:file.writeText"
    declarations:
      - id: "com.example:geometry:1.2.0#geometry.clamp(kotlin.Int)"
        start: 18
        end: 62
        status: "checked"
        requirements:
          features: []
          apiIds: []
          capabilities: []
          unknown: []
        references: []
      - id: "com.example:geometry:1.2.0#geometry.save(kotlin.Int,java.io.File)"
        start: 64
        end: 137
        status: "indexed"
        requirements:
          features: []
          apiIds: []
          capabilities: []
          unknown:
            - "signature:java.io.File"
            - "unresolved:file.writeText"
        references: []
checks: []
...
```

---

## YAML manifest schema

Save the following block as `kotl-manifest.schema.yaml`, including the opening and closing document markers and the final newline.

```yaml
---
$schema: "https://json-schema.org/draft/2020-12/schema"
title: "Kotl source compatibility manifest, draft format 1"
type: "object"
additionalProperties: false
required:
  - "format"
  - "registry"
  - "producer"
  - "component"
  - "status"
  - "requirements"
  - "dependencies"
  - "files"
  - "checks"
properties:
  format:
    const: 1
  registry:
    type: "string"
    minLength: 1
  producer:
    type: "object"
    additionalProperties: false
    required:
      - "compiler"
      - "language"
    properties:
      compiler:
        type: "string"
        minLength: 1
      language:
        type: "string"
        minLength: 1
  component:
    type: "object"
    additionalProperties: false
    required:
      - "coordinates"
      - "variant"
      - "sourceSets"
      - "archiveSha256"
    properties:
      coordinates:
        type: "string"
        minLength: 1
      variant:
        type: "string"
        minLength: 1
      sourceSets:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 1
        uniqueItems: true
      archiveSha256:
        $ref: "#/$defs/sha256"
  status:
    enum:
      - "indexed"
      - "checked"
  requirements:
    $ref: "#/$defs/requirements"
  dependencies:
    type: "array"
    items:
      type: "string"
      minLength: 1
    minItems: 0
    uniqueItems: true
  files:
    type: "array"
    items:
      $ref: "#/$defs/file"
    minItems: 1
    uniqueItems: true
  checks:
    type: "array"
    items:
      $ref: "#/$defs/check"
    minItems: 0
    uniqueItems: true
$defs:
  sha256:
    type: "string"
    pattern: "^[0-9a-f]{64}$"
  requirements:
    type: "object"
    additionalProperties: false
    required:
      - "features"
      - "apiIds"
      - "capabilities"
      - "unknown"
    properties:
      features:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 0
        uniqueItems: true
      apiIds:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 0
        uniqueItems: true
      capabilities:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 0
        uniqueItems: true
      unknown:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 0
        uniqueItems: true
  declaration:
    type: "object"
    additionalProperties: false
    required:
      - "id"
      - "start"
      - "end"
      - "status"
      - "requirements"
      - "references"
    properties:
      id:
        type: "string"
        minLength: 1
      start:
        type: "integer"
        minimum: 0
      end:
        type: "integer"
        minimum: 0
      status:
        enum:
          - "indexed"
          - "checked"
      requirements:
        $ref: "#/$defs/requirements"
      references:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 0
        uniqueItems: true
  file:
    type: "object"
    additionalProperties: false
    required:
      - "path"
      - "sha256"
      - "status"
      - "requirements"
      - "declarations"
    properties:
      path:
        type: "string"
        minLength: 1
      sha256:
        $ref: "#/$defs/sha256"
      status:
        enum:
          - "indexed"
          - "checked"
      requirements:
        $ref: "#/$defs/requirements"
      declarations:
        type: "array"
        items:
          $ref: "#/$defs/declaration"
        minItems: 0
        uniqueItems: true
  check:
    type: "object"
    additionalProperties: false
    required:
      - "profile"
      - "profileSha256"
      - "scope"
      - "rootIds"
      - "scopeSha256"
      - "graphSha256"
      - "method"
      - "result"
      - "assumptions"
    properties:
      profile:
        type: "string"
        minLength: 1
      profileSha256:
        $ref: "#/$defs/sha256"
      scope:
        enum:
          - "public-api"
          - "selected-api"
      rootIds:
        type: "array"
        minItems: 1
        uniqueItems: true
        items:
          type: "string"
          minLength: 1
      scopeSha256:
        $ref: "#/$defs/sha256"
      graphSha256:
        $ref: "#/$defs/sha256"
      method:
        enum:
          - "static"
          - "static-and-executed"
      result:
        enum:
          - "passed"
          - "failed"
          - "conditional"
      assumptions:
        type: "array"
        items:
          type: "string"
          minLength: 1
        minItems: 0
        uniqueItems: true
...
```

---

## Addendum — Extreme Memory Management (XMM)

*Explicit memory and ownership control · Roadmap status: **Post-MVP Roadmap** (not part of MVP Phases 0–9; scheduled after MVP qualification). Required language capability on the roadmap; optional developer usage by default.*

### 1. Purpose

Kotl shall support explicit lifetime and ownership control through three standard library functions, including one overload.

These functions supplement automatic compiler inference, allowing developers to express memory-management intent, establish enforceable lifetime boundaries and satisfy stricter project-specific development policies.

They must preserve Kotl's existing design principles.

- Ordinary Kotlin syntax.
- No new language keywords.
- No mandatory ownership types.
- No mandatory annotations.
- No manual deallocation.
- No implicit weakening of memory safety.
- Full interpreter compatibility.
- No inherent runtime overhead where statically resolvable.

### 2. Public API

The following conceptual signatures define the public API.

```kotlin
inline fun <R> reclaim(block: () -> R): R

inline fun <T, R> borrow(value: T, block: (T) -> R): R

fun <T> surrender(value: T): T

inline fun <T, R> surrender(value: T, block: (T) -> R): R
```

| Function | Semantics |
|---|---|
| `reclaim { }` | Establishes an explicit allocation lifetime boundary. |
| `borrow(value) { }` | Establishes temporary, non-escaping access without ownership transfer. |
| `surrender(value)` | Explicitly relinquishes ownership through an expression. |
| `surrender(value) { }` | Explicitly relinquishes ownership to a scoped operation. |

These functions are compiler-recognized intrinsics exposed through ordinary Kotl standard library declarations.

Recognition must use resolved declaration identity. User-defined functions with matching names must never acquire intrinsic semantics accidentally.

The initial implementation may recognize the scoped operations directly without requiring complete support for general Kotlin inline semantics.

### 3. `reclaim`

Establishes an explicit upper bound on the lifetime of temporary allocations performed within its scope.

```kotlin
while (true) {
    reclaim {
        val message = receive()
        val payload = decode(message)

        process(payload)
    }
}
```

The compiler guarantees that scoped temporary storage is reclaimable on every exit path.

**Requirements**

- Support nested reclamation scopes.
- Preserve access to valid outer-scope objects.
- Prevent unsafe references from escaping.
- Account for allocations performed through transitive function calls.
- Handle early returns, loop exits and supported exception paths.
- Prevent silent lifetime promotion beyond an explicit reclamation boundary.
- Permit independent return values.

```kotlin
val temperature = reclaim {
    val json = parseJson(payload)
    json.temperature.toFloat()
}
```

Invalid example:

```kotlin
var retained: Packet? = null

reclaim {
    retained = receive()
}
```

Compilation must fail when `receive()` produces an object whose storage belongs to the reclamation scope.

**Implementation**

The compiler may implement reclamation through:

- Stack storage.
- Static storage reuse.
- Compiler-managed memory regions.
- Internal arena allocation.
- Complete allocation elimination.

The language guarantees reclamation semantics independently of the underlying storage mechanism.

An internal arena allocator remains an implementation option. It is never required as a developer-facing abstraction.

### 4. `borrow`

Establishes temporary access to an existing value without transferring its ownership.

```kotlin
borrow(packet) {
    it.normalize()
    validate(it)
}
```

Borrowing permits mutation by default.

Kotl retains ordinary Kotlin reference and mutation semantics wherever they are memory-safe.

**Shared borrowing**

```kotlin
borrow(buffer) { first ->
    borrow(buffer) { second ->
        first[0] = 42
        println(second[0])
    }
}
```

This is valid under sequential execution, provided storage remains valid throughout.

Multiple mutable aliases are permitted. Exclusive mutable borrowing is not a universal language requirement.

**Restrictions**

The compiler must reject any operation that:

- Allows a borrowed reference to escape its permitted lifetime.
- Transfers ownership of the borrowed object.
- Invalidates storage required by a live borrow.
- Introduces an unsafe concurrent memory access.
- Violates a verified resource ownership contract.

```kotlin
borrow(packet) {
    queue.enqueue(surrender(it))
}
```

Invalid because the borrowed reference does not carry transferable ownership.

```kotlin
borrow(packet) {
    retained = it
}
```

Invalid when the assignment would retain the borrow beyond the block.

**Returning independent values**

```kotlin
val checksum = borrow(buffer) {
    calculateChecksum(it)
}
```

Valid when the result is independent of the borrowed storage.

**Mutation analysis**

The compiler must independently infer read, write, retention and invalidation effects.

A separate `borrowMutable()` function is deliberately excluded. Developers should not have to distinguish between immutable and mutable borrowing merely to satisfy the memory model.

Where exclusivity is genuinely required, including certain hardware, DMA and concurrency operations, the compiler must establish it automatically or reject the operation.

### 5. `surrender`

Explicitly relinquishes ownership of a value.

```kotlin
queue.enqueue(surrender(packet))
```

The original binding becomes unusable after surrender until legally reassigned.

```kotlin
val packet = receive()

queue.enqueue(surrender(packet))

println(packet.size) // Compilation error
```

Ownership may also be transferred through assignment or return.

```kotlin
val destination = surrender(source)

return surrender(result)
```

**Requirements**

- Verify that the surrendered value carries transferable ownership.
- Reject surrender through a borrowed reference.
- Reject surviving aliases that would violate the transfer.
- Verify that destination storage and lifetime requirements are satisfied.
- Preserve object identity where observable.
- Never introduce an implicit deep copy.
- Never bypass an explicit reclamation boundary.
- Verify reclamation of displaced owned values during replacement.

A surrender operation does not necessarily require physically moving data. The implementation may transfer a reference, reuse existing storage or change its compile-time ownership assignment.

**Conditional ownership**

```kotlin
if (connected) {
    transmit(surrender(packet))
}

inspect(packet)
```

The final operation is invalid because `packet` may already have been surrendered.

The compiler must perform path-sensitive ownership analysis and reject uses that cannot establish definite ownership availability.

For the initial implementation, surrender operands should be restricted to identifiable ownership locations whose state can be tracked soundly. Partial moves from arbitrary object fields and collection elements may be deferred.

### 6. Scoped `surrender` overload

The scoped overload provides an alternative where the destination operation is more naturally expressed as a lambda.

```kotlin
surrender(packet) {
    queue.enqueue(it)
}

surrender(config) {
    controller.configure(it)
}
```

The supplied value enters the block as an owned value. Ownership of the original binding is relinquished when the operation begins.

The block must execute exactly once and synchronously. Its owned value may be consumed, returned, retained by a verified destination or automatically reclaimed when no longer needed.

```kotlin
val result = surrender(packet) {
    process(it)
}
```

The result must have a valid, independently verified lifetime.

The compiler must verify ownership on all paths, including failure paths. A failed operation does not implicitly restore the original binding.

The scoped overload and expression form must produce equivalent ownership semantics where their operations are equivalent.

### 7. Automatic inference

All three functions remain optional under the default policy.

```kotlin
fun handleMessage(bytes: ByteArray) {
    val message = decode(bytes)
    val config = parseConfig(message)

    validate(config)
    controller.configure(config)
}
```

The compiler should automatically establish temporary allocation lifetimes, borrowing relationships and ownership transfers wherever possible.

Equivalent explicitly controlled code might be:

```kotlin
fun handleMessage(bytes: ByteArray) {
    val config = reclaim {
        val message = borrow(bytes) {
            decode(it)
        }

        parseIndependentConfig(message)
    }

    borrow(config) {
        validate(it)
    }

    surrender(config) {
        controller.configure(it)
    }
}
```

The explicit version imposes additional developer-declared constraints. Both versions remain subject to the same fundamental safety requirements.

**Last-use lifetime inference**

The compiler must use actual liveness wherever practical.

```kotlin
val packet = receive()
val payload = packet.payload

val checksum = calculateChecksum(payload)

transmit(surrender(packet))
```

The transfer is permitted if the compiler establishes that no conflicting `payload` reference remains live.

Lexical scope alone must not unnecessarily extend borrowing requirements.

No explicit `drop()`, `free()`, `dispose()` or `release()` memory-management operation is introduced.

### 8. Configurable explicitness

The compiler shall support independent policies for reclamation, borrowing and ownership transfer.

The purpose is to allow applications to demand explicit developer intent wherever the compiler cannot establish that an explicit operation is unnecessary.

Explicitness and safety verification are separate concerns.

**Gradle configuration**

```kotlin
kotl {
    embedded {
        memory {
            requireExplicitReclaim = true
            requireExplicitBorrow = false
            requireExplicitSurrender = true
        }
    }
}
```

Equivalent configuration shall be available to interpreter environments and compile-time compatibility validation.

**Compiler flags**

| Flag | Default | Behaviour |
|---|---|---|
| `-Xkotl-require-explicit-reclaim` | `false` | Require explicit reclamation boundaries where their necessity cannot be ruled out. |
| `-Xkotl-require-explicit-borrow` | `false` | Require explicit borrowing where nontrivial access and retention relationships cannot be ruled out. |
| `-Xkotl-require-explicit-surrender` | `false` | Require explicit surrender where an ownership transfer occurs or cannot be ruled out. |
| `-Xkotl-require-explicit-memory` | `false` | Enable all three requirements. |

Individual settings must be independently configurable through target profiles.

**Enforcement philosophy**

Strict explicitness must not force developers to decorate every allocation, function argument or assignment.

The compiler must distinguish between:

1. Operations proven to require no explicit memory-management intent.
2. Operations where explicit intent is required by the configured policy.
3. Operations that cannot be verified as safe.

Only the second category is resolved through mandatory explicit syntax. The third remains a compilation error regardless of configuration.

| Situation | Default | Explicit policy |
|---|---|---|
| Primitive arithmetic | Infer | Infer |
| Simple local object with proven lifetime | Infer | Infer |
| Non-escaping access to a local value | Infer | Infer |
| Allocation eliminated during compilation | Infer | Infer |
| Temporary allocations with uncertain reclamation boundaries | Infer if safe | Require `reclaim` |
| Nontrivial temporary access to shared storage | Infer if safe | Require `borrow` |
| Ownership transferred to persistent storage | Infer if safe | Require `surrender` |
| Escaping closure retaining owned state | Infer if safe | Require applicable explicit operations |
| Unbounded allocation | Reject | Reject |
| Dangling reference | Reject | Reject |
| Unsafe concurrent access | Reject | Reject |

When explicitness is enabled, uncertainty must be resolved conservatively. The absence of proof that an explicit operation is unnecessary should trigger a requirement for explicit intent where that intent can be meaningfully expressed and verified.

**Eligibility analysis**

Explicitness diagnostics shall be based on stable semantic facts, including:

- Allocation lifetime.
- Escape behavior.
- Reference liveness.
- Ownership transitions.
- Retention effects.
- Aliasing relationships.
- Loop and callback boundaries.
- Storage invalidation.
- Execution-context transitions.

Requirements must be deterministic and independent of incidental backend optimization decisions. An optimization-level change must not unexpectedly change which source expressions require explicit ownership syntax.

### 9. Diagnostics and tooling

The compiler should identify the smallest meaningful expression or scope requiring explicit intent.

**Missing surrender**

```text
KOTL-XMM-101  Explicit ownership transfer required

  12 | queue.enqueue(packet)
                     ^^^^^^

The destination retains ownership of packet.

Suggested fix:
    queue.enqueue(surrender(packet))
```

**Missing reclamation boundary**

```text
KOTL-XMM-102  Explicit reclamation boundary required

  18 | val message = receive()
  19 | val payload = decode(message)
  20 | process(payload)

Temporary storage crosses a lifetime boundary requiring
explicit reclamation under the current target policy.

Suggested fix:
    reclaim {
        val message = receive()
        val payload = decode(message)
        process(payload)
    }
```

**Missing borrow**

```text
KOTL-XMM-103  Explicit borrowing required

  24 | process(buffer)
               ^^^^^^

The selected memory policy requires an explicit
non-retention boundary for this access.

Suggested fix:
    borrow(buffer) { process(it) }
```

Suggested fixes must only be offered where the compiler can verify that the replacement is legal and preserves the intended observable behavior.

Diagnostics should support future IDE quick fixes.

### 10. Standard library and dependency integration

Ownership analysis must extend across dependency boundaries.

Compiler-generated compatibility metadata shall include relevant memory effects alongside existing language feature requirements.

```yaml
---
memory:
  functions:
    checksum:
      parameters:
        data:
          access: read
          retained: false
          consumed: false

    normalize:
      parameters:
        packet:
          access: write
          retained: false
          consumed: false

    enqueue:
      parameters:
        packet:
          retained: true
          consumed: true

    payload:
      parameters:
        packet:
          access: read
          consumed: false
      returns:
        aliases: packet.payload
...
```

This is an illustrative extension to the compatibility metadata specification. The corresponding schema must be versioned and updated before implementation.

Requirements include:

- Automatic effect inference during compilation.
- Transitive ownership and retention analysis.
- Support for ordinary Kotlin dependencies without author-provided metadata.
- Verification of published contracts against available implementations.
- Explicit contracts for trusted native bindings.
- Cache invalidation when relevant effects change.
- Compatibility diagnostics for changed ownership contracts.

A retained reference must not automatically be classified as an ownership transfer. Shared retention and exclusive ownership are separate relationships.

Published metadata must never substitute for required safety verification.

Explicit usage policies should apply to application sources by default, with independently configurable enforcement for dependency sources. Third-party dependencies remain subject to mandatory safety verification regardless of explicitness policy.

### 11. Interpreter implementation

All four signatures must be supported by the interpreter.

| Operation | Interpreter | Embedded compiler |
|---|---|---|
| `reclaim` | Execute scoped block and verify lifetime restrictions | Reclaim or reuse planned storage |
| `borrow` | Pass the existing reference to the scoped block | Verify temporary non-retaining access |
| `surrender` | Return the existing value with statically verified ownership transition | Transfer ownership or storage representation |
| Scoped `surrender` | Execute the block with transferred ownership | Lower to direct ownership transfer and block execution |

The interpreter must not require:

- Per-object ownership tables.
- Runtime reference counters.
- Borrow-tracking wrappers.
- Additional object headers.
- A separate allocator.
- Mandatory whole-program embedded verification for ordinary scripts.

Explicit memory operations must receive the necessary semantic verification during analysis.

Ordinary interpreted programs that do not use these features and do not request strict ownership verification must retain existing Kotl behavior.

Physical reclamation remains the responsibility of the managed host runtime. `reclaim` guarantees scoped lifetime semantics in the interpreter, without promising immediate host garbage collection.

All operations remain subject to existing sandbox capabilities, execution budgets and cancellation rules.

### 12. Implementation plan amendments

| Existing phase | Additional requirements |
|---|---|
| Phase 0 — Baseline | Establish performance and behavioral fixtures for aliasing, mutable references, escaping closures and lifetime-sensitive operations. |
| Phase 1 — Host controls | Introduce configurable ownership and explicitness policies without changing default script semantics. |
| Phase 2 — Shared frontend | Introduce allocation identity, ownership state, reference liveness, retention summaries and intrinsic recognition. |
| Phase 3 — Language | Implement all four signatures, interpreter execution, semantic verification and diagnostics (`KOTL-XMM-*`). |
| Phase 4 — Dependencies | Extend automatic compatibility metadata with ownership, retention, mutation and return-alias effects. |
| Phase 5 — Native prototype | Lower verified memory operations without unnecessary runtime machinery. |
| Phase 6 — Storage verifier | Enforce ownership transfer, scoped reclamation, non-escaping borrowing and last-use analysis across the complete reachable program. |
| Phase 7 — Library lowering | Verify ownership effects across collections, closures, sequences, strings and specialized library functions. |
| Phase 8 — RP2040 qualification | Validate explicit and inferred variants against equivalent interpreter execution and native memory evidence. |
| Phase 9 — Further targets | Extend verification to target-specific DMA, interrupt, callback and concurrency requirements. |

### 13. Acceptance criteria

- All three memory operations and the scoped `surrender` overload are implemented.
- Ordinary Kotl applications require no explicit memory syntax by default.
- All explicitness flags operate independently and collectively.
- Explicit declarations cannot bypass safety verification.
- Safe sequential mutable aliasing remains supported.
- Unsafe lifetime escapes and ownership violations are rejected.
- Nested reclamation scopes work correctly.
- Last-use analysis permits ownership transitions after conflicting references cease to be live.
- Ownership effects are verified transitively across dependencies.
- Interpreter and compiled implementations agree on observable semantics.
- Existing interpreter workloads incur no mandatory runtime ownership bookkeeping.
- Equivalent inferred and explicit programs produce equivalent optimized storage plans where their lifetime constraints are identical.
- No custom ownership types, new language keywords or mandatory annotations are introduced.

The compiler owns memory safety. The developer may explicitly control memory lifetimes and ownership. The target determines how much of that control must be expressed in source.
