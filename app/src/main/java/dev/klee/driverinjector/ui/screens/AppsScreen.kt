package dev.klee.driverinjector.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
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
import dev.klee.driverinjector.AppDriverRule
import dev.klee.driverinjector.AppGraphicsApiInfo
import dev.klee.driverinjector.DeviceSystemStatus
import dev.klee.driverinjector.ExternalArchivePreview
import dev.klee.driverinjector.GraphicsApiKind
import dev.klee.driverinjector.InstalledAppEntry
import dev.klee.driverinjector.MesaEnvPresets
import dev.klee.driverinjector.NoRootPatchedBundle
import dev.klee.driverinjector.VulkanDriverPackage
import dev.klee.driverinjector.VulkanVerificationResult
import dev.klee.driverinjector.ui.components.AppIconAvatar
import dev.klee.driverinjector.ui.components.GradientActionButton
import dev.klee.driverinjector.ui.components.HeroStatTile
import dev.klee.driverinjector.ui.components.InjectorCard
import dev.klee.driverinjector.ui.components.SectionHeader
import dev.klee.driverinjector.ui.components.SelectorBox
import dev.klee.driverinjector.ui.components.StatusPill
import dev.klee.driverinjector.ui.components.VerificationCard
import dev.klee.driverinjector.ui.theme.InjectorColors
import java.util.Locale

@Composable
fun AppsScreen(
    systemStatus: DeviceSystemStatus,
    forceNoRootMode: Boolean,
    rules: List<AppDriverRule>,
    installedApps: List<InstalledAppEntry>,
    drivers: List<VulkanDriverPackage>,
    patchedPackages: Set<String>,
    installedRulePackages: Set<String>,
    installedEmbeddedStatus: Map<String, dev.klee.driverinjector.patcher.ApkPatcherEngine.InstalledEmbeddedStatus>,
    rootBackupPackages: Set<String>,
    noRootBundles: Map<String, NoRootPatchedBundle>,
    externalPreview: ExternalArchivePreview?,
    externalBundle: NoRootPatchedBundle?,
    appGraphicsApis: Map<String, AppGraphicsApiInfo>,
    lastVerification: VulkanVerificationResult?,
    progressText: String?,
    busy: Boolean,
    onToggleForceNoRoot: (Boolean) -> Unit,
    onRecheckRoot: () -> Unit,
    onRequestShizuku: () -> Unit,
    onLoadApps: () -> Unit,
    onDetectApi: (String) -> Unit,
    onSaveRule: (AppDriverRule) -> Unit,
    onDeleteRule: (String) -> Unit,
    onInjectRoot: (AppDriverRule) -> Unit,
    onRestoreRoot: (AppDriverRule) -> Unit,
    onLaunchApp: (AppDriverRule) -> Unit,
    onVerifyNow: (AppDriverRule) -> Unit,
    onBuildNoRootApk: (AppDriverRule) -> Unit,
    onInstallNoRootApk: (String) -> Unit,
    onUninstallOriginal: (String) -> Unit,
    onApplyAngleNow: (AppDriverRule) -> Unit,
    onCopyAdbAngle: (String, Boolean) -> Unit,
    onInspectExternalArchive: (Uri) -> Unit,
    onDismissExternalPreview: () -> Unit,
    onPatchExternalArchive: (ExternalArchivePreview, String, Map<String, String>, Boolean, Boolean) -> Unit,
    onInstallExternalBundle: () -> Unit,
    onDismissExternalBundle: () -> Unit
) {
    val effectiveRoot = systemStatus.hasRoot && !forceNoRootMode
    val effectiveShizuku = !effectiveRoot && systemStatus.hasShizuku

    var showPicker by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<AppDriverRule?>(null) }
    var editingIsNew by remember { mutableStateOf(false) }
    var confirmInjectRule by remember { mutableStateOf<AppDriverRule?>(null) }
    var confirmRestoreRule by remember { mutableStateOf<AppDriverRule?>(null) }

    val externalArchiveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) onInspectExternalArchive(uri)
    }

    val modeAccent = when {
        effectiveRoot -> InjectorColors.Success
        effectiveShizuku -> InjectorColors.Angle
        else -> InjectorColors.Vulkan
    }
    val modeTitle = when {
        effectiveRoot -> "Modo Root · 1-Toque"
        effectiveShizuku -> "Modo Shizuku · Power"
        else -> "Modo Sem Root · Universal"
    }
    val modeBadge = when {
        effectiveRoot -> "ROOT"
        effectiveShizuku -> "SHIZUKU"
        else -> "NO-ROOT"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = "KLEE Injector",
            subtitle = "PanVK · Turnip · Sem Zygisk",
            badge = "v1.4.1",
            icon = Icons.Rounded.Memory,
            iconAccent = modeAccent
        )

        // Quick Action Bar (+ App / .APK .XAPK)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            GradientActionButton(
                text = "Adicionar App",
                icon = Icons.Rounded.Add,
                brush = InjectorColors.PrimaryGradient,
                contentColor = Color.White,
                enabled = !busy,
                onClick = {
                    if (installedApps.isEmpty()) onLoadApps()
                    showPicker = true
                },
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { externalArchiveLauncher.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier.height(42.dp),
                shape = RoundedCornerShape(13.dp),
                border = ButtonDefaults.outlinedButtonBorder(enabled = !busy).copy(
                    brush = androidx.compose.ui.graphics.SolidColor(InjectorColors.Vulkan.copy(alpha = 0.55f))
                ),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = InjectorColors.Vulkan),
                contentPadding = PaddingValues(horizontal = 14.dp)
            ) {
                Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(".APK / .XAPK", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
            }
        }

        // Hero Mode & Live Telemetry Card
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = modeAccent.copy(alpha = 0.52f),
            accentGlow = modeAccent
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(modeAccent.copy(alpha = 0.16f))
                            .border(1.dp, modeAccent.copy(alpha = 0.36f), RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (effectiveShizuku) Icons.Rounded.Bolt else Icons.Rounded.Security,
                            contentDescription = null,
                            tint = modeAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(modeTitle, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (effectiveRoot || effectiveShizuku) systemStatus.rootDetail
                            else if (systemStatus.shizukuAlive && !systemStatus.shizukuGranted) systemStatus.rootDetail
                            else "Embute driver .zip + assinatura original no APK",
                            color = InjectorColors.TextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                StatusPill(modeBadge, modeAccent, leadingDot = true)
            }

            // Telemetry Stat Strip
            val injectedCount = remember(rules, patchedPackages) {
                rules.count { patchedPackages.contains(it.packageName) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HeroStatTile("Apps", "${rules.size}", InjectorColors.TextPrimary, Modifier.weight(1f))
                HeroStatTile("Injetados", "$injectedCount", InjectorColors.Success, Modifier.weight(1f))
                HeroStatTile("Drivers", "${drivers.size}", InjectorColors.Vulkan, Modifier.weight(1f))
            }

            if (systemStatus.hasRoot) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(InjectorColors.Surface.copy(alpha = 0.7f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Exportar APK Sem Root (com driver embutido)",
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Switch(checked = forceNoRootMode, onCheckedChange = onToggleForceNoRoot)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        when {
                            effectiveShizuku -> "Instalação silenciosa, ANGLE e logcat prontos."
                            systemStatus.shizukuAlive && !systemStatus.shizukuGranted ->
                                "Shizuku ativo! Toque em Autorizar para modo 1-toque."
                            else -> "KernelSU, Magisk ou Shizuku? Revalide abaixo."
                        },
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (systemStatus.shizukuAlive && !systemStatus.shizukuGranted) {
                            FilledTonalButton(
                                onClick = onRequestShizuku,
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = InjectorColors.Angle.copy(alpha = 0.22f),
                                    contentColor = InjectorColors.Angle
                                )
                            ) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Autorizar", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        OutlinedButton(
                            onClick = onRecheckRoot,
                            enabled = !busy,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Revalidar", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        if (progressText != null) {
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Vulkan.copy(alpha = 0.72f),
                accentGlow = InjectorColors.Vulkan
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(13.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = InjectorColors.Vulkan)
                    Column {
                        Text("Processando APK...", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                        Text(progressText, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // External Archive Ready Card (.apk / .apks / .xapk)
        if (externalBundle != null) {
            val extIsInstalled = installedRulePackages.contains(externalBundle.packageName)
            val extIsPatched = patchedPackages.contains(externalBundle.packageName)
            val extNeedsUninstallFirst = extIsInstalled && !extIsPatched
            val canPrivilegedInstall = effectiveRoot || systemStatus.hasShizuku

            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = InjectorColors.Success.copy(alpha = 0.65f),
                accentGlow = InjectorColors.Success
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AppIconAvatar(
                        packageName = externalBundle.packageName,
                        appLabel = externalBundle.appLabel,
                        size = 44.dp,
                        statusDotColor = InjectorColors.Success
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            externalBundle.appLabel,
                            color = InjectorColors.TextPrimary,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "APK Externo Pronto · ${externalBundle.downloadsHint}",
                            color = InjectorColors.SuccessBright,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismissExternalBundle, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Fechar", tint = InjectorColors.TextMuted, modifier = Modifier.size(16.dp))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    StatusPill("${externalBundle.apkFiles.size} APK(s)", InjectorColors.Success)
                    StatusPill("VK: ${externalBundle.driverTitle}", InjectorColors.Vulkan)
                    if (externalBundle.originalSignature != null) StatusPill("SIG Original ✓", InjectorColors.Primary)
                    if (externalBundle.envCount > 0) StatusPill("ENV: ${externalBundle.envCount}", InjectorColors.Angle)
                }

                if (externalBundle.hasObbNotice) {
                    Text(
                        "⚠ Este .xapk possui OBB. Copie os arquivos OBB para Android/obb/${externalBundle.packageName}/ após instalar.",
                        color = InjectorColors.Warning,
                        style = MaterialTheme.typography.labelSmall
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (extNeedsUninstallFirst) {
                        OutlinedButton(
                            onClick = { onUninstallOriginal(externalBundle.packageName) },
                            enabled = !busy,
                            modifier = Modifier.height(42.dp),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Text(if (canPrivilegedInstall) "Desinstalar" else "1. Desinstalar", maxLines = 1)
                        }
                    }
                    GradientActionButton(
                        text = if (canPrivilegedInstall) {
                            "Instalar (${if (effectiveRoot) "Root" else "Shizuku"} · 1 Toque)"
                        } else if (extNeedsUninstallFirst) {
                            "2. Instalar APK"
                        } else {
                            "Instalar APK"
                        },
                        icon = Icons.Rounded.DownloadDone,
                        brush = InjectorColors.SuccessGradient,
                        contentColor = Color.White,
                        enabled = !busy,
                        onClick = onInstallExternalBundle,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        if (lastVerification != null) {
            VerificationCard(lastVerification)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Meus Apps & Jogos",
                color = InjectorColors.TextSecondary,
                style = MaterialTheme.typography.labelLarge
            )
            StatusPill("${rules.size} configurado(s)", InjectorColors.Primary)
        }

        if (rules.isEmpty()) {
            InjectorCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(InjectorColors.Primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Apps, contentDescription = null, tint = InjectorColors.Primary, modifier = Modifier.size(26.dp))
                    }
                    Text("Nenhum app configurado", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Importe um driver Vulkan .zip na aba Drivers e toque em \"Adicionar App\" ou \".APK / .XAPK\" acima para começar.",
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            rules.forEach { rule ->
                val driverDisplay = if (rule.vulkanDriverId == "SYSTEM") null
                else drivers.firstOrNull { it.id == rule.vulkanDriverId }?.name ?: "Driver Removido"
                val isPatched = patchedPackages.contains(rule.packageName)
                val hasBackup = rootBackupPackages.contains(rule.packageName)
                val bundle = noRootBundles[rule.packageName]
                val api = appGraphicsApis[rule.packageName]
                val installedEmb = installedEmbeddedStatus[rule.packageName]
                val needsNoRootRebuild = !effectiveRoot && driverDisplay != null && (
                    !isPatched ||
                        installedEmb == null ||
                        installedEmb.driverId != rule.vulkanDriverId ||
                        installedEmb.envVars != rule.envVars ||
                        (rule.preserveOriginalSignature && !installedEmb.hasOrigSig && rule.originalSigBase64.isNotBlank())
                    )

                val cardAccent = when {
                    needsNoRootRebuild && isPatched -> InjectorColors.Warning.copy(alpha = 0.58f)
                    isPatched -> InjectorColors.Success.copy(alpha = 0.52f)
                    driverDisplay != null -> InjectorColors.Vulkan.copy(alpha = 0.42f)
                    else -> InjectorColors.Border
                }

                InjectorCard(
                    modifier = Modifier.fillMaxWidth(),
                    accentBorder = cardAccent,
                    accentGlow = when {
                        needsNoRootRebuild && isPatched -> InjectorColors.Warning
                        isPatched -> InjectorColors.Success
                        else -> null
                    }
                ) {
                    // Top Row: Real App Icon + Title + Package + Compact Edit/Delete
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AppIconAvatar(
                            packageName = rule.packageName,
                            appLabel = rule.appLabel,
                            size = 48.dp,
                            statusDotColor = when {
                                needsNoRootRebuild && isPatched -> InjectorColors.Warning
                                isPatched -> InjectorColors.Success
                                else -> null
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                rule.appLabel,
                                color = InjectorColors.TextPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                rule.packageName,
                                color = InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (api != null) {
                                Text(
                                    api.detail,
                                    color = apiColor(api.kind),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(
                                onClick = {
                                    editingIsNew = false
                                    editingRule = rule
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Editar", tint = InjectorColors.Primary, modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = { onDeleteRule(rule.packageName) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remover", tint = InjectorColors.Danger, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    // Status Pills Strip
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isPatched && !needsNoRootRebuild) {
                            StatusPill("Injetado", InjectorColors.Success, leadingDot = true)
                        } else if (isPatched && needsNoRootRebuild) {
                            StatusPill("⚠ Mudanças pendentes", InjectorColors.Warning, leadingDot = true)
                        }
                        driverDisplay?.let { StatusPill(it, InjectorColors.Vulkan) }
                        if (api != null) {
                            val label = when (api.kind) {
                                GraphicsApiKind.VULKAN_NATIVE -> "Vulkan${if (api.runtimeConfirmed) " ✓" else ""}"
                                GraphicsApiKind.OPENGL_ES -> "OpenGL ES${if (api.runtimeConfirmed) " ✓" else ""}"
                                GraphicsApiKind.HYBRID -> "Vulkan / GLES"
                                GraphicsApiKind.UNKNOWN -> "Java / UI"
                            }
                            StatusPill(label, apiColor(api.kind))
                            if (api.antiTamperWarning != null) StatusPill("⚠ Anti-Tamper", InjectorColors.Warning)
                        }
                        if (rule.forceVulkanAngle) StatusPill("ANGLE", InjectorColors.Angle)
                        if (rule.preserveOriginalSignature) {
                            StatusPill(
                                if (rule.originalSigSha256.isNotBlank()) "SIG Salva ✓" else "SIG Spoof",
                                InjectorColors.SuccessBright
                            )
                        }
                        if (rule.envVars.isNotEmpty()) StatusPill("ENV · ${rule.envVars.size}", InjectorColors.Primary)
                    }

                    if (effectiveRoot) {
                        // Root Mode Actions
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            GradientActionButton(
                                text = if (isPatched) "Lançar" else "Abrir",
                                icon = Icons.Rounded.PlayArrow,
                                brush = if (isPatched && driverDisplay != null) InjectorColors.SuccessGradient else InjectorColors.PrimaryGradient,
                                contentColor = Color.White,
                                enabled = !busy,
                                onClick = { onLaunchApp(rule) },
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(
                                onClick = { onVerifyNow(rule) },
                                enabled = !busy,
                                modifier = Modifier.height(42.dp),
                                shape = RoundedCornerShape(13.dp)
                            ) {
                                Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Verificar", style = MaterialTheme.typography.labelLarge)
                            }
                        }

                        if (!isPatched) {
                            FilledTonalButton(
                                onClick = { confirmInjectRule = rule },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().height(40.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = InjectorColors.Vulkan.copy(alpha = 0.16f),
                                    contentColor = InjectorColors.Vulkan
                                )
                            ) {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Injetar Driver (Root · 1 Toque)", fontWeight = FontWeight.SemiBold)
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = { confirmInjectRule = rule },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f).height(38.dp),
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = InjectorColors.Vulkan.copy(alpha = 0.14f),
                                        contentColor = InjectorColors.Vulkan
                                    )
                                ) {
                                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Atualizar Patch", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                }
                                if (hasBackup) {
                                    OutlinedButton(
                                        onClick = { confirmRestoreRule = rule },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f).height(38.dp),
                                        shape = RoundedCornerShape(11.dp)
                                    ) {
                                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Restaurar", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    } else {
                        // Shizuku / No-Root Mode Actions
                        if (isPatched && needsNoRootRebuild && bundle == null) {
                            Text(
                                "⚠ Você alterou o driver, variáveis ou assinatura. Gere e instale o APK abaixo para aplicar no app.",
                                color = InjectorColors.Warning,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        GradientActionButton(
                            text = when {
                                driverDisplay == null -> "Selecione um driver .zip (lápis)"
                                isPatched && needsNoRootRebuild -> "Gerar APK Atualizado (Aplicar Mudanças)"
                                else -> "Gerar APK com Driver Embutido"
                            },
                            icon = Icons.Rounded.Build,
                            brush = InjectorColors.VulkanGradient,
                            contentColor = Color.White,
                            enabled = !busy && driverDisplay != null,
                            onClick = { confirmInjectRule = rule },
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (bundle != null) {
                            val isCurrentlyInstalled = installedRulePackages.contains(rule.packageName)
                            val needsUninstallFirst = isCurrentlyInstalled && !isPatched
                            val envInfo = if (bundle.envCount > 0) " · ${bundle.envCount} env" else ""
                            val sigInfo = if (bundle.originalSignature != null) " · SIG ✓" else ""

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(InjectorColors.Surface)
                                    .border(1.dp, InjectorColors.Success.copy(alpha = 0.32f), RoundedCornerShape(13.dp))
                                    .padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "APK pronto (${bundle.apkFiles.size} arq. · ${bundle.driverTitle}$envInfo$sigInfo) em ${bundle.downloadsHint}",
                                    color = InjectorColors.SuccessBright,
                                    style = MaterialTheme.typography.labelSmall
                                )

                                if (effectiveShizuku) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (needsUninstallFirst) {
                                            OutlinedButton(
                                                onClick = { onUninstallOriginal(rule.packageName) },
                                                enabled = !busy,
                                                modifier = Modifier.height(40.dp),
                                                shape = RoundedCornerShape(11.dp)
                                            ) {
                                                Text("Desinstalar", maxLines = 1, style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                        GradientActionButton(
                                            text = "Instalar (Shizuku · 1 Toque)",
                                            icon = Icons.Rounded.Bolt,
                                            brush = InjectorColors.SuccessGradient,
                                            contentColor = Color.White,
                                            enabled = !busy,
                                            onClick = { onInstallNoRootApk(rule.packageName) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                } else {
                                    Text(
                                        when {
                                            needsUninstallFirst -> "⚠ Passo 1: desinstale o original antes de instalar (assinatura diferente)."
                                            isPatched -> "✓ Assinatura KLEE já presente — toque direto em '2. Instalar'."
                                            else -> "✓ Original removido! Toque em '2. Instalar'."
                                        },
                                        color = if (needsUninstallFirst) InjectorColors.Warning else InjectorColors.SuccessBright,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (needsUninstallFirst) {
                                            Button(
                                                onClick = { onUninstallOriginal(rule.packageName) },
                                                enabled = !busy,
                                                modifier = Modifier.weight(1f).height(40.dp),
                                                shape = RoundedCornerShape(11.dp),
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = InjectorColors.Warning,
                                                    contentColor = Color.Black
                                                )
                                            ) {
                                                Text("1. Desinstalar", fontWeight = FontWeight.Bold, maxLines = 1)
                                            }
                                            OutlinedButton(
                                                onClick = { onInstallNoRootApk(rule.packageName) },
                                                enabled = !busy,
                                                modifier = Modifier.weight(1f).height(40.dp),
                                                shape = RoundedCornerShape(11.dp)
                                            ) {
                                                Icon(Icons.Rounded.DownloadDone, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("2. Instalar", maxLines = 1)
                                            }
                                        } else {
                                            if (isCurrentlyInstalled) {
                                                OutlinedButton(
                                                    onClick = { onUninstallOriginal(rule.packageName) },
                                                    enabled = !busy,
                                                    modifier = Modifier.height(40.dp),
                                                    shape = RoundedCornerShape(11.dp)
                                                ) {
                                                    Text("Desinstalar", maxLines = 1)
                                                }
                                            }
                                            GradientActionButton(
                                                text = "2. Instalar",
                                                icon = Icons.Rounded.DownloadDone,
                                                brush = InjectorColors.SuccessGradient,
                                                contentColor = Color.White,
                                                enabled = !busy,
                                                onClick = { onInstallNoRootApk(rule.packageName) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (effectiveShizuku) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                GradientActionButton(
                                    text = if (isPatched) "Lançar" else "Abrir",
                                    icon = Icons.Rounded.PlayArrow,
                                    brush = if (isPatched) InjectorColors.SuccessGradient else InjectorColors.PrimaryGradient,
                                    contentColor = Color.White,
                                    enabled = !busy,
                                    onClick = { onLaunchApp(rule) },
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = { onVerifyNow(rule) },
                                    enabled = !busy,
                                    modifier = Modifier.height(42.dp),
                                    shape = RoundedCornerShape(13.dp)
                                ) {
                                    Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Verificar", maxLines = 1)
                                }
                            }
                            if (rule.forceVulkanAngle || api?.kind == GraphicsApiKind.OPENGL_ES) {
                                FilledTonalButton(
                                    onClick = { onApplyAngleNow(rule) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth().height(38.dp),
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = InjectorColors.Angle.copy(alpha = 0.16f),
                                        contentColor = InjectorColors.Angle
                                    )
                                ) {
                                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        if (rule.forceVulkanAngle) "Aplicar ANGLE ON (Shizuku · 1 Toque)"
                                        else "Aplicar ANGLE OFF (Shizuku · 1 Toque)",
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { onLaunchApp(rule) },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f).height(40.dp),
                                    shape = RoundedCornerShape(11.dp)
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Abrir App", maxLines = 1)
                                }
                                if (rule.forceVulkanAngle || api?.kind == GraphicsApiKind.OPENGL_ES) {
                                    FilledTonalButton(
                                        onClick = { onCopyAdbAngle(rule.packageName, true) },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f).height(40.dp),
                                        shape = RoundedCornerShape(11.dp),
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = InjectorColors.Angle.copy(alpha = 0.16f),
                                            contentColor = InjectorColors.Angle
                                        )
                                    ) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("ADB ANGLE", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }

    confirmInjectRule?.let { target ->
        val antiTamper = appGraphicsApis[target.packageName]?.antiTamperWarning
        AlertDialog(
            onDismissRequest = { confirmInjectRule = null },
            containerColor = InjectorColors.CardElevated,
            shape = RoundedCornerShape(22.dp),
            title = {
                Text(
                    if (effectiveRoot) "Injetar Driver em ${target.appLabel}?"
                    else "Gerar APK com Driver Embutido?",
                    color = InjectorColors.TextPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (antiTamper != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(InjectorColors.Warning.copy(alpha = 0.14f))
                                .border(1.dp, InjectorColors.Warning.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("⚠ Proteção Anti-Tamper Detectada", color = InjectorColors.Warning, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(antiTamper, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val sigLine = if (target.preserveOriginalSignature) {
                        "\n• Salva o certificado X.509 original e ativa emulação de assinatura em runtime (Anti-Check)."
                    } else ""
                    val envLine = if (target.envVars.isNotEmpty()) {
                        "\n• ${target.envVars.size} variável(is) Mesa/PanVK/Turnip serão aplicadas nativamente no boot."
                    } else ""
                    Text(
                        if (effectiveRoot) {
                            "Modo Root:\n" +
                                "1. Faz backup intacto do(s) APK(s) originais.\n" +
                                "2. Injeta libadrenotools + hooks Android 16 (sem Zygisk).\n" +
                                "3. Reassina e instala automaticamente.$sigLine$envLine"
                        } else if (effectiveShizuku) {
                            "Modo Shizuku:\n" +
                                "1. Lê o APK instalado de ${target.appLabel} (inclusive splits).\n" +
                                "2. Embute o driver Vulkan + libadrenotools direto no APK.\n" +
                                "3. Salva em Download/KLEE-Driver-Injector/ para instalar em 1 toque via Shizuku.$sigLine$envLine"
                        } else {
                            "Modo Sem Root:\n" +
                                "1. Lê o APK instalado de ${target.appLabel} (inclusive splits).\n" +
                                "2. Embute o driver Vulkan + libadrenotools direto no APK.\n" +
                                "3. Reassina e salva em Download/KLEE-Driver-Injector/.$sigLine$envLine"
                        },
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val r = target
                        confirmInjectRule = null
                        if (effectiveRoot) onInjectRoot(r) else onBuildNoRootApk(r)
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.VulkanDeep, contentColor = Color.White)
                ) {
                    Text(if (effectiveRoot) "Injetar Agora" else "Gerar APK", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmInjectRule = null }) { Text("Cancelar") }
            }
        )
    }

    confirmRestoreRule?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmRestoreRule = null },
            containerColor = InjectorColors.CardElevated,
            shape = RoundedCornerShape(22.dp),
            title = { Text("Restaurar APK Original?", color = InjectorColors.TextPrimary) },
            text = {
                Text(
                    "Remove a versão modificada de ${target.appLabel} e reinstala o(s) APK(s) originais intactos do backup com a assinatura original da Play Store.",
                    color = InjectorColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val r = target
                        confirmRestoreRule = null
                        onRestoreRoot(r)
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Primary, contentColor = Color.Black)
                ) {
                    Text("Restaurar Original", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRestoreRule = null }) { Text("Cancelar") }
            }
        )
    }

    if (showPicker) {
        AppPickerDialog(
            apps = installedApps,
            busy = busy,
            onDismiss = { showPicker = false },
            onSelect = { entry ->
                showPicker = false
                onDetectApi(entry.packageName)
                val existing = rules.firstOrNull { it.packageName == entry.packageName }
                val cachedApi = appGraphicsApis[entry.packageName]
                editingIsNew = (existing == null)
                editingRule = existing ?: AppDriverRule(
                    packageName = entry.packageName,
                    appLabel = entry.label,
                    vulkanDriverId = drivers.firstOrNull()?.id ?: "SYSTEM",
                    forceVulkanAngle = cachedApi?.kind == GraphicsApiKind.OPENGL_ES
                )
            }
        )
    }

    editingRule?.let { rule ->
        AppRuleEditorDialog(
            initialRule = rule,
            isNewRule = editingIsNew,
            detectedApi = appGraphicsApis[rule.packageName],
            drivers = drivers,
            effectiveRoot = effectiveRoot,
            hasShizuku = effectiveShizuku,
            onDetectApi = { onDetectApi(rule.packageName) },
            onDismiss = { editingRule = null },
            onSave = { updated ->
                editingRule = null
                onSaveRule(updated)
            }
        )
    }

    externalPreview?.let { preview ->
        ExternalArchivePatchDialog(
            preview = preview,
            drivers = drivers,
            busy = busy,
            onDismiss = onDismissExternalPreview,
            onConfirmPatch = { driverId, envVars, preserveOrigSig, addRule ->
                onPatchExternalArchive(preview, driverId, envVars, preserveOrigSig, addRule)
            }
        )
    }
}

private fun apiColor(kind: GraphicsApiKind): Color = when (kind) {
    GraphicsApiKind.VULKAN_NATIVE -> InjectorColors.Vulkan
    GraphicsApiKind.OPENGL_ES -> InjectorColors.Angle
    GraphicsApiKind.HYBRID -> InjectorColors.Primary
    GraphicsApiKind.UNKNOWN -> InjectorColors.TextMuted
}

@Composable
private fun OriginalSignatureOptionCard(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    savedSha256: String,
    savedSubject: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(InjectorColors.Surface)
            .border(
                1.dp,
                if (checked) InjectorColors.Success.copy(alpha = 0.42f) else InjectorColors.Border,
                RoundedCornerShape(13.dp)
            )
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            ) {
                Icon(
                    Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = if (checked) InjectorColors.SuccessBright else InjectorColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
                Column {
                    Text(
                        "Salvar & Emular Assinatura Original",
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        "Guarda o certificado X.509 original e o retorna em runtime (PMS hook) para evitar crash em checks de assinatura.",
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }

        if (savedSha256.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(InjectorColors.ConsoleBg)
                    .border(1.dp, InjectorColors.Success.copy(alpha = 0.28f), RoundedCornerShape(9.dp))
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    "SHA-256 Original Salvo:",
                    color = InjectorColors.SuccessBright,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    savedSha256,
                    color = InjectorColors.TextPrimary,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (savedSubject.isNotBlank()) {
                    Text(
                        savedSubject,
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun MesaEnvVarsEditor(
    envText: String,
    onEnvTextChange: (String) -> Unit
) {
    val parsed = remember(envText) { MesaEnvPresets.parseText(envText) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(13.dp))
            .background(InjectorColors.Surface)
            .border(1.dp, InjectorColors.Border, RoundedCornerShape(13.dp))
            .padding(11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = null, tint = InjectorColors.Primary, modifier = Modifier.size(16.dp))
                Text(
                    "Variáveis Mesa / PanVK / Turnip",
                    color = InjectorColors.TextPrimary,
                    style = MaterialTheme.typography.labelLarge
                )
            }
            if (parsed.isNotEmpty()) {
                StatusPill("${parsed.size} ativa(s)", InjectorColors.Primary)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MesaEnvPresets.ALL.forEach { preset ->
                val isSelected = parsed[preset.key] == preset.value
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        val updated = MesaEnvPresets.togglePreset(parsed, preset)
                        onEnvTextChange(MesaEnvPresets.formatText(updated))
                    },
                    label = {
                        Text(
                            preset.label,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                )
            }
        }

        OutlinedTextField(
            value = envText,
            onValueChange = onEnvTextChange,
            label = { Text("CHAVE=VALOR (uma por linha)", style = MaterialTheme.typography.labelMedium) },
            placeholder = {
                Text(
                    "MESA_VK_WSI_PRESENT_MODE=immediate\nPAN_MESA_DEBUG=noafbc",
                    style = MaterialTheme.typography.labelSmall,
                    color = InjectorColors.TextMuted
                )
            },
            textStyle = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                color = InjectorColors.TextPrimary
            ),
            minLines = 2,
            maxLines = 5,
            shape = RoundedCornerShape(11.dp),
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            "Aplicadas via setenv() nativo antes de o driver Vulkan carregar.",
            color = InjectorColors.TextMuted,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
private fun AppPickerDialog(
    apps: List<InstalledAppEntry>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSelect: (InstalledAppEntry) -> Unit
) {
    var search by remember { mutableStateOf("") }
    var showSystem by remember { mutableStateOf(false) }
    val q = search.trim().lowercase()
    val filtered = remember(apps, q, showSystem) {
        apps.filter { app ->
            (showSystem || !app.isSystem) &&
                (q.isEmpty() || app.label.lowercase().contains(q) || app.packageName.lowercase().contains(q))
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InjectorColors.CardElevated,
        shape = RoundedCornerShape(22.dp),
        title = { Text("Escolher App / Jogo", color = InjectorColors.TextPrimary) },
        text = {
            Column(
                modifier = Modifier.heightIn(min = 280.dp, max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Buscar app ou jogo...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(13.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("${filtered.size} apps encontrados", color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelMedium)
                    FilterChip(selected = showSystem, onClick = { showSystem = !showSystem }, label = { Text("Sistema") })
                }
                if (busy && apps.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        items(filtered, key = { it.packageName }) { app ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(13.dp))
                                    .background(InjectorColors.Surface)
                                    .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(13.dp))
                                    .clickable { onSelect(app) }
                                    .padding(horizontal = 11.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                AppIconAvatar(
                                    packageName = app.packageName,
                                    appLabel = app.label,
                                    size = 38.dp
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        app.label,
                                        color = InjectorColors.TextPrimary,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        app.packageName,
                                        color = InjectorColors.TextMuted,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } }
    )
}

@Composable
private fun AppRuleEditorDialog(
    initialRule: AppDriverRule,
    isNewRule: Boolean,
    detectedApi: AppGraphicsApiInfo?,
    drivers: List<VulkanDriverPackage>,
    effectiveRoot: Boolean,
    hasShizuku: Boolean,
    onDetectApi: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (AppDriverRule) -> Unit
) {
    val driverOptions = remember(drivers) {
        buildList {
            add("SYSTEM" to "Padrão do Sistema")
            drivers.forEach { add(it.id to "${it.name} (${it.primaryLibName})") }
        }
    }
    var driverId by remember { mutableStateOf(initialRule.vulkanDriverId) }
    var forceAngle by remember { mutableStateOf(initialRule.forceVulkanAngle) }
    var userTouchedAngle by remember { mutableStateOf(false) }
    var preserveOrigSig by remember(initialRule.packageName) {
        mutableStateOf(initialRule.preserveOriginalSignature)
    }
    var envText by remember(initialRule.packageName) {
        mutableStateOf(MesaEnvPresets.formatText(initialRule.envVars))
    }

    LaunchedEffect(initialRule.packageName) {
        if (detectedApi == null) onDetectApi()
    }
    LaunchedEffect(detectedApi?.kind, isNewRule) {
        if (isNewRule && !userTouchedAngle && detectedApi != null) {
            when (detectedApi.kind) {
                GraphicsApiKind.OPENGL_ES -> forceAngle = true
                GraphicsApiKind.VULKAN_NATIVE -> forceAngle = false
                else -> {}
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InjectorColors.CardElevated,
        shape = RoundedCornerShape(22.dp),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AppIconAvatar(
                    packageName = initialRule.packageName,
                    appLabel = initialRule.appLabel,
                    size = 40.dp
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(initialRule.appLabel, color = InjectorColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(initialRule.packageName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 470.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val accent = detectedApi?.let { apiColor(it.kind) } ?: InjectorColors.Primary
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(accent.copy(alpha = 0.10f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(13.dp))
                        .padding(11.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("API Gráfica Detectada", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        StatusPill(
                            detectedApi?.let { "${it.kind.shortLabel}${if (it.runtimeConfirmed) " ✓" else ""}" } ?: "Analisando...",
                            accent
                        )
                    }
                    if (detectedApi != null) {
                        Text(detectedApi.detail, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                        val guidance = when (detectedApi.kind) {
                            GraphicsApiKind.VULKAN_NATIVE -> "Recomendado: deixe ANGLE DESLIGADO (app já usa Vulkan diretamente)."
                            GraphicsApiKind.OPENGL_ES -> "Recomendado: ATIVE ANGLE para rodar este app OpenGL ES sobre o driver Vulkan."
                            GraphicsApiKind.HYBRID -> "Suporta ambas APIs: tente ANGLE desligado primeiro; ative se iniciar em OpenGL ES."
                            GraphicsApiKind.UNKNOWN -> "App sem engine nativa dedicada (UI Android padrão)."
                        }
                        Text(guidance, color = accent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                        if (detectedApi.antiTamperWarning != null) {
                            Text("⚠ ${detectedApi.antiTamperWarning}", color = InjectorColors.Warning, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Text("Inspecionando bibliotecas nativas (.so), classes.dex e manifest...", color = InjectorColors.TextMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }

                SelectorBox(
                    label = "Driver Vulkan Customizado (.zip)",
                    selectedText = driverOptions.firstOrNull { it.first == driverId }?.second ?: "Padrão do Sistema",
                    options = driverOptions.map { it.second },
                    accent = InjectorColors.Vulkan,
                    onSelected = { label ->
                        driverId = driverOptions.firstOrNull { it.second == label }?.first ?: "SYSTEM"
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(InjectorColors.Surface)
                        .border(1.dp, InjectorColors.Border, RoundedCornerShape(13.dp))
                        .padding(11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Forçar Vulkan (ANGLE)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.labelLarge)
                        Text(
                            when {
                                effectiveRoot -> "Traduz OpenGL ES para Vulkan automaticamente via Root."
                                hasShizuku -> "Aplica ANGLE em 1 toque diretamente pelo Shizuku sem PC."
                                else -> "Marca para ANGLE (use 'ADB ANGLE' ou ative o Shizuku)."
                            },
                            color = InjectorColors.TextMuted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Switch(
                        checked = forceAngle,
                        onCheckedChange = {
                            userTouchedAngle = true
                            forceAngle = it
                        }
                    )
                }

                OriginalSignatureOptionCard(
                    checked = preserveOrigSig,
                    onCheckedChange = { preserveOrigSig = it },
                    savedSha256 = initialRule.originalSigSha256,
                    savedSubject = initialRule.originalSigSubject
                )

                MesaEnvVarsEditor(
                    envText = envText,
                    onEnvTextChange = { envText = it }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        initialRule.copy(
                            vulkanDriverId = driverId,
                            forceVulkanAngle = forceAngle,
                            preserveOriginalSignature = preserveOrigSig,
                            envVars = MesaEnvPresets.parseText(envText)
                        )
                    )
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Primary, contentColor = Color.Black)
            ) {
                Text("Salvar", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}

@Composable
private fun ExternalArchivePatchDialog(
    preview: ExternalArchivePreview,
    drivers: List<VulkanDriverPackage>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirmPatch: (driverId: String, envVars: Map<String, String>, preserveOrigSig: Boolean, addRule: Boolean) -> Unit
) {
    val driverOptions = remember(drivers) {
        drivers.map { it.id to "${it.name} (${it.primaryLibName})" }
    }
    var selectedDriverId by remember(preview.stageDir.absolutePath, drivers) {
        mutableStateOf(drivers.firstOrNull()?.id)
    }
    var envText by remember(preview.stageDir.absolutePath) { mutableStateOf("") }
    var preserveOrigSig by remember(preview.stageDir.absolutePath) { mutableStateOf(true) }
    var addRule by remember(preview.stageDir.absolutePath) { mutableStateOf(true) }

    val sizeLabel = remember(preview.displaySizeKb) {
        if (preview.displaySizeKb >= 1024) {
            String.format(Locale.US, "%.1f MB", preview.displaySizeKb / 1024.0)
        } else {
            "${preview.displaySizeKb} KB"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InjectorColors.CardElevated,
        shape = RoundedCornerShape(22.dp),
        title = {
            Column {
                Text("Patch de Arquivo Externo", color = InjectorColors.TextPrimary)
                Text(preview.fileName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 470.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(InjectorColors.Surface)
                        .border(1.dp, InjectorColors.Border, RoundedCornerShape(13.dp))
                        .padding(11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    AppIconAvatar(
                        packageName = preview.packageName,
                        appLabel = preview.appLabel,
                        size = 42.dp
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(preview.appLabel, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(preview.packageName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatusPill(if (preview.isBundle) "Bundle (${preview.apkCount} APKs)" else "APK Único", InjectorColors.Primary)
                            if (preview.versionName.isNotBlank()) StatusPill("v${preview.versionName}", InjectorColors.TextSecondary)
                            StatusPill(sizeLabel, InjectorColors.Vulkan)
                        }
                    }
                }

                if (preview.hasObbNotice) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(InjectorColors.Warning.copy(alpha = 0.14f))
                            .border(1.dp, InjectorColors.Warning.copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            "⚠ OBB Detectado no .xapk",
                            color = InjectorColors.Warning,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Todos os splits APK serão re-assinados, mas arquivos OBB devem ser copiados para Android/obb/${preview.packageName}/ após instalar.",
                            color = InjectorColors.TextPrimary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (driverOptions.isEmpty()) {
                    Text(
                        "Nenhum driver Vulkan .zip importado ainda. Vá à aba Drivers e importe um driver antes de aplicar o patch.",
                        color = InjectorColors.Danger,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    SelectorBox(
                        label = "Driver Vulkan para Embutir (.zip)",
                        selectedText = driverOptions.firstOrNull { it.first == selectedDriverId }?.second
                            ?: driverOptions.first().second,
                        options = driverOptions.map { it.second },
                        accent = InjectorColors.Vulkan,
                        onSelected = { label ->
                            selectedDriverId = driverOptions.firstOrNull { it.second == label }?.first
                        }
                    )
                }

                OriginalSignatureOptionCard(
                    checked = preserveOrigSig,
                    onCheckedChange = { preserveOrigSig = it },
                    savedSha256 = preview.originalSignature?.sha256.orEmpty(),
                    savedSubject = preview.originalSignature?.subject.orEmpty()
                )

                MesaEnvVarsEditor(
                    envText = envText,
                    onEnvTextChange = { envText = it }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(InjectorColors.Surface)
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Adicionar também à lista de Apps",
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Switch(checked = addRule, onCheckedChange = { addRule = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val drv = selectedDriverId ?: return@Button
                    onConfirmPatch(drv, MesaEnvPresets.parseText(envText), preserveOrigSig, addRule)
                },
                enabled = !busy && selectedDriverId != null,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.VulkanDeep, contentColor = Color.White)
            ) {
                Text("Embutir & Gerar APK", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}
