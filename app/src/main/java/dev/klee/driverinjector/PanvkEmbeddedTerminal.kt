package dev.klee.driverinjector

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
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
    val useRootShell: Boolean = false,
    val workDirPath: String = "",
    val lastExitCode: Int? = null,
    val detectedZipPath: String? = null,
    val termuxToolchainDetected: Boolean = false,
    val ndkArm64Detected: Boolean = false,
    val commandHistory: List<String> = emptyList()
)

/**
 * Real interactive embedded terminal engine for PanVK Forge.
 * Streams stdout/stderr live line-by-line, supports cancellation (Ctrl+C),
 * auto-wires Termux ARM64 toolchain + native ARM64 NDK when available,
 * and auto-detects compiled .adpkg.zip outputs for 1-tap import.
 */
class PanvkEmbeddedTerminal(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val workDir: File = File(context.filesDir, "panvk_forge").apply { mkdirs() }
    private val ndkDir: File = File(workDir, "ndk")
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var lineSeq = 1L
    private var activeProcess: Process? = null
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(
        EmbeddedTerminalState(
            lines = listOf(
                TerminalLine(lineSeq++, "╔══════════════════════════════════════════════╗", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "║  KLEE PanVK Forge · Terminal Integrado ARM64 ║", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "╚══════════════════════════════════════════════╝", TerminalLineKind.HEADER),
                TerminalLine(lineSeq++, "Workdir: ${workDir.absolutePath}", TerminalLineKind.NORMAL),
                TerminalLine(lineSeq++, "Toque em 'Checar Ambiente', 'Compilar PanVK Aqui' ou digite um comando abaixo.", TerminalLineKind.NORMAL)
            ),
            workDirPath = workDir.absolutePath,
            ndkArm64Detected = hasArm64NdkInstalled()
        )
    )
    val state = _state.asStateFlow()

    fun syncEnvironmentHints(hasRoot: Boolean) {
        val termuxPresent = File("/data/data/com.termux/files/usr/bin").exists() ||
            File("/data/user/0/com.termux/files/usr/bin").exists()
        val cur = _state.value
        _state.value = cur.copy(
            useRootShell = if (cur.lines.size <= 6) hasRoot else cur.useRootShell,
            termuxToolchainDetected = termuxPresent,
            ndkArm64Detected = hasArm64NdkInstalled()
        )
    }

    fun setUseRootShell(useRoot: Boolean) {
        _state.value = _state.value.copy(useRootShell = useRoot)
        appendLine(
            "[Terminal] Backend alterado para: ${if (useRoot) "Root (su + Toolchain ARM64)" else "Sandbox App (/system/bin/sh)"}",
            TerminalLineKind.HEADER
        )
    }

    fun clear() {
        _state.value = _state.value.copy(
            lines = listOf(
                TerminalLine(lineSeq++, "[Terminal limpo · ${timeFmt.format(Date())}] Workdir: ${workDir.absolutePath}", TerminalLineKind.HEADER)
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
        _state.value = _state.value.copy(running = false, activeLabel = "", lastExitCode = 130)
    }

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
        launchShellScript(buildBootstrapEnvPreamble() + "\n" + trimmed, label)
    }

    fun runEnvironmentAudit() {
        if (_state.value.running) {
            appendLine("[Aviso] Aguarde ou pare o comando atual primeiro.", TerminalLineKind.WARNING)
            return
        }
        appendLine("$ [Checar Ambiente ARM64 & Toolchain PanVK]", TerminalLineKind.COMMAND)
        val cmd = buildBootstrapEnvPreamble() + "\n" + """
            echo "=== Sistema & Hardware ==="
            echo "Arch: $(uname -m) · Kernel: $(uname -r)"
            echo "UID: $(id)"
            echo "Workdir: ${'$'}PWD"
            echo "Espaço livre: $(df -h "${'$'}PWD" 2>/dev/null | tail -n 1)"
            if [ -e /dev/mali0 ]; then
              echo "[OK] /dev/mali0 encontrado: $(ls -l /dev/mali0 2>/dev/null)"
            else
              echo "[WARN] /dev/mali0 não encontrado"
            fi
            echo ""
            echo "=== Ferramentas de Compilação PanVK ==="
            for tool in sh bash git curl tar xz unzip zip python3 clang clang++ llvm-strip meson ninja pkg-config glslangValidator bison flex; do
              p=$(command -v "${'$'}tool" 2>/dev/null || true)
              if [ -n "${'$'}p" ]; then
                echo "[OK] ${'$'}tool -> ${'$'}p"
              else
                echo "[FALTA] ${'$'}tool"
              fi
            done
            echo ""
            echo "=== Android NDK ARM64 ==="
            if [ -n "${'$'}{ANDROID_NDK_HOME:-}" ] && [ -d "${'$'}ANDROID_NDK_HOME" ]; then
              echo "[OK] NDK detectado: ${'$'}ANDROID_NDK_HOME"
              ls -d "${'$'}ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin 2>/dev/null || true
            else
              echo "[FALTA] Nenhum NDK ARM64 encontrado em ${ndkDir.absolutePath}"
              echo "Dica: toque em 'Baixar NDK r30 ARM64' para instalar o NDK r30 nativo (177 MB)!"
            fi
        """.trimIndent()
        launchShellScript(cmd, "Checar Ambiente")
    }

    fun runInstallArm64Ndk() {
        if (_state.value.running) {
            appendLine("[Aviso] Aguarde ou pare o comando atual primeiro.", TerminalLineKind.WARNING)
            return
        }
        appendLine("$ [Baixar & Instalar Android NDK r30 ARM64 Nativo]", TerminalLineKind.COMMAND)
        val ndkUrl = "https://github.com/HomuHomu833/android-ndk-custom/releases/download/r30/android-ndk-r30-aarch64-linux-android.tar.xz"
        val cmd = buildBootstrapEnvPreamble() + "\n" + """
            set -e
            mkdir -p "${ndkDir.absolutePath}"
            cd "${ndkDir.absolutePath}"
            ARCHIVE="android-ndk-r30-aarch64.tar.xz"
            if ! command -v curl >/dev/null 2>&1; then
              echo "[ERR] curl não encontrado no PATH atual."
              exit 1
            fi
            if ! command -v tar >/dev/null 2>&1; then
              echo "[ERR] tar não encontrado no PATH atual."
              exit 1
            fi
            echo "[PanVK Forge] Baixando Android NDK r30 ARM64 (HomuHomu833, ~177 MB)..."
            curl -fL --progress-bar -o "${'$'}ARCHIVE" "$ndkUrl"
            echo "[PanVK Forge] Extraindo NDK ARM64..."
            tar -xf "${'$'}ARCHIVE"
            rm -f "${'$'}ARCHIVE"
            FOUND_NDK=$(ls -d "${ndkDir.absolutePath}"/android-ndk-* 2>/dev/null | head -n 1)
            echo "[OK] NDK ARM64 pronto em: ${'$'}FOUND_NDK"
            if command -v pip3 >/dev/null 2>&1 || command -v pip >/dev/null 2>&1; then
              echo "[PanVK Forge] Verificando pacotes Python (meson, ninja, mako, pyyaml, packaging)..."
              (pip3 install --user meson ninja mako pyyaml packaging 2>&1 || pip install --user meson ninja mako pyyaml packaging 2>&1 || true)
            fi
        """.trimIndent()
        launchShellScript(cmd, "Instalar NDK ARM64")
    }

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

        appendLine("$ bash ${scriptFile.name}  # (${recipe.sourcePreset} · ${recipe.archProfile})", TerminalLineKind.COMMAND)
        val runCmd = buildBootstrapEnvPreamble() + "\n" + """
            export WORKDIR="${workDir.absolutePath}/build_${safeName}"
            mkdir -p "${'$'}WORKDIR"
            if command -v bash >/dev/null 2>&1; then
              bash "${scriptFile.absolutePath}"
            else
              sh "${scriptFile.absolutePath}"
            fi
        """.trimIndent()

        launchShellScript(runCmd, "Compilar ${recipe.buildName}") { exitCode, detectedZip ->
            if (exitCode == 0 && detectedZip != null && detectedZip.isFile) {
                onZipReady(detectedZip)
            }
        }
    }

    private fun buildBootstrapEnvPreamble(): String {
        val detectedNdk = findInstalledNdkDir()?.absolutePath.orEmpty()
        return """
            export HOME="${workDir.absolutePath}"
            export WORKDIR="${workDir.absolutePath}"
            export TMPDIR="${context.cacheDir.absolutePath}"
            TERMUX_USR="/data/data/com.termux/files/usr"
            if [ -d "${'$'}TERMUX_USR/bin" ]; then
              export PREFIX="${'$'}TERMUX_USR"
              export PATH="${'$'}TERMUX_USR/bin:${'$'}TERMUX_USR/bin/applets:${'$'}HOME/.local/bin:${'$'}PATH"
              export LD_LIBRARY_PATH="${'$'}TERMUX_USR/lib:${'$'}{LD_LIBRARY_PATH:-}"
              export SSL_CERT_FILE="${'$'}TERMUX_USR/etc/tls/cert.pem"
              export CURL_CA_BUNDLE="${'$'}TERMUX_USR/etc/tls/cert.pem"
            fi
            if [ -n "$detectedNdk" ] && [ -d "$detectedNdk" ]; then
              export ANDROID_NDK_HOME="$detectedNdk"
              export ANDROID_NDK_ROOT="$detectedNdk"
            fi
            cd "${workDir.absolutePath}"
        """.trimIndent()
    }

    private fun launchShellScript(
        fullScript: String,
        label: String,
        onComplete: ((Int, File?) -> Unit)? = null
    ) {
        val useRoot = _state.value.useRootShell
        _state.value = _state.value.copy(
            running = true,
            activeLabel = label,
            lastExitCode = null,
            detectedZipPath = null
        )

        activeJob = scope.launch(Dispatchers.IO) {
            var detectedZip: File? = null
            var exitCode = -1
            try {
                val cmdList = if (useRoot) {
                    listOf("su", "-c", fullScript)
                } else {
                    listOf("/system/bin/sh", "-c", fullScript)
                }
                val pb = ProcessBuilder(cmdList)
                    .directory(workDir)
                    .redirectErrorStream(true)
                val proc = pb.start()
                activeProcess = proc

                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    var line: String?
                    while (isActive) {
                        line = reader.readLine() ?: break
                        val kind = classifyLine(line)
                        appendLine(line, kind)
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
                val hasNdk = hasArm64NdkInstalled()
                if (detectedZip == null) {
                    detectedZip = findLatestBuiltZip()
                }
                val statusKind = if (exitCode == 0) TerminalLineKind.SUCCESS else TerminalLineKind.ERROR
                appendLine(
                    "[Finalizado · exit=$exitCode · ${timeFmt.format(Date())}]",
                    statusKind
                )
                _state.value = _state.value.copy(
                    running = false,
                    activeLabel = "",
                    lastExitCode = exitCode,
                    ndkArm64Detected = hasNdk,
                    detectedZipPath = detectedZip?.absolutePath ?: _state.value.detectedZipPath
                )
                onComplete?.invoke(exitCode, detectedZip)
            }
        }
    }

    private fun appendLine(text: String, kind: TerminalLineKind) {
        val next = TerminalLine(lineSeq++, text, kind)
        val updated = (_state.value.lines + next).takeLast(1200)
        _state.value = _state.value.copy(lines = updated)
    }

    private fun classifyLine(line: String): TerminalLineKind {
        val l = line.lowercase(Locale.US)
        return when {
            l.startsWith("[ok]") || l.contains("pronto em:") || l.contains("success") -> TerminalLineKind.SUCCESS
            l.startsWith("[err]") || l.startsWith("[falta]") || l.contains("error:") || l.contains("build-fail") || l.contains("fatal:") -> TerminalLineKind.ERROR
            l.startsWith("[warn]") || l.contains("warning:") -> TerminalLineKind.WARNING
            l.startsWith("===") || l.startsWith("[panvk forge]") -> TerminalLineKind.HEADER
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
        return workDir.walkTopDown()
            .maxDepth(3)
            .filter { it.isFile && it.name.endsWith(".zip") }
            .maxByOrNull { it.lastModified() }
    }

    private fun findInstalledNdkDir(): File? {
        if (!ndkDir.isDirectory) return null
        return ndkDir.listFiles()
            ?.firstOrNull { it.isDirectory && File(it, "toolchains/llvm/prebuilt").isDirectory }
    }

    private fun hasArm64NdkInstalled(): Boolean = findInstalledNdkDir() != null
}
