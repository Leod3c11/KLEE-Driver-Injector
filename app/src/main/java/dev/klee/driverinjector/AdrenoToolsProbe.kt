package dev.klee.driverinjector

import android.content.Context
import android.util.Log
import java.io.File

data class AdrenoToolsProbeResult(
    val driverId: String,
    val driverLabel: String,
    val success: Boolean,
    val deviceName: String = "",
    val apiVersion: String = "",
    val driverVersion: String = "",
    val driverName: String = "",
    val driverInfo: String = "",
    val driverVkId: String = "",
    val extensionCount: Int = 0,
    val elapsedMs: Long = 0L,
    val extensions: Set<String> = emptySet(),
    val hookStatus: String = "",
    val error: String = ""
)

/**
 * In-app native Vulkan driver tester powered by libadrenotools + linkernsbypass.
 * Runs 100% WITHOUT root!
 */
object AdrenoToolsProbe {

    private const val TAG = "KLEE-AdrenoProbe"

    @Volatile
    private var libLoaded = false

    private fun ensureLoaded() {
        if (!libLoaded) {
            synchronized(this) {
                if (!libLoaded) {
                    System.loadLibrary("klee_vk_bridge")
                    libLoaded = true
                }
            }
        }
    }

    private external fun nativeProbeDriver(
        tempDir: String,
        hookLibDir: String,
        customDriverDir: String,
        customDriverName: String,
        fileRedirectDir: String
    ): String

    fun probeDriver(context: Context, driver: VulkanDriverPackage): AdrenoToolsProbeResult {
        return try {
            val driverDir = File(driver.installDir)
            val mainSo = File(driverDir, driver.primaryLibName)
            if (!mainSo.exists() || !mainSo.canRead()) {
                return AdrenoToolsProbeResult(
                    driverId = driver.id,
                    driverLabel = driver.name,
                    success = false,
                    error = "Arquivo ${driver.primaryLibName} ausente ou ilegível."
                )
            }
            mainSo.setReadable(true, false)
            mainSo.setExecutable(true, false)

            ensureLoaded()

            val probeRoot = File(context.cacheDir, "adrenotools_probe/${driver.id}")
            val tempDir = File(probeRoot, "temp").apply { mkdirs() }
            val redirectDir = File(probeRoot, "redirect").apply { mkdirs() }
            val hookLibDir = context.applicationInfo.nativeLibraryDir

            Log.i(TAG, "Probing ${driver.name} (${driver.primaryLibName}) hookLibDir=$hookLibDir")

            val raw = nativeProbeDriver(
                tempDir = tempDir.absolutePath,
                hookLibDir = hookLibDir,
                customDriverDir = driverDir.absolutePath,
                customDriverName = driver.primaryLibName,
                fileRedirectDir = redirectDir.absolutePath
            )

            parseProbeOutput(driver, raw)
        } catch (t: Throwable) {
            Log.e(TAG, "Probe exception", t)
            AdrenoToolsProbeResult(
                driverId = driver.id,
                driverLabel = driver.name,
                success = false,
                error = t.message ?: t.javaClass.simpleName
            )
        }
    }

    private fun parseProbeOutput(driver: VulkanDriverPackage, raw: String): AdrenoToolsProbeResult {
        val parts = raw.split("|")
        if (parts.firstOrNull() != "OK") {
            return AdrenoToolsProbeResult(
                driverId = driver.id,
                driverLabel = driver.name,
                success = false,
                error = parts.getOrNull(1)?.ifBlank { raw } ?: raw
            )
        }
        val exts = parts.getOrNull(9)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        val hookStatus = if (parts.size > 10) parts.drop(10).joinToString("|") else ""
        return AdrenoToolsProbeResult(
            driverId = driver.id,
            driverLabel = driver.name,
            success = true,
            deviceName = parts.getOrNull(1).orEmpty(),
            apiVersion = parts.getOrNull(2).orEmpty(),
            driverVersion = parts.getOrNull(3).orEmpty(),
            driverName = parts.getOrNull(4).orEmpty(),
            driverInfo = parts.getOrNull(5).orEmpty(),
            driverVkId = parts.getOrNull(6).orEmpty(),
            extensionCount = parts.getOrNull(7)?.toIntOrNull() ?: exts.size,
            elapsedMs = parts.getOrNull(8)?.toLongOrNull() ?: 0L,
            extensions = exts,
            hookStatus = hookStatus
        )
    }
}
