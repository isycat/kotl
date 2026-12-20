# Kotl

Kotl is a small, statically checked subset of Kotlin for sandboxed scripting inside an application. The application chooses which operations a script can perform. Script authors use familiar Kotlin functions, classes, lambdas, null safety and collections.

dittoCAD uses Kotl to evaluate designs in the app. A host can prepare its library once, check a script and run it repeatedly as inputs change. Keeping that edit–run cycle fast, including in a browser, is a core design constraint.

## What Kotl is for

- **Give users a familiar scripting language.** Prefer Kotlin syntax and standard library names. Document differences and report unsupported code at its source.
- **Keep the host in control.** Expose selected functions, properties and types. A script gets no ambient access to the host classpath, filesystem or network.
- **Keep execution lightweight.** Share checked libraries, keep each program's state separate and avoid paying for optional features in the common path.
- **Make behavior portable.** The interpreter defines how Kotl programs behave. The proposed embedded compiler must run the same code under stricter resource constraints.

Kotl does not promise to compile every Kotlin program or load arbitrary JVM libraries. A host binding can grant substantial authority. Install only the operations a script needs.

## Run a script in a host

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

## Current implementation

The Gradle build contains `:interpreter`, `:stdlib` and `:stdlib-generator`. When built standalone, it also includes the non-published verification and benchmark harnesses `:benchmarks`, `:benchmarks:wasm-minimal` and `:benchmarks:wasm-full` (excluded automatically when Kotl is consumed as an included build). The interpreter and library declare JVM, Wasm/JS, Linux x64 and Arm64, Windows x64, macOS x64 and Arm64, iOS Arm64 and Arm64 simulator targets. These targets run the interpreter. See the [interpreter build](interpreter/build.gradle.kts) and [library build](stdlib/build.gradle.kts) for the exact matrix.

Run the JVM and standalone V8 tests with the Gradle wrapper.

```sh
./gradlew :interpreter:jvmTest :interpreter:wasmJsD8Test :stdlib:jvmTest :stdlib:wasmJsD8Test
```

CI also runs `./gradlew check --parallel -PCICD=GitHubActions` on Linux, Windows and macOS. Target availability depends on the build host.

## Proposed work

The [design and implementation plan](doc/design/Kotl-design-and-implementation-plan.md) (tracked in [progress.md](doc/design/progress.md)) describes stronger resource controls, compatible Kotlin source dependencies from Maven repositories and a Gradle target for compiling firmware for RP2040, RP2350 and ESP32 devices. These features are proposals. There is no MCU backend in this revision.

The aim is to run a program against simulated devices through the interpreter, then compile it with bounded storage and link only the code it needs. Firmware authors should not have to learn a second language or a memory-management API.

## Origins

Kotl is a fork of [Kotlite](https://github.com/sunny-chung/kotlite) by Sunny Chung, under the [MIT license](LICENSE). The [inherited manual](doc/usermanual/) and [upstream documentation](https://sunny-chung.github.io/kotlite/) describe an earlier feature set and are retained as historical reference until their claims have executable coverage. Some differences, especially language features, supported hosts and execution limits, are substantial. Consult the fork's [interpreter tests](interpreter/src/commonTest/kotlin/com/sunnychung/lib/multiplatform/kotlite/test) and [standard library tests](stdlib/src/commonTest/kotlin) for current examples.
