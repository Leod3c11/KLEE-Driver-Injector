package dev.klee.driverinjector.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.UiFeedback
import dev.klee.driverinjector.VulkanLoadStatus
import dev.klee.driverinjector.VulkanVerificationResult
import dev.klee.driverinjector.i18n.LocalAppStrings
import dev.klee.driverinjector.ui.theme.InjectorColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private object AppIconCache {
    private val cache = LruCache<String, ImageBitmap>(120)
    fun get(pkg: String): ImageBitmap? = cache.get(pkg)
    fun put(pkg: String, bmp: ImageBitmap) {
        cache.put(pkg, bmp)
    }
}

private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int = 112): ImageBitmap {
    if (drawable is BitmapDrawable && drawable.bitmap != null) {
        val b = drawable.bitmap
        if (b.width <= sizePx * 2 && b.height <= sizePx * 2) {
            return b.asImageBitmap()
        }
    }
    val w = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(sizePx) ?: sizePx
    val h = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(sizePx) ?: sizePx
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, canvas.width, canvas.height)
    drawable.draw(canvas)
    return bmp.asImageBitmap()
}

@Composable
fun AppIconAvatar(
    packageName: String,
    appLabel: String,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    statusDotColor: Color? = null
) {
    val context = LocalContext.current
    var iconBitmap by remember(packageName) { mutableStateOf(AppIconCache.get(packageName)) }

    LaunchedEffect(packageName) {
        if (iconBitmap == null && packageName.isNotBlank()) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val d = context.packageManager.getApplicationIcon(packageName)
                    drawableToImageBitmap(d)
                }.getOrNull()
            }
            if (loaded != null) {
                AppIconCache.put(packageName, loaded)
                iconBitmap = loaded
            }
        }
    }

    val shape = RoundedCornerShape(14.dp)
    val fallbackHue = remember(packageName) {
        val palette = listOf(
            listOf(Color(0xFF7C3AED), Color(0xFF4F46E5)),
            listOf(Color(0xFF0891B2), Color(0xFF2563EB)),
            listOf(Color(0xFF059669), Color(0xFF0D9488)),
            listOf(Color(0xFFD97706), Color(0xFFEA580C))
        )
        palette[(packageName.hashCode() and 0x7FFFFFFF) % palette.size]
    }

    Box(modifier = modifier.size(size)) {
        if (iconBitmap != null) {
            Image(
                bitmap = iconBitmap!!,
                contentDescription = appLabel,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(InjectorColors.Surface)
                    .border(1.dp, Color.White.copy(alpha = 0.10f), shape)
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
                    .background(Brush.linearGradient(fallbackHue))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), shape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = appLabel.trim().firstOrNull()?.uppercase() ?: "A",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (statusDotColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(InjectorColors.Card)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(statusDotColor)
            )
        }
    }
}

@Composable
fun InjectorCard(
    modifier: Modifier = Modifier,
    accentBorder: Color = InjectorColors.Border,
    accentGlow: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val borderBrush = Brush.verticalGradient(
        colors = listOf(
            accentBorder.copy(alpha = (accentBorder.alpha * 1.15f).coerceAtMost(0.95f)),
            InjectorColors.BorderSubtle.copy(alpha = 0.7f)
        )
    )
    val bgBrush = if (accentGlow != null) {
        Brush.verticalGradient(
            colors = listOf(
                accentGlow.copy(alpha = 0.11f),
                InjectorColors.Card
            )
        )
    } else {
        InjectorColors.CardSurfaceBrush
    }

    val base = modifier
        .clip(shape)
        .background(InjectorColors.Card)
        .background(bgBrush)
        .border(1.dp, borderBrush, shape)
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(16.dp)

    Column(
        modifier = base,
        verticalArrangement = Arrangement.spacedBy(11.dp),
        content = content
    )
}

@Composable
fun StatusPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    leadingDot: Boolean = false
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.34f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 3.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (leadingDot) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color)
            )
        }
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
fun HeroStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(13.dp))
            .background(InjectorColors.Surface.copy(alpha = 0.85f))
            .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(13.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = value,
            color = accent,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = label,
            color = InjectorColors.TextMuted,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    subtitle: String,
    badge: String? = null,
    icon: ImageVector = Icons.Rounded.Memory,
    iconAccent: Color = InjectorColors.Primary,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                iconAccent.copy(alpha = 0.25f),
                                InjectorColors.Vulkan.copy(alpha = 0.18f)
                            )
                        )
                    )
                    .border(1.dp, iconAccent.copy(alpha = 0.4f), RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = iconAccent, modifier = Modifier.size(21.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        title,
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (badge != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(InjectorColors.Vulkan.copy(alpha = 0.2f))
                                .border(1.dp, InjectorColors.Vulkan.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                badge,
                                color = InjectorColors.Vulkan,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                Text(
                    subtitle,
                    color = InjectorColors.TextSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun GradientActionButton(
    text: String,
    icon: ImageVector,
    brush: Brush,
    contentColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(shape)
            .background(
                if (enabled) brush
                else Brush.horizontalGradient(listOf(InjectorColors.Surface, InjectorColors.Surface))
            )
            .border(
                width = 1.dp,
                color = if (enabled) Color.White.copy(alpha = 0.16f) else InjectorColors.Border,
                shape = shape
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) contentColor else InjectorColors.TextMuted,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = text,
                color = if (enabled) contentColor else InjectorColors.TextMuted,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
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
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = InjectorColors.TextSecondary, style = MaterialTheme.typography.labelMedium)
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(InjectorColors.Surface)
                    .border(1.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(12.dp))
                    .clickable { expanded = true }
                    .padding(horizontal = 13.dp, vertical = 11.dp),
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
    val s = LocalAppStrings.current
    val accent = if (feedback.isError) InjectorColors.Danger else InjectorColors.Success
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .background(InjectorColors.CardElevated)
            .background(accent.copy(alpha = 0.13f))
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(15.dp))
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (feedback.isError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            feedback.text,
            color = InjectorColors.TextPrimary,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onDismiss, modifier = Modifier.size(26.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = s.closeBtn, tint = InjectorColors.TextMuted, modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
fun VerificationCard(result: VulkanVerificationResult) {
    val s = LocalAppStrings.current
    val accent = when (result.status) {
        VulkanLoadStatus.LOADED_CUSTOM -> InjectorColors.Success
        VulkanLoadStatus.CHECKING -> InjectorColors.Primary
        VulkanLoadStatus.ERROR_DETECTED -> InjectorColors.Danger
        VulkanLoadStatus.LOADED_STOCK -> InjectorColors.Warning
        else -> InjectorColors.TextSecondary
    }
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
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when (result.status) {
                            VulkanLoadStatus.LOADED_CUSTOM -> Icons.Rounded.CheckCircle
                            VulkanLoadStatus.ERROR_DETECTED -> Icons.Rounded.ErrorOutline
                            else -> Icons.Rounded.Info
                        },
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${s.verificationPrefix} · ${result.appLabel}",
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        result.driverName,
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            StatusPill(result.timestamp.ifBlank { result.status.name }, accent, leadingDot = true)
        }
        Text(result.summary, color = InjectorColors.TextPrimary, style = MaterialTheme.typography.bodySmall)
        if (result.matchedMaps.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(InjectorColors.ConsoleBg)
                    .border(1.dp, InjectorColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    "${s.mapsLabel} (${result.matchedMaps.size}): ${result.matchedMaps.take(4).joinToString(" · ") { it.substringAfterLast('/') }}",
                    color = InjectorColors.TextSecondary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
