package dev.klee.driverinjector.patcher

import com.reandroid.archive.Archive
import com.reandroid.archive.ArchiveFile
import com.reandroid.archive.ByteInputSource
import com.reandroid.archive.FileInputSource
import com.reandroid.archive.ZipEntryMap
import com.reandroid.archive.writer.ApkFileWriter
import com.reandroid.archive.writer.ZipAligner
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.regex.Pattern
import java.util.zip.ZipFile

object ApkPatcherEngine {

    private val NATIVE_LIBS = listOf(
        "libklee_vk_bridge.so",
        "libhook_impl.so",
        "libfile_redirect_hook.so",
        "libmain_hook.so",
        "libgsl_alloc_hook.so"
    )

    private const val BOOTSTRAP_DEX_RESOURCE = "/bootstrap.dex"
    private const val PAGE_ALIGN_16K = 16384
    private const val EMBEDDED_CONFIG_PATH = "assets/klee_adrenotools/config.json"
    private const val EMBEDDED_DRIVER_PREFIX = "assets/klee_adrenotools/driver/"

    data class EmbeddedDriverPayload(
        val driverId: String,
        val driverLibName: String,
        val driverTitle: String,
        val driverFiles: List<File>,
        val envVars: Map<String, String> = emptyMap()
    )

    data class PatchResult(
        val outputApk: File,
        val dexEntryName: String,
        val originalFactory: String?,
        val injectedLibsCount: Int,
        val embeddedDriverTitle: String?,
        val originalSignature: OriginalSignatureInfo? = null,
        val elapsedMs: Long
    )

    fun isApkPatched(apkFile: File): Boolean {
        if (!apkFile.exists()) return false
        return try {
            ZipFile(apkFile).use { zip ->
                val entry = zip.getEntry("AndroidManifest.xml") ?: return false
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                ManifestPatcher.isPatched(bytes)
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Patches the base APK:
     * 1. Optionally extracts & preserves original developer X.509 certificate(s) before stripping signatures
     * 2. Strips old META-INF/ signature files
     * 3. Patches binary AndroidManifest.xml (AppComponentFactory + extractNativeLibs=true)
     * 4. Injects bootstrap.dex as the next available classesN.dex
     * 5. Injects all 5 arm64-v8a libadrenotools + KLEE bridge .so libs STORED with 16KB alignment
     * 6. Optionally embeds custom Vulkan driver .so files + config.json (with env vars) into assets/ (No-Root Mode!)
     * 7. Optionally embeds assets/klee_adrenotools/orig_sig.json for runtime PMS signature spoofing
     * 8. Signs output APK with v1+v2+v3 signatures
     */
    fun patchBaseApk(
        inputApk: File,
        outputSignedApk: File,
        workDir: File,
        embeddedDriver: EmbeddedDriverPayload? = null,
        preserveOriginalSignature: Boolean = true,
        savedOriginalSignature: OriginalSignatureInfo? = null,
        packageName: String = "",
        onProgress: ((String) -> Unit)? = null
    ): PatchResult {
        val t0 = System.currentTimeMillis()
        workDir.mkdirs()

        // 0. Extract original developer signature BEFORE modifying/stripping the APK
        val extractedSig: OriginalSignatureInfo? = if (preserveOriginalSignature) {
            onProgress?.invoke("Extraindo assinatura original do APK...")
            OriginalSignatureExtractor.extractOriginalSignature(inputApk, savedOriginalSignature)
        } else {
            null
        }

        onProgress?.invoke("Lendo base APK (${inputApk.length() / 1024} KB)...")
        val archiveFile = ArchiveFile(inputApk)
        val entryMap: ZipEntryMap = archiveFile.createZipEntryMap()

        try {
            // 1. Strip previous signature files under META-INF/
            val toRemove = entryMap.toList()
                .map { it.alias }
                .filter { name ->
                    name.startsWith("META-INF/") && (
                        name.endsWith(".SF") ||
                            name.endsWith(".RSA") ||
                            name.endsWith(".DSA") ||
                            name.endsWith(".EC") ||
                            name.equals("META-INF/MANIFEST.MF", ignoreCase = true)
                        )
                }
            for (name in toRemove) {
                entryMap.remove(name)
            }

            // 2. Patch binary AndroidManifest.xml
            onProgress?.invoke("Modificando AndroidManifest.xml (AppComponentFactory)...")
            val manifestSource = entryMap.getInputSource("AndroidManifest.xml")
                ?: throw IllegalStateException("AndroidManifest.xml ausente no APK")
            val manifestBytes = ByteArrayOutputStream().use { bos ->
                manifestSource.write(bos)
                bos.toByteArray()
            }
            val manifestRes = ManifestPatcher.patchManifestBytes(manifestBytes)
            val patchedManifestSource = ByteInputSource(manifestRes.patchedBytes, "AndroidManifest.xml")
            patchedManifestSource.setMethod(Archive.DEFLATED)
            entryMap.add(patchedManifestSource)

            // 3. Inject bootstrap.dex (replace existing KLEE bootstrap DEX slot if re-patching!)
            onProgress?.invoke("Injetando KLEE bootstrap.dex...")
            val bootstrapBytes = readResourceBytes(BOOTSTRAP_DEX_RESOURCE)
            val nextDexName = findOrReplaceKleeDexSlot(entryMap)
            val dexSource = ByteInputSource(bootstrapBytes, nextDexName)
            dexSource.setMethod(Archive.DEFLATED)
            entryMap.add(dexSource)

            // 4. Inject 5 pure-C++ arm64-v8a libadrenotools + KLEE bridge libs
            onProgress?.invoke("Injetando libadrenotools + hooks arm64-v8a (${NATIVE_LIBS.size} libs)...")
            for (libName in NATIVE_LIBS) {
                val libBytes = readResourceBytes("/arm64-v8a/$libName.bin")
                val entryPath = "lib/arm64-v8a/$libName"
                val libSource = ByteInputSource(libBytes, entryPath)
                libSource.setMethod(Archive.STORED)
                entryMap.add(libSource)
            }

            // 5. Optional No-Root embedded driver payload inside assets/klee_adrenotools/
            val staleEmbedded = entryMap.toList()
                .map { it.alias }
                .filter {
                    it == EMBEDDED_CONFIG_PATH ||
                        it == OriginalSignatureExtractor.EMBEDDED_SIG_PATH ||
                        it.startsWith(EMBEDDED_DRIVER_PREFIX)
                }
            staleEmbedded.forEach { entryMap.remove(it) }

            if (preserveOriginalSignature && extractedSig != null) {
                val sigBytes = extractedSig.toJsonString(packageName).toByteArray(Charsets.UTF_8)
                val sigSource = ByteInputSource(sigBytes, OriginalSignatureExtractor.EMBEDDED_SIG_PATH)
                sigSource.setMethod(Archive.DEFLATED)
                entryMap.add(sigSource)
            }

            if (embeddedDriver != null) {
                onProgress?.invoke("Embutindo driver ${embeddedDriver.driverTitle} no APK (Modo Sem Root)...")
                val cfgJson = JSONObject().apply {
                    put("mode", "CUSTOM")
                    put("embedded", true)
                    put("builtAt", System.currentTimeMillis())
                    put("driverId", embeddedDriver.driverId)
                    put("driverLib", embeddedDriver.driverLibName)
                    put("driverTitle", embeddedDriver.driverTitle)
                    if (embeddedDriver.envVars.isNotEmpty()) {
                        val envObj = JSONObject()
                        embeddedDriver.envVars.forEach { (k, v) ->
                            if (k.isNotBlank()) envObj.put(k.trim(), v)
                        }
                        put("env", envObj)
                    }
                }.toString().toByteArray(Charsets.UTF_8)

                val cfgSource = ByteInputSource(cfgJson, EMBEDDED_CONFIG_PATH)
                cfgSource.setMethod(Archive.DEFLATED)
                entryMap.add(cfgSource)

                for (soFile in embeddedDriver.driverFiles) {
                    if (!soFile.isFile || !soFile.name.endsWith(".so")) continue
                    val entryPath = "$EMBEDDED_DRIVER_PREFIX${soFile.name}"
                    val soSource = FileInputSource(soFile, entryPath)
                    soSource.setMethod(Archive.DEFLATED)
                    entryMap.add(soSource)
                }
            }

            // 6. Write unsigned APK with 16KB alignment on lib/**/*.so entries
            onProgress?.invoke("Alinhando ZIP (16KB .so) e empacotando...")
            val unsignedApk = File(workDir, "base_unsigned.apk")
            writeAlignedApk(entryMap, unsignedApk)

            // 7. Sign APK with v1+v2+v3
            onProgress?.invoke("Assinando APK (v1/v2/v3)...")
            ApkSignerUtil.signApk(unsignedApk, outputSignedApk, manifestRes.minSdkVersion)
            unsignedApk.delete()

            val elapsed = System.currentTimeMillis() - t0
            return PatchResult(
                outputApk = outputSignedApk,
                dexEntryName = nextDexName,
                originalFactory = manifestRes.originalFactory,
                injectedLibsCount = NATIVE_LIBS.size,
                embeddedDriverTitle = embeddedDriver?.driverTitle,
                originalSignature = extractedSig,
                elapsedMs = elapsed
            )
        } finally {
            runCatching { archiveFile.close() }
        }
    }

    data class InstalledEmbeddedStatus(
        val driverId: String = "",
        val driverTitle: String = "",
        val envVars: Map<String, String> = emptyMap(),
        val hasOrigSig: Boolean = false,
        val builtAt: Long = 0L
    )

    fun readInstalledEmbeddedStatus(apkFile: File): InstalledEmbeddedStatus? {
        if (!apkFile.isFile) return null
        return runCatching {
            ZipFile(apkFile).use { zip ->
                val cfgEntry = zip.getEntry(EMBEDDED_CONFIG_PATH)
                val sigEntry = zip.getEntry(OriginalSignatureExtractor.EMBEDDED_SIG_PATH)
                if (cfgEntry == null && sigEntry == null) return@use null
                var driverId = ""
                var driverTitle = ""
                var builtAt = 0L
                val envMap = linkedMapOf<String, String>()
                if (cfgEntry != null) {
                    val raw = zip.getInputStream(cfgEntry).bufferedReader().use { it.readText() }
                    val obj = JSONObject(raw)
                    driverId = obj.optString("driverId", "")
                    driverTitle = obj.optString("driverTitle", "")
                    builtAt = obj.optLong("builtAt", 0L)
                    val envObj = obj.optJSONObject("env")
                    if (envObj != null) {
                        val keys = envObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            if (k.isNotBlank()) envMap[k] = envObj.optString(k, "")
                        }
                    }
                }
                InstalledEmbeddedStatus(
                    driverId = driverId,
                    driverTitle = driverTitle,
                    envVars = envMap,
                    hasOrigSig = sigEntry != null,
                    builtAt = builtAt
                )
            }
        }.getOrNull()
    }

    fun reSignSplitApk(
        inputSplitApk: File,
        outputSignedSplitApk: File,
        workDir: File,
        minSdkVersion: Int = 28
    ) {
        workDir.mkdirs()
        val archiveFile = ArchiveFile(inputSplitApk)
        val entryMap = archiveFile.createZipEntryMap()
        try {
            val toRemove = entryMap.toList()
                .map { it.alias }
                .filter { name ->
                    name.startsWith("META-INF/") && (
                        name.endsWith(".SF") ||
                            name.endsWith(".RSA") ||
                            name.endsWith(".DSA") ||
                            name.endsWith(".EC") ||
                            name.equals("META-INF/MANIFEST.MF", ignoreCase = true)
                        )
                }
            for (name in toRemove) {
                entryMap.remove(name)
            }
            val unsignedSplit = File(workDir, "split_unsigned_${inputSplitApk.name}")
            writeAlignedApk(entryMap, unsignedSplit)

            ApkSignerUtil.signApk(unsignedSplit, outputSignedSplitApk, minSdkVersion)
            unsignedSplit.delete()
        } finally {
            runCatching { archiveFile.close() }
        }
    }

    private fun writeAlignedApk(entryMap: ZipEntryMap, outFile: File) {
        if (outFile.exists()) outFile.delete()
        entryMap.autoSortApkFiles()
        val aligner = ZipAligner.apkAligner()
        aligner.setFileAlignment(Pattern.compile("^lib/.*\\.so$"), PAGE_ALIGN_16K)
        ApkFileWriter(outFile, entryMap.toArray()).use { writer ->
            writer.zipAligner = aligner
            writer.write()
        }
    }

    private const val KLEE_DEX_MARKER = "Ldev/klee/driverinjector/bootstrap/KleeVulkanAppComponentFactory;"

    private fun findOrReplaceKleeDexSlot(entryMap: ZipEntryMap): String {
        val markerBytes = KLEE_DEX_MARKER.toByteArray(Charsets.US_ASCII)
        val dexEntries = entryMap.toList()
            .filter { it.alias.matches(Regex("^classes\\d*\\.dex$")) }
            .sortedBy { dexSlotNumber(it.alias) }

        val kleeDexSlots = mutableListOf<String>()
        for (src in dexEntries) {
            val len = runCatching { src.length }.getOrDefault(0L)
            if (len in 1..(256 * 1024)) {
                val bytes = runCatching {
                    ByteArrayOutputStream().use { bos ->
                        src.write(bos)
                        bos.toByteArray()
                    }
                }.getOrNull()
                if (bytes != null && containsSubarray(bytes, markerBytes)) {
                    kleeDexSlots.add(src.alias)
                }
            }
        }

        if (kleeDexSlots.isNotEmpty()) {
            val primarySlot = kleeDexSlots.first()
            // Remove all existing KLEE bootstrap DEX entries so ART never loads a stale copy
            kleeDexSlots.forEach { entryMap.remove(it) }
            return primarySlot
        }
        return findNextDexSlot(entryMap)
    }

    private fun dexSlotNumber(name: String): Int {
        if (name == "classes.dex") return 1
        return name.removePrefix("classes").removeSuffix(".dex").toIntOrNull() ?: Int.MAX_VALUE
    }

    private fun containsSubarray(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }

    private fun findNextDexSlot(entryMap: ZipEntryMap): String {
        if (!entryMap.contains("classes.dex")) return "classes.dex"
        var index = 2
        while (entryMap.contains("classes$index.dex")) {
            index++
        }
        return "classes$index.dex"
    }

    private fun readResourceBytes(resourcePath: String): ByteArray {
        val stream = ApkPatcherEngine::class.java.getResourceAsStream(resourcePath)
            ?: throw IllegalStateException("Recurso embutido ausente: $resourcePath")
        return stream.use { it.readBytes() }
    }
}
