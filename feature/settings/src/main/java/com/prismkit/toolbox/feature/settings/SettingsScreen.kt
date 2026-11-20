package com.prismkit.toolbox.feature.settings

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.core.ui.R as CoreUiR
import com.prismkit.toolbox.model.PrismKitInfo
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.PrivilegePreference
import com.prismkit.toolbox.model.PrivilegeStatus
import com.prismkit.toolbox.privilege.StandardPrivilegeProvider
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.dialogs.PrismDialog
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.FeatureCard
import com.prismkit.toolbox.ui.core.cards.PermissionCard
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer
import com.prismkit.toolbox.ui.core.pickers.ColorPickerRow
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker
import com.prismkit.toolbox.utils.AppHapticMode

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val privilegeStatus by viewModel.privilegeStatus.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }

    var canDrawOverlays by remember { mutableStateOf(hasOverlayPermission(context)) }
    var canWriteSettings by remember { mutableStateOf(hasWriteSettingsPermission(context)) }

    fun refreshSpecialPermissions() {
        canDrawOverlays = hasOverlayPermission(context)
        canWriteSettings = hasWriteSettingsPermission(context)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshSpecialPermissions()
                    viewModel.refreshPrivileges()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(privilegeStatus, feedbackMessage) {
        refreshSpecialPermissions()
    }

    val feedbackText =
        feedbackMessage?.let { feedback ->
            stringResource(settingsFeedbackStringRes(feedback))
        }

    LaunchedEffect(feedbackMessage, feedbackText) {
        val message = feedbackText ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedbackMessage()
    }

    val themeOptions =
        listOf(
            ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
            ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
            ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
        )
    val hapticOptions =
        listOf(
            AppHapticMode.ENABLED to stringResource(R.string.settings_haptic_normal),
            AppHapticMode.STRONGER to stringResource(R.string.settings_haptic_stronger),
        )
    val languageOptions =
        listOf(
            "" to stringResource(R.string.settings_language_system),
            "en" to stringResource(R.string.settings_language_en),
            "vi" to stringResource(R.string.settings_language_vi),
        )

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
                title = stringResource(R.string.settings_title),
                caption = stringResource(R.string.settings_caption),
                state = headerState,
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.settings_group_appearance)) {
                PickerCardContainer {
                    SegmentedPicker(
                        items = themeOptions,
                        selectedItem = prefs.themeMode,
                        onItemSelected = viewModel::setThemeMode,
                    )
                }

                FeatureCard(
                    title = stringResource(R.string.settings_pitch_black_title),
                    description = stringResource(R.string.settings_pitch_black_desc),
                    icon = Icons.Rounded.Contrast,
                    isEnabled = prefs.pitchBlackTheme,
                    onToggle = viewModel::setPitchBlackTheme,
                    onClick = { viewModel.setPitchBlackTheme(!prefs.pitchBlackTheme) },
                    hasMoreSettings = false,
                )

                FeatureCard(
                    title = stringResource(R.string.settings_dynamic_color_title),
                    description = stringResource(R.string.settings_dynamic_color_desc),
                    icon = Icons.Rounded.Palette,
                    isEnabled = prefs.dynamicColor,
                    onToggle = viewModel::setDynamicColor,
                    onClick = { viewModel.setDynamicColor(!prefs.dynamicColor) },
                    hasMoreSettings = false,
                )

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.surfaceBright)
                            .padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.settings_accent_palette_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Text(
                        text = stringResource(R.string.settings_accent_palette_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    ColorPickerRow(
                        colors = AppPreferences.ACCENT_PALETTE,
                        selectedColorArgb = if (prefs.dynamicColor) null else prefs.accentSeed,
                        onColorSelected = viewModel::selectAccentSeed,
                    )
                }
            }
        }

        item {
            PermissionsSection(
                prefs = prefs,
                privilegeStatus = privilegeStatus,
                canDrawOverlays = canDrawOverlays,
                canWriteSettings = canWriteSettings,
                viewModel = viewModel,
                onLaunchSettingsIntent = { intent -> launchSettingsIntent(context, intent) },
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.settings_group_haptics)) {
                FeatureCard(
                    title = stringResource(R.string.settings_haptics_enabled_title),
                    description = stringResource(R.string.settings_haptics_enabled_desc),
                    icon = Icons.Rounded.Vibration,
                    isEnabled = prefs.hapticsEnabled,
                    onToggle = viewModel::setHapticsEnabled,
                    onClick = { viewModel.setHapticsEnabled(!prefs.hapticsEnabled) },
                    hasMoreSettings = false,
                )

                PickerCardContainer {
                    SegmentedPicker(
                        items = hapticOptions,
                        selectedItem = prefs.hapticMode,
                        onItemSelected = viewModel::setHapticMode,
                        enabled = prefs.hapticsEnabled,
                    )
                }
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.settings_group_language)) {
                PickerCardContainer {
                    val activeLocaleTag =
                        AppCompatDelegate.getApplicationLocales().toLanguageTags().ifBlank { prefs.languageTag }
                    val normalizedLanguageTag =
                        when {
                            activeLocaleTag.startsWith("vi", ignoreCase = true) -> "vi"
                            activeLocaleTag.startsWith("en", ignoreCase = true) -> "en"
                            else -> ""
                        }
                    SegmentedPicker(
                        items = languageOptions,
                        selectedItem = normalizedLanguageTag,
                        onItemSelected = { tag ->
                            viewModel.setLanguageTag(tag)
                            val locales =
                                if (tag.isEmpty()) {
                                    LocaleListCompat.getEmptyLocaleList()
                                } else {
                                    LocaleListCompat.forLanguageTags(tag)
                                }
                            AppCompatDelegate.setApplicationLocales(locales)
                        },
                    )
                }
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.settings_group_about)) {
                SettingsItem(
                    title = stringResource(R.string.settings_version_title),
                    valueText = PrismKitInfo.VERSION_NAME,
                    icon = Icons.Rounded.Verified,
                    showChevron = false,
                )

                SettingsItem(
                    title = stringResource(R.string.settings_licenses_title),
                    description = stringResource(R.string.settings_licenses_desc),
                    icon = Icons.Rounded.Info,
                    onClick = { showAboutDialog = true },
                )
            }
        }
    }

    if (showAboutDialog) {
        PrismDialog(
            title = stringResource(R.string.settings_licenses_title),
            text = stringResource(R.string.settings_about_dialog_body),
            icon = Icons.Rounded.Info,
            confirmLabel = stringResource(CoreUiR.string.action_close),
            dismissLabel = null,
            onConfirm = { showAboutDialog = false },
            onDismissRequest = { showAboutDialog = false },
        )
    }
}

@Composable
private fun PermissionsSection(
    prefs: AppPreferences,
    privilegeStatus: PrivilegeStatus,
    canDrawOverlays: Boolean,
    canWriteSettings: Boolean,
    viewModel: SettingsViewModel,
    onLaunchSettingsIntent: (Intent) -> Unit,
) {
    val context = LocalContext.current
    val privilegeOptions =
        listOf(
            PrivilegePreference.AUTO to stringResource(R.string.settings_priv_pref_auto),
            PrivilegePreference.ROOT to stringResource(R.string.settings_priv_pref_root),
            PrivilegePreference.SHIZUKU to stringResource(R.string.settings_priv_pref_shizuku),
            PrivilegePreference.STANDARD to stringResource(R.string.settings_priv_pref_standard),
        )
    val activeModeLabel =
        when (privilegeStatus.activeMode) {
            PrivilegeMode.ROOT -> stringResource(CoreUiR.string.device_privilege_root)
            PrivilegeMode.SHIZUKU -> stringResource(CoreUiR.string.device_privilege_shizuku)
            PrivilegeMode.STANDARD -> stringResource(CoreUiR.string.device_privilege_standard)
        }

    RoundedCardContainer(title = stringResource(R.string.settings_group_permissions)) {
        PickerCardContainer(verticalSpacing = 8.dp) {
            Text(
                text = stringResource(R.string.settings_priv_mode_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_priv_mode_active_caption, activeModeLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SegmentedPicker(
                items = privilegeOptions,
                selectedItem = prefs.privilegePreference,
                onItemSelected = viewModel::setPrivilegePreference,
            )
        }

        FeatureCard(
            title = stringResource(R.string.settings_root_fallback_title),
            description = stringResource(R.string.settings_root_fallback_desc),
            icon = Icons.Rounded.Security,
            isEnabled = prefs.rootFallbackEnabled,
            onToggle = viewModel::setRootFallbackEnabled,
            onClick = { viewModel.setRootFallbackEnabled(!prefs.rootFallbackEnabled) },
            hasMoreSettings = false,
        )

        PermissionCard(
            icon = Icons.Rounded.AdminPanelSettings,
            title = stringResource(R.string.settings_perm_root_title),
            description =
                if (privilegeStatus.rootGranted) {
                    stringResource(R.string.settings_perm_root_desc_granted)
                } else {
                    stringResource(R.string.settings_perm_root_desc_missing)
                },
            dependentFeatures =
                listOf(
                    stringResource(R.string.settings_dep_integrity),
                    stringResource(R.string.settings_dep_diagnostics),
                    stringResource(R.string.settings_dep_reboot),
                    stringResource(R.string.settings_dep_overlay),
                ),
            isGranted = privilegeStatus.rootGranted,
            actionLabel =
                if (privilegeStatus.rootGranted) {
                    stringResource(R.string.settings_perm_action_recheck)
                } else {
                    stringResource(R.string.settings_perm_action_request_root)
                },
            onActionClick = viewModel::requestRootAccess,
        )

        val shizukuDesc =
            when {
                privilegeStatus.shizukuAuthorized -> stringResource(R.string.settings_perm_shizuku_desc_authorized)
                privilegeStatus.shizukuRunning -> stringResource(R.string.settings_perm_shizuku_desc_running)
                privilegeStatus.shizukuInstalled -> stringResource(R.string.settings_perm_shizuku_desc_stopped)
                else -> stringResource(R.string.settings_perm_shizuku_desc_missing)
            }
        val shizukuActionLabel =
            if (privilegeStatus.shizukuRunning && !privilegeStatus.shizukuAuthorized) {
                stringResource(R.string.settings_perm_action_authorize)
            } else {
                stringResource(R.string.settings_perm_action_refresh)
            }

        PermissionCard(
            icon = Icons.Rounded.Terminal,
            title = stringResource(R.string.settings_perm_shizuku_title),
            description = shizukuDesc,
            dependentFeatures =
                listOf(
                    stringResource(R.string.settings_dep_overlay_non_root),
                    stringResource(R.string.settings_dep_diagnostics),
                ),
            isGranted = privilegeStatus.shizukuAuthorized,
            actionLabel = shizukuActionLabel,
            onActionClick = {
                if (privilegeStatus.shizukuRunning && !privilegeStatus.shizukuAuthorized) {
                    viewModel.requestShizukuPermission()
                } else {
                    viewModel.refreshPrivileges()
                }
            },
        )

        val canPrivilegedGrantOverlay =
            !canDrawOverlays && (privilegeStatus.rootGranted || privilegeStatus.shizukuAuthorized)
        val privilegedOverlayLabel =
            if (privilegeStatus.rootGranted) {
                stringResource(R.string.settings_perm_action_grant_root)
            } else {
                stringResource(R.string.settings_perm_action_grant_shizuku)
            }

        PermissionCard(
            icon = Icons.Rounded.Layers,
            title = stringResource(R.string.settings_perm_overlay_title),
            description = stringResource(R.string.settings_perm_overlay_desc),
            dependentFeatures = listOf(stringResource(R.string.settings_dep_overlay)),
            isGranted = canDrawOverlays,
            actionLabel = stringResource(R.string.settings_perm_action_open_settings),
            onActionClick = {
                onLaunchSettingsIntent(StandardPrivilegeProvider.createManageOverlayPermissionIntent(context))
            },
            shizukuActionLabel = if (canPrivilegedGrantOverlay) privilegedOverlayLabel else null,
            shizukuActionEnabled = canPrivilegedGrantOverlay,
            onShizukuActionClick = if (canPrivilegedGrantOverlay) viewModel::grantOverlayViaPrivileged else null,
        )

        PermissionCard(
            icon = Icons.Rounded.FolderOpen,
            title = stringResource(R.string.settings_perm_storage_title),
            description = stringResource(R.string.settings_perm_storage_desc),
            dependentFeatures =
                listOf(
                    stringResource(R.string.settings_dep_avatar),
                    stringResource(R.string.settings_dep_payload),
                    stringResource(R.string.settings_dep_backup),
                ),
            isGranted = true,
            actionLabel = stringResource(R.string.settings_perm_action_app_settings),
            onActionClick = {
                onLaunchSettingsIntent(StandardPrivilegeProvider.createAppDetailsIntent(context))
            },
        )

        val canRootGrantWriteSettings =
            !canWriteSettings && privilegeStatus.rootGranted && prefs.rootFallbackEnabled
        PermissionCard(
            icon = Icons.Rounded.Tune,
            title = stringResource(R.string.settings_perm_write_settings_title),
            description = stringResource(R.string.settings_perm_write_settings_desc),
            dependentFeatures = listOf(stringResource(R.string.settings_dep_fallback)),
            isGranted = canWriteSettings,
            actionLabel = stringResource(R.string.settings_perm_action_open_settings),
            onActionClick = {
                onLaunchSettingsIntent(StandardPrivilegeProvider.createManageWriteSettingsIntent(context))
            },
            secondaryActionLabel =
                if (canRootGrantWriteSettings) {
                    stringResource(R.string.settings_perm_action_grant_root)
                } else {
                    null
                },
            onSecondaryActionClick = if (canRootGrantWriteSettings) viewModel::grantWriteSettingsViaRoot else null,
        )
    }
}

@Composable
private fun PickerCardContainer(
    verticalSpacing: androidx.compose.ui.unit.Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.surfaceBright)
                .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        content = content,
    )
}

private fun hasOverlayPermission(context: Context): Boolean =
    runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)

private fun hasWriteSettingsPermission(context: Context): Boolean =
    runCatching { Settings.System.canWrite(context) }.getOrDefault(false)

private fun settingsFeedbackStringRes(feedback: SettingsFeedback): Int =
    when (feedback) {
        SettingsFeedback.FALLBACK_GRANTED -> R.string.settings_feedback_fallback_granted
        SettingsFeedback.ROOT_REQUIRED_FALLBACK -> R.string.settings_feedback_root_required_fallback
        SettingsFeedback.ROOT_GRANTED -> R.string.settings_feedback_root_granted
        SettingsFeedback.ROOT_DENIED -> R.string.settings_feedback_root_denied
        SettingsFeedback.SHIZUKU_NOT_INSTALLED -> R.string.settings_feedback_shizuku_not_installed
        SettingsFeedback.SHIZUKU_NOT_RUNNING -> R.string.settings_feedback_shizuku_not_running
        SettingsFeedback.SHIZUKU_STATUS_UPDATED -> R.string.settings_feedback_shizuku_status_updated
        SettingsFeedback.WRITE_SETTINGS_GRANTED -> R.string.settings_feedback_write_settings_granted
        SettingsFeedback.OVERLAY_GRANTED -> R.string.settings_feedback_overlay_granted
        SettingsFeedback.ACTION_FAILED -> R.string.settings_feedback_action_failed
    }

private fun launchSettingsIntent(
    context: Context,
    intent: Intent,
) {
    val launched = runCatching { context.startActivity(intent) }.isSuccess
    if (!launched) {
        runCatching {
            context.startActivity(StandardPrivilegeProvider.createAppDetailsIntent(context))
        }.onFailure {
            Toast.makeText(context, context.getString(R.string.settings_intent_unavailable), Toast.LENGTH_SHORT).show()
        }
    }
}
