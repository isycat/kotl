# RP2040 Sensor Example & Storage Diagnostic Demo

This self-contained example demonstrates Kotl's RP2040 embedded workflow with ordinary Kotlin source code, zero custom memory-management annotations, and automatic compile-time storage verification (`KOTL-XMM-*`).

## Files

- [sensor-lib/SensorStats.kt](sensor-lib/SensorStats.kt) — Ordinary Kotlin library (`countAbove`) using a standard `Sequence<Int>` pipeline (`samples.asSequence().filter { it > threshold }.take(8).count()`), alongside an unused JVM-only function (`dumpToDisk(java.io.File)`) that `:source-index` excludes selectively.
- [app/Main.kt](app/Main.kt) — Minimal RP2040 sensor polling application reading 64 ADC samples per batch and driving the onboard LED (GPIO 25) via `writeLed(countAbove(samples, 2048) >= 4)`.
- [rejected/EscapingFrame.kt](rejected/EscapingFrame.kt) — Intentionally rejected program where a per-iteration formatted string escapes into persistent state, triggering `KOTL-XMM-004`.
- [rejected/expected-diagnostic.txt](rejected/expected-diagnostic.txt) — Archived human-readable counterexample diagnostic (`KOTL-XMM-004`) produced by `StorageAnalyzer`.
- [rejected/expected-report.yaml](rejected/expected-report.yaml) — Archived machine-readable LF-only YAML 1.2 verification report (explicitly terminated with `...`).

## Gradle Configuration & Verification

```kotlin
plugins {
    id("com.isycat.kotl")
}

kotl {
    sourceDirectories.from("app")
    embedded {
        rp2040 {
            entryFunction.set("main")
            evidenceScope.set("whole-image-strict")
            // Optional explicit BOOTSEL volume for opt-in `./gradlew :flashKotlPico`:
            // mountDirectory.set(layout.projectDirectory.dir("/media/user/RPI-RP2"))
        }
    }
}
```

- Run host simulation and Tier 1 Cortex-M0+ Thumb-1 ELF verification via `./gradlew :board-pico:test` or `./gradlew :buildKotlRp2040`.
- Flashing a connected Raspberry Pi Pico in BOOTSEL mode is strictly opt-in via `./gradlew :flashKotlPico` with an explicit `mountDirectory` containing `INFO_UF2.TXT` (`UF2 Bootloader` + `Board-ID: RPI-RP2`) and a built Tier 2 Pico SDK UF2 binary. Ordinary `build`, `check`, `test`, and `publish*` tasks **never** flash a connected board.
- Physical RP2040 hardware traces remain tracked as `pending_hardware` until executed on a physical board.
