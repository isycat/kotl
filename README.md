# Kotl

Kotl is a small, statically checked subset of Kotlin for sandboxed scripting inside an application and ahead-of-time embedded firmware compilation. The host chooses which operations a script can perform, and the interpreter defines the reference semantics that compiled targets must match.

dittoCAD uses Kotl to evaluate designs in the app. A host can prepare its library once, check a script and run it repeatedly as inputs change. Keeping that edit–run cycle fast, including in a browser, is a core design constraint.

## What Kotl is for

- **Give users a familiar scripting language.** Prefer Kotlin syntax and standard library names. Document exact interpreter and firmware support via the generated [feature matrix](doc/design/feature-matrix.md).
- **Keep the host in control.** Expose selected functions, properties and types via immutable `SandboxPolicy` profiles. A script gets no ambient access to the host classpath, filesystem, network or entropy.
- **Keep execution lightweight.** Share checked libraries, keep each program's state isolated via `forProgram()` and avoid paying for optional features in the common path.
- **Make behavior portable.** The interpreter defines how Kotl programs behave. The embedded compiler runs the same Kotlin code under static storage verification and whole-program reachability pruning, with no mandatory proprietary memory-management APIs or annotations.

Kotl does not promise to compile every Kotlin program or load arbitrary JVM libraries. A host binding can grant substantial authority. Install only the operations a script needs.

## Run a script in a host

The runtime API retains the original Kotlite package names for ABI compatibility and provides `ExecutionEnvironment.sandboxed()` with bounded frontend, runtime, memory and output limits (see [Security.adoc](doc/usermanual/Security.adoc) for the full threat model and sandbox guarantees).

```kotlin
import com.sunnychung.lib.multiplatform.kotlite.KotliteInterpreter
import com.sunnychung.lib.multiplatform.kotlite.model.ExecutionEnvironment
import com.sunnychung.lib.multiplatform.kotlite.model.IntValue

fun checkScript() {
    val env = ExecutionEnvironment.sandboxed()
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

**Before accepting untrusted scripts**, use `ExecutionEnvironment.sandboxed()` (or an explicit `SandboxPolicy`), review all installed modules, and use an independently terminable, resource-limited worker or process when the threat model requires hard OS-level isolation.

## Repository modules & current implementation

The Gradle build contains:

- **Core interpreter & stdlib (multiplatform)**: `:interpreter`, `:stdlib` and `:stdlib-generator` — targeting JVM, Wasm/JS, Linux x64/Arm64, Windows x64, macOS x64/Arm64, and iOS Arm64/simulator. `:interpreter` and `:stdlib` have zero dependency on Gradle, YAML tooling, or compiler backends.
- **Source ecosystem & Gradle plugin (JVM)**: `:source-index` (automatic compatibility manifest generation, strict YAML 1.2 + Draft 2020-12 validation, bounded ZIP/KMP source indexing, sound reachability verification, offline `ApprovedModuleBundle`) and `:kotl-gradle-plugin` (`com.isycat.kotl` configuration-cache-safe publication gating, lockfile verification, `buildKotlRp2040`, and explicit standalone `flashKotlPico`).
- **Compiler & embedded C11 backend (JVM)**: `:compiler` (strict allowlist IR lowering over `tooling.v1`, whole-program reachability pruning, `IrVerifier`, `KOTL-XMM-*` static storage & alias/effect verifier, and independent `StoragePlanValidator`) and `:compiler-embedded` (freestanding UB-free C11 emitter, differential test harness across `:interpreter`, GCC and Clang UBSan, YAML 1.2 storage/source-map reports).
- **Embedded board adapters (JVM)**:
  - `:board-pico` — unified pinned board definitions for **RP2040** (`Raspberry Pi Pico`, Cortex-M0+ `thumbv6m-none-eabi`, Pico SDK 1.5.0) and **RP2350 Arm** (`Raspberry Pi Pico 2`, Cortex-M33 `thumbv8m.main-none-eabi`, Pico SDK 2.0.0; Hazard3 RISC-V explicitly separate), `PicoSimulator`, pure-Kotlin ELF32 + `.stack_sizes` + `ld.lld --Map` + `.note.kotl.build` `PostLinkEvidenceVerifier` (`WHOLE_IMAGE_STRICT` and `APPLICATION_ONLY`), matched handwritten C baselines, and standalone UF2 flashing. See the [RP2040 sensor example](doc/examples/rp2040-sensor/README.md).
  - `:board-esp32` — pinned **ESP32-C3** (`ESP32-C3-DevKitM-1`, RISC-V `rv32imc`, ESP-IDF v5.3.2) component generator (`CMakeLists.txt`, `Kconfig`, FreeRTOS task bootstrap in ESP-IDF byte units), `Esp32ReconnectSimulator`, resource/capability accounting (`MALLOC_CAP_SPIRAM = 0`), and `PostLinkEvidenceVerifier` strictly under `APPLICATION_ONLY` (explicitly naming external FreeRTOS/Wi-Fi/lwIP/newlib components and never claiming whole-image leak freedom).
- **Verification & benchmark harnesses (standalone only)**: `:benchmarks`, `:benchmarks:wasm-minimal`, and `:benchmarks:wasm-full` (excluded automatically when Kotl is consumed as an included build).

### Verification & qualification status

- **Interpreter & standard library**: Verified across JVM and standalone V8 Wasm (`d8`), plus generated [feature matrix](doc/design/feature-matrix.md) (**68/68** `core-1` features in `:interpreter`, **39/68** in strict no-float firmware C11 with explicit diagnostics for the remaining **29/68**, zero compiler-exclusive features).
- **Embedded firmware (Tier 1 bare-metal ELF + Simulator + Desktop GCC/Clang UBSan)**: Verified end-to-end with Clang + `ld.lld --gc-sections` on RP2040 (`thumbv6m`), RP2350 Arm (`thumbv8m.main`), and ESP32-C3 (`rv32imc`), including 0 B/0 B unused-library Flash/RAM deltas, `.stack_sizes` call-graph peaks, and archived qualification baselines in `doc/design/baselines/`.
- **External SDK links (Tier 2) & physical hardware traces**: Full Pico SDK (`arm-none-eabi-gcc`) UF2 links, ESP-IDF `idf.py` builds, and physical RP2040/RP2350/ESP32-C3 board runs are tracked honestly as `unavailable` / `pending_hardware` in [progress.md](doc/design/progress.md) and the archived YAML reports whenever those external toolchains or physical boards are not attached.
- **Post-MVP roadmap**: Explicit memory-management intrinsics (`reclaim`, `borrow`, `surrender` — Extreme Memory Management / XMM) are specified as a post-MVP roadmap item in [Kotl-design-and-implementation-plan.md](doc/design/Kotl-design-and-implementation-plan.md) and are not required by ordinary Kotl programs.

## Running tests

Run the interpreter and standard library tests on JVM and standalone V8 (`d8`):

```sh
./gradlew :interpreter:jvmTest :interpreter:wasmJsD8Test :stdlib:jvmTest :stdlib:wasmJsD8Test
```

Run the full JVM compiler, source ecosystem, board qualification, Gradle plugin, and conformance matrix suite:

```sh
./gradlew :source-index:test :kotl-gradle-plugin:test :compiler:test :compiler-embedded:test :board-pico:test :board-esp32:test :benchmarks:jvmTest
```

CI runs `./gradlew check --parallel -PCICD=GitHubActions` on Linux, Windows and macOS (with LLVM `clang` + `ld.lld` provisioned for Tier 1 cross-compilation verification). Target availability depends on the build host.

## Design & progress records

- [Design and implementation plan](doc/design/Kotl-design-and-implementation-plan.md)
- [Living implementation progress, benchmarks & hardware tracker](doc/design/progress.md)
- [Generated language feature matrix](doc/design/feature-matrix.md)
- [Security & sandbox model](doc/usermanual/Security.adoc)
- [RP2040 sensor example](doc/examples/rp2040-sensor/README.md)

## Origins

Kotl is a fork of [Kotlite](https://github.com/sunny-chung/kotlite) by Sunny Chung, under the [MIT license](LICENSE). The [inherited manual](doc/usermanual/) and [upstream documentation](https://sunny-chung.github.io/kotlite/) describe an earlier feature set and are retained as historical reference where superseded by the [feature matrix](doc/design/feature-matrix.md) and [Security.adoc](doc/usermanual/Security.adoc). Consult the fork's [interpreter tests](interpreter/src/commonTest/kotlin/com/sunnychung/lib/multiplatform/kotlite/test) and [standard library tests](stdlib/src/commonTest/kotlin) for current examples.
