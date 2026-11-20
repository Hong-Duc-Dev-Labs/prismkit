package com.prismkit.toolbox.feature.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.core.ui.R as CoreUiR
import com.prismkit.toolbox.model.PrismKitInfo
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.dialogs.PrismDialog
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.FeatureCard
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
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()
    var showAboutDialog by rememberSaveable { mutableStateOf(false) }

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
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.surfaceBright)
                            .padding(12.dp),
                ) {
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

                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.surfaceBright)
                            .padding(12.dp),
                ) {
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
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.surfaceBright)
                            .padding(12.dp),
                ) {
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
