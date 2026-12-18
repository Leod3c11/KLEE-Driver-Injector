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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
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
    onPatchExternalArchive: (ExternalArchivePreview, String, Map<String, String>, Boolean) -> Unit,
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = "KLEE Driver Injector",
            subtitle = "Injeção de drivers Vulkan (PanVK / Turnip) · Sem Zygisk",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { externalArchiveLauncher.launch(arrayOf("*/*")) },
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(".APK/.XAPK", style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(
                        onClick = {
                            if (installedApps.isEmpty()) onLoadApps()
                            showPicker = true
                        },
                        enabled = !busy,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("App", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        )

        // Hybrid Mode Status Card (Root / Shizuku / No-Root)
        val modeAccent = when {
            effectiveRoot -> InjectorColors.Success
            effectiveShizuku -> InjectorColors.Angle
            else -> InjectorColors.Primary
        }
        val modeTitle = when {
            effectiveRoot -> "Modo Root (Automático)"
            effectiveShizuku -> "Modo Shizuku (Sem Root · Power)"
            else -> "Modo Sem Root (Universal)"
        }
        val modeBadge = when {
            effectiveRoot -> "ROOT"
            effectiveShizuku -> "SHIZUKU"
            else -> "NO-ROOT"
        }

        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = modeAccent.copy(alpha = 0.5f)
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
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(modeAccent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (effectiveShizuku) Icons.Rounded.Bolt else Icons.Rounded.Security,
                            contentDescription = null,
                            tint = modeAccent
                        )
                    }
                    Column {
                        Text(
                            modeTitle,
                            color = InjectorColors.TextPrimary,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            if (effectiveRoot || effectiveShizuku) systemStatus.rootDetail
                            else if (systemStatus.shizukuAlive && !systemStatus.shizukuGranted) systemStatus.rootDetail
                            else "Embute o driver .zip no APK e instala via Android PackageInstaller",
                            color = InjectorColors.TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                StatusPill(modeBadge, modeAccent)
            }

            if (systemStatus.hasRoot) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Usar Modo Sem Root (exportar APK com driver embutido)",
                        color = InjectorColors.TextMuted,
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
                            effectiveShizuku -> "Shizuku pronto: instale APKs, aplique ANGLE e verifique logcat sem PC."
                            systemStatus.shizukuAlive && !systemStatus.shizukuGranted ->
                                "Shizuku em execução! Toque em Autorizar para ativar ANGLE e instalação 1-toque."
                            else -> "Usa KernelSU/Magisk ou Shizuku? Ative o serviço e toque em Revalidar."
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
                                    containerColor = InjectorColors.Angle.copy(alpha = 0.20f),
                                    contentColor = InjectorColors.Angle
                                )
                            ) {
                                Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Autorizar", style = MaterialTheme.typography.labelMedium)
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
                accentBorder = InjectorColors.Vulkan.copy(alpha = 0.7f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = InjectorColors.Vulkan)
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
                accentBorder = InjectorColors.Success.copy(alpha = 0.65f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "APK Externo Pronto: ${externalBundle.appLabel}",
                            color = InjectorColors.TextPrimary,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            externalBundle.packageName,
                            color = InjectorColors.TextMuted,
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
                    if (externalBundle.envCount > 0) {
                        StatusPill("ENV: ${externalBundle.envCount}", InjectorColors.Primary)
                    }
                }

                Text(
                    "Exportado em ${externalBundle.downloadsHint}",
                    color = InjectorColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )

                if (externalBundle.hasObbNotice) {
                    Text(
                        "⚠ Este .xapk contém arquivos OBB/dados extras. Copie a pasta OBB para Android/obb/${externalBundle.packageName}/ após instalar.",
                        color = InjectorColors.Warning,
                        style = MaterialTheme.typography.labelSmall
                    )
                }

                if (canPrivilegedInstall) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (extNeedsUninstallFirst) {
                            OutlinedButton(
                                onClick = { onUninstallOriginal(externalBundle.packageName) },
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Desinstalar", maxLines = 1)
                            }
                        }
                        Button(
                            onClick = onInstallExternalBundle,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = InjectorColors.Success,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(Icons.Rounded.DownloadDone, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Instalar (${if (effectiveRoot) "Root" else "Shizuku"} · 1 Toque)",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (extNeedsUninstallFirst) {
                            Button(
                                onClick = { onUninstallOriginal(externalBundle.packageName) },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = InjectorColors.Warning,
                                    contentColor = Color.Black
                                )
                            ) {
                                Text("1. Desinstalar", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                        Button(
                            onClick = onInstallExternalBundle,
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = InjectorColors.Success,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(Icons.Rounded.DownloadDone, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (extNeedsUninstallFirst) "2. Instalar" else "Instalar APK",
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        if (lastVerification != null) {
            VerificationCard(lastVerification)
        }

        Text("Apps Configurados (${rules.size})", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelLarge)

        if (rules.isEmpty()) {
            InjectorCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.Apps, contentDescription = null, tint = InjectorColors.Primary)
                    Text(
                        "Nenhum app adicionado ainda. Importe um driver .zip na aba Drivers e toque em \"+ App\" (app instalado) ou \".APK/.XAPK\" (arquivo do armazenamento).",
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

                InjectorCard(
                    modifier = Modifier.fillMaxWidth(),
                    accentBorder = when {
                        isPatched -> InjectorColors.Success.copy(alpha = 0.55f)
                        driverDisplay != null -> InjectorColors.Vulkan.copy(alpha = 0.4f)
                        else -> InjectorColors.Border
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.appLabel, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(rule.packageName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (api != null) {
                                Text(api.detail, color = apiColor(api.kind), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Row {
                            IconButton(onClick = {
                                editingIsNew = false
                                editingRule = rule
                            }) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Editar", tint = InjectorColors.Primary, modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { onDeleteRule(rule.packageName) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remover", tint = InjectorColors.Danger, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isPatched) StatusPill("Injetado ✓", InjectorColors.Success)
                        if (api != null) {
                            val label = when (api.kind) {
                                GraphicsApiKind.VULKAN_NATIVE -> "API: Vulkan${if (api.runtimeConfirmed) " ✓" else ""}"
                                GraphicsApiKind.OPENGL_ES -> "API: OpenGL ES${if (api.runtimeConfirmed) " ✓" else ""}"
                                GraphicsApiKind.HYBRID -> "API: Vulkan / GLES"
                                GraphicsApiKind.UNKNOWN -> "API: Java / UI"
                            }
                            StatusPill(label, apiColor(api.kind))
                            if (api.antiTamperWarning != null) StatusPill("⚠ Anti-Tamper", InjectorColors.Warning)
                        }
                        driverDisplay?.let { StatusPill("VK: $it", InjectorColors.Vulkan) }
                        if (rule.forceVulkanAngle) StatusPill("ANGLE ON", InjectorColors.Angle)
                        if (rule.envVars.isNotEmpty()) StatusPill("ENV: ${rule.envVars.size}", InjectorColors.Primary)
                    }

                    if (effectiveRoot) {
                        // Root Mode Actions: 1-tap Launch + Verify + Inject/Update/Restore
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onLaunchApp(rule) },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isPatched && driverDisplay != null) InjectorColors.Success else InjectorColors.Primary,
                                    contentColor = Color.Black
                                )
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(if (isPatched) "Lançar" else "Abrir", fontWeight = FontWeight.SemiBold)
                            }
                            OutlinedButton(
                                onClick = { onVerifyNow(rule) },
                                enabled = !busy,
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(Icons.Rounded.Radar, contentDescription = null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Verificar")
                            }
                        }

                        if (!isPatched) {
                            FilledTonalButton(
                                onClick = { confirmInjectRule = rule },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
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
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = InjectorColors.Vulkan.copy(alpha = 0.16f),
                                        contentColor = InjectorColors.Vulkan
                                    )
                                ) {
                                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Atualizar", maxLines = 1)
                                }
                                if (hasBackup) {
                                    OutlinedButton(
                                        onClick = { confirmRestoreRule = rule },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Restaurar", maxLines = 1)
                                    }
                                }
                            }
                        }
                    } else {
                        // Shizuku / No-Root Mode Actions: Build Embedded APK -> Install (1-tap Shizuku or 2-step PackageInstaller)
                        Button(
                            onClick = { confirmInjectRule = rule },
                            enabled = !busy && driverDisplay != null,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Vulkan, contentColor = Color.White)
                        ) {
                            Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (driverDisplay == null) "Selecione um driver .zip (lápis)"
                                else "Gerar APK com Driver Embutido",
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        if (bundle != null) {
                            val isCurrentlyInstalled = installedRulePackages.contains(rule.packageName)
                            val needsUninstallFirst = isCurrentlyInstalled && !isPatched
                            val envInfo = if (bundle.envCount > 0) " · ${bundle.envCount} env" else ""
                            Text(
                                "APK pronto (${bundle.apkFiles.size} arquivo(s) · ${bundle.driverTitle}$envInfo) em ${bundle.downloadsHint}",
                                color = InjectorColors.Success,
                                style = MaterialTheme.typography.labelSmall
                            )

                            if (effectiveShizuku) {
                                Text(
                                    if (needsUninstallFirst) {
                                        "⚡ Shizuku ativo: se o original tiver assinatura diferente, desinstale antes ou tente instalar direto."
                                    } else {
                                        "⚡ Shizuku ativo: instalação silenciosa de todos os splits em 1 toque."
                                    },
                                    color = if (needsUninstallFirst) InjectorColors.Warning else InjectorColors.Angle,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (needsUninstallFirst) {
                                        OutlinedButton(
                                            onClick = { onUninstallOriginal(rule.packageName) },
                                            enabled = !busy,
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Text("Desinstalar", maxLines = 1)
                                        }
                                    }
                                    Button(
                                        onClick = { onInstallNoRootApk(rule.packageName) },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = InjectorColors.Success,
                                            contentColor = Color.Black
                                        )
                                    ) {
                                        Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Instalar (Shizuku · 1 Toque)", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                }
                            } else {
                                Text(
                                    when {
                                        needsUninstallFirst -> "⚠ Passo 1 obrigatório: desinstale o app original antes de instalar (assinatura diferente)."
                                        isPatched -> "✓ App já usa assinatura KLEE — pode tocar direto em '2. Instalar' para atualizar o driver."
                                        else -> "✓ Original removido! Agora toque em '2. Instalar' para instalar o APK com driver."
                                    },
                                    color = if (needsUninstallFirst) InjectorColors.Warning else InjectorColors.Success,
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
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = InjectorColors.Warning,
                                                contentColor = Color.Black
                                            )
                                        ) {
                                            Text("1. Desinstalar", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        }
                                        OutlinedButton(
                                            onClick = { onInstallNoRootApk(rule.packageName) },
                                            enabled = !busy,
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp)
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
                                                modifier = Modifier.weight(1f),
                                                shape = RoundedCornerShape(10.dp)
                                            ) {
                                                Text("Desinstalar", maxLines = 1)
                                            }
                                        }
                                        Button(
                                            onClick = { onInstallNoRootApk(rule.packageName) },
                                            enabled = !busy,
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(10.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = InjectorColors.Success,
                                                contentColor = Color.Black
                                            )
                                        ) {
                                            Icon(Icons.Rounded.DownloadDone, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("2. Instalar", fontWeight = FontWeight.SemiBold, maxLines = 1)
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
                                Button(
                                    onClick = { onLaunchApp(rule) },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (isPatched) InjectorColors.Success else InjectorColors.Primary,
                                        contentColor = Color.Black
                                    )
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (isPatched) "Lançar" else "Abrir", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { onVerifyNow(rule) },
                                    enabled = !busy,
                                    shape = RoundedCornerShape(10.dp)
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
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.filledTonalButtonColors(
                                        containerColor = InjectorColors.Angle.copy(alpha = 0.18f),
                                        contentColor = InjectorColors.Angle
                                    )
                                ) {
                                    Icon(Icons.Rounded.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (rule.forceVulkanAngle) "Aplicar ANGLE ON (Shizuku · 1 Toque)"
                                        else "Aplicar ANGLE OFF (Shizuku · 1 Toque)",
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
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
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Abrir App", maxLines = 1)
                                }
                                if (rule.forceVulkanAngle || api?.kind == GraphicsApiKind.OPENGL_ES) {
                                    FilledTonalButton(
                                        onClick = { onCopyAdbAngle(rule.packageName, true) },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(10.dp),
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
        Spacer(Modifier.height(12.dp))
    }

    confirmInjectRule?.let { target ->
        val antiTamper = appGraphicsApis[target.packageName]?.antiTamperWarning
        AlertDialog(
            onDismissRequest = { confirmInjectRule = null },
            containerColor = InjectorColors.CardElevated,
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
                                .clip(RoundedCornerShape(10.dp))
                                .background(InjectorColors.Warning.copy(alpha = 0.14f))
                                .border(1.dp, InjectorColors.Warning.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("⚠ Proteção Anti-Tamper Detectada", color = InjectorColors.Warning, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(antiTamper, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    val envLine = if (target.envVars.isNotEmpty()) {
                        "\n• ${target.envVars.size} variável(is) de ambiente Mesa/PanVK/Turnip serão aplicadas nativamente no boot."
                    } else ""
                    Text(
                        if (effectiveRoot) {
                            "Modo Root:\n" +
                                "1. Faz backup intacto do(s) APK(s) originais.\n" +
                                "2. Injeta libadrenotools + hooks Android 16 (sem Zygisk).\n" +
                                "3. Reassina e instala automaticamente.$envLine\n\n" +
                                "Depois de injetado, você pode trocar de driver e variáveis de ambiente instantaneamente ao tocar em 'Lançar'."
                        } else if (effectiveShizuku) {
                            "Modo Shizuku:\n" +
                                "1. Lê o APK instalado de ${target.appLabel} (inclusive splits).\n" +
                                "2. Embute o driver Vulkan + libadrenotools + variáveis de ambiente direto no APK.\n" +
                                "3. Reassina e salva em Download/KLEE-Driver-Injector/.$envLine\n\n" +
                                "Depois, toque em 'Instalar (Shizuku · 1 Toque)'!"
                        } else {
                            "Modo Sem Root:\n" +
                                "1. Lê o APK instalado de ${target.appLabel} (inclusive splits).\n" +
                                "2. Embute o driver Vulkan selecionado + libadrenotools direto no APK.\n" +
                                "3. Reassina e salva em Download/KLEE-Driver-Injector/.$envLine\n\n" +
                                "Depois, toque em '1. Desinstalar' (para remover a assinatura original) e '2. Instalar'!"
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
                    colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Vulkan, contentColor = Color.White)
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
            title = { Text("Restaurar APK Original?", color = InjectorColors.TextPrimary) },
            text = {
                Text(
                    "Remove a versão modificada de ${target.appLabel} e reinstala o(s) APK(s) originais intactos do backup.",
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
            onConfirmPatch = { driverId, envVars, addRule ->
                onPatchExternalArchive(preview, driverId, envVars, addRule)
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
private fun MesaEnvVarsEditor(
    envText: String,
    onEnvTextChange: (String) -> Unit
) {
    val parsed = remember(envText) { MesaEnvPresets.parseText(envText) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(InjectorColors.Surface)
            .border(1.dp, InjectorColors.Border, RoundedCornerShape(10.dp))
            .padding(10.dp),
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
        title = { Text("Escolher App / Jogo", color = InjectorColors.TextPrimary) },
        text = {
            Column(
                modifier = Modifier.heightIn(min = 260.dp, max = 440.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Buscar app ou jogo...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    singleLine = true,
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
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.packageName }) { app ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(InjectorColors.Surface)
                                    .border(1.dp, InjectorColors.Border, RoundedCornerShape(10.dp))
                                    .clickable { onSelect(app) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Text(app.label, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(app.packageName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
        title = {
            Column {
                Text(initialRule.appLabel, color = InjectorColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(initialRule.packageName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelMedium)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val accent = detectedApi?.let { apiColor(it.kind) } ?: InjectorColors.Primary
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.10f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                        .padding(10.dp),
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
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Forçar Vulkan (ANGLE)", color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            when {
                                effectiveRoot -> "Traduz OpenGL ES para Vulkan automaticamente via Root."
                                hasShizuku -> "Aplica ANGLE em 1 toque diretamente pelo Shizuku sem precisar de PC."
                                else -> "Marca este app para ANGLE (use 'ADB ANGLE' no card ou ative o Shizuku)."
                            },
                            color = InjectorColors.TextMuted,
                            style = MaterialTheme.typography.bodySmall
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
                            envVars = MesaEnvPresets.parseText(envText)
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Primary, contentColor = Color.Black)
            ) {
                Text("Salvar", fontWeight = FontWeight.SemiBold)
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
    onConfirmPatch: (driverId: String, envVars: Map<String, String>, addRule: Boolean) -> Unit
) {
    val driverOptions = remember(drivers) {
        drivers.map { it.id to "${it.name} (${it.primaryLibName})" }
    }
    var selectedDriverId by remember(preview.stageDir.absolutePath, drivers) {
        mutableStateOf(drivers.firstOrNull()?.id)
    }
    var envText by remember(preview.stageDir.absolutePath) { mutableStateOf("") }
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
        title = {
            Column {
                Text("Patch de Arquivo Externo", color = InjectorColors.TextPrimary)
                Text(preview.fileName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(InjectorColors.Surface)
                        .border(1.dp, InjectorColors.Border, RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(preview.appLabel, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    Text(preview.packageName, color = InjectorColors.TextMuted, style = MaterialTheme.typography.labelSmall)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusPill(if (preview.isBundle) "Bundle (${preview.apkCount} APKs)" else "APK Único", InjectorColors.Primary)
                        if (preview.versionName.isNotBlank()) StatusPill("v${preview.versionName}", InjectorColors.TextSecondary)
                        StatusPill(sizeLabel, InjectorColors.Vulkan)
                    }
                }

                if (preview.hasObbNotice) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(InjectorColors.Warning.copy(alpha = 0.14f))
                            .border(1.dp, InjectorColors.Warning.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            "⚠ OBB Detectado no .xapk",
                            color = InjectorColors.Warning,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Todos os splits APK serão re-assinados, mas arquivos OBB devem ser copiados manualmente para Android/obb/${preview.packageName}/ após instalar.",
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

                MesaEnvVarsEditor(
                    envText = envText,
                    onEnvTextChange = { envText = it }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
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
                    onConfirmPatch(drv, MesaEnvPresets.parseText(envText), addRule)
                },
                enabled = !busy && selectedDriverId != null,
                colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Vulkan, contentColor = Color.White)
            ) {
                Text("Embutir & Gerar APK", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}
