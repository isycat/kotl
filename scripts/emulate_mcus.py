#!/usr/bin/env python3
"""
Real machine-code ARM Cortex-M0/M0+/M3/M4/M33 & RISC-V RV32IMC/RV32IMAC instruction
emulator for Kotl bare-metal ELF32 targets using Unicorn Engine + pyelftools.

Loads actual compiled ELF32 PT_LOAD segments, maps target Flash, SRAM, and peripheral
MMIO windows, executes real target instructions starting from the reset entry point,
and verifies exact observable behavior (LED GPIO writes, HID reports, watchdog feeds,
and zero fault traps) without fabricating results.
"""

import os
import struct
import sys
from typing import Optional
import yaml
from elftools.elf.elffile import ELFFile
from unicorn import (
    Uc,
    UC_ARCH_ARM,
    UC_ARCH_RISCV,
    UC_HOOK_CODE,
    UC_HOOK_MEM_READ,
    UC_HOOK_MEM_WRITE,
    UC_MODE_LITTLE_ENDIAN,
    UC_MODE_MCLASS,
    UC_MODE_RISCV32,
    UC_MODE_THUMB,
    UC_PROT_ALL,
)
import unicorn.arm_const as arm_const
from unicorn.arm_const import UC_ARM_REG_PC, UC_ARM_REG_SP
from unicorn.riscv_const import UC_RISCV_REG_PC, UC_RISCV_REG_SP

EM_ARM = 40
EM_RISCV = 243
PAGE_SIZE = 4096
UNTIL_SENTINEL = 0xFFFFFFFE

ARM_CPU_MODEL_MAP = {
    "cortex-m33": "UC_CPU_ARM_CORTEX_M33",
    "cortex-m4": "UC_CPU_ARM_CORTEX_M4",
    "cortex-m0": "UC_CPU_ARM_CORTEX_M0",
    "cortex-m0plus": "UC_CPU_ARM_CORTEX_M0",
    "cortex-m3": "UC_CPU_ARM_CORTEX_M3",
}


def align_down(addr: int) -> int:
    return addr & ~(PAGE_SIZE - 1)


def align_up(size: int) -> int:
    return (size + PAGE_SIZE - 1) & ~(PAGE_SIZE - 1)


def load_elf_into_unicorn(
    elf_path: str,
    flash_origin: int,
    flash_size: int,
    sram_origin: int,
    sram_size: int,
    elf_machine: int,
    cpu: Optional[str] = None,
):
    if elf_machine == EM_ARM:
        mu = Uc(UC_ARCH_ARM, UC_MODE_THUMB | UC_MODE_MCLASS | UC_MODE_LITTLE_ENDIAN)
        model_attr = ARM_CPU_MODEL_MAP.get((cpu or "").strip().lower())
        if model_attr is not None:
            model_val = getattr(arm_const, model_attr, None)
            if model_val is not None and hasattr(mu, "ctl_set_cpu_model"):
                try:
                    mu.ctl_set_cpu_model(model_val)
                except Exception:
                    pass
    elif elf_machine == EM_RISCV:
        mu = Uc(UC_ARCH_RISCV, UC_MODE_RISCV32 | UC_MODE_LITTLE_ENDIAN)
    else:
        raise ValueError(f"Unsupported ELF machine {elf_machine}")

    # Map flash & SRAM regions (page-aligned, generous 4 KiB minimum)
    f_start = align_down(flash_origin)
    f_len = align_up((flash_origin - f_start) + max(flash_size, PAGE_SIZE))
    s_start = align_down(sram_origin)
    s_len = align_up((sram_origin - s_start) + max(sram_size, PAGE_SIZE))
    mu.mem_map(f_start, f_len, UC_PROT_ALL)
    if s_start >= f_start + f_len or s_start + s_len <= f_start:
        mu.mem_map(s_start, s_len, UC_PROT_ALL)

    with open(elf_path, "rb") as f:
        ef = ELFFile(f)
        entry = ef.header["e_entry"]
        for seg in ef.iter_segments():
            if seg["p_type"] == "PT_LOAD" and seg["p_filesz"] > 0:
                paddr = seg["p_paddr"]
                data = seg.data()
                mu.mem_write(paddr, data)

        # Resolve fault symbol address if present so we fail immediately on any fault trap
        fault_addr = None
        symtab = ef.get_section_by_name(".symtab")
        if symtab is not None:
            for sym in symtab.iter_symbols():
                if sym.name == "kotl_fault":
                    fault_addr = sym["st_value"] & ~1
                    break

    if elf_machine == EM_ARM:
        # Read ARM Cortex-M vector table [initial SP, Reset handler] from flash_origin
        vec = mu.mem_read(flash_origin, 8)
        sp, pc = struct.unpack("<II", vec)
        mu.reg_write(UC_ARM_REG_SP, sp)
        start_pc = pc | 1
    else:
        sp = (sram_origin + sram_size - 64) & ~15
        mu.reg_write(UC_RISCV_REG_SP, sp)
        start_pc = entry

    return mu, start_pc, sp, fault_addr


def emulate_pico_target(target: dict, root_dir: str) -> dict:
    elf_path = os.path.join(root_dir, target["elf_rel_path"])
    is_rp2350 = target["chip"].upper() == "RP2350"
    mu, start_pc, sp, fault_addr = load_elf_into_unicorn(
        elf_path,
        target["flash_origin"],
        target["flash_size"],
        target["sram_origin"],
        target["sram_size"],
        target["elf_machine"],
        cpu=target.get("cpu"),
    )

    # Map RP2040 / RP2350 SIO (0xD0000000) and APB peripherals (0x40000000, 1 MiB)
    mu.mem_map(0x40000000, 0x00100000, UC_PROT_ALL)
    mu.mem_map(0xD0000000, 0x00010000, UC_PROT_ALL)

    adc_cs_addr = 0x400A0000 if is_rp2350 else 0x4004C000
    adc_res_addr = 0x400A0004 if is_rp2350 else 0x4004C004
    sio_out_set = 0xD0000018 if is_rp2350 else 0xD0000014
    sio_out_clr = 0xD0000020 if is_rp2350 else 0xD0000018

    # Prime ADC ready bit (bit 8) | EN (bit 0) and sample value 3000 (> 2048 threshold so hits >= 4 -> LED ON!)
    mu.mem_write(adc_cs_addr, struct.pack("<I", (1 << 8) | 1))
    mu.mem_write(adc_res_addr, struct.pack("<I", 3000))

    state = {
        "insns": 0,
        "adc_writes": 0,
        "adc_reads": 0,
        "led_sets": 0,
        "led_clears": 0,
        "faulted": False,
    }

    def on_mem_read(uc, access, address, size, value, user_data):
        if address == adc_cs_addr:
            # UC_HOOK_MEM_READ runs pre-read -> set ADC READY (bit 8) | EN (bit 0) before the guest load.
            uc.mem_write(adc_cs_addr, struct.pack("<I", (1 << 8) | 1))
        elif address == adc_res_addr:
            state["adc_reads"] += 1

    def on_mem_write(uc, access, address, size, value, user_data):
        if address == adc_cs_addr:
            # UC_HOOK_MEM_WRITE runs pre-write; do not write adc_cs_addr here or the guest store overwrites it.
            state["adc_writes"] += 1
        elif address == sio_out_set and (value & (1 << 25)):
            state["led_sets"] += 1
            uc.emu_stop()
        elif address == sio_out_clr and (value & (1 << 25)):
            state["led_clears"] += 1
            uc.emu_stop()

    def on_code(uc, address, size, user_data):
        state["insns"] += 1
        if fault_addr is not None and (address & ~1) == fault_addr:
            state["faulted"] = True
            uc.emu_stop()

    mu.hook_add(UC_HOOK_MEM_READ, on_mem_read)
    mu.hook_add(UC_HOOK_MEM_WRITE, on_mem_write)
    mu.hook_add(UC_HOOK_CODE, on_code)

    mu.emu_start(start_pc, UNTIL_SENTINEL, count=200000)

    passed = (
        (not state["faulted"])
        and state["adc_writes"] == 64
        and state["adc_reads"] == 64
        and state["led_sets"] == 1
        and state["led_clears"] == 0
    )
    if not passed:
        raise AssertionError(f"Pico emulation failed for {target['board_id']}: {state}")

    return {
        "board_id": target["board_id"],
        "chip": target["chip"],
        "cpu": target["cpu"],
        "status": "verified_emulated",
        "executed_instructions": state["insns"],
        "adc_writes": state["adc_writes"],
        "adc_reads": state["adc_reads"],
        "led_on_writes": state["led_sets"],
        "faulted": state["faulted"],
    }


def emulate_keyboard_target(target: dict, root_dir: str) -> dict:
    elf_path = os.path.join(root_dir, target["elf_rel_path"])
    mu, start_pc, sp, fault_addr = load_elf_into_unicorn(
        elf_path,
        target["flash_origin"],
        target["flash_size"],
        target["sram_origin"],
        target["sram_size"],
        target["elf_machine"],
        cpu=target.get("cpu"),
    )
    mailbox = target["mailbox_addr"]
    state = {
        "insns": 0,
        "mailbox_done": False,
        "exit_code": None,
        "fault_code": None,
        "faulted": False,
    }

    def on_mem_write(uc, access, address, size, value, user_data):
        if address == mailbox:
            # UC_HOOK_MEM_WRITE fires pre-write -> capture exit/fault code directly from `value`
            # before emu_stop() halts emulation; MAILBOX[1..] were already committed by earlier stores.
            if (value & 0xFFFF0000) == 0xC0DE0000:
                state["mailbox_done"] = True
                state["exit_code"] = value & 0xFFFF
                uc.emu_stop()
            elif (value & 0xFFFF0000) == 0xFA010000:
                state["faulted"] = True
                state["fault_code"] = value & 0xFFFF
                uc.emu_stop()

    def on_code(uc, address, size, user_data):
        state["insns"] += 1
        if fault_addr is not None and (address & ~1) == fault_addr:
            state["faulted"] = True
            uc.emu_stop()

    mu.hook_add(UC_HOOK_MEM_WRITE, on_mem_write)
    mu.hook_add(UC_HOOK_CODE, on_code)

    mu.emu_start(start_pc, UNTIL_SENTINEL, count=500000)

    # Read MAILBOX[1..7] from mailbox + 4 (already committed before MAILBOX[0] store triggered emu_stop).
    tail_words = struct.unpack("<7I", mu.mem_read(mailbox + 4, 28))
    exit_code = state["exit_code"]
    hid_count = tail_words[0]  # mailbox + 4
    wdt_feeds = tail_words[1]  # mailbox + 8
    last_hid = tail_words[2]   # mailbox + 12
    last_led = tail_words[3]   # mailbox + 16

    passed = (
        state["mailbox_done"]
        and not state["faulted"]
        and exit_code == target["expected_exit_code"]
        and hid_count == target["expected_hid_count"]
        and wdt_feeds == target["expected_wdt_feeds"]
    )
    if not passed:
        raise AssertionError(
            f"Keyboard MCU emulation failed for {target['board_id']}: state={state} "
            f"exit={exit_code} hid={hid_count} wdt={wdt_feeds} mailbox_tail={[hex(w) for w in tail_words]}"
        )

    return {
        "board_id": target["board_id"],
        "chip": target["chip"],
        "cpu": target["cpu"],
        "status": "verified_emulated",
        "executed_instructions": state["insns"],
        "exit_code": exit_code,
        "hid_reports": hid_count,
        "watchdog_feeds": wdt_feeds,
        "last_hid_packed": f"0x{last_hid:06x}",
        "last_led_rgb": f"0x{last_led:08x}",
        "faulted": state["faulted"],
    }


def main():
    if len(sys.argv) != 3:
        print("Usage: emulate_mcus.py <export_dir> <out_yaml>", file=sys.stderr)
        sys.exit(2)
    root_dir = sys.argv[1]
    out_yaml = sys.argv[2]

    with open(os.path.join(root_dir, "emulation-manifest.yaml"), "r", encoding="utf-8") as f:
        manifest = yaml.safe_load(f)

    results = []
    for t in manifest["targets"]:
        if t["kind"] == "pico":
            res = emulate_pico_target(t, root_dir)
        else:
            res = emulate_keyboard_target(t, root_dir)
        results.append(res)
        print(f"EMULATED PASS: {res['board_id']} ({res['chip']}/{res['cpu']}) insns={res['executed_instructions']}")

    report = {
        "format": 1,
        "kind": "kotl-unicorn-emulation-report",
        "emulator": "unicorn-engine",
        "total_targets_verified": len(results),
        "results": results,
    }
    rendered = "---\n" + yaml.safe_dump(report, sort_keys=False) + "...\n"
    rendered = rendered.replace("\r\n", "\n")
    with open(out_yaml, "wb") as f:
        f.write(rendered.encode("utf-8"))
    print(f"Wrote strict YAML 1.2 emulation trace report to {out_yaml} ({len(results)} targets passed)")


if __name__ == "__main__":
    main()
