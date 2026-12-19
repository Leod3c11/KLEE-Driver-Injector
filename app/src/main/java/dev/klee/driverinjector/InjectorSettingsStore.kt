package dev.klee.driverinjector

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class MesaEnvPreset(
    val label: String,
    val key: String,
    val value: String,
    val hint: String
)

object MesaEnvPresets {
    val ALL: List<MesaEnvPreset> = listOf(
        MesaEnvPreset("Sem V-Sync", "MESA_VK_WSI_PRESENT_MODE", "immediate", "Remove trava de V-Sync e reduz input lag"),
        MesaEnvPreset("Triple Buffer", "MESA_VK_WSI_PRESENT_MODE", "mailbox", "Suavidade sem tearing (Mailbox)"),
        MesaEnvPreset("PanVK: No AFBC", "PAN_MESA_DEBUG", "noafbc", "Desativa compressão AFBC (corrige artefatos no Mali)"),
        MesaEnvPreset("PanVK: AFBC", "PAN_MESA_DEBUG", "afbc", "Força compressão AFBC (melhor banda no Mali)"),
        MesaEnvPreset("Turnip: NoConform", "TU_DEBUG", "noconform", "Libera recursos extras no Turnip (Adreno)"),
        MesaEnvPreset("Turnip: Sysmem", "TU_DEBUG", "sysmem", "Renderização em RAM (corrige glitches em emuladores)"),
        MesaEnvPreset("Turnip: GMEM", "TU_DEBUG", "gmem", "Força tile memory rápida (Adreno)"),
        MesaEnvPreset("Turnip: ForceBin", "TU_DEBUG", "forcebin", "Força binning para estabilidade"),
        MesaEnvPreset("Cache Shader ON", "MESA_GLSL_CACHE_DISABLE", "0", "Mantém cache de shaders Mesa ativo")
    )

    fun parseText(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
            val eq = trimmed.indexOf('=')
            if (eq <= 0) return@forEach
            val key = trimmed.substring(0, eq).trim()
            val value = trimmed.substring(eq + 1).trim()
            if (key.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$"))) {
                out[key] = value
            }
        }
        return out
    }

    fun formatText(map: Map<String, String>): String =
        map.entries.joinToString("\n") { (k, v) -> "$k=$v" }

    fun togglePreset(current: Map<String, String>, preset: MesaEnvPreset): Map<String, String> {
        val next = LinkedHashMap(current)
        if (next[preset.key] == preset.value) {
            next.remove(preset.key)
        } else {
            next[preset.key] = preset.value
        }
        return next
    }
}

data class AppDriverRule(
    val packageName: String,
    val appLabel: String,
    val vulkanDriverId: String = "SYSTEM",
    val forceVulkanAngle: Boolean = false,
    val envVars: Map<String, String> = emptyMap(),
    val preserveOriginalSignature: Boolean = true,
    val originalSigSha256: String = "",
    val originalSigSubject: String = "",
    val originalSigBase64: String = ""
) {
    fun toSavedSignatureInfo(): dev.klee.driverinjector.patcher.OriginalSignatureInfo? {
        if (originalSigBase64.isBlank()) return null
        return dev.klee.driverinjector.patcher.OriginalSignatureInfo(
            certsBase64 = listOf(originalSigBase64),
            sha256 = originalSigSha256,
            subject = originalSigSubject,
            scheme = "saved"
        )
    }
}

data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean
)

data class ActionLogEntry(
    val timestamp: String,
    val action: String,
    val detail: String,
    val isError: Boolean = false
)

class InjectorSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("klee_di_settings_v1", Context.MODE_PRIVATE)

    fun loadForceNoRootMode(): Boolean = prefs.getBoolean(KEY_FORCE_NO_ROOT, false)

    fun saveForceNoRootMode(value: Boolean) {
        prefs.edit().putBoolean(KEY_FORCE_NO_ROOT, value).apply()
    }

    fun loadRules(): List<AppDriverRule> {
        val raw = prefs.getString(KEY_RULES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val envMap = linkedMapOf<String, String>()
                    val envObj = o.optJSONObject("envVars")
                    if (envObj != null) {
                        val keys = envObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (k.isNotBlank()) envMap[k] = envObj.optString(k, "")
                        }
                    }
                    add(
                        AppDriverRule(
                            packageName = o.getString("packageName"),
                            appLabel = o.optString("appLabel", o.getString("packageName")),
                            vulkanDriverId = o.optString("vulkanDriverId", "SYSTEM"),
                            forceVulkanAngle = o.optBoolean("forceVulkanAngle", false),
                            envVars = envMap,
                            preserveOriginalSignature = o.optBoolean("preserveOriginalSignature", true),
                            originalSigSha256 = o.optString("originalSigSha256", ""),
                            originalSigSubject = o.optString("originalSigSubject", ""),
                            originalSigBase64 = o.optString("originalSigBase64", "")
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun saveRules(rules: List<AppDriverRule>) {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("packageName", r.packageName)
                    put("appLabel", r.appLabel)
                    put("vulkanDriverId", r.vulkanDriverId)
                    put("forceVulkanAngle", r.forceVulkanAngle)
                    put("preserveOriginalSignature", r.preserveOriginalSignature)
                    if (r.originalSigSha256.isNotBlank()) put("originalSigSha256", r.originalSigSha256)
                    if (r.originalSigSubject.isNotBlank()) put("originalSigSubject", r.originalSigSubject)
                    if (r.originalSigBase64.isNotBlank()) put("originalSigBase64", r.originalSigBase64)
                    if (r.envVars.isNotEmpty()) {
                        val envObj = JSONObject()
                        r.envVars.forEach { (k, v) -> if (k.isNotBlank()) envObj.put(k, v) }
                        put("envVars", envObj)
                    }
                }
            )
        }
        prefs.edit().putString(KEY_RULES, arr.toString()).apply()
    }

    fun loadLanguageCode(): String = prefs.getString(KEY_LANGUAGE_CODE, "auto") ?: "auto"

    fun saveLanguageCode(code: String) {
        prefs.edit().putString(KEY_LANGUAGE_CODE, code).apply()
    }

    companion object {
        private const val KEY_RULES = "app_driver_rules_json"
        private const val KEY_FORCE_NO_ROOT = "force_no_root_mode"
        private const val KEY_LANGUAGE_CODE = "app_language_code"
    }
}
