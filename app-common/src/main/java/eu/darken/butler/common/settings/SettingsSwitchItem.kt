package eu.darken.butler.common.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.PreviewWrapper as ComposePreviewWrapper
import androidx.compose.ui.unit.dp
import eu.darken.butler.common.compose.ButlerPreviewWrapper
import eu.darken.butler.common.compose.Preview2
import eu.darken.butler.common.compose.PreviewWrapper

/**
 * A non-null [onUpgrade] gates the row while it is enabled: it gets the badge, its switch is drawn
 * off and disabled, and every tap goes to [onUpgrade] instead of toggling. A row with
 * `enabled = false` shows no badge and keeps its normal inert behavior even with an upgrade action,
 * because upgrading would not make it usable.
 */
@Composable
fun SettingsSwitchItem(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onUpgrade: (() -> Unit)? = null,
) {
    val upgradeAction = onUpgrade?.takeIf { enabled }

    SettingsBaseItem(
        icon = icon,
        title = title,
        onClick = upgradeAction ?: { onCheckedChange(!checked) },
        modifier = modifier,
        subtitle = subtitle,
        enabled = enabled,
        requiresUpgrade = upgradeAction != null,
        // A gated row opens the upgrade, so it must not announce itself as a switch.
        // Pinned by the isToggleable() assertions in SettingsUpgradeBadgeTest.
        checked = checked.takeIf { upgradeAction == null },
        trailingContent = {
            CompactSwitch(
                checked = checked && upgradeAction == null,
                onCheckedChange = null,
                enabled = enabled && upgradeAction == null,
                modifier = Modifier.padding(start = 16.dp),
            )
        },
    )
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun SettingsSwitchItemPreview() {
    Column {
        SettingsSwitchItem(
            icon = Icons.TwoTone.Settings,
            title = "Settings",
            subtitle = "General settings",
            checked = true,
            onCheckedChange = {},
        )
        SettingsSwitchItem(
            icon = Icons.TwoTone.Settings,
            title = "A long setting title that needs a second line",
            subtitle = "The description uses the full row width below the title and the switch",
            checked = false,
            onCheckedChange = {},
        )
    }
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun SettingsSwitchItemGatedPreview() {
    SettingsSwitchItem(
        icon = Icons.TwoTone.Settings,
        title = "Settings",
        subtitle = "General settings",
        checked = true,
        onCheckedChange = {},
        onUpgrade = {},
    )
}
