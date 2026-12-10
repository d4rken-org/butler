package eu.darken.butler.main.ui.onboarding.pages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.PreviewWrapper as ComposePreviewWrapper
import androidx.compose.ui.unit.dp
import eu.darken.butler.R
import eu.darken.butler.common.compose.ButlerMascot
import eu.darken.butler.common.compose.ButlerMascotMode
import eu.darken.butler.common.compose.ButlerPreviewWrapper
import eu.darken.butler.common.compose.Preview2
import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.main.ui.onboarding.components.OnboardingContentWrapper
import eu.darken.butler.main.ui.onboarding.components.OnboardingPageHeader
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun PrivacyPage(
    isUpdateCheckEnabled: Boolean,
    onUpdateCheckChange: (Boolean) -> Unit,
    isMotdCheckEnabled: Boolean,
    onMotdCheckChange: (Boolean) -> Unit,
    isGuidedToursEnabled: Boolean,
    onGuidedToursChange: (Boolean) -> Unit,
    onReadPrivacyPolicy: () -> Unit = {},
    onAccept: () -> Unit
) {
    var isVisible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        isVisible = true
    }

    OnboardingContentWrapper {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp)
        ) {
        AnimatedVisibility(
            visible = isVisible,
            enter = fadeIn(
                animationSpec = tween(400)
            ) + slideInVertically(
                initialOffsetY = { 30 },
                animationSpec = tween(400)
            ),
            modifier = Modifier.weight(1f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                OnboardingPageHeader(
                    title = stringResource(R.string.onboarding_privacy_title),
                    message = stringResource(R.string.onboarding_privacy_message),
                    subtitleAlpha = 0.8f,
                    spacingAfterTitle = 24.dp,
                    icon = {
                        ButlerMascot(
                            modifier = Modifier.size(120.dp),
                            variant = ButlerMascotMode.Animated.HatOff(loopDelay = 3.seconds, loop = true),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedButton(
                    onClick = onReadPrivacyPolicy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.onboarding_privacy_read_action))
                }

                Spacer(modifier = Modifier.height(24.dp))

                OnboardingSwitchRow(
                    title = stringResource(R.string.updater_check_enabled_setting_title),
                    description = stringResource(R.string.updater_check_enabled_setting_description),
                    checked = isUpdateCheckEnabled,
                    onCheckedChange = onUpdateCheckChange,
                )

                OnboardingSwitchRow(
                    title = stringResource(R.string.motd_check_enabled_setting_title),
                    description = stringResource(R.string.motd_check_enabled_setting_description),
                    checked = isMotdCheckEnabled,
                    onCheckedChange = onMotdCheckChange,
                )

                OnboardingSwitchRow(
                    title = stringResource(R.string.onboarding_guided_tours_title),
                    description = stringResource(R.string.onboarding_guided_tours_description),
                    checked = isGuidedToursEnabled,
                    onCheckedChange = onGuidedToursChange,
                )

                Spacer(modifier = Modifier.height(24.dp))
            }
        }

        AnimatedVisibility(
            visible = isVisible,
            enter = fadeIn(
                animationSpec = tween(
                    durationMillis = 400,
                    delayMillis = 200
                )
            )
        ) {
            Button(
                onClick = onAccept,
                modifier = Modifier
                    .fillMaxWidth()
            ) {
                Text(stringResource(R.string.onboarding_privacy_action))
            }
        }
        }
    }
}

@Composable
private fun OnboardingSwitchRow(
    modifier: Modifier = Modifier,
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Switch(
                checked = checked,
                onCheckedChange = null,
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun OnboardingSwitchRowPreview() {
    OnboardingSwitchRow(
        title = "Check for updates",
        description = "Allow Butler to check online if a new version is available.",
        checked = true,
        onCheckedChange = {},
    )
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun PrivacyPagePreview() {
    PrivacyPage(
        isUpdateCheckEnabled = true,
        onUpdateCheckChange = {},
        isMotdCheckEnabled = true,
        onMotdCheckChange = {},
        isGuidedToursEnabled = true,
        onGuidedToursChange = {},
        onAccept = {},
    )
}
