package dev.klee.driverinjector.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.AdrenoToolsProbeResult
import dev.klee.driverinjector.DeviceSystemStatus
import dev.klee.driverinjector.VulkanDriverPackage
import dev.klee.driverinjector.i18n.LocalAppStrings
import dev.klee.driverinjector.ui.components.GradientActionButton
import dev.klee.driverinjector.ui.components.HeroStatTile
import dev.klee.driverinjector.ui.components.InjectorCard
import dev.klee.driverinjector.ui.components.SectionHeader
import dev.klee.driverinjector.ui.components.StatusPill
import dev.klee.driverinjector.ui.theme.InjectorColors

@Composable
fun DriversScreen(
    drivers: List<VulkanDriverPackage>,
    systemStatus: DeviceSystemStatus,
    probeResult: AdrenoToolsProbeResult?,
    busy: Boolean,
    onImportZip: (android.net.Uri) -> Unit,
    onProbeDriver: (VulkanDriverPackage) -> Unit,
    onSaveToDownloads: (VulkanDriverPackage) -> Unit,
    onDeleteDriver: (String) -> Unit
) {
    val s = LocalAppStrings.current
    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportZip(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = s.driversTitle,
            subtitle = s.driversSubtitle,
            icon = Icons.Rounded.FolderZip,
            iconAccent = InjectorColors.Vulkan,
            trailing = {
                GradientActionButton(
                    text = s.importBtn,
                    icon = Icons.Rounded.Add,
                    brush = InjectorColors.VulkanGradient,
                    contentColor = Color.White,
                    enabled = !busy,
                    onClick = { zipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
                )
            }
        )

        // Hardware & Stock GPU Telemetry Card
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = InjectorColors.Primary.copy(alpha = 0.42f),
            accentGlow = InjectorColors.Primary
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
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
                    Text(systemStatus.deviceModel, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(systemStatus.androidVersion, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
                StatusPill("ARM64", InjectorColors.Primary)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HeroStatTile(
                    label = s.hardwareSocLabel,
                    value = systemStatus.hardwareSoc.ifBlank { "arm64" },
                    accent = InjectorColors.TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    label = s.vulkanStockLabel,
                    value = systemStatus.roHardwareVulkan.ifBlank { "default" },
                    accent = InjectorColors.Vulkan,
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    label = s.eglStockLabel,
                    value = systemStatus.roHardwareEgl.ifBlank { "default" },
                    accent = InjectorColors.Angle,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Latest Native AdrenoTools Probe Result Card
        if (probeResult != null) {
            val accent = if (probeResult.success) InjectorColors.Success else InjectorColors.Danger
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = accent.copy(alpha = 0.65f),
                accentGlow = accent
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            if (probeResult.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                s.probeCardTitle,
                                color = InjectorColors.TextPrimary,
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                probeResult.driverLabel,
                                color = InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    StatusPill(if (probeResult.success) "${probeResult.elapsedMs}ms" else s.errorPill, accent, leadingDot = true)
                }

                if (probeResult.success) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        HeroStatTile("Vulkan API", probeResult.apiVersion, InjectorColors.Success, Modifier.weight(1f))
                        HeroStatTile(s.extensionsLabel, "${probeResult.extensionCount}", InjectorColors.Primary, Modifier.weight(1f))
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(InjectorColors.Surface)
                            .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            "GPU: ${probeResult.deviceName}\nDriver: ${probeResult.driverName} (${probeResult.driverInfo})",
                            color = InjectorColors.TextPrimary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                } else {
                    Text("${s.probeFailedPrefix} ${probeResult.error}", color = InjectorColors.Danger, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                s.driversLibraryTitle,
                color = InjectorColors.TextSecondary,
                style = MaterialTheme.typography.labelLarge
            )
            StatusPill("${drivers.size} ${s.importedUnit}", InjectorColors.Vulkan)
        }

        if (drivers.isEmpty()) {
            InjectorCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(InjectorColors.Vulkan.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = InjectorColors.Vulkan, modifier = Modifier.size(26.dp))
                    }
                    Text(s.emptyDriversTitle, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    Text(
                        s.emptyDriversBody,
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            drivers.forEach { drv ->
                InjectorCard(
                    modifier = Modifier.fillMaxWidth(),
                    accentBorder = InjectorColors.Vulkan.copy(alpha = 0.45f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            InjectorColors.Vulkan.copy(alpha = 0.28f),
                                            InjectorColors.Primary.copy(alpha = 0.14f)
                                        )
                                    )
                                )
                                .border(1.dp, InjectorColors.Vulkan.copy(alpha = 0.4f), RoundedCornerShape(13.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = InjectorColors.Vulkan, modifier = Modifier.size(22.dp))
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(drv.name, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${drv.primaryLibName} · ${drv.sizeBytes / 1024} KB · ${drv.author}",
                                color = InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            IconButton(onClick = { onSaveToDownloads(drv) }, enabled = !busy, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Download, contentDescription = s.saveToDownloadsBtn, tint = InjectorColors.Primary, modifier = Modifier.size(19.dp))
                            }
                            IconButton(onClick = { onDeleteDriver(drv.id) }, enabled = !busy, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = s.removeBtn, tint = InjectorColors.Danger, modifier = Modifier.size(19.dp))
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill("ARM64 ELF ✓", InjectorColors.Success)
                        StatusPill(drv.version, InjectorColors.Vulkan)
                        if (drv.extraLibs.isNotEmpty()) StatusPill("+${drv.extraLibs.size} libs", InjectorColors.Primary)
                    }

                    if (drv.description.isNotBlank()) {
                        Text(drv.description, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }

                    FilledTonalButton(
                        onClick = { onProbeDriver(drv) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().height(42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = InjectorColors.Vulkan.copy(alpha = 0.16f),
                            contentColor = InjectorColors.Vulkan
                        )
                    ) {
                        Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("${s.testDriverBtn} (AdrenoTools)", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
