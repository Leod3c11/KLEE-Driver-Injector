package dev.klee.driverinjector

import android.content.Context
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
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
 * 2-Step Automated Workflow:
 *   Step 1: runAutoSetupEnvironment() -> Downloads Ubuntu 24.04 ARM64 Base (~30 MB)
 *           + Android NDK r30 ARM64 Linux (~160 MB), extracts chroot in /data/local/tmp/klee_panvk_env,
 *           configures Android AID_INET networking, installs LLVM 18 + Meson + Ninja + glslang + Mesa deps,
 *           and installs NDK r30 in /opt/android-ndk.
 *   Step 2: runPanvkBuildRecipe() -> Runs the full Mesa PanVK build script inside the Ubuntu ARM64
 *           environment, streams output live, exports .adpkg.zip to app sandbox, and auto-imports it!
 */
class PanvkEmbeddedTerminal(
    private val context: Context,
    private val scope: CoroutineScope
) {
    companion object {
        private const val CHROOT_BASE = "/data/local/tmp/klee_panvk_env"
        private const val ROOTFS_DIR = "$CHROOT_BASE/ubuntu-arm64"
        private const val ENV_STAMP_PATH = "$ROOTFS_DIR/opt/klee_panvk_env_ready"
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
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var lineSeq = 1L
    private var activeProcess: Process? = null
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(
        EmbeddedTerminalState(
            lines = listOf(
                TerminalLine(lineSeq++, "╔══════════════════════════════════════════════════╗", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "║  KLEE PanVK Forge · Terminal ARM64 Automático    ║", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "╚══════════════════════════════════════════════════╝", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "Passo 1: Toque em 'Preparar Ambiente Automático' (Ubuntu 24.04 + LLVM + NDK r30).", TerminalLineKind.NORMAL),
                TerminalLine(lineSeq++, "Passo 2: Toque em 'Começar a Compilar PanVK' e aguarde a importação automática!", TerminalLineKind.NORMAL)
            ),
            workDirPath = workDir.absolutePath
        )
    )
    val state = _state.asStateFlow()

    fun syncEnvironmentHints(hasRoot: Boolean) {
        scope.launch(Dispatchers.IO) {
            val termuxPresent = File("/data/data/com.termux/files/usr/bin").exists()
            var chrootReady = false
            var ndkReady = false
            if (hasRoot) {
                val probe = runQuickRootCheck(
                    "[ -f '$ENV_STAMP_PATH' ] && echo ENV_OK; ls -d '$ROOTFS_DIR'/opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin >/dev/null 2>&1 && echo NDK_OK"
                )
                chrootReady = probe.contains("ENV_OK")
                ndkReady = probe.contains("NDK_OK")
            }
            val cur = _state.value
            _state.value = cur.copy(
                useRootShell = if (cur.lines.size <= 6) hasRoot else cur.useRootShell,
                envReady = chrootReady,
                ndkArm64Detected = ndkReady,
                termuxToolchainDetected = termuxPresent
            )
        }
    }

    fun setUseRootShell(useRoot: Boolean) {
        _state.value = _state.value.copy(useRootShell = useRoot)
        appendLine(
            "[Terminal] Backend: ${if (useRoot) "Ubuntu 24.04 ARM64 / Root (su)" else "Sandbox App (/system/bin/sh)"}",
            TerminalLineKind.HEADER
        )
    }

    fun clear() {
        _state.value = _state.value.copy(
            lines = listOf(
                TerminalLine(lineSeq++, "[Terminal limpo · ${timeFmt.format(Date())}]", TerminalLineKind.HEADER)
            ),
            lastExitCode = null
        )
    }

    fun exportText(): String = _state.value.lines.joinToString("\n") { it.text }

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
        if (_state.value.useRootShell) {
            scope.launch(Dispatchers.IO) {
                runQuickRootCheck("pkill -9 -f 'build_panvk|ninja|meson|clang|apt-get|tar' 2>/dev/null || true")
            }
        }
        _state.value = _state.value.copy(running = false, activeLabel = "", setupProgressPercent = null, lastExitCode = 130)
    }

    // =========================================================================
    // STEP 1: 1-TAP AUTOMATIC ENVIRONMENT SETUP (Ubuntu 24.04 ARM64 + NDK r30)
    // =========================================================================

    fun runAutoSetupEnvironment(hasRoot: Boolean) {
        if (_state.value.running) {
            appendLine("[Aviso] Já existe uma tarefa em execução. Toque em 'Parar' primeiro.", TerminalLineKind.WARNING)
            return
        }
        if (!hasRoot) {
            appendLine("[ERR] A compilação local completa (Ubuntu 24.04 ARM64 + LLVM 18 + NDK r30) requer Root (KernelSU/Magisk) para montar o chroot.", TerminalLineKind.ERROR)
            appendLine("[Dica] Sem Root, use a aba 'Compilar Nuvem' (GitHub Actions) ou 'Builds Prontas'!", TerminalLineKind.WARNING)
            return
        }

        _state.value = _state.value.copy(
            running = true,
            useRootShell = true,
            activeLabel = "Preparando Ambiente PanVK (Passo 1/4)",
            setupProgressPercent = 2,
            lastExitCode = null
        )

        activeJob = scope.launch(Dispatchers.IO) {
            var exitCode = -1
            try {
                appendLine("====================================================", TerminalLineKind.HEADER)
                appendLine("[PanVK Forge] INICIANDO SETUP AUTOMÁTICO DO AMBIENTE", TerminalLineKind.HEADER)
                appendLine("====================================================", TerminalLineKind.HEADER)

                // 1. Download Ubuntu 24.04 LTS ARM64 Base Rootfs (~30 MB) via Kotlin HTTP (no curl needed!)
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

                // 2. Download Android NDK r30 ARM64 Linux GNU (~160 MB) via Kotlin HTTP
                val ndkTar = File(dlDir, "android-ndk-r30-aarch64-linux-gnu.tar.xz")
                if (!ndkTar.isFile || ndkTar.length() < 100_000_000L) {
                    _state.value = _state.value.copy(activeLabel = "Baixando Android NDK r30 ARM64 (~160 MB)...", setupProgressPercent = 24)
                    appendLine("[2/4] Baixando Android NDK r30 ARM64 Linux (~160 MB)...", TerminalLineKind.COMMAND)
                    downloadFileWithProgress(NDK_URL_ARM64_GNU, ndkTar, 24, 58)
                    appendLine("[OK] Android NDK r30 ARM64 baixado (${ndkTar.length() / (1024 * 1024)} MB)", TerminalLineKind.SUCCESS)
                } else {
                    appendLine("[2/4] Android NDK r30 ARM64 já em cache (${ndkTar.length() / (1024 * 1024)} MB) ✓", TerminalLineKind.SUCCESS)
                }

                if (!isActive) return@launch

                // 3. Extract Ubuntu rootfs + configure networking + apt-get install LLVM 18/Meson/Ninja + extract NDK
                _state.value = _state.value.copy(activeLabel = "Instalando LLVM 18, Meson, Ninja e NDK r30...", setupProgressPercent = 60)
                appendLine("[3/4] Montando Ubuntu 24.04 ARM64 e instalando compiladores (pode levar 2–5 min)...", TerminalLineKind.COMMAND)

                val setupScript = buildUbuntuSetupScript(ubuntuTar.absolutePath, ndkTar.absolutePath)
                exitCode = executeStreamingRootScript(setupScript) { line ->
                    when {
                        line.contains("[STAGE 3A]") -> _state.value = _state.value.copy(setupProgressPercent = 65, activeLabel = "Extraindo Ubuntu 24.04 ARM64...")
                        line.contains("[STAGE 3B]") -> _state.value = _state.value.copy(setupProgressPercent = 72, activeLabel = "Instalando Clang, LLVM 18, Meson e Ninja...")
                        line.contains("[STAGE 3C]") -> _state.value = _state.value.copy(setupProgressPercent = 88, activeLabel = "Extraindo Android NDK r30 ARM64...")
                        line.contains("[STAGE 4]") -> _state.value = _state.value.copy(setupProgressPercent = 96, activeLabel = "Validando ambiente de compilação...")
                    }
                }

                if (exitCode == 0) {
                    appendLine("====================================================", TerminalLineKind.SUCCESS)
                    appendLine("[OK] AMBIENTE 100% PRONTO! Agora toque em '2. Começar a Compilar PanVK'!", TerminalLineKind.SUCCESS)
                    appendLine("====================================================", TerminalLineKind.SUCCESS)
                    // Clean large downloaded tarballs after successful extraction to save storage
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
                val probe = runQuickRootCheck(
                    "[ -f '$ENV_STAMP_PATH' ] && echo ENV_OK; ls -d '$ROOTFS_DIR'/opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin >/dev/null 2>&1 && echo NDK_OK"
                )
                _state.value = _state.value.copy(
                    running = false,
                    activeLabel = "",
                    setupProgressPercent = null,
                    lastExitCode = exitCode,
                    envReady = probe.contains("ENV_OK"),
                    ndkArm64Detected = probe.contains("NDK_OK")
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

        val safeName = recipe.buildName.ifBlank { "PanVK_Custom" }.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val scriptFile = File(workDir, "build_panvk_${safeName}.sh")
        val scriptText = PanvkForgeEngine.generateLocalBuildScript(recipe)
        scriptFile.writeText(scriptText)
        scriptFile.setReadable(true, false)
        scriptFile.setExecutable(true, false)

        if (!_state.value.envReady && _state.value.useRootShell) {
            appendLine("[Aviso] Ambiente Ubuntu ARM64 ainda não preparado. Toque primeiro em '1. Baixar e Preparar Ambiente Automático'!", TerminalLineKind.WARNING)
            return
        }

        appendLine("====================================================", TerminalLineKind.HEADER)
        appendLine("$ [Compilando PanVK: ${recipe.buildName} (${recipe.sourcePreset} · ${recipe.archProfile})]", TerminalLineKind.COMMAND)
        appendLine("====================================================", TerminalLineKind.HEADER)

        val appUid = android.os.Process.myUid()
        val fullCmd = if (_state.value.envReady && _state.value.useRootShell) {
            """
            set -e
            ${chrootMountPrelude()}
            mkdir -p "$ROOTFS_DIR/root/out" "${outDir.absolutePath}"
            cp -f "${scriptFile.absolutePath}" "$ROOTFS_DIR/root/build_panvk.sh"
            chmod +x "$ROOTFS_DIR/root/build_panvk.sh"
            rm -f "$ROOTFS_DIR/root/out/"*.zip 2>/dev/null || true
            unset LD_PRELOAD LD_LIBRARY_PATH
            chroot "$ROOTFS_DIR" /usr/bin/env -i \
              HOME=/root \
              USER=root \
              TERM=xterm-256color \
              PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
              ANDROID_NDK_HOME=/opt/android-ndk \
              ANDROID_NDK_ROOT=/opt/android-ndk \
              WORKDIR=/root/panvk_work_${safeName} \
              OUT_DIR=/root/out \
              /bin/bash /root/build_panvk.sh
            BUILT_ZIP=$(ls -t "$ROOTFS_DIR/root/out/"*.zip 2>/dev/null | head -n 1 || true)
            if [ -n "${'$'}BUILT_ZIP" ] && [ -f "${'$'}BUILT_ZIP" ]; then
              DEST="${outDir.absolutePath}/$(basename "${'$'}BUILT_ZIP")"
              cp -f "${'$'}BUILT_ZIP" "${'$'}DEST"
              chown $appUid:$appUid "${'$'}DEST" 2>/dev/null || true
              chmod 644 "${'$'}DEST"
              echo "[OK] Driver PanVK pronto em: ${'$'}DEST"
            fi
            """.trimIndent()
        } else {
            buildSandboxPreamble() + "\n" + """
            export WORKDIR="${workDir.absolutePath}/build_${safeName}"
            export OUT_DIR="${outDir.absolutePath}"
            mkdir -p "${'$'}WORKDIR" "${'$'}OUT_DIR"
            if command -v bash >/dev/null 2>&1; then
              bash "${scriptFile.absolutePath}"
            else
              sh "${scriptFile.absolutePath}"
            fi
            """.trimIndent()
        }

        launchShellCommand(fullCmd, "Compilando ${recipe.buildName}") { exitCode, detectedZip ->
            if (exitCode == 0 && detectedZip != null && detectedZip.isFile) {
                onZipReady(detectedZip)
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

        val wrapped = if (_state.value.envReady && _state.value.useRootShell) {
            val escaped = trimmed.replace("'", "'\"'\"'")
            """
            ${chrootMountPrelude()}
            unset LD_PRELOAD LD_LIBRARY_PATH
            chroot "$ROOTFS_DIR" /usr/bin/env -i \
              HOME=/root USER=root TERM=xterm-256color \
              PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
              ANDROID_NDK_HOME=/opt/android-ndk ANDROID_NDK_ROOT=/opt/android-ndk \
              /bin/bash -c '$escaped'
            """.trimIndent()
        } else {
            buildSandboxPreamble() + "\n" + trimmed
        }
        launchShellCommand(wrapped, label)
    }

    fun runEnvironmentAudit() {
        if (_state.value.running) {
            appendLine("[Aviso] Aguarde ou pare o comando atual primeiro.", TerminalLineKind.WARNING)
            return
        }
        appendLine("$ [Verificar Ambiente PanVK]", TerminalLineKind.COMMAND)
        val cmd = if (_state.value.envReady && _state.value.useRootShell) {
            """
            ${chrootMountPrelude()}
            unset LD_PRELOAD LD_LIBRARY_PATH
            chroot "$ROOTFS_DIR" /usr/bin/env -i \
              HOME=/root USER=root \
              PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
              ANDROID_NDK_HOME=/opt/android-ndk \
              /bin/bash -c '
                echo "=== Ubuntu ARM64 Chroot (KLEE PanVK Forge) ==="
                uname -a
                df -h / | tail -n 1
                for t in git curl clang clang++ meson ninja python3 glslangValidator bison flex zip pkg-config; do
                  p=$(command -v "${'$'}t" 2>/dev/null || true)
                  if [ -n "${'$'}p" ]; then echo "[OK] ${'$'}t -> ${'$'}p"; else echo "[FALTA] ${'$'}t"; fi
                done
                NDK_BIN=$(ls -d /opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin 2>/dev/null | head -n1)
                if [ -n "${'$'}NDK_BIN" ]; then
                  echo "[OK] NDK ARM64 -> ${'$'}NDK_BIN"
                  "${'$'}NDK_BIN/aarch64-linux-android31-clang" --version | head -n 1
                else
                  echo "[FALTA] NDK ARM64 em /opt/android-ndk"
                fi
              '
            """.trimIndent()
        } else {
            buildSandboxPreamble() + "\n" + """
            echo "=== Host Android ==="
            echo "Arch: $(uname -m) · Kernel: $(uname -r)"
            echo "UID: $(id)"
            echo "Espaço livre: $(df -h "${workDir.absolutePath}" 2>/dev/null | tail -n 1)"
            if [ -e /dev/mali0 ]; then echo "[OK] /dev/mali0 presente"; else echo "[WARN] /dev/mali0 ausente"; fi
            echo "[FALTA] Ambiente Ubuntu 24.04 ARM64 ainda não instalado."
            echo "Toque no botão '1. Baixar e Preparar Ambiente Automático' acima!"
            """.trimIndent()
        }
        launchShellCommand(cmd, "Verificar Ambiente")
    }

    // =========================================================================
    // Internal Helpers: Ubuntu Chroot Setup, Streaming Runner & Downloader
    // =========================================================================

    private fun chrootMountPrelude(): String = """
        mkdir -p "$ROOTFS_DIR/proc" "$ROOTFS_DIR/sys" "$ROOTFS_DIR/dev" "$ROOTFS_DIR/dev/pts" "$ROOTFS_DIR/dev/shm" "$ROOTFS_DIR/tmp" "$ROOTFS_DIR/root"
        chmod 1777 "$ROOTFS_DIR/tmp" "$ROOTFS_DIR/dev/shm" 2>/dev/null || true
        grep -q " $ROOTFS_DIR/proc " /proc/mounts || mount -t proc proc "$ROOTFS_DIR/proc"
        grep -q " $ROOTFS_DIR/sys " /proc/mounts || mount -t sysfs sysfs "$ROOTFS_DIR/sys"
        grep -q " $ROOTFS_DIR/dev " /proc/mounts || mount -o bind /dev "$ROOTFS_DIR/dev"
        grep -q " $ROOTFS_DIR/dev/pts " /proc/mounts || mount -o bind /dev/pts "$ROOTFS_DIR/dev/pts" 2>/dev/null || mount -t devpts devpts "$ROOTFS_DIR/dev/pts" 2>/dev/null || true
        grep -q " $ROOTFS_DIR/dev/shm " /proc/mounts || mount -t tmpfs tmpfs "$ROOTFS_DIR/dev/shm" 2>/dev/null || true
    """.trimIndent()

    private fun buildUbuntuSetupScript(ubuntuTarPath: String, ndkTarPath: String): String = """
        set -eu
        echo "[STAGE 3A] Preparando rootfs Ubuntu 24.04 ARM64 em $ROOTFS_DIR..."
        mkdir -p "$CHROOT_BASE" "$ROOTFS_DIR"
        if [ ! -x "$ROOTFS_DIR/bin/bash" ]; then
          /system/bin/tar -xzf "$ubuntuTarPath" -C "$ROOTFS_DIR" || tar -xzf "$ubuntuTarPath" -C "$ROOTFS_DIR"
          echo "[OK] Ubuntu 24.04 ARM64 extraído!"
        else
          echo "[OK] Rootfs Ubuntu 24.04 já extraído, reaproveitando..."
        fi

        # Fix DNS + Android paranoid network (AID_INET=3003) + disable _apt sandbox user
        rm -f "$ROOTFS_DIR/etc/resolv.conf"
        printf "nameserver 1.1.1.1\nnameserver 8.8.8.8\n" > "$ROOTFS_DIR/etc/resolv.conf"
        mkdir -p "$ROOTFS_DIR/etc/apt/apt.conf.d"
        echo 'APT::Sandbox::User "root";' > "$ROOTFS_DIR/etc/apt/apt.conf.d/99klee-android-nosandbox"
        grep -q ':3003:' "$ROOTFS_DIR/etc/group" || echo "aid_inet:x:3003:root,_apt" >> "$ROOTFS_DIR/etc/group"

        ${chrootMountPrelude()}

        cp -f "$ndkTarPath" "$ROOTFS_DIR/tmp/ndk.tar.xz"

        echo "[STAGE 3B] Atualizando apt e instalando Clang, LLVM 18, Meson, Ninja, Glslang e deps do Mesa..."
        unset LD_PRELOAD LD_LIBRARY_PATH
        chroot "$ROOTFS_DIR" /usr/bin/env -i \
          HOME=/root USER=root DEBIAN_FRONTEND=noninteractive \
          PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
          /bin/bash -c '
            set -euo pipefail
            apt-get update
            apt-get install -y --no-install-recommends \
              ca-certificates build-essential git curl wget unzip zip xz-utils pkg-config \
              meson ninja-build python3 python3-mako python3-yaml python3-packaging \
              bison flex glslang-tools spirv-tools \
              clang llvm-dev libclang-dev libclc-18-dev libllvmspirvlib-18-dev \
              libelf-dev zlib1g-dev libexpat1-dev
            apt-get clean

            echo "[STAGE 3C] Extraindo Android NDK r30 ARM64 em /opt/android-ndk..."
            rm -rf /opt/android-ndk
            mkdir -p /opt/android-ndk
            tar -xJf /tmp/ndk.tar.xz -C /opt/android-ndk --strip-components=1
            rm -f /tmp/ndk.tar.xz

            echo "[STAGE 4] Validando toolchain completo..."
            meson --version
            ninja --version
            clang --version | head -n 1
            NDK_BIN=$(ls -d /opt/android-ndk/toolchains/llvm/prebuilt/linux-*/bin | head -n 1)
            "${'$'}NDK_BIN/aarch64-linux-android31-clang" --version | head -n 1
            date -u > /opt/klee_panvk_env_ready
            echo "[OK] Toolchain Ubuntu 24.04 + LLVM 18 + NDK r30 ARM64 validado!"
          '
    """.trimIndent()

    private fun buildSandboxPreamble(): String = """
        export HOME="${workDir.absolutePath}"
        export WORKDIR="${workDir.absolutePath}"
        export TMPDIR="${context.cacheDir.absolutePath}"
        TERMUX_USR="/data/data/com.termux/files/usr"
        if [ -d "${'$'}TERMUX_USR/bin" ]; then
          export PREFIX="${'$'}TERMUX_USR"
          export PATH="${'$'}TERMUX_USR/bin:${'$'}TERMUX_USR/bin/applets:${'$'}HOME/.local/bin:${'$'}PATH"
          export LD_LIBRARY_PATH="${'$'}TERMUX_USR/lib:${'$'}{LD_LIBRARY_PATH:-}"
        fi
        cd "${workDir.absolutePath}"
    """.trimIndent()

    private fun resolveLatestUbuntu2404Arm64Url(): String {
        return runCatching {
            val conn = (URL(UBUNTU_SUMS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "KLEE-Driver-Injector/1.6.2")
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
                setRequestProperty("User-Agent", "KLEE-Driver-Injector/1.6.2")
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

    private fun executeStreamingRootScript(script: String, onLine: ((String) -> Unit)? = null): Int {
        val pb = ProcessBuilder(listOf("su", "-c", script))
            .directory(workDir)
            .redirectErrorStream(true)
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

    private fun launchShellCommand(
        fullScript: String,
        label: String,
        onComplete: ((Int, File?) -> Unit)? = null
    ) {
        val useRoot = _state.value.useRootShell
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
                val cmdList = if (useRoot) listOf("su", "-c", fullScript) else listOf("/system/bin/sh", "-c", fullScript)
                val pb = ProcessBuilder(cmdList)
                    .directory(workDir)
                    .redirectErrorStream(true)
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
            l.startsWith("===") || l.startsWith("[panvk forge]") || l.startsWith("[stage") -> TerminalLineKind.HEADER
            else -> TerminalLineKind.NORMAL
        }
    }

    private fun extractZipPathFromLine(line: String): File? {
        val marker = "pronto em:"
        val idx = line.indexOf(marker, ignoreCase = true)
        if (idx >= 0) {
            val candidate = line.substring(idx + marker.length).trim().trim('"', '\'')
            if (candidate.endsWith(".zip")) {
                val f = File(candidate)
                if (f.isFile) return f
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
