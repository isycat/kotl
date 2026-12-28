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

The runtime API lives under `com.isycat.kotl` and provides `ExecutionEnvironment.sandboxed()` with bounded frontend, runtime, memory and output limits (see [Security.adoc](doc/usermanual/Security.adoc) for the full threat model and sandbox guarantees).

```kotlin
import com.isycat.kotl.KotlInterpreter
import com.isycat.kotl.model.ExecutionEnvironment

fun checkScript() {
    val env = ExecutionEnvironment.sandboxed()
    val program = KotlInterpreter(
        filename = "area.kts",
        code = """
            fun area(width: Int, height: Int) = width * height
            area(6, 7)
        """.trimIndent(),
        executionEnvironment = env
    )
    check(program.eval() == 42)
}
```

**Before accepting untrusted scripts**, use `ExecutionEnvironment.sandboxed()` (or an explicit `SandboxPolicy`), review all installed modules, and use an independently terminable, resource-limited worker or process when the threat model requires hard OS-level isolation.

## Repository modules & current implementation

The Gradle build contains:

- **Core interpreter & stdlib (multiplatform)**: `:interpreter`, `:stdlib` and `:stdlib-generator` — targeting JVM, Wasm/JS, Linux x64/Arm64, Windows x64, macOS x64/Arm64, and iOS Arm64/simulator. `:interpreter` and `:stdlib` have zero dependency on Gradle, YAML tooling, or compiler backends. Includes optional Extreme Memory Management (XMM) intrinsics (`reclaim { }`, `borrow(value) { }`, `surrender(value)`, `surrender(value) { }`) with zero mandatory runtime ownership bookkeeping and hot-path evaluation optimizations (**1.8x–7.0x faster** on JVM and **5.7x–28.7x faster** on V8 Wasm `d8` with **9.4x–44.3x** fewer JVM allocations).
- **Source ecosystem & Gradle plugin (JVM)**: `:source-index` (automatic compatibility manifest generation with versioned v2 `memory:` effect summaries, strict YAML 1.2 + Draft 2020-12 validation, bounded ZIP/KMP source indexing, sound reachability verification, `common-v1`/`embedded-strict-v1`/`trusted-v1` profiles) and `:kotl-gradle-plugin` (`com.isycat.kotl` & `com.isycat.kotl.application`: configuration-cache-safe per-target dependency graphs for common/interpreted/embedded/per-board, KMP `commonMain` & explicit `kotl-sources` priority, full `core-1` feature/limit/XMM monotonic policy narrowing, build-time zero-YAML Kotlin bundle codegen `generateKotlBundle<Profile>` auto-wired for JVM/Wasm/Native hosts, `compatibility { interpreter(); common(); embedded() }` publication gating, `printKotlPolicy`, all 10 `buildKotl*` embedded board tasks including Drop CTRL v1/v2 & `dittoKEYS`, and explicit standalone `flashKotlPico`).
- **Compiler & embedded C11 backend (JVM)**: `:compiler` (strict allowlist IR lowering over `tooling.v1`, whole-program reachability pruning, `IrOptimizer` constant folding/algebraic simplification/bounds-check elimination/zero-init elision/copy propagation/DCE, `tailrec` loop lowering, `IrVerifier`, `KOTL-XMM-*` static storage/ownership/alias/effect verifier with zero compiled XMM runtime overhead, and independent `StoragePlanValidator`) and `:compiler-embedded` (freestanding UB-free idiomatic C11 emitter, differential test harness across `:interpreter`, GCC and Clang UBSan, YAML 1.2 storage/source-map reports).
- **Embedded board adapters (JVM, 11 MCU targets)**:
  - `:board-pico` — unified pinned board definitions for **RP2040** (`Raspberry Pi Pico`, Cortex-M0+ `thumbv6m-none-eabi`), **RP2350 Arm** (`Raspberry Pi Pico 2`, Cortex-M33 `thumbv8m.main-none-eabi`), and **RP2350 RISC-V** (`Raspberry Pi Pico 2`, Hazard3 `rv32imac`), `PicoSimulator`, pure-Kotlin ELF32 + `.stack_sizes` + `ld.lld --Map` + `.note.kotl.build` `PostLinkEvidenceVerifier` (`WHOLE_IMAGE_STRICT` and `APPLICATION_ONLY`), matched handwritten C baselines (**0 B to -12 B** vs C), and standalone UF2 flashing. See the [RP2040 sensor example](doc/examples/rp2040-sensor/README.md).
  - `:board-esp32` — pinned **ESP32-C3** (`ESP32-C3-DevKitM-1`, `rv32imc`) and **ESP32-C6** (`ESP32-C6-DevKitC-1`, `rv32imac`, Wi-Fi 6 / BLE 5 / IEEE 802.15.4) ESP-IDF v5.3.2 component & standalone QEMU project generators (`CMakeLists.txt`, `Kconfig`, FreeRTOS task bootstrap in ESP-IDF byte units), `Esp32ReconnectSimulator`, resource/capability accounting (`MALLOC_CAP_SPIRAM = 0`), and `PostLinkEvidenceVerifier` strictly under `APPLICATION_ONLY` (explicitly naming external FreeRTOS/Wi-Fi/lwIP/newlib components and never claiming whole-image leak freedom).
  - `:board-mcus` — pinned bare-metal keyboard/controller MCU profiles for all 6 Drop CTRL v1/v2 & `dittoKEYS` targets: **ATSAMD51J18A** (Drop CTRL v1, Cortex-M4), **STM32F303** (Drop CTRL v2, Cortex-M4), **STM32F303xC** (GMMK Pro Rev1, Cortex-M4), **WB32F3G71** (GMMK Pro Rev2, Cortex-M3), **SN32F290** (AK820 Pro, Cortex-M0), and **CH582F** (AK820 Pro radio, RISC-V `rv32imac`), with bootloader flash-offset enforcement, matched handwritten C baselines (**-8 B to -12 B** vs C), and `WHOLE_IMAGE_STRICT` post-link proofs.
- **Verification & benchmark harnesses (standalone only)**: `:benchmarks`, `:benchmarks:wasm-minimal`, and `:benchmarks:wasm-full` (excluded automatically when Kotl is consumed as an included build).

### Verification & qualification status

- **Interpreter & standard library**: Verified across JVM, standalone V8 Wasm (`d8`), Linux x64, Windows x64, macOS Arm64, and iOS Simulator Arm64, plus generated [feature matrix](doc/design/feature-matrix.md) (**71/71** `core-1` features in `:interpreter`, **45/71** in strict no-float firmware C11 + `KOTL-XMM` including `tailrec` and XMM `reclaim`/`borrow`/`surrender`, with explicit diagnostics for the remaining **26/71**, zero compiler-exclusive features) and **1,710-entry** zero-`needs-*` operation inventory.
- **Extreme Memory Management (XMM)**: Fully implemented across `:interpreter` (semantic verifier, optional by default, `-Xkotl-require-explicit-*` policy flags, `KOTL-XMM-101..103` diagnostics, zero runtime bookkeeping), `:compiler` / `:compiler-embedded` (zero-byte compiled overhead proven on RP2040 ELF equivalence), and `:source-index` / `:kotl-gradle-plugin` (v2 `memory:` manifest metadata + `kotl { embedded { memory { ... } } }` DSL).
- **Embedded firmware (Tier 1 bare-metal ELFs, Tier 2 SDK builds, & Machine-Code Emulation CI)**:
  - **Tier 1 bare-metal ELFs**: Verified end-to-end with Clang + `ld.lld --gc-sections` across all **11 MCU targets** (RP2040, RP2350 Arm, RP2350 RISC-V, ESP32-C3, ESP32-C6, ATSAMD51J18A, STM32F303, STM32F303xC, WB32F3G71, SN32F290, CH582F) with **0 B / 0 B** unused-library Flash/RAM deltas, **0 B to -12 B** matched C parity, and archived qualification baselines in `doc/design/baselines/`.
  - **Tier 2 real SDK builds & Machine-Code Emulation (GitHub Actions `Embedded Hardware SDK & Emulation CI`)**: Verified live on public CI using official **Raspberry Pi Pico SDK 2.1.0** (`arm-none-eabi-gcc` + Hazard3 RISC-V GCC 14) producing real `.elf`/`.uf2` images for RP2040 (`0xe48bff56`), RP2350 Arm (`0xe48bff59`), and RP2350 RISC-V (`0xe48bff5a`); official **ESP-IDF v5.3.2** building real `.elf` + 4 MiB flash images for ESP32-C3 and ESP32-C6; official **Espressif QEMU (`qemu-system-riscv32 -M esp32c3`)** booting the real ESP-IDF v5.3.2 ESP32-C3 flash image (`KOTL_ESP32_RESULT=160`, `STACK_HWM_BYTES=1540`, `HEAP_BEFORE=321280`, `HEAP_AFTER=321280` — 0-byte heap delta); and **Unicorn Engine** executing real ARM & RISC-V machine-code traces across all 9 bare-metal MCUs with 0 faults.
  - **Physical silicon boards**: Physical bench hardware traces on attached physical boards remain tracked honestly as `pending_hardware` in [progress.md](doc/design/progress.md) and archived YAML reports.

## Running tests

Run the interpreter and standard library tests on JVM and standalone V8 (`d8`):

```sh
./gradlew :interpreter:jvmTest :interpreter:wasmJsD8Test :stdlib:jvmTest :stdlib:wasmJsD8Test
```

Run the full JVM compiler, source ecosystem, board qualification, Gradle plugin, and conformance matrix suite:

```sh
./gradlew :source-index:check :kotl-gradle-plugin:check :compiler:test :compiler-embedded:test :board-pico:test :board-esp32:test :board-mcus:test :benchmarks:jvmTest
```

CI runs `./gradlew check --parallel -PCICD=GitHubActions` on Linux, Windows and macOS (with LLVM `clang` + `ld.lld` provisioned for Tier 1 cross-compilation verification), `Embedded Hardware SDK & Emulation CI` (Tier 2 Pico SDK 2.1.0, ESP-IDF v5.3.2, Espressif QEMU ESP32-C3, and Unicorn machine-code execution across all 9 bare-metal MCUs), and `Publish` (all 9 publishable Maven artifacts to `repo.isycat.com`). Target availability depends on the build host.

## Design & progress records

- [Design and implementation plan](doc/design/Kotl-design-and-implementation-plan.md)
- [Living implementation progress, benchmarks & hardware tracker](doc/design/progress.md)
- [Generated language feature matrix](doc/design/feature-matrix.md)
- [Security & sandbox model](doc/usermanual/Security.adoc)
- [RP2040 sensor example](doc/examples/rp2040-sensor/README.md)

## Origins

Kotl is a fork of [Kotlite](https://github.com/sunny-chung/kotlite) by Sunny Chung, under the [MIT license](LICENSE). The [inherited manual](doc/usermanual/) and [upstream documentation](https://sunny-chung.github.io/kotlite/) describe an earlier feature set and are retained as historical reference where superseded by the [feature matrix](doc/design/feature-matrix.md) and [Security.adoc](doc/usermanual/Security.adoc). Consult the fork's [interpreter tests](interpreter/src/commonTest/kotlin/com/isycat/kotl/test) and [standard library tests](stdlib/src/commonTest/kotlin) for current examples.
