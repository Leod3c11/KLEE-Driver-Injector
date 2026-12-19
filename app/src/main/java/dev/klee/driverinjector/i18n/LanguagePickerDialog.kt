package dev.klee.driverinjector.i18n

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.klee.driverinjector.ui.theme.InjectorColors
import java.util.Locale

@Composable
fun LanguagePickerDialog(
    selectedCode: String,
    systemLocale: Locale,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val s = LocalAppStrings.current
    val detected = AppStringsCatalog.detectSystemLanguage(systemLocale)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = InjectorColors.CardElevated,
        shape = RoundedCornerShape(22.dp),
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Rounded.Translate,
                    contentDescription = null,
                    tint = InjectorColors.Primary,
                    modifier = Modifier.size(22.dp)
                )
                Column {
                    Text(
                        s.langDialogTitle,
                        color = InjectorColors.TextPrimary,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        s.langDialogSubtitle,
                        color = InjectorColors.TextMuted,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                AppLanguage.entries.forEach { lang ->
                    val isSelected = selectedCode.equals(lang.code, ignoreCase = true)
                    val title = if (lang == AppLanguage.AUTO) {
                        "${lang.flag}  ${s.langAutoLabel}"
                    } else {
                        "${lang.flag}  ${lang.nativeName}"
                    }
                    val subtitle = if (lang == AppLanguage.AUTO) {
                        "${s.langAutoDetectedPrefix}: ${detected.flag} ${detected.nativeName}"
                    } else {
                        lang.code
                    }
                    val bg = if (isSelected) InjectorColors.Primary.copy(alpha = 0.16f) else InjectorColors.Surface
                    val borderColor = if (isSelected) InjectorColors.Primary else InjectorColors.BorderSubtle

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(bg)
                            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                            .clickable {
                                onSelect(lang.code)
                                onDismiss()
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                title,
                                color = if (isSelected) InjectorColors.TextPrimary else InjectorColors.TextSecondary,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            )
                            Text(
                                subtitle,
                                color = if (isSelected) InjectorColors.Primary else InjectorColors.TextMuted,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        if (isSelected) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = InjectorColors.Primary,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(s.closeBtn, color = InjectorColors.Primary, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
