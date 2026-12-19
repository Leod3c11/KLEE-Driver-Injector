package dev.klee.driverinjector.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.EmbeddedTerminalState
import dev.klee.driverinjector.PanvkBuildRecipe
import dev.klee.driverinjector.PanvkCloudConfig
import dev.klee.driverinjector.PanvkCloudRun
import dev.klee.driverinjector.PanvkForgeCatalog
import dev.klee.driverinjector.PanvkForgeEngine
import dev.klee.driverinjector.PanvkHardwareTelemetry
import dev.klee.driverinjector.PanvkReleasePackage
import dev.klee.driverinjector.PanvkRuntimeTuning
import dev.klee.driverinjector.TerminalLineKind
import dev.klee.driverinjector.VulkanDriverPackage
import dev.klee.driverinjector.ui.components.GradientActionButton
import dev.klee.driverinjector.ui.components.HeroStatTile
import dev.klee.driverinjector.ui.components.InjectorCard
import dev.klee.driverinjector.ui.components.SectionHeader
import dev.klee.driverinjector.ui.components.SelectorBox
import dev.klee.driverinjector.ui.components.StatusPill
import dev.klee.driverinjector.ui.theme.InjectorColors
import java.util.Locale

@Composable
fun PanvkForgeScreen(
    telemetry: PanvkHardwareTelemetry,
    hasRoot: Boolean,
    cloudConfig: PanvkCloudConfig,
    cloudRuns: List<PanvkCloudRun>,
    ownForgeReleases: List<PanvkReleasePackage>,
    communityReleases: List<PanvkReleasePackage>,
    lastImportedPanvk: VulkanDriverPackage?,
    terminalState: EmbeddedTerminalState,
    progressText: String?,
    busy: Boolean,
    onSaveCloudConfig: (PanvkCloudConfig) -> Unit,
    onDispatchCloudBuild: (PanvkCloudConfig, PanvkBuildRecipe) -> Unit,
    onRefreshCloudRuns: () -> Unit,
    onRefreshCommunityHub: () -> Unit,
    onDownloadAndImportRelease: (PanvkReleasePackage) -> Unit,
    onSaveLocalScript: (PanvkBuildRecipe) -> Unit,
    onCopyLocalScript: (PanvkBuildRecipe) -> Unit,
    onApplyRuntimeTuningToPanvkApps: (PanvkRuntimeTuning) -> Unit,
    onProbeDriver: (VulkanDriverPackage) -> Unit,
    onSetTerminalUseRoot: (Boolean) -> Unit,
    onRunTerminalCommand: (String) -> Unit,
    onRunTerminalAudit: () -> Unit,
    onRunTerminalAutoSetup: () -> Unit,
    onRunTerminalBuildPanvk: (PanvkBuildRecipe) -> Unit,
    onStopTerminalProcess: () -> Unit,
    onClearTerminal: () -> Unit,
    onCopyTerminalOutput: () -> Unit,
    onImportBuiltZip: (String) -> Unit
) {
    val context = LocalContext.current

    // 3 Forge Modes: CLOUD | COMMUNITY | LOCAL
    var activeMode by remember { mutableStateOf("CLOUD") }

    // Recipe state seeded automatically from detected Mali silicon!
    var buildName by remember(telemetry.recommendedProfileId) {
        mutableStateOf("PanVK-KLEE-${telemetry.recommendedProfileId.substringBefore("-").uppercase()}")
    }
    var sourcePreset by remember { mutableStateOf("jimvulkan") }
    var customRepoUrl by remember { mutableStateOf("") }
    var gitRef by remember { mutableStateOf("") }
    var archProfile by remember(telemetry.recommendedProfileId) { mutableStateOf(telemetry.recommendedProfileId) }
    var buildType by remember { mutableStateOf("release") }
    var androidApi by remember { mutableIntStateOf(31) }
    var cpuTuning by remember { mutableStateOf("armv8.2-a+fp16+dotprod") }
    var enableLto by remember { mutableStateOf(false) }
    var align16k by remember { mutableStateOf(true) }
    var enableGralloc by remember { mutableStateOf(true) }
    var stripSymbols by remember { mutableStateOf(true) }
    var publishRelease by remember { mutableStateOf(true) }
    var extraMesonArgs by remember { mutableStateOf("") }
    var customPatchUrl by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }

    // Cloud config inputs
    var ghRepo by remember(cloudConfig.repoFullName) { mutableStateOf(cloudConfig.repoFullName) }
    var ghBranch by remember(cloudConfig.branch) { mutableStateOf(cloudConfig.branch) }
    var ghToken by remember(cloudConfig.githubToken) { mutableStateOf(cloudConfig.githubToken) }
    var showToken by remember { mutableStateOf(false) }

    // Runtime Tuning state
    var allowExperimental by remember { mutableStateOf(true) }
    var selectedDebugFlags by remember { mutableStateOf(setOf("precompile")) }
    var wsiPresentMode by remember { mutableStateOf("auto") }
    var disableShaderCache by remember { mutableStateOf(false) }

    val currentRecipe = remember(
        buildName, sourcePreset, customRepoUrl, gitRef, archProfile, buildType,
        androidApi, cpuTuning, enableLto, align16k, enableGralloc, stripSymbols,
        extraMesonArgs, customPatchUrl, publishRelease
    ) {
        PanvkBuildRecipe(
            buildName = buildName.trim().ifBlank { "PanVK-KLEE-Custom" },
            sourcePreset = sourcePreset,
            customRepoUrl = customRepoUrl.trim(),
            gitRef = gitRef.trim(),
            archProfile = archProfile,
            buildType = buildType,
            androidApi = androidApi,
            cpuTuning = cpuTuning,
            enableLto = enableLto,
            align16k = align16k,
            enableGralloc = enableGralloc,
            stripSymbols = stripSymbols,
            extraMesonArgs = extraMesonArgs.trim(),
            customPatchUrl = customPatchUrl.trim(),
            publishRelease = publishRelease
        )
    }

    val currentTuning = remember(allowExperimental, selectedDebugFlags, wsiPresentMode, disableShaderCache) {
        PanvkRuntimeTuning(
            allowExperimentalDriver = allowExperimental,
            debugFlags = selectedDebugFlags,
            wsiPresentMode = wsiPresentMode,
            disableShaderCache = disableShaderCache
        )
    }

    LaunchedEffect(activeMode) {
        if (activeMode == "COMMUNITY" && communityReleases.isEmpty()) {
            onRefreshCommunityHub()
        } else if (activeMode == "CLOUD" && cloudRuns.isEmpty()) {
            onRefreshCloudRuns()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = "PanVK Forge",
            subtitle = "Estúdio dedicado para compilar & turbinar Mesa PanVK",
            badge = "MESA",
            icon = Icons.Rounded.LocalFireDepartment,
            iconAccent = InjectorColors.Panvk,
            trailing = {
                OutlinedButton(
                    onClick = {
                        if (activeMode == "COMMUNITY") onRefreshCommunityHub() else onRefreshCloudRuns()
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Sync", style = MaterialTheme.typography.labelMedium)
                }
            }
        )

        if (progressText != null) {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Panvk.copy(alpha = 0.72f),
                accentGlow = InjectorColors.Panvk
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = InjectorColors.Panvk)
                    Text(progressText, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // 1. Mali Silicon & Kernel Telemetry Card
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = (if (telemetry.isMaliGpu) InjectorColors.Panvk else InjectorColors.Warning).copy(alpha = 0.55f),
            accentGlow = if (telemetry.isMaliGpu) InjectorColors.Panvk else InjectorColors.Warning
        ) {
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
                            .background(InjectorColors.Panvk.copy(alpha = 0.16f))
                            .border(1.dp, InjectorColors.Panvk.copy(alpha = 0.4f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, tint = InjectorColors.Panvk, modifier = Modifier.size(21.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(telemetry.gpuName, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${telemetry.archFamily} · ${telemetry.backendType} · SoC ${telemetry.socHardware.ifBlank { "arm64" }}",
                            color = InjectorColors.TextSecondary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                StatusPill(
                    if (telemetry.isMaliGpu) telemetry.archVersion else "NÃO-MALI",
                    if (telemetry.isMaliGpu) InjectorColors.Panvk else InjectorColors.Warning,
                    leadingDot = true
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HeroStatTile(
                    label = "/dev/mali0",
                    value = when {
                        telemetry.devMaliPresent -> "Presente ✓"
                        else -> "Ausente"
                    },
                    accent = if (telemetry.devMaliPresent) InjectorColors.Success else InjectorColors.Warning,
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    label = "Perfil Ideal",
                    value = telemetry.recommendedProfileId.substringBefore("-").uppercase(),
                    accent = InjectorColors.Panvk,
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    label = "Página / API",
                    value = "${telemetry.pageSizeKb}KB · SDK ${telemetry.androidSdk}",
                    accent = InjectorColors.Primary,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // 2. 3-Way Mode Selector (Cloud Compiler | Community Hub | Local Script)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(InjectorColors.Surface)
                .border(1.dp, InjectorColors.Border, RoundedCornerShape(14.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ForgeModeTab(
                label = "Compilar Nuvem",
                icon = Icons.Rounded.CloudUpload,
                selected = activeMode == "CLOUD",
                onClick = { activeMode = "CLOUD" },
                modifier = Modifier.weight(1f)
            )
            ForgeModeTab(
                label = "Builds Prontas",
                icon = Icons.Rounded.CloudDownload,
                selected = activeMode == "COMMUNITY",
                onClick = { activeMode = "COMMUNITY" },
                modifier = Modifier.weight(1f)
            )
            ForgeModeTab(
                label = "Terminal Local",
                icon = Icons.Rounded.Terminal,
                selected = activeMode == "LOCAL",
                onClick = { activeMode = "LOCAL" },
                modifier = Modifier.weight(1f)
            )
        }

        // Last imported PanVK quick probe card
        if (lastImportedPanvk != null) {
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
                        Text("PanVK Importado na Lista de Drivers!", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                        Text("${lastImportedPanvk.name} (${lastImportedPanvk.primaryLibName})", color = InjectorColors.SuccessBright, style = MaterialTheme.typography.labelMedium)
                    }
                }
                GradientActionButton(
                    text = "Testar PanVK Agora (Probe Nativo)",
                    icon = Icons.Rounded.Science,
                    brush = InjectorColors.SuccessGradient,
                    contentColor = Color.White,
                    enabled = !busy,
                    onClick = { onProbeDriver(lastImportedPanvk) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // =========================================================================
        // MODE 1 & 3: MESA PANVK BUILD RECIPE CONFIGURATOR
        // =========================================================================
        if (activeMode == "CLOUD" || activeMode == "LOCAL") {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Panvk.copy(alpha = 0.45f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, tint = InjectorColors.Panvk, modifier = Modifier.size(18.dp))
                    Text("Receita de Compilação Mesa PanVK", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                }

                OutlinedTextField(
                    value = buildName,
                    onValueChange = { buildName = it },
                    label = { Text("Nome da Build (.adpkg.zip)") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Fonte do Código-Fonte PanVK", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    PanvkForgeCatalog.SOURCES.forEach { src ->
                        val sel = sourcePreset == src.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (sel) InjectorColors.Panvk.copy(alpha = 0.14f) else InjectorColors.Surface)
                                .border(
                                    1.dp,
                                    if (sel) InjectorColors.Panvk.copy(alpha = 0.65f) else InjectorColors.BorderSubtle,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable { sourcePreset = src.id }
                                .padding(horizontal = 11.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            RadioButton(selected = sel, onClick = { sourcePreset = src.id }, modifier = Modifier.size(20.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(src.title, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.labelLarge)
                                    StatusPill(src.badge, if (sel) InjectorColors.Panvk else InjectorColors.Primary)
                                }
                                Text(src.subtitle, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                if (sourcePreset == "upstream") {
                    OutlinedTextField(
                        value = customRepoUrl,
                        onValueChange = { customRepoUrl = it },
                        label = { Text("URL Git Customizada (vazio = Mesa GitLab oficial)") },
                        placeholder = { Text("https://github.com/usuario/mesa-panvk.git") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                val profileOptions = remember { PanvkForgeCatalog.PROFILES.map { it.id to "${it.title} · ${it.gpus}" } }
                SelectorBox(
                    label = "Perfil de Arquitetura Mali",
                    selectedText = profileOptions.firstOrNull { it.first == archProfile }?.second ?: profileOptions.first().second,
                    options = profileOptions.map { it.second },
                    accent = InjectorColors.Panvk,
                    onSelected = { label ->
                        archProfile = profileOptions.firstOrNull { it.second == label }?.first ?: telemetry.recommendedProfileId
                    }
                )

                val buildTypeOpts = remember {
                    listOf(
                        "release" to "Release (-O3 · Máximo FPS)",
                        "debugoptimized" to "DebugOptimized (-O2 · Estável + Símbolos)",
                        "minsize" to "MinSize (-Os · Menor Binário)"
                    )
                }
                SelectorBox(
                    label = "Otimização do Compilador (Meson)",
                    selectedText = buildTypeOpts.firstOrNull { it.first == buildType }?.second ?: buildTypeOpts.first().second,
                    options = buildTypeOpts.map { it.second },
                    accent = InjectorColors.Primary,
                    onSelected = { label -> buildType = buildTypeOpts.firstOrNull { it.second == label }?.first ?: "release" }
                )

                val apiOpts = remember {
                    listOf(
                        29 to "Android API 29 (Android 10+ · Máxima compatibilidade)",
                        31 to "Android API 31 (Android 12+ · Padrão Mesa 27)",
                        33 to "Android API 33 (Android 13+)",
                        34 to "Android API 34 (Android 14–16)"
                    )
                }
                SelectorBox(
                    label = "Android NDK Target API",
                    selectedText = apiOpts.firstOrNull { it.first == androidApi }?.second ?: apiOpts[1].second,
                    options = apiOpts.map { it.second },
                    accent = InjectorColors.Vulkan,
                    onSelected = { label -> androidApi = apiOpts.firstOrNull { it.second == label }?.first ?: 31 }
                )

                val cpuOpts = remember {
                    listOf(
                        "armv8.2-a+fp16+dotprod" to "ARMv8.2-A + FP16 + DotProd (Cortex-X4 / A720 / Dimensity)",
                        "armv8.2-a" to "ARMv8.2-A (Intermediário moderno)",
                        "armv8-a" to "ARMv8-A (Universal compatível com todos ARM64)"
                    )
                }
                SelectorBox(
                    label = "Instruções CPU ARM64 (-march)",
                    selectedText = cpuOpts.firstOrNull { it.first == cpuTuning }?.second ?: cpuOpts.first().second,
                    options = cpuOpts.map { it.second },
                    accent = InjectorColors.Angle,
                    onSelected = { label -> cpuTuning = cpuOpts.firstOrNull { it.second == label }?.first ?: "armv8.2-a+fp16+dotprod" }
                )

                ForgeSwitchRow(
                    title = "Alinhamento ELF 16 KB (Android 15/16)",
                    subtitle = "Passa -Wl,-z,max-page-size=16384 no linker para carregar sem erro em dispositivos 16 KB.",
                    checked = align16k,
                    onCheckedChange = { align16k = it }
                )
                ForgeSwitchRow(
                    title = "Backend Gralloc Android (AHB / libui)",
                    subtitle = "Gera stubs gralloc para compatibilidade total de Swapchain e SurfaceFlinger.",
                    checked = enableGralloc,
                    onCheckedChange = { enableGralloc = it }
                )
                ForgeSwitchRow(
                    title = "ThinLTO (-Db_lto=true)",
                    subtitle = "Otimização em tempo de link (melhora performance do compilador de shaders; build ~3 min mais longo).",
                    checked = enableLto,
                    onCheckedChange = { enableLto = it }
                )
                ForgeSwitchRow(
                    title = "Strip Símbolos (llvm-strip)",
                    subtitle = "Compacta libvulkan_panfrost.so de ~120 MB para ~18–26 MB (~6 MB no .zip).",
                    checked = stripSymbols,
                    onCheckedChange = { stripSymbols = it }
                )

                // Expandable Advanced Section (Custom Patch URL, Git Ref, Extra Meson Args)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InjectorColors.Surface)
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Avançado: Branch, Patch .diff e Flags Meson", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
                    Icon(
                        if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = InjectorColors.Panvk,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (showAdvanced) {
                    OutlinedTextField(
                        value = gitRef,
                        onValueChange = { gitRef = it },
                        label = { Text("Branch / Tag / Commit (opcional)") },
                        placeholder = { Text("Ex: main, v1.7.0 ou hash do commit") },
                        singleLine = true,
                        shape = RoundedCornerShape(11.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = customPatchUrl,
                        onValueChange = { customPatchUrl = it },
                        label = { Text("URL de Patch (.patch / .diff) para git apply") },
                        placeholder = { Text("https://github.com/.../commit/abc123.patch") },
                        singleLine = true,
                        shape = RoundedCornerShape(11.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = extraMesonArgs,
                        onValueChange = { extraMesonArgs = it },
                        label = { Text("Flags Meson Extras") },
                        placeholder = { Text("Ex: -Dpanfrost-kmds=kbase -Db_ndebug=true") },
                        singleLine = true,
                        shape = RoundedCornerShape(11.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // =========================================================================
        // MODE 1: CLOUD GITHUB ACTIONS COMPILER + LIVE PIPELINE MONITOR
        // =========================================================================
        if (activeMode == "CLOUD") {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Primary.copy(alpha = 0.45f)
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
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = InjectorColors.Primary, modifier = Modifier.size(18.dp))
                        Text("Conexão GitHub Actions (Compilação Real)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    }
                    StatusPill(
                        if (ghToken.isNotBlank()) "TOKEN OK" else "SEM TOKEN",
                        if (ghToken.isNotBlank()) InjectorColors.Success else InjectorColors.Warning
                    )
                }
                Text(
                    "Dispara o workflow panvk-forge.yml no servidor Linux x86_64 gratuito do GitHub (compila Mesa C/C++ + LLVM + NDK r27c de verdade e publica o .adpkg.zip pronto para baixar aqui!).",
                    color = InjectorColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ghRepo,
                        onValueChange = { ghRepo = it },
                        label = { Text("Repositório (dono/repo)") },
                        singleLine = true,
                        shape = RoundedCornerShape(11.dp),
                        modifier = Modifier.weight(1.6f)
                    )
                    OutlinedTextField(
                        value = ghBranch,
                        onValueChange = { ghBranch = it },
                        label = { Text("Branch") },
                        singleLine = true,
                        shape = RoundedCornerShape(11.dp),
                        modifier = Modifier.weight(0.8f)
                    )
                }
                OutlinedTextField(
                    value = ghToken,
                    onValueChange = { ghToken = it },
                    label = { Text("GitHub Personal Access Token (permissão Actions: Write)") },
                    placeholder = { Text("ghp_... ou github_pat_...") },
                    singleLine = true,
                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showToken = !showToken }) {
                            Icon(
                                if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(11.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                ForgeSwitchRow(
                    title = "Publicar Release Automática (1-Toque)",
                    subtitle = "Anexa o .adpkg.zip como pré-release para baixar direto no app sem sair da tela.",
                    checked = publishRelease,
                    onCheckedChange = { publishRelease = it }
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onSaveCloudConfig(PanvkCloudConfig(ghRepo.trim(), ghBranch.trim(), ghToken.trim()))
                        },
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Salvar Token", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/tokens/new?scopes=repo,workflow&description=KLEE-PanVK-Forge")))
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Criar Token", style = MaterialTheme.typography.labelMedium)
                    }
                }
                GradientActionButton(
                    text = "Compilar PanVK na Nuvem Agora",
                    icon = Icons.Rounded.RocketLaunch,
                    brush = InjectorColors.PanvkGradient,
                    contentColor = Color.White,
                    enabled = !busy,
                    onClick = {
                        val cfg = PanvkCloudConfig(ghRepo.trim(), ghBranch.trim(), ghToken.trim())
                        onSaveCloudConfig(cfg)
                        onDispatchCloudBuild(cfg, currentRecipe)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Live Cloud Runs Monitor
            InjectorCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Monitor de Compilações na Nuvem", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = onRefreshCloudRuns, enabled = !busy) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Atualizar", style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (cloudRuns.isEmpty()) {
                    Text(
                        "Nenhuma compilação PanVK Forge registrada ainda neste repositório. Configure sua receita acima e toque em 'Compilar PanVK na Nuvem Agora'.",
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    cloudRuns.take(3).forEach { run ->
                        val (statusLabel, statusColor) = when {
                            run.status != "completed" -> "COMPILANDO..." to InjectorColors.Panvk
                            run.conclusion == "success" -> "CONCLUÍDO ✓" to InjectorColors.Success
                            else -> "FALHOU (${run.conclusion})" to InjectorColors.Danger
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(InjectorColors.Surface)
                                .border(1.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    run.displayTitle,
                                    color = InjectorColors.TextPrimary,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                StatusPill(statusLabel, statusColor, leadingDot = true)
                            }
                            Text("Início UTC: ${run.createdAt}", color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelSmall)
                            if (run.steps.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    run.steps.forEach { st ->
                                        val (icon, tint) = when {
                                            st.status == "completed" && st.conclusion == "success" -> Icons.Rounded.CheckCircle to InjectorColors.Success
                                            st.status == "completed" && st.conclusion != "skipped" -> Icons.Rounded.ErrorOutline to InjectorColors.Danger
                                            st.status == "in_progress" -> Icons.Rounded.HourglassTop to InjectorColors.Panvk
                                            else -> Icons.Rounded.HourglassTop to InjectorColors.TextMuted
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(13.dp))
                                            Text(st.name, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                            if (run.htmlUrl.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(run.htmlUrl))) }
                                    },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                ) {
                                    Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Abrir logs no GitHub", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }

                // Own compiled PanVK Forge releases ready for 1-tap download!
                if (ownForgeReleases.isNotEmpty()) {
                    HorizontalDivider(color = InjectorColors.BorderSubtle)
                    Text("Suas Builds PanVK Compiladas (Download 1-Toque)", color = InjectorColors.PanvkBright, style = MaterialTheme.typography.labelLarge)
                    ownForgeReleases.forEach { rel ->
                        PanvkReleaseCard(
                            release = rel,
                            busy = busy,
                            onDownload = { onDownloadAndImportRelease(rel) }
                        )
                    }
                }
            }
        }

        // =========================================================================
        // MODE 2: COMMUNITY PANVK HUB (1-TAP DOWNLOAD & IMPORT — ZERO TOKEN!)
        // =========================================================================
        if (activeMode == "COMMUNITY") {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Panvk.copy(alpha = 0.5f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Hub Comunitário PanVK (Ao Vivo)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Builds reais compiladas dos projetos open-source (sem precisar de token) — 1 toque baixa e importa direto para Drivers!",
                            color = InjectorColors.TextMuted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                if (communityReleases.isEmpty()) {
                    Text(
                        "Toque em 'Sync' acima para consultar as últimas versões PanVK no GitHub.",
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        communityReleases.forEach { rel ->
                            PanvkReleaseCard(
                                release = rel,
                                busy = busy,
                                onDownload = { onDownloadAndImportRelease(rel) }
                            )
                        }
                    }
                }
            }
        }

        // =========================================================================
        // MODE 3: EMBEDDED INTERACTIVE TERMINAL (100% INSIDE KLEE DRIVER INJECTOR)
        // =========================================================================
        if (activeMode == "LOCAL") {
            var cmdInput by remember { mutableStateOf("") }
            var showScriptPreview by remember { mutableStateOf(false) }
            val termScroll = rememberScrollState()
            val generatedScript = remember(currentRecipe) { PanvkForgeEngine.generateLocalBuildScript(currentRecipe) }

            LaunchedEffect(terminalState.lines.size) {
                termScroll.animateScrollTo(termScroll.maxValue)
            }

            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = (if (terminalState.running) InjectorColors.Panvk else InjectorColors.Primary).copy(alpha = 0.6f),
                accentGlow = if (terminalState.running) InjectorColors.Panvk else InjectorColors.Primary
            ) {
                // Terminal Header & Status
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Terminal, contentDescription = null, tint = InjectorColors.Panvk, modifier = Modifier.size(19.dp))
                        Column {
                            Text("Compilador Local Automático", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (terminalState.running) terminalState.activeLabel.ifBlank { "Executando..." }
                                else if (terminalState.envReady) {
                                    "${if (terminalState.useRootShell) "Root Chroot" else "PRoot Sem Root"} · Ubuntu 24.04 + LLVM 18 + NDK r30 ✓"
                                } else {
                                    "${if (terminalState.useRootShell) "Root Chroot" else "PRoot Sem Root"} · 2 passos (baixar → compilar)"
                                },
                                color = if (terminalState.envReady && !terminalState.running) InjectorColors.SuccessBright else InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val (pillTxt, pillCol) = when {
                            terminalState.running -> "RODANDO" to InjectorColors.Panvk
                            terminalState.envReady -> "AMBIENTE PRONTO" to InjectorColors.Success
                            else -> "SEM ROOT OK" to InjectorColors.Primary
                        }
                        StatusPill(pillTxt, pillCol, leadingDot = true)
                        IconButton(onClick = onCopyTerminalOutput, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Copiar log", tint = InjectorColors.TextSecondary, modifier = Modifier.size(16.dp))
                        }
                        IconButton(onClick = onClearTerminal, enabled = !terminalState.running, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "Limpar", tint = InjectorColors.TextSecondary, modifier = Modifier.size(17.dp))
                        }
                    }
                }

                // Live Download / Setup Progress Bar (during Step 1)
                if (terminalState.running && terminalState.setupProgressPercent != null) {
                    val pct = terminalState.setupProgressPercent.coerceIn(0, 100)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                terminalState.activeLabel.ifBlank { "Preparando ambiente..." },
                                color = InjectorColors.Primary,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "$pct%",
                                color = InjectorColors.PanvkBright,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                            color = InjectorColors.Panvk,
                            trackColor = InjectorColors.Surface
                        )
                    }
                }

                // 2-STEP AUTOMATIC WORKFLOW PANEL (or Stop button when running)
                if (terminalState.running) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = InjectorColors.Panvk)
                        Button(
                            onClick = onStopTerminalProcess,
                            colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Danger, contentColor = Color.White),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).height(42.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Parar Processo (Ctrl+C)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // PASSO 1: Download & Install Ubuntu 24.04 ARM64 + LLVM 18 + Meson + Ninja + NDK r30
                        if (!terminalState.envReady) {
                            GradientActionButton(
                                text = "1. Baixar e Preparar Ambiente Automático",
                                icon = Icons.Rounded.Download,
                                brush = InjectorColors.PrimaryGradient,
                                contentColor = Color.White,
                                enabled = !busy,
                                onClick = onRunTerminalAutoSetup,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                "Funciona SEM ROOT (PRoot integrado)! Baixa e instala automaticamente Ubuntu 24.04 ARM64 (~30 MB), Clang/LLVM 18, Meson, Ninja, Glslang e Android NDK r30 ARM64 (~160 MB) direto no app.",
                                color = InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(InjectorColors.Success.copy(alpha = 0.12f))
                                    .border(1.dp, InjectorColors.Success.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = InjectorColors.Success, modifier = Modifier.size(16.dp))
                                    Text(
                                        "1. Ambiente Ubuntu ARM64 + NDK r30 Pronto (${if (terminalState.useRootShell) "Root" else "PRoot"})",
                                        color = InjectorColors.SuccessBright,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(
                                    onClick = onRunTerminalAutoSetup,
                                    enabled = !busy,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                ) {
                                    Text("Atualizar", style = MaterialTheme.typography.labelSmall, color = InjectorColors.Primary)
                                }
                            }
                        }

                        // PASSO 2: Start PanVK Compilation + Auto-Import into Drivers
                        GradientActionButton(
                            text = "2. Começar a Compilar PanVK",
                            icon = Icons.Rounded.PlayArrow,
                            brush = InjectorColors.PanvkGradient,
                            contentColor = Color.White,
                            enabled = !busy,
                            onClick = { onRunTerminalBuildPanvk(currentRecipe) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Environment Mode & Quick Diagnostic Shell Chips
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = !terminalState.useRootShell,
                        onClick = { onSetTerminalUseRoot(false) },
                        enabled = !terminalState.running,
                        label = { Text("PRoot (Sem Root)", style = MaterialTheme.typography.labelSmall) }
                    )
                    if (hasRoot) {
                        FilterChip(
                            selected = terminalState.useRootShell,
                            onClick = { onSetTerminalUseRoot(true) },
                            enabled = !terminalState.running,
                            label = { Text("Root Chroot (Rápido)", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                    FilledTonalButton(
                        onClick = onRunTerminalAudit,
                        enabled = !terminalState.running,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = InjectorColors.Primary.copy(alpha = 0.16f),
                            contentColor = InjectorColors.Primary
                        )
                    ) {
                        Text("Checar Ambiente", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                    listOf("ls -la", "clang --version", "meson --version", "git --version", "df -h /").forEach { quickCmd ->
                        AssistChip(
                            onClick = { onRunTerminalCommand(quickCmd) },
                            enabled = !terminalState.running,
                            label = {
                                Text(quickCmd, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace))
                            }
                        )
                    }
                }

                // Live OLED Colorized Terminal Viewport
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(300.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF03060C))
                        .border(1.dp, InjectorColors.Border, RoundedCornerShape(12.dp))
                        .verticalScroll(termScroll)
                        .padding(10.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        terminalState.lines.forEach { line ->
                            val lineColor = when (line.kind) {
                                TerminalLineKind.COMMAND -> InjectorColors.Primary
                                TerminalLineKind.HEADER -> InjectorColors.PanvkBright
                                TerminalLineKind.SUCCESS -> InjectorColors.SuccessBright
                                TerminalLineKind.ERROR -> InjectorColors.Danger
                                TerminalLineKind.WARNING -> InjectorColors.Warning
                                TerminalLineKind.NORMAL -> InjectorColors.TextSecondary
                            }
                            Text(
                                text = line.text,
                                color = lineColor,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = if (line.kind == TerminalLineKind.COMMAND || line.kind == TerminalLineKind.HEADER) FontWeight.SemiBold else FontWeight.Normal
                                )
                            )
                        }
                    }
                }

                // Interactive Shell Command Prompt ($ ...)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = cmdInput,
                        onValueChange = { cmdInput = it },
                        placeholder = { Text("$ digite um comando shell (ex: ls, git, meson)...", style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)) },
                        singleLine = true,
                        enabled = !terminalState.running,
                        shape = RoundedCornerShape(11.dp),
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (cmdInput.isNotBlank() && !terminalState.running) {
                                    onRunTerminalCommand(cmdInput)
                                    cmdInput = ""
                                }
                            }
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            if (cmdInput.isNotBlank()) {
                                onRunTerminalCommand(cmdInput)
                                cmdInput = ""
                            }
                        },
                        enabled = !terminalState.running && cmdInput.isNotBlank(),
                        shape = RoundedCornerShape(11.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = InjectorColors.Panvk.copy(alpha = 0.22f),
                            contentColor = InjectorColors.PanvkBright
                        ),
                        modifier = Modifier.height(48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Executar", modifier = Modifier.size(18.dp))
                    }
                }

                // Auto-detected compiled .adpkg.zip ready to import!
                if (!terminalState.detectedZipPath.isNullOrBlank()) {
                    val zipPath = terminalState.detectedZipPath
                    val zipName = zipPath.substringAfterLast('/')
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(InjectorColors.Success.copy(alpha = 0.14f))
                            .border(1.dp, InjectorColors.Success.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Driver PanVK Compilado Detectado!", color = InjectorColors.SuccessBright, style = MaterialTheme.typography.labelLarge)
                            Text(zipName, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        FilledTonalButton(
                            onClick = { onImportBuiltZip(zipPath) },
                            enabled = !busy,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = InjectorColors.Success,
                                contentColor = Color.White
                            )
                        ) {
                            Text("Importar", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Collapsible Script Preview & Export
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InjectorColors.Surface)
                        .clickable { showScriptPreview = !showScriptPreview }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.Code, contentDescription = null, tint = InjectorColors.Primary, modifier = Modifier.size(16.dp))
                        Text("Ver / Exportar Script build_panvk.sh", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
                    }
                    Icon(
                        if (showScriptPreview) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = InjectorColors.Primary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (showScriptPreview) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp, max = 200.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(InjectorColors.ConsoleBg)
                            .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(
                            generatedScript,
                            color = InjectorColors.SuccessBright,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onSaveLocalScript(currentRecipe) },
                            enabled = !busy,
                            shape = RoundedCornerShape(11.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Salvar .sh", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { onCopyLocalScript(currentRecipe) },
                            enabled = !busy,
                            shape = RoundedCornerShape(11.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Copiar .sh", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        // =========================================================================
        // 4. PANVK RUNTIME TUNING STUDIO (PAN_MESA_DEBUG + MESA_VK_*)
        // =========================================================================
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = InjectorColors.Vulkan.copy(alpha = 0.45f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = null, tint = InjectorColors.Panvk, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Tuning Runtime do PanVK (Variáveis Mesa)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Aplique flags PAN_MESA_DEBUG e MESA_VK_* diretamente em todos os apps configurados com PanVK.",
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }

            ForgeSwitchRow(
                title = "PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1",
                subtitle = "Obrigatório em várias builds PanVK para liberar GPU Mali CSF/Valhall experimentais.",
                checked = allowExperimental,
                onCheckedChange = { allowExperimental = it }
            )

            Text("Flags PAN_MESA_DEBUG", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PanvkForgeCatalog.DEBUG_FLAGS.forEach { (flag, _) ->
                    val sel = selectedDebugFlags.contains(flag)
                    FilterChip(
                        selected = sel,
                        onClick = {
                            selectedDebugFlags = if (sel) selectedDebugFlags - flag else selectedDebugFlags + flag
                        },
                        label = { Text(flag, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)) }
                    )
                }
            }

            val wsiOpts = remember {
                listOf(
                    "auto" to "Automático (App)",
                    "immediate" to "immediate (Sem V-Sync / Menor Input Lag)",
                    "mailbox" to "mailbox (Triple Buffer Suave)",
                    "fifo" to "fifo (V-Sync Travado)"
                )
            }
            SelectorBox(
                label = "MESA_VK_WSI_PRESENT_MODE",
                selectedText = wsiOpts.firstOrNull { it.first == wsiPresentMode }?.second ?: wsiOpts.first().second,
                options = wsiOpts.map { it.second },
                accent = InjectorColors.Panvk,
                onSelected = { label -> wsiPresentMode = wsiOpts.firstOrNull { it.second == label }?.first ?: "auto" }
            )

            ForgeSwitchRow(
                title = "Desativar Cache de Shaders (MESA_SHADER_CACHE_DISABLE)",
                subtitle = "Útil para diagnosticar corrupção de shader cache após trocar de build PanVK.",
                checked = disableShaderCache,
                onCheckedChange = { disableShaderCache = it }
            )

            val envPreview = currentTuning.toEnvMap()
            if (envPreview.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InjectorColors.ConsoleBg)
                        .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(9.dp)
                ) {
                    Text(
                        envPreview.entries.joinToString("\n") { "${it.key}=${it.value}" },
                        color = InjectorColors.PanvkBright,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }

            GradientActionButton(
                text = "Aplicar Tuning em Todos os Apps com PanVK",
                icon = Icons.Rounded.AutoFixHigh,
                brush = InjectorColors.VulkanGradient,
                contentColor = Color.White,
                enabled = !busy,
                onClick = { onApplyRuntimeTuningToPanvkApps(currentTuning) },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun ForgeModeTab(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) InjectorColors.Panvk.copy(alpha = 0.22f) else Color.Transparent
    val fg = if (selected) InjectorColors.PanvkBright else InjectorColors.TextMuted
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .then(
                if (selected) Modifier.border(1.dp, InjectorColors.Panvk.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                else Modifier
            )
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PanvkReleaseCard(
    release: PanvkReleasePackage,
    busy: Boolean,
    onDownload: () -> Unit
) {
    val sizeMb = String.format(Locale.US, "%.1f MB", release.assetSizeBytes / (1024.0 * 1024.0))
    val borderColor = when {
        release.isFromOwnForge -> InjectorColors.Success.copy(alpha = 0.5f)
        release.recommendedForDevice -> InjectorColors.Panvk.copy(alpha = 0.55f)
        else -> InjectorColors.BorderSubtle
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(InjectorColors.Surface)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(release.repoLabel, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${release.tagName} · ${release.publishedAt} · $sizeMb",
                    color = InjectorColors.TextMuted,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            if (release.isFromOwnForge) {
                StatusPill("SUA BUILD ✓", InjectorColors.Success)
            } else if (release.recommendedForDevice) {
                StatusPill("IDEAL P/ SUA GPU", InjectorColors.Panvk)
            }
        }
        Text(
            release.assetName,
            color = InjectorColors.Primary,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        FilledTonalButton(
            onClick = onDownload,
            enabled = !busy,
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = InjectorColors.Panvk.copy(alpha = 0.2f),
                contentColor = InjectorColors.PanvkBright
            ),
            modifier = Modifier.fillMaxWidth().height(38.dp)
        ) {
            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Baixar & Importar ($sizeMb)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun ForgeSwitchRow(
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
