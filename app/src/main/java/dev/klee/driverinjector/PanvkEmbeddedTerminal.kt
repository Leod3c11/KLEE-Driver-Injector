package dev.klee.driverinjector

import android.content.Context
import android.system.Os
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream

data class TerminalLine(
    val id: Long,
    val text: String,
    val kind: TerminalLineKind = TerminalLineKind.NORMAL
)

enum class TerminalLineKind {
    COMMAND,
    HEADER,
    SUCCESS,
    ERROR,
    WARNING,
    NORMAL
}

data class EmbeddedTerminalState(
    val lines: List<TerminalLine> = emptyList(),
    val running: Boolean = false,
    val activeLabel: String = "",
    val setupProgressPercent: Int? = null,
    val useRootShell: Boolean = false,
    val prootAvailable: Boolean = true,
    val workDirPath: String = "",
    val lastExitCode: Int? = null,
    val detectedZipPath: String? = null,
    val envReady: Boolean = false,
    val ndkArm64Detected: Boolean = false,
    val termuxToolchainDetected: Boolean = false,
    val commandHistory: List<String> = emptyList()
)

/**
 * Self-contained Interactive ARM64 Terminal & Automatic Ubuntu 24.04 + NDK r30
 * Mesa PanVK Build Environment inside KLEE Driver Injector.
 *
 * Works 100% WITHOUT ROOT via bundled 16KB-aligned PRoot (libproot.so + libproot_loader.so),
 * and also supports optional accelerated Root Chroot on rooted devices.
 *
 * 2-Step Automated Workflow:
 *   Step 1: runAutoSetupEnvironment() -> Downloads Ubuntu 24.04 ARM64 Base (~30 MB)
 *           + Android NDK r30 ARM64 Linux (~160 MB), extracts Ubuntu rootfs, installs
 *           LLVM 18 + Clang + Meson + Ninja + Glslang + Mesa deps + NDK r30 in /opt/android-ndk.
 *   Step 2: runPanvkBuildRecipe() -> Compiles Mesa PanVK inside Ubuntu 24.04 ARM64 (PRoot or Chroot),
 *           streams output live, exports .adpkg.zip to app sandbox, and auto-imports it into Drivers!
 */
class PanvkEmbeddedTerminal(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val CHROOT_BASE = "/data/local/tmp/klee_panvk_env"
        private const val CHROOT_ROOTFS_DIR = "$CHROOT_BASE/ubuntu-arm64"
        private const val CHROOT_ENV_STAMP_PATH = "$CHROOT_ROOTFS_DIR/opt/klee_panvk_env_ready"
        private const val NDK_URL_ARM64_GNU =
            "https://github.com/HomuHomu833/android-ndk-custom/releases/download/r30/android-ndk-r30-aarch64-linux-gnu.tar.xz"
        private const val UBUNTU_SUMS_URL =
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/SHA256SUMS"
        private const val UBUNTU_FALLBACK_URL =
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
    }

    private val workDir: File = File(context.filesDir, "panvk_forge").apply { mkdirs() }
    private val dlDir: File = File(workDir, "downloads").apply { mkdirs() }
    private val outDir: File = File(workDir, "out").apply { mkdirs() }
    private val prootRootfsDir: File = File(workDir, "ubuntu-arm64").apply { mkdirs() }
    private val fakeProcDir: File = File(workDir, "fake_proc").apply { mkdirs() }
    private val prootTmpDir: File = File(context.cacheDir, "proot_tmp").apply { mkdirs() }
    private val nativeLibDir: File = File(context.applicationInfo.nativeLibraryDir)
    private val prootBin: File = File(nativeLibDir, "libproot.so")
    private val prootLoader: File = File(nativeLibDir, "libproot_loader.so")
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var lineSeq = 1L
    private var activeProcess: Process? = null
    private var activeJob: Job? = null
    private var lastKnownHasRoot: Boolean = false
    private val fullLogLock = Any()
    private val fullLogHistory = ArrayDeque<String>(4096)

    private val _state = MutableStateFlow(
        EmbeddedTerminalState(
            lines = listOf(
                TerminalLine(lineSeq++, "╔══════════════════════════════════════════════════╗", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "║  KLEE PanVK Forge · Compilador ARM64 (Sem Root)  ║", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "╚══════════════════════════════════════════════════╝", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "Engine PRoot integrada: compila Ubuntu 24.04 + LLVM 18 + NDK r30 SEM precisar de Root!", TerminalLineKind.SUCCESS),
                TerminalLine(lineSeq++, "Passo 1: Toque em '1. Baixar e Preparar Ambiente Automático'.", TerminalLineKind.NORMAL),
                TerminalLine(lineSeq++, "Passo 2: Toque em '2. Começar a Compilar PanVK' e aguarde a importação automática!", TerminalLineKind.NORMAL)
            ),
            workDirPath = workDir.absolutePath,
            prootAvailable = prootBin.isFile && prootLoader.isFile
        )
    )
    val state = _state.asStateFlow()

    fun syncEnvironmentHints(hasRoot: Boolean) {
        lastKnownHasRoot = hasRoot
        scope.launch(Dispatchers.IO) {
            val prootOk = prootBin.isFile && prootLoader.isFile
            val termuxPresent = File("/data/data/com.termux/files/usr/bin").exists()
            val useRoot = if (!hasRoot) false else _state.value.useRootShell
            val (envReady, ndkReady) = probeBackendReadiness(useRoot)

            _state.value = _state.value.copy(
                useRootShell = useRoot,
                prootAvailable = prootOk,
                envReady = envReady,
                ndkArm64Detected = ndkReady,
                termuxToolchainDetected = termuxPresent
            )
        }
    }

    fun setUseRootShell(useRoot: Boolean) {
        val effective = useRoot && lastKnownHasRoot
        _state.value = _state.value.copy(useRootShell = effective)
        appendLine(
            "[Engine] Modo alterado para: ${if (effective) "Root Chroot (Kernel nativo)" else "PRoot (Sem Root · Ubuntu 24.04 ARM64)"}",
            TerminalLineKind.HEADER
        )
        scope.launch(Dispatchers.IO) {
            val (envReady, ndkReady) = probeBackendReadiness(effective)
            _state.value = _state.value.copy(envReady = envReady, ndkArm64Detected = ndkReady)
        }
    }

    fun clear() {
        synchronized(fullLogLock) { fullLogHistory.clear() }
        _state.value = _state.value.copy(
            lines = listOf(
                TerminalLine(lineSeq++, "[Terminal limpo · ${timeFmt.format(Date())}]", TerminalLineKind.HEADER)
            ),
            lastExitCode = null
        )
    }

    fun exportText(): String {
        val captured = synchronized(fullLogLock) {
            if (fullLogHistory.isNotEmpty()) fullLogHistory.joinToString("\n") else null
        }
        return captured ?: _state.value.lines.joinToString("\n") { it.text }
    }

    fun buildCompilationLogReport(
        telemetry: PanvkHardwareTelemetry,
        recipe: PanvkBuildRecipe?
    ): String {
        val st = _state.value
        val nowIso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        val termText = exportText()
        val mesonLog = findLatestMesonLog(st.useRootShell && lastKnownHasRoot)

        return buildString {
            appendLine("=== KLEE PanVK Forge — Driver Compilation Log (v1.7.0) ===")
            appendLine("Timestamp: $nowIso")
            appendLine("Device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} (${android.os.Build.DEVICE})")
            appendLine("Fingerprint: ${android.os.Build.FINGERPRINT}")
            appendLine("GPU: ${telemetry.gpuName} · ${telemetry.archFamily} (${telemetry.archVersion}) · Backend: ${telemetry.backendType}")
            appendLine("SoC: ${telemetry.socHardware} · Page Size: ${telemetry.pageSizeKb} KB · Android SDK: ${telemetry.androidSdk}")
            appendLine("/dev/mali0: ${telemetry.devMaliPresent} · Recommended Profile: ${telemetry.recommendedProfileId}")
            appendLine("Engine Mode: ${if (st.useRootShell) "Root Chroot" else "PRoot (No-Root)"} · hasRoot=$lastKnownHasRoot · prootAvailable=${st.prootAvailable}")
            appendLine("Environment Ready: ${st.envReady} · NDK ARM64: ${st.ndkArm64Detected} · Running: ${st.running}")
            appendLine("Last Exit Code: ${st.lastExitCode ?: "n/a"} · Detected ZIP: ${st.detectedZipPath ?: "none"}")
            appendLine("WorkDir: ${st.workDirPath}")
            if (recipe != null) {
                appendLine()
                appendLine("--- Active PanVK Build Recipe ---")
                appendLine("buildName=${recipe.buildName}")
                appendLine("sourcePreset=${recipe.sourcePreset} · customRepoUrl=${recipe.customRepoUrl.ifBlank { "(default)" }} · gitRef=${recipe.gitRef.ifBlank { "(default)" }}")
                appendLine("archProfile=${recipe.archProfile} · buildType=${recipe.buildType} · androidApi=${recipe.androidApi} · cpuTuning=${recipe.cpuTuning}")
                appendLine("align16k=${recipe.align16k} · enableGralloc=${recipe.enableGralloc} · enableLto=${recipe.enableLto} · stripSymbols=${recipe.stripSymbols}")
                if (recipe.customPatchUrl.isNotBlank()) appendLine("customPatchUrl=${recipe.customPatchUrl}")
                if (recipe.extraMesonArgs.isNotBlank()) appendLine("extraMesonArgs=${recipe.extraMesonArgs}")
            }
            appendLine()
            appendLine("--- Full Terminal Compilation Output ---")
            appendLine(termText)
            if (mesonLog != null) {
                appendLine()
                appendLine("--- Latest meson-log.txt (${mesonLog.first}) ---")
                appendLine(mesonLog.second)
            }
            appendLine()
            appendLine("=== END OF KLEE PANVK COMPILATION LOG (v1.7.0) ===")
        }
    }

    private fun findLatestMesonLog(checkRootChroot: Boolean): Pair<String, String>? {
        // 1. Check PRoot rootfs inside app storage (no root needed)
        val prootRoot = File(prootRootfsDir, "root")
        val latestLocal = runCatching {
            if (prootRoot.isDirectory) {
                prootRoot.walkTopDown()
                    .maxDepth(5)
                    .filter { it.isFile && it.name == "meson-log.txt" }
                    .maxByOrNull { it.lastModified() }
            } else null
        }.getOrNull()
        if (latestLocal != null && latestLocal.canRead()) {
            val tail = runCatching {
                latestLocal.readLines().takeLast(350).joinToString("\n")
            }.getOrNull()
            if (!tail.isNullOrBlank()) {
                return latestLocal.absolutePath to tail
            }
        }
        // 2. Check Root Chroot if active
        if (checkRootChroot) {
            val foundPath = runQuickRootCheck(
                "ls -t $CHROOT_ROOTFS_DIR/root/panvk_work_*/src/build-*/meson-logs/meson-log.txt 2>/dev/null | head -n 1"
            ).trim()
            if (foundPath.isNotBlank()) {
                val tail = runQuickRootCheck("tail -n 350 '$foundPath' 2>/dev/null")
                if (tail.isNotBlank()) {
                    return foundPath to tail
                }
            }
        }
        return null
    }

    fun stopActiveProcess() {
        val proc = activeProcess
        if (proc != null) {
            appendLine("^C [Interrompendo processo em execução...]", TerminalLineKind.WARNING)
            runCatching { proc.destroy() }
            runCatching { proc.destroyForcibly() }
            activeProcess = null
        }
        activeJob?.cancel()
        activeJob = null
        PanvkBuildKeepAliveService.stop(context)
        if (_state.value.useRootShell && lastKnownHasRoot) {
            scope.launch(Dispatchers.IO) {
                runQuickRootCheck("pkill -9 -f 'build_panvk|ninja|meson|clang|apt-get|tar' 2>/dev/null || true")
            }
        }
        _state.value = _state.value.copy(running = false, activeLabel = "", setupProgressPercent = null, lastExitCode = 130)
    }

    // =========================================================================
    // STEP 1: 1-TAP AUTOMATIC ENVIRONMENT SETUP (PRoot No-Root OR Root Chroot)
    // =========================================================================

    fun runAutoSetupEnvironment(hasRoot: Boolean) {
        lastKnownHasRoot = hasRoot
        if (_state.value.running) {
            appendLine("[Aviso] Já existe uma tarefa em execução. Toque em 'Parar' primeiro.", TerminalLineKind.WARNING)
            return
        }

        val useRootChroot = hasRoot && _state.value.useRootShell
        if (!useRootChroot && (!prootBin.isFile || !prootLoader.isFile)) {
            appendLine("[ERR] Binários PRoot (libproot.so / libproot_loader.so) não encontrados em ${nativeLibDir.absolutePath}.", TerminalLineKind.ERROR)
            return
        }

        val engineLabel = if (useRootChroot) "Root Chroot" else "PRoot Sem Root"
        PanvkBuildKeepAliveService.start(context, "Preparando Ambiente ($engineLabel)...")
        _state.value = _state.value.copy(
            running = true,
            useRootShell = useRootChroot,
            activeLabel = "Preparando Ambiente ($engineLabel · 1/4)",
            setupProgressPercent = 2,
            lastExitCode = null
        )

        activeJob = scope.launch(Dispatchers.IO) {
            var exitCode = -1
            try {
                appendLine("====================================================", TerminalLineKind.HEADER)
                appendLine("[PanVK Forge] SETUP AUTOMÁTICO ($engineLabel)", TerminalLineKind.HEADER)
                appendLine("====================================================", TerminalLineKind.HEADER)

                // 1. Download Ubuntu 24.04 LTS ARM64 Base Rootfs (~29 MB)
                val ubuntuTar = File(dlDir, "ubuntu-base-24.04-arm64.tar.gz")
                if (!ubuntuTar.isFile || ubuntuTar.length() < 15_000_000L) {
                    _state.value = _state.value.copy(activeLabel = "Baixando Ubuntu 24.04 ARM64 (~30 MB)...", setupProgressPercent = 5)
                    val ubuntuUrl = resolveLatestUbuntu2404Arm64Url()
                    appendLine("[1/4] Baixando Ubuntu 24.04 LTS ARM64: $ubuntuUrl", TerminalLineKind.COMMAND)
                    downloadFileWithProgress(ubuntuUrl, ubuntuTar, 5, 22)
                    appendLine("[OK] Ubuntu 24.04 ARM64 baixado (${ubuntuTar.length() / (1024 * 1024)} MB)", TerminalLineKind.SUCCESS)
                } else {
                    appendLine("[1/4] Ubuntu 24.04 ARM64 já em cache (${ubuntuTar.length() / (1024 * 1024)} MB) ✓", TerminalLineKind.SUCCESS)
                }

                if (!isActive) return@launch

                // 2. Download Android NDK r30 ARM64 Linux GNU (~160 MB)
                val ndkTar = File(dlDir, "android-ndk-r30-aarch64-linux-gnu.tar.xz")
                if (!ndkTar.isFile || ndkTar.length() < 100_000_000L) {
                    _state.value = _state.value.copy(activeLabel = "Baixando Android NDK r30 ARM64 (~160 MB)...", setupProgressPercent = 24)
                    appendLine("[2/4] Baixando Android NDK r30 ARM64 Linux (~160 MB)...", TerminalLineKind.COMMAND)
                    downloadFileWithProgress(NDK_URL_ARM64_GNU, ndkTar, 24, 56)
                    appendLine("[OK] Android NDK r30 ARM64 baixado (${ndkTar.length() / (1024 * 1024)} MB)", TerminalLineKind.SUCCESS)
                } else {
                    appendLine("[2/4] Android NDK r30 ARM64 já em cache (${ndkTar.length() / (1024 * 1024)} MB) ✓", TerminalLineKind.SUCCESS)
                }

                if (!isActive) return@launch

                if (!useRootChroot) {
                    // ---------- NO-ROOT PROOT AUTOMATIC SETUP ----------
                    val bashBin = File(prootRootfsDir, "usr/bin/bash")
                    if (!bashBin.isFile) {
                        _state.value = _state.value.copy(activeLabel = "Extraindo Ubuntu 24.04 ARM64 (Sem Root)...", setupProgressPercent = 58)
                        appendLine("[3/4] Extraindo rootfs Ubuntu 24.04 ARM64 no sandbox do app...", TerminalLineKind.COMMAND)
                        prootRootfsDir.mkdirs()
                        val extractedCount = extractTarGzPureKotlin(ubuntuTar, prootRootfsDir) { count ->
                            if (count % 800 == 0) {
                                val p = (58 + (count / 400).coerceAtMost(8))
                                _state.value = _state.value.copy(setupProgressPercent = p)
                                appendLine("  ↳ $count arquivos extraídos...", TerminalLineKind.NORMAL)
                            }
                        }
                        appendLine("[OK] Ubuntu 24.04 ARM64 extraído ($extractedCount itens)!", TerminalLineKind.SUCCESS)
                    } else {
                        appendLine("[3/4] Rootfs Ubuntu 24.04 já extraído, reaproveitando ✓", TerminalLineKind.SUCCESS)
                    }

                    if (!isActive) return@launch

                    prepareProotEnvironmentFiles()
                    val guestNdkTar = File(prootRootfsDir, "tmp/ndk.tar.xz")
                    guestNdkTar.parentFile?.mkdirs()
                    ndkTar.copyTo(guestNdkTar, overwrite = true)

                    _state.value = _state.value.copy(activeLabel = "Instalando Clang, LLVM 18, Meson, Ninja e NDK r30...", setupProgressPercent = 68)
                    appendLine("[4/4] Iniciando PRoot (Sem Root) para instalar toolchain Mesa + NDK r30 (2–6 min)...", TerminalLineKind.COMMAND)

                    val pb = buildProotProcessBuilder(buildGuestUbuntuInstallBash())
                    exitCode = executeStreamingProcessBuilder(pb) { line ->
                        when {
                            line.contains("[STAGE 3B]") -> _state.value = _state.value.copy(setupProgressPercent = 72, activeLabel = "Instalando Clang, LLVM 18, Meson e Ninja...")
                            line.contains("[STAGE 3C]") -> _state.value = _state.value.copy(setupProgressPercent = 88, activeLabel = "Extraindo Android NDK r30 ARM64...")
                            line.contains("[STAGE 4]") -> _state.value = _state.value.copy(setupProgressPercent = 96, activeLabel = "Validando toolchain completo...")
                        }
                    }
                } else {
                    // ---------- OPTIONAL ROOT CHROOT AUTOMATIC SETUP ----------
                    _state.value = _state.value.copy(activeLabel = "Instalando LLVM 18, Meson, Ninja e NDK r30 (Root)...", setupProgressPercent = 60)
                    appendLine("[3/4] Montando Root Chroot Ubuntu 24.04 ARM64 e instalando compiladores...", TerminalLineKind.COMMAND)

                    val setupScript = buildRootChrootSetupScript(ubuntuTar.absolutePath, ndkTar.absolutePath)
                    val pb = ProcessBuilder(listOf("su", "-c", setupScript))
                        .directory(workDir)
                        .redirectErrorStream(true)
                    exitCode = executeStreamingProcessBuilder(pb) { line ->
                        when {
                            line.contains("[STAGE 3A]") -> _state.value = _state.value.copy(setupProgressPercent = 65, activeLabel = "Extraindo Ubuntu 24.04 ARM64...")
                            line.contains("[STAGE 3B]") -> _state.value = _state.value.copy(setupProgressPercent = 72, activeLabel = "Instalando Clang, LLVM 18, Meson e Ninja...")
                            line.contains("[STAGE 3C]") -> _state.value = _state.value.copy(setupProgressPercent = 88, activeLabel = "Extraindo Android NDK r30 ARM64...")
                            line.contains("[STAGE 4]") -> _state.value = _state.value.copy(setupProgressPercent = 96, activeLabel = "Validando toolchain completo...")
                        }
                    }
                }

                if (exitCode == 0) {
                    appendLine("====================================================", TerminalLineKind.SUCCESS)
                    appendLine("[OK] AMBIENTE 100% PRONTO ($engineLabel)! Agora toque em '2. Começar a Compilar PanVK'!", TerminalLineKind.SUCCESS)
                    appendLine("====================================================", TerminalLineKind.SUCCESS)
                    runCatching { ubuntuTar.delete() }
                    runCatching { ndkTar.delete() }
                } else {
                    appendLine("[ERR] Setup terminou com exit=$exitCode. Confira os detalhes acima.", TerminalLineKind.ERROR)
                }
            } catch (t: Throwable) {
                if (isActive) {
                    appendLine("[ERR] Falha no setup automático: ${t.message ?: t.javaClass.simpleName}", TerminalLineKind.ERROR)
                }
            } finally {
                PanvkBuildKeepAliveService.stop(context)
                val (envReady, ndkReady) = probeBackendReadiness(useRootChroot)
                _state.value = _state.value.copy(
                    running = false,
                    activeLabel = "",
                    setupProgressPercent = null,
                    lastExitCode = exitCode,
                    envReady = envReady,
                    ndkArm64Detected = ndkReady
                )
            }
        }
    }

    // =========================================================================
    // STEP 2: 1-TAP AUTOMATIC PANVK COMPILATION + AUTO-IMPORT INTO DRIVERS
    // =========================================================================

    fun runPanvkBuildRecipe(recipe: PanvkBuildRecipe, onZipReady: (File) -> Unit) {
        if (_state.value.running) {
            appendLine("[Aviso] Já existe uma compilação rodando. Toque em 'Parar' primeiro.", TerminalLineKind.WARNING)
            return
        }

        val useRootChroot = lastKnownHasRoot && _state.value.useRootShell
        if (!_state.value.envReady) {
            appendLine("[Aviso] Ambiente Ubuntu 24.04 ARM64 ainda não preparado. Toque primeiro em '1. Baixar e Preparar Ambiente Automático'!", TerminalLineKind.WARNING)
            return
        }

        val safeName = recipe.buildName.ifBlank { "PanVK_Custom" }.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val scriptFile = File(workDir, "build_panvk_${safeName}.sh")
        val scriptText = PanvkForgeEngine.generateLocalBuildScript(recipe)
        scriptFile.writeText(scriptText)
        scriptFile.setReadable(true, false)
        scriptFile.setExecutable(true, false)

        val totalCores = Runtime.getRuntime().availableProcessors().coerceIn(2, 32)
        val effectiveJobs = if (recipe.parallelJobs > 0) recipe.parallelJobs else totalCores
        val engineLabel = if (useRootChroot) "Root Chroot" else "PRoot Sem Root"
        appendLine("====================================================", TerminalLineKind.HEADER)
        appendLine("$ [Compilando PanVK ($engineLabel · ${effectiveJobs}/${totalCores} cores): ${recipe.buildName} (${recipe.sourcePreset} · ${recipe.archProfile})]", TerminalLineKind.COMMAND)
        appendLine("====================================================", TerminalLineKind.HEADER)

        // Clean old zips from outDir before build so auto-detection finds the exact newly built zip
        outDir.listFiles()?.filter { it.name.endsWith(".zip") }?.forEach { it.delete() }

        if (!useRootChroot) {
            // ---------- NO-ROOT PROOT COMPILATION ----------
            prepareProotEnvironmentFiles()
            val guestScript = File(prootRootfsDir, "root/build_panvk.sh")
            guestScript.parentFile?.mkdirs()
            scriptFile.copyTo(guestScript, overwrite = true)
            runCatching { Os.chmod(guestScript.absolutePath, 0x1ED) } // 0755

            val pb = buildProotProcessBuilder(
                bashScript = "/bin/bash /root/build_panvk.sh",
                extraEnv = listOf(
                    "WORKDIR=/root/panvk_work_${safeName}",
                    "OUT_DIR=/root/out",
                    "KLEE_BUILD_JOBS=$effectiveJobs"
                )
            )
            launchProcessBuilder(pb, "Compilando ${recipe.buildName} (${effectiveJobs}x cores)") { exitCode, detectedZip ->
                if (exitCode == 0 && detectedZip != null && detectedZip.isFile) {
                    onZipReady(detectedZip)
                }
            }
        } else {
            // ---------- ROOT CHROOT COMPILATION ----------
            val appUid = android.os.Process.myUid()
            val fullCmd = """
                set -e
                ${chrootMountPrelude()}
                mkdir -p "$CHROOT_ROOTFS_DIR/root/out" "${outDir.absolutePath}"
                cp -f "${scriptFile.absolutePath}" "$CHROOT_ROOTFS_DIR/root/build_panvk.sh"
                chmod +x "$CHROOT_ROOTFS_DIR/root/build_panvk.sh"
                rm -f "$CHROOT_ROOTFS_DIR/root/out/"*.zip 2>/dev/null || true
                unset LD_PRELOAD LD_LIBRARY_PATH
                chroot "$CHROOT_ROOTFS_DIR" /usr/bin/env -i \
                  HOME=/root \
                  USER=root \
                  TERM=xterm-256color \
                  PYTHONUNBUFFERED=1 \
                  MALLOC_ARENA_MAX=2 \
                  KLEE_BUILD_JOBS=$effectiveJobs \
                  RUSTUP_HOME=/opt/rustup \
                  CARGO_HOME=/opt/cargo \
                  LIBCLANG_PATH=/usr/lib/llvm-18/lib \
                  PATH=/opt/cargo/bin:/root/.cargo/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
                  ANDROID_NDK_HOME=/opt/android-ndk \
                  ANDROID_NDK_ROOT=/opt/android-ndk \
                  WORKDIR=/root/panvk_work_${safeName} \
                  OUT_DIR=/root/out \
                  /bin/bash /root/build_panvk.sh
                BUILT_ZIP=$(ls -t "$CHROOT_ROOTFS_DIR/root/out/"*.zip 2>/dev/null | head -n 1 || true)
                if [ -n "${'$'}BUILT_ZIP" ] && [ -f "${'$'}BUILT_ZIP" ]; then
                  DEST="${outDir.absolutePath}/$(basename "${'$'}BUILT_ZIP")"
                  cp -f "${'$'}BUILT_ZIP" "${'$'}DEST"
                  chown $appUid:$appUid "${'$'}DEST" 2>/dev/null || true
                  chmod 644 "${'$'}DEST"
                  echo "[OK] Driver PanVK pronto em: ${'$'}DEST"
                fi
            """.trimIndent()
            val pb = ProcessBuilder(listOf("su", "-c", fullCmd))
                .directory(workDir)
                .redirectErrorStream(true)
            launchProcessBuilder(pb, "Compilando ${recipe.buildName} (Root · ${effectiveJobs}x cores)") { exitCode, detectedZip ->
                if (exitCode == 0 && detectedZip != null && detectedZip.isFile) {
                    onZipReady(detectedZip)
                }
            }
        }
    }

    // =========================================================================
    // Interactive Shell Commands & Environment Audit
    // =========================================================================

    fun runInteractiveCommand(command: String, label: String = command.take(36)) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        if (_state.value.running) {
            appendLine("[Aviso] Já existe um processo rodando. Toque em 'Parar' (Ctrl+C) primeiro.", TerminalLineKind.WARNING)
            return
        }
        val hist = (_state.value.commandHistory.filterNot { it == trimmed } + trimmed).takeLast(20)
        _state.value = _state.value.copy(commandHistory = hist)
        appendLine("$ $trimmed", TerminalLineKind.COMMAND)

        val useRootChroot = lastKnownHasRoot && _state.value.useRootShell
        val pb = when {
            _state.value.envReady && !useRootChroot && prootBin.isFile && prootLoader.isFile -> {
                prepareProotEnvironmentFiles()
                buildProotProcessBuilder(trimmed)
            }
            _state.value.envReady && useRootChroot -> {
                val escaped = trimmed.replace("'", "'\"'\"'")
                val cmd = """
                    ${chrootMountPrelude()}
                    unset LD_PRELOAD LD_LIBRARY_PATH
                    chroot "$CHROOT_ROOTFS_DIR" /usr/bin/env -i \
                      HOME=/root USER=root TERM=xterm-256color \
                      RUSTUP_HOME=/opt/rustup CARGO_HOME=/opt/cargo LIBCLANG_PATH=/usr/lib/llvm-18/lib \
                      PATH=/opt/cargo/bin:/root/.cargo/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
                      ANDROID_NDK_HOME=/opt/android-ndk ANDROID_NDK_ROOT=/opt/android-ndk \
                      /bin/bash -c '$escaped'
                """.trimIndent()
                ProcessBuilder(listOf("su", "-c", cmd)).directory(workDir).redirectErrorStream(true)
            }
            else -> {
                val shellCmd = buildSandboxPreamble() + "\n" + trimmed
                ProcessBuilder(listOf("/system/bin/sh", "-c", shellCmd)).directory(workDir).redirectErrorStream(true)
            }
        }
        launchProcessBuilder(pb, label)
    }

    fun runEnvironmentAudit() {
        if (_state.value.running) {
            appendLine("[Aviso] Aguarde ou pare o comando atual primeiro.", TerminalLineKind.WARNING)
            return
        }
        appendLine("$ [Verificar Ambiente PanVK]", TerminalLineKind.COMMAND)
        val useRootChroot = lastKnownHasRoot && _state.value.useRootShell
        val auditBash = """
            echo "=== Ubuntu 24.04 ARM64 (${if (useRootChroot) "Root Chroot" else "PRoot Sem Root"}) ==="
            uname -a
            df -h / 2>/dev/null | tail -n 1 || true
            for t in git curl clang clang++ meson ninja python3 glslangValidator bison flex zip pkg-config; do
              p=$(command -v "${'$'}t" 2>/dev/null || true)
              if [ -n "${'$'}p" ]; then echo "[OK] ${'$'}t -> ${'$'}p"; else echo "[FALTA] ${'$'}t"; fi
            done
            for t in rustc bindgen; do
              p=$(command -v "${'$'}t" 2>/dev/null || true)
              if [ -n "${'$'}p" ]; then echo "[OK] ${'$'}t -> ${'$'}p (${'$'}("${'$'}t" --version 2>/dev/null | head -n1))"; else echo "[AUTO Mesa 27+] ${'$'}t (será instalado automaticamente se compilar Mesa 27+/Kraid)"; fi
            done
            NDK_BIN=$(ls -d /opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin 2>/dev/null | head -n1)
            if [ -n "${'$'}NDK_BIN" ]; then
              echo "[OK] NDK ARM64 -> ${'$'}NDK_BIN"
              "${'$'}NDK_BIN/aarch64-linux-android31-clang" --version | head -n 1
            else
              echo "[FALTA] NDK ARM64 em /opt/android-ndk"
            fi
        """.trimIndent()

        val pb = when {
            _state.value.envReady && !useRootChroot && prootBin.isFile && prootLoader.isFile -> {
                prepareProotEnvironmentFiles()
                buildProotProcessBuilder(auditBash)
            }
            _state.value.envReady && useRootChroot -> {
                val escaped = auditBash.replace("'", "'\"'\"'")
                val cmd = """
                    ${chrootMountPrelude()}
                    unset LD_PRELOAD LD_LIBRARY_PATH
                    chroot "$CHROOT_ROOTFS_DIR" /usr/bin/env -i \
                      HOME=/root USER=root \
                      RUSTUP_HOME=/opt/rustup CARGO_HOME=/opt/cargo LIBCLANG_PATH=/usr/lib/llvm-18/lib \
                      PATH=/opt/cargo/bin:/root/.cargo/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
                      ANDROID_NDK_HOME=/opt/android-ndk \
                      /bin/bash -c '$escaped'
                """.trimIndent()
                ProcessBuilder(listOf("su", "-c", cmd)).directory(workDir).redirectErrorStream(true)
            }
            else -> {
                val cmd = buildSandboxPreamble() + "\n" + """
                    echo "=== Host Android (PRoot integrado: ${if (prootBin.isFile) "OK ✓" else "AUSENTE"}) ==="
                    echo "Arch: $(uname -m) · Kernel: $(uname -r)"
                    echo "UID: $(id)"
                    echo "Espaço livre: $(df -h "${workDir.absolutePath}" 2>/dev/null | tail -n 1)"
                    if [ -e /dev/mali0 ]; then echo "[OK] /dev/mali0 presente"; else echo "[WARN] /dev/mali0 ausente"; fi
                    echo "[FALTA] Ambiente Ubuntu 24.04 ARM64 ainda não instalado."
                    echo "Toque no botão '1. Baixar e Preparar Ambiente Automático' acima (funciona SEM ROOT)!"
                """.trimIndent()
                ProcessBuilder(listOf("/system/bin/sh", "-c", cmd)).directory(workDir).redirectErrorStream(true)
            }
        }
        launchProcessBuilder(pb, "Verificar Ambiente")
    }

    // =========================================================================
    // PRoot & Ubuntu Environment Helpers (100% No-Root Capable)
    // =========================================================================

    private fun probeBackendReadiness(useRootChroot: Boolean): Pair<Boolean, Boolean> {
        return if (!useRootChroot) {
            val stamp = File(prootRootfsDir, "opt/klee_panvk_env_ready").isFile
            val ndkPrebuilt = File(prootRootfsDir, "opt/android-ndk/toolchains/llvm/prebuilt")
            val ndkOk = ndkPrebuilt.isDirectory &&
                (ndkPrebuilt.listFiles()?.any { it.isDirectory && File(it, "bin").isDirectory } == true)
            stamp to ndkOk
        } else {
            val probe = runQuickRootCheck(
                "[ -f '$CHROOT_ENV_STAMP_PATH' ] && echo ENV_OK; ls -d '$CHROOT_ROOTFS_DIR'/opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin >/dev/null 2>&1 && echo NDK_OK"
            )
            probe.contains("ENV_OK") to probe.contains("NDK_OK")
        }
    }

    private fun prepareProotEnvironmentFiles() {
        prootTmpDir.mkdirs()
        outDir.mkdirs()
        fakeProcDir.mkdirs()

        // Ensure essential guest directories exist
        listOf("tmp", "root", "root/out", "dev", "proc", "sys", "opt", "etc/apt/apt.conf.d", "etc/dpkg/dpkg.cfg.d").forEach { rel ->
            File(prootRootfsDir, rel).mkdirs()
        }
        runCatching { Os.chmod(File(prootRootfsDir, "tmp").absolutePath, 0x1FF) } // 0777

        // DNS + localhost (resilient resolvers + short timeout to avoid wrapdb/github stalls)
        val resolv = File(prootRootfsDir, "etc/resolv.conf")
        if (resolv.exists() || isSymlink(resolv)) resolv.delete()
        resolv.writeText("options timeout:2 attempts:3\nnameserver 1.1.1.1\nnameserver 8.8.8.8\nnameserver 9.9.9.9\n")
        File(prootRootfsDir, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")

        // Disable APT user dropping (_apt fails inside PRoot) & speed up dpkg I/O
        File(prootRootfsDir, "etc/apt/apt.conf.d/99klee-proot").writeText("APT::Sandbox::User \"root\";\n")
        File(prootRootfsDir, "etc/dpkg/dpkg.cfg.d/99klee-proot").writeText("force-unsafe-io\n")

        // Add Android AID_INET group for compatibility
        val groupFile = File(prootRootfsDir, "etc/group")
        if (groupFile.isFile) {
            val cur = groupFile.readText()
            if (!cur.contains(":3003:")) {
                groupFile.appendText("\naid_inet:x:3003:root,_apt\n")
            }
        }

        // Fake readable /proc files (Android 8+ SELinux hides /proc/stat, /proc/version, /proc/uptime from untrusted apps)
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 32)
        val statText = buildString {
            appendLine("cpu  1000 0 1000 10000 0 0 0 0 0 0")
            for (i in 0 until cores) {
                appendLine("cpu$i 100 0 100 1000 0 0 0 0 0 0")
            }
            appendLine("intr 0")
            appendLine("ctxt 10000")
            appendLine("btime 1700000000")
            appendLine("processes 1000")
            appendLine("procs_running 1")
            appendLine("procs_blocked 0")
        }
        File(fakeProcDir, "stat").writeText(statText)
        File(fakeProcDir, "version").writeText("Linux version 6.6.0-klee-panvk (gcc 13.2.0) #1 SMP PREEMPT aarch64\n")
        File(fakeProcDir, "loadavg").writeText("0.50 0.40 0.30 1/256 1234\n")
        File(fakeProcDir, "uptime").writeText("3600.00 7200.00\n")
        File(fakeProcDir, "vmstat").writeText("nr_free_pages 524288\npgpgin 1000\npgpgout 1000\n")
    }

    private fun buildProotProcessBuilder(
        bashScript: String,
        extraEnv: List<String> = emptyList()
    ): ProcessBuilder {
        val args = mutableListOf(
            prootBin.absolutePath,
            "--kill-on-exit",
            "--link2symlink",
            "-0",
            "-r", prootRootfsDir.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "${File(prootRootfsDir, "tmp").absolutePath}:/dev/shm",
            "-b", "${File(fakeProcDir, "stat").absolutePath}:/proc/stat",
            "-b", "${File(fakeProcDir, "version").absolutePath}:/proc/version",
            "-b", "${File(fakeProcDir, "loadavg").absolutePath}:/proc/loadavg",
            "-b", "${File(fakeProcDir, "uptime").absolutePath}:/proc/uptime",
            "-b", "${File(fakeProcDir, "vmstat").absolutePath}:/proc/vmstat",
            "-b", "${outDir.absolutePath}:/root/out",
            "-w", "/root",
            "/usr/bin/env", "-i",
            "HOME=/root",
            "USER=root",
            "TMPDIR=/tmp",
            "TERM=xterm-256color",
            "LANG=C.UTF-8",
            "DEBIAN_FRONTEND=noninteractive",
            "PYTHONUNBUFFERED=1",
            "MALLOC_ARENA_MAX=2",
            "KLEE_PROOT=1",
            "NINJA_STATUS=[%f/%t] ",
            "RUSTUP_HOME=/opt/rustup",
            "CARGO_HOME=/opt/cargo",
            "LIBCLANG_PATH=/usr/lib/llvm-18/lib",
            "PATH=/opt/cargo/bin:/root/.cargo/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "ANDROID_NDK_HOME=/opt/android-ndk",
            "ANDROID_NDK_ROOT=/opt/android-ndk"
        )
        args.addAll(extraEnv)
        args.add("/bin/bash")
        args.add("-c")
        args.add(bashScript)

        return ProcessBuilder(args).apply {
            directory(workDir)
            redirectErrorStream(true)
            val env = environment()
            env.remove("LD_PRELOAD")
            env.remove("LD_LIBRARY_PATH")
            env["PROOT_LOADER"] = prootLoader.absolutePath
            env["PROOT_TMP_DIR"] = prootTmpDir.absolutePath
            env["PROOT_NO_SECCOMP"] = "1"
        }
    }

    private fun buildGuestUbuntuInstallBash(): String = """
        set -euo pipefail
        echo "[STAGE 3B] Atualizando apt e instalando Clang, LLVM 18, Meson, Ninja, Glslang e deps do Mesa..."
        apt-get update
        apt-get install -y --no-install-recommends \
          ca-certificates build-essential git curl wget unzip zip xz-utils pkg-config cmake \
          meson ninja-build python3 python3-pip python3-setuptools python3-wheel \
          python3-mako python3-yaml python3-packaging python3-ply \
          bison flex glslang-tools spirv-tools \
          clang llvm-dev libclang-dev libclc-18-dev libllvmspirvlib-18-dev \
          libelf-dev libzstd-dev zlib1g-dev libexpat1-dev libxml2-dev
        apt-get clean

        echo "[STAGE 3B] Atualizando Meson (>= 1.7.0), Ninja, Mako, PyYAML e Packaging via pip..."
        python3 -m pip install --break-system-packages --ignore-installed --no-cache-dir --upgrade \
          meson ninja mako pyyaml packaging
        hash -r

        echo "[STAGE 3C] Extraindo Android NDK r30 ARM64 em /opt/android-ndk..."
        rm -rf /opt/android-ndk
        mkdir -p /opt/android-ndk
        tar -xJf /tmp/ndk.tar.xz -C /opt/android-ndk --strip-components=1 --no-same-owner
        rm -f /tmp/ndk.tar.xz

        echo "[STAGE 4] Validando toolchain completo..."
        echo "  meson: $(meson --version) ($(command -v meson))"
        echo "  ninja: $(ninja --version) ($(command -v ninja))"
        echo "  glslang: $(glslangValidator --version | head -n 1)"
        echo "  clang: $(clang --version | head -n 1)"
        NDK_BIN=$(ls -d /opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin | head -n 1)
        echo "  ndk-clang: $("${'$'}NDK_BIN/aarch64-linux-android31-clang" --version | head -n 1)"
        date -u > /opt/klee_panvk_env_ready
        echo "[OK] Toolchain Ubuntu 24.04 + Meson atualizado + LLVM 18 + NDK r30 ARM64 validado!"
    """.trimIndent()

    private fun chrootMountPrelude(): String = """
        mkdir -p "$CHROOT_ROOTFS_DIR/proc" "$CHROOT_ROOTFS_DIR/sys" "$CHROOT_ROOTFS_DIR/dev" "$CHROOT_ROOTFS_DIR/dev/pts" "$CHROOT_ROOTFS_DIR/dev/shm" "$CHROOT_ROOTFS_DIR/tmp" "$CHROOT_ROOTFS_DIR/root"
        chmod 1777 "$CHROOT_ROOTFS_DIR/tmp" "$CHROOT_ROOTFS_DIR/dev/shm" 2>/dev/null || true
        grep -q " $CHROOT_ROOTFS_DIR/proc " /proc/mounts || mount -t proc proc "$CHROOT_ROOTFS_DIR/proc"
        grep -q " $CHROOT_ROOTFS_DIR/sys " /proc/mounts || mount -t sysfs sysfs "$CHROOT_ROOTFS_DIR/sys"
        grep -q " $CHROOT_ROOTFS_DIR/dev " /proc/mounts || mount -o bind /dev "$CHROOT_ROOTFS_DIR/dev"
        grep -q " $CHROOT_ROOTFS_DIR/dev/pts " /proc/mounts || mount -o bind /dev/pts "$CHROOT_ROOTFS_DIR/dev/pts" 2>/dev/null || mount -t devpts devpts "$CHROOT_ROOTFS_DIR/dev/pts" 2>/dev/null || true
        grep -q " $CHROOT_ROOTFS_DIR/dev/shm " /proc/mounts || mount -t tmpfs tmpfs "$CHROOT_ROOTFS_DIR/dev/shm" 2>/dev/null || true
    """.trimIndent()

    private fun buildRootChrootSetupScript(ubuntuTarPath: String, ndkTarPath: String): String {
        val guestEscaped = buildGuestUbuntuInstallBash().replace("'", "'\"'\"'")
        return """
            set -eu
            echo "[STAGE 3A] Preparando rootfs Ubuntu 24.04 ARM64 em $CHROOT_ROOTFS_DIR..."
            mkdir -p "$CHROOT_BASE" "$CHROOT_ROOTFS_DIR"
            if [ ! -x "$CHROOT_ROOTFS_DIR/bin/bash" ]; then
              /system/bin/tar -xzf "$ubuntuTarPath" -C "$CHROOT_ROOTFS_DIR" || tar -xzf "$ubuntuTarPath" -C "$CHROOT_ROOTFS_DIR"
              echo "[OK] Ubuntu 24.04 ARM64 extraído!"
            else
              echo "[OK] Rootfs Ubuntu 24.04 já extraído, reaproveitando..."
            fi

            rm -f "$CHROOT_ROOTFS_DIR/etc/resolv.conf"
            printf "nameserver 1.1.1.1\nnameserver 8.8.8.8\n" > "$CHROOT_ROOTFS_DIR/etc/resolv.conf"
            mkdir -p "$CHROOT_ROOTFS_DIR/etc/apt/apt.conf.d" "$CHROOT_ROOTFS_DIR/etc/dpkg/dpkg.cfg.d"
            echo 'APT::Sandbox::User "root";' > "$CHROOT_ROOTFS_DIR/etc/apt/apt.conf.d/99klee-android-nosandbox"
            echo 'force-unsafe-io' > "$CHROOT_ROOTFS_DIR/etc/dpkg/dpkg.cfg.d/99klee-android-nosandbox"
            grep -q ':3003:' "$CHROOT_ROOTFS_DIR/etc/group" || echo "aid_inet:x:3003:root,_apt" >> "$CHROOT_ROOTFS_DIR/etc/group"

            ${chrootMountPrelude()}
            cp -f "$ndkTarPath" "$CHROOT_ROOTFS_DIR/tmp/ndk.tar.xz"

            unset LD_PRELOAD LD_LIBRARY_PATH
            chroot "$CHROOT_ROOTFS_DIR" /usr/bin/env -i \
              HOME=/root USER=root DEBIAN_FRONTEND=noninteractive \
              PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
              /bin/bash -c '$guestEscaped'
        """.trimIndent()
    }

    private fun buildSandboxPreamble(): String = """
        export HOME="${workDir.absolutePath}"
        export WORKDIR="${workDir.absolutePath}"
        export TMPDIR="${context.cacheDir.absolutePath}"
        cd "${workDir.absolutePath}"
    """.trimIndent()

    // =========================================================================
    // Pure-Kotlin Streaming USTAR/PAX/GNU .tar.gz Extractor (Zero Root Needed)
    // =========================================================================

    private fun extractTarGzPureKotlin(
        tarGzFile: File,
        destDir: File,
        onCount: (Int) -> Unit
    ): Int {
        val destCanon = destDir.canonicalPath
        val header = ByteArray(512)
        val copyBuf = ByteArray(32 * 1024)
        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        val deferredHardlinks = mutableListOf<Triple<File, File, Int>>()
        var count = 0

        BufferedInputStream(GZIPInputStream(BufferedInputStream(FileInputStream(tarGzFile), 64 * 1024)), 64 * 1024).use { input ->
            while (true) {
                if (!readExact(input, header, 512)) break
                if (header.all { it == 0.toByte() }) break

                val typeFlag = header[156].toInt().toChar()
                val rawName = parseTarString(header, 0, 100)
                val prefix = parseTarString(header, 345, 155)
                val baseName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                val rawLink = parseTarString(header, 157, 100)
                val mode = parseTarOctal(header, 100, 8).toInt()
                val size = parseTarOctal(header, 124, 12)
                val pad = ((512L - (size % 512L)) % 512L)

                when (typeFlag) {
                    'L' -> {
                        val data = ByteArray(size.toInt())
                        readExact(input, data, data.size)
                        skipExact(input, pad)
                        pendingLongName = String(data, Charsets.UTF_8).trimEnd('\u0000', '\n')
                        continue
                    }
                    'K' -> {
                        val data = ByteArray(size.toInt())
                        readExact(input, data, data.size)
                        skipExact(input, pad)
                        pendingLongLink = String(data, Charsets.UTF_8).trimEnd('\u0000', '\n')
                        continue
                    }
                    'x', 'g' -> {
                        val data = ByteArray(size.toInt())
                        readExact(input, data, data.size)
                        skipExact(input, pad)
                        if (typeFlag == 'x') {
                            val pax = parsePaxHeaders(String(data, Charsets.UTF_8))
                            pax["path"]?.let { pendingLongName = it }
                            pax["linkpath"]?.let { pendingLongLink = it }
                        }
                        continue
                    }
                }

                val entryName = (pendingLongName ?: baseName).removePrefix("./").trimStart('/')
                val linkTarget = pendingLongLink ?: rawLink
                pendingLongName = null
                pendingLongLink = null

                if (entryName.isEmpty() || entryName == "." || entryName.split('/').any { it == ".." }) {
                    skipExact(input, size + pad)
                    continue
                }

                val outFile = File(destDir, entryName)
                val parent = outFile.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()

                when (typeFlag) {
                    '5' -> { // Directory
                        outFile.mkdirs()
                        runCatching { Os.chmod(outFile.absolutePath, (mode and 0x1FF) or 0x1C0) }
                        skipExact(input, size + pad)
                    }
                    '2' -> { // Symlink
                        if (outFile.exists() || isSymlink(outFile)) outFile.delete()
                        runCatching { Os.symlink(linkTarget, outFile.absolutePath) }
                        skipExact(input, size + pad)
                    }
                    '1' -> { // Hardlink -> copy target (safe on all Android filesystems without root)
                        val cleanTarget = linkTarget.removePrefix("./").trimStart('/')
                        val targetFile = File(destDir, cleanTarget)
                        if (targetFile.isFile) {
                            if (outFile.exists() || isSymlink(outFile)) outFile.delete()
                            targetFile.copyTo(outFile, overwrite = true)
                            runCatching { Os.chmod(outFile.absolutePath, (mode and 0x1FF) or 0x180) }
                        } else {
                            deferredHardlinks.add(Triple(targetFile, outFile, mode))
                        }
                        skipExact(input, size + pad)
                    }
                    '0', '\u0000' -> { // Regular file
                        if (outFile.exists() || isSymlink(outFile)) outFile.delete()
                        FileOutputStream(outFile).use { fos ->
                            var rem = size
                            while (rem > 0) {
                                val toRead = minOf(rem, copyBuf.size.toLong()).toInt()
                                val n = input.read(copyBuf, 0, toRead)
                                if (n <= 0) break
                                fos.write(copyBuf, 0, n)
                                rem -= n
                            }
                        }
                        skipExact(input, pad)
                        if (outFile.canonicalPath.startsWith(destCanon)) {
                            runCatching { Os.chmod(outFile.absolutePath, (mode and 0x1FF) or 0x180) }
                        }
                    }
                    else -> {
                        skipExact(input, size + pad)
                    }
                }

                count++
                onCount(count)
            }
        }

        // Resolve any deferred hardlinks
        for ((target, dst, mode) in deferredHardlinks) {
            if (target.isFile) {
                dst.parentFile?.mkdirs()
                if (dst.exists() || isSymlink(dst)) dst.delete()
                target.copyTo(dst, overwrite = true)
                runCatching { Os.chmod(dst.absolutePath, (mode and 0x1FF) or 0x180) }
            }
        }
        return count
    }

    private fun readExact(input: BufferedInputStream, buf: ByteArray, len: Int): Boolean {
        var off = 0
        while (off < len) {
            val n = input.read(buf, off, len - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun skipExact(input: BufferedInputStream, total: Long) {
        var rem = total
        val discard = ByteArray(8192)
        while (rem > 0) {
            val n = input.read(discard, 0, minOf(rem, discard.size.toLong()).toInt())
            if (n <= 0) break
            rem -= n
        }
    }

    private fun parseTarString(buf: ByteArray, off: Int, maxLen: Int): String {
        var end = off
        val limit = off + maxLen
        while (end < limit && buf[end] != 0.toByte()) end++
        return String(buf, off, end - off, Charsets.UTF_8)
    }

    private fun parseTarOctal(buf: ByteArray, off: Int, len: Int): Long {
        val raw = parseTarString(buf, off, len).trim()
        if (raw.isEmpty()) return 0L
        return runCatching { raw.toLong(8) }.getOrDefault(0L)
    }

    private fun parsePaxHeaders(text: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        text.lineSequence().forEach { line ->
            val sp = line.indexOf(' ')
            if (sp > 0) {
                val kv = line.substring(sp + 1)
                val eq = kv.indexOf('=')
                if (eq > 0) {
                    map[kv.substring(0, eq)] = kv.substring(eq + 1)
                }
            }
        }
        return map
    }

    private fun isSymlink(file: File): Boolean {
        return runCatching { Os.lstat(file.absolutePath); true }.getOrDefault(false)
    }

    // =========================================================================
    // Downloader & Streaming Process Runners
    // =========================================================================

    private fun resolveLatestUbuntu2404Arm64Url(): String {
        return runCatching {
            val conn = (URL(UBUNTU_SUMS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "KLEE-Driver-Injector/1.7.0")
            }
            try {
                if (conn.responseCode in 200..299) {
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    val fileName = text.lineSequence()
                        .mapNotNull { Regex("""ubuntu-base-24\.04(?:\.\d+)?-base-arm64\.tar\.gz""").find(it)?.value }
                        .lastOrNull()
                    if (!fileName.isNullOrBlank()) {
                        return@runCatching "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/$fileName"
                    }
                }
                UBUNTU_FALLBACK_URL
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(UBUNTU_FALLBACK_URL)
    }

    private fun downloadFileWithProgress(urlStr: String, dest: File, pctStart: Int, pctEnd: Int) {
        var currentUrl = urlStr
        var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "KLEE-Driver-Injector/1.7.0")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location") ?: error("Redirecionamento inválido em $currentUrl")
                conn.disconnect()
                currentUrl = loc
                if (++redirects > 8) error("Muitos redirecionamentos ao baixar ${dest.name}")
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                error("Download falhou (HTTP $code) para ${dest.name}")
            }
            break
        }

        val total = conn.contentLengthLong
        val tmpFile = File(dest.parentFile, "${dest.name}.part")
        try {
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    var done = 0L
                    var lastReportPct = -10
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val localPct = ((done * 100L) / total).toInt().coerceIn(0, 100)
                            val mappedPct = pctStart + ((pctEnd - pctStart) * localPct) / 100
                            if (localPct - lastReportPct >= 10 || localPct == 100) {
                                lastReportPct = localPct
                                _state.value = _state.value.copy(setupProgressPercent = mappedPct)
                                appendLine("  ↓ ${dest.name}: $localPct% (${done / (1024 * 1024)} / ${total / (1024 * 1024)} MB)", TerminalLineKind.NORMAL)
                            }
                        }
                    }
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmpFile.renameTo(dest)) {
                tmpFile.copyTo(dest, overwrite = true)
                tmpFile.delete()
            }
        } finally {
            conn.disconnect()
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private fun executeStreamingProcessBuilder(pb: ProcessBuilder, onLine: ((String) -> Unit)? = null): Int {
        val proc = pb.start()
        activeProcess = proc
        return try {
            BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                var line: String?
                while (true) {
                    line = reader.readLine() ?: break
                    appendLine(line, classifyLine(line))
                    onLine?.invoke(line)
                }
            }
            proc.waitFor()
        } finally {
            activeProcess = null
        }
    }

    private fun launchProcessBuilder(
        pb: ProcessBuilder,
        label: String,
        onComplete: ((Int, File?) -> Unit)? = null
    ) {
        PanvkBuildKeepAliveService.start(context, label)
        _state.value = _state.value.copy(
            running = true,
            activeLabel = label,
            setupProgressPercent = null,
            lastExitCode = null,
            detectedZipPath = null
        )

        activeJob = scope.launch(Dispatchers.IO) {
            var detectedZip: File? = null
            var exitCode = -1
            try {
                val proc = pb.start()
                activeProcess = proc

                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (isActive) {
                        line = reader.readLine() ?: break
                        appendLine(line, classifyLine(line))
                        extractZipPathFromLine(line)?.let { f ->
                            if (f.isFile) {
                                detectedZip = f
                                _state.value = _state.value.copy(detectedZipPath = f.absolutePath)
                            }
                        }
                    }
                }
                exitCode = proc.waitFor()
            } catch (t: Throwable) {
                if (isActive) {
                    appendLine("[ERR] ${t.message ?: t.javaClass.simpleName}", TerminalLineKind.ERROR)
                }
            } finally {
                activeProcess = null
                PanvkBuildKeepAliveService.stop(context)
                if (detectedZip == null) {
                    detectedZip = findLatestBuiltZip()
                }
                val statusKind = if (exitCode == 0) TerminalLineKind.SUCCESS else TerminalLineKind.ERROR
                appendLine("[Finalizado · exit=$exitCode · ${timeFmt.format(Date())}]", statusKind)
                _state.value = _state.value.copy(
                    running = false,
                    activeLabel = "",
                    lastExitCode = exitCode,
                    detectedZipPath = detectedZip?.absolutePath ?: _state.value.detectedZipPath
                )
                onComplete?.invoke(exitCode, detectedZip)
            }
        }
    }

    private fun runQuickRootCheck(cmd: String): String {
        return runCatching {
            val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out
        }.getOrDefault("")
    }

    private fun appendLine(text: String, kind: TerminalLineKind) {
        synchronized(fullLogLock) {
            if (fullLogHistory.size >= 15_000) fullLogHistory.removeFirst()
            fullLogHistory.addLast(text)
        }
        val next = TerminalLine(lineSeq++, text, kind)
        val updated = (_state.value.lines + next).takeLast(1400)
        _state.value = _state.value.copy(lines = updated)
    }

    private fun classifyLine(line: String): TerminalLineKind {
        val l = line.lowercase(Locale.US)
        return when {
            l.startsWith("[ok]") || l.contains("pronto em:") || l.contains("validado!") -> TerminalLineKind.SUCCESS
            l.startsWith("[err]") || l.startsWith("[falta]") || l.contains("error:") || l.contains("build-fail") || l.contains("fatal:") -> TerminalLineKind.ERROR
            l.startsWith("[warn]") || l.contains("warning:") -> TerminalLineKind.WARNING
            l.startsWith("===") || l.startsWith("[panvk forge]") || l.startsWith("[stage") || l.startsWith("[engine]") -> TerminalLineKind.HEADER
            else -> TerminalLineKind.NORMAL
        }
    }

    private fun extractZipPathFromLine(line: String): File? {
        val marker = "pronto em:"
        val idx = line.indexOf(marker, ignoreCase = true)
        if (idx >= 0) {
            val candidate = line.substring(idx + marker.length).trim().trim('"', '\'')
            if (candidate.endsWith(".zip")) {
                val direct = File(candidate)
                if (direct.isFile) return direct
                // Inside PRoot, /root/out/<name>.zip maps directly to outDir/<name>.zip
                val mapped = File(outDir, candidate.substringAfterLast('/'))
                if (mapped.isFile) return mapped
            }
        }
        return null
    }

    private fun findLatestBuiltZip(): File? {
        return outDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".zip") }
            ?.maxByOrNull { it.lastModified() }
    }
}
