package dev.klee.driverinjector

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

data class GameDataVaultStatus(
    val packageName: String,
    val hasVaultData: Boolean = false,
    val hasDataFolder: Boolean = false,
    val hasObbFolder: Boolean = false,
    val hasMediaFolder: Boolean = false,
    val hasInternalRootData: Boolean = false,
    val totalBytes: Long = 0L,
    val vaultPath: String = ""
) {
    fun summaryLabel(): String {
        val parts = buildList {
            if (hasDataFolder) add("Data")
            if (hasObbFolder) add("OBB")
            if (hasMediaFolder) add("Media")
            if (hasInternalRootData) add("Interno")
        }
        val sizeStr = when {
            totalBytes >= 1024L * 1024L * 1024L -> String.format("%.2f GB", totalBytes / (1024.0 * 1024.0 * 1024.0))
            totalBytes >= 1024L * 1024L -> String.format("%.1f MB", totalBytes / (1024.0 * 1024.0))
            totalBytes > 0L -> "${totalBytes / 1024L} KB"
            else -> ""
        }
        val items = if (parts.isEmpty()) "Dados" else parts.joinToString(" + ")
        return if (sizeStr.isNotEmpty()) "$items ($sizeStr)" else items
    }
}

data class VaultOperationResult(
    val success: Boolean,
    val movedCount: Int,
    val message: String,
    val needsAllFilesPermission: Boolean = false,
    val restrictedFolders: List<String> = emptyList()
)

/**
 * Protects large game data (Android/data, Android/obb, Android/media, and internal /data/user/0 on Root)
 * by atomically moving them into a dedicated Safe Vault folder before uninstalling the original APK
 * and moving them straight back after installing the patched APK — so users never have to re-download
 * gigabytes of game assets!
 */
object GameDataVault {

    private const val VAULT_DIR_NAME = "KLEE_GameData_Vault"
    private const val ROOT_EXT_BASE = "/data/media/0"
    private const val ROOT_VAULT_EXT_BASE = "/data/media/0/$VAULT_DIR_NAME"
    private const val ROOT_VAULT_INT_BASE = "/data/local/tmp/klee_injector/data_vault"
    private val PKG_REGEX = Regex("^[a-zA-Z0-9._]+$")

    private fun externalStorageRoot(): File = Environment.getExternalStorageDirectory()

    fun vaultDirFor(packageName: String): File =
        File(File(externalStorageRoot(), VAULT_DIR_NAME), packageName)

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    fun openAllFilesAccessSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
        }
    }

    fun inspectVaultStatus(packageName: String, hasRoot: Boolean, shell: RootShell): GameDataVaultStatus {
        if (!packageName.matches(PKG_REGEX)) return GameDataVaultStatus(packageName)
        if (hasRoot && shell.rootCheck()) {
            val cmd = """
                V="$ROOT_VAULT_EXT_BASE/$packageName"
                VI="$ROOT_VAULT_INT_BASE/$packageName/internal"
                [ -d "${'$'}V/data" ] && echo "HAS_DATA"
                [ -d "${'$'}V/obb" ] && echo "HAS_OBB"
                [ -d "${'$'}V/media" ] && echo "HAS_MEDIA"
                [ -d "${'$'}VI" ] && echo "HAS_INT"
                BYTES=0
                if [ -d "${'$'}V" ]; then
                  KB=$(du -sk "${'$'}V" 2>/dev/null | awk '{print $1}')
                  BYTES=$((BYTES + ${'$'}{KB:-0} * 1024))
                fi
                if [ -d "${'$'}VI" ]; then
                  KB2=$(du -sk "${'$'}VI" 2>/dev/null | awk '{print $1}')
                  BYTES=$((BYTES + ${'$'}{KB2:-0} * 1024))
                fi
                echo "BYTES=${'$'}BYTES"
            """.trimIndent()
            val out = shell.runRoot(cmd).stdout.joinToString("\n")
            val hasData = out.contains("HAS_DATA")
            val hasObb = out.contains("HAS_OBB")
            val hasMedia = out.contains("HAS_MEDIA")
            val hasInt = out.contains("HAS_INT")
            val bytes = Regex("BYTES=(\\d+)").find(out)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            return GameDataVaultStatus(
                packageName = packageName,
                hasVaultData = hasData || hasObb || hasMedia || hasInt,
                hasDataFolder = hasData,
                hasObbFolder = hasObb,
                hasMediaFolder = hasMedia,
                hasInternalRootData = hasInt,
                totalBytes = bytes,
                vaultPath = "$VAULT_DIR_NAME/$packageName"
            )
        } else {
            val vDir = vaultDirFor(packageName)
            val dataDir = File(vDir, "data")
            val obbDir = File(vDir, "obb")
            val mediaDir = File(vDir, "media")
            val hasData = dataDir.isDirectory && (dataDir.list()?.isNotEmpty() == true)
            val hasObb = obbDir.isDirectory && (obbDir.list()?.isNotEmpty() == true)
            val hasMedia = mediaDir.isDirectory && (mediaDir.list()?.isNotEmpty() == true)
            val any = hasData || hasObb || hasMedia
            val bytes = if (any) quickDirSize(vDir, maxDepth = 4) else 0L
            return GameDataVaultStatus(
                packageName = packageName,
                hasVaultData = any,
                hasDataFolder = hasData,
                hasObbFolder = hasObb,
                hasMediaFolder = hasMedia,
                hasInternalRootData = false,
                totalBytes = bytes,
                vaultPath = "$VAULT_DIR_NAME/$packageName"
            )
        }
    }

    fun inspectAllVaults(packages: Collection<String>, hasRoot: Boolean, shell: RootShell): Map<String, GameDataVaultStatus> {
        val result = linkedMapOf<String, GameDataVaultStatus>()
        for (pkg in packages) {
            val st = inspectVaultStatus(pkg, hasRoot, shell)
            if (st.hasVaultData) {
                result[pkg] = st
            }
        }
        return result
    }

    // =========================================================================
    // ROOT MODE: Atomic Backup & Restore (External Data/OBB/Media + Internal /data/user/0)
    // =========================================================================

    fun backupGameDataRoot(packageName: String, shell: RootShell): VaultOperationResult {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!shell.rootCheck()) return VaultOperationResult(false, 0, "Root indisponível.")

        val script = """
            set -e
            PKG='$packageName'
            VEXT="$ROOT_VAULT_EXT_BASE/${'$'}PKG"
            VINT="$ROOT_VAULT_INT_BASE/${'$'}PKG"
            mkdir -p "${'$'}VEXT" "${'$'}VINT"
            MOVED=0
            LABELS=""

            for SUB in data obb media; do
              SRC="$ROOT_EXT_BASE/Android/${'$'}SUB/${'$'}PKG"
              DST="${'$'}VEXT/${'$'}SUB"
              if [ -d "${'$'}SRC" ] && [ -n "$(ls -A "${'$'}SRC" 2>/dev/null)" ]; then
                if [ ! -e "${'$'}DST" ]; then
                  mv "${'$'}SRC" "${'$'}DST"
                  MOVED=$((MOVED + 1))
                  LABELS="${'$'}LABELS ${'$'}SUB"
                else
                  echo "SKIP_EXISTING:${'$'}SUB"
                fi
              fi
            done

            if [ -d "/data/user/0/${'$'}PKG" ] && [ ! -e "${'$'}VINT/internal" ]; then
              mkdir -p "${'$'}VINT/internal"
              # Move internal app data (saves, logins, configs) while skipping empty cache
              for item in "/data/user/0/${'$'}PKG"/*; do
                [ -e "${'$'}item" ] || continue
                base="$(basename "${'$'}item")"
                case "${'$'}base" in
                  cache|code_cache|no_backup) continue ;;
                esac
                mv "${'$'}item" "${'$'}VINT/internal/" 2>/dev/null || cp -a "${'$'}item" "${'$'}VINT/internal/" 2>/dev/null || true
              done
              if [ -n "$(ls -A "${'$'}VINT/internal" 2>/dev/null)" ]; then
                MOVED=$((MOVED + 1))
                LABELS="${'$'}LABELS internal"
              else
                rmdir "${'$'}VINT/internal" 2>/dev/null || true
              fi
            fi

            echo "MOVED=${'$'}MOVED"
            echo "LABELS=${'$'}LABELS"
        """.trimIndent()

        val res = shell.runRoot(script)
        val out = res.combinedOutput()
        val moved = Regex("MOVED=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val labels = Regex("LABELS=([^\\n]*)").find(out)?.groupValues?.get(1)?.trim().orEmpty()
        return if (res.success) {
            val msg = if (moved > 0) {
                "Dados protegidos no Cofre ($VAULT_DIR_NAME/$packageName: $labels)!"
            } else {
                "Nenhum dado externo/interno extra encontrado para mover (ou já protegido no Cofre)."
            }
            VaultOperationResult(true, moved, msg)
        } else {
            VaultOperationResult(false, moved, "Aviso ao mover dados (Root): $out")
        }
    }

    fun restoreGameDataRoot(packageName: String, shell: RootShell): VaultOperationResult {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!shell.rootCheck()) return VaultOperationResult(false, 0, "Root indisponível.")

        val script = """
            set -e
            PKG='$packageName'
            VEXT="$ROOT_VAULT_EXT_BASE/${'$'}PKG"
            VINT="$ROOT_VAULT_INT_BASE/${'$'}PKG/internal"
            RESTORED=0
            LABELS=""

            APP_UID=$(stat -c '%u' "/data/user/0/${'$'}PKG" 2>/dev/null || dumpsys package "${'$'}PKG" 2>/dev/null | grep -m1 -oE 'userId=[0-9]+' | cut -d= -f2 || true)

            for SUB in data obb media; do
              SRC="${'$'}VEXT/${'$'}SUB"
              DST="$ROOT_EXT_BASE/Android/${'$'}SUB/${'$'}PKG"
              if [ -d "${'$'}SRC" ]; then
                mkdir -p "$ROOT_EXT_BASE/Android/${'$'}SUB"
                if [ -d "${'$'}DST" ]; then
                  rmdir "${'$'}DST" 2>/dev/null || true
                fi
                if [ ! -e "${'$'}DST" ]; then
                  mv "${'$'}SRC" "${'$'}DST"
                else
                  cp -af "${'$'}SRC"/. "${'$'}DST"/
                  rm -rf "${'$'}SRC"
                fi
                if [ -n "${'$'}APP_UID" ]; then
                  chown -R "${'$'}APP_UID:1023" "${'$'}DST" 2>/dev/null || chown -R "${'$'}APP_UID:${'$'}APP_UID" "${'$'}DST" 2>/dev/null || true
                fi
                chmod -R u+rwX,g+rwX "${'$'}DST" 2>/dev/null || true
                restorecon -RF "${'$'}DST" 2>/dev/null || true
                RESTORED=$((RESTORED + 1))
                LABELS="${'$'}LABELS ${'$'}SUB"
              fi
            done
            rmdir "${'$'}VEXT" 2>/dev/null || true

            if [ -d "${'$'}VINT" ] && [ -d "/data/user/0/${'$'}PKG" ]; then
              for item in "${'$'}VINT"/*; do
                [ -e "${'$'}item" ] || continue
                base="$(basename "${'$'}item")"
                rm -rf "/data/user/0/${'$'}PKG/${'$'}base" 2>/dev/null || true
                mv "${'$'}item" "/data/user/0/${'$'}PKG/${'$'}base" 2>/dev/null || cp -af "${'$'}item" "/data/user/0/${'$'}PKG/${'$'}base"
              done
              if [ -n "${'$'}APP_UID" ]; then
                chown -R "${'$'}APP_UID:${'$'}APP_UID" "/data/user/0/${'$'}PKG" 2>/dev/null || true
              fi
              restorecon -RF "/data/user/0/${'$'}PKG" 2>/dev/null || true
              rm -rf "$ROOT_VAULT_INT_BASE/${'$'}PKG" 2>/dev/null || true
              RESTORED=$((RESTORED + 1))
              LABELS="${'$'}LABELS internal"
            fi

            echo "RESTORED=${'$'}RESTORED"
            echo "LABELS=${'$'}LABELS"
        """.trimIndent()

        val res = shell.runRoot(script)
        val out = res.combinedOutput()
        val restored = Regex("RESTORED=(\\d+)").find(out)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val labels = Regex("LABELS=([^\\n]*)").find(out)?.groupValues?.get(1)?.trim().orEmpty()
        return if (res.success) {
            val msg = if (restored > 0) {
                "Dados realocados automaticamente ($labels)!"
            } else {
                "Nenhum dado pendente no Cofre."
            }
            VaultOperationResult(true, restored, msg)
        } else {
            VaultOperationResult(false, restored, "Aviso ao realocar dados (Root): $out")
        }
    }

    // =========================================================================
    // NO-ROOT MODE: Atomic External Data / OBB / Media Move & Auto-Restore
    // =========================================================================

    fun backupGameDataNoRoot(packageName: String): VaultOperationResult {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!hasAllFilesAccess()) {
            return VaultOperationResult(
                success = false,
                movedCount = 0,
                message = "Ative 'Acesso a todos os arquivos' para o KLEE mover os dados (OBB/Data/Media) do jogo para o Cofre antes de desinstalar.",
                needsAllFilesPermission = true
            )
        }

        val storage = externalStorageRoot()
        val vaultDir = vaultDirFor(packageName).apply { mkdirs() }
        var moved = 0
        val movedLabels = mutableListOf<String>()
        val restricted = mutableListOf<String>()

        for (sub in listOf("data", "obb", "media")) {
            val src = File(storage, "Android/$sub/$packageName")
            val dst = File(vaultDir, sub)
            if (dst.exists() && (dst.list()?.isNotEmpty() == true)) {
                // Already safely protected in vault — never overwrite!
                movedLabels.add("$sub (já no cofre)")
                continue
            }
            if (!src.exists()) continue
            val entries = src.list()
            if (entries == null) {
                // Android 11+ FUSE blocked direct read/move of Android/data or Android/obb
                restricted.add("Android/$sub/$packageName")
                continue
            }
            if (entries.isEmpty()) continue

            dst.parentFile?.mkdirs()
            val ok = atomicMoveDirectory(src, dst)
            if (ok) {
                moved++
                movedLabels.add(sub)
            } else {
                restricted.add("Android/$sub/$packageName")
            }
        }

        // Clean empty vault dir if nothing ended up there
        if (vaultDir.list()?.isEmpty() == true) vaultDir.delete()

        return when {
            moved > 0 && restricted.isEmpty() -> VaultOperationResult(
                success = true,
                movedCount = moved,
                message = "Dados protegidos no Cofre ($VAULT_DIR_NAME/$packageName: ${movedLabels.joinToString(" + ")})!"
            )
            moved > 0 && restricted.isNotEmpty() -> VaultOperationResult(
                success = true,
                movedCount = moved,
                message = "Cofre salvou ${movedLabels.joinToString(" + ")}. Aviso: Android restringiu acesso sem Root em ${restricted.joinToString(", ")}.",
                restrictedFolders = restricted
            )
            restricted.isNotEmpty() -> VaultOperationResult(
                success = false,
                movedCount = 0,
                message = "Android bloqueou acesso direto sem Root a ${restricted.joinToString(", ")}. Renomeie essas pastas manualmente no Gerenciador de Arquivos (ex: adicione '_bak') antes de desinstalar ou use Root!",
                restrictedFolders = restricted
            )
            movedLabels.isNotEmpty() -> VaultOperationResult(
                success = true,
                movedCount = 0,
                message = "Dados já estavam protegidos no Cofre (${movedLabels.joinToString(" + ")})!"
            )
            else -> VaultOperationResult(
                success = true,
                movedCount = 0,
                message = "Nenhuma pasta de dados/OBB encontrada em Android/{data,obb,media}/$packageName."
            )
        }
    }

    fun restoreGameDataNoRoot(packageName: String): VaultOperationResult {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        val vaultDir = vaultDirFor(packageName)
        if (!vaultDir.isDirectory) {
            return VaultOperationResult(true, 0, "Nenhum dado pendente no Cofre para $packageName.")
        }
        if (!hasAllFilesAccess()) {
            return VaultOperationResult(
                success = false,
                movedCount = 0,
                message = "Ative 'Acesso a todos os arquivos' para o KLEE realocar os dados salvos em $VAULT_DIR_NAME/$packageName.",
                needsAllFilesPermission = true
            )
        }

        val storage = externalStorageRoot()
        var restored = 0
        val restoredLabels = mutableListOf<String>()
        val failed = mutableListOf<String>()

        for (sub in listOf("data", "obb", "media")) {
            val src = File(vaultDir, sub)
            if (!src.isDirectory) continue
            val dstParent = File(storage, "Android/$sub").apply { mkdirs() }
            val dst = File(dstParent, packageName)
            if (dst.isDirectory && (dst.list()?.isEmpty() == true)) {
                dst.delete()
            }
            val ok = if (!dst.exists()) {
                atomicMoveDirectory(src, dst)
            } else {
                mergeMoveDirectory(src, dst)
            }
            if (ok) {
                restored++
                restoredLabels.add(sub)
            } else {
                failed.add("Android/$sub/$packageName")
            }
        }

        if (vaultDir.list()?.isEmpty() == true) vaultDir.delete()

        return when {
            restored > 0 && failed.isEmpty() -> VaultOperationResult(
                success = true,
                movedCount = restored,
                message = "Dados do jogo realocados com sucesso (${restoredLabels.joinToString(" + ")})! Nenhum dado precisará ser baixado de novo."
            )
            failed.isNotEmpty() -> VaultOperationResult(
                success = false,
                movedCount = restored,
                message = "Realocado: ${restoredLabels.ifEmpty { listOf("nenhum") }.joinToString(" + ")}. Falha ao mover de volta para ${failed.joinToString(", ")} (seus dados continuam seguros em $VAULT_DIR_NAME/$packageName).",
                restrictedFolders = failed
            )
            else -> VaultOperationResult(true, 0, "Cofre já estava vazio.")
        }
    }

    private fun atomicMoveDirectory(src: File, dst: File): Boolean {
        if (src.renameTo(dst)) return true
        // Fallback: recursive copy + delete (only delete source if copy completes cleanly)
        return runCatching {
            copyDirRecursive(src, dst)
            src.deleteRecursively()
            true
        }.getOrDefault(false)
    }

    private fun mergeMoveDirectory(src: File, dst: File): Boolean {
        return runCatching {
            dst.mkdirs()
            val children = src.listFiles() ?: return false
            for (child in children) {
                val target = File(dst, child.name)
                if (child.isDirectory) {
                    if (!target.exists() && child.renameTo(target)) continue
                    if (!mergeMoveDirectory(child, target)) return false
                } else {
                    if (target.exists()) target.delete()
                    if (!child.renameTo(target)) {
                        child.copyTo(target, overwrite = true)
                        child.delete()
                    }
                }
            }
            src.delete()
            true
        }.getOrDefault(false)
    }

    private fun copyDirRecursive(src: File, dst: File) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { child ->
                copyDirRecursive(child, File(dst, child.name))
            }
        } else {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
        }
    }

    private fun quickDirSize(dir: File, maxDepth: Int): Long {
        if (maxDepth < 0 || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var sum = 0L
        dir.listFiles()?.forEach { f ->
            sum += if (f.isFile) f.length() else quickDirSize(f, maxDepth - 1)
        }
        return sum
    }
}
