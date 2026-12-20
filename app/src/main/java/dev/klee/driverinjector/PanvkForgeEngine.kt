package dev.klee.driverinjector

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class PanvkHardwareTelemetry(
    val gpuName: String = "Desconhecida",
    val isMaliGpu: Boolean = false,
    val archFamily: String = "Não detectada",
    val archVersion: String = "—",
    val backendType: String = "—", // "CSF (kbase)" or "JM (kbase)"
    val recommendedProfileId: String = "g720-v12-csf",
    val devMaliPresent: Boolean = false,
    val devMaliReadable: Boolean = false,
    val pageSizeKb: Int = 4,
    val androidSdk: Int = Build.VERSION.SDK_INT,
    val socHardware: String = Build.HARDWARE.orEmpty()
)

data class PanvkSourceSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val repoUrl: String,
    val badge: String
)

data class PanvkProfileSpec(
    val id: String,
    val title: String,
    val gpus: String,
    val backend: String
)

data class PanvkBuildRecipe(
    val buildName: String = "PanVK-KLEE-G720",
    val sourcePreset: String = "jimvulkan", // "jimvulkan" | "zenithblue" | "upstream"
    val customRepoUrl: String = "",
    val gitRef: String = "",
    val archProfile: String = "g720-v12-csf",
    val buildType: String = "release", // "release" | "debugoptimized" | "minsize"
    val androidApi: Int = 31,
    val cpuTuning: String = "armv8.2-a+fp16+dotprod",
    val parallelJobs: Int = 0, // 0 = Turbo Max (all CPU cores), or explicit core count
    val enableLto: Boolean = false,
    val align16k: Boolean = true,
    val enableGralloc: Boolean = true,
    val stripSymbols: Boolean = true,
    val extraMesonArgs: String = "",
    val customPatchUrl: String = "",
    val publishRelease: Boolean = true
)

data class PanvkRuntimeTuning(
    val allowExperimentalDriver: Boolean = true, // PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1
    val debugFlags: Set<String> = emptySet(),    // nocrc, nofp16, sync, precompile, noafbc, gl3
    val wsiPresentMode: String = "auto",         // auto | immediate | mailbox | fifo
    val disableShaderCache: Boolean = false
) {
    fun toEnvMap(): Map<String, String> = linkedMapOf<String, String>().apply {
        if (allowExperimentalDriver) put("PAN_I_WANT_A_BROKEN_VULKAN_DRIVER", "1")
        if (debugFlags.isNotEmpty()) put("PAN_MESA_DEBUG", debugFlags.sorted().joinToString(","))
        if (wsiPresentMode != "auto") put("MESA_VK_WSI_PRESENT_MODE", wsiPresentMode)
        if (disableShaderCache) put("MESA_SHADER_CACHE_DISABLE", "true")
    }
}

data class PanvkCloudConfig(
    val repoFullName: String = "Leod3c11/KLEE-Driver-Injector",
    val branch: String = "main",
    val githubToken: String = ""
)

data class PanvkCloudStep(
    val name: String,
    val status: String,     // queued | in_progress | completed
    val conclusion: String  // success | failure | skipped | ""
)

data class PanvkCloudRun(
    val id: Long,
    val displayTitle: String,
    val status: String,
    val conclusion: String,
    val createdAt: String,
    val htmlUrl: String,
    val steps: List<PanvkCloudStep> = emptyList()
)

data class PanvkReleasePackage(
    val repoFullName: String,
    val repoLabel: String,
    val tagName: String,
    val releaseTitle: String,
    val publishedAt: String,
    val assetName: String,
    val assetUrl: String,
    val assetSizeBytes: Long,
    val recommendedForDevice: Boolean = false,
    val isFromOwnForge: Boolean = false
)

object PanvkForgeCatalog {

    val SOURCES: List<PanvkSourceSpec> = listOf(
        PanvkSourceSpec(
            id = "jimvulkan",
            title = "JimVulkan / mali-panvk",
            subtitle = "Mesa 27.0-devel · Stock Android kbase + Gralloc AHB (compilação rápida e limpa)",
            repoUrl = "https://github.com/JimVulkan/mali-panvk.git",
            badge = "MESA 27"
        ),
        PanvkSourceSpec(
            id = "zenithblue",
            title = "zenithblue / panvk-kbase-android",
            subtitle = "Mesa 26.3 Universal v6–v14 · Perfis dedicados (G720/G615/G610/G57/G52) + X11/Android WSI",
            repoUrl = "https://github.com/zenithblue-oss/panvk-kbase-android.git",
            badge = "UNIVERSAL"
        ),
        PanvkSourceSpec(
            id = "upstream",
            title = "Mesa Upstream / Fork Git Custom",
            subtitle = "Compila direto do GitLab oficial do Mesa ou de qualquer fork Git + branch/commit",
            repoUrl = "https://gitlab.freedesktop.org/mesa/mesa.git",
            badge = "CUSTOM"
        )
    )

    val PROFILES: List<PanvkProfileSpec> = listOf(
        PanvkProfileSpec("g720-v12-csf", "5th Gen · v12–v14 CSF", "Mali-G720 / G620 / Immortalis-G720 / G925", "CSF (kbase)"),
        PanvkProfileSpec("g615-v11-csf", "Valhall · v11 CSF", "Mali-G715 / G615 / Immortalis-G715", "CSF (kbase)"),
        PanvkProfileSpec("g610-v10-csf", "Valhall · v10 CSF", "Mali-G710 / G610 / G510 / G310", "CSF (kbase)"),
        PanvkProfileSpec("g57-v9-jm", "Valhall · v9 JM", "Mali-G78 / G77 / G68 / G57", "JM (kbase)"),
        PanvkProfileSpec("g52-v7-jm", "Bifrost · v6–v7 JM", "Mali-G76 / G72 / G52 / G31", "JM (kbase)")
    )

    val DEBUG_FLAGS: List<Pair<String, String>> = listOf(
        "nocrc" to "Desativa Transaction Elimination (corrige glitches visuais em 2D/3D)",
        "nofp16" to "Força precisão FP32 nos shaders (corrige artefatos em jogos DXVK)",
        "precompile" to "Pré-compila pipelines para reduzir stutter",
        "noafbc" to "Desativa compressão AFBC (corrige telas pretas/listras em emuladores)",
        "sync" to "Sincroniza cada job da GPU (debug de crashes/hangs)",
        "gl3" to "Habilita extensões extras de compatibilidade OpenGL/Zink"
    )

    val COMMUNITY_REPOS: List<Triple<String, String, String>> = listOf(
        Triple("wonderkast02/panvk-g720-kbase-csf", "PanVK G720 CSF", "g720"),
        Triple("zenithblue-oss/panvk-kbase-android", "zenithblue Universal (v6–v14)", "universal"),
        Triple("JimVulkan/mali-panvk", "JimVulkan Mesa 27", "universal"),
        Triple("FristOneRR/FristOneRR-Panvk-Driver", "FristOneRR PanVK (Kraid/CSF)", "universal"),
        Triple("bmdhacks/malisx2", "malisx2 (G615/G715/G620/G720)", "g720,g620,g715,g615")
    )
}

object PanvkForgePrefs {
    private const val PREF_NAME = "klee_panvk_forge_prefs"
    private const val KEY_REPO = "gh_repo"
    private const val KEY_BRANCH = "gh_branch"
    private const val KEY_TOKEN = "gh_token"

    fun load(context: Context): PanvkCloudConfig {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return PanvkCloudConfig(
            repoFullName = sp.getString(KEY_REPO, "Leod3c11/KLEE-Driver-Injector").orEmpty().ifBlank { "Leod3c11/KLEE-Driver-Injector" },
            branch = sp.getString(KEY_BRANCH, "main").orEmpty().ifBlank { "main" },
            githubToken = sp.getString(KEY_TOKEN, "").orEmpty()
        )
    }

    fun save(context: Context, cfg: PanvkCloudConfig) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_REPO, cfg.repoFullName.trim())
            .putString(KEY_BRANCH, cfg.branch.trim().ifBlank { "main" })
            .putString(KEY_TOKEN, cfg.githubToken.trim())
            .apply()
    }
}

object PanvkForgeEngine {

    private const val WORKFLOW_FILE = "panvk-forge.yml"

    fun inspectHardware(stockProfile: StockVulkanProfile?): PanvkHardwareTelemetry {
        val gpu = stockProfile?.deviceName?.ifBlank { "GPU Desconhecida" } ?: "GPU Desconhecida"
        val lower = gpu.lowercase()
        val isMali = stockProfile?.vendorId == 0x13B5 ||
            lower.contains("mali") ||
            lower.contains("immortalis")

        val (family, archVer, backend, recProfile) = when {
            lower.contains("g925") || lower.contains("g725") || lower.contains("g720") || lower.contains("g620") ->
                Quad("5th Gen (Immortalis/Mali)", "v12–v14", "CSF (kbase)", "g720-v12-csf")
            lower.contains("g715") || lower.contains("g615") ->
                Quad("Valhall 4ª Gen", "v11", "CSF (kbase)", "g615-v11-csf")
            lower.contains("g710") || lower.contains("g610") || lower.contains("g510") || lower.contains("g310") ->
                Quad("Valhall 3ª Gen", "v10", "CSF (kbase)", "g610-v10-csf")
            lower.contains("g78") || lower.contains("g77") || lower.contains("g68") || lower.contains("g57") ->
                Quad("Valhall 1ª/2ª Gen", "v9", "JM (kbase)", "g57-v9-jm")
            lower.contains("g76") || lower.contains("g72") || lower.contains("g52") || lower.contains("g51") || lower.contains("g31") ->
                Quad("Bifrost", "v6–v7", "JM (kbase)", "g52-v7-jm")
            isMali -> Quad("ARM Mali Genérica", "v9–v12", "kbase", "g720-v12-csf")
            else -> Quad("GPU Não-Mali (${stockProfile?.vendorLabel ?: "N/A"})", "N/A", "N/A", "g720-v12-csf")
        }

        val maliDev = File("/dev/mali0")
        val pageBytes = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4096L)

        return PanvkHardwareTelemetry(
            gpuName = gpu,
            isMaliGpu = isMali,
            archFamily = family,
            archVersion = archVer,
            backendType = backend,
            recommendedProfileId = recProfile,
            devMaliPresent = maliDev.exists(),
            devMaliReadable = maliDev.canRead(),
            pageSizeKb = (pageBytes / 1024L).toInt().coerceAtLeast(4),
            androidSdk = Build.VERSION.SDK_INT,
            socHardware = Build.HARDWARE.orEmpty()
        )
    }

    private data class Quad(val a: String, val b: String, val c: String, val d: String)

    // =========================================================================
    // 1. GitHub Actions Cloud Compiler (Real Mesa / PanVK C++ Compilation)
    // =========================================================================

    fun dispatchCloudBuild(cloud: PanvkCloudConfig, recipe: PanvkBuildRecipe): String {
        val repo = cloud.repoFullName.trim().removePrefix("https://github.com/").trim('/')
        if (!repo.contains("/")) error("Repositório GitHub inválido (use formato dono/repo).")
        if (cloud.githubToken.isBlank()) {
            error("Informe seu GitHub Token (PAT com permissão Actions: Write) para disparar a compilação na nuvem.")
        }

        val inputs = JSONObject().apply {
            put("build_name", recipe.buildName.ifBlank { "PanVK-KLEE-Custom" })
            put("source_preset", recipe.sourcePreset)
            put("custom_repo_url", recipe.customRepoUrl.trim())
            put("git_ref", recipe.gitRef.trim())
            put("arch_profile", recipe.archProfile)
            put("build_type", recipe.buildType)
            put("android_api", recipe.androidApi.toString())
            put("cpu_tuning", recipe.cpuTuning)
            put("enable_lto", recipe.enableLto)
            put("align_16k", recipe.align16k)
            put("enable_gralloc", recipe.enableGralloc)
            put("strip_symbols", recipe.stripSymbols)
            put("extra_meson_args", recipe.extraMesonArgs.trim())
            put("custom_patch_url", recipe.customPatchUrl.trim())
            put("publish_release", recipe.publishRelease)
        }
        val body = JSONObject().apply {
            put("ref", cloud.branch.ifBlank { "main" })
            put("inputs", inputs)
        }.toString()

        val url = "https://api.github.com/repos/$repo/actions/workflows/$WORKFLOW_FILE/dispatches"
        val (code, resp) = httpRequest("POST", url, cloud.githubToken, body)
        if (code !in 200..299) {
            val detail = runCatching { JSONObject(resp).optString("message", resp) }.getOrDefault(resp)
            error("GitHub Actions retornou HTTP $code: $detail")
        }
        return "Compilação PanVK '${recipe.buildName}' disparada no GitHub Actions ($repo)!"
    }

    fun fetchCloudRuns(cloud: PanvkCloudConfig): Pair<List<PanvkCloudRun>, List<PanvkReleasePackage>> {
        val repo = cloud.repoFullName.trim().removePrefix("https://github.com/").trim('/')
        if (!repo.contains("/")) return emptyList<PanvkCloudRun>() to emptyList()

        val runs = mutableListOf<PanvkCloudRun>()
        val runsUrl = "https://api.github.com/repos/$repo/actions/workflows/$WORKFLOW_FILE/runs?per_page=5"
        val (code, body) = httpRequest("GET", runsUrl, cloud.githubToken.ifBlank { null }, null)
        if (code in 200..299) {
            val arr = JSONObject(body).optJSONArray("workflow_runs") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val runId = obj.optLong("id", 0L)
                val steps = if (i == 0 && runId > 0L) fetchRunSteps(repo, runId, cloud.githubToken.ifBlank { null }) else emptyList()
                runs.add(
                    PanvkCloudRun(
                        id = runId,
                        displayTitle = obj.optString("display_title", "PanVK Forge"),
                        status = obj.optString("status", "unknown"),
                        conclusion = obj.optString("conclusion", "").let { if (it == "null") "" else it },
                        createdAt = obj.optString("created_at", "").replace("T", " ").removeSuffix("Z"),
                        htmlUrl = obj.optString("html_url", ""),
                        steps = steps
                    )
                )
            }
        }

        // Also fetch compiled PanVK releases published by PanVK Forge (tag starts with "panvk-")
        val ownReleases = mutableListOf<PanvkReleasePackage>()
        val relUrl = "https://api.github.com/repos/$repo/releases?per_page=10"
        val (rCode, rBody) = httpRequest("GET", relUrl, cloud.githubToken.ifBlank { null }, null)
        if (rCode in 200..299) {
            val arr = JSONArray(rBody)
            for (i in 0 until arr.length()) {
                val rel = arr.getJSONObject(i)
                val tag = rel.optString("tag_name", "")
                if (!tag.startsWith("panvk-", ignoreCase = true)) continue
                val asset = pickBestAndroidZipAsset(rel.optJSONArray("assets")) ?: continue
                ownReleases.add(
                    PanvkReleasePackage(
                        repoFullName = repo,
                        repoLabel = "Sua Build (PanVK Forge)",
                        tagName = tag,
                        releaseTitle = rel.optString("name", tag).ifBlank { tag },
                        publishedAt = rel.optString("published_at", "").take(10),
                        assetName = asset.optString("name", ""),
                        assetUrl = asset.optString("browser_download_url", ""),
                        assetSizeBytes = asset.optLong("size", 0L),
                        recommendedForDevice = true,
                        isFromOwnForge = true
                    )
                )
            }
        }
        return runs to ownReleases
    }

    private fun fetchRunSteps(repo: String, runId: Long, token: String?): List<PanvkCloudStep> {
        val url = "https://api.github.com/repos/$repo/actions/runs/$runId/jobs?per_page=3"
        val (code, body) = httpRequest("GET", url, token, null)
        if (code !in 200..299) return emptyList()
        val jobs = JSONObject(body).optJSONArray("jobs") ?: return emptyList()
        if (jobs.length() == 0) return emptyList()
        val stepsArr = jobs.getJSONObject(0).optJSONArray("steps") ?: return emptyList()
        val out = mutableListOf<PanvkCloudStep>()
        for (i in 0 until stepsArr.length()) {
            val s = stepsArr.getJSONObject(i)
            val name = s.optString("name", "")
            if (name.startsWith("Post ") || name == "Set up job" || name == "Complete job") continue
            out.add(
                PanvkCloudStep(
                    name = name,
                    status = s.optString("status", ""),
                    conclusion = s.optString("conclusion", "").let { if (it == "null") "" else it }
                )
            )
        }
        return out
    }

    // =========================================================================
    // 2. Live Community PanVK Hub (1-Tap Download & Import — Zero Token Needed!)
    // =========================================================================

    fun fetchCommunityReleases(gpuName: String, token: String? = null): List<PanvkReleasePackage> {
        val gpuLower = gpuName.lowercase()
        val out = mutableListOf<PanvkReleasePackage>()
        for ((repo, label, gpuHints) in PanvkForgeCatalog.COMMUNITY_REPOS) {
            runCatching {
                val url = "https://api.github.com/repos/$repo/releases?per_page=2"
                val (code, body) = httpRequest("GET", url, token?.ifBlank { null }, null)
                if (code !in 200..299) return@runCatching
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) {
                    val rel = arr.getJSONObject(i)
                    val asset = pickBestAndroidZipAsset(rel.optJSONArray("assets")) ?: continue
                    val tag = rel.optString("tag_name", "")
                    val hints = gpuHints.split(",").map { it.trim().lowercase() }
                    val matchesGpu = hints.any { h ->
                        h == "universal" && (gpuLower.contains("mali") || gpuLower.contains("immortalis")) ||
                            (h != "universal" && gpuLower.contains(h))
                    }
                    out.add(
                        PanvkReleasePackage(
                            repoFullName = repo,
                            repoLabel = label,
                            tagName = tag,
                            releaseTitle = rel.optString("name", tag).ifBlank { tag },
                            publishedAt = rel.optString("published_at", "").take(10),
                            assetName = asset.optString("name", ""),
                            assetUrl = asset.optString("browser_download_url", ""),
                            assetSizeBytes = asset.optLong("size", 0L),
                            recommendedForDevice = matchesGpu && i == 0
                        )
                    )
                    break // latest valid release per repo
                }
            }
        }
        return out.sortedByDescending { it.recommendedForDevice }
    }

    private fun pickBestAndroidZipAsset(assets: JSONArray?): JSONObject? {
        if (assets == null || assets.length() == 0) return null
        val zips = mutableListOf<JSONObject>()
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name", "").lowercase()
            if (name.endsWith(".zip") && !name.contains("glibc") && !name.contains("wayland") && !name.contains("emulator")) {
                zips.add(a)
            }
        }
        if (zips.isEmpty()) return null
        return zips.firstOrNull { it.optString("name", "").lowercase().contains("adrenotools") }
            ?: zips.firstOrNull { it.optString("name", "").lowercase().endsWith(".adpkg.zip") }
            ?: zips.first()
    }

    fun downloadAndImportPanvkZip(
        context: Context,
        pkg: PanvkReleasePackage,
        driverStore: VulkanDriverStore,
        authToken: String?,
        onProgress: (String) -> Unit
    ): VulkanDriverPackage {
        val tempDir = File(context.cacheDir, "panvk_dl_${System.currentTimeMillis()}").apply { mkdirs() }
        val outFile = File(tempDir, pkg.assetName.ifBlank { "panvk_driver.zip" })
        try {
            onProgress("Conectando ao GitHub (${pkg.assetName})...")
            var currentUrl = pkg.assetUrl
            var conn: HttpURLConnection
            var redirects = 0
            while (true) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 45_000
                    setRequestProperty("User-Agent", "KLEE-Driver-Injector/1.6.0")
                    if (!authToken.isNullOrBlank() && currentUrl.contains("github.com")) {
                        setRequestProperty("Authorization", "Bearer $authToken")
                    }
                }
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirecionamento inválido ao baixar ${pkg.assetName}")
                    conn.disconnect()
                    currentUrl = loc
                    if (++redirects > 6) error("Muitos redirecionamentos ao baixar ${pkg.assetName}")
                    continue
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    error("Falha ao baixar ${pkg.assetName} (HTTP $code)")
                }
                break
            }

            val total = conn.contentLengthLong.takeIf { it > 0 } ?: pkg.assetSizeBytes
            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct && pct % 5 == 0) {
                                lastPct = pct
                                onProgress("Baixando ${pkg.assetName}: $pct% (${downloaded / 1024} KB / ${total / 1024} KB)")
                            }
                        }
                    }
                }
            }
            conn.disconnect()

            onProgress("Importando ${pkg.assetName} para o KLEE Driver Injector...")
            return driverStore.importFromZip(Uri.fromFile(outFile))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // =========================================================================
    // 3. Local / Termux / Linux Custom Build Script Generator
    // =========================================================================

    fun generateLocalBuildScript(recipe: PanvkBuildRecipe): String {
        val repoUrl = when {
            recipe.customRepoUrl.isNotBlank() -> recipe.customRepoUrl.trim()
            recipe.sourcePreset == "jimvulkan" -> "https://github.com/JimVulkan/mali-panvk.git"
            recipe.sourcePreset == "zenithblue" -> "https://github.com/zenithblue-oss/panvk-kbase-android.git"
            else -> "https://gitlab.freedesktop.org/mesa/mesa.git"
        }
        val safeName = recipe.buildName.ifBlank { "PanVK-KLEE-Custom" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val linkArgs = buildList {
            add("'-static-libstdc++'")
            if (recipe.align16k) add("'-Wl,-z,max-page-size=16384'")
        }.joinToString(", ")
        val ltoFlag = if (recipe.enableLto) "-Db_lto=true -Db_lto_mode=thin" else ""
        val refClone = if (recipe.gitRef.isNotBlank()) "--branch '${recipe.gitRef.trim()}'" else ""

        return buildString {
            appendLine("#!/usr/bin/env bash")
            appendLine("# ============================================================================")
            appendLine("# KLEE PanVK Forge — Script de Compilação Real (Mesa PanVK ARM64 / Android)")
            appendLine("# Build: ${recipe.buildName} | Fonte: ${recipe.sourcePreset} | Perfil: ${recipe.archProfile}")
            appendLine("# Uso (Ubuntu 24.04 / WSL2 / Linux x86_64): bash build_panvk_${safeName}.sh")
            appendLine("# ============================================================================")
            appendLine("set -euo pipefail")
            appendLine()
            appendLine("WORKDIR=\"\${WORKDIR:-\$PWD/panvk_forge_${safeName}}\"")
            appendLine("OUT_DIR=\"\${OUT_DIR:-\$WORKDIR}\"")
            appendLine("NDK_DIR=\"\${ANDROID_NDK_HOME:-\${ANDROID_NDK_ROOT:-/opt/android-ndk}}\"")
            appendLine("API=${recipe.androidApi}")
            appendLine("mkdir -p \"\$WORKDIR\" \"\$OUT_DIR\" && cd \"\$WORKDIR\"")
            appendLine()
            appendLine("# 1. Verificar e atualizar automaticamente todas as ferramentas de compilação")
            appendLine("ARCH=\"\$(uname -m)\"")
            appendLine("SUDO=\"\"; [ \"\$(id -u)\" != \"0\" ] && command -v sudo >/dev/null 2>&1 && SUDO=\"sudo\"")
            appendLine("if command -v apt-get >/dev/null 2>&1; then")
            appendLine("  if ! command -v meson >/dev/null 2>&1 || ! command -v ninja >/dev/null 2>&1 || ! command -v clang >/dev/null 2>&1 || ! command -v glslangValidator >/dev/null 2>&1 || ! command -v git >/dev/null 2>&1 || ! command -v zip >/dev/null 2>&1 || ! command -v cmake >/dev/null 2>&1 || ! python3 -m pip --version >/dev/null 2>&1; then")
            appendLine("    echo '[PanVK Forge] Instalando dependências ausentes via apt-get...'")
            appendLine("    \$SUDO apt-get update && \$SUDO apt-get install -y --no-install-recommends \\")
            appendLine("      ca-certificates build-essential git curl unzip zip xz-utils pkg-config cmake \\")
            appendLine("      meson ninja-build python3 python3-pip python3-setuptools python3-wheel \\")
            appendLine("      python3-mako python3-yaml python3-packaging python3-ply \\")
            appendLine("      bison flex glslang-tools spirv-tools clang llvm-dev libclang-dev \\")
            appendLine("      libclc-18-dev libllvmspirvlib-18-dev libelf-dev libzstd-dev zlib1g-dev libexpat1-dev libxml2-dev")
            appendLine("  fi")
            appendLine("elif command -v pkg >/dev/null 2>&1; then")
            appendLine("  echo '[PanVK Forge] Ambiente Android ARM64 detectado (verificando toolchain)...'")
            appendLine("fi")
            appendLine("# Garantir Meson >= 1.7.0 + Ninja + Mako + PyYAML + Packaging sempre atualizados")
            appendLine("MESON_VER=\"\$(meson --version 2>/dev/null || echo 0.0.0)\"")
            appendLine("NEED_PIP_UPGRADE=\"\$(python3 -c 'import sys; v=tuple(int(x) for x in sys.argv[1].split(\".\")[:3] if x.isdigit()); print(\"1\" if v < (1,7,0) else \"0\")' \"\$MESON_VER\" 2>/dev/null || echo 1)\"")
            appendLine("if [ \"\$NEED_PIP_UPGRADE\" = \"1\" ] || ! python3 -c 'import mako, yaml, packaging' >/dev/null 2>&1; then")
            appendLine("  echo \"[PanVK Forge] Atualizando Meson (\$MESON_VER -> >= 1.7.0), Ninja, Mako, PyYAML e Packaging...\"")
            appendLine("  \$SUDO python3 -m pip install --break-system-packages --ignore-installed --no-cache-dir --upgrade meson ninja mako pyyaml packaging")
            appendLine("  hash -r")
            appendLine("fi")
            appendLine("echo \"[PanVK Forge] Toolchain verificado: meson \$(meson --version) · ninja \$(ninja --version) · \$(clang --version | head -n1)\"")
            appendLine()
            appendLine("# 2. Detectar ou baixar Android NDK (ARM64 nativo r30 no celular, ou r27c no x86_64)")
            appendLine("if [ -z \"\$NDK_DIR\" ] || [ ! -d \"\$NDK_DIR/toolchains/llvm/prebuilt\" ]; then")
            appendLine("  if [ \"\$ARCH\" = \"aarch64\" ] || [ \"\$ARCH\" = \"arm64\" ]; then")
            appendLine("    if ldd --version 2>&1 | grep -qiE 'gnu|glibc'; then")
            appendLine("      echo '[PanVK Forge] Baixando Android NDK r30 ARM64 Linux (glibc)...'")
            appendLine("      curl -fL -o ndk.tar.xz https://github.com/HomuHomu833/android-ndk-custom/releases/download/r30/android-ndk-r30-aarch64-linux-gnu.tar.xz")
            appendLine("    else")
            appendLine("      echo '[PanVK Forge] Baixando Android NDK r30 ARM64 Android (bionic)...'")
            appendLine("      curl -fL -o ndk.tar.xz https://github.com/HomuHomu833/android-ndk-custom/releases/download/r30/android-ndk-r30-aarch64-linux-android.tar.xz")
            appendLine("    fi")
            appendLine("    tar -xf ndk.tar.xz && rm -f ndk.tar.xz")
            appendLine("    NDK_DIR=\"\$(ls -d \"\$WORKDIR\"/android-ndk-* | head -n1)\"")
            appendLine("  else")
            appendLine("    echo '[PanVK Forge] Baixando Android NDK r27c x86_64...'")
            appendLine("    curl -fL -o ndk.zip https://dl.google.com/android/repository/android-ndk-r27c-linux.zip")
            appendLine("    unzip -q ndk.zip && rm -f ndk.zip")
            appendLine("    NDK_DIR=\"\$WORKDIR/android-ndk-r27c\"")
            appendLine("  fi")
            appendLine("fi")
            appendLine("BIN=\"\$(ls -d \"\$NDK_DIR\"/toolchains/llvm/prebuilt/linux-*/bin 2>/dev/null | head -n1)\"")
            appendLine("[ -n \"\$BIN\" ] && [ -d \"\$BIN\" ] || { echo '[ERR] Toolchain NDK não encontrado em '\"\$NDK_DIR\"; exit 1; }")
            appendLine("echo \"[PanVK Forge] NDK BIN: \$BIN\"")
            appendLine()
            appendLine("export PYTHONUNBUFFERED=1")
            appendLine("export MALLOC_ARENA_MAX=2")
            appendLine("export NINJA_STATUS='[%f/%t] '")
            appendLine("export RUSTUP_HOME=\"\${RUSTUP_HOME:-/opt/rustup}\"")
            appendLine("export CARGO_HOME=\"\${CARGO_HOME:-/opt/cargo}\"")
            appendLine("export PATH=\"\$CARGO_HOME/bin:\$HOME/.cargo/bin:\$PATH\"")
            appendLine("if [ -z \"\${LIBCLANG_PATH:-}\" ]; then")
            appendLine("  for _lc in \"\$(llvm-config --libdir 2>/dev/null || true)\" /usr/lib/llvm-18/lib /usr/lib/llvm-19/lib /usr/lib/aarch64-linux-gnu /usr/lib/x86_64-linux-gnu; do")
            appendLine("    if [ -n \"\$_lc\" ] && ls \"\$_lc\"/libclang*.so* >/dev/null 2>&1; then export LIBCLANG_PATH=\"\$_lc\"; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("# Força uso de mais núcleos do aparelho (Modo Turbo usa todos os cores com Clang integrado)")
            appendLine("NPROC=\"\$(nproc 2>/dev/null || echo 8)\"")
            appendLine("MEM_KB=\"\$(awk '/MemTotal/ {print \$2}' /proc/meminfo 2>/dev/null || echo 8388608)\"")
            if (recipe.parallelJobs > 0) {
                appendLine("JOBS=${recipe.parallelJobs}")
            } else {
                appendLine("JOBS=\"\${KLEE_BUILD_JOBS:-\$NPROC}\"")
            }
            appendLine("[ \"\$JOBS\" -lt 1 ] 2>/dev/null && JOBS=\"\$NPROC\"")
            appendLine("echo \"[PanVK Forge] Turbo Multi-Core: -j\$JOBS (núcleos=\$NPROC · RAM=\$((MEM_KB/1024))MB · PRoot=\${KLEE_PROOT:-0})\"")
            appendLine()
            appendLine("# 3. Clonar ou retomar fonte PanVK (build incremental preserva o progresso!)")
            appendLine("REPO_URL='$repoUrl'")
            appendLine("if [ -d src/.git ] && [ \"\$(git -C src remote get-url origin 2>/dev/null || true)\" = \"\$REPO_URL\" ]; then")
            appendLine("  echo '[PanVK Forge] Código-fonte já clonado — retomando build incremental!'")
            appendLine("else")
            appendLine("  rm -rf src")
            appendLine("  git clone --depth 1 $refClone \"\$REPO_URL\" src")
            appendLine("fi")
            appendLine("cd src")
            if (recipe.customPatchUrl.isNotBlank()) {
                appendLine("if [ ! -f .klee_custom_patch_applied ]; then")
                appendLine("  curl -fsSL '${recipe.customPatchUrl.trim()}' -o custom.patch && git apply custom.patch && touch .klee_custom_patch_applied")
                appendLine("fi")
            }
            appendLine("SHA=\"\$(git rev-parse --short HEAD)\"")
            if (recipe.sourcePreset == "upstream") {
                appendLine("echo '[PanVK Forge] Nota: Mesa Upstream (27+) usa o compilador Kraid (Rust) e foca nos kernels DRM (panthor/panfrost). Em Android com Mali stock (/dev/mali0 kbase), para uso direto na GPU prefira também Zenithblue ou JimVulkan.'")
            }
            appendLine()
            if (recipe.sourcePreset == "zenithblue") {
                appendLine("# 4. Pipeline zenithblue/panvk-kbase-android (perfil ${recipe.archProfile})")
                appendLine("./scripts/fetch-mesa.sh")
                appendLine("./scripts/apply-patches.sh --profile '${recipe.archProfile}' || ./scripts/apply-patches.sh")
                appendLine("PANVK_KBASE_RELEASE='${recipe.buildName}' ANDROID_API=\$API ./scripts/build-android.sh --profile '${recipe.archProfile}' --api \$API --ndk \"\$NDK_DIR\"")
                appendLine("SO_PATH=\"\$(find dist build -name 'libvulkan_panfrost.so' | head -n1)\"")
            } else {
                appendLine("# 3B. Detectar se esta árvore do Mesa exige Rust/Kraid (Mesa 27.0-devel+) e preparar automaticamente 1x em cache")
                appendLine("NEED_RUST=0")
                appendLine("if grep -q \"add_languages('rust'\" meson.build 2>/dev/null; then")
                appendLine("  if ! awk \"/'panfrost-rust'/,/\\)/\" meson.options 2>/dev/null | grep -q \"value *: *false\"; then")
                appendLine("    NEED_RUST=1")
                appendLine("  fi")
                appendLine("  case '${recipe.extraMesonArgs.trim().replace("'", "")}' in *panfrost-rust=true*) NEED_RUST=1 ;; esac")
                appendLine("fi")
                appendLine("if [ \"\$NEED_RUST\" = \"1\" ]; then")
                appendLine("  echo '[PanVK Forge] Mesa 27+ (compilador Kraid em Rust) detectado — verificando rustc >= 1.85, target Android ARM64 e bindgen...'")
                appendLine("  RUST_VER=\"\$(rustc --version 2>/dev/null | awk '{print \$2}' || echo 0.0.0)\"")
                appendLine("  NEED_RUSTUP=\"\$(python3 -c 'import sys; v=tuple(int(x) for x in sys.argv[1].split(\".\")[:3] if x.isdigit()); print(\"1\" if v < (1,85,0) else \"0\")' \"\$RUST_VER\" 2>/dev/null || echo 1)\"")
                appendLine("  if [ \"\$NEED_RUSTUP\" = \"1\" ] || ! command -v rustup >/dev/null 2>&1; then")
                appendLine("    echo \"[PanVK Forge] Instalando Rust stable (>= 1.85) + target aarch64-linux-android (salvo em cache em \$RUSTUP_HOME)...\"")
                appendLine("    mkdir -p \"\$RUSTUP_HOME\" \"\$CARGO_HOME\"")
                appendLine("    curl --proto '=https' --tlsv1.2 --retry 3 --retry-delay 2 -fsSL https://sh.rustup.rs | \\")
                appendLine("      sh -s -- -y --no-modify-path --profile minimal --default-toolchain stable --target aarch64-linux-android")
                appendLine("    export PATH=\"\$CARGO_HOME/bin:\$PATH\"")
                appendLine("    hash -r")
                appendLine("  elif ! rustup target list --installed 2>/dev/null | grep -q '^aarch64-linux-android\$'; then")
                appendLine("    echo '[PanVK Forge] Adicionando target Rust aarch64-linux-android...'")
                appendLine("    rustup target add aarch64-linux-android")
                appendLine("  fi")
                appendLine("  BINDGEN_VER=\"\$(bindgen --version 2>/dev/null | awk '{print \$2}' || echo 0.0.0)\"")
                appendLine("  NEED_BINDGEN=\"\$(python3 -c 'import sys; s=sys.argv[1]; bad={\"0.72.0\",\"0.73.0\",\"0.73.1\"}; v=tuple(int(x) for x in s.split(\".\")[:3] if x.isdigit()); print(\"1\" if (s in bad or v < (0,71,1)) else \"0\")' \"\$BINDGEN_VER\" 2>/dev/null || echo 1)\"")
                appendLine("  if [ \"\$NEED_BINDGEN\" = \"1\" ]; then")
                appendLine("    echo \"[PanVK Forge] Compilando bindgen-cli 0.73.2 (1 única vez com -j\$JOBS, salvo em cache em \$CARGO_HOME/bin)...\"")
                appendLine("    CARGO_BUILD_JOBS=\"\$JOBS\" CARGO_TARGET_DIR=\"/tmp/klee_bindgen_build\" cargo install --locked bindgen-cli --version 0.73.2 || \\")
                appendLine("      CARGO_BUILD_JOBS=\"\$JOBS\" CARGO_TARGET_DIR=\"/tmp/klee_bindgen_build\" cargo install --locked bindgen-cli --version 0.72.1 || \\")
                appendLine("      CARGO_BUILD_JOBS=\"\$JOBS\" CARGO_TARGET_DIR=\"/tmp/klee_bindgen_build\" cargo install --locked bindgen-cli")
                appendLine("    rm -rf /tmp/klee_bindgen_build")
                appendLine("    hash -r")
                appendLine("  fi")
                appendLine("  echo \"[PanVK Forge] Rust/Kraid pronto: \$(rustc --version) · \$(bindgen --version) · LIBCLANG_PATH=\${LIBCLANG_PATH:-auto}\"")
                appendLine("fi")
                appendLine()
                appendLine("# 4. Estágio 1 — Compilar ferramentas host (mesa_clc, vtn_bindgen2, panfrost_compile)")
                appendLine("# Usa Clang (1 processo por job em vez de 3 do GCC) + -O1 -Ddebug=false para máxima velocidade em todos os cores!")
                appendLine("if [ -x build-host/bin/mesa_clc ] && [ -x build-host/bin/vtn_bindgen2 ] && [ -x build-host/bin/panfrost_compile ]; then")
                appendLine("  echo '[PanVK Forge] Estágio 1 já concluído em cache — pulando direto para Estágio 2 (Android ARM64)!'")
                appendLine("else")
                appendLine("  if [ ! -f build-host/build.ninja ]; then")
                appendLine("    rm -rf build-host")
                appendLine("    HOST_CC=\"\"; HOST_CXX=\"\"")
                appendLine("    if command -v clang >/dev/null 2>&1 && command -v clang++ >/dev/null 2>&1; then")
                appendLine("      HOST_CC=\"clang\"; HOST_CXX=\"clang++\"")
                appendLine("      echo '[PanVK Forge] Estágio 1 acelerado com Clang 18 (-O1 -pipe · 1 processo/core)'")
                appendLine("    fi")
                appendLine("    CC=\"\${HOST_CC:-cc}\" CXX=\"\${HOST_CXX:-c++}\" meson setup build-host \\")
                appendLine("      -Dbuildtype=release -Doptimization=1 -Ddebug=false \\")
                appendLine("      -Dc_args=-pipe -Dcpp_args=-pipe \\")
                appendLine("      -Dmesa-clc=enabled -Dprecomp-compiler=enabled \\")
                appendLine("      -Dvulkan-drivers=panfrost -Dgallium-drivers= -Dplatforms= -Dllvm=enabled \\")
                appendLine("      -Dgles1=disabled -Dgles2=disabled -Degl=disabled -Dglx=disabled -Dgbm=disabled \\")
                appendLine("      -Dtools= -Dvideo-codecs= -Dallow-fallback-for=libdrm --force-fallback-for=libdrm \\")
                appendLine("      -Dlibdrm:default_library=static")
                appendLine("  else")
                appendLine("    echo '[PanVK Forge] Retomando Estágio 1 (build-host) com -j'\"\$JOBS\"'...'")
                appendLine("    meson configure build-host -Ddebug=false || true")
                appendLine("  fi")
                appendLine("  ninja -j\"\$JOBS\" -C build-host src/compiler/clc/mesa_clc src/compiler/spirv/vtn_bindgen2 src/panfrost/clc/panfrost_compile")
                appendLine("  mkdir -p build-host/bin")
                appendLine("  cp build-host/src/compiler/clc/mesa_clc build-host/src/compiler/spirv/vtn_bindgen2 build-host/src/panfrost/clc/panfrost_compile build-host/bin/")
                appendLine("fi")
                appendLine("export PATH=\"\$PWD/build-host/bin:\$PATH\"")
                appendLine()
                appendLine("# 5. Estágio 2 — Cross-compile ARM64 Android (API \$API)")
                appendLine("mkdir -p build-android build-android/pkgconfig-empty")
                if (recipe.enableGralloc) {
                    appendLine("GRALLOC_OPT=\"\"")
                    appendLine("if [ -f android/gralloc/mkstubs.py ]; then")
                    appendLine("  mkdir -p build-android/gralloc")
                    appendLine("  cp -r android/gralloc/include android/gralloc/abi_override build-android/gralloc/")
                    appendLine("  python3 android/gralloc/mkstubs.py \"\$BIN/aarch64-linux-android\${API}-clang\" build-android/gralloc/libs-a12")
                    appendLine("  GRALLOC_OPT=\"-Dxclipse-gralloc-deps=\$PWD/build-android/gralloc\"")
                    appendLine("fi")
                } else {
                    appendLine("GRALLOC_OPT=\"\"")
                }
                appendLine("NDK_PREBUILT=\"\$(dirname \"\$BIN\")\"")
                appendLine("cat > build-android/cross.ini <<EOF")
                appendLine("[binaries]")
                appendLine("c = '\$BIN/aarch64-linux-android\${API}-clang'")
                appendLine("cpp = '\$BIN/aarch64-linux-android\${API}-clang++'")
                appendLine("ar = '\$BIN/llvm-ar'")
                appendLine("strip = '\$BIN/llvm-strip'")
                appendLine("readelf = '\$BIN/llvm-readelf'")
                appendLine("pkg-config = 'pkg-config'")
                appendLine("EOF")
                appendLine("if [ \"\$NEED_RUST\" = \"1\" ]; then")
                appendLine("  echo \"rust = ['rustc', '--target', 'aarch64-linux-android', '-C', 'linker=\$BIN/aarch64-linux-android\${API}-clang']\" >> build-android/cross.ini")
                appendLine("fi")
                appendLine("cat >> build-android/cross.ini <<EOF")
                appendLine("[built-in options]")
                appendLine("c_args = ['-march=${recipe.cpuTuning}', '-pipe']")
                appendLine("cpp_args = ['-march=${recipe.cpuTuning}', '-pipe']")
                appendLine("c_link_args = [$linkArgs]")
                appendLine("cpp_link_args = [$linkArgs]")
                appendLine("[properties]")
                appendLine("pkg_config_libdir = ['\$PWD/build-android/pkgconfig-empty']")
                appendLine("EOF")
                appendLine("if [ \"\$NEED_RUST\" = \"1\" ]; then")
                appendLine("  echo \"bindgen_clang_arguments = ['--sysroot=\$NDK_PREBUILT/sysroot', '-D__ANDROID_API__=\$API']\" >> build-android/cross.ini")
                appendLine("fi")
                appendLine("cat >> build-android/cross.ini <<EOF")
                appendLine("[host_machine]")
                appendLine("system = 'android'")
                appendLine("cpu_family = 'aarch64'")
                appendLine("cpu = 'aarch64'")
                appendLine("endian = 'little'")
                appendLine("EOF")
                appendLine()
                appendLine("if [ ! -f build-android/build.ninja ]; then")
                appendLine("  rm -rf build-android/meson-private build-android/meson-logs build-android/meson-info")
                appendLine("  meson setup build-android --cross-file build-android/cross.ini \\")
                appendLine("    -Dbuildtype=${recipe.buildType} -Db_ndebug=true \\")
                appendLine("    -Dplatforms=android -Dplatform-sdk-version=\$API -Dandroid-stub=true -Dandroid-strict=false \\")
                appendLine("    -Dandroid-libbacktrace=disabled -Dvulkan-drivers=panfrost -Dgallium-drivers= \\")
                appendLine("    -Dvulkan-layers= -Dtools= -Dvideo-codecs= \$GRALLOC_OPT $ltoFlag \\")
                appendLine("    -Dmesa-clc=system -Dprecomp-compiler=system -Dllvm=disabled -Dzstd=disabled \\")
                appendLine("    -Dlmsensors=disabled -Dperfetto=false -Dglx=disabled -Dgbm=disabled \\")
                appendLine("    -Degl=disabled -Dgles1=disabled -Dgles2=disabled \\")
                appendLine("    -Dallow-fallback-for=libdrm,perfetto --force-fallback-for=expat,libdrm,zlib \\")
                appendLine("    -Dlibdrm:default_library=static -Dexpat:default_library=static -Dzlib:default_library=static ${recipe.extraMesonArgs.trim()}")
                appendLine("else")
                appendLine("  echo '[PanVK Forge] Retomando Estágio 2 (build-android) com -j'\"\$JOBS\"'...'")
                appendLine("fi")
                appendLine("ninja -j\"\$JOBS\" -C build-android src/panfrost/vulkan/libvulkan_panfrost.so")
                appendLine("SO_PATH=\"\$PWD/build-android/src/panfrost/vulkan/libvulkan_panfrost.so\"")
            }
            appendLine()
            appendLine("# 6. Strip & Empacotar .adpkg.zip pronto para KLEE Driver Injector")
            appendLine("mkdir -p \"\$WORKDIR/pkg\"")
            appendLine("cp \"\$SO_PATH\" \"\$WORKDIR/pkg/libvulkan_panfrost.so\"")
            if (recipe.stripSymbols) {
                appendLine("\"\$BIN/llvm-strip\" --strip-unneeded \"\$WORKDIR/pkg/libvulkan_panfrost.so\"")
            }
            appendLine("cat > \"\$WORKDIR/pkg/meta.json\" <<EOF")
            appendLine("{")
            appendLine("  \"schemaVersion\": 1,")
            appendLine("  \"name\": \"${recipe.buildName}\",")
            appendLine("  \"description\": \"PanVK Forge (${recipe.sourcePreset} @ \$SHA · ${recipe.archProfile} · ${recipe.buildType})\",")
            appendLine("  \"author\": \"KLEE PanVK Forge\",")
            appendLine("  \"vendor\": \"Mesa PanVK\",")
            appendLine("  \"driverVersion\": \"PanVK (\$SHA)\",")
            appendLine("  \"minApi\": ${recipe.androidApi},")
            appendLine("  \"libraryName\": \"libvulkan_panfrost.so\"")
            appendLine("}")
            appendLine("EOF")
            appendLine("(cd \"\$WORKDIR/pkg\" && zip -9 -r \"\$OUT_DIR/${safeName}.adpkg.zip\" .)")
            appendLine("echo \"[OK] Driver PanVK pronto em: \$OUT_DIR/${safeName}.adpkg.zip\"")
        }
    }

    /**
     * Saves any compiled driver .adpkg.zip into public Download/KLEE-Driver-Injector/Drivers/
     * using MediaStore (zero permissions needed on Android 10–17!) with legacy fallback.
     */
    fun saveZipFileToDownloads(context: Context, zipFile: File, displayFileName: String = zipFile.name): String {
        val cleanName = displayFileName.replace(Regex("[^A-Za-z0-9._-]"), "_").let {
            if (it.endsWith(".zip", ignoreCase = true)) it else "$it.adpkg.zip"
        }
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/KLEE-Driver-Injector/Drivers"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, cleanName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(zipFile).use { input -> input.copyTo(out) }
                    }
                    return "Download/KLEE-Driver-Injector/Drivers/$cleanName"
                }
            }
        }
        val dlDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "KLEE-Driver-Injector/Drivers"
        ).apply { mkdirs() }
        val target = File(dlDir, cleanName)
        zipFile.copyTo(target, overwrite = true)
        return target.absolutePath
    }

    /**
     * Packages an imported VulkanDriverPackage (PanVK, Wrapper, Turnip) into an AdrenoTools .adpkg.zip
     * and saves it directly to Download/KLEE-Driver-Injector/Drivers/.
     */
    fun exportDriverPackageToDownloads(context: Context, driver: VulkanDriverPackage): String {
        val dir = File(driver.installDir)
        if (!dir.isDirectory) error("Arquivos do driver não encontrados: ${driver.installDir}")
        val safeBase = driver.name.ifBlank { "KLEE_Driver" }.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)
        val tmpZip = File(context.cacheDir, "${safeBase}_export.adpkg.zip")
        try {
            ZipOutputStream(FileOutputStream(tmpZip)).use { zos ->
                val files = dir.listFiles()?.filter { it.isFile } ?: emptyList()
                var hasMeta = false
                for (f in files) {
                    if (f.name.equals("meta.json", ignoreCase = true)) hasMeta = true
                    zos.putNextEntry(ZipEntry(f.name))
                    FileInputStream(f).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
                if (!hasMeta) {
                    val meta = JSONObject().apply {
                        put("schemaVersion", 1)
                        put("name", driver.name)
                        put("description", driver.description)
                        put("author", driver.author.ifBlank { "KLEE Driver Injector" })
                        put("driverVersion", driver.version.ifBlank { "1.0" })
                        put("libraryName", driver.primaryLibName)
                    }.toString(2)
                    zos.putNextEntry(ZipEntry("meta.json"))
                    zos.write(meta.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
            return saveZipFileToDownloads(context, tmpZip, "${safeBase}.adpkg.zip")
        } finally {
            runCatching { tmpZip.delete() }
        }
    }

    fun saveScriptToDownloads(context: Context, recipe: PanvkBuildRecipe): String {
        val safeName = recipe.buildName.ifBlank { "PanVK_Custom" }.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val fileName = "build_panvk_${safeName}.sh"
        val script = generateLocalBuildScript(recipe)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/KLEE-Driver-Injector/panvk-forge"
            val resolver = context.contentResolver
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/x-shellscript")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(script.toByteArray(Charsets.UTF_8)) }
                    return "Download/KLEE-Driver-Injector/panvk-forge/$fileName"
                }
            }
        }
        val fallback = File(context.getExternalFilesDir("panvk_forge"), fileName)
        fallback.parentFile?.mkdirs()
        fallback.writeText(script)
        return fallback.absolutePath
    }

    private fun httpRequest(method: String, urlStr: String, token: String?, jsonBody: String?): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "KLEE-Driver-Injector/1.7.0")
            if (!token.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (jsonBody != null) {
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }
}
