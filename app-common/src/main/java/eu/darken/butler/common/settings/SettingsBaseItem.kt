package eu.darken.butler.common.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewWrapper as ComposePreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.darken.butler.common.compose.ButlerPreviewWrapper
import eu.darken.butler.common.compose.Preview2
import eu.darken.butler.common.compose.PreviewWrapper

@Composable
fun SettingsBaseItem(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconPainter: Painter? = null,
    iconTinted: Boolean = true,
    iconSize: Dp = 24.dp,
    subtitle: String? = null,
    value: String? = null,
    valueStyle: TextStyle? = null,
    showValueArrow: Boolean = true,
    enabled: Boolean = true,
    requiresUpgrade: Boolean = false,
    checked: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
) {
    require(checked == null || onLongClick == null) { "A toggleable row can't have a long-press action" }

    val interaction = when {
        checked != null -> Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { onClick() },
        )

        onLongClick != null -> Modifier.combinedClickable(
            enabled = enabled,
            onClick = onClick,
            onLongClick = onLongClick,
        )

        else -> Modifier.clickable(enabled = enabled, onClick = onClick)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(interaction)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        val contentAlpha = if (enabled) 1f else 0.5f
        val hasIcon = icon != null || iconPainter != null
        val tint = if (iconTinted) {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f * contentAlpha)
        } else {
            Color.Unspecified
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                    tint = tint,
                )
            } else if (iconPainter != null) {
                Icon(
                    painter = iconPainter,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize),
                    tint = tint,
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (hasIcon) 16.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    // Long German compounds at large font sizes otherwise break at any letter
                    style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.Auto),
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (requiresUpgrade) {
                    Spacer(Modifier.width(6.dp))
                    UpgradeBadge(
                        modifier = Modifier.alpha(contentAlpha),
                        showLabel = LocalDensity.current.fontScale < BADGE_ICON_ONLY_FONT_SCALE,
                    )
                }
            }

            trailingContent?.invoke()
        }

        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f * contentAlpha),
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        if (value != null) {
            val valueColor = if (enabled) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f * contentAlpha)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = value,
                    // A valueStyle with its own alignment (paths resolve End per layout direction) wins.
                    style = (valueStyle ?: MaterialTheme.typography.bodyMedium).let {
                        if (it.textAlign == TextAlign.Unspecified) it.copy(textAlign = TextAlign.End) else it
                    },
                    fontWeight = FontWeight.Medium,
                    color = valueColor,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (showValueArrow && enabled) {
                    Icon(
                        imageVector = Icons.Filled.ArrowDropDown,
                        contentDescription = null,
                        tint = valueColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

private const val BADGE_ICON_ONLY_FONT_SCALE = 1.5f

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun SettingsBaseItemPreview() {
    Column {
        SettingsBaseItem(
            title = "Simple Item",
            subtitle = "This is a simple item without icon",
            onClick = {},
        )
        SettingsBaseItem(
            title = "Item with value",
            subtitle = "The selected value sits below the subtitle",
            value = "Adaptive (Single with tab rail)",
            onClick = {},
            icon = Icons.TwoTone.Settings,
        )
        SettingsBaseItem(
            title = "Base Item",
            subtitle = "This is a base settings item",
            onClick = {},
            icon = Icons.TwoTone.Settings,
            trailingContent = {
                Text(
                    text = "Trailing",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            },
        )
        SettingsBaseItem(
            title = "Disabled item",
            subtitle = "Content is drawn at half opacity and the value has no arrow",
            value = "Value",
            enabled = false,
            onClick = {},
            icon = Icons.TwoTone.Settings,
        )
    }
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun SettingsBaseItemGatedPreview() {
    SettingsBaseItem(
        title = "Pro-gated item",
        subtitle = "Shows the upgrade badge next to the title",
        value = "System default",
        showValueArrow = false,
        onClick = {},
        icon = Icons.TwoTone.Settings,
        requiresUpgrade = true,
    )
}
