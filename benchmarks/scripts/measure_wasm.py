#!/usr/bin/env python3
"""Reproducible Wasm binary size and multi-process V8 (d8) benchmark runner for Kotl."""

import gzip
import hashlib
import math
import platform
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
D8_CANDIDATES = sorted(p for p in (ROOT / "build" / "tools" / "d8").glob("*/d8*") if p.is_file() and p.name in ("d8", "d8.exe"))
D8_EXE = D8_CANDIDATES[-1] if D8_CANDIDATES else None

MINIMAL_OPT_DIR = ROOT / "benchmarks" / "wasm-minimal" / "build" / "compileSync" / "wasmJs" / "main" / "productionExecutable" / "optimized"
MINIMAL_RAW_DIR = ROOT / "benchmarks" / "wasm-minimal" / "build" / "compileSync" / "wasmJs" / "main" / "productionExecutable" / "kotlin"
FULL_OPT_DIR = ROOT / "benchmarks" / "wasm-full" / "build" / "compileSync" / "wasmJs" / "main" / "productionExecutable" / "optimized"
FULL_RAW_DIR = ROOT / "benchmarks" / "wasm-full" / "build" / "compileSync" / "wasmJs" / "main" / "productionExecutable" / "kotlin"
BENCH_OPT_DIR = ROOT / "benchmarks" / "build" / "compileSync" / "wasmJs" / "main" / "productionExecutable" / "optimized"


def require_single(directory: Path, pattern: str, predicate=lambda _: True) -> Path:
    matches = sorted(p for p in directory.glob(pattern) if predicate(p))
    if not matches:
        sys.exit(
            f"Missing expected Wasm artifact matching {pattern} in {directory}. "
            "Build first with: ./gradlew :benchmarks:wasm-minimal:wasmJsProductionExecutableCompileSync "
            ":benchmarks:wasm-full:wasmJsProductionExecutableCompileSync :benchmarks:wasmJsProductionExecutableCompileSync"
        )
    return matches[0]


def file_metrics(path: Path) -> dict:
    data = path.read_bytes()
    gz = gzip.compress(data, compresslevel=9, mtime=0)
    return {
        "file": str(path.relative_to(ROOT)).replace("\\", "/"),
        "rawBytes": len(data),
        "gzip9Bytes": len(gz),
        "sha256": hashlib.sha256(data).hexdigest(),
    }


def percentile(sorted_vals: list[int], p: float) -> int:
    if not sorted_vals:
        return 0
    idx = max(0, min(len(sorted_vals) - 1, math.ceil(p * len(sorted_vals)) - 1))
    return sorted_vals[idx]


def run_d8(mjs_path: Path) -> tuple[int, list[str]]:
    t0 = time.perf_counter_ns()
    proc = subprocess.run(
        [str(D8_EXE), "--module", mjs_path.name],
        cwd=str(mjs_path.parent),
        capture_output=True,
        text=True,
        check=True,
    )
    elapsed_us = (time.perf_counter_ns() - t0) // 1000
    return elapsed_us, proc.stdout.splitlines()


def main() -> None:
    if D8_EXE is None:
        sys.exit("d8 executable not found under build/tools/d8; run ./gradlew :stdlib:kotlinWasmD8Setup first")

    processes = int(sys.argv[1]) if len(sys.argv) > 1 else 5
    out_path = Path(sys.argv[2]) if len(sys.argv) > 2 else ROOT / "benchmarks" / "build" / "reports" / "benchmarks" / "wasm-baseline.yaml"

    is_entry_mjs = lambda p: not p.name.endswith((".import-object.mjs", ".js-builtins.mjs"))

    minimal_wasm_opt = require_single(MINIMAL_OPT_DIR, "*.wasm")
    minimal_wasm_raw = require_single(MINIMAL_RAW_DIR, "*.wasm")
    minimal_mjs_opt = require_single(MINIMAL_OPT_DIR, "*.mjs", is_entry_mjs)

    full_wasm_opt = require_single(FULL_OPT_DIR, "*.wasm")
    full_wasm_raw = require_single(FULL_RAW_DIR, "*.wasm")
    full_mjs_opt = require_single(FULL_OPT_DIR, "*.mjs", is_entry_mjs)

    bench_mjs_opt = require_single(BENCH_OPT_DIR, "*.mjs", is_entry_mjs)

    size_entries = {
        "minimalHostOptimizedWasm": file_metrics(minimal_wasm_opt),
        "minimalHostUnoptimizedWasm": file_metrics(minimal_wasm_raw),
        "minimalHostMjs": file_metrics(minimal_mjs_opt),
        "fullHostOptimizedWasm": file_metrics(full_wasm_opt),
        "fullHostUnoptimizedWasm": file_metrics(full_wasm_raw),
        "fullHostMjs": file_metrics(full_mjs_opt),
    }

    # Measure isolated minimal-host and full-host cold process startups
    minimal_cold_us = []
    for _ in range(processes):
        us, lines = run_d8(minimal_mjs_opt)
        assert any(line.strip() == "minimal-host-ok=42" for line in lines), f"Unexpected minimal output: {lines}"
        minimal_cold_us.append(us)

    full_cold_us = []
    for _ in range(processes):
        us, lines = run_d8(full_mjs_opt)
        assert any(line.strip() == "full-host-ok=42" for line in lines), f"Unexpected full output: {lines}"
        full_cold_us.append(us)

    # Measure benchmark workloads across N fresh d8 processes
    meta = {}
    samples_by_name: dict[str, list[dict]] = {}
    for p in range(processes):
        _, lines = run_d8(bench_mjs_opt)
        for line in lines:
            if line.startswith("WASM_META|"):
                meta = dict(item.split("=", 1) for item in line[len("WASM_META|"):].split("|"))
            elif line.startswith("WASM_SAMPLE|"):
                fields = dict(item.split("=", 1) for item in line[len("WASM_SAMPLE|"):].split("|"))
                name = fields["name"]
                samples_by_name.setdefault(name, []).append({
                    "process": p,
                    "kind": fields["kind"],
                    "checksum": fields["checksum"],
                    "warmup": int(fields["warmup"]),
                    "coldUs": int(fields["coldUs"]),
                    "timesUs": [int(x) for x in fields["timesUs"].split(",")],
                })

    d8_dir_name = D8_EXE.parent.name
    binaryen_dirs = sorted(p.name for p in (ROOT / "build" / "tools" / "binaryen").glob("binaryen-*") if p.is_dir())
    binaryen_ver = binaryen_dirs[-1] if binaryen_dirs else "unknown"
    iterations = int(meta.get("iterations", "30"))

    lines_out = [
        "---",
        "format: 1",
        'runtime: "wasm-d8"',
        "environment:",
        f'  os: "{platform.system()} {platform.release()} {platform.machine()}"',
        f'  d8Version: "{d8_dir_name}"',
        f'  binaryenVersion: "{binaryen_ver}"',
        f"  processes: {processes}",
        f'  warmupIterations: {meta.get("warmup", "15")}',
        f'  initWarmupIterations: {meta.get("initWarmup", "3")}',
        f"  measuredIterationsPerProcess: {iterations}",
        f"  totalMeasuredSamplesPerWorkload: {processes * iterations}",
        f'  workloadSuiteChecksum: "{meta.get("suiteChecksum", "unknown")}"',
        "binarySizes:",
    ]
    for label, m in size_entries.items():
        lines_out.append(f"  {label}:")
        lines_out.append(f'    file: "{m["file"]}"')
        lines_out.append(f'    rawBytes: {m["rawBytes"]}')
        lines_out.append(f'    gzip9Bytes: {m["gzip9Bytes"]}')
        lines_out.append(f'    sha256: "{m["sha256"]}"')

    minimal_sorted = sorted(minimal_cold_us)
    full_sorted = sorted(full_cold_us)
    lines_out.extend([
        "minimalHostColdProcessUs:",
        f"  p50: {percentile(minimal_sorted, 0.50)}",
        f"  p95: {percentile(minimal_sorted, 0.95)}",
        f"  min: {minimal_sorted[0]}",
        f"  max: {minimal_sorted[-1]}",
        f"  samples: [{', '.join(str(x) for x in minimal_cold_us)}]",
        "fullHostColdProcessUs:",
        f"  p50: {percentile(full_sorted, 0.50)}",
        f"  p95: {percentile(full_sorted, 0.95)}",
        f"  min: {full_sorted[0]}",
        f"  max: {full_sorted[-1]}",
        f"  samples: [{', '.join(str(x) for x in full_cold_us)}]",
        "workloads:",
    ])
    for name, proc_samples in samples_by_name.items():
        first = proc_samples[0]
        all_times = sorted(t for s in proc_samples for t in s["timesUs"])
        cold_times = sorted(s["coldUs"] for s in proc_samples)
        proc_medians = sorted(percentile(sorted(s["timesUs"]), 0.50) for s in proc_samples)
        p25 = percentile(all_times, 0.25)
        p50 = percentile(all_times, 0.50)
        p75 = percentile(all_times, 0.75)
        p95 = percentile(all_times, 0.95)
        iqr = p75 - p25
        spread_pct = ((proc_medians[-1] - proc_medians[0]) * 100.0 / p50) if p50 > 0 else 0.0
        lines_out.extend([
            f'  - name: "{name}"',
            f'    kind: "{first["kind"]}"',
            f'    fixtureChecksum: "{first["checksum"]}"',
            f'    warmupUsed: {first["warmup"]}',
            "    coldFirstUs:",
            f"      p50: {percentile(cold_times, 0.50)}",
            f"      min: {cold_times[0]}",
            f"      max: {cold_times[-1]}",
            "    warmUs:",
            f"      p50: {p50}",
            f"      p95: {p95}",
            f"      min: {all_times[0]}",
            f"      max: {all_times[-1]}",
            f"      iqr: {iqr}",
            f"      perProcessP50: [{', '.join(str(x) for x in proc_medians)}]",
            f"      processMedianSpreadPct: {spread_pct:.2f}",
        ])
    lines_out.append("...")

    yaml_text = "\n".join(lines_out) + "\n"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(yaml_text.encode("utf-8"))
    print(yaml_text)


if __name__ == "__main__":
    main()
