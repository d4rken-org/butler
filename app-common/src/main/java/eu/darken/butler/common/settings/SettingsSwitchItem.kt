package eu.darken.butler.common.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.twotone.Settings
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.tooling.preview.PreviewWrapper as ComposePreviewWrapper
import androidx.compose.ui.unit.dp
import eu.darken.butler.common.compose.ButlerPreviewWrapper
import eu.darken.butler.common.compose.Preview2
import eu.darken.butler.common.compose.PreviewWrapper
import kotlin.math.roundToInt

/**
 * A non-null [onUpgrade] gates the row while it is enabled: it gets the badge and every tap goes
 * to [onUpgrade] instead of toggling. A row with `enabled = false` shows no badge and keeps its
 * normal inert behavior even with an upgrade action, because upgrading would not make it usable.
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
            Switch(
                checked = checked,
                onCheckedChange = null,
                // Appearance only, this does not affect pointer input.
                enabled = enabled && upgradeAction == null,
                modifier = Modifier
                    .padding(start = 16.dp)
                    .scaledLayout(SWITCH_SCALE),
            )
        },
    )
}

private const val SWITCH_SCALE = 0.75f

// scale() only affects drawing; this also shrinks the measured size.
private fun Modifier.scaledLayout(scale: Float) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    val width = (placeable.width * scale).roundToInt()
    val height = (placeable.height * scale).roundToInt()
    layout(width, height) {
        placeable.placeWithLayer(
            x = (width - placeable.width) / 2,
            y = (height - placeable.height) / 2,
        ) {
            scaleX = scale
            scaleY = scale
        }
    }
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
