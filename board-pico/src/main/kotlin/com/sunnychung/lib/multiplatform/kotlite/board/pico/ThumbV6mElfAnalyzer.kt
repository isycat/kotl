package com.sunnychung.lib.multiplatform.kotlite.board.pico

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

data class ElfSectionInfo(
    val index: Int,
    val name: String,
    val type: Int,
    val flags: Long,
    val addr: Long,
    val offset: Long,
    val size: Long,
    val link: Int,
    val info: Int,
    val addrAlign: Long = 1L,
)

data class ElfProgramSegment(
    val type: Int,
    val offset: Long,
    val vaddr: Long,
    val paddr: Long,
    val fileSize: Long,
    val memSize: Long,
    val flags: Int,
)

data class ElfSymbolInfo(
    val name: String,
    val value: Long,
    val size: Long,
    val bind: Int,
    val type: Int,
    val sectionIndex: Int,
    val sectionName: String?,
) {
    val isUndefined: Boolean get() = sectionIndex == 0 && name.isNotEmpty()
    val isFunction: Boolean get() = type == 2 // STT_FUNC
    val isSection: Boolean get() = type == 3 // STT_SECTION
}

data class ElfStackFrameInfo(
    val functionName: String,
    val functionAddress: Long,
    val stackBytes: Long,
    val resolvedSymbol: Boolean = true,
)

/**
 * Cryptographic build metadata parsed from the non-allocatable `.note.kotl.build` ELF section
 * (`ir=<sha256>;flags=<sha256>;c=<sha256>`).
 */
data class ElfKotlBuildMetadata(
    val irSha256: String,
    val flagsSha256: String,
    val cSourceSha256: String,
    val isAllocatable: Boolean,
    val profileSha256: String? = null,
    val contractsSha256: String? = null,
)

data class ThumbV6mElfAnalysis(
    val elfType: Int, // 1 = ET_REL (.o), 2 = ET_EXEC (.elf)
    val machine: Int, // 40 = EM_ARM
    val entryAddress: Long,
    val textBytes: Long,
    val rodataBytes: Long,
    val dataBytes: Long,
    val bssBytes: Long,
    val ptLoadFileBytes: Long,
    val ptLoadMemBytes: Long,
    val totalLoadableBytes: Long,
    val sections: List<ElfSectionInfo>,
    val loadSegments: List<ElfProgramSegment>,
    val definedSymbols: List<ElfSymbolInfo>,
    val undefinedSymbols: List<ElfSymbolInfo>,
    val stackFrames: List<ElfStackFrameInfo>,
    val kotlBuildMetadata: ElfKotlBuildMetadata? = null,
    val ramFuncBytes: Long = 0L,
    val unrecognizedAllocSections: List<ElfSectionInfo> = emptyList(),
) {
    fun findForbiddenSymbols(
        exactNames: Set<String> = Rp2040BoardProfile.forbiddenNoFloatHeapSymbols,
        prefixes: List<String> = Rp2040BoardProfile.forbiddenNoFloatPrefixes,
    ): List<String> {
        val allNames = (definedSymbols + undefinedSymbols).map { it.name }.filter { it.isNotEmpty() }.distinct()
        return allNames.filter { name ->
            name in exactNames || prefixes.any { p -> name.startsWith(p) }
        }.sorted()
    }
}

/**
 * Pure-Kotlin little-endian ELF32 parser for Cortex-M0+ Thumb-1 (`EM_ARM == 40`) relocatable
 * objects (`.o`) and linked executables (`.elf`).
 *
 * Parses ELF header, section headers, `PT_LOAD` program headers, `.symtab`/`.strtab` defined and
 * undefined (`SHN_UNDEF`) symbols, `SHT_REL` (`R_ARM_ABS32`) relocations on `.stack_sizes`,
 * and LLVM `-fstack-size-section` ULEB128 frames with strict bounds validation and zero external tools.
 */
object ThumbV6mElfAnalyzer {
    private const val ELFCLASS32 = 1
    private const val ELFDATA2LSB = 1
    const val EM_ARM = 40
    const val EM_RISCV = 243
    private const val ET_REL = 1

    private const val SHT_PROGBITS = 1
    private const val SHT_SYMTAB = 2
    private const val SHT_RELA = 4
    private const val SHT_NOBITS = 8
    private const val SHT_REL = 9
    private const val SHT_INIT_ARRAY = 14
    private const val SHT_FINI_ARRAY = 15
    private const val SHT_PREINIT_ARRAY = 16
    private const val SHT_ARM_EXIDX = 0x70000001

    private const val SHF_WRITE = 0x1L
    private const val SHF_ALLOC = 0x2L
    private const val SHF_EXECINSTR = 0x4L

    private const val PT_LOAD = 1
    private const val R_ARM_ABS32 = 2
    private const val R_RISCV_32 = 1

    fun analyze(path: Path, expectedMachine: Int? = EM_ARM): ThumbV6mElfAnalysis =
        analyze(Files.readAllBytes(path), expectedMachine)

    fun analyze(bytes: ByteArray, expectedMachine: Int? = EM_ARM): ThumbV6mElfAnalysis {
        val totalSize = bytes.size.toLong()
        require(totalSize >= 52L) { "ELF32 file too short: $totalSize bytes" }
        require(
            bytes[0] == 0x7f.toByte() &&
                bytes[1] == 'E'.code.toByte() &&
                bytes[2] == 'L'.code.toByte() &&
                bytes[3] == 'F'.code.toByte()
        ) { "Not an ELF binary (invalid magic)" }
        require((bytes[4].toInt() and 0xFF) == ELFCLASS32) { "Expected ELFCLASS32 (1), got ${bytes[4].toInt() and 0xFF}" }
        require((bytes[5].toInt() and 0xFF) == ELFDATA2LSB) { "Expected ELFDATA2LSB (1), got ${bytes[5].toInt() and 0xFF}" }

        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val eType = buf.getShort(16).toInt() and 0xFFFF
        val eMachine = buf.getShort(18).toInt() and 0xFFFF
        if (expectedMachine != null) {
            require(eMachine == expectedMachine) { "Expected ELF machine $expectedMachine, got $eMachine" }
        }

        val eEntry = u32(buf, 24)
        val ePhoff = u32(buf, 28)
        val eShoff = u32(buf, 32)
        val ePhentsize = buf.getShort(42).toInt() and 0xFFFF
        val ePhnum = buf.getShort(44).toInt() and 0xFFFF
        val eShentsize = buf.getShort(46).toInt() and 0xFFFF
        val eShnum = buf.getShort(48).toInt() and 0xFFFF
        val eShstrndx = buf.getShort(50).toInt() and 0xFFFF

        // Parse program headers with strict bounds checking (H7)
        val loadSegments = mutableListOf<ElfProgramSegment>()
        if (ePhnum > 0) {
            require(ePhentsize >= 32) { "Invalid ELF32 program header entry size: $ePhentsize" }
            val tableBytes = ePhnum.toLong() * ePhentsize.toLong()
            checkRange(ePhoff, tableBytes, totalSize, "program header table")
            for (i in 0 until ePhnum) {
                val off = (ePhoff + i.toLong() * ePhentsize.toLong()).toInt()
                val pType = buf.getInt(off)
                val seg = ElfProgramSegment(
                    type = pType,
                    offset = u32(buf, off + 4),
                    vaddr = u32(buf, off + 8),
                    paddr = u32(buf, off + 12),
                    fileSize = u32(buf, off + 16),
                    memSize = u32(buf, off + 20),
                    flags = buf.getInt(off + 24),
                )
                if (pType == PT_LOAD) {
                    loadSegments += seg
                }
            }
        }

        data class RawSh(
            val nameOff: Long,
            val type: Int,
            val flags: Long,
            val addr: Long,
            val offset: Long,
            val size: Long,
            val link: Int,
            val info: Int,
            val addrAlign: Long,
            val entsize: Long,
        )

        val rawSections = mutableListOf<RawSh>()
        if (eShnum > 0) {
            require(eShentsize >= 40) { "Invalid ELF32 section header entry size: $eShentsize" }
            val tableBytes = eShnum.toLong() * eShentsize.toLong()
            checkRange(eShoff, tableBytes, totalSize, "section header table")
            for (i in 0 until eShnum) {
                val off = (eShoff + i.toLong() * eShentsize.toLong()).toInt()
                val shType = buf.getInt(off + 4)
                val shOffset = u32(buf, off + 16)
                val shSize = u32(buf, off + 20)
                if (shType != SHT_NOBITS && shSize > 0L) {
                    checkRange(shOffset, shSize, totalSize, "section[$i] payload")
                }
                rawSections += RawSh(
                    nameOff = u32(buf, off),
                    type = shType,
                    flags = u32(buf, off + 8),
                    addr = u32(buf, off + 12),
                    offset = shOffset,
                    size = shSize,
                    link = buf.getInt(off + 24),
                    info = buf.getInt(off + 28),
                    addrAlign = u32(buf, off + 32),
                    entsize = u32(buf, off + 36),
                )
            }
        }

        val shstrtab = rawSections.getOrNull(eShstrndx)
        if (shstrtab != null && shstrtab.size > 0L) {
            checkRange(shstrtab.offset, shstrtab.size, totalSize, "shstrtab")
        }
        val sections = rawSections.mapIndexed { idx, s ->
            val name = if (shstrtab != null) {
                readBoundedCString(bytes, shstrtab.offset, shstrtab.size, s.nameOff)
            } else ""
            ElfSectionInfo(
                index = idx,
                name = name,
                type = s.type,
                flags = s.flags,
                addr = s.addr,
                offset = s.offset,
                size = s.size,
                link = s.link,
                info = s.info,
                addrAlign = s.addrAlign,
            )
        }

        // Compute section category sizes (strictly accounting ALL SHF_ALLOC sections; dual-account SHF_WRITE|SHF_EXECINSTR!)
        var textBytes = 0L
        var rodataBytes = 0L
        var dataBytes = 0L
        var bssBytes = 0L
        var ramFuncBytes = 0L
        val unrecognizedAllocSections = mutableListOf<ElfSectionInfo>()
        for (sec in sections) {
            if ((sec.flags and SHF_ALLOC) == 0L) continue
            when {
                sec.type == SHT_NOBITS -> bssBytes += sec.size
                (sec.flags and SHF_EXECINSTR) != 0L && (sec.flags and SHF_WRITE) != 0L -> {
                    // H4: RAM-resident executable code resides in Flash LMA AND RAM VMA
                    dataBytes += sec.size
                    ramFuncBytes += sec.size
                }
                (sec.flags and SHF_EXECINSTR) != 0L -> textBytes += sec.size
                sec.type == SHT_INIT_ARRAY || sec.type == SHT_FINI_ARRAY || sec.type == SHT_PREINIT_ARRAY -> {
                    if ((sec.flags and SHF_WRITE) != 0L) dataBytes += sec.size else rodataBytes += sec.size
                }
                (sec.flags and SHF_WRITE) != 0L && sec.type == SHT_PROGBITS -> dataBytes += sec.size
                sec.type == SHT_PROGBITS || sec.type == SHT_ARM_EXIDX -> rodataBytes += sec.size
                else -> unrecognizedAllocSections += sec
            }
        }

        // C3: Parse non-allocatable `.note.kotl.build` cryptographic metadata section if present
        var kotlBuildMetadata: ElfKotlBuildMetadata? = null
        for (sec in sections) {
            if (sec.name == ".note.kotl.build" && sec.size > 0L) {
                checkRange(sec.offset, sec.size, totalSize, "note '.note.kotl.build'")
                val raw = String(bytes, sec.offset.toInt(), sec.size.toInt(), StandardCharsets.UTF_8)
                    .trimEnd('\u0000', '\n', '\r', ' ')
                val kv = LinkedHashMap<String, String>()
                for (part in raw.split(';')) {
                    val eq = part.indexOf('=')
                    if (eq > 0) kv[part.substring(0, eq)] = part.substring(eq + 1)
                }
                val irHash = kv["ir"]
                val flagsHash = kv["flags"]
                val cHash = kv["c"]
                if (irHash != null && flagsHash != null && cHash != null) {
                    kotlBuildMetadata = ElfKotlBuildMetadata(
                        irSha256 = irHash,
                        flagsSha256 = flagsHash,
                        cSourceSha256 = cHash,
                        isAllocatable = (sec.flags and SHF_ALLOC) != 0L,
                        profileSha256 = kv["profile"],
                        contractsSha256 = kv["contracts"],
                    )
                }
            }
        }

        // Parse .symtab (retaining full index map per symtab section for relocation resolution!)
        val definedSymbols = mutableListOf<ElfSymbolInfo>()
        val undefinedSymbols = mutableListOf<ElfSymbolInfo>()
        val symbolsBySymtabIdx = HashMap<Int, List<ElfSymbolInfo>>()

        for ((idx, sec) in sections.withIndex()) {
            if (sec.type != SHT_SYMTAB) continue
            val rawEnt = rawSections[idx].entsize
            require(rawEnt >= 16L) { "Invalid SHT_SYMTAB entsize=$rawEnt in section '${sec.name}' (must be >= 16)" }
            val entsize = rawEnt.toInt()
            checkRange(sec.offset, sec.size, totalSize, "symtab '${sec.name}'")
            val strSec = sections.getOrNull(sec.link)
                ?: throw IllegalArgumentException("SHT_SYMTAB '${sec.name}' links to missing strtab index ${sec.link}")
            if (strSec.size > 0L) {
                checkRange(strSec.offset, strSec.size, totalSize, "strtab '${strSec.name}'")
            }
            val count = (sec.size / entsize.toLong()).toInt()
            val tableList = ArrayList<ElfSymbolInfo>(count)
            for (i in 0 until count) {
                val off = (sec.offset + i.toLong() * entsize.toLong()).toInt()
                val stName = u32(buf, off)
                val stValue = u32(buf, off + 4)
                val stSize = u32(buf, off + 8)
                val stInfo = bytes[off + 12].toInt() and 0xFF
                val stShndx = buf.getShort(off + 14).toInt() and 0xFFFF
                val name = if (stName > 0L) readBoundedCString(bytes, strSec.offset, strSec.size, stName) else ""
                val sym = ElfSymbolInfo(
                    name = name,
                    value = stValue,
                    size = stSize,
                    bind = stInfo ushr 4,
                    type = stInfo and 0x0F,
                    sectionIndex = stShndx,
                    sectionName = sections.getOrNull(stShndx)?.name,
                )
                tableList += sym
                if (stShndx == 0) {
                    if (name.isNotEmpty()) undefinedSymbols += sym
                } else if (name.isNotEmpty()) {
                    definedSymbols += sym
                }
            }
            symbolsBySymtabIdx[idx] = tableList
        }

        // Index SHT_REL (ARM) and SHT_RELA (RISC-V) relocations targeting `.stack_sizes*` sections for ET_REL (.o) decoding.
        data class StackRelocEntry(val sym: ElfSymbolInfo, val addend: Long, val isRela: Boolean)
        val relocsByTargetSecIdx = HashMap<Int, Map<Long, StackRelocEntry>>()
        if (eType == ET_REL) {
            for ((idx, sec) in sections.withIndex()) {
                if (sec.type != SHT_REL && sec.type != SHT_RELA) continue
                val targetSec = sections.getOrNull(sec.info) ?: continue
                if (targetSec.name != ".stack_sizes" && !targetSec.name.startsWith(".stack_sizes.")) continue
                val isRela = sec.type == SHT_RELA
                val minEnt = if (isRela) 12L else 8L
                val entsize = rawSections[idx].entsize.let { if (it == 0L) minEnt else it }
                require(entsize >= minEnt) { "Invalid relocation entsize=$entsize in '${sec.name}'" }
                checkRange(sec.offset, sec.size, totalSize, "rel '${sec.name}'")
                val symList = symbolsBySymtabIdx[sec.link] ?: continue
                val relMap = HashMap<Long, StackRelocEntry>()
                val count = (sec.size / entsize).toInt()
                for (i in 0 until count) {
                    val off = (sec.offset + i.toLong() * entsize).toInt()
                    val rOffset = u32(buf, off)
                    val rInfo = u32(buf, off + 4)
                    val rAddend = if (isRela) buf.getInt(off + 8).toLong() else 0L
                    val rType = (rInfo and 0xFFL).toInt()
                    val symIdx = (rInfo ushr 8).toInt()
                    val validReloc = (eMachine == EM_ARM && rType == R_ARM_ABS32) ||
                        (eMachine == EM_RISCV && rType == R_RISCV_32)
                    if (validReloc && symIdx in symList.indices) {
                        relMap[rOffset] = StackRelocEntry(symList[symIdx], rAddend, isRela)
                    }
                }
                relocsByTargetSecIdx[sec.info] = relMap
            }
        }

        // H4 + M1: Map addresses to Lists of symbol names (preserving aliased symbols), mask 32-bit unsigned addresses,
        // and only use section-level fallback when a section contains a unique STT_FUNC or explicit `.text.<fn>` name!
        fun clearAddr(raw: Long): Long = if (eMachine == EM_ARM) (raw and 0xFFFF_FFFEL) else (raw and 0xFFFF_FFFFL)
        val funcNamesByAddr = HashMap<Long, MutableList<String>>()
        val funcsBySectionAndAddr = HashMap<Pair<Int, Long>, MutableList<String>>()
        val funcsBySectionIdx = HashMap<Int, MutableList<String>>()
        for (sym in definedSymbols) {
            if (sym.isFunction && sym.name.isNotEmpty() && !sym.name.startsWith("$")) {
                val clearedAddr = clearAddr(sym.value)
                funcNamesByAddr.getOrPut(clearedAddr) { mutableListOf() }.add(sym.name)
                funcsBySectionAndAddr.getOrPut(sym.sectionIndex to clearedAddr) { mutableListOf() }.add(sym.name)
                funcsBySectionIdx.getOrPut(sym.sectionIndex) { mutableListOf() }.add(sym.name)
            }
        }
        fun uniqueFuncInSection(secIdx: Int): String? {
            val list = funcsBySectionIdx[secIdx]
            return if (list != null && list.size == 1) list.single() else null
        }
        fun textSubsectionFuncName(secIdx: Int): String? {
            val name = sections.getOrNull(secIdx)?.name ?: return null
            return if (name.startsWith(".text.") && name.length > 6) name.removePrefix(".text.") else null
        }

        // Decode `.stack_sizes` sections (filtering ET_EXEC tombstones and honoring ET_REL relocations)
        val stackFrames = mutableListOf<ElfStackFrameInfo>()
        for (sec in sections) {
            if (sec.name != ".stack_sizes" && !sec.name.startsWith(".stack_sizes.")) continue
            checkRange(sec.offset, sec.size, totalSize, "stack_sizes '${sec.name}'")
            val relMap = relocsByTargetSecIdx[sec.index].orEmpty()
            var pos = sec.offset.toInt()
            val baseOff = sec.offset
            val end = (sec.offset + sec.size).toInt()
            while (pos + 4 <= end) {
                val recordRelOffset = pos.toLong() - baseOff
                val rawAddr = u32(buf, pos)
                pos += 4
                val (frameSize, nextPos) = readUleb128(bytes, pos, end)
                pos = nextPos

                if (eType == ET_REL) {
                    val relEntry = relMap[recordRelOffset]
                    val relSym = relEntry?.sym
                    // L1: For SHT_RELA (e.g. RISC-V), explicit r_addend replaces the in-place word (S + A);
                    // for SHT_REL (ARM), the addend is stored in-place (rawAddr).
                    val effectiveAddend = if (relEntry != null && relEntry.isRela) relEntry.addend else rawAddr
                    val resolvedAddr: Long
                    val fnNames: List<String>
                    val resolved: Boolean
                    if (relSym != null) {
                        if (relSym.isSection || (!relSym.isFunction && relSym.name.startsWith(".L"))) {
                            resolvedAddr = clearAddr(relSym.value + effectiveAddend)
                            val exact = funcsBySectionAndAddr[relSym.sectionIndex to resolvedAddr].orEmpty()
                            val fallback = if (exact.isEmpty()) {
                                uniqueFuncInSection(relSym.sectionIndex) ?: textSubsectionFuncName(relSym.sectionIndex)
                            } else null
                            fnNames = when {
                                exact.isNotEmpty() -> exact
                                fallback != null -> listOf(fallback)
                                else -> listOf("sec_${relSym.sectionIndex}_0x${resolvedAddr.toString(16)}")
                            }
                            resolved = exact.isNotEmpty() || fallback != null
                        } else {
                            resolvedAddr = clearAddr(relSym.value + effectiveAddend)
                            resolved = relSym.name.isNotEmpty()
                            fnNames = listOf(relSym.name.ifEmpty { "sym_0x${resolvedAddr.toString(16)}" })
                        }
                    } else {
                        resolvedAddr = clearAddr(rawAddr)
                        val exact = if (sec.link in sections.indices && sec.link != 0) {
                            funcsBySectionAndAddr[sec.link to resolvedAddr].orEmpty()
                        } else {
                            funcNamesByAddr[resolvedAddr].orEmpty()
                        }
                        val fallback = if (exact.isEmpty() && sec.link in sections.indices && sec.link != 0) {
                            uniqueFuncInSection(sec.link) ?: textSubsectionFuncName(sec.link)
                        } else null
                        fnNames = when {
                            exact.isNotEmpty() -> exact
                            fallback != null -> listOf(fallback)
                            else -> listOf("func_0x${resolvedAddr.toString(16)}")
                        }
                        resolved = exact.isNotEmpty() || fallback != null
                    }
                    for (fnName in fnNames) {
                        stackFrames += ElfStackFrameInfo(
                            functionName = fnName,
                            functionAddress = resolvedAddr,
                            stackBytes = frameSize,
                            resolvedSymbol = resolved,
                        )
                    }
                } else {
                    // H2: Filter out linker GC tombstones (0xFFFFFFFF / 0xFFFFFFFE, or 0x0 when no real STT_FUNC lives at 0x0 —
                    // note Flash-at-0x0 RISC-V MCUs like WCH CH582F legitimately place a function at address 0x0!).
                    if (rawAddr == 0xFFFF_FFFFL || rawAddr == 0xFFFF_FFFEL ||
                        (rawAddr == 0L && funcNamesByAddr[0L].isNullOrEmpty())
                    ) {
                        continue
                    }
                    val clearedAddr = clearAddr(rawAddr)
                    val matchedNames = funcNamesByAddr[clearedAddr].orEmpty()
                    if (matchedNames.isNotEmpty()) {
                        for (fnName in matchedNames) {
                            stackFrames += ElfStackFrameInfo(
                                functionName = fnName,
                                functionAddress = clearedAddr,
                                stackBytes = frameSize,
                                resolvedSymbol = true,
                            )
                        }
                    } else {
                        // H4: No unsafe funcBySectionIdx fallback in ET_EXEC; mark unresolved so verifier fails closed!
                        stackFrames += ElfStackFrameInfo(
                            functionName = "func_0x${clearedAddr.toString(16)}",
                            functionAddress = clearedAddr,
                            stackBytes = frameSize,
                            resolvedSymbol = false,
                        )
                    }
                }
            }
        }

        val ptLoadFileBytes = loadSegments.sumOf { it.fileSize }
        val ptLoadMemBytes = loadSegments.sumOf { it.memSize }
        val totalLoadableBytes = if (loadSegments.isNotEmpty()) {
            ptLoadFileBytes
        } else {
            textBytes + rodataBytes + dataBytes
        }

        return ThumbV6mElfAnalysis(
            elfType = eType,
            machine = eMachine,
            entryAddress = eEntry,
            textBytes = textBytes,
            rodataBytes = rodataBytes,
            dataBytes = dataBytes,
            bssBytes = bssBytes,
            ptLoadFileBytes = ptLoadFileBytes,
            ptLoadMemBytes = ptLoadMemBytes,
            totalLoadableBytes = totalLoadableBytes,
            sections = sections,
            loadSegments = loadSegments,
            definedSymbols = definedSymbols.sortedBy { it.name },
            undefinedSymbols = undefinedSymbols.sortedBy { it.name },
            stackFrames = stackFrames.sortedWith(compareBy<ElfStackFrameInfo> { it.functionName }.thenBy { it.functionAddress }),
            kotlBuildMetadata = kotlBuildMetadata,
            ramFuncBytes = ramFuncBytes,
            unrecognizedAllocSections = unrecognizedAllocSections,
        )
    }

    private fun checkRange(offset: Long, length: Long, totalSize: Long, label: String) {
        require(offset >= 0L && length >= 0L && offset <= totalSize && length <= totalSize - offset) {
            "ELF32 bounds check failed for $label: offset=$offset, length=$length, fileSize=$totalSize"
        }
    }

    private fun u32(buf: ByteBuffer, offset: Int): Long =
        buf.getInt(offset).toLong() and 0xFFFF_FFFFL

    private fun readBoundedCString(bytes: ByteArray, tableOffset: Long, tableSize: Long, stringOffset: Long): String {
        if (stringOffset < 0L || stringOffset >= tableSize) {
            throw IllegalArgumentException("ELF32 string offset $stringOffset out of bounds for table size $tableSize")
        }
        val start = (tableOffset + stringOffset).toInt()
        val endLimit = (tableOffset + tableSize).toInt().coerceAtMost(bytes.size)
        var end = start
        while (end < endLimit && bytes[end] != 0.toByte()) {
            end++
        }
        return String(bytes, start, end - start, StandardCharsets.UTF_8)
    }

    private fun readUleb128(bytes: ByteArray, start: Int, limit: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var pos = start
        while (pos < limit) {
            val b = bytes[pos++].toInt() and 0xFF
            if (shift >= 63) {
                // H4: Reject any ULEB128 setting bit 63 (sign bit) or overflowing 64-bit signed Long
                require(shift == 63 && b == 0) {
                    "ELF32 ULEB128 overflow (> Long.MAX_VALUE) at offset ${pos - 1}"
                }
                return result to pos
            }
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) {
                return result to pos
            }
            shift += 7
        }
        throw IllegalArgumentException("Truncated ULEB128 varint at EOF (start=$start, limit=$limit)")
    }
}
