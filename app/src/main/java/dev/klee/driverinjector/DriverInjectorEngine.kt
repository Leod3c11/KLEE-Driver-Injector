package dev.klee.driverinjector

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import dev.klee.driverinjector.patcher.ApkPatcherEngine
import dev.klee.driverinjector.patcher.OriginalSignatureExtractor
import dev.klee.driverinjector.patcher.OriginalSignatureInfo
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

data class RootPatchOutcome(
    val message: String,
    val originalSignature: OriginalSignatureInfo? = null
)

data class NoRootPatchedBundle(
    val packageName: String,
    val appLabel: String,
    val driverTitle: String,
    val apkFiles: List<File>,
    val downloadsHint: String,
    val envCount: Int = 0,
    val fromExternalFile: Boolean = false,
    val hasObbNotice: Boolean = false,
    val originalSignature: OriginalSignatureInfo? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class ExternalArchivePreview(
    val fileName: String,
    val displaySizeKb: Long,
    val isBundle: Boolean,
    val apkCount: Int,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val hasObbNotice: Boolean,
    val originalSignature: OriginalSignatureInfo? = null,
    val stageDir: File,
    val baseApk: File,
    val splitApks: List<File>
)

data class DeviceSystemStatus(
    val hasRoot: Boolean = false,
    val shizukuAlive: Boolean = false,
    val shizukuGranted: Boolean = false,
    val shizukuUid: Int = -1,
    val rootDetail: String = "Não detectado (Modo Sem Root ativo)",
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
    val hardwareSoc: String = Build.HARDWARE,
    val roHardwareVulkan: String = "",
    val roHardwareEgl: String = "",
    val angleAvailable: Boolean = true,
    val angleAppsSummary: String = ""
) {
    val hasShizuku: Boolean get() = shizukuAlive && shizukuGranted
}

object DriverInjectorEngine {

    private const val BACKUP_ROOT = "/data/adb/klee_driver_injector/apk_backups"
    private const val TMP_CFG_ROOT = "/data/local/tmp/klee_adrenotools"
    private val PKG_REGEX = Regex("^[a-zA-Z0-9._]+$")

    // ---------- System Inspection ----------

    fun inspectSystem(shell: RootShell, shizuku: ShizukuBridge? = null): DeviceSystemStatus {
        val hasRoot = shell.rootCheck(forceRefresh = true)
        val shz = shizuku?.refreshStatus() ?: ShizukuStatus()

        if (!hasRoot) {
            if (shz.isReady) {
                val r = shizuku!!.runCommand(
                    "printf 'VK|%s\\nEGL|%s\\nAPKG|%s\\nAVAL|%s\\n' " +
                        "\"\$(getprop ro.hardware.vulkan 2>/dev/null)\" " +
                        "\"\$(getprop ro.hardware.egl 2>/dev/null)\" " +
                        "\"\$(settings get global angle_gl_driver_selection_pkgs 2>/dev/null)\" " +
                        "\"\$(settings get global angle_gl_driver_selection_values 2>/dev/null)\""
                )
                var vkProp = ""
                var eglProp = ""
                var aPkgs = ""
                var aVals = ""
                r.stdout.forEach { line ->
                    when {
                        line.startsWith("VK|") -> vkProp = line.removePrefix("VK|").trim()
                        line.startsWith("EGL|") -> eglProp = line.removePrefix("EGL|").trim()
                        line.startsWith("APKG|") -> aPkgs = line.removePrefix("APKG|").trim()
                        line.startsWith("AVAL|") -> aVals = line.removePrefix("AVAL|").trim()
                    }
                }
                val angleSummary = if (aPkgs.isBlank() || aPkgs == "null") "(nenhum)" else "$aPkgs -> $aVals"
                return DeviceSystemStatus(
                    hasRoot = false,
                    shizukuAlive = shz.binderAlive,
                    shizukuGranted = shz.permissionGranted,
                    shizukuUid = shz.shellUid,
                    rootDetail = "Shizuku Ativo (uid=${shz.shellUid}) · ANGLE 1-toque, install silencioso e logcat",
                    roHardwareVulkan = vkProp,
                    roHardwareEgl = eglProp,
                    angleAvailable = true,
                    angleAppsSummary = angleSummary
                )
            }
            return DeviceSystemStatus(
                hasRoot = false,
                shizukuAlive = shz.binderAlive,
                shizukuGranted = shz.permissionGranted,
                shizukuUid = shz.shellUid,
                rootDetail = if (shz.binderAlive) {
                    "Shizuku detectado (aguardando autorização) · Modo Sem Root"
                } else {
                    "Sem Root · Modo Sem Root (APK Embutido + PackageInstaller)"
                }
            )
        }

        val r = shell.runReadOnly(
            "if [ -f /dev/klee_vk_stage/.klee_proxy_mounted ]; then " +
                "  NS=''; for b in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do [ -x \"\$b\" ] && \"\$b\" nsenter --help >/dev/null 2>&1 && NS=\"\$b nsenter\" && break; done; " +
                "  [ -z \"\$NS\" ] && command -v nsenter >/dev/null 2>&1 && NS='nsenter'; " +
                "  for zn in zygote64 zygote usap64 usap32; do for zp in \$(pidof \"\$zn\" 2>/dev/null); do [ -n \"\$NS\" ] && \$NS -t \"\$zp\" -m -- umount -l /vendor/lib64/hw 2>/dev/null || true; done; done; " +
                "  if [ -n \"\$NS\" ]; then \$NS -t 1 -m -- umount -l /vendor/lib64/hw 2>/dev/null || true; \$NS -t 1 -m -- umount -l /dev/klee_vk_stage 2>/dev/null || true; \$NS -t 1 -m -- umount -l /dev/klee_vk_orig_hw 2>/dev/null || true; \$NS -t 1 -m -- rm -rf /dev/klee_vk_stage /dev/klee_vk_orig_hw 2>/dev/null || true; fi; " +
                "fi; " +
                "printf 'SU|%s\\nVK|%s\\nEGL|%s\\nAPKG|%s\\nAVAL|%s\\n' " +
                "\"\$(su -v 2>/dev/null || echo Root)\" " +
                "\"\$(getprop ro.hardware.vulkan 2>/dev/null)\" " +
                "\"\$(getprop ro.hardware.egl 2>/dev/null)\" " +
                "\"\$(settings get global angle_gl_driver_selection_pkgs 2>/dev/null)\" " +
                "\"\$(settings get global angle_gl_driver_selection_values 2>/dev/null)\""
        )
        var suVer = "Root Ativo"
        var vkProp = ""
        var eglProp = ""
        var aPkgs = ""
        var aVals = ""
        r.stdout.forEach { line ->
            when {
                line.startsWith("SU|") -> suVer = line.removePrefix("SU|").trim().ifBlank { "Root Ativo" }
                line.startsWith("VK|") -> vkProp = line.removePrefix("VK|").trim()
                line.startsWith("EGL|") -> eglProp = line.removePrefix("EGL|").trim()
                line.startsWith("APKG|") -> aPkgs = line.removePrefix("APKG|").trim()
                line.startsWith("AVAL|") -> aVals = line.removePrefix("AVAL|").trim()
            }
        }
        val angleSummary = if (aPkgs.isBlank() || aPkgs == "null") "(nenhum)" else "$aPkgs -> $aVals"
        return DeviceSystemStatus(
            hasRoot = true,
            shizukuAlive = shz.binderAlive,
            shizukuGranted = shz.permissionGranted,
            shizukuUid = shz.shellUid,
            rootDetail = "Root Ativo ($suVer) · 1-toque & troca instantânea",
            roHardwareVulkan = vkProp,
            roHardwareEgl = eglProp,
            angleAvailable = true,
            angleAppsSummary = angleSummary
        )
    }

    // ---------- Patched Status Detection (Works BOTH Root & No-Root!) ----------

    fun detectPatchedPackages(context: Context, packages: Collection<String>, shell: RootShell): Set<String> {
        val patched = linkedSetOf<String>()
        // 1. Check installed APKs directly via PackageManager (works with ZERO root!)
        val pm = context.packageManager
        for (pkg in packages) {
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                if (info.sourceDir != null && ApkPatcherEngine.isApkPatched(File(info.sourceDir))) {
                    patched.add(pkg)
                }
            }
        }
        // 2. Also include root backup flags if rooted
        if (shell.rootCheck()) {
            val r = shell.runReadOnly(
                "if [ -d '$BACKUP_ROOT' ]; then for d in '$BACKUP_ROOT'/*; do [ -f \"\$d/patched.flag\" ] && basename \"\$d\"; done; fi"
            )
            r.stdout.map { it.trim() }.filter { it.matches(PKG_REGEX) }.forEach { patched.add(it) }
        }
        return patched
    }

    fun inspectInstalledEmbeddedConfigs(
        context: Context,
        packages: Collection<String>
    ): Map<String, ApkPatcherEngine.InstalledEmbeddedStatus> {
        val pm = context.packageManager
        val out = linkedMapOf<String, ApkPatcherEngine.InstalledEmbeddedStatus>()
        for (pkg in packages) {
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                val src = info.sourceDir ?: return@runCatching
                val st = ApkPatcherEngine.readInstalledEmbeddedStatus(File(src))
                if (st != null) out[pkg] = st
            }
        }
        return out
    }

    fun hasRootBackup(packageName: String, shell: RootShell): Boolean {
        if (!shell.rootCheck() || !packageName.matches(PKG_REGEX)) return false
        return shell.runReadOnly("[ -f '$BACKUP_ROOT/$packageName/orig/base.apk' ] && echo YES").stdout.any { it.trim() == "YES" }
    }

    // ---------- Root Mode: Stage Dynamic Driver Config (<200ms, no reinstall!) ----------

    fun stageDriverConfigRoot(
        packageName: String,
        driver: VulkanDriverPackage?,
        envVars: Map<String, String> = emptyMap(),
        shell: RootShell
    ): String {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!shell.rootCheck()) error("Acesso root necessário.")

        val jsonObj = JSONObject().apply {
            put("stagedAt", System.currentTimeMillis())
            if (driver != null) {
                put("mode", "CUSTOM")
                put("driverId", driver.id)
                put("driverLib", driver.primaryLibName)
                put("driverTitle", driver.name)
                if (envVars.isNotEmpty()) {
                    val envObj = JSONObject()
                    envVars.forEach { (k, v) -> if (k.isNotBlank()) envObj.put(k.trim(), v) }
                    put("env", envObj)
                }
            } else {
                put("mode", "SYSTEM")
            }
        }
        val safeJson = jsonObj.toString().replace("'", "'\"'\"'")
        val appBase = "/data/user/0/$packageName/files/klee_adrenotools"
        val tmpBase = "$TMP_CFG_ROOT/$packageName"

        val copySoCmd = if (driver != null) {
            val srcDir = driver.installDir
            require(srcDir.matches(Regex("^[A-Za-z0-9._/@=+~-]+$"))) { "Caminho do driver inválido." }
            "rm -f '$appBase/driver'/*.so 2>/dev/null || true; " +
                "cp -f '$srcDir'/*.so '$appBase/driver/' || { echo 'DRIVER_COPY_FAILED'; exit 3; }; " +
                "chmod 755 '$appBase/driver'/*.so && "
        } else {
            "rm -f '$appBase/driver'/*.so 2>/dev/null || true; "
        }

        val envTag = if (driver != null && envVars.isNotEmpty()) " + ${envVars.size} env" else ""
        val script =
            "( " +
            "appdir='/data/user/0/$packageName'; " +
            "[ -d \"\$appdir\" ] || { echo 'APP_DATA_DIR_MISSING'; exit 2; }; " +
            "uidgid=\$(stat -c '%u:%g' \"\$appdir\" 2>/dev/null); " +
            "sectx=\$(ls -Zd \"\$appdir\" 2>/dev/null | awk '{print \$1}'); " +
            "mkdir -p '$appBase/driver' '$appBase/temp' '$appBase/vk_file_redirect' '$tmpBase' && " +
            copySoCmd +
            "printf '%s\\n' '$safeJson' > '$appBase/config.json' && " +
            "printf '%s\\n' '$safeJson' > '$tmpBase/config.json' && " +
            "rm -f \"\$appdir/files/klee_vk_crash_flag\" '$appBase/boot_trace.txt' 2>/dev/null || true; " +
            "[ -n \"\$uidgid\" ] && chown -R \"\$uidgid\" \"\$appdir/files\" 2>/dev/null || true; " +
            "chmod 755 '$appBase' '$appBase/driver' '$appBase/temp' '$appBase/vk_file_redirect' '$tmpBase' && " +
            "chmod 644 '$appBase/config.json' '$tmpBase/config.json' && " +
            "if [ -n \"\$sectx\" ]; then chcon -R \"\$sectx\" \"\$appdir/files\" 2>/dev/null || true; fi; " +
            "echo \"OK Driver configurado para $packageName (${driver?.name ?: "Padrão do Sistema"}$envTag)\" " +
            ")"

        val r = shell.runRoot(script)
        return if (r.success) r.combinedOutput().ifBlank { "OK Driver configurado." }
        else "Erro: ${r.combinedOutput().ifBlank { "falha ao configurar driver" }}"
    }

    // ---------- Root Mode: Patch, Backup, Install & Stage (1-tap!) ----------

    fun patchAndInstallRoot(
        context: Context,
        packageName: String,
        driver: VulkanDriverPackage?,
        envVars: Map<String, String> = emptyMap(),
        preserveOriginalSignature: Boolean = true,
        savedOriginalSignature: OriginalSignatureInfo? = null,
        shell: RootShell,
        onProgress: (String) -> Unit
    ): RootPatchOutcome {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!shell.rootCheck()) error("Acesso root necessário.")

        onProgress("Localizando APKs de $packageName...")
        val apkPaths = shell.runReadOnly("pm path '$packageName' 2>/dev/null").stdout
            .map { it.trim().removePrefix("package:") }
            .filter { it.startsWith("/") && it.endsWith(".apk") }
        if (apkPaths.isEmpty()) error("Não foi possível localizar os APKs de $packageName.")

        val backupOrigDir = "$BACKUP_ROOT/$packageName/orig"
        val workDir = File(context.cacheDir, "apk_patch/$packageName").apply {
            deleteRecursively()
            mkdirs()
        }
        val origWorkDir = File(workDir, "orig").apply { mkdirs() }
        val signedWorkDir = File(workDir, "signed").apply { mkdirs() }
        val tempWorkDir = File(workDir, "tmp").apply { mkdirs() }

        try {
            onProgress("Fazendo backup intacto dos APKs originais (${apkPaths.size} arquivo(s))...")
            val copyScript = buildString {
                append("( ")
                append("uidgid=\$(stat -c '%u:%g' '${context.cacheDir.absolutePath}' 2>/dev/null); ")
                append("mkdir -p '$backupOrigDir' '${origWorkDir.absolutePath}' && ")
                append("if [ ! -f '$backupOrigDir/base.apk' ]; then ")
                apkPaths.forEachIndexed { idx, p ->
                    val safeName = if (p.endsWith("/base.apk")) "base.apk" else "split_${idx}_${p.substringAfterLast('/')}"
                    append("cp -f '$p' '$backupOrigDir/$safeName' || { echo 'BACKUP_COPY_FAILED'; exit 2; }; ")
                }
                append("fi; ")
                append("cp -f '$backupOrigDir'/*.apk '${origWorkDir.absolutePath}/' || { echo 'WORK_COPY_FAILED'; exit 3; }; ")
                append("[ -n \"\$uidgid\" ] && chown -R \"\$uidgid\" '${workDir.absolutePath}' 2>/dev/null || true; ")
                append("chmod -R 755 '${workDir.absolutePath}'; echo OK )")
            }
            val copyRes = shell.runRoot(copyScript)
            if (!copyRes.success) error("Falha ao copiar APK original: ${copyRes.combinedOutput()}")

            val localApks = origWorkDir.listFiles()?.filter { it.isFile && it.extension == "apk" }
                ?.sortedBy { if (it.name == "base.apk") 0 else 1 }
                ?: emptyList()
            val baseApk = localApks.firstOrNull { it.name == "base.apk" } ?: localApks.firstOrNull()
                ?: error("base.apk não encontrado após backup.")
            val splitApks = localApks.filter { it != baseApk }

            val signedBase = File(signedWorkDir, "base.apk")
            val patchInfo = ApkPatcherEngine.patchBaseApk(
                inputApk = baseApk,
                outputSignedApk = signedBase,
                workDir = tempWorkDir,
                embeddedDriver = null, // Root mode stages drivers dynamically for instant switching
                preserveOriginalSignature = preserveOriginalSignature,
                savedOriginalSignature = savedOriginalSignature,
                packageName = packageName,
                onProgress = onProgress
            )

            val signedList = mutableListOf(signedBase)
            splitApks.forEachIndexed { idx, splitFile ->
                onProgress("Reassinando split ${idx + 1}/${splitApks.size} (${splitFile.name})...")
                val signedSplit = File(signedWorkDir, splitFile.name)
                ApkPatcherEngine.reSignSplitApk(splitFile, signedSplit, tempWorkDir)
                signedList.add(signedSplit)
            }

            onProgress("Instalando APK injetado (${signedList.size} arquivo(s))...")
            val installRes = installApkSetViaRoot(packageName, signedList, uninstallFirst = true, shell = shell)
            if (!installRes.success) {
                onProgress("Falha na instalação; restaurando backup original...")
                val rollbackApks = shell.runReadOnly("ls -1 '$backupOrigDir'/*.apk 2>/dev/null").stdout
                    .map { it.trim() }.filter { it.endsWith(".apk") }
                if (rollbackApks.isNotEmpty()) {
                    installRemoteApkPathsViaRoot(packageName, rollbackApks, uninstallFirst = false, shell = shell)
                }
                error("Falha ao instalar APK modificado: ${installRes.combinedOutput()}")
            }

            shell.runRoot(
                "printf 'patched=%s|dex=%s|libs=%s\\n' \"\$(date +%s)\" '${patchInfo.dexEntryName}' '${patchInfo.injectedLibsCount}' > '$BACKUP_ROOT/$packageName/patched.flag'"
            )

            onProgress("Configurando driver Vulkan no app...")
            val stageRes = stageDriverConfigRoot(packageName, driver, envVars, shell)
            val sigTag = if (preserveOriginalSignature && patchInfo.originalSignature != null) " + Assinatura Original salva" else ""
            return RootPatchOutcome(
                message = "OK Injetado em $packageName (${patchInfo.dexEntryName} + ${patchInfo.injectedLibsCount} libs$sigTag em ${patchInfo.elapsedMs}ms) · $stageRes",
                originalSignature = patchInfo.originalSignature
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun restoreOriginalRoot(packageName: String, shell: RootShell, onProgress: (String) -> Unit): String {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!shell.rootCheck()) error("Acesso root necessário.")

        val backupOrigDir = "$BACKUP_ROOT/$packageName/orig"
        val origPaths = shell.runReadOnly("ls -1 '$backupOrigDir'/*.apk 2>/dev/null").stdout
            .map { it.trim() }.filter { it.endsWith(".apk") }
        if (origPaths.isEmpty()) error("Nenhum backup original encontrado para $packageName.")

        onProgress("Restaurando ${origPaths.size} APK(s) original(is) de $packageName...")
        val res = installRemoteApkPathsViaRoot(packageName, origPaths, uninstallFirst = true, shell = shell)
        if (!res.success) error("Falha ao restaurar original: ${res.combinedOutput()}")

        shell.runRoot("rm -f '$BACKUP_ROOT/$packageName/patched.flag' '$TMP_CFG_ROOT/$packageName/config.json' 2>/dev/null || true")
        return "OK APK original de $packageName restaurado com sucesso!"
    }

    // ---------- No-Root / Shizuku Mode: Embed Driver + Env Vars in APK ----------

    fun buildNoRootPatchedApks(
        context: Context,
        packageName: String,
        appLabel: String,
        driver: VulkanDriverPackage,
        envVars: Map<String, String> = emptyMap(),
        preserveOriginalSignature: Boolean = true,
        savedOriginalSignature: OriginalSignatureInfo? = null,
        driverStore: VulkanDriverStore,
        onProgress: (String) -> Unit
    ): NoRootPatchedBundle {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        val soFiles = driverStore.getDriverSoFiles(driver)
        if (soFiles.isEmpty()) error("Arquivos .so do driver '${driver.name}' não encontrados.")

        onProgress("Lendo APK(s) instalado(s) de $appLabel...")
        val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
        val sourcePaths = buildList {
            appInfo.sourceDir?.let { add(it) }
            appInfo.splitSourceDirs?.let { addAll(it) }
        }
        if (sourcePaths.isEmpty()) error("Não foi possível ler o APK de $packageName.")

        return patchApkListToBundle(
            context = context,
            packageName = packageName,
            appLabel = appLabel,
            baseApk = File(sourcePaths.first()),
            splitApks = sourcePaths.drop(1).map { File(it) },
            driver = driver,
            envVars = envVars,
            preserveOriginalSignature = preserveOriginalSignature,
            savedOriginalSignature = savedOriginalSignature,
            driverStore = driverStore,
            fromExternalFile = false,
            hasObbNotice = false,
            onProgress = onProgress
        )
    }

    // ---------- External .apk / .apks / .xapk Archive Inspector & Patcher ----------

    fun inspectExternalArchive(
        context: Context,
        uri: Uri,
        onProgress: (String) -> Unit
    ): ExternalArchivePreview {
        val displayName = queryDisplayName(context, uri) ?: "arquivo_externo.apk"
        val stageDir = File(context.cacheDir, "ext_patch_stage/job_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
        val rawFile = File(stageDir, "input_archive.bin")

        onProgress("Copiando $displayName do armazenamento...")
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: error("Não foi possível abrir o arquivo selecionado.")
        inputStream.use { inp ->
            FileOutputStream(rawFile).use { out ->
                val buf = ByteArray(64 * 1024)
                var n: Int
                while (inp.read(buf).also { n = it } > 0) {
                    out.write(buf, 0, n)
                }
            }
        }
        val sizeKb = (rawFile.length() / 1024L).coerceAtLeast(1L)

        onProgress("Analisando estrutura de $displayName ($sizeKb KB)...")
        var isSingleApk = false
        var hasObb = false
        val extractedApks = mutableListOf<File>()

        ZipFile(rawFile).use { zip ->
            if (zip.getEntry("AndroidManifest.xml") != null) {
                isSingleApk = true
            } else {
                val extractDir = File(stageDir, "extracted").apply { mkdirs() }
                val entries = zip.entries()
                var idx = 0
                val buf = ByteArray(64 * 1024)
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val lower = entry.name.lowercase(Locale.US)
                    if (lower.endsWith(".obb")) {
                        hasObb = true
                        continue
                    }
                    if (!lower.endsWith(".apk")) continue
                    val baseName = entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val outFile = File(extractDir, "${idx}_$baseName")
                    zip.getInputStream(entry).use { zin ->
                        FileOutputStream(outFile).use { out ->
                            var n: Int
                            while (zin.read(buf).also { n = it } > 0) {
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    extractedApks.add(outFile)
                    idx++
                }
            }
        }

        val pm = context.packageManager
        val baseApk: File
        val splitApks: List<File>

        if (isSingleApk) {
            val single = File(stageDir, "base.apk")
            if (!rawFile.renameTo(single)) {
                rawFile.copyTo(single, overwrite = true)
                rawFile.delete()
            }
            baseApk = single
            splitApks = emptyList()
        } else {
            rawFile.delete()
            if (extractedApks.isEmpty()) {
                stageDir.deleteRecursively()
                error("Nenhum arquivo .apk encontrado dentro de '$displayName'. Selecione um .apk, .apks ou .xapk válido.")
            }
            baseApk = selectBaseApkFromSplits(pm, extractedApks)
            splitApks = extractedApks.filter { it != baseApk }
        }

        val pkgInfo = getArchivePackageInfo(pm, baseApk)
            ?: run {
                stageDir.deleteRecursively()
                error("Não foi possível ler AndroidManifest.xml de '${baseApk.name}'. Arquivo corrompido ou inválido.")
            }
        val pkgName = pkgInfo.packageName ?: error("Pacote ausente no APK.")
        val appInfo = pkgInfo.applicationInfo?.apply {
            sourceDir = baseApk.absolutePath
            publicSourceDir = baseApk.absolutePath
        }
        val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
            ?.ifBlank { pkgName } ?: pkgName
        val verName = pkgInfo.versionName?.ifBlank { "?" } ?: "?"

        onProgress("Verificando certificado original de $label...")
        val origSig = OriginalSignatureExtractor.extractOriginalSignature(baseApk)

        return ExternalArchivePreview(
            fileName = displayName,
            displaySizeKb = sizeKb,
            isBundle = !isSingleApk,
            apkCount = 1 + splitApks.size,
            packageName = pkgName,
            appLabel = label,
            versionName = verName,
            hasObbNotice = hasObb,
            originalSignature = origSig,
            stageDir = stageDir,
            baseApk = baseApk,
            splitApks = splitApks
        )
    }

    fun patchExternalArchive(
        context: Context,
        preview: ExternalArchivePreview,
        driver: VulkanDriverPackage,
        envVars: Map<String, String>,
        preserveOriginalSignature: Boolean = true,
        driverStore: VulkanDriverStore,
        onProgress: (String) -> Unit
    ): NoRootPatchedBundle {
        try {
            return patchApkListToBundle(
                context = context,
                packageName = preview.packageName,
                appLabel = preview.appLabel,
                baseApk = preview.baseApk,
                splitApks = preview.splitApks,
                driver = driver,
                envVars = envVars,
                preserveOriginalSignature = preserveOriginalSignature,
                savedOriginalSignature = preview.originalSignature,
                driverStore = driverStore,
                fromExternalFile = true,
                hasObbNotice = preview.hasObbNotice,
                onProgress = onProgress
            )
        } finally {
            preview.stageDir.deleteRecursively()
        }
    }

    private fun patchApkListToBundle(
        context: Context,
        packageName: String,
        appLabel: String,
        baseApk: File,
        splitApks: List<File>,
        driver: VulkanDriverPackage,
        envVars: Map<String, String>,
        preserveOriginalSignature: Boolean,
        savedOriginalSignature: OriginalSignatureInfo?,
        driverStore: VulkanDriverStore,
        fromExternalFile: Boolean,
        hasObbNotice: Boolean,
        onProgress: (String) -> Unit
    ): NoRootPatchedBundle {
        val soFiles = driverStore.getDriverSoFiles(driver)
        if (soFiles.isEmpty()) error("Arquivos .so do driver '${driver.name}' não encontrados.")

        val safePkg = packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outDir = File(context.getExternalFilesDir("patched_apks"), safePkg).apply {
            deleteRecursively()
            mkdirs()
        }
        val tempDir = File(context.cacheDir, "noroot_tmp/$safePkg").apply {
            deleteRecursively()
            mkdirs()
        }

        try {
            val signedBase = File(outDir, "${safePkg}_base_klee.apk")
            val payload = ApkPatcherEngine.EmbeddedDriverPayload(
                driverId = driver.id,
                driverLibName = driver.primaryLibName,
                driverTitle = driver.name,
                driverFiles = soFiles,
                envVars = envVars
            )
            val patchRes = ApkPatcherEngine.patchBaseApk(
                inputApk = baseApk,
                outputSignedApk = signedBase,
                workDir = tempDir,
                embeddedDriver = payload,
                preserveOriginalSignature = preserveOriginalSignature,
                savedOriginalSignature = savedOriginalSignature,
                packageName = packageName,
                onProgress = onProgress
            )

            val outputApks = mutableListOf(signedBase)
            splitApks.forEachIndexed { idx, splitSrc ->
                onProgress("Reassinando split ${idx + 1}/${splitApks.size} (${splitSrc.name})...")
                val cleanName = splitSrc.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val signedSplit = File(outDir, "${safePkg}_split_${idx}_$cleanName")
                ApkPatcherEngine.reSignSplitApk(splitSrc, signedSplit, tempDir)
                outputApks.add(signedSplit)
            }

            onProgress("Salvando cópia em Download/KLEE-Driver-Injector/$safePkg/...")
            val dlHint = copyApksToDownloads(context, safePkg, outputApks)

            return NoRootPatchedBundle(
                packageName = packageName,
                appLabel = appLabel,
                driverTitle = driver.name,
                apkFiles = outputApks,
                downloadsHint = dlHint,
                envCount = envVars.size,
                fromExternalFile = fromExternalFile,
                hasObbNotice = hasObbNotice,
                originalSignature = patchRes.originalSignature
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun selectBaseApkFromSplits(pm: PackageManager, apks: List<File>): File {
        if (apks.size == 1) return apks.first()
        // 1. Prefer an APK whose PackageInfo has splitNames == null or empty AND contains classes.dex
        val candidates = apks.map { file ->
            val hasDex = runCatching { ZipFile(file).use { it.getEntry("classes.dex") != null } }.getOrDefault(false)
            val isSplitByName = file.name.lowercase(Locale.US).contains("split_config") ||
                file.name.lowercase(Locale.US).startsWith("config.")
            val isNamedBase = file.name.lowercase(Locale.US).endsWith("_base.apk") ||
                file.name.equals("base.apk", ignoreCase = true)
            val pkgInfo = getArchivePackageInfo(pm, file)
            val hasAppInfo = pkgInfo?.applicationInfo != null
            val score = (if (hasAppInfo) 100 else 0) +
                (if (isNamedBase) 40 else 0) +
                (if (hasDex) 30 else 0) +
                (if (!isSplitByName) 20 else -30)
            file to score
        }
        return candidates.maxByOrNull { it.second }?.first ?: apks.maxByOrNull { it.length() } ?: apks.first()
    }

    @Suppress("DEPRECATION")
    private fun getArchivePackageInfo(pm: PackageManager, apkFile: File) = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        }
    }.getOrNull()

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun installApksViaPackageInstaller(context: Context, packageName: String, apkFiles: List<File>) {
        if (apkFiles.isEmpty()) error("Nenhum APK gerado para instalar.")
        val missing = apkFiles.firstOrNull { !it.exists() || it.length() <= 0L }
        if (missing != null) error("Arquivo APK não encontrado (${missing.name}). Gere o APK novamente.")

        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(permIntent) }
            error("Ative 'Permitir desta fonte' (Instalar apps desconhecidos) para o KLEE Driver Injector e toque em '2. Instalar' novamente.")
        }

        try {
            val installer = context.packageManager.packageInstaller
            val totalBytes = apkFiles.sumOf { it.length() }
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setSize(totalBytes)
                setAppPackageName(packageName)
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                val buf = ByteArray(64 * 1024)
                apkFiles.forEachIndexed { idx, file ->
                    session.openWrite("apk_$idx", 0, file.length()).use { out ->
                        FileInputStream(file).use { input ->
                            var n: Int
                            while (input.read(buf).also { n = it } > 0) {
                                out.write(buf, 0, n)
                            }
                        }
                        session.fsync(out)
                    }
                }
                val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
                    action = InstallResultReceiver.ACTION_INSTALL_RESULT
                    putExtra(InstallResultReceiver.EXTRA_TARGET_PKG, packageName)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
                session.commit(pendingIntent.intentSender)
            }
        } catch (piErr: Throwable) {
            // For single-APK installs, fall back to direct FileProvider ACTION_VIEW installer
            if (apkFiles.size == 1) {
                val apkUri = androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFiles.first()
                )
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(viewIntent)
            } else {
                throw piErr
            }
        }
    }

    fun detectInstalledPackages(context: Context, packages: Collection<String>): Set<String> {
        val pm = context.packageManager
        val installed = linkedSetOf<String>()
        for (pkg in packages) {
            val present = runCatching { pm.getApplicationInfo(pkg, 0) != null }.getOrDefault(false)
            if (present) installed.add(pkg)
        }
        return installed
    }

    fun uninstallViaPackageInstaller(context: Context, packageName: String) {
        val installer = context.packageManager.packageInstaller
        val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
            action = InstallResultReceiver.ACTION_UNINSTALL_RESULT
            putExtra(InstallResultReceiver.EXTRA_TARGET_PKG, packageName)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val reqCode = (packageName.hashCode() and 0x7FFFFFFF)
        val pendingIntent = PendingIntent.getBroadcast(context, reqCode, callbackIntent, flags)
        installer.uninstall(packageName, pendingIntent.intentSender)
    }

    fun createUninstallIntent(packageName: String): Intent =
        Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun createAppSettingsIntent(packageName: String): Intent =
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildAdbAngleCommand(packageName: String, enable: Boolean): String {
        return if (enable) {
            "adb shell settings put global angle_gl_driver_selection_pkgs $packageName && adb shell settings put global angle_gl_driver_selection_values angle"
        } else {
            "adb shell settings delete global angle_gl_driver_selection_pkgs && adb shell settings delete global angle_gl_driver_selection_values"
        }
    }

    private fun copyApksToDownloads(context: Context, packageName: String, files: List<File>): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/KLEE-Driver-Injector/$packageName"
            val resolver = context.contentResolver
            files.forEach { file ->
                runCatching {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        resolver.openOutputStream(uri)?.use { out ->
                            file.inputStream().use { it.copyTo(out) }
                        }
                    }
                }
            }
            return "Download/KLEE-Driver-Injector/$packageName/"
        }
        return files.first().parentFile?.absolutePath ?: ""
    }

    // ---------- Root & Shizuku ANGLE, Silent Install, Launch & Verifier ----------

    fun applyAnglePrivileged(
        packageName: String,
        enable: Boolean,
        shell: RootShell,
        shizuku: ShizukuBridge? = null
    ): String {
        require(packageName.matches(PKG_REGEX))
        val runner: ((String) -> ShellOutput)? = when {
            shell.rootCheck() -> shell::runRoot
            shizuku?.isReady() == true -> shizuku::runCommand
            else -> null
        }
        if (runner == null) return "Sem Root/Shizuku (use ADB ou Opções do Desenvolvedor para ANGLE)"
        val modeTag = if (shell.rootCheck()) "Root" else "Shizuku"

        val cur = runner(
            "printf '%s\\n%s\\n' \"\$(settings get global angle_gl_driver_selection_pkgs 2>/dev/null)\" \"\$(settings get global angle_gl_driver_selection_values 2>/dev/null)\""
        ).stdout
        val pkgsRaw = cur.getOrNull(0)?.trim().orEmpty().takeIf { it != "null" }.orEmpty()
        val valsRaw = cur.getOrNull(1)?.trim().orEmpty().takeIf { it != "null" }.orEmpty()

        val pkgsList = pkgsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val valsList = valsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        while (valsList.size < pkgsList.size) valsList.add("default")

        val idx = pkgsList.indexOf(packageName)
        if (enable) {
            if (idx >= 0) valsList[idx] = "angle"
            else {
                pkgsList.add(packageName)
                valsList.add("angle")
            }
        } else if (idx >= 0) {
            pkgsList.removeAt(idx)
            if (idx < valsList.size) valsList.removeAt(idx)
        }

        val cmd = if (pkgsList.isEmpty()) {
            "settings delete global angle_gl_driver_selection_pkgs 2>/dev/null; settings delete global angle_gl_driver_selection_values 2>/dev/null; echo OK"
        } else {
            val newPkgs = pkgsList.joinToString(",")
            val newVals = valsList.take(pkgsList.size).joinToString(",")
            "settings put global angle_gl_driver_selection_pkgs '$newPkgs' && settings put global angle_gl_driver_selection_values '$newVals' && echo OK"
        }
        val r = runner(cmd)
        return if (r.success) {
            if (enable) "OK ANGLE ativado para $packageName via $modeTag" else "OK ANGLE desativado para $packageName via $modeTag"
        } else {
            "Erro ANGLE ($modeTag): ${r.combinedOutput()}"
        }
    }

    fun installApksViaPrivileged(
        packageName: String,
        apkFiles: List<File>,
        uninstallFirst: Boolean,
        shell: RootShell,
        shizuku: ShizukuBridge?
    ): String {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (apkFiles.isEmpty()) error("Nenhum APK para instalar.")
        val useRoot = shell.rootCheck()
        val runner: (String) -> ShellOutput = when {
            useRoot -> shell::runRoot
            shizuku?.isReady() == true -> shizuku::runCommand
            else -> error("Root ou Shizuku necessário para instalação silenciosa.")
        }
        val modeTag = if (useRoot) "Root" else "Shizuku"
        val res = installRemoteApkPathsViaRunner(packageName, apkFiles.map { it.absolutePath }, uninstallFirst, runner)
        return if (res.success) {
            "OK $packageName instalado (${apkFiles.size} APK(s)) via $modeTag!"
        } else {
            "Erro na instalação via $modeTag: ${res.combinedOutput()}"
        }
    }

    fun launchAppClean(
        context: Context,
        packageName: String,
        shell: RootShell,
        shizuku: ShizukuBridge? = null
    ): String {
        if (shell.rootCheck()) {
            val r = shell.runRoot(
                "am force-stop '$packageName' && sleep 0.35 && monkey -p '$packageName' -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 && echo OK"
            )
            if (r.success) return "OK $packageName reiniciado e aberto via Root"
        } else if (shizuku?.isReady() == true) {
            val r = shizuku.runCommand(
                "am force-stop '$packageName' && sleep 0.35 && monkey -p '$packageName' -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 && echo OK"
            )
            if (r.success) return "OK $packageName reiniciado e aberto via Shizuku"
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return "Erro: app $packageName não encontrado para abrir."
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return "OK $packageName aberto"
    }

    fun verifyAppDriver(
        packageName: String,
        appLabel: String,
        driver: VulkanDriverPackage?,
        shell: RootShell,
        shizuku: ShizukuBridge? = null
    ): VulkanVerificationResult {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val drvName = driver?.name ?: "Padrão do Sistema"
        val useRoot = shell.rootCheck()
        val useShizuku = !useRoot && (shizuku?.isReady() == true)

        if (!useRoot && !useShizuku) {
            return VulkanVerificationResult(
                packageName = packageName,
                appLabel = appLabel,
                driverName = drvName,
                status = VulkanLoadStatus.APP_NOT_RUNNING,
                summary = "Verificação ao vivo requer Root ou Shizuku. Sem ambos, confirme pelo Toast 'KLEE Driver: ...' ou no Vulkan Caps Viewer.",
                timestamp = ts
            )
        }

        val runner: (String) -> ShellOutput = if (useRoot) shell::runReadOnly else shizuku!!::runCommand

        val script = buildString {
            append("( ")
            append("pids=\$(pidof '$packageName' 2>/dev/null); ")
            append("if [ -z \"\$pids\" ]; then ")
            append("  pids=\$(ps -A -o PID,NAME 2>/dev/null | awk -v pkg='$packageName' '\$2 == pkg || index(\$2, pkg \":\") == 1 {printf \"%s \", \$1}'); ")
            append("fi; ")
            append("main_pid=\$(printf '%s' \"\$pids\" | awk '{print \$1}'); ")
            append("printf 'PID|%s\\n' \"\$main_pid\"; ")
            if (useRoot) {
                append("if [ -r '/data/user/0/$packageName/files/klee_adrenotools/boot_trace.txt' ]; then ")
                append("  tail -n 40 '/data/user/0/$packageName/files/klee_adrenotools/boot_trace.txt' 2>/dev/null | sed 's/^/TRACE|/'; ")
                append("fi; ")
            }
            append("if [ -n \"\$pids\" ]; then ")
            if (useRoot) {
                append("  cnt=0; ")
                append("  for p in \$pids; do ")
                append("    [ -r \"/proc/\$p/maps\" ] || continue; ")
                append("    grep -iE 'vulkan|panvk|panfrost|turnip|freedreno|mali|adreno|angle|klee_adrenotools|klee_vk_bridge|libhook_impl|libmain_hook|memfd' \"/proc/\$p/maps\" 2>/dev/null | ")
                append("      awk 'NF>=6 { key=\$5\"|\"\$6; if (!seen[key]++) printf \"MAP|%s|%s\\n\", \$5, \$6 }'; ")
                append("    cnt=\$((cnt + 1)); [ \"\$cnt\" -ge 3 ] && break; ")
                append("  done; ")
            }
            append("  if [ -n \"\$main_pid\" ]; then ")
            append("    logcat -d -t 3000 --pid=\"\$main_pid\" 2>/dev/null | ")
            append("      grep -iE 'KLEE-Bootstrap|KLEE-Bridge|KLEE-Hooks|hook_impl|adrenotools|vulkan|panvk|panfrost|turnip|mesa|dlopen|angle|avc|denied|fatal|sigsegv|sigabrt|VK_ERROR|setenv' | ")
            append("      tail -n 40 | sed 's/^/LOG|/'; ")
            append("  fi; ")
            append("else ")
            append("  logcat -b crash -d -t 200 2>/dev/null | ")
            append("    awk -v pkg='$packageName' 'BEGIN { keep=0; buf=\"\"; last=\"\" } ")
            append("      /FATAL EXCEPTION:|\\*\\*\\* \\*\\*\\* \\*\\*\\*/ { if (keep && buf != \"\") last = buf; buf = \$0 \"\\n\"; keep = 0; next } ")
            append("      { buf = buf \$0 \"\\n\"; if (index(\$0, pkg) > 0) keep = 1 } ")
            append("      END { if (keep && buf != \"\") last = buf; printf \"%s\", last }' | ")
            append("    tail -n 35 | sed 's/^/GLOG|/'; ")
            append("fi ")
            append(")")
        }

        val r = runner(script)
        var pid: Int? = null
        val mapped = mutableListOf<String>()
        val seen = linkedSetOf<String>()
        val logs = mutableListOf<String>()
        r.stdout.forEach { line ->
            when {
                line.startsWith("PID|") -> pid = line.removePrefix("PID|").trim().toIntOrNull()
                line.startsWith("MAP|") -> {
                    val rest = line.removePrefix("MAP|")
                    val sep = rest.indexOf('|')
                    if (sep > 0) {
                        val path = rest.substring(sep + 1).trim()
                        if (seen.add(path)) mapped.add(path)
                    }
                }
                line.startsWith("TRACE|") -> logs.add(line.removePrefix("TRACE|").trim())
                line.startsWith("LOG|") -> logs.add(line.removePrefix("LOG|").trim())
                line.startsWith("GLOG|") -> logs.add(line.removePrefix("GLOG|").trim())
            }
        }
        val combinedLogs = logs.distinct().takeLast(60)
        val angleLoaded = mapped.any {
            val l = it.lowercase(Locale.US)
            l.contains("libegl_angle") || l.contains("libglesv2_angle")
        } || combinedLogs.any { it.contains("ANGLE", true) && it.contains("libEGL_angle", true) }

        val logConfirmedCustom = combinedLogs.any { log ->
            log.contains("KLEE AdrenoTools ACTIVE", true) ||
                log.contains("adrenotools_open_libvulkan SUCCEEDED", true) ||
                log.contains("KLEE AdrenoTools pipeline ACTIVE", true)
        }
        val adrenoActive = mapped.any {
            val l = it.lowercase(Locale.US)
            l.contains("klee_adrenotools/driver/") || l.contains("libvulkan_panfrost") || l.contains("libvulkan_freedreno") || l.contains("turnip") ||
                (driver != null && l.contains(driver.primaryLibName.lowercase(Locale.US))) ||
                (l.contains("libhook_impl") && logConfirmedCustom)
        } || logConfirmedCustom

        val hasStockVulkan = mapped.any {
            val n = it.substringAfterLast('/').lowercase(Locale.US)
            n.startsWith("vulkan.") && n.endsWith(".so")
        }
        val hasCrash = combinedLogs.any {
            it.contains("FATAL EXCEPTION", true) || it.contains("Fatal signal", true) ||
                it.contains("adrenotools_open_libvulkan FAILED", true) || it.contains("SIGSEGV", true)
        }

        val viaTag = if (useRoot) "Root" else "Shizuku"
        val status: VulkanLoadStatus
        val summary: String
        when {
            pid == null && hasCrash -> {
                status = VulkanLoadStatus.ERROR_DETECTED
                summary = "$appLabel fechou/crashou ao abrir ($viaTag). Confira o log abaixo (verifique se possui Anti-Tamper)."
            }
            pid == null -> {
                status = VulkanLoadStatus.APP_NOT_RUNNING
                summary = "$appLabel não está rodando no momento. Abra o app primeiro e toque em Verificar."
            }
            adrenoActive -> {
                status = VulkanLoadStatus.LOADED_CUSTOM
                summary = "Driver '$drvName' CARREGADO via AdrenoTools (PID $pid · $viaTag)${if (angleLoaded) " + ANGLE" else ""}!"
            }
            hasCrash -> {
                status = VulkanLoadStatus.ERROR_DETECTED
                summary = "Erro detectado no processo $appLabel (PID $pid · $viaTag). Veja o logcat abaixo."
            }
            hasStockVulkan -> {
                status = VulkanLoadStatus.LOADED_STOCK
                summary = "Driver Vulkan padrão do sistema ativo (PID $pid)${if (angleLoaded) " + ANGLE" else ""}."
            }
            else -> {
                status = VulkanLoadStatus.VULKAN_NOT_MAPPED
                summary = if (useShizuku) {
                    "$appLabel está rodando (PID $pid · Shizuku), sem log KLEE-Bootstrap ainda (verifique se o APK injetado está instalado)."
                } else {
                    "$appLabel (PID $pid) ainda não mapeou Vulkan${if (angleLoaded) " (ANGLE ativo)" else ""}."
                }
            }
        }

        return VulkanVerificationResult(
            packageName = packageName,
            appLabel = appLabel,
            driverName = drvName,
            status = status,
            pid = pid,
            matchedMaps = mapped,
            angleLoaded = angleLoaded,
            relevantLogcat = combinedLogs,
            summary = summary,
            timestamp = ts
        )
    }

    // ---------- Diagnostic Report Builder ----------

    fun buildDiagnosticReport(
        status: DeviceSystemStatus,
        drivers: List<VulkanDriverPackage>,
        rules: List<AppDriverRule>,
        patchedPackages: Set<String>,
        lastProbe: AdrenoToolsProbeResult?,
        lastVerification: VulkanVerificationResult?,
        logs: List<ActionLogEntry>
    ): String = buildString {
        appendLine("=== KLEE Driver Injector v1.4.1 - Relatório de Diagnóstico ===")
        appendLine("Dispositivo: ${status.deviceModel} (${status.hardwareSoc})")
        appendLine("Sistema: ${status.androidVersion}")
        appendLine("Modo: ${status.rootDetail}")
        appendLine("Shizuku: binder=${status.shizukuAlive}, autorizado=${status.shizukuGranted}, uid=${status.shizukuUid}")
        if (status.hasRoot || status.hasShizuku) {
            appendLine("Props: ro.hardware.vulkan=${status.roHardwareVulkan.ifBlank { "(vazio)" }} · ro.hardware.egl=${status.roHardwareEgl.ifBlank { "(vazio)" }}")
            appendLine("ANGLE global: ${status.angleAppsSummary}")
        }
        appendLine()
        appendLine("--- Drivers Vulkan Importados (${drivers.size}) ---")
        if (drivers.isEmpty()) appendLine("(nenhum)")
        drivers.forEach { d ->
            appendLine("  ${d.name} (${d.version}) · ${d.primaryLibName} · ${d.sizeBytes / 1024} KB · autor=${d.author}")
        }
        if (lastProbe != null) {
            appendLine()
            appendLine("--- Último Teste Nativo AdrenoTools (${lastProbe.driverLabel}) ---")
            if (lastProbe.success) {
                appendLine("  OK: GPU=${lastProbe.deviceName} · Vulkan ${lastProbe.apiVersion} · ${lastProbe.driverName} (${lastProbe.driverInfo}) · ${lastProbe.extensionCount} exts em ${lastProbe.elapsedMs}ms")
            } else {
                appendLine("  ERRO: ${lastProbe.error}")
            }
        }
        appendLine()
        appendLine("--- Apps Configurados (${rules.size}) ---")
        rules.forEach { r ->
            val pTag = if (patchedPackages.contains(r.packageName)) " [INJETADO]" else ""
            val api = AppGraphicsApiDetector.getCached(r.packageName)
            val aTag = api?.let { " [API: ${it.kind.shortLabel}${if (it.runtimeConfirmed) " ✓" else ""}]" }.orEmpty()
            val tTag = if (api?.antiTamperWarning != null) " [ANTI-TAMPER]" else ""
            val sTag = if (r.preserveOriginalSignature) {
                if (r.originalSigSha256.isNotBlank()) " [ORIG-SIG: ${r.originalSigSha256.take(17)}...]" else " [ORIG-SIG: ON]"
            } else ""
            val eTag = if (r.envVars.isNotEmpty()) " [ENV: ${r.envVars.entries.joinToString(",") { "${it.key}=${it.value}" }}]" else ""
            appendLine("  ${r.appLabel} (${r.packageName})$pTag$aTag$tTag$sTag$eTag: driver=${r.vulkanDriverId}, angle=${r.forceVulkanAngle}")
        }
        if (lastVerification != null) {
            appendLine()
            appendLine("--- Última Verificação (${lastVerification.appLabel} · ${lastVerification.timestamp}) ---")
            appendLine("  Status: ${lastVerification.status} · PID=${lastVerification.pid ?: "n/a"} · ANGLE=${lastVerification.angleLoaded}")
            appendLine("  Resumo: ${lastVerification.summary}")
            lastVerification.matchedMaps.forEach { appendLine("  MAP: $it") }
            lastVerification.relevantLogcat.forEach { appendLine("  LOG: $it") }
        }
        appendLine()
        appendLine("--- Histórico de Ações (${logs.size}) ---")
        logs.forEach { l ->
            appendLine("[${if (l.isError) "ERR" else "OK "} ${l.timestamp}] ${l.action} => ${l.detail}")
        }
        appendLine("=== FIM DO LOG KLEE DRIVER INJECTOR v1.4.1 ===")
    }

    // ---------- Internal Privileged Install Helpers (Root & Shizuku) ----------

    private fun installApkSetViaRoot(
        packageName: String,
        apkFiles: List<File>,
        uninstallFirst: Boolean,
        shell: RootShell
    ): ShellOutput = installRemoteApkPathsViaRunner(packageName, apkFiles.map { it.absolutePath }, uninstallFirst, shell::runRoot)

    private fun installRemoteApkPathsViaRoot(
        packageName: String,
        apkPaths: List<String>,
        uninstallFirst: Boolean,
        shell: RootShell
    ): ShellOutput = installRemoteApkPathsViaRunner(packageName, apkPaths, uninstallFirst, shell::runRoot)

    private fun installRemoteApkPathsViaRunner(
        packageName: String,
        apkPaths: List<String>,
        uninstallFirst: Boolean,
        runner: (String) -> ShellOutput
    ): ShellOutput {
        val stageDir = "/data/local/tmp/klee_di_install_$packageName"
        val script = buildString {
            append("( ")
            append("rm -rf '$stageDir' && mkdir -p '$stageDir' && ")
            apkPaths.forEachIndexed { idx, p ->
                val baseName = "apk_${idx}_${p.substringAfterLast('/')}"
                append("cp -f '$p' '$stageDir/$baseName' || { echo 'STAGE_COPY_FAILED'; exit 2; }; ")
            }
            append("chmod 755 '$stageDir' && chmod 644 '$stageDir'/*.apk && ")
            if (uninstallFirst) {
                append("pm uninstall '$packageName' >/dev/null 2>&1 || true; ")
            }
            append("total=0; for f in '$stageDir'/*.apk; do sz=\$(stat -c '%s' \"\$f\"); total=\$((total + sz)); done; ")
            append("sess=\$(pm install-create -r -g -S \"\$total\" 2>&1 | sed -n 's/.*\\[\\([0-9]*\\)\\].*/\\1/p'); ")
            append("[ -n \"\$sess\" ] || { echo 'SESSION_CREATE_FAILED'; rm -rf '$stageDir'; exit 3; }; ")
            append("i=0; for f in '$stageDir'/*.apk; do ")
            append("  sz=\$(stat -c '%s' \"\$f\"); ")
            append("  pm install-write -S \"\$sz\" \"\$sess\" \"split_\$i.apk\" \"\$f\" >/dev/null || { pm install-abandon \"\$sess\" 2>/dev/null; rm -rf '$stageDir'; echo 'WRITE_FAILED'; exit 4; }; ")
            append("  i=\$((i + 1)); ")
            append("done; ")
            append("out=\$(pm install-commit \"\$sess\" 2>&1); rc=\$?; ")
            append("rm -rf '$stageDir'; ")
            append("echo \"\$out\"; exit \$rc )")
        }
        return runner(script)
    }
}
