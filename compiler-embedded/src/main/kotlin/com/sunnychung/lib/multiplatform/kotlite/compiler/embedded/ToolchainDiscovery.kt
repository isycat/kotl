package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

data class ToolBinary(
    val name: String,
    val path: Path,
    val versionLine: String,
    val extraPathDirs: List<Path> = emptyList(),
)

data class DiscoveredToolchains(
    val hostOs: String,
    val gcc: ToolBinary?,
    val clang: ToolBinary?,
    val ldLld: ToolBinary?,
    val llvmAr: ToolBinary?,
    val cmake: ToolBinary?,
    val armNoneEabiGcc: ToolBinary?,
    val picoSdkPath: Path?,
) {
    val isWindows: Boolean get() = hostOs.lowercase().contains("win")
    val hasDesktopGcc: Boolean get() = gcc != null
    val hasDesktopUbsan: Boolean get() = if (isWindows) clang != null && gcc != null else clang != null
    val hasThumbV6mTier1: Boolean get() = clang != null && ldLld != null
    val hasPicoSdkTier2: Boolean get() = armNoneEabiGcc != null && cmake != null && picoSdkPath != null
}

/**
 * Portably locates host and cross-compilation toolchains across Windows, Linux, and macOS,
 * checking explicit override env vars, Kotlin/Native `.konan` bundles, `PATH`, and common
 * installation directories.
 */
object ToolchainDiscovery {

    @Volatile
    private var cached: DiscoveredToolchains? = null

    fun discover(forceRefresh: Boolean = false): DiscoveredToolchains {
        if (!forceRefresh) {
            cached?.let { return it }
        }
        val osName = System.getProperty("os.name") ?: "unknown"
        val isWin = osName.lowercase().contains("win")
        val exe = if (isWin) ".exe" else ""

        val gccPath = findTool(
            envVar = "KOTL_GCC",
            pathNames = listOf("gcc$exe", "cc$exe"),
            extraCandidates = konanBins("msys2-mingw-w64-*").map { it.resolve("gcc$exe") },
        )
        val gccExtraDirs = if (isWin && gccPath != null) listOfNotNull(gccPath.parent) else emptyList()
        val gcc = gccPath?.let { probeTool("gcc", it, listOf("--version"), gccExtraDirs) }

        val llvmDirs = konanBins("llvm-*")
        val clangPath = findTool(
            envVar = "KOTL_CLANG",
            pathNames = listOf("clang$exe"),
            extraCandidates = llvmDirs.map { it.resolve("clang$exe") },
        )
        val clangExtraDirs = buildList {
            if (isWin) {
                clangPath?.parent?.let { add(it) }
                gccPath?.parent?.let { add(it) }
            }
        }.distinct()
        val clang = clangPath?.let { probeTool("clang", it, listOf("--version"), clangExtraDirs) }

        val lldPath = findTool(
            envVar = "KOTL_LLD",
            pathNames = listOf("ld.lld$exe"),
            extraCandidates = buildList {
                clangPath?.parent?.let { add(it.resolve("ld.lld$exe")) }
                llvmDirs.forEach { add(it.resolve("ld.lld$exe")) }
            },
        )
        val ldLld = lldPath?.let {
            probeTool("ld.lld", it, listOf("--version"), listOfNotNull(it.parent))
        }

        val llvmArPath = findTool(
            envVar = "KOTL_LLVM_AR",
            pathNames = listOf("llvm-ar$exe"),
            extraCandidates = buildList {
                clangPath?.parent?.let { add(it.resolve("llvm-ar$exe")) }
                llvmDirs.forEach { add(it.resolve("llvm-ar$exe")) }
            },
        )
        val llvmAr = llvmArPath?.let {
            probeTool("llvm-ar", it, listOf("--version"), listOfNotNull(it.parent))
        }

        val cmakePath = findTool(
            envVar = "KOTL_CMAKE",
            pathNames = listOf("cmake$exe"),
            extraCandidates = buildList {
                if (isWin) {
                    listOfNotNull(
                        System.getenv("ProgramFiles"),
                        System.getenv("ProgramFiles(x86)"),
                    ).forEach { pf ->
                        add(Paths.get(pf, "CMake", "bin", "cmake.exe"))
                    }
                }
            },
        )
        val cmake = cmakePath?.let { probeTool("cmake", it, listOf("--version"), listOfNotNull(it.parent)) }

        val armGccPath = findTool(
            envVar = "KOTL_ARM_NONE_EABI_GCC",
            pathNames = listOf("arm-none-eabi-gcc$exe"),
            extraCandidates = emptyList(),
        )
        val armNoneEabiGcc = armGccPath?.let {
            probeTool("arm-none-eabi-gcc", it, listOf("--version"), listOfNotNull(it.parent))
        }

        val picoSdk = findPicoSdk()

        val result = DiscoveredToolchains(
            hostOs = osName,
            gcc = gcc,
            clang = clang,
            ldLld = ldLld,
            llvmAr = llvmAr,
            cmake = cmake,
            armNoneEabiGcc = armNoneEabiGcc,
            picoSdkPath = picoSdk,
        )
        cached = result
        return result
    }

    fun runProcess(
        command: List<String>,
        workingDir: Path? = null,
        prependPathDirs: List<Path> = emptyList(),
        timeoutSeconds: Long = 60,
    ): ProcessOutput {
        val pb = ProcessBuilder(command)
        if (workingDir != null) {
            pb.directory(workingDir.toFile())
        }
        if (prependPathDirs.isNotEmpty()) {
            val env = pb.environment()
            val pathKey = env.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
            val existing = env[pathKey].orEmpty()
            val prefix = prependPathDirs.joinToString(File.pathSeparator) { it.toAbsolutePath().toString() }
            env[pathKey] = if (existing.isEmpty()) prefix else "$prefix${File.pathSeparator}$existing"
        }
        pb.redirectErrorStream(false)
        val proc = pb.start()
        val outBuf = StringBuilder()
        val errBuf = StringBuilder()
        val tOut = Thread {
            proc.inputStream.bufferedReader().use { r -> outBuf.append(r.readText()) }
        }
        val tErr = Thread {
            proc.errorStream.bufferedReader().use { r -> errBuf.append(r.readText()) }
        }
        tOut.start()
        tErr.start()
        val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            tOut.join(2000)
            tErr.join(2000)
            return ProcessOutput(
                exitCode = -1,
                stdout = outBuf.toString(),
                stderr = errBuf.toString() + "\n[process timed out after ${timeoutSeconds}s]",
                timedOut = true,
            )
        }
        tOut.join(5000)
        tErr.join(5000)
        return ProcessOutput(
            exitCode = proc.exitValue(),
            stdout = outBuf.toString(),
            stderr = errBuf.toString(),
            timedOut = false,
        )
    }

    data class ProcessOutput(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val timedOut: Boolean = false,
    )

    private fun findTool(
        envVar: String,
        pathNames: List<String>,
        extraCandidates: List<Path>,
    ): Path? {
        System.getenv(envVar)?.takeIf { it.isNotBlank() }?.let { raw ->
            val p = Paths.get(raw)
            if (Files.isRegularFile(p)) return p.toAbsolutePath().normalize()
        }
        // Check explicit extra candidates (e.g. .konan bundles) and PATH.
        val pathEnv = System.getenv("PATH").orEmpty()
        val pathDirs = pathEnv.split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { Paths.get(it) }.getOrNull() }

        for (name in pathNames) {
            for (dir in pathDirs) {
                val cand = dir.resolve(name)
                if (Files.isRegularFile(cand)) return cand.toAbsolutePath().normalize()
            }
        }
        for (cand in extraCandidates) {
            if (Files.isRegularFile(cand)) return cand.toAbsolutePath().normalize()
        }
        return null
    }

    private fun konanBins(globPrefix: String): List<Path> {
        val home = System.getProperty("user.home") ?: return emptyList()
        val depsDir = Paths.get(home, ".konan", "dependencies")
        if (!Files.isDirectory(depsDir)) return emptyList()
        val prefix = globPrefix.removeSuffix("*")
        val dirs = mutableListOf<Path>()
        Files.list(depsDir).use { stream ->
            stream.forEach { child ->
                val name = child.fileName?.toString().orEmpty()
                if (name.startsWith(prefix) && Files.isDirectory(child)) {
                    val bin = child.resolve("bin")
                    if (Files.isDirectory(bin)) dirs.add(bin.toAbsolutePath().normalize())
                }
            }
        }
        return dirs.sortedByDescending { it.toString() }
    }

    private fun findPicoSdk(): Path? {
        val sdkEnv = System.getenv("PICO_SDK_PATH")?.takeIf { it.isNotBlank() } ?: return null
        val dir = Paths.get(sdkEnv)
        return if (Files.isDirectory(dir) && Files.isRegularFile(dir.resolve("pico_sdk_init.cmake"))) {
            dir.toAbsolutePath().normalize()
        } else {
            null
        }
    }

    private fun probeTool(
        name: String,
        path: Path,
        args: List<String>,
        extraPathDirs: List<Path>,
    ): ToolBinary? {
        val res = runCatching {
            runProcess(listOf(path.toString()) + args, prependPathDirs = extraPathDirs, timeoutSeconds = 15)
        }.getOrNull() ?: return null
        if (res.exitCode != 0) return null
        val line = (res.stdout.lineSequence() + res.stderr.lineSequence())
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: "unknown"
        return ToolBinary(name, path, line, extraPathDirs)
    }
}
