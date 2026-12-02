package com.prismkit.toolbox.feature.spoof

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.model.FeatureFlags
import com.prismkit.toolbox.model.SpoofStorageMode
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.FeatureCard
import com.prismkit.toolbox.ui.core.cards.IconToggleItem
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer

private data class SpoofFeatureDescriptor(
    val id: String,
    val titleRes: Int,
    val descRes: Int,
    val infoBodyRes: Int,
    val scopeHintRes: Int,
    val icon: ImageVector,
    val isChecked: (FeatureFlags) -> Boolean,
    val update: (FeatureFlags, Boolean) -> FeatureFlags,
)

private val MEDIA_AND_GOOGLE_FEATURES =
    listOf(
        SpoofFeatureDescriptor(
            id = "photos",
            titleRes = R.string.feature_photos_title,
            descRes = R.string.feature_photos_desc,
            infoBodyRes = R.string.feature_photos_info,
            scopeHintRes = R.string.feature_photos_scope,
            icon = Icons.Rounded.PhotoLibrary,
            isChecked = { it.spoofGooglePhotos },
            update = { flags, enabled -> flags.copy(spoofGooglePhotos = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "pixel_apps",
            titleRes = R.string.feature_pixel_apps_title,
            descRes = R.string.feature_pixel_apps_desc,
            infoBodyRes = R.string.feature_pixel_apps_info,
            scopeHintRes = R.string.feature_pixel_apps_scope,
            icon = Icons.Rounded.PhoneAndroid,
            isChecked = { it.spoofPixelApps },
            update = { flags, enabled -> flags.copy(spoofPixelApps = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "netflix",
            titleRes = R.string.feature_netflix_title,
            descRes = R.string.feature_netflix_desc,
            infoBodyRes = R.string.feature_netflix_info,
            scopeHintRes = R.string.feature_netflix_scope,
            icon = Icons.Rounded.Movie,
            isChecked = { it.spoofNetflix },
            update = { flags, enabled -> flags.copy(spoofNetflix = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "disney",
            titleRes = R.string.feature_disney_title,
            descRes = R.string.feature_disney_desc,
            infoBodyRes = R.string.feature_disney_info,
            scopeHintRes = R.string.feature_disney_scope,
            icon = Icons.Rounded.LiveTv,
            isChecked = { it.spoofDisneyPlus },
            update = { flags, enabled -> flags.copy(spoofDisneyPlus = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "meizu_music",
            titleRes = R.string.feature_meizu_title,
            descRes = R.string.feature_meizu_desc,
            infoBodyRes = R.string.feature_meizu_info,
            scopeHintRes = R.string.feature_meizu_scope,
            icon = Icons.Rounded.MusicNote,
            isChecked = { it.spoofMeizuMusic },
            update = { flags, enabled -> flags.copy(spoofMeizuMusic = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "messenger_chat_heads",
            titleRes = R.string.feature_messenger_title,
            descRes = R.string.feature_messenger_desc,
            infoBodyRes = R.string.feature_messenger_info,
            scopeHintRes = R.string.feature_messenger_scope,
            icon = Icons.Rounded.ChatBubbleOutline,
            isChecked = { it.spoofMessengerChatHeads },
            update = { flags, enabled -> flags.copy(spoofMessengerChatHeads = enabled) },
        ),
    )

private val GAMING_AND_DISPLAY_FEATURES =
    listOf(
        SpoofFeatureDescriptor(
            id = "tft_fps",
            titleRes = R.string.feature_tft_fps_title,
            descRes = R.string.feature_tft_fps_desc,
            infoBodyRes = R.string.feature_tft_fps_info,
            scopeHintRes = R.string.feature_tft_fps_scope,
            icon = Icons.Rounded.Speed,
            isChecked = { it.unlockTftMobileFps },
            update = { flags, enabled -> flags.copy(unlockTftMobileFps = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "game_props",
            titleRes = R.string.feature_game_props_title,
            descRes = R.string.feature_game_props_desc,
            infoBodyRes = R.string.feature_game_props_info,
            scopeHintRes = R.string.feature_game_props_scope,
            icon = Icons.Rounded.SportsEsports,
            isChecked = { it.spoofGameProps },
            update = { flags, enabled -> flags.copy(spoofGameProps = enabled) },
        ),
        SpoofFeatureDescriptor(
            id = "secure_flag",
            titleRes = R.string.feature_secure_flag_title,
            descRes = R.string.feature_secure_flag_desc,
            infoBodyRes = R.string.feature_secure_flag_info,
            scopeHintRes = R.string.feature_secure_flag_scope,
            icon = Icons.Rounded.Screenshot,
            isChecked = { it.disableSecureFlag },
            update = { flags, enabled -> flags.copy(disableSecureFlag = enabled) },
        ),
    )

@Composable
fun FeaturesScreen(
    viewModel: FeaturesViewModel,
    onOpenPerAppSpoofing: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()

    var selectedInfoId by rememberSaveable { mutableStateOf<String?>(null) }
    var showResetDialog by rememberSaveable { mutableStateOf(false) }
    var showSetpropDialog by rememberSaveable { mutableStateOf(false) }
    var showLsposedGuideDialog by rememberSaveable { mutableStateOf(false) }

    val allDescriptors =
        remember {
            MEDIA_AND_GOOGLE_FEATURES + GAMING_AND_DISPLAY_FEATURES
        }
    val selectedFeature = allDescriptors.firstOrNull { it.id == selectedInfoId }

    val feedbackText = resolveSpoofFeedback(uiState.feedback, uiState.feedbackDetail)
    LaunchedEffect(uiState.feedback, uiState.feedbackDetail, feedbackText) {
        val text = feedbackText ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedback()
    }

    val interactive = !uiState.isLoading && !uiState.isBusy
    val health = uiState.health
    val storageLabel =
        when (health.storageMode) {
            SpoofStorageMode.WORLD_READABLE -> stringResource(R.string.spoof_storage_world_readable)
            SpoofStorageMode.PRIVATE_FALLBACK -> stringResource(R.string.spoof_storage_private_fallback)
            SpoofStorageMode.SETTINGS_SECURE -> stringResource(R.string.spoof_storage_settings_secure)
            SpoofStorageMode.UNAVAILABLE -> stringResource(R.string.spoof_storage_unavailable)
        }
    val hookBadge =
        if (health.hookActive) {
            stringResource(R.string.spoof_hook_badge_active)
        } else {
            stringResource(R.string.spoof_hook_badge_inactive)
        }
    val privilegeNeededToast = stringResource(R.string.spoof_tweak_privilege_required)
    val rootNeededToast = stringResource(R.string.spoof_setprop_root_required)

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize().nestedScroll(headerState.nestedScrollConnection),
        contentPadding =
            PaddingValues(
                top = contentPadding.calculateTopPadding(),
                bottom = 150.dp,
                start = 16.dp,
                end = 16.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            PullTitleHeader(
                title = stringResource(R.string.spoof_title),
                caption = stringResource(R.string.spoof_caption),
                state = headerState,
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.spoof_group_status)) {
                SettingsItem(
                    title = stringResource(R.string.spoof_hook_status_title),
                    description =
                        if (health.hookActive) {
                            stringResource(R.string.spoof_hook_status_active_desc, storageLabel)
                        } else {
                            stringResource(R.string.spoof_hook_status_inactive_desc, storageLabel)
                        },
                    valueText = hookBadge,
                    icon = Icons.Rounded.Extension,
                    showChevron = false,
                    onClick = { viewModel.refresh(showFeedback = true) },
                )
                if (!health.hookActive || health.storageMode == SpoofStorageMode.PRIVATE_FALLBACK) {
                    SettingsItem(
                        title = stringResource(R.string.spoof_lsposed_guide_title),
                        description = stringResource(R.string.spoof_lsposed_guide_desc),
                        valueText = stringResource(R.string.spoof_lsposed_guide_badge),
                        icon = Icons.Rounded.Info,
                        onClick = { showLsposedGuideDialog = true },
                    )
                }
                SettingsItem(
                    title = stringResource(R.string.spoof_per_app_entry_title),
                    description = stringResource(R.string.spoof_per_app_entry_desc),
                    valueText =
                        stringResource(
                            R.string.spoof_per_app_entry_badge,
                            uiState.enabledAppsCount,
                            uiState.configuredAppsCount,
                        ),
                    icon = Icons.Rounded.Apps,
                    onClick = onOpenPerAppSpoofing,
                )
            }
        }

        item {
            FeatureGroupCard(
                title = stringResource(R.string.spoof_group_media_google),
                descriptors = MEDIA_AND_GOOGLE_FEATURES,
                flags = uiState.flags,
                interactive = interactive,
                onToggle = { feature, checked ->
                    viewModel.updateFlags { current -> feature.update(current, checked) }
                },
                onShowInfo = { selectedInfoId = it.id },
            )
        }

        item {
            FeatureGroupCard(
                title = stringResource(R.string.spoof_group_gaming_display),
                descriptors = GAMING_AND_DISPLAY_FEATURES,
                flags = uiState.flags,
                interactive = interactive,
                onToggle = { feature, checked ->
                    viewModel.updateFlags { current -> feature.update(current, checked) }
                },
                onShowInfo = { selectedInfoId = it.id },
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.spoof_group_system_tweaks)) {
                val tweaksEnabled = interactive && health.systemTweaksSupported
                IconToggleItem(
                    title = stringResource(R.string.tweak_rotation_title),
                    description = stringResource(R.string.tweak_rotation_desc),
                    icon = Icons.Rounded.ScreenRotation,
                    checked = uiState.tweaksState.showRotationSuggestions ?: false,
                    enabled = tweaksEnabled,
                    onCheckedChange = viewModel::setRotationSuggestions,
                    onDisabledClick = {
                        Toast.makeText(context, privilegeNeededToast, Toast.LENGTH_SHORT).show()
                    },
                )
                IconToggleItem(
                    title = stringResource(R.string.tweak_show_touches_title),
                    description = stringResource(R.string.tweak_show_touches_desc),
                    icon = Icons.Rounded.TouchApp,
                    checked = uiState.tweaksState.showTouches ?: false,
                    enabled = tweaksEnabled,
                    onCheckedChange = viewModel::setShowTouches,
                    onDisabledClick = {
                        Toast.makeText(context, privilegeNeededToast, Toast.LENGTH_SHORT).show()
                    },
                )
                SettingsItem(
                    title = stringResource(R.string.tweak_setprop_title),
                    description =
                        if (health.setpropSupported) {
                            stringResource(R.string.tweak_setprop_desc_ready)
                        } else {
                            stringResource(R.string.tweak_setprop_desc_root_needed)
                        },
                    valueText =
                        if (health.setpropSupported) {
                            stringResource(R.string.spoof_root_ready_badge)
                        } else {
                            stringResource(R.string.spoof_root_required_badge)
                        },
                    icon = Icons.Rounded.Terminal,
                    enabled = interactive,
                    onClick = {
                        if (health.setpropSupported) {
                            showSetpropDialog = true
                        } else {
                            Toast.makeText(context, rootNeededToast, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.spoof_group_maintenance)) {
                SettingsItem(
                    title = stringResource(R.string.spoof_refresh_title),
                    description = stringResource(R.string.spoof_refresh_desc),
                    valueText = if (uiState.isLoading) stringResource(R.string.spoof_status_scanning) else null,
                    icon = Icons.Rounded.Refresh,
                    showChevron = false,
                    enabled = !uiState.isBusy,
                    onClick = { viewModel.refresh(showFeedback = true) },
                )
                SettingsItem(
                    title = stringResource(R.string.spoof_reset_title),
                    description = stringResource(R.string.spoof_reset_desc),
                    icon = Icons.Rounded.RestartAlt,
                    enabled = interactive,
                    onClick = { showResetDialog = true },
                )
            }
        }
    }

    if (selectedFeature != null) {
        FeatureInfoDialog(
            title = stringResource(selectedFeature.titleRes),
            body = stringResource(selectedFeature.infoBodyRes),
            scopeHint = stringResource(selectedFeature.scopeHintRes),
            onDismiss = { selectedInfoId = null },
        )
    }

    if (showResetDialog) {
        ResetSpoofDefaultsDialog(
            configuredProfilesCount = uiState.configuredAppsCount,
            onConfirmReset = { clearPerApp ->
                showResetDialog = false
                viewModel.resetDefaults(clearPerAppProfiles = clearPerApp)
            },
            onDismiss = { showResetDialog = false },
        )
    }

    if (showSetpropDialog) {
        SetpropDialog(
            onApply = { key, value ->
                showSetpropDialog = false
                viewModel.applySystemProp(key, value)
            },
            onDismiss = { showSetpropDialog = false },
        )
    }

    if (showLsposedGuideDialog) {
        LSPosedSetupDialog(
            onDismiss = { showLsposedGuideDialog = false },
        )
    }
}

@Composable
private fun FeatureGroupCard(
    title: String,
    descriptors: List<SpoofFeatureDescriptor>,
    flags: FeatureFlags,
    interactive: Boolean,
    onToggle: (SpoofFeatureDescriptor, Boolean) -> Unit,
    onShowInfo: (SpoofFeatureDescriptor) -> Unit,
) {
    RoundedCardContainer(title = title) {
        descriptors.forEach { feature ->
            FeatureCard(
                title = stringResource(feature.titleRes),
                description = stringResource(feature.descRes),
                icon = feature.icon,
                isEnabled = feature.isChecked(flags),
                isToggleEnabled = interactive,
                hasMoreSettings = true,
                onToggle = { checked -> onToggle(feature, checked) },
                onClick = { onShowInfo(feature) },
                onHelpClick = { onShowInfo(feature) },
            )
        }
    }
}

@Composable
private fun resolveSpoofFeedback(
    feedback: SpoofFeedback?,
    detail: String?,
): String? =
    when (feedback) {
        SpoofFeedback.REFRESHED -> stringResource(R.string.spoof_feedback_refreshed)
        SpoofFeedback.FLAGS_SAVED -> stringResource(R.string.spoof_feedback_flags_saved)
        SpoofFeedback.TWEAK_APPLIED -> stringResource(R.string.spoof_feedback_tweak_applied)
        SpoofFeedback.SETPROP_APPLIED -> stringResource(R.string.spoof_feedback_setprop_applied, detail.orEmpty())
        SpoofFeedback.RESET_DONE -> stringResource(R.string.spoof_feedback_reset_done)
        SpoofFeedback.ERROR -> stringResource(R.string.spoof_feedback_error, detail.orEmpty())
        null -> null
    }
