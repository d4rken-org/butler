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
 * A non-null [onUpgrade] locks the row while it is enabled: it gets the badge and its switch shows
 * the real state with the disabled look. Locked and off, the row is a button that opens
 * [onUpgrade] and never turns the feature on. Locked and on, a tap turns it off, after which it is
 * locked off. A row with `enabled = false` shows no badge and keeps its normal inert behavior even
 * with an upgrade action, because upgrading would not make it usable.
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
    val locked = upgradeAction != null

    SettingsBaseItem(
        icon = icon,
        title = title,
        onClick = if (upgradeAction == null) {
            { onCheckedChange(!checked) }
        } else if (checked) {
            { onCheckedChange(false) }
        } else {
            upgradeAction
        },
        modifier = modifier,
        subtitle = subtitle,
        enabled = enabled,
        requiresUpgrade = locked,
        // Locked and off opens the upgrade, so it must not announce itself as a switch.
        // Pinned by the isToggleable() assertions in SettingsUpgradeBadgeTest.
        checked = checked.takeIf { !locked || checked },
        trailingContent = {
            CompactSwitch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled && !locked,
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
    Column {
        SettingsSwitchItem(
            icon = Icons.TwoTone.Settings,
            title = "Locked and on",
            subtitle = "A tap turns it off, then it stays locked off",
            checked = true,
            onCheckedChange = {},
            onUpgrade = {},
        )
        SettingsSwitchItem(
            icon = Icons.TwoTone.Settings,
            title = "Locked and off",
            subtitle = "A tap opens the upgrade",
            checked = false,
            onCheckedChange = {},
            onUpgrade = {},
        )
    }
}
