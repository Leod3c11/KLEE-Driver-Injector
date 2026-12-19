package dev.klee.driverinjector.ui.screens

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.klee.driverinjector.ActionLogEntry
import dev.klee.driverinjector.VulkanVerificationResult
import dev.klee.driverinjector.i18n.LocalAppStrings
import dev.klee.driverinjector.ui.components.GradientActionButton
import dev.klee.driverinjector.ui.components.InjectorCard
import dev.klee.driverinjector.ui.components.SectionHeader
import dev.klee.driverinjector.ui.components.StatusPill
import dev.klee.driverinjector.ui.components.VerificationCard
import dev.klee.driverinjector.ui.theme.InjectorColors
import java.io.File

@Composable
fun LogsScreen(
    logs: List<ActionLogEntry>,
    lastVerification: VulkanVerificationResult?,
    busy: Boolean,
    onExportLog: ((File, String) -> Unit) -> Unit,
    onClearLogs: () -> Unit
) {
    val context = LocalContext.current
    val s = LocalAppStrings.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = s.logsTitle,
            subtitle = s.logsSubtitle,
            icon = Icons.Rounded.Terminal,
            iconAccent = InjectorColors.Primary,
            trailing = {
                GradientActionButton(
                    text = s.exportBtn,
                    icon = Icons.Rounded.Share,
                    brush = InjectorColors.PrimaryGradient,
                    contentColor = Color.White,
                    enabled = !busy,
                    onClick = {
                        onExportLog { file, _ ->
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(share, s.shareReportTitle))
                        }
                    }
                )
            }
        )

        if (lastVerification != null) {
            VerificationCard(lastVerification)
            if (lastVerification.relevantLogcat.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(InjectorColors.ConsoleBg)
                        .border(1.dp, InjectorColors.Border, RoundedCornerShape(18.dp))
                ) {
                    // Terminal window header bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(InjectorColors.Surface)
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(InjectorColors.Danger.copy(alpha = 0.8f)))
                            Box(Modifier.size(8.dp).clip(CircleShape).background(InjectorColors.Warning.copy(alpha = 0.8f)))
                            Box(Modifier.size(8.dp).clip(CircleShape).background(InjectorColors.Success.copy(alpha = 0.8f)))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "boot_trace & logcat",
                                color = InjectorColors.TextSecondary,
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace)
                            )
                        }
                        StatusPill("${lastVerification.relevantLogcat.size} ${s.linesUnit}", InjectorColors.Primary)
                    }
                    Text(
                        lastVerification.relevantLogcat.takeLast(25).joinToString("\n"),
                        color = InjectorColors.TextPrimary.copy(alpha = 0.92f),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(s.actionHistoryTitle, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelLarge)
                StatusPill("${logs.size}", InjectorColors.TextSecondary)
            }
            if (logs.isNotEmpty()) {
                TextButton(onClick = onClearLogs) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(s.clearBtn)
                }
            }
        }

        InjectorCard(modifier = Modifier.fillMaxWidth()) {
            if (logs.isEmpty()) {
                Text(
                    s.emptyLogsText,
                    color = InjectorColors.TextMuted,
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                logs.forEachIndexed { idx, entry ->
                    val dotColor = if (entry.isError) InjectorColors.Danger else InjectorColors.Primary
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 5.dp)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(dotColor)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    entry.action,
                                    color = dotColor,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    entry.timestamp,
                                    color = InjectorColors.TextMuted,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                )
                            }
                            Text(
                                entry.detail,
                                color = InjectorColors.TextSecondary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    if (idx < logs.lastIndex) {
                        HorizontalDivider(color = InjectorColors.BorderSubtle.copy(alpha = 0.7f))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}
