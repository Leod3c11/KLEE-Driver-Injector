package dev.klee.driverinjector.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.AdrenoToolsProbeResult
import dev.klee.driverinjector.DeviceSystemStatus
import dev.klee.driverinjector.VulkanDriverPackage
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
    onDeleteDriver: (String) -> Unit
) {
    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportZip(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = "Drivers Vulkan (.zip)",
            subtitle = "PanVK, Turnip & pacotes AdrenoTools (funciona com ou sem Root)",
            trailing = {
                Button(
                    onClick = { zipPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Vulkan, contentColor = Color.White)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Importar .zip")
                }
            }
        )

        // Device Info Card
        InjectorCard(
            modifier = Modifier.fillMaxWidth(),
            accentBorder = InjectorColors.Primary.copy(alpha = 0.35f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(InjectorColors.Primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, tint = InjectorColors.Primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(systemStatus.deviceModel, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleSmall)
                    Text("${systemStatus.androidVersion} · SoC ${systemStatus.hardwareSoc}", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                    if (systemStatus.roHardwareVulkan.isNotBlank()) {
                        Text(
                            "Stock Vulkan: ${systemStatus.roHardwareVulkan} · EGL: ${systemStatus.roHardwareEgl.ifBlank { "default" }}",
                            color = InjectorColors.TextMuted,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }

        // Latest Native AdrenoTools Probe Result Card
        if (probeResult != null) {
            val accent = if (probeResult.success) InjectorColors.Success else InjectorColors.Danger
            InjectorCard(
                modifier = Modifier.fillMaxWidth(),
                accentBorder = accent.copy(alpha = 0.6f)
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
                    Text(
                        "Teste Nativo AdrenoTools · ${probeResult.driverLabel}",
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.titleSmall
                    )
                }
                if (probeResult.success) {
                    Text(
                        "GPU: ${probeResult.deviceName}\nVulkan API: ${probeResult.apiVersion} · ${probeResult.extensionCount} extensões\nDriver: ${probeResult.driverName} (${probeResult.driverInfo}) · ${probeResult.elapsedMs}ms",
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Text("Falhou: ${probeResult.error}", color = InjectorColors.Danger, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Text("Drivers Importados (${drivers.size})", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelLarge)

        if (drivers.isEmpty()) {
            InjectorCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Rounded.FolderZip, contentDescription = null, tint = InjectorColors.Vulkan)
                    Text(
                        "Nenhum driver importado ainda. Toque em \"Importar .zip\" para carregar um pacote PanVK ou Turnip (.adpkg.zip) e testá-lo nativamente no app!",
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        } else {
            drivers.forEach { drv ->
                InjectorCard(
                    modifier = Modifier.fillMaxWidth(),
                    accentBorder = InjectorColors.Vulkan.copy(alpha = 0.4f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(drv.name, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${drv.primaryLibName} · ${drv.sizeBytes / 1024} KB · ${drv.author}",
                                color = InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        IconButton(onClick = { onDeleteDriver(drv.id) }, enabled = !busy) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Excluir", tint = InjectorColors.Danger, modifier = Modifier.size(18.dp))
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
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = InjectorColors.Vulkan.copy(alpha = 0.16f),
                            contentColor = InjectorColors.Vulkan
                        )
                    ) {
                        Icon(Icons.Rounded.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Testar Driver (AdrenoTools Nativo)", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
