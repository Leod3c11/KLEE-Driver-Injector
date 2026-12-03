package dev.klee.driverinjector

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class AppDriverRule(
    val packageName: String,
    val appLabel: String,
    val vulkanDriverId: String = "SYSTEM",
    val forceVulkanAngle: Boolean = false
)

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
                    add(
                        AppDriverRule(
                            packageName = o.getString("packageName"),
                            appLabel = o.optString("appLabel", o.getString("packageName")),
                            vulkanDriverId = o.optString("vulkanDriverId", "SYSTEM"),
                            forceVulkanAngle = o.optBoolean("forceVulkanAngle", false)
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
                }
            )
        }
        prefs.edit().putString(KEY_RULES, arr.toString()).apply()
    }

    companion object {
        private const val KEY_RULES = "app_driver_rules_json"
        private const val KEY_FORCE_NO_ROOT = "force_no_root_mode"
    }
}
