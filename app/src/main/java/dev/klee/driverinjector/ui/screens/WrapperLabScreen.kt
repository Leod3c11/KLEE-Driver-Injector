package dev.klee.driverinjector.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.AdrenoToolsProbeResult
import dev.klee.driverinjector.StockVulkanProfile
import dev.klee.driverinjector.VulkanDriverPackage
import dev.klee.driverinjector.WrapperBuildConfig
import dev.klee.driverinjector.WrapperBuildResult
import dev.klee.driverinjector.WrapperCatalog
import dev.klee.driverinjector.i18n.LocalAppStrings
import dev.klee.driverinjector.ui.components.GradientActionButton
import dev.klee.driverinjector.ui.components.HeroStatTile
import dev.klee.driverinjector.ui.components.InjectorCard
import dev.klee.driverinjector.ui.components.SectionHeader
import dev.klee.driverinjector.ui.components.SelectorBox
import dev.klee.driverinjector.ui.components.StatusPill
import dev.klee.driverinjector.ui.theme.InjectorColors

@Composable
fun WrapperLabScreen(
    stockProfile: StockVulkanProfile?,
    drivers: List<VulkanDriverPackage>,
    lastWrapperResult: WrapperBuildResult?,
    probeResult: AdrenoToolsProbeResult?,
    progressText: String?,
    busy: Boolean,
    onInspectStock: () -> Unit,
    onBuildWrapper: (WrapperBuildConfig) -> Unit,
    onProbeDriver: (VulkanDriverPackage) -> Unit
) {
    val s = LocalAppStrings.current
    // Base target selection ("STOCK" or imported driver ID)
    val baseOptions = remember(drivers) {
        buildList {
            add("STOCK" to "Driver Nativo do Aparelho (Stock HAL)")
            drivers.forEach { add(it.id to "Wrap: ${it.name} (${it.primaryLibName})") }
        }
    }
    var selectedBaseId by remember { mutableStateOf("STOCK") }
    var wrapperName by remember { mutableStateOf("KLEE Vulkan Wrapper") }
    var nameEditedByUser by remember { mutableStateOf(false) }

    var selectedExtensions by remember { mutableStateOf<Set<String>>(emptySet()) }
    var customExtensions by remember { mutableStateOf<List<String>>(emptyList()) }
    var customExtInput by remember { mutableStateOf("") }
    var selectedFeatures by remember { mutableStateOf<Set<String>>(emptySet()) }
    var autoSeededProfile by remember { mutableStateOf(false) }

    var extFilter by remember { mutableStateOf("Faltantes") }
    var extSearchQuery by remember { mutableStateOf("") }
    var showNativeExts by remember { mutableStateOf(false) }

    // Overrides & Workarounds
    val apiChoices = remember {
        listOf(
            0 to "Original do Driver",
            WrapperCatalog.VK_API_1_3_296 to "Forçar Vulkan 1.3.296",
            WrapperCatalog.VK_API_1_4_303 to "Forçar Vulkan 1.4.303"
        )
    }
    var apiOverride by remember { mutableIntStateOf(0) }

    val wsiChoices = remember {
        listOf(
            -1 to "Automático (App)",
            0 to "IMMEDIATE (Sem V-Sync / Menor Lag)",
            1 to "MAILBOX (Triple Buffer Suave)",
            2 to "FIFO (V-Sync Travado)"
        )
    }
    var wsiMode by remember { mutableIntStateOf(-1) }

    val spoofChoices = remember {
        listOf(
            "NONE" to "Original da GPU",
            "ADRENO_740" to "Adreno (TM) 740 (Qualcomm)",
            "MALI_G720" to "Mali-G720-Immortalis MC12 (ARM)",
            "CUSTOM" to "Nome Personalizado"
        )
    }
    var spoofPreset by remember { mutableStateOf("NONE") }
    var customSpoofName by remember { mutableStateOf("") }

    var bcnCompat by remember { mutableStateOf(false) }
    var clampAnisotropy by remember { mutableStateOf(false) }
    var stripUnsupported by remember { mutableStateOf(true) }
    var safeShims by remember { mutableStateOf(true) }

    // Auto-seed smart recommendations once native GPU profile loads
    LaunchedEffect(stockProfile?.success, stockProfile?.deviceName) {
        val prof = stockProfile
        if (prof != null && prof.success && !autoSeededProfile) {
            autoSeededProfile = true
            val recExts = WrapperCatalog.recommendedExtensionsFor(prof)
            val recFeats = WrapperCatalog.recommendedFeaturesFor(prof)
            selectedExtensions = recExts
            selectedFeatures = recFeats
            bcnCompat = prof.features["textureCompressionBC"] != true
            if (!nameEditedByUser) {
                val shortGpu = prof.deviceName.take(18).trim().ifBlank { prof.vendorLabel }
                wrapperName = "KLEE Wrapper · $shortGpu"
            }
        }
    }

    val recommendedExts = remember(stockProfile) {
        stockProfile?.let { WrapperCatalog.recommendedExtensionsFor(it) }
            ?: WrapperCatalog.EXTENSIONS.filter { it.highPriority }.map { it.name }.toSet()
    }
    val missingExts = remember(stockProfile) {
        stockProfile?.let { WrapperCatalog.missingExtensionsFor(it) }
            ?: WrapperCatalog.EXTENSIONS.map { it.name }.toSet()
    }
    val recommendedFeats = remember(stockProfile) {
        stockProfile?.let { WrapperCatalog.recommendedFeaturesFor(it) }
            ?: WrapperCatalog.FEATURES.filter { it.highPriority }.map { it.key }.toSet()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = s.wrapperTitle,
            subtitle = s.wrapperSubtitle,
            badge = "NEW",
            icon = Icons.Rounded.AutoAwesome,
            iconAccent = InjectorColors.Vulkan,
            trailing = {
                OutlinedButton(
                    onClick = onInspectStock,
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.inspectStockBtn, style = MaterialTheme.typography.labelMedium)
                }
            }
        )

        if (progressText != null) {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Vulkan.copy(alpha = 0.72f),
                accentGlow = InjectorColors.Vulkan
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = InjectorColors.Vulkan)
                    Text(progressText, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // 1. Native Stock Vulkan Driver Telemetry Card
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = InjectorColors.Primary.copy(alpha = 0.5f),
            accentGlow = InjectorColors.Primary
        ) {
            if (stockProfile == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = InjectorColors.Primary)
                    Text("Inspecionando driver Vulkan nativo...", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
            } else if (!stockProfile.success) {
                Text("Não foi possível ler o Vulkan nativo: ${stockProfile.error}", color = InjectorColors.Danger, style = MaterialTheme.typography.bodySmall)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(InjectorColors.Primary.copy(alpha = 0.16f))
                                .border(1.dp, InjectorColors.Primary.copy(alpha = 0.35f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Memory, contentDescription = null, tint = InjectorColors.Primary, modifier = Modifier.size(21.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stockProfile.deviceName, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${stockProfile.vendorLabel} · ${stockProfile.driverName.ifBlank { "Stock HAL" }}",
                                color = InjectorColors.TextSecondary,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    StatusPill("VK ${stockProfile.apiVersion}", InjectorColors.Primary, leadingDot = true)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HeroStatTile("Extensões", "${stockProfile.extensions.size}", InjectorColors.Primary, Modifier.weight(1f))
                    val hasBc = stockProfile.features["textureCompressionBC"] == true
                    HeroStatTile("BCn (DXT)", if (hasBc) "Nativo ✓" else "Ausente", if (hasBc) InjectorColors.Success else InjectorColors.Warning, Modifier.weight(1f))
                    HeroStatTile("Sugestões", "${recommendedExts.size + recommendedFeats.size}", InjectorColors.Vulkan, Modifier.weight(1f))
                }

                if (stockProfile.stockHalPath.isNotBlank() || stockProfile.driverInfo.isNotBlank()) {
                    Text(
                        listOfNotNull(
                            stockProfile.driverInfo.takeIf { it.isNotBlank() },
                            stockProfile.stockHalPath.takeIf { it.isNotBlank() }?.let { "HAL: $it" }
                        ).joinToString(" · "),
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InjectorColors.Surface)
                        .clickable { showNativeExts = !showNativeExts }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Ver todas as ${stockProfile.extensions.size} extensões do driver nativo",
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.labelMedium
                    )
                    Icon(
                        if (showNativeExts) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = InjectorColors.Primary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (showNativeExts) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(InjectorColors.ConsoleBg)
                            .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            stockProfile.extensions.sorted().joinToString("\n"),
                            color = InjectorColors.TextSecondary,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                }
            }
        }

        // 2. Base Target & Wrapper Name Card
        InjectorCard(modifier = Modifier.fillMaxWidth()) {
            Text("Base do Wrapper / Patch", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
            SelectorBox(
                label = "Driver Alvo para Envolver (Wrap)",
                selectedText = baseOptions.firstOrNull { it.first == selectedBaseId }?.second ?: baseOptions.first().second,
                options = baseOptions.map { it.second },
                accent = InjectorColors.Vulkan,
                onSelected = { label ->
                    selectedBaseId = baseOptions.firstOrNull { it.second == label }?.first ?: "STOCK"
                }
            )
            OutlinedTextField(
                value = wrapperName,
                onValueChange = {
                    nameEditedByUser = true
                    wrapperName = it
                },
                label = { Text("Nome do Wrapper (.zip)") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 3. Smart Suggested & Selectable Vulkan Extensions
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = InjectorColors.Vulkan.copy(alpha = 0.45f)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Extensões Vulkan do Wrapper", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${selectedExtensions.size + customExtensions.size} selecionada(s) · ${missingExts.size} de ${WrapperCatalog.EXTENSIONS.size} faltam no seu driver nativo",
                            color = InjectorColors.TextMuted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            selectedExtensions = recommendedExts
                            selectedFeatures = recommendedFeats
                            bcnCompat = stockProfile?.features?.get("textureCompressionBC") != true
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = InjectorColors.Vulkan.copy(alpha = 0.18f),
                            contentColor = InjectorColors.Vulkan
                        )
                    ) {
                        Text("Sugeridas (${recommendedExts.size})", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                    FilledTonalButton(
                        onClick = { selectedExtensions = missingExts },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = InjectorColors.Primary.copy(alpha = 0.16f),
                            contentColor = InjectorColors.Primary
                        )
                    ) {
                        Text("Todas Faltantes (${missingExts.size})", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(
                        onClick = {
                            selectedExtensions = emptySet()
                            customExtensions = emptyList()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("Limpar", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            OutlinedTextField(
                value = extSearchQuery,
                onValueChange = { extSearchQuery = it },
                placeholder = { Text("Buscar extensão (ex: dynamic_state, maintenance5, robustness2)...", style = MaterialTheme.typography.labelSmall) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(17.dp)) },
                trailingIcon = {
                    if (extSearchQuery.isNotEmpty()) {
                        IconButton(onClick = { extSearchQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(11.dp),
                textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth()
            )

            // Category Filter Chips
            val categories = remember { listOf("Faltantes", "Emuladores / DXVK", "Renderização", "Vulkan Moderno", "Performance / WSI", "Todas") }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = extFilter == cat,
                        onClick = { extFilter = cat },
                        label = { Text(cat, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            val visibleExts = remember(extFilter, extSearchQuery, stockProfile, recommendedExts) {
                val base = when (extFilter) {
                    "Faltantes" -> WrapperCatalog.EXTENSIONS.filter {
                        stockProfile?.extensions?.contains(it.name) != true
                    }.sortedByDescending { it.highPriority }
                    "Todas" -> WrapperCatalog.EXTENSIONS
                    else -> WrapperCatalog.EXTENSIONS.filter { it.category == extFilter }
                }
                val q = extSearchQuery.trim().lowercase()
                if (q.isEmpty()) base else base.filter {
                    it.name.lowercase().contains(q) || it.title.lowercase().contains(q) || it.reason.lowercase().contains(q)
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                visibleExts.forEach { spec ->
                    val isNative = stockProfile?.extensions?.contains(spec.name) == true
                    val isSelected = selectedExtensions.contains(spec.name)
                    val isSuggested = !isNative && spec.highPriority

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isSelected) InjectorColors.Vulkan.copy(alpha = 0.12f) else InjectorColors.Surface)
                            .border(
                                1.dp,
                                when {
                                    isSelected -> InjectorColors.Vulkan.copy(alpha = 0.55f)
                                    isSuggested -> InjectorColors.Warning.copy(alpha = 0.30f)
                                    else -> InjectorColors.BorderSubtle
                                },
                                RoundedCornerShape(12.dp)
                            )
                            .clickable {
                                selectedExtensions = if (isSelected) selectedExtensions - spec.name
                                else selectedExtensions + spec.name
                            }
                            .padding(horizontal = 11.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        Checkbox(
                            checked = isSelected,
                            onCheckedChange = { checked ->
                                selectedExtensions = if (checked) selectedExtensions + spec.name
                                else selectedExtensions - spec.name
                            },
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    spec.title,
                                    color = InjectorColors.TextPrimary,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                when {
                                    isNative -> StatusPill("Nativo ✓", InjectorColors.Success)
                                    isSuggested -> StatusPill("Sugerida", InjectorColors.Warning)
                                }
                            }
                            Text(
                                spec.name,
                                color = InjectorColors.Primary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                spec.reason,
                                color = InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            // Custom Extension Input
            HorizontalDivider(color = InjectorColors.BorderSubtle)
            Text("Adicionar Extensão Personalizada", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customExtInput,
                    onValueChange = { customExtInput = it },
                    placeholder = { Text("Ex: VK_EXT_mesh_shader", style = MaterialTheme.typography.labelSmall) },
                    singleLine = true,
                    shape = RoundedCornerShape(11.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        val cleaned = customExtInput.trim()
                        if (cleaned.matches(Regex("^VK_[A-Za-z0-9_]+$")) && !customExtensions.contains(cleaned)) {
                            customExtensions = customExtensions + cleaned
                            customExtInput = ""
                        }
                    },
                    shape = RoundedCornerShape(11.dp),
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Adicionar", modifier = Modifier.size(18.dp))
                }
            }
            if (customExtensions.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    customExtensions.forEach { ext ->
                        InputChip(
                            selected = true,
                            onClick = { customExtensions = customExtensions - ext },
                            label = { Text(ext, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)) },
                            trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }
                }
            }
        }

        // 4. GPU Features & BCn Compatibility
        InjectorCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Recursos da GPU (Features)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                StatusPill("${selectedFeatures.size} ativo(s)", InjectorColors.Primary)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(InjectorColors.Surface)
                    .border(
                        1.dp,
                        if (bcnCompat) InjectorColors.Success.copy(alpha = 0.45f) else InjectorColors.BorderSubtle,
                        RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Compatibilidade BCn (DXT1–BC7)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.labelLarge)
                    Text(
                        "Expõe textureCompressionBC e formatos BC1–BC7 para evitar erro de textura em jogos PC/Switch/DXVK.",
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Switch(
                    checked = bcnCompat,
                    onCheckedChange = {
                        bcnCompat = it
                        selectedFeatures = if (it) selectedFeatures + "textureCompressionBC"
                        else selectedFeatures - "textureCompressionBC"
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WrapperCatalog.FEATURES.forEach { feat ->
                    val isNative = stockProfile?.features?.get(feat.key) == true
                    val isSel = selectedFeatures.contains(feat.key)
                    FilterChip(
                        selected = isSel,
                        onClick = {
                            selectedFeatures = if (isSel) selectedFeatures - feat.key else selectedFeatures + feat.key
                            if (feat.key == "textureCompressionBC") bcnCompat = !isSel
                        },
                        label = {
                            Text(
                                if (isNative) "${feat.title} ✓" else feat.title,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }
            }
        }

        // 5. Overrides & Workarounds
        InjectorCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = null, tint = InjectorColors.Primary, modifier = Modifier.size(18.dp))
                Text("Overrides & Workarounds", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
            }

            SelectorBox(
                label = "Versão Vulkan API Reportada",
                selectedText = apiChoices.firstOrNull { it.first == apiOverride }?.second ?: apiChoices.first().second,
                options = apiChoices.map { it.second },
                accent = InjectorColors.Primary,
                onSelected = { label ->
                    apiOverride = apiChoices.firstOrNull { it.second == label }?.first ?: 0
                }
            )

            SelectorBox(
                label = "Forçar Present Mode (Swapchain WSI)",
                selectedText = wsiChoices.firstOrNull { it.first == wsiMode }?.second ?: wsiChoices.first().second,
                options = wsiChoices.map { it.second },
                accent = InjectorColors.Angle,
                onSelected = { label ->
                    wsiMode = wsiChoices.firstOrNull { it.second == label }?.first ?: -1
                }
            )

            SelectorBox(
                label = "GPU Spoof (para jogos com whitelist de GPU)",
                selectedText = spoofChoices.firstOrNull { it.first == spoofPreset }?.second ?: spoofChoices.first().second,
                options = spoofChoices.map { it.second },
                accent = InjectorColors.Vulkan,
                onSelected = { label ->
                    spoofPreset = spoofChoices.firstOrNull { it.second == label }?.first ?: "NONE"
                }
            )

            if (spoofPreset == "CUSTOM") {
                OutlinedTextField(
                    value = customSpoofName,
                    onValueChange = { customSpoofName = it },
                    label = { Text("Nome da GPU para reportar") },
                    placeholder = { Text("Ex: Adreno (TM) 750") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            WrapperSwitchRow(
                title = "Filtro Seguro vkCreateDevice",
                subtitle = "Remove extensões/features emuladas ao criar o VkDevice real (evita VK_ERROR_EXTENSION_NOT_PRESENT).",
                checked = stripUnsupported,
                onCheckedChange = { stripUnsupported = it }
            )
            WrapperSwitchRow(
                title = "Stubs Seguros de Entry-Points",
                subtitle = "Fornece funções no-op seguras para chamadas de extensões emuladas (evita crash SIGSEGV).",
                checked = safeShims,
                onCheckedChange = { safeShims = it }
            )
            WrapperSwitchRow(
                title = "Anisotropia 16x",
                subtitle = "Garante maxSamplerAnisotropy >= 16x nos limites da GPU.",
                checked = clampAnisotropy,
                onCheckedChange = { clampAnisotropy = it }
            )
        }

        // 6. Build Wrapper CTA
        val totalExts = selectedExtensions.size + customExtensions.size
        GradientActionButton(
            text = "Gerar Wrapper (.zip) · +$totalExts exts · +${selectedFeatures.size} feats",
            icon = Icons.Rounded.Build,
            brush = InjectorColors.VulkanGradient,
            contentColor = Color.White,
            enabled = !busy && wrapperName.isNotBlank(),
            onClick = {
                val targetDrv = if (selectedBaseId == "STOCK") null
                else drivers.firstOrNull { it.id == selectedBaseId }
                val (spoofName, spoofVendor) = when (spoofPreset) {
                    "ADRENO_740" -> "Adreno (TM) 740" to 0x5143
                    "MALI_G720" -> "Mali-G720-Immortalis MC12" to 0x13B5
                    "CUSTOM" -> customSpoofName.trim() to 0
                    else -> "" to 0
                }
                val apiLabel = apiChoices.firstOrNull { it.first == apiOverride }?.second ?: ""
                onBuildWrapper(
                    WrapperBuildConfig(
                        wrapperName = wrapperName.trim(),
                        targetDriver = targetDrv,
                        stockHalPathHint = stockProfile?.stockHalPath.orEmpty(),
                        selectedExtensions = selectedExtensions,
                        customExtensions = customExtensions,
                        selectedFeatures = selectedFeatures,
                        apiVersionOverride = apiOverride,
                        apiVersionLabel = apiLabel.removePrefix("Forçar Vulkan ").trim(),
                        wsiPresentMode = wsiMode,
                        bcnCompat = bcnCompat,
                        clampAnisotropy = clampAnisotropy,
                        spoofDeviceName = spoofName,
                        spoofVendorId = spoofVendor,
                        stripUnsupported = stripUnsupported,
                        safeShims = safeShims
                    )
                )
            },
            modifier = Modifier.fillMaxWidth()
        )

        // 7. Last Built Wrapper Ready Card + 1-Tap Live Probe!
        if (lastWrapperResult != null) {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Success.copy(alpha = 0.65f),
                accentGlow = InjectorColors.Success
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = InjectorColors.Success, modifier = Modifier.size(20.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Wrapper Pronto & Importado!", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                        Text(lastWrapperResult.importedDriver.name, color = InjectorColors.SuccessBright, style = MaterialTheme.typography.labelMedium)
                    }
                    StatusPill("+${lastWrapperResult.totalExtensionsAdded} exts", InjectorColors.Vulkan)
                }
                Text(
                    "Binário ARM64 ELF verificado (${lastWrapperResult.embeddedPayloadBytes} bytes gravados no slot .data) · Salvo em ${lastWrapperResult.downloadsHint} e já disponível na lista de Drivers.",
                    color = InjectorColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                GradientActionButton(
                    text = "Testar Wrapper Agora (Probe Nativo)",
                    icon = Icons.Rounded.Science,
                    brush = InjectorColors.SuccessGradient,
                    contentColor = Color.White,
                    enabled = !busy,
                    onClick = { onProbeDriver(lastWrapperResult.importedDriver) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Inline Probe Feedback when testing wrapper
        if (probeResult != null && lastWrapperResult != null && probeResult.driverLabel == lastWrapperResult.importedDriver.name) {
            val newlyAddedExts = remember(probeResult, stockProfile) {
                if (probeResult.success && stockProfile != null && stockProfile.success && probeResult.extensions.isNotEmpty()) {
                    (probeResult.extensions - stockProfile.extensions).sorted()
                } else {
                    emptyList()
                }
            }
            val accent = if (probeResult.success) InjectorColors.Success else InjectorColors.Danger
            val wrapperTagActive = probeResult.success && (
                newlyAddedExts.isNotEmpty() ||
                    probeResult.driverInfo.contains("[") ||
                    (stockProfile != null && stockProfile.success && (
                        probeResult.extensionCount != stockProfile.extensions.size ||
                            probeResult.apiVersion != stockProfile.apiVersion ||
                            probeResult.deviceName != stockProfile.deviceName
                        ))
                )
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = accent.copy(alpha = 0.6f),
                accentGlow = accent
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            if (probeResult.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text("Resultado do Teste do Wrapper", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    }
                    if (probeResult.success) {
                        StatusPill(
                            if (wrapperTagActive) "WRAPPER ATIVO ✓" else "CARREGADO",
                            if (wrapperTagActive) InjectorColors.Success else InjectorColors.Warning,
                            leadingDot = true
                        )
                    }
                }
                if (probeResult.success) {
                    if (stockProfile != null && stockProfile.success) {
                        val extDelta = probeResult.extensionCount - stockProfile.extensions.size
                        val deltaSign = if (extDelta >= 0) "+$extDelta" else "$extDelta"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HeroStatTile(
                                label = "Extensões",
                                value = "${stockProfile.extensions.size} → ${probeResult.extensionCount} ($deltaSign)",
                                accent = if (extDelta > 0) InjectorColors.Success else InjectorColors.Primary,
                                modifier = Modifier.weight(1f)
                            )
                            HeroStatTile(
                                label = "Vulkan API",
                                value = if (stockProfile.apiVersion != probeResult.apiVersion) {
                                    "${stockProfile.apiVersion} → ${probeResult.apiVersion}"
                                } else {
                                    probeResult.apiVersion
                                },
                                accent = InjectorColors.Vulkan,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Text(
                        "GPU: ${probeResult.deviceName}\nVulkan API: ${probeResult.apiVersion} · ${probeResult.extensionCount} extensões\nDriver: ${probeResult.driverName} (${probeResult.driverInfo}) · ${probeResult.elapsedMs}ms",
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (newlyAddedExts.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 140.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(InjectorColors.ConsoleBg)
                                .border(1.dp, InjectorColors.Success.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                                .verticalScroll(rememberScrollState())
                                .padding(9.dp)
                        ) {
                            Text(
                                "Confirmadas no Vulkan (+${newlyAddedExts.size}):\n" + newlyAddedExts.joinToString("\n") { "✓ $it" },
                                color = InjectorColors.SuccessBright,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                    }
                    if (probeResult.hookStatus.isNotBlank()) {
                        Text(
                            "Hook: ${probeResult.hookStatus}",
                            color = InjectorColors.TextMuted,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                } else {
                    Text("Erro: ${probeResult.error}", color = InjectorColors.Danger, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun WrapperSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(InjectorColors.Surface)
            .padding(horizontal = 11.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.labelLarge)
            Text(subtitle, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelSmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
