package dev.klee.driverinjector.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.UiFeedback
import dev.klee.driverinjector.VulkanLoadStatus
import dev.klee.driverinjector.VulkanVerificationResult
import dev.klee.driverinjector.ui.theme.InjectorColors

@Composable
fun InjectorCard(
    modifier: Modifier = Modifier,
    accentBorder: Color = InjectorColors.Border,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val base = modifier
        .clip(shape)
        .background(InjectorColors.Card)
        .border(1.dp, accentBorder, shape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(14.dp)

    Column(
        modifier = base,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content
    )
}

@Composable
fun StatusPill(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.40f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.titleLarge)
            Text(subtitle, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        trailing?.invoke()
    }
}

@Composable
fun SelectorBox(
    label: String,
    selectedText: String,
    options: List<String>,
    accent: Color = InjectorColors.Primary,
    onSelected: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(InjectorColors.Surface)
                    .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .clickable { expanded = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    selectedText,
                    color = InjectorColors.TextPrimary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = accent)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = InjectorColors.CardElevated
            ) {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = { Text(opt, color = InjectorColors.TextPrimary) },
                        onClick = {
                            expanded = false
                            onSelected(opt)
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun FeedbackBanner(
    feedback: UiFeedback,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (feedback.isError) InjectorColors.Danger else InjectorColors.Success
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = if (feedback.isError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp)
        )
        Text(
            feedback.text,
            color = InjectorColors.TextPrimary,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = "Fechar", tint = InjectorColors.TextMuted, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
fun VerificationCard(result: VulkanVerificationResult) {
    val accent = when (result.status) {
        VulkanLoadStatus.LOADED_CUSTOM -> InjectorColors.Success
        VulkanLoadStatus.CHECKING -> InjectorColors.Primary
        VulkanLoadStatus.ERROR_DETECTED -> InjectorColors.Danger
        VulkanLoadStatus.LOADED_STOCK -> InjectorColors.Warning
        else -> InjectorColors.TextSecondary
    }
    InjectorCard(
        modifier = Modifier.fillMaxWidth(),
        accentBorder = accent.copy(alpha = 0.55f)
    ) {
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
                Icon(
                    imageVector = when (result.status) {
                        VulkanLoadStatus.LOADED_CUSTOM -> Icons.Rounded.CheckCircle
                        VulkanLoadStatus.ERROR_DETECTED -> Icons.Rounded.ErrorOutline
                        else -> Icons.Rounded.Info
                    },
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    "Verificação · ${result.appLabel}",
                    color = InjectorColors.TextPrimary,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            StatusPill(result.timestamp.ifBlank { result.status.name }, accent)
        }
        Text(result.summary, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
        if (result.matchedMaps.isNotEmpty()) {
            Text(
                "Mapas (${result.matchedMaps.size}): ${result.matchedMaps.take(4).joinToString(" · ") { it.substringAfterLast('/') }}",
                color = InjectorColors.TextMuted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
