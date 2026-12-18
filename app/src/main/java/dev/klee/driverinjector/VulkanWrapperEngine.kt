package dev.klee.driverinjector

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class StockVulkanLimits(
    val maxImageDimension2D: Int = 0,
    val maxPushConstantsSize: Int = 0,
    val maxBoundDescriptorSets: Int = 0,
    val maxSamplerAnisotropy: Float = 0f,
    val maxComputeWorkGroupInvocations: Int = 0
)

data class StockVulkanProfile(
    val success: Boolean = false,
    val error: String = "",
    val deviceName: String = "",
    val vendorId: Int = 0,
    val deviceId: Int = 0,
    val apiVersion: String = "",
    val apiVersionRaw: Int = 0,
    val driverVersion: Long = 0L,
    val driverName: String = "",
    val driverInfo: String = "",
    val stockHalPath: String = "",
    val extensions: Set<String> = emptySet(),
    val features: Map<String, Boolean> = emptyMap(),
    val limits: StockVulkanLimits = StockVulkanLimits()
) {
    val vendorLabel: String
        get() = when (vendorId) {
            0x13B5 -> "ARM Mali"
            0x5143 -> "Qualcomm Adreno"
            0x1010 -> "Imagination PowerVR"
            0x144D -> "Samsung Xclipse"
            0x1002 -> "AMD RDNA"
            0x10DE -> "NVIDIA"
            else -> if (vendorId != 0) "0x${vendorId.toString(16).uppercase()}" else "Desconhecido"
        }
}

data class WrapperExtensionSpec(
    val name: String,
    val title: String,
    val category: String,
    val reason: String,
    val highPriority: Boolean = true
)

data class WrapperFeatureSpec(
    val key: String,
    val title: String,
    val reason: String,
    val highPriority: Boolean = true
)

data class WrapperBuildConfig(
    val wrapperName: String,
    val targetDriver: VulkanDriverPackage?, // null = wrap native stock GPU HAL
    val stockHalPathHint: String,
    val selectedExtensions: Set<String>,
    val customExtensions: List<String>,
    val selectedFeatures: Set<String>,
    val apiVersionOverride: Int,     // 0 = keep original; packed VK_MAKE_API_VERSION
    val apiVersionLabel: String,
    val wsiPresentMode: Int,         // -1 = auto, 0 = IMMEDIATE, 1 = MAILBOX, 2 = FIFO
    val bcnCompat: Boolean,
    val clampAnisotropy: Boolean,
    val spoofDeviceName: String,
    val spoofVendorId: Int,
    val stripUnsupported: Boolean = true,
    val safeShims: Boolean = true
)

data class WrapperBuildResult(
    val importedDriver: VulkanDriverPackage,
    val downloadsHint: String,
    val totalExtensionsAdded: Int,
    val totalFeaturesAdded: Int
)

object StockVulkanInspector {

    @Volatile
    private var libLoaded = false

    private external fun nativeInspectStockVulkan(): String

    private fun ensureLoaded() {
        if (!libLoaded) {
            System.loadLibrary("klee_vk_bridge")
            libLoaded = true
        }
    }

    fun inspect(): StockVulkanProfile {
        return try {
            ensureLoaded()
            val raw = nativeInspectStockVulkan()
            val obj = JSONObject(raw)
            if (obj.has("error")) {
                return StockVulkanProfile(success = false, error = obj.optString("error", "Erro ao ler Vulkan nativo"))
            }
            val exts = linkedSetOf<String>()
            val extArr = obj.optJSONArray("extensions")
            if (extArr != null) {
                for (i in 0 until extArr.length()) {
                    val s = extArr.optString(i, "").trim()
                    if (s.isNotEmpty()) exts.add(s)
                }
            }
            val feats = linkedMapOf<String, Boolean>()
            val featObj = obj.optJSONObject("features")
            if (featObj != null) {
                val keys = featObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    feats[k] = featObj.optBoolean(k, false)
                }
            }
            val limObj = obj.optJSONObject("limits")
            val limits = StockVulkanLimits(
                maxImageDimension2D = limObj?.optInt("maxImageDimension2D", 0) ?: 0,
                maxPushConstantsSize = limObj?.optInt("maxPushConstantsSize", 0) ?: 0,
                maxBoundDescriptorSets = limObj?.optInt("maxBoundDescriptorSets", 0) ?: 0,
                maxSamplerAnisotropy = limObj?.optDouble("maxSamplerAnisotropy", 0.0)?.toFloat() ?: 0f,
                maxComputeWorkGroupInvocations = limObj?.optInt("maxComputeWorkGroupInvocations", 0) ?: 0
            )
            StockVulkanProfile(
                success = true,
                deviceName = obj.optString("deviceName", "GPU Vulkan"),
                vendorId = obj.optInt("vendorId", 0),
                deviceId = obj.optInt("deviceId", 0),
                apiVersion = obj.optString("apiVersion", "1.1.0"),
                apiVersionRaw = obj.optInt("apiVersionRaw", 0),
                driverVersion = obj.optLong("driverVersion", 0L),
                driverName = obj.optString("driverName", ""),
                driverInfo = obj.optString("driverInfo", ""),
                stockHalPath = obj.optString("stockHalPath", ""),
                extensions = exts,
                features = feats,
                limits = limits
            )
        } catch (t: Throwable) {
            StockVulkanProfile(success = false, error = t.message ?: t.javaClass.simpleName)
        }
    }
}

object WrapperCatalog {

    const val VK_API_1_3_296 = (1 shl 22) or (3 shl 12) or 296
    const val VK_API_1_4_303 = (1 shl 22) or (4 shl 12) or 303

    val EXTENSIONS: List<WrapperExtensionSpec> = listOf(
        // Emuladores & DXVK / VKD3D
        WrapperExtensionSpec("VK_EXT_custom_border_color", "Custom Border Color", "Emuladores / DXVK", "Exigida por DXVK, Yuzu/Eden e emuladores modernos para bordas de textura.", true),
        WrapperExtensionSpec("VK_EXT_extended_dynamic_state", "Extended Dynamic State", "Emuladores / DXVK", "Reduz recompilação de pipelines (menos stutter em jogos 3D).", true),
        WrapperExtensionSpec("VK_EXT_extended_dynamic_state2", "Extended Dynamic State 2", "Emuladores / DXVK", "Estados dinâmicos extras (LogicOp, PatchControlPoints, Restart).", true),
        WrapperExtensionSpec("VK_EXT_extended_dynamic_state3", "Extended Dynamic State 3", "Emuladores / DXVK", "Estados dinâmicos avançados exigidos por emuladores Switch/PC.", true),
        WrapperExtensionSpec("VK_EXT_vertex_input_dynamic_state", "Vertex Input Dynamic State", "Emuladores / DXVK", "Permite layout dinâmico de vértices (evita travamentos de shader).", true),
        WrapperExtensionSpec("VK_EXT_transform_feedback", "Transform Feedback", "Emuladores / DXVK", "Usada por emuladores (Dolphin, Switch, DXVK) para stream-out.", true),
        WrapperExtensionSpec("VK_EXT_provoking_vertex", "Provoking Vertex", "Emuladores / DXVK", "Corrige flat shading e compatibilidade DirectX/OpenGL.", true),
        WrapperExtensionSpec("VK_EXT_robustness2", "Robustness 2 (Null Descriptor)", "Emuladores / DXVK", "Suporte a descritores nulos e acesso seguro a buffers (DXVK/VKD3D).", true),
        WrapperExtensionSpec("VK_EXT_depth_clip_control", "Depth Clip Control", "Emuladores / DXVK", "Corrige projeção de profundidade [-1, 1] do OpenGL/emuladores.", true),
        WrapperExtensionSpec("VK_EXT_depth_clip_enable", "Depth Clip Enable", "Emuladores / DXVK", "Separa depth clamp de depth clip em engines modernas.", true),
        // Renderização & Geometria
        WrapperExtensionSpec("VK_EXT_index_type_uint8", "Index Type UINT8", "Renderização", "Índices de 8 bits usados em emuladores e jogos mobile.", true),
        WrapperExtensionSpec("VK_EXT_line_rasterization", "Line Rasterization", "Renderização", "Linhas suaves, Bresenham e stipple para renderização precisa.", false),
        WrapperExtensionSpec("VK_EXT_color_write_enable", "Color Write Enable", "Renderização", "Controle dinâmico de escrita de canais de cor.", false),
        WrapperExtensionSpec("VK_EXT_4444_formats", "4444 Texture Formats", "Renderização", "Formatos de textura RGBA4444 exigidos por DXVK e emuladores.", true),
        WrapperExtensionSpec("VK_EXT_primitive_topology_list_restart", "Topology List Restart", "Renderização", "Restart de primitivas em triangle lists.", false),
        WrapperExtensionSpec("VK_EXT_shader_demote_to_helper_invocation", "Demote to Helper Invocation", "Renderização", "Necessária para shaders DirectX discard/demote no DXVK.", true),
        // Core Moderno (Vulkan 1.2 / 1.3)
        WrapperExtensionSpec("VK_KHR_dynamic_rendering", "Dynamic Rendering", "Vulkan Moderno", "Renderização sem VkRenderPass (exigida por engines Vulkan 1.3).", true),
        WrapperExtensionSpec("VK_KHR_synchronization2", "Synchronization 2", "Vulkan Moderno", "Barreiras modernas de sincronização Vulkan 1.3.", true),
        WrapperExtensionSpec("VK_KHR_maintenance4", "Maintenance 4", "Vulkan Moderno", "Alocação e requisitos de memória modernos (Vulkan 1.3).", false),
        WrapperExtensionSpec("VK_KHR_push_descriptor", "Push Descriptors", "Vulkan Moderno", "Atualização rápida de descritores usada por DXVK e emuladores.", true),
        WrapperExtensionSpec("VK_KHR_timeline_semaphore", "Timeline Semaphores", "Vulkan Moderno", "Semáforos de linha do tempo (essenciais em emuladores).", false),
        WrapperExtensionSpec("VK_KHR_swapchain_mutable_format", "Swapchain Mutable Format", "WSI / Tela", "Permite alternar sRGB/UNORM no swapchain sem recriar.", false),
        WrapperExtensionSpec("VK_KHR_present_id", "Present ID", "WSI / Tela", "Rastreamento de quadros apresentados para pacing.", false),
        WrapperExtensionSpec("VK_KHR_present_wait", "Present Wait", "WSI / Tela", "Sincronização de baixa latência por quadro.", false),
        WrapperExtensionSpec("VK_EXT_host_query_reset", "Host Query Reset", "Vulkan Moderno", "Reset de query pools diretamente pela CPU.", false),
        WrapperExtensionSpec("VK_EXT_pipeline_creation_cache_control", "Pipeline Cache Control", "Performance", "Evita stutter ao consultar cache de pipelines.", false)
    )

    val FEATURES: List<WrapperFeatureSpec> = listOf(
        WrapperFeatureSpec("textureCompressionBC", "Texturas BCn (DXT1–BC7)", "Quase todos os jogos PC/Switch/DXVK exigem BC1–BC7 (ausente no Mali nativo).", true),
        WrapperFeatureSpec("geometryShader", "Geometry Shader", "Exigido por emuladores e efeitos de geometria avançados.", true),
        WrapperFeatureSpec("tessellationShader", "Tessellation Shader", "Usado em terrenos e modelos detalhados de jogos 3D.", false),
        WrapperFeatureSpec("logicOp", "Color LogicOp", "Operações lógicas de blend (muito usado em emuladores Nintendo/PS).", true),
        WrapperFeatureSpec("depthClamp", "Depth Clamp", "Evita corte de sombras e geometria distante.", true),
        WrapperFeatureSpec("depthBiasClamp", "Depth Bias Clamp", "Corrige shadow acne em engines 3D.", false),
        WrapperFeatureSpec("fillModeNonSolid", "Wireframe / Non-Solid Fill", "Exigido por alguns emuladores e ferramentas 3D.", false),
        WrapperFeatureSpec("wideLines", "Wide Lines", "Permite linhas mais espessas que 1px.", false),
        WrapperFeatureSpec("dualSrcBlend", "Dual-Source Blending", "Usado por emuladores e shaders de pós-processamento.", true),
        WrapperFeatureSpec("independentBlend", "Independent Blend", "Blend independente por render target.", false),
        WrapperFeatureSpec("multiDrawIndirect", "Multi-Draw Indirect", "Melhora draw calls em jogos pesados.", true),
        WrapperFeatureSpec("drawIndirectFirstInstance", "Draw Indirect FirstInstance", "Usado por engines modernas e DXVK.", false),
        WrapperFeatureSpec("shaderInt64", "Shader Int64", "Operações 64-bit em shaders (comum em emuladores).", true),
        WrapperFeatureSpec("shaderFloat64", "Shader Float64", "Precisão dupla em shaders.", false),
        WrapperFeatureSpec("shaderClipDistance", "Shader Clip Distance", "Planos de corte em shaders.", true),
        WrapperFeatureSpec("shaderCullDistance", "Shader Cull Distance", "Descarte por distância em shaders.", false)
    )

    fun recommendedExtensionsFor(profile: StockVulkanProfile): Set<String> {
        if (!profile.success) {
            return EXTENSIONS.filter { it.highPriority }.map { it.name }.toSet()
        }
        return EXTENSIONS
            .filter { it.highPriority && !profile.extensions.contains(it.name) }
            .map { it.name }
            .toSet()
    }

    fun recommendedFeaturesFor(profile: StockVulkanProfile): Set<String> {
        if (!profile.success) {
            return FEATURES.filter { it.highPriority }.map { it.key }.toSet()
        }
        return FEATURES
            .filter { it.highPriority && profile.features[it.key] != true }
            .map { it.key }
            .toSet()
    }
}

object VulkanWrapperBuilder {

    private const val CONFIG_MAGIC = "__KLEE_WRAPPER_CFG_START__"
    private const val CONFIG_SLOT_SIZE = 32768
    private const val WRAPPER_LIB_NAME = "libklee_vk_wrapper.so"

    fun buildAndImportWrapper(
        context: Context,
        config: WrapperBuildConfig,
        driverStore: VulkanDriverStore
    ): WrapperBuildResult {
        val templateSo = File(context.applicationInfo.nativeLibraryDir, WRAPPER_LIB_NAME)
        if (!templateSo.isFile) {
            error("Template nativo $WRAPPER_LIB_NAME não encontrado em ${context.applicationInfo.nativeLibraryDir}.")
        }

        val allExtensions = linkedSetOf<String>()
        allExtensions.addAll(config.selectedExtensions)
        config.customExtensions
            .map { it.trim() }
            .filter { it.matches(Regex("^VK_[A-Za-z0-9_]+$")) }
            .forEach { allExtensions.add(it) }

        val targetMode = if (config.targetDriver != null) "CUSTOM" else "STOCK"
        val targetFiles = if (config.targetDriver != null) driverStore.getDriverSoFiles(config.targetDriver) else emptyList()
        if (config.targetDriver != null && targetFiles.isEmpty()) {
            error("Arquivos .so do driver base '${config.targetDriver.name}' não encontrados.")
        }

        val wrappedTargetLibName = when {
            config.targetDriver == null -> config.stockHalPathHint
            config.targetDriver.primaryLibName == WRAPPER_LIB_NAME -> "libklee_wrapped_target.so"
            else -> config.targetDriver.primaryLibName
        }

        val wrapperJson = JSONObject().apply {
            put("wrapperName", config.wrapperName.ifBlank { "KLEE Vulkan Wrapper" })
            put("targetMode", targetMode)
            put("targetLib", wrappedTargetLibName)
            put("apiVersionOverride", config.apiVersionOverride)
            put("spoofDeviceName", config.spoofDeviceName.trim())
            put("spoofVendorId", config.spoofVendorId)
            put("spoofDeviceId", 0)
            put("tagDriverInfo", true)
            put("wsiPresentMode", config.wsiPresentMode)
            put("bcnCompat", config.bcnCompat || config.selectedFeatures.contains("textureCompressionBC"))
            put("stripUnsupported", config.stripUnsupported)
            put("safeShims", config.safeShims)
            put("clampAnisotropy", config.clampAnisotropy)
            put("addExtensions", JSONArray(allExtensions.toList()))
            put("enableFeatures", JSONArray(config.selectedFeatures.toList()))
        }.toString()

        val patchedSoBytes = patchWrapperSoBinary(templateSo.readBytes(), wrapperJson)

        val safeName = config.wrapperName
            .ifBlank { "klee_wrapper" }
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(40)
        val tempDir = File(context.cacheDir, "wrapper_build_${System.currentTimeMillis()}").apply { mkdirs() }
        val outZip = File(tempDir, "${safeName}.zip")

        try {
            val baseLabel = config.targetDriver?.name ?: "Driver Nativo (Stock)"
            val descParts = buildList {
                add("Base: $baseLabel")
                if (allExtensions.isNotEmpty()) add("+${allExtensions.size} exts")
                if (config.selectedFeatures.isNotEmpty()) add("+${config.selectedFeatures.size} feats")
                if (config.bcnCompat) add("BCn")
                if (config.apiVersionOverride != 0) add("API ${config.apiVersionLabel}")
                if (config.wsiPresentMode >= 0) add("WSI=${presentModeName(config.wsiPresentMode)}")
                if (config.spoofDeviceName.isNotBlank()) add("Spoof=${config.spoofDeviceName}")
            }

            val metaJson = JSONObject().apply {
                put("schemaVersion", 1)
                put("name", config.wrapperName.ifBlank { "KLEE Vulkan Wrapper" })
                put("description", descParts.joinToString(" · "))
                put("author", "KLEE Wrapper Lab")
                put("driverVersion", "Wrapper v1.5.1")
                put("libraryName", WRAPPER_LIB_NAME)
                put("vendor", config.spoofDeviceName.ifBlank { "KLEE Wrapper" })
                put("minApi", 28)
            }.toString(2)

            ZipOutputStream(FileOutputStream(outZip)).use { zos ->
                zos.putNextEntry(ZipEntry("meta.json"))
                zos.write(metaJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry(WRAPPER_LIB_NAME))
                zos.write(patchedSoBytes)
                zos.closeEntry()

                // If wrapping an imported custom driver, bundle its .so files inside the same zip!
                for (f in targetFiles) {
                    if (!f.isFile || !f.name.endsWith(".so")) continue
                    val entryName = if (f.name == WRAPPER_LIB_NAME) wrappedTargetLibName else f.name
                    zos.putNextEntry(ZipEntry(entryName))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }

            val dlHint = copyZipToDownloads(context, outZip)
            val imported = driverStore.importFromZip(Uri.fromFile(outZip))

            return WrapperBuildResult(
                importedDriver = imported,
                downloadsHint = dlHint,
                totalExtensionsAdded = allExtensions.size,
                totalFeaturesAdded = config.selectedFeatures.size
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun patchWrapperSoBinary(soBytes: ByteArray, configJson: String): ByteArray {
        val magicBytes = CONFIG_MAGIC.toByteArray(Charsets.US_ASCII)
        val payloadBytes = configJson.toByteArray(Charsets.UTF_8)
        val maxPayload = CONFIG_SLOT_SIZE - magicBytes.size - 1
        if (payloadBytes.size > maxPayload) {
            error("Configuração do wrapper muito grande (${payloadBytes.size} bytes > $maxPayload).")
        }

        val idx = findZeroPaddedSlot(soBytes, magicBytes)
        if (idx < 0) {
            error("Slot de configuração de 32KB ausente no template $WRAPPER_LIB_NAME.")
        }

        val out = soBytes.copyOf()
        val payloadStart = idx + magicBytes.size
        // Zero-fill the entire config slot payload area first
        for (i in 0 until (CONFIG_SLOT_SIZE - magicBytes.size)) {
            if (payloadStart + i < out.size) out[payloadStart + i] = 0
        }
        System.arraycopy(payloadBytes, 0, out, payloadStart, payloadBytes.size)
        return out
    }

    private fun findZeroPaddedSlot(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size + 128) return -1
        outer@ for (i in 0..(haystack.size - needle.size - 128)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            // Confirm at least 128 zero bytes immediately follow the marker (proves it's the 32KB slot!)
            var allZero = true
            val start = i + needle.size
            for (k in 0 until 128) {
                if (haystack[start + k] != 0.toByte()) {
                    allZero = false
                    break
                }
            }
            if (allZero) return i
        }
        return -1
    }

    private fun presentModeName(mode: Int): String = when (mode) {
        0 -> "IMMEDIATE"
        1 -> "MAILBOX"
        2 -> "FIFO"
        3 -> "FIFO_RELAXED"
        else -> "AUTO"
    }

    private fun copyZipToDownloads(context: Context, zipFile: File): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/KLEE-Driver-Injector/wrappers"
            val resolver = context.contentResolver
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, zipFile.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        zipFile.inputStream().use { it.copyTo(out) }
                    }
                }
            }
            return "Download/KLEE-Driver-Injector/wrappers/${zipFile.name}"
        }
        return zipFile.absolutePath
    }
}
