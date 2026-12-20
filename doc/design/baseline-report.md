# Phase 0 Baseline Report

Baseline evidence captured before any production code changes to `:interpreter`, `:stdlib`, or `:stdlib-generator`.

- **Base revision**: `3ddf986e9cbc071bc01de1f90daff448c87bcd7c`
- **Captured on**: `2026-12-20`
- **Host**: Windows 11 `10.0` (`amd64`), local development workstation (not a GitHub Actions runner; cross-machine wall times must not be compared directly)
- **Toolchain versions**:
  - Gradle: `9.4.0`
  - Kotlin: `2.4.21`
  - JVM: Oracle JDK `21.0.7+8-LTS-245`
  - V8 `d8`: `v8-win64-rel-15.0.45`
  - Binaryen: `binaryen-version_130`
- **Raw machine-readable archives**:
  - [phase0-jvm.yaml](baselines/phase0-jvm.yaml)
  - [phase0-wasm.yaml](baselines/phase0-wasm.yaml)
  - [operation-inventory.yaml](operation-inventory.yaml)

---

## 1. Reproducible Commands

```sh
# Clean test matrix (JVM, Wasm/d8, mingwX64 on Windows)
./gradlew check --parallel -PCICD=GitHubActions --no-daemon

# Regenerate and verify operation inventory (856 entries)
./gradlew :benchmarks:generateOperationInventory :benchmarks:jvmTest --no-daemon

# 5-process JVM baseline benchmark suite (50 warmup, 5 init warmup, 35 measured iterations/process = 175 samples)
./gradlew :benchmarks:runJvmBenchmarks --no-daemon

# Build Binaryen-optimized isolated minimal-host, isolated full-host, and benchmark Wasm bundles
./gradlew :benchmarks:wasm-minimal:wasmJsProductionExecutableCompileSync \
  :benchmarks:wasm-full:wasmJsProductionExecutableCompileSync \
  :benchmarks:wasmJsProductionExecutableCompileSync --no-daemon

# Measure raw/gzip-9 Wasm sizes and run 5-process V8 d8 benchmarks (15 warmup, 3 init warmup, 30 measured/process = 150 samples)
python benchmarks/scripts/measure_wasm.py 5 benchmarks/build/reports/benchmarks/wasm-baseline.yaml
```

---

## 2. Clean Test Suite Baseline

| Module & Target | Tests | Skipped | Failures |
|---|---:|---:|---:|
| `:interpreter:jvmTest` | 1,039 | 13 | 0 |
| `:interpreter:wasmJsD8Test` | 1,039 | 13 | 0 |
| `:interpreter:mingwX64Test` | 1,039 | 13 | 0 |
| `:stdlib:jvmTest` (pre-corpus / with Phase 0 corpus) | 132 / 142 | 1 | 0 |
| `:stdlib:wasmJsD8Test` (pre-corpus / with Phase 0 corpus) | 132 / 142 | 1 | 0 |
| `:stdlib:mingwX64Test` (pre-corpus / with Phase 0 corpus) | 132 / 142 | 1 | 0 |
| `:benchmarks:jvmTest` (inventory drift + 12-workload smoke) | 2 | 0 | 0 |

---

## 3. Wasm Binary Size Baseline (Binaryen 130 Optimized)

Minimal-host (`:benchmarks:wasm-minimal`) and full-host (`:benchmarks:wasm-full`) executables are isolated standalone projects containing zero benchmark harness code.

| Bundle | Scope | Raw Bytes | Gzip-9 Bytes | SHA-256 (prefix) |
|---|---|---:|---:|---|
| Minimal host (`.wasm`, optimized) | `:interpreter` only (`area.kts` + `ExecutionLimits`) | 613,814 | **204,042** | `7bbc07997010...` |
| Minimal host (`.wasm`, unoptimized) | `:interpreter` only | 1,692,343 | 456,589 | `e42f1ecb02d0...` |
| Minimal host (`.mjs` glue) | `:interpreter` only | 3,245 | 1,183 | `e19f6a0b0a78...` |
| Full host (`.wasm`, optimized) | `:interpreter` + `:stdlib` (`AllStdLibModules`), isolated | 1,418,899 | **295,740** | `8abb20463221...` |
| Full host (`.wasm`, unoptimized) | `:interpreter` + `:stdlib`, isolated | 3,517,494 | 664,468 | `07b2152c0a95...` |
| Full host (`.mjs` glue) | `:interpreter` + `:stdlib`, isolated | 3,233 | 1,180 | `774027dd265c...` |

- Minimal-host cold `d8` process startup + parse + analyze + eval: **58.03 ms p50** (min 56.08 ms, max 60.34 ms across 5 fresh `d8` processes).
- Full-host cold `d8` process startup + `AllStdLibModules` + parse + analyze + eval: **156.93 ms p50** (min 154.17 ms, max 166.30 ms across 5 fresh `d8` processes).

---

## 4. JVM Baseline Measurements (5 Fresh Processes, 175 Warm Samples/Workload)

Suite SHA-256: `65c7cb64607e1dda828225fc45bd4434115ab24149a956f2ba7cdb69814a7a4a`

| Workload | Kind | Checksum | Cold First p50 (ms) | Warm p50 (ms) | Warm p95 (ms) | Time Spread | Alloc p50 (KiB) | Alloc Spread |
|---|---|---|---:|---:|---:|---:|---:|---:|
| `init-env-base` | init | `a1c2c0bc918c8e72` | 59.75 | 0.52 | 0.98 | 34.7% | 539.6 | 0.00% |
| `init-env-allstdlib` | init | `30c7bbfe9774efe6` | 173.00 | 10.67 | 18.37 | 10.5% | 37,644.0 | 0.00% |
| `prepare-builtins-allstdlib` | init | `c7e96441c57afd86` | 152.89 | 14.29 | 34.21 | 4.8% | 61,205.2 | 1.11% |
| `parse-cad` | parse | `e28110722702079c` | 6.61 | 0.82 | 1.23 | 28.3% | 2,222.3 | 0.13% |
| `analyze-cad-prepared` | analyze | `e28110722702079c` | 71.68 | 3.22 | 5.59 | 32.0% | 5,201.8 | 0.34% |
| `reset-cad-only` | reset | `e28110722702079c` | 0.036 | **0.0031** | 0.0064 | 48.4% | **3.2** | 3.38% |
| `reset-eval-cad` | eval-warm | `e28110722702079c` | 4.25 | **1.19** | 2.36 | 51.1% | **2,767.6** | 0.10% |
| `eval-numeric-loop` | eval-warm | `4be98fa7f0d092e5` | 10.88 | **2.55** | 4.04 | 15.0% | **12,866.8** | 3.17% |
| `prepared-library-reuse` | eval-warm | `175cffb4ada237ef` | 1.97 | 0.62 | 1.20 | 73.1% | 1,734.7 | 2.72% |
| `collections-pipeline` | eval-warm | `d91b79daddaf1570` | 16.30 | 1.14 | 2.59 | 90.4% | 2,733.0 | 0.26% |
| `host-calls` | eval-warm | `3759f030b2702d36` | 1.51 | 0.75 | 0.99 | 46.2% | 1,498.8 | 1.91% |
| `storage-aliasing-closures` | eval-warm | `97fe2b43ed9b5784` | 15.62 | 6.76 | 9.28 | 58.1% | 17,615.9 | 0.92% |

---

## 5. V8 Wasm Baseline Measurements (5 Fresh `d8` Processes, 150 Warm Samples/Workload)

Suite checksum: `94880092419edb13`

| Workload | Kind | Checksum | Cold First p50 (ms) | Warm p50 (ms) | Warm p95 (ms) | Time Spread |
|---|---|---|---:|---:|---:|---:|
| `init-env-base` | init | `a1c2c0bc918c8e72` | 6.09 | 0.56 | 1.11 | 13.2% |
| `init-env-allstdlib` | init | `30c7bbfe9774efe6` | 37.42 | 24.39 | 29.10 | 4.0% |
| `prepare-builtins-allstdlib` | init | `c7e96441c57afd86` | 56.28 | 31.81 | 36.21 | 5.6% |
| `parse-cad` | parse | `e28110722702079c` | 2.28 | 0.93 | 1.27 | 18.3% |
| `analyze-cad-prepared` | analyze | `e28110722702079c` | 9.62 | 3.50 | 4.24 | 13.8% |
| `reset-cad-only` | reset | `e28110722702079c` | 0.042 | **0.002** | 0.003 | 100.0% (1–3 µs quantized) |
| `reset-eval-cad` | eval-warm | `e28110722702079c` | 2.79 | **1.41** | 2.04 | 21.7% |
| `eval-numeric-loop` | eval-warm | `4be98fa7f0d092e5` | 7.83 | **6.27** | 7.70 | 14.4% |
| `prepared-library-reuse` | eval-warm | `175cffb4ada237ef` | 1.06 | 0.81 | 1.01 | 8.3% |
| `collections-pipeline` | eval-warm | `d91b79daddaf1570` | 4.20 | 1.65 | 1.92 | 4.6% |
| `host-calls` | eval-warm | `3759f030b2702d36` | 1.48 | 1.04 | 1.28 | 10.0% |
| `storage-aliasing-closures` | eval-warm | `97fe2b43ed9b5784` | 13.88 | 11.14 | 12.81 | 8.9% |

---

## 6. Operation Inventory Summary

Generated automatically from live `:interpreter` + `:stdlib` registrations (including `ClassDefinition` member functions, constructible constructors, primitive `Comparable.compareTo` overrides, and interpreter intrinsics) into [operation-inventory.yaml](operation-inventory.yaml) and enforced by `:benchmarks:jvmTest` (`OperationInventoryTest`):

- **Total entries**: 856 (`Base`: 66, `Byte`: 65, `Collections`: 479, `Core`: 34, `IO`: 3, `Math`: 54, `Range`: 51, `Regex`: 6, `Text`: 98)
- **By origin**: 66 `base-library`, 644 `generated` (`:stdlib-generator`), 146 `handwritten`
- **By kind**: 44 `class`, 7 `constructor`, 38 `extension-property`, 751 `function`, 2 `global-property`, 4 `intrinsic`, 10 `member-function`
- **By sandbox review status**:
  - `safe-bounded`: 234
  - `needs-metering`: 472
  - `needs-precharge`: 140
  - `deny-or-isolate`: 6 (`Regex` class, constructor, and 4 functions)
  - `needs-output-cap`: 3 (`print` / `println` in `IOLibModule`)
  - `needs-sanitization`: 1 (`Throwable.name` exposing raw host exception class names)

---

## 7. Calibration of Design Section 10 Regression Thresholds

Measured cross-process variance on this Windows 11 workstation calibrates Design Section 10's regression gates as follows:

1. **Deterministic / low-variance hard gates**:
   - Minimal-host optimized Wasm gzip-9 growth: `<= +2%` (`204,042` bytes -> ceiling `208,122` bytes) unless justified and reviewed.
   - Full-host optimized Wasm gzip-9 growth: tracked against `295,740` bytes baseline.
   - JVM `allocBytes` p50 growth: `<= +3%` on workloads with `< 1.5%` cross-process spread (`init-env-base` 0.00%, `init-env-allstdlib` 0.00%, `prepare-builtins-allstdlib` 1.11%, `parse-cad` 0.13%, `analyze-cad-prepared` 0.34%, `reset-eval-cad` 0.10%, `collections-pipeline` 0.26%, `storage-aliasing-closures` 0.92%), and `<= +5%` on the 3 workloads with 1.9–3.4% JIT allocation variance (`host-calls` 1.91%, `prepared-library-reuse` 2.72%, `eval-numeric-loop` 3.17%, `reset-cad-only` 3.38%). Allocation counts are orders of magnitude cleaner than wall-clock timings on a desktop OS.
   - Zero drift in `operation-inventory.yaml` (`OperationInventoryTest`).
   - Zero backend or Gradle dependencies in `:interpreter` or `:stdlib`.
2. **Wall-clock timing gates (calibrated to measured noise)**:
   - On Wasm `d8` workloads above 1 ms (`init-env-allstdlib` 4.0%, `collections-pipeline` 4.6%, `prepare-builtins-allstdlib` 5.6%, `prepared-library-reuse` 8.3%, `storage-aliasing-closures` 8.9%, `host-calls` 10.0%), the proposed **5% median / 10% p95** investigation threshold is directly actionable on the low-spread cases (`<= 6%`) and warrants paired A/B confirmation on the 8–22% cases.
   - On desktop JVM warm timings with 50 warmup iterations, C2 tiered-compilation variance across fresh processes produces 10–90% median spread on sub-10 ms workloads (whereas `prepare-builtins-allstdlib` is 4.8% and `init-env-allstdlib` is 10.5%). On this workstation, single-run JVM wall-clock diffs must always be triaged alongside `allocBytes` p50 and confirmed with a paired back-to-back A/B run on the same machine before treating a timing delta as a regression.
3. **Outstanding CI baseline note**:
   - Pinned GitHub Actions runner measurements (Ubuntu/Windows/macOS) cannot be captured locally; run the exact commands in §1 on CI to record runner-specific references.
