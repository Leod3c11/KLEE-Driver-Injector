package dev.klee.driverinjector.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.klee.driverinjector.ActionLogEntry
import dev.klee.driverinjector.VulkanVerificationResult
import dev.klee.driverinjector.ui.components.InjectorCard
import dev.klee.driverinjector.ui.components.SectionHeader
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SectionHeader(
            title = "Verificação & Logs",
            subtitle = "Diagnóstico completo do driver, mapas e logcat",
            trailing = {
                Button(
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
                            context.startActivity(Intent.createChooser(share, "Compartilhar Relatório KLEE"))
                        }
                    },
                    enabled = !busy,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = InjectorColors.Primary, contentColor = Color.Black)
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Exportar")
                }
            }
        )

        if (lastVerification != null) {
            VerificationCard(lastVerification)
            if (lastVerification.relevantLogcat.isNotEmpty()) {
                InjectorCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Boot Trace & Logcat (${lastVerification.relevantLogcat.size} linhas)",
                        color = InjectorColors.TextSecondary,
                        style = MaterialTheme.typography.labelLarge
                    )
                    Text(
                        lastVerification.relevantLogcat.takeLast(25).joinToString("\n"),
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Histórico de Ações (${logs.size})", color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelLarge)
            if (logs.isNotEmpty()) {
                TextButton(onClick = onClearLogs) {
                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Limpar")
                }
            }
        }

        InjectorCard(modifier = Modifier.fillMaxWidth()) {
            if (logs.isEmpty()) {
                Text("Nenhuma ação registrada nesta sessão.", color = InjectorColors.TextMuted, style = MaterialTheme.typography.bodySmall)
            } else {
                logs.forEach { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "[${entry.timestamp}] ${entry.action}",
                            color = if (entry.isError) InjectorColors.Danger else InjectorColors.Primary,
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            entry.detail,
                            color = InjectorColors.TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    HorizontalDivider(color = InjectorColors.Border.copy(alpha = 0.5f))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
