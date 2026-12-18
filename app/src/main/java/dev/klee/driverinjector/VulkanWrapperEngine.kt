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
    val totalFeaturesAdded: Int,
    val elfVerified: Boolean = true,
    val embeddedPayloadBytes: Int = 0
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
        // Emuladores / DXVK / VKD3D-Proton (16)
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
        WrapperExtensionSpec("VK_EXT_non_seamless_cube_map", "Non-Seamless Cube Map", "Emuladores / DXVK", "Compatibilidade de cubemaps D3D9/D3D11/OpenGL no DXVK e Switch.", true),
        WrapperExtensionSpec("VK_EXT_border_color_swizzle", "Border Color Swizzle", "Emuladores / DXVK", "Corrige swizzle de cor de borda em texturas no DXVK/emuladores.", true),
        WrapperExtensionSpec("VK_EXT_color_write_enable", "Color Write Enable", "Emuladores / DXVK", "Controle dinâmico de escrita de canais de cor por attachment.", false),
        WrapperExtensionSpec("VK_EXT_depth_bias_control", "Depth Bias Control", "Emuladores / DXVK", "Controle exato de depth bias exigido pelo DXVK 2.x e VKD3D.", true),
        WrapperExtensionSpec("VK_EXT_attachment_feedback_loop_layout", "Attachment Feedback Loop", "Emuladores / DXVK", "Permite ler e escrever no mesmo attachment (DXVK/emuladores).", true),
        WrapperExtensionSpec("VK_EXT_attachment_feedback_loop_dynamic_state", "Feedback Loop Dynamic State", "Emuladores / DXVK", "Estado dinâmico de feedback loop para reduzir pipelines.", false),

        // Renderização & Shaders (16)
        WrapperExtensionSpec("VK_EXT_index_type_uint8", "Index Type UINT8 (EXT)", "Renderização", "Índices de 8 bits usados em emuladores e jogos mobile.", true),
        WrapperExtensionSpec("VK_KHR_index_type_uint8", "Index Type UINT8 (KHR)", "Renderização", "Versão Khronos padrão de índices 8-bit (Vulkan 1.4).", false),
        WrapperExtensionSpec("VK_EXT_line_rasterization", "Line Rasterization (EXT)", "Renderização", "Linhas suaves, Bresenham e stipple para renderização precisa.", false),
        WrapperExtensionSpec("VK_KHR_line_rasterization", "Line Rasterization (KHR)", "Renderização", "Versão Khronos de rasterização de linhas (Vulkan 1.4).", false),
        WrapperExtensionSpec("VK_EXT_4444_formats", "4444 Texture Formats", "Renderização", "Formatos de textura RGBA4444 exigidos por DXVK e emuladores.", true),
        WrapperExtensionSpec("VK_EXT_primitive_topology_list_restart", "Topology List Restart", "Renderização", "Restart de primitivas em triangle lists (emuladores/DXVK).", false),
        WrapperExtensionSpec("VK_EXT_shader_demote_to_helper_invocation", "Demote to Helper Invocation", "Renderização", "Necessária para shaders DirectX discard/demote no DXVK.", true),
        WrapperExtensionSpec("VK_EXT_shader_stencil_export", "Shader Stencil Export", "Renderização", "Permite exportar stencil direto do fragment shader (DXVK/Switch).", true),
        WrapperExtensionSpec("VK_EXT_shader_viewport_index_layer", "Shader Viewport Index/Layer", "Renderização", "Seleção de viewport/layer no vertex shader (DXVK/VKD3D).", false),
        WrapperExtensionSpec("VK_EXT_shader_subgroup_ballot", "Subgroup Ballot", "Renderização", "Operações de ballot entre lanes de shader (emuladores).", false),
        WrapperExtensionSpec("VK_EXT_shader_subgroup_vote", "Subgroup Vote", "Renderização", "Operações de votação entre lanes de shader.", false),
        WrapperExtensionSpec("VK_EXT_conservative_rasterization", "Conservative Rasterization", "Renderização", "Rasterização conservadora usada em sombras/DX12/VKD3D.", false),
        WrapperExtensionSpec("VK_EXT_sample_locations", "Sample Locations", "Renderização", "Posições customizadas de MSAA (emuladores e engines 3D).", false),
        WrapperExtensionSpec("VK_EXT_fragment_shader_interlock", "Fragment Shader Interlock", "Renderização", "Sincronização de ordem de pixels (ROV / emuladores PS3/Switch).", false),
        WrapperExtensionSpec("VK_EXT_graphics_pipeline_library", "Graphics Pipeline Library (GPL)", "Renderização", "Compilação parcial de pipelines (reduz muito stutter no DXVK 2.x).", true),
        WrapperExtensionSpec("VK_EXT_multi_draw", "Multi-Draw", "Renderização", "Agrupa múltiplos draw calls em um único comando Vulkan.", false),

        // Vulkan 1.2 / 1.3 / 1.4 Moderno (14)
        WrapperExtensionSpec("VK_KHR_dynamic_rendering", "Dynamic Rendering", "Vulkan Moderno", "Renderização sem VkRenderPass (exigida por engines Vulkan 1.3).", true),
        WrapperExtensionSpec("VK_KHR_dynamic_rendering_local_read", "Dynamic Rendering Local Read", "Vulkan Moderno", "Leitura local de attachments em dynamic rendering (Vulkan 1.4).", false),
        WrapperExtensionSpec("VK_KHR_synchronization2", "Synchronization 2", "Vulkan Moderno", "Barreiras modernas de sincronização Vulkan 1.3.", true),
        WrapperExtensionSpec("VK_KHR_maintenance4", "Maintenance 4", "Vulkan Moderno", "Alocação e requisitos de memória modernos (Vulkan 1.3).", false),
        WrapperExtensionSpec("VK_KHR_maintenance5", "Maintenance 5", "Vulkan Moderno", "Melhorias de pipeline/buffers exigidas pelo DXVK 2.4+ e Vulkan 1.4.", true),
        WrapperExtensionSpec("VK_KHR_maintenance6", "Maintenance 6", "Vulkan Moderno", "Novos comandos de bind/push do Vulkan 1.4.", false),
        WrapperExtensionSpec("VK_KHR_push_descriptor", "Push Descriptors", "Vulkan Moderno", "Atualização rápida de descritores usada por DXVK e emuladores.", true),
        WrapperExtensionSpec("VK_KHR_timeline_semaphore", "Timeline Semaphores", "Vulkan Moderno", "Semáforos de linha do tempo (essenciais em emuladores).", false),
        WrapperExtensionSpec("VK_KHR_shader_float16_int8", "Shader Float16 / Int8", "Vulkan Moderno", "Precisão FP16 e INT8 em shaders (performance mobile/emuladores).", false),
        WrapperExtensionSpec("VK_KHR_8bit_storage", "8-bit Storage", "Vulkan Moderno", "Buffers e SSBOs com tipos de 8 bits.", false),
        WrapperExtensionSpec("VK_KHR_16bit_storage", "16-bit Storage", "Vulkan Moderno", "Buffers e uniformes de 16 bits.", false),
        WrapperExtensionSpec("VK_KHR_buffer_device_address", "Buffer Device Address (BDA)", "Vulkan Moderno", "Endereçamento direto de GPU pointers (VKD3D-Proton / Switch).", true),
        WrapperExtensionSpec("VK_KHR_shader_draw_parameters", "Shader Draw Parameters", "Vulkan Moderno", "BaseVertex/BaseInstance em shaders (DXVK/OpenGL).", false),
        WrapperExtensionSpec("VK_KHR_vertex_attribute_divisor", "Vertex Attribute Divisor (KHR)", "Vulkan Moderno", "Instancing divisor padrão Khronos (Vulkan 1.4).", false),

        // Performance / Memória / WSI (10)
        WrapperExtensionSpec("VK_EXT_host_query_reset", "Host Query Reset", "Performance / WSI", "Reset de query pools diretamente pela CPU.", false),
        WrapperExtensionSpec("VK_EXT_pipeline_creation_cache_control", "Pipeline Cache Control", "Performance / WSI", "Evita stutter ao consultar cache de pipelines.", false),
        WrapperExtensionSpec("VK_EXT_descriptor_indexing", "Descriptor Indexing (Bindless)", "Performance / WSI", "Texturas bindless usadas por engines modernas e VKD3D.", false),
        WrapperExtensionSpec("VK_EXT_scalar_block_layout", "Scalar Block Layout", "Performance / WSI", "Alinhamento compacto de structs em shaders (DXVK/VKD3D).", false),
        WrapperExtensionSpec("VK_EXT_inline_uniform_block", "Inline Uniform Block", "Performance / WSI", "Uniformes inline de baixo overhead.", false),
        WrapperExtensionSpec("VK_EXT_vertex_attribute_divisor", "Vertex Attribute Divisor (EXT)", "Performance / WSI", "Instancing com divisor de atributos (DXVK/emuladores).", true),
        WrapperExtensionSpec("VK_EXT_memory_budget", "Memory Budget", "Performance / WSI", "Relata VRAM disponível para otimizar cache de texturas.", false),
        WrapperExtensionSpec("VK_KHR_swapchain_mutable_format", "Swapchain Mutable Format", "Performance / WSI", "Permite alternar sRGB/UNORM no swapchain sem recriar.", false),
        WrapperExtensionSpec("VK_KHR_present_id", "Present ID", "Performance / WSI", "Rastreamento de quadros apresentados para pacing.", false),
        WrapperExtensionSpec("VK_KHR_present_wait", "Present Wait", "Performance / WSI", "Sincronização de baixa latência por quadro.", false)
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

    fun missingExtensionsFor(profile: StockVulkanProfile): Set<String> {
        if (!profile.success) return EXTENSIONS.map { it.name }.toSet()
        return EXTENSIONS
            .filter { !profile.extensions.contains(it.name) }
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
    private const val TEMPLATE_RESOURCE = "arm64-v8a/libklee_vk_wrapper.so.bin"

    private fun loadTemplateBytes(context: Context): ByteArray {
        val stream = VulkanWrapperBuilder::class.java.classLoader?.getResourceAsStream(TEMPLATE_RESOURCE)
        if (stream != null) {
            return stream.use { it.readBytes() }
        }
        val fallbackFile = File(context.applicationInfo.nativeLibraryDir, WRAPPER_LIB_NAME)
        if (fallbackFile.isFile) {
            return fallbackFile.readBytes()
        }
        error("Template nativo $TEMPLATE_RESOURCE não encontrado dentro do APK.")
    }

    fun buildAndImportWrapper(
        context: Context,
        config: WrapperBuildConfig,
        driverStore: VulkanDriverStore
    ): WrapperBuildResult {
        val templateBytes = loadTemplateBytes(context)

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

        val (patchedSoBytes, slotOffset) = patchWrapperSoBinary(templateBytes, wrapperJson)
        val elfOk = verifyPatchedElf(patchedSoBytes, slotOffset, wrapperJson)
        if (!elfOk) {
            error("Falha na autoverificação do binário ELF após gravar a configuração do wrapper.")
        }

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
                put("driverVersion", "Wrapper v1.5.2")
                put("libraryName", WRAPPER_LIB_NAME)
                put("vendor", config.spoofDeviceName.ifBlank { "KLEE Wrapper" })
                put("minApi", 28)
            }.toString(2)

            ZipOutputStream(FileOutputStream(outZip)).use { zos ->
                zos.putNextEntry(ZipEntry("meta.json"))
                zos.write(metaJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("klee_wrapper_config.json"))
                zos.write(wrapperJson.toByteArray(Charsets.UTF_8))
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
                totalFeaturesAdded = config.selectedFeatures.size,
                elfVerified = true,
                embeddedPayloadBytes = wrapperJson.toByteArray(Charsets.UTF_8).size
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun patchWrapperSoBinary(soBytes: ByteArray, configJson: String): Pair<ByteArray, Int> {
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
        for (i in 0 until (CONFIG_SLOT_SIZE - magicBytes.size)) {
            if (payloadStart + i < out.size) out[payloadStart + i] = 0
        }
        System.arraycopy(payloadBytes, 0, out, payloadStart, payloadBytes.size)
        return out to idx
    }

    private fun verifyPatchedElf(elfBytes: ByteArray, slotOffset: Int, expectedJson: String): Boolean {
        if (elfBytes.size < 64) return false
        if (elfBytes[0] != 0x7F.toByte() || elfBytes[1] != 'E'.code.toByte() ||
            elfBytes[2] != 'L'.code.toByte() || elfBytes[3] != 'F'.code.toByte()
        ) return false
        val payloadStart = slotOffset + CONFIG_MAGIC.length
        val expectedBytes = expectedJson.toByteArray(Charsets.UTF_8)
        if (payloadStart + expectedBytes.size + 1 > elfBytes.size) return false
        for (i in expectedBytes.indices) {
            if (elfBytes[payloadStart + i] != expectedBytes[i]) return false
        }
        return elfBytes[payloadStart + expectedBytes.size] == 0.toByte()
    }

    private fun findZeroPaddedSlot(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size + 128) return -1
        outer@ for (i in 0..(haystack.size - needle.size - 128)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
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
