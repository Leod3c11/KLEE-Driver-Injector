package dev.klee.driverinjector

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.klee.driverinjector.patcher.ApkPatcherEngine
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NoRootPatchedBundle(
    val packageName: String,
    val appLabel: String,
    val driverTitle: String,
    val apkFiles: List<File>,
    val downloadsHint: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class DeviceSystemStatus(
    val hasRoot: Boolean = false,
    val rootDetail: String = "Não detectado (Modo Sem Root ativo)",
    val proxyHalMounted: Boolean = false,
    val proxyHalDetail: String = "",
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
    val hardwareSoc: String = Build.HARDWARE,
    val roHardwareVulkan: String = "",
    val roHardwareEgl: String = "",
    val angleAvailable: Boolean = true,
    val angleAppsSummary: String = ""
)

object DriverInjectorEngine {

    private const val BACKUP_ROOT = "/data/adb/klee_driver_injector/apk_backups"
    private const val TMP_CFG_ROOT = "/data/local/tmp/klee_adrenotools"
    private const val PROXY_STAGE_DIR = "/dev/klee_vk_stage"
    private const val PROXY_ORIG_DIR = "/dev/klee_vk_orig_hw"
    private val PKG_REGEX = Regex("^[a-zA-Z0-9._]+$")

    private const val NSENTER_RESOLVE_SNIPPET =
        "NSENTER=''; " +
        "for b in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do " +
        "  if [ -x \"\$b\" ] && \"\$b\" nsenter --help >/dev/null 2>&1; then NSENTER=\"\$b nsenter\"; break; fi; " +
        "done; " +
        "if [ -z \"\$NSENTER\" ] && command -v nsenter >/dev/null 2>&1; then NSENTER='nsenter'; fi; " +
        "run_ns() { _p=\"\$1\"; shift; if [ -n \"\$NSENTER\" ]; then \$NSENTER -t \"\$_p\" -m -- \"\$@\"; else \"\$@\"; fi; }; "

    // ---------- System Inspection ----------

    fun inspectSystem(shell: RootShell): DeviceSystemStatus {
        val hasRoot = shell.rootCheck(forceRefresh = true)
        if (!hasRoot) {
            return DeviceSystemStatus(
                hasRoot = false,
                rootDetail = "Sem Root · Modo Sem Root (APK Embutido + PackageInstaller)"
            )
        }
        val r = shell.runReadOnly(
            NSENTER_RESOLVE_SNIPPET +
                "pstat='OFF'; pdet=''; " +
                "if run_ns 1 test -f '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null; then " +
                "  pstat='ON'; " +
                "  pdet=\$(run_ns 1 cat '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null | tr '\\n' ' '); " +
                "fi; " +
                "vkhals=\$(run_ns 1 ls /vendor/lib64/hw/vulkan.*.so /odm/lib64/hw/vulkan.*.so 2>/dev/null | tr '\\n' ' '); " +
                "printf 'SU|%s\\nVK|%s\\nEGL|%s\\nAPKG|%s\\nAVAL|%s\\nPSTAT|%s\\nPDET|%s\\nHALS|%s\\n' " +
                "\"\$(su -v 2>/dev/null || echo Root)\" " +
                "\"\$(getprop ro.hardware.vulkan 2>/dev/null)\" " +
                "\"\$(getprop ro.hardware.egl 2>/dev/null)\" " +
                "\"\$(settings get global angle_gl_driver_selection_pkgs 2>/dev/null)\" " +
                "\"\$(settings get global angle_gl_driver_selection_values 2>/dev/null)\" " +
                "\"\$pstat\" \"\$pdet\" \"\$vkhals\""
        )
        var suVer = "Root Ativo"
        var vkProp = ""
        var eglProp = ""
        var aPkgs = ""
        var aVals = ""
        var proxyOn = false
        var proxyDet = ""
        var vkHals = ""
        r.stdout.forEach { line ->
            when {
                line.startsWith("SU|") -> suVer = line.removePrefix("SU|").trim().ifBlank { "Root Ativo" }
                line.startsWith("VK|") -> vkProp = line.removePrefix("VK|").trim()
                line.startsWith("EGL|") -> eglProp = line.removePrefix("EGL|").trim()
                line.startsWith("APKG|") -> aPkgs = line.removePrefix("APKG|").trim()
                line.startsWith("AVAL|") -> aVals = line.removePrefix("AVAL|").trim()
                line.startsWith("PSTAT|") -> proxyOn = line.removePrefix("PSTAT|").trim() == "ON"
                line.startsWith("PDET|") -> proxyDet = line.removePrefix("PDET|").trim()
                line.startsWith("HALS|") -> vkHals = line.removePrefix("HALS|").trim()
            }
        }
        val angleSummary = if (aPkgs.isBlank() || aPkgs == "null") "(nenhum)" else "$aPkgs -> $aVals"
        val finalProxyDetail = when {
            proxyOn -> "Proxy Vulkan HAL ATIVO ($proxyDet)".trim()
            vkHals.isNotBlank() -> "HAL detectado: $vkHals (pronto para Zero-APK)"
            else -> "Pronto para Zero-APK (Proxy Vulkan HAL)"
        }
        return DeviceSystemStatus(
            hasRoot = true,
            rootDetail = "Root Ativo ($suVer) · Zero-APK (Proxy Vulkan HAL)",
            proxyHalMounted = proxyOn,
            proxyHalDetail = finalProxyDetail,
            roHardwareVulkan = vkProp,
            roHardwareEgl = eglProp,
            angleAvailable = true,
            angleAppsSummary = angleSummary
        )
    }

    // ---------- Root Mode: Zero-APK Live Proxy Vulkan HAL ----------

    /**
     * Mounts libklee_vk_proxy_hal.so over /vendor/lib64/hw/vulkan.*.so (in-memory tmpfs, never modifies /vendor)
     * in both init (PID 1) and zygote64 mount namespaces, then stages custom driver .so files and klee_rules.conf.
     * Target apps run 100% untouched from Play Store (original APK, original signature, anti-tamper intact).
     */
    fun syncLiveProxyRoot(
        context: Context,
        rules: List<AppDriverRule>,
        drivers: List<VulkanDriverPackage>,
        shell: RootShell,
        onProgress: ((String) -> Unit)? = null
    ): String {
        if (!shell.rootCheck()) error("Acesso root necessário.")

        val proxySo = File(context.applicationInfo.nativeLibraryDir, "libklee_vk_proxy_hal.so")
        if (!proxySo.exists() || !proxySo.canRead()) {
            error("Biblioteca libklee_vk_proxy_hal.so ausente em ${context.applicationInfo.nativeLibraryDir}.")
        }
        val proxySoPath = proxySo.absolutePath
        require(proxySoPath.matches(Regex("^[A-Za-z0-9._/@=+~-]+$"))) { "Caminho do Proxy HAL inválido: $proxySoPath" }

        val driverById = drivers.associateBy { it.id }
        val activeCustomRules = rules.mapNotNull { rule ->
            if (rule.vulkanDriverId == "SYSTEM" || !rule.packageName.matches(PKG_REGEX)) return@mapNotNull null
            val drv = driverById[rule.vulkanDriverId] ?: return@mapNotNull null
            rule.packageName to drv
        }

        val uniqueDrivers = activeCustomRules.map { it.second }.distinctBy { it.id }

        onProgress?.invoke("Ativando Proxy Vulkan HAL (Zero-APK)...")

        val stageDriversScript = buildString {
            for (drv in uniqueDrivers) {
                val safeId = drv.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val srcDir = drv.installDir
                require(srcDir.matches(Regex("^[A-Za-z0-9._/@=+~-]+$"))) { "Caminho do driver inválido: $srcDir" }
                append("mkdir -p '$PROXY_STAGE_DIR/klee_drivers/$safeId' && ")
                append("chmod 755 '$PROXY_STAGE_DIR/klee_drivers/$safeId' && ")
                append("chcon \"\$HW_DIR_CTX\" '$PROXY_STAGE_DIR/klee_drivers/$safeId' 2>/dev/null || true; ")
                append("for s in '$srcDir'/*.so; do ")
                append("  [ -f \"\$s\" ] || continue; ")
                append("  bn=\$(basename \"\$s\"); ")
                append("  cp -f \"\$s\" \"$PROXY_STAGE_DIR/klee_drivers/$safeId/.\$bn.tmp\" && ")
                append("  chmod 644 \"$PROXY_STAGE_DIR/klee_drivers/$safeId/.\$bn.tmp\" && ")
                append("  chcon \"\$HAL_FILE_CTX\" \"$PROXY_STAGE_DIR/klee_drivers/$safeId/.\$bn.tmp\" 2>/dev/null || true; ")
                append("  mv -f \"$PROXY_STAGE_DIR/klee_drivers/$safeId/.\$bn.tmp\" \"$PROXY_STAGE_DIR/klee_drivers/$safeId/\$bn\"; ")
                append("done; ")
            }
        }

        val rulesLinesScript = buildString {
            for ((pkg, drv) in activeCustomRules) {
                val safeId = drv.id.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val libName = drv.primaryLibName
                require(libName.matches(Regex("^[A-Za-z0-9._-]+$"))) { "Nome do driver inválido: $libName" }
                append("printf '%s=%s/klee_drivers/%s/%s\\n' '$pkg' \"\$HW_DIR\" '$safeId' '$libName' >> '$PROXY_STAGE_DIR/.klee_rules.tmp'; ")
            }
        }

        val innerScript = buildString {
            append("set -e; ")
            append("HW_DIR='/vendor/lib64/hw'; ")
            append("if [ -f '$PROXY_STAGE_DIR/.klee_proxy_mounted' ] && grep -q 'PROXY_VER=\"2\"' '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null; then ")
            append("  . '$PROXY_STAGE_DIR/.klee_proxy_mounted'; ")
            append("else ")
            // Clean up any older v1 mount if present before creating v2 mount
            append("  if [ -f '$PROXY_STAGE_DIR/.klee_proxy_mounted' ]; then ")
            append("    . '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null || true; ")
            append("    umount -l \"\$HW_DIR\" 2>/dev/null || true; ")
            append("    umount -l '$PROXY_STAGE_DIR' 2>/dev/null || true; ")
            append("    umount -l '$PROXY_ORIG_DIR' 2>/dev/null || true; ")
            append("  fi; ")
            append("  HW_DIR='/vendor/lib64/hw'; ")
            append("  if ! ls \"\$HW_DIR\"/vulkan.*.so \"\$HW_DIR\"/*/vulkan.*.so >/dev/null 2>&1; then ")
            append("    if ls /odm/lib64/hw/vulkan.*.so /odm/lib64/hw/*/vulkan.*.so >/dev/null 2>&1; then HW_DIR='/odm/lib64/hw'; fi; ")
            append("  fi; ")
            append("  if ! ls \"\$HW_DIR\"/vulkan.*.so \"\$HW_DIR\"/*/vulkan.*.so >/dev/null 2>&1; then echo 'ERR_NO_VULKAN_HAL_FOUND'; exit 10; fi; ")
            append("  HW_DIR_CTX=\$(ls -Zd \"\$HW_DIR\" 2>/dev/null | awk '{print \$1}'); ")
            append("  [ -z \"\$HW_DIR_CTX\" ] && HW_DIR_CTX='u:object_r:vendor_file:s0'; ")
            append("  HAL_FILE_CTX='u:object_r:same_process_hal_file:s0'; ")
            append("  STOCK_PATH=''; ")
            append("  mkdir -p '$PROXY_ORIG_DIR' '$PROXY_STAGE_DIR'; ")
            append("  mount --bind \"\$HW_DIR\" '$PROXY_ORIG_DIR'; ")
            append("  mount -t tmpfs -o mode=0755,size=256M tmpfs '$PROXY_STAGE_DIR'; ")
            append("  chmod 755 '$PROXY_STAGE_DIR'; ")
            append("  chcon \"\$HW_DIR_CTX\" '$PROXY_STAGE_DIR' 2>/dev/null || true; ")
            append("  HALS_LIST=''; ")
            append("  for entry in '$PROXY_ORIG_DIR'/*; do ")
            append("    [ -e \"\$entry\" ] || [ -L \"\$entry\" ] || continue; ")
            append("    base=\$(basename \"\$entry\"); ")
            append("    case \"\$base\" in ")
            append("      vulkan.*.so) ")
            append("        HALS_LIST=\"\$HALS_LIST \$base\"; ")
            append("        if [ -L \"\$entry\" ]; then ")
            append("          real_t=\$(realpath \"\$HW_DIR/\$base\" 2>/dev/null || readlink -f \"\$HW_DIR/\$base\" 2>/dev/null || true); ")
            append("          case \"\$real_t\" in ")
            append("            \"\$HW_DIR\"/*) ")
            append("              rel_t=\"\${real_t#\$HW_DIR/}\"; ")
            append("              if [ -f '$PROXY_ORIG_DIR/'\"\$rel_t\" ] && [ -z \"\$STOCK_PATH\" ]; then ")
            append("                : > '$PROXY_STAGE_DIR/klee_stock_vulkan.so'; ")
            append("                mount --bind '$PROXY_ORIG_DIR/'\"\$rel_t\" '$PROXY_STAGE_DIR/klee_stock_vulkan.so'; ")
            append("                STOCK_PATH=\"\$HW_DIR/klee_stock_vulkan.so\"; ")
            append("              fi; ")
            append("              ;; ")
            append("            /*) ")
            append("              if [ -n \"\$real_t\" ] && [ -z \"\$STOCK_PATH\" ]; then STOCK_PATH=\"\$real_t\"; fi; ")
            append("              ;; ")
            append("          esac; ")
            append("        else ")
            append("          if [ -z \"\$STOCK_PATH\" ]; then ")
            append("            : > '$PROXY_STAGE_DIR/klee_stock_vulkan.so'; ")
            append("            mount --bind \"\$entry\" '$PROXY_STAGE_DIR/klee_stock_vulkan.so'; ")
            append("            STOCK_PATH=\"\$HW_DIR/klee_stock_vulkan.so\"; ")
            append("          fi; ")
            append("        fi; ")
            append("        cp -f '$proxySoPath' \"$PROXY_STAGE_DIR/\$base\"; ")
            append("        chmod 644 \"$PROXY_STAGE_DIR/\$base\"; ")
            append("        chcon \"\$HAL_FILE_CTX\" \"$PROXY_STAGE_DIR/\$base\" 2>/dev/null || true; ")
            append("        ;; ")
            append("      *) ")
            append("        if [ -L \"\$entry\" ]; then ")
            append("          lnk=\$(readlink \"\$entry\"); ")
            append("          ln -s \"\$lnk\" \"$PROXY_STAGE_DIR/\$base\"; ")
            append("          ectx=\$(ls -Zd \"\$entry\" 2>/dev/null | awk '{print \$1}'); ")
            append("          [ -n \"\$ectx\" ] && chcon -h \"\$ectx\" \"$PROXY_STAGE_DIR/\$base\" 2>/dev/null || true; ")
            append("        elif [ -d \"\$entry\" ]; then ")
            append("          if ls \"\$entry\"/vulkan.*.so >/dev/null 2>&1; then ")
            append("            sctx=\$(ls -Zd \"\$entry\" 2>/dev/null | awk '{print \$1}'); ")
            append("            [ -z \"\$sctx\" ] && sctx=\"\$HW_DIR_CTX\"; ")
            append("            mkdir -p \"$PROXY_STAGE_DIR/\$base\"; ")
            append("            chmod 755 \"$PROXY_STAGE_DIR/\$base\"; ")
            append("            chcon \"\$sctx\" \"$PROXY_STAGE_DIR/\$base\" 2>/dev/null || true; ")
            append("            for sub in \"\$entry\"/*; do ")
            append("              [ -e \"\$sub\" ] || [ -L \"\$sub\" ] || continue; ")
            append("              sbase=\$(basename \"\$sub\"); ")
            append("              case \"\$sbase\" in ")
            append("                vulkan.*.so) ")
            append("                  HALS_LIST=\"\$HALS_LIST \$base/\$sbase\"; ")
            append("                  if [ -z \"\$STOCK_PATH\" ]; then ")
            append("                    if [ -L \"\$sub\" ]; then ")
            append("                      sreal=\$(realpath \"\$HW_DIR/\$base/\$sbase\" 2>/dev/null || readlink -f \"\$HW_DIR/\$base/\$sbase\" 2>/dev/null || true); ")
            append("                      [ -n \"\$sreal\" ] && STOCK_PATH=\"\$sreal\"; ")
            append("                    else ")
            append("                      : > '$PROXY_STAGE_DIR/klee_stock_vulkan.so'; ")
            append("                      mount --bind \"\$sub\" '$PROXY_STAGE_DIR/klee_stock_vulkan.so'; ")
            append("                      STOCK_PATH=\"\$HW_DIR/klee_stock_vulkan.so\"; ")
            append("                    fi; ")
            append("                  fi; ")
            append("                  cp -f '$proxySoPath' \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                  chmod 644 \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                  chcon \"\$HAL_FILE_CTX\" \"$PROXY_STAGE_DIR/\$base/\$sbase\" 2>/dev/null || true; ")
            append("                  ;; ")
            append("                *) ")
            append("                  if [ -L \"\$sub\" ]; then ")
            append("                    slnk=\$(readlink \"\$sub\"); ")
            append("                    ln -s \"\$slnk\" \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                    sectx=\$(ls -Zd \"\$sub\" 2>/dev/null | awk '{print \$1}'); ")
            append("                    [ -n \"\$sectx\" ] && chcon -h \"\$sectx\" \"$PROXY_STAGE_DIR/\$base/\$sbase\" 2>/dev/null || true; ")
            append("                  elif [ -d \"\$sub\" ]; then ")
            append("                    mkdir -p \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                    mount --rbind \"\$sub\" \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                  elif [ -f \"\$sub\" ]; then ")
            append("                    : > \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                    mount --bind \"\$sub\" \"$PROXY_STAGE_DIR/\$base/\$sbase\"; ")
            append("                  fi; ")
            append("                  ;; ")
            append("              esac; ")
            append("            done; ")
            append("          else ")
            append("            mkdir -p \"$PROXY_STAGE_DIR/\$base\"; ")
            append("            mount --rbind \"\$entry\" \"$PROXY_STAGE_DIR/\$base\"; ")
            append("          fi; ")
            append("        elif [ -f \"\$entry\" ]; then ")
            append("          : > \"$PROXY_STAGE_DIR/\$base\"; ")
            append("          mount --bind \"\$entry\" \"$PROXY_STAGE_DIR/\$base\"; ")
            append("        fi; ")
            append("        ;; ")
            append("    esac; ")
            append("  done; ")
            append("  mkdir -p '$PROXY_STAGE_DIR/klee_drivers'; ")
            append("  chmod 755 '$PROXY_STAGE_DIR/klee_drivers'; ")
            append("  chcon \"\$HW_DIR_CTX\" '$PROXY_STAGE_DIR/klee_drivers' 2>/dev/null || true; ")
            append("  printf 'PROXY_VER=\"2\"\\nHW_DIR=\"%s\"\\nSTOCK_PATH=\"%s\"\\nHW_DIR_CTX=\"%s\"\\nHAL_FILE_CTX=\"%s\"\\nHALS=\"%s\"\\n' \"\$HW_DIR\" \"\$STOCK_PATH\" \"\$HW_DIR_CTX\" \"\$HAL_FILE_CTX\" \"\$HALS_LIST\" > '$PROXY_STAGE_DIR/.klee_proxy_mounted'; ")
            append("  chmod 644 '$PROXY_STAGE_DIR/.klee_proxy_mounted'; ")
            append("  chcon \"\$HAL_FILE_CTX\" '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null || true; ")
            append("  mount --rbind '$PROXY_STAGE_DIR' \"\$HW_DIR\"; ")
            append("fi; ")
            // Stage custom driver .so files into /dev/klee_vk_stage/klee_drivers/<id>/
            append(stageDriversScript)
            // Atomically write klee_rules.conf
            append("printf 'STOCK=%s\\n' \"\$STOCK_PATH\" > '$PROXY_STAGE_DIR/.klee_rules.tmp'; ")
            append(rulesLinesScript)
            append("chmod 644 '$PROXY_STAGE_DIR/.klee_rules.tmp'; ")
            append("chcon \"\$HAL_FILE_CTX\" '$PROXY_STAGE_DIR/.klee_rules.tmp' 2>/dev/null || true; ")
            append("mv -f '$PROXY_STAGE_DIR/.klee_rules.tmp' '$PROXY_STAGE_DIR/klee_rules.conf'; ")
            append("echo \"MOUNT_OK|HW=\$HW_DIR|STOCK=\$STOCK_PATH|HALS=\$HALS_LIST|RULES=${activeCustomRules.size}\" ")
        }

        // Write inner script to a temp root script file so quoting across nsenter is 100% immune to escaping bugs
        val scriptFile = File(context.cacheDir, "klee_proxy_sync.sh")
        scriptFile.writeText("#!/system/bin/sh\n$innerScript\n")

        val wrapperCmd = buildString {
            append(NSENTER_RESOLVE_SNIPPET)
            append("chmod 700 '${scriptFile.absolutePath}'; ")
            append("out=\$(run_ns 1 /system/bin/sh '${scriptFile.absolutePath}' 2>&1); rc=\$?; ")
            append("if [ \"\$rc\" -ne 0 ]; then rm -f '${scriptFile.absolutePath}' 2>/dev/null || true; echo \"\$out\"; exit \$rc; fi; ")
            // Ensure zygote64, zygote, and pre-forked usap64/usap32 also see the v2 mount & latest rules
            append("HW_DIR='/vendor/lib64/hw'; ")
            append("if run_ns 1 test -f '$PROXY_STAGE_DIR/.klee_proxy_mounted'; then ")
            append("  HW_DIR=\$(run_ns 1 /system/bin/sh -c '. $PROXY_STAGE_DIR/.klee_proxy_mounted && printf \"%s\" \"\$HW_DIR\"'); ")
            append("fi; ")
            append("z_bound=0; ")
            append("for zname in zygote64 zygote usap64 usap32; do ")
            append("  for zpid in \$(pidof \"\$zname\" 2>/dev/null); do ")
            append("    if ! run_ns \"\$zpid\" grep -q 'PROXY_VER=\"2\"' \"\$HW_DIR/.klee_proxy_mounted\" 2>/dev/null; then ")
            append("      run_ns \"\$zpid\" umount -l \"\$HW_DIR\" 2>/dev/null || true; ")
            append("      if run_ns \"\$zpid\" test -f '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null; then ")
            append("        run_ns \"\$zpid\" mount --rbind '$PROXY_STAGE_DIR' \"\$HW_DIR\" 2>/dev/null && z_bound=\$((z_bound + 1)) || true; ")
            append("      else ")
            append("        run_ns \"\$zpid\" /system/bin/sh '${scriptFile.absolutePath}' >/dev/null 2>&1 && z_bound=\$((z_bound + 1)) || true; ")
            append("      fi; ")
            append("    else ")
            append("      if ! run_ns \"\$zpid\" test -f '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null; then ")
            append("        run_ns \"\$zpid\" /system/bin/sh '${scriptFile.absolutePath}' >/dev/null 2>&1 || true; ")
            append("      fi; ")
            append("    fi; ")
            append("  done; ")
            append("done; ")
            append("rm -f '${scriptFile.absolutePath}' 2>/dev/null || true; ")
            append("echo \"\$out|ZYGOTE_EXTRA=\$z_bound\"")
        }

        val res = shell.runRoot(wrapperCmd)
        val combined = res.combinedOutput()
        if (!res.success || !combined.contains("MOUNT_OK|")) {
            return "Erro ao ativar Proxy HAL: ${combined.ifBlank { "código ${res.code}" }}"
        }
        return "OK Proxy Vulkan HAL ativo (Zero-APK · ${activeCustomRules.size} app(s) com driver customizado) · $combined"
    }

    fun deactivateLiveProxyRoot(shell: RootShell): String {
        if (!shell.rootCheck()) error("Acesso root necessário.")
        val cmd = buildString {
            append(NSENTER_RESOLVE_SNIPPET)
            append("HW_DIR='/vendor/lib64/hw'; ")
            append("if run_ns 1 test -f '$PROXY_STAGE_DIR/.klee_proxy_mounted' 2>/dev/null; then ")
            append("  HW_DIR=\$(run_ns 1 /system/bin/sh -c '. $PROXY_STAGE_DIR/.klee_proxy_mounted && printf \"%s\" \"\$HW_DIR\"'); ")
            append("fi; ")
            append("for zname in zygote64 zygote usap64 usap32; do ")
            append("  for zpid in \$(pidof \"\$zname\" 2>/dev/null); do ")
            append("    if run_ns \"\$zpid\" test -f \"\$HW_DIR/.klee_proxy_mounted\" 2>/dev/null; then ")
            append("      run_ns \"\$zpid\" umount -l \"\$HW_DIR\" 2>/dev/null || true; ")
            append("    fi; ")
            append("  done; ")
            append("done; ")
            append("run_ns 1 umount -l \"\$HW_DIR\" 2>/dev/null || true; ")
            append("run_ns 1 umount -l '$PROXY_STAGE_DIR' 2>/dev/null || true; ")
            append("run_ns 1 umount -l '$PROXY_ORIG_DIR' 2>/dev/null || true; ")
            append("run_ns 1 rm -rf '$PROXY_STAGE_DIR' '$PROXY_ORIG_DIR' 2>/dev/null || true; ")
            append("echo 'OK Proxy Vulkan HAL desativado — sistema 100% stock'")
        }
        val res = shell.runRoot(cmd)
        return if (res.success) res.combinedOutput().ifBlank { "OK Proxy Vulkan HAL desativado." }
        else "Erro ao desativar Proxy HAL: ${res.combinedOutput()}"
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

    fun hasRootBackup(packageName: String, shell: RootShell): Boolean {
        if (!shell.rootCheck() || !packageName.matches(PKG_REGEX)) return false
        return shell.runReadOnly("[ -f '$BACKUP_ROOT/$packageName/orig/base.apk' ] && echo YES").stdout.any { it.trim() == "YES" }
    }

    // ---------- Root Mode: Stage Dynamic Driver Config (<200ms, no reinstall!) ----------

    fun stageDriverConfigRoot(
        packageName: String,
        driver: VulkanDriverPackage?,
        shell: RootShell
    ): String {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        if (!shell.rootCheck()) error("Acesso root necessário.")

        val jsonObj = JSONObject().apply {
            if (driver != null) {
                put("mode", "CUSTOM")
                put("driverId", driver.id)
                put("driverLib", driver.primaryLibName)
                put("driverTitle", driver.name)
            } else {
                put("mode", "SYSTEM")
            }
        }
        val safeJson = jsonObj.toString().replace("'", "'\"'\"'")
        val appBase = "/data/user/0/$packageName/files/klee_adrenotools"
        val tmpBase = "$TMP_CFG_ROOT/$packageName"

        val copySoCmd = if (driver != null) {
            val srcDir = driver.installDir
            require(srcDir.matches(Regex("^[A-Za-z0-9._/-]+$"))) { "Caminho do driver inválido." }
            "rm -f '$appBase/driver'/*.so 2>/dev/null || true; " +
                "cp -f '$srcDir'/*.so '$appBase/driver/' || { echo 'DRIVER_COPY_FAILED'; exit 3; }; " +
                "chmod 755 '$appBase/driver'/*.so && "
        } else {
            "rm -f '$appBase/driver'/*.so 2>/dev/null || true; "
        }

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
            "echo \"OK Driver configurado para $packageName (${driver?.name ?: "Padrão do Sistema"})\" " +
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
        shell: RootShell,
        onProgress: (String) -> Unit
    ): String {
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
            val stageRes = stageDriverConfigRoot(packageName, driver, shell)
            return "OK Injetado em $packageName (${patchInfo.dexEntryName} + ${patchInfo.injectedLibsCount} libs em ${patchInfo.elapsedMs}ms) · $stageRes"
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

    // ---------- No-Root Mode: Embed Driver in APK & Install via PackageInstaller ----------

    fun buildNoRootPatchedApks(
        context: Context,
        packageName: String,
        appLabel: String,
        driver: VulkanDriverPackage,
        driverStore: VulkanDriverStore,
        onProgress: (String) -> Unit
    ): NoRootPatchedBundle {
        require(packageName.matches(PKG_REGEX)) { "Pacote inválido." }
        val soFiles = driverStore.getDriverSoFiles(driver)
        if (soFiles.isEmpty()) error("Arquivos .so do driver '${driver.name}' não encontrados.")

        onProgress("Lendo APK(s) instalado(s) de $appLabel (sem Root)...")
        val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
        val sourcePaths = buildList {
            appInfo.sourceDir?.let { add(it) }
            appInfo.splitSourceDirs?.let { addAll(it) }
        }
        if (sourcePaths.isEmpty()) error("Não foi possível ler o APK de $packageName.")

        val outDir = File(context.getExternalFilesDir("patched_apks"), packageName).apply {
            deleteRecursively()
            mkdirs()
        }
        val tempDir = File(context.cacheDir, "noroot_tmp/$packageName").apply {
            deleteRecursively()
            mkdirs()
        }

        try {
            val baseSrc = File(sourcePaths.first())
            val signedBase = File(outDir, "${packageName}_base_klee.apk")
            val payload = ApkPatcherEngine.EmbeddedDriverPayload(
                driverId = driver.id,
                driverLibName = driver.primaryLibName,
                driverTitle = driver.name,
                driverFiles = soFiles
            )
            ApkPatcherEngine.patchBaseApk(
                inputApk = baseSrc,
                outputSignedApk = signedBase,
                workDir = tempDir,
                embeddedDriver = payload,
                onProgress = onProgress
            )

            val outputApks = mutableListOf(signedBase)
            val splitPaths = sourcePaths.drop(1)
            splitPaths.forEachIndexed { idx, path ->
                val splitSrc = File(path)
                onProgress("Reassinando split ${idx + 1}/${splitPaths.size} (${splitSrc.name})...")
                val signedSplit = File(outDir, "${packageName}_split_${idx}_${splitSrc.name}")
                ApkPatcherEngine.reSignSplitApk(splitSrc, signedSplit, tempDir)
                outputApks.add(signedSplit)
            }

            onProgress("Salvando cópia em Download/KLEE-Driver-Injector/$packageName/...")
            val dlHint = copyApksToDownloads(context, packageName, outputApks)

            return NoRootPatchedBundle(
                packageName = packageName,
                appLabel = appLabel,
                driverTitle = driver.name,
                apkFiles = outputApks,
                downloadsHint = dlHint
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    fun installApksViaPackageInstaller(context: Context, packageName: String, apkFiles: List<File>) {
        if (apkFiles.isEmpty()) error("Nenhum APK gerado para instalar.")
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

    // ---------- Root ANGLE & Launch & Verifier ----------

    fun applyAngleRoot(packageName: String, enable: Boolean, shell: RootShell): String {
        require(packageName.matches(PKG_REGEX))
        if (!shell.rootCheck()) return "Sem Root (use ADB ou Opções do Desenvolvedor para ANGLE)"

        val cur = shell.runReadOnly(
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
        val r = shell.runRoot(cmd)
        return if (r.success) {
            if (enable) "OK ANGLE ativado para $packageName" else "OK ANGLE desativado para $packageName"
        } else {
            "Erro ANGLE: ${r.combinedOutput()}"
        }
    }

    fun launchAppClean(context: Context, packageName: String, shell: RootShell): String {
        if (shell.rootCheck()) {
            val r = shell.runRoot(
                "am force-stop '$packageName' && sleep 0.35 && monkey -p '$packageName' -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 && echo OK"
            )
            if (r.success) return "OK $packageName reiniciado e aberto via Root"
        }
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return "Erro: app $packageName não encontrado para abrir."
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return "OK $packageName aberto"
    }

    fun verifyAppDriverRoot(
        packageName: String,
        appLabel: String,
        driver: VulkanDriverPackage?,
        shell: RootShell
    ): VulkanVerificationResult {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val drvName = driver?.name ?: "Padrão do Sistema"
        if (!shell.rootCheck()) {
            return VulkanVerificationResult(
                packageName = packageName,
                appLabel = appLabel,
                driverName = drvName,
                status = VulkanLoadStatus.APP_NOT_RUNNING,
                summary = "Verificação ao vivo de /proc/<pid>/maps requer Root. Sem Root, confirme pelo Toast 'KLEE Driver: ...' ou no Vulkan Caps Viewer.",
                timestamp = ts
            )
        }

        val pkgRegex = packageName.replace(".", "\\.")
        val script =
            "( " +
            "pids=\$(pidof '$packageName' 2>/dev/null); " +
            "if [ -z \"\$pids\" ]; then " +
            "  pids=\$(ps -A -o PID,NAME 2>/dev/null | awk -v pkg='$packageName' '\$2 == pkg || index(\$2, pkg \":\") == 1 {printf \"%s \", \$1}'); " +
            "fi; " +
            "main_pid=\$(printf '%s' \"\$pids\" | awk '{print \$1}'); " +
            "printf 'PID|%s\\n' \"\$main_pid\"; " +
            "if [ -r '/data/user/0/$packageName/files/klee_adrenotools/boot_trace.txt' ]; then " +
            "  tail -n 40 '/data/user/0/$packageName/files/klee_adrenotools/boot_trace.txt' 2>/dev/null | sed 's/^/TRACE|/'; " +
            "fi; " +
            "if [ -n \"\$pids\" ]; then " +
            "  cnt=0; " +
            "  for p in \$pids; do " +
            "    [ -r \"/proc/\$p/maps\" ] || continue; " +
            "    grep -iE 'vulkan|panvk|panfrost|turnip|freedreno|mali|adreno|angle|klee_drivers|klee_adrenotools|klee_vk_bridge|klee_stock_vulkan|libhook_impl|libmain_hook|memfd' \"/proc/\$p/maps\" 2>/dev/null | " +
            "      awk 'NF>=6 { key=\$5\"|\"\$6; if (!seen[key]++) printf \"MAP|%s|%s\\n\", \$5, \$6 }'; " +
            "    cnt=\$((cnt + 1)); [ \"\$cnt\" -ge 3 ] && break; " +
            "  done; " +
            "  if [ -n \"\$main_pid\" ]; then " +
            "    grep -E '/vendor/lib64/hw|/odm/lib64/hw' \"/proc/\$main_pid/mountinfo\" 2>/dev/null | head -n 4 | sed 's/^/LOG|MNT: /'; " +
            "    logcat -d -t 3000 --pid=\"\$main_pid\" 2>/dev/null | " +
            "      grep -iE 'KLEE-ProxyHAL|KLEE-Bootstrap|KLEE-Bridge|KLEE-Hooks|hook_impl|adrenotools|vulkan|panvk|panfrost|turnip|mesa|dlopen|angle|avc|denied|fatal|sigsegv|sigabrt|VK_ERROR' | " +
            "      tail -n 30 | sed 's/^/LOG|/'; " +
            "  fi; " +
            "else " +
            "  logcat -b crash -d -t 200 2>/dev/null | " +
            "    awk -v pkg='$packageName' 'BEGIN { keep=0; buf=\"\"; last=\"\" } " +
            "      /FATAL EXCEPTION:|\\*\\*\\* \\*\\*\\* \\*\\*\\*/ { if (keep && buf != \"\") last = buf; buf = \$0 \"\\n\"; keep = 0; next } " +
            "      { buf = buf \$0 \"\\n\"; if (index(\$0, pkg) > 0) keep = 1 } " +
            "      END { if (keep && buf != \"\") last = buf; printf \"%s\", last }' | " +
            "    tail -n 35 | sed 's/^/GLOG|/'; " +
            "fi " +
            ")"

        val r = shell.runReadOnly(script)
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
        }
        val proxyHalActive = mapped.any {
            val l = it.lowercase(Locale.US)
            l.contains("/klee_drivers/")
        } || combinedLogs.any { it.contains("ACTIVE custom Vulkan driver", true) }

        val adrenoActive = mapped.any {
            val l = it.lowercase(Locale.US)
            l.contains("klee_adrenotools/driver/") || l.contains("libvulkan_panfrost") || l.contains("libvulkan_freedreno") || l.contains("turnip") ||
                (driver != null && l.contains(driver.primaryLibName.lowercase(Locale.US))) ||
                (l.contains("libhook_impl") && combinedLogs.any { log -> log.contains("adrenotools_open_libvulkan SUCCEEDED", true) })
        }
        val hasStockVulkan = mapped.any {
            val n = it.substringAfterLast('/').lowercase(Locale.US)
            n.startsWith("vulkan.") && n.endsWith(".so")
        }
        val hasCrash = combinedLogs.any {
            it.contains("FATAL EXCEPTION", true) || it.contains("Fatal signal", true) ||
                it.contains("adrenotools_open_libvulkan FAILED", true) || it.contains("SIGSEGV", true)
        }

        val status: VulkanLoadStatus
        val summary: String
        when {
            pid == null && hasCrash -> {
                status = VulkanLoadStatus.ERROR_DETECTED
                summary = "$appLabel fechou/crashou ao abrir. Confira o log abaixo."
            }
            pid == null -> {
                status = VulkanLoadStatus.APP_NOT_RUNNING
                summary = "$appLabel não está rodando no momento. Abra o app primeiro e toque em Verificar."
            }
            proxyHalActive -> {
                status = VulkanLoadStatus.LOADED_CUSTOM
                summary = "Driver '$drvName' CARREGADO via Root Zero-APK (Proxy HAL · PID $pid)${if (angleLoaded) " + ANGLE" else ""}!"
            }
            adrenoActive -> {
                status = VulkanLoadStatus.LOADED_CUSTOM
                summary = "Driver '$drvName' CARREGADO via AdrenoTools (PID $pid)${if (angleLoaded) " + ANGLE" else ""}!"
            }
            hasCrash -> {
                status = VulkanLoadStatus.ERROR_DETECTED
                summary = "Erro detectado no processo $appLabel (PID $pid). Veja o logcat abaixo."
            }
            hasStockVulkan -> {
                status = VulkanLoadStatus.LOADED_STOCK
                summary = "Driver Vulkan padrão do sistema ativo (PID $pid)${if (angleLoaded) " + ANGLE" else ""}."
            }
            else -> {
                status = VulkanLoadStatus.VULKAN_NOT_MAPPED
                summary = "$appLabel (PID $pid) ainda não mapeou Vulkan${if (angleLoaded) " (ANGLE ativo)" else ""}."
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
        appendLine("=== KLEE Driver Injector v1.1.2 - Relatório de Diagnóstico ===")
        appendLine("Dispositivo: ${status.deviceModel} (${status.hardwareSoc})")
        appendLine("Sistema: ${status.androidVersion}")
        appendLine("Modo: ${status.rootDetail}")
        if (status.hasRoot) {
            appendLine("Proxy Vulkan HAL: ${if (status.proxyHalMounted) "ATIVO" else "INATIVO"} · ${status.proxyHalDetail}")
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
            val pTag = if (patchedPackages.contains(r.packageName)) " [APK-PATCH]" else ""
            val api = AppGraphicsApiDetector.getCached(r.packageName)
            val aTag = api?.let { " [API: ${it.kind.shortLabel}${if (it.runtimeConfirmed) " ✓" else ""}]" }.orEmpty()
            val tTag = if (api?.antiTamperWarning != null) " [ANTI-TAMPER]" else ""
            appendLine("  ${r.appLabel} (${r.packageName})$pTag$aTag$tTag: driver=${r.vulkanDriverId}, angle=${r.forceVulkanAngle}")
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
        appendLine("=== FIM DO LOG KLEE DRIVER INJECTOR v1.1.2 ===")
    }

    // ---------- Internal Root Install Helpers ----------

    private fun installApkSetViaRoot(
        packageName: String,
        apkFiles: List<File>,
        uninstallFirst: Boolean,
        shell: RootShell
    ): ShellOutput {
        val paths = apkFiles.map { it.absolutePath }
        return installRemoteApkPathsViaRoot(packageName, paths, uninstallFirst, shell)
    }

    private fun installRemoteApkPathsViaRoot(
        packageName: String,
        apkPaths: List<String>,
        uninstallFirst: Boolean,
        shell: RootShell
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
        return shell.runRoot(script)
    }
}
