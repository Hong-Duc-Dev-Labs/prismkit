package com.prismkit.toolbox.feature.integrity

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Store
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.IconToggleItem
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer

@Composable
fun IntegrityFixScreen(
    viewModel: IntegrityFixViewModel,
    onOpenTargetList: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()

    var showPifDialog by rememberSaveable { mutableStateOf(false) }
    var showKeyboxDialog by remember { mutableStateOf(false) }
    var keyboxInitialXml by remember { mutableStateOf("") }
    var showPatchDialog by rememberSaveable { mutableStateOf(false) }
    var showExportDialog by rememberSaveable { mutableStateOf(false) }
    var showRemoteUrlDialog by rememberSaveable { mutableStateOf(false) }
    var showRestoreDialog by rememberSaveable { mutableStateOf(false) }
    var pendingIncludeKeybox by rememberSaveable { mutableStateOf(false) }

    val importKeyboxLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                showKeyboxDialog = false
                keyboxInitialXml = ""
                viewModel.importKeyboxFromUri(uri)
            }
        }

    val exportBundleLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                viewModel.exportBundleToUri(uri, includeKeybox = pendingIncludeKeybox)
            }
        }

    val importBundleLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                viewModel.importBundleFromUri(uri)
            }
        }

    val feedbackText = resolveFeedbackMessage(uiState.feedback, uiState.feedbackDetail)
    LaunchedEffect(uiState.feedback, uiState.feedbackDetail, feedbackText) {
        val text = feedbackText ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedback()
    }

    val canWrite = uiState.health.writable
    val interactive = canWrite && !uiState.isLoading && !uiState.isBusy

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
                title = stringResource(R.string.integrity_title),
                caption = stringResource(R.string.integrity_caption),
                state = headerState,
            )
        }

        item {
            StatusAndHealthGroup(
                uiState = uiState,
                onRefresh = { viewModel.refresh(showFeedback = true) },
                onRestoreClick = { showRestoreDialog = true },
            )
        }

        item {
            FlagsGroup(
                uiState = uiState,
                enabled = interactive,
                onUpdateFlag = viewModel::updateFlag,
            )
        }

        item {
            ConfigGroup(
                uiState = uiState,
                enabled = interactive,
                onEditPif = { showPifDialog = true },
                onEditKeybox = {
                    viewModel.loadRawKeyboxForEditor { xml ->
                        keyboxInitialXml = xml
                        showKeyboxDialog = true
                    }
                },
                onEditPatch = { showPatchDialog = true },
                onOpenTargetList = onOpenTargetList,
            )
        }

        item {
            BundleGroup(
                canExport = interactive,
                canImport = interactive,
                onExportClick = { showExportDialog = true },
                onImportClick = {
                    importBundleLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                },
            )
        }

        item {
            RemoteSyncGroup(
                uiState = uiState,
                onEditUrl = { showRemoteUrlDialog = true },
                onUpdateConfig = viewModel::updateRemoteSyncConfig,
                onCheckUpdates = viewModel::checkRemoteUpdates,
                onSyncNow = viewModel::syncRemoteNow,
            )
        }
    }

    if (showPifDialog) {
        PifEditorDialog(
            initialProfile = uiState.pifProfile,
            onSaveProfile = { profile ->
                showPifDialog = false
                viewModel.savePifProfile(profile)
            },
            onSaveRawJson = { rawJson ->
                showPifDialog = false
                viewModel.savePifFromRawJson(rawJson)
            },
            onDismiss = { showPifDialog = false },
        )
    }

    if (showKeyboxDialog) {
        KeyboxEditorDialog(
            initialXml = keyboxInitialXml,
            summary = uiState.keyboxSummary,
            onImportFile = {
                importKeyboxLauncher.launch(arrayOf("text/xml", "application/xml", "*/*"))
            },
            onSaveXml = { xml ->
                showKeyboxDialog = false
                keyboxInitialXml = ""
                viewModel.saveKeyboxXml(xml)
            },
            onDismiss = {
                showKeyboxDialog = false
                keyboxInitialXml = ""
            },
        )
    }

    if (showPatchDialog) {
        SecurityPatchDialog(
            initialConfig = uiState.securityPatch,
            pifSecurityPatch = uiState.pifProfile?.securityPatch,
            onApplyToday = {
                showPatchDialog = false
                viewModel.applySecurityPatchToday()
            },
            onApplyFromPif = {
                showPatchDialog = false
                viewModel.applySecurityPatchFromPif()
            },
            onSave = { config ->
                showPatchDialog = false
                viewModel.saveSecurityPatch(config)
            },
            onDismiss = { showPatchDialog = false },
        )
    }

    if (showExportDialog) {
        ExportBundleDialog(
            hasKeybox = uiState.keyboxSummary.present,
            onExport = { includeKeybox ->
                pendingIncludeKeybox = includeKeybox
                showExportDialog = false
                exportBundleLauncher.launch("prismkit-integrity-bundle.json")
            },
            onDismiss = { showExportDialog = false },
        )
    }

    if (showRemoteUrlDialog) {
        RemoteSyncUrlDialog(
            initialUrl = uiState.remoteSyncConfig.baseUrl,
            onSaveUrl = { url ->
                showRemoteUrlDialog = false
                viewModel.updateRemoteSyncConfig { it.copy(baseUrl = url) }
            },
            onDismiss = { showRemoteUrlDialog = false },
        )
    }

    if (showRestoreDialog) {
        RestoreBackupDialog(
            onConfirmRestore = {
                showRestoreDialog = false
                viewModel.restoreAllBackups()
            },
            onDismiss = { showRestoreDialog = false },
        )
    }
}

@Composable
private fun StatusAndHealthGroup(
    uiState: IntegrityUiState,
    onRefresh: () -> Unit,
    onRestoreClick: () -> Unit,
) {
    val health = uiState.health
    val rootNeededBadge = stringResource(R.string.integrity_status_root_needed)
    val activeBadge = stringResource(R.string.integrity_status_active)
    val missingBadge = stringResource(R.string.integrity_status_missing)

    RoundedCardContainer(title = stringResource(R.string.integrity_group_status)) {
        SettingsItem(
            title = stringResource(R.string.integrity_tricky_title),
            description =
                when {
                    !health.writable -> stringResource(R.string.integrity_root_required_desc)
                    health.trickyStoreInstalled -> stringResource(R.string.integrity_tricky_ready)
                    else -> stringResource(R.string.integrity_tricky_missing)
                },
            valueText =
                when {
                    !health.writable -> rootNeededBadge
                    health.trickyStoreInstalled -> activeBadge
                    else -> missingBadge
                },
            icon = Icons.Rounded.Shield,
            showChevron = false,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_pif_title),
            description =
                when {
                    !health.writable -> stringResource(R.string.integrity_root_required_desc)
                    health.pifInstalled ->
                        stringResource(
                            R.string.integrity_pif_detected,
                            health.pifFilePath ?: health.pifModuleName ?: "pif.json",
                        )
                    else -> stringResource(R.string.integrity_pif_missing)
                },
            valueText =
                when {
                    !health.writable -> rootNeededBadge
                    health.pifInstalled -> health.pifModuleName ?: activeBadge
                    else -> missingBadge
                },
            icon = Icons.Rounded.Build,
            showChevron = false,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_refresh_title),
            description = stringResource(R.string.integrity_refresh_desc),
            valueText = if (uiState.isLoading || uiState.isBusy) stringResource(R.string.integrity_status_scanning) else null,
            icon = Icons.Rounded.Refresh,
            showChevron = false,
            enabled = !uiState.isBusy,
            onClick = onRefresh,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_restore_title),
            description =
                if (health.backupAvailable) {
                    stringResource(R.string.integrity_restore_desc_available)
                } else {
                    stringResource(R.string.integrity_restore_desc_none)
                },
            valueText =
                if (health.backupAvailable) {
                    stringResource(R.string.integrity_restore_ready)
                } else {
                    stringResource(R.string.integrity_restore_none)
                },
            icon = Icons.Rounded.Restore,
            enabled = health.writable && health.backupAvailable && !uiState.isBusy,
            showChevron = false,
            onClick = if (health.writable && health.backupAvailable) onRestoreClick else null,
        )
    }
}

@Composable
private fun FlagsGroup(
    uiState: IntegrityUiState,
    enabled: Boolean,
    onUpdateFlag: ((com.prismkit.toolbox.model.IntegrityFlags) -> com.prismkit.toolbox.model.IntegrityFlags) -> Unit,
) {
    val flags = uiState.flags
    RoundedCardContainer(title = stringResource(R.string.integrity_group_flags)) {
        IconToggleItem(
            title = stringResource(R.string.integrity_flag_spoof_gms_title),
            description = stringResource(R.string.integrity_flag_spoof_gms_desc),
            icon = Icons.Rounded.VerifiedUser,
            checked = flags.spoofGms,
            enabled = enabled,
            onCheckedChange = { checked -> onUpdateFlag { it.copy(spoofGms = checked) } },
        )
        IconToggleItem(
            title = stringResource(R.string.integrity_flag_spoof_vending_title),
            description = stringResource(R.string.integrity_flag_spoof_vending_desc),
            icon = Icons.Rounded.Store,
            checked = flags.spoofVending,
            enabled = enabled,
            onCheckedChange = { checked -> onUpdateFlag { it.copy(spoofVending = checked) } },
        )
        IconToggleItem(
            title = stringResource(R.string.integrity_flag_spoof_keybox_title),
            description = stringResource(R.string.integrity_flag_spoof_keybox_desc),
            icon = Icons.Rounded.Key,
            checked = flags.spoofKeybox,
            enabled = enabled,
            onCheckedChange = { checked -> onUpdateFlag { it.copy(spoofKeybox = checked) } },
        )
        IconToggleItem(
            title = stringResource(R.string.integrity_flag_keybox_all_title),
            description = stringResource(R.string.integrity_flag_keybox_all_desc),
            icon = Icons.Rounded.Security,
            checked = flags.keyboxAllApps,
            enabled = enabled,
            onCheckedChange = { checked -> onUpdateFlag { it.copy(keyboxAllApps = checked) } },
        )
        IconToggleItem(
            title = stringResource(R.string.integrity_flag_force_broken_tee_title),
            description = stringResource(R.string.integrity_flag_force_broken_tee_desc),
            icon = Icons.Rounded.Memory,
            checked = flags.forceBrokenTee,
            enabled = enabled,
            onCheckedChange = { checked -> onUpdateFlag { it.copy(forceBrokenTee = checked) } },
        )
    }
}

@Composable
private fun ConfigGroup(
    uiState: IntegrityUiState,
    enabled: Boolean,
    onEditPif: () -> Unit,
    onEditKeybox: () -> Unit,
    onEditPatch: () -> Unit,
    onOpenTargetList: () -> Unit,
) {
    val pif = uiState.pifProfile
    val keybox = uiState.keyboxSummary
    val patch = uiState.securityPatch
    val unsetShort = stringResource(R.string.integrity_patch_unset_short)

    RoundedCardContainer(title = stringResource(R.string.integrity_group_config)) {
        SettingsItem(
            title = stringResource(R.string.integrity_pif_editor_title),
            description =
                if (pif == null) {
                    stringResource(R.string.integrity_pif_editor_empty)
                } else {
                    val primary = listOf(pif.manufacturer, pif.model).filter { it.isNotBlank() }.joinToString(" ")
                    val secondary = pif.securityPatch.ifBlank { pif.device }.ifBlank { pif.fingerprint.take(24) }
                    stringResource(
                        R.string.integrity_pif_editor_summary,
                        primary.ifBlank { pif.device },
                        secondary,
                    )
                },
            valueText = pif?.device?.takeIf { it.isNotBlank() },
            icon = Icons.Rounded.PhoneAndroid,
            enabled = enabled,
            onClick = onEditPif,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_keybox_title),
            description =
                when {
                    !keybox.present -> stringResource(R.string.integrity_keybox_empty)
                    keybox.valid ->
                        stringResource(
                            R.string.integrity_keybox_valid_summary,
                            keybox.deviceId,
                            keybox.keyCount,
                            keybox.algorithms.joinToString("/"),
                            keybox.certCount,
                        )
                    else ->
                        stringResource(
                            R.string.integrity_keybox_invalid_summary,
                            keybox.parseError ?: "",
                        )
                },
            valueText =
                when {
                    !keybox.present -> stringResource(R.string.integrity_keybox_badge_empty)
                    keybox.valid -> stringResource(R.string.integrity_keybox_badge_valid)
                    else -> stringResource(R.string.integrity_keybox_badge_invalid)
                },
            icon = Icons.Rounded.Key,
            enabled = enabled,
            onClick = onEditKeybox,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_patch_title),
            description =
                if (patch.isEmpty) {
                    stringResource(R.string.integrity_patch_unset)
                } else {
                    stringResource(
                        R.string.integrity_patch_summary,
                        patch.all.ifBlank { unsetShort },
                        patch.system.ifBlank { unsetShort },
                        patch.boot.ifBlank { unsetShort },
                        patch.vendor.ifBlank { unsetShort },
                    )
                },
            valueText = patch.all.takeIf { it.isNotBlank() },
            icon = Icons.Rounded.CalendarMonth,
            enabled = enabled,
            onClick = onEditPatch,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_targets_title),
            description = stringResource(R.string.integrity_targets_desc),
            valueText = stringResource(R.string.integrity_targets_count, uiState.targets.size),
            icon = Icons.Rounded.Apps,
            onClick = onOpenTargetList,
        )
    }
}

@Composable
private fun BundleGroup(
    canExport: Boolean,
    canImport: Boolean,
    onExportClick: () -> Unit,
    onImportClick: () -> Unit,
) {
    RoundedCardContainer(title = stringResource(R.string.integrity_group_bundle)) {
        SettingsItem(
            title = stringResource(R.string.integrity_export_title),
            description = stringResource(R.string.integrity_export_desc),
            icon = Icons.Rounded.Backup,
            enabled = canExport,
            onClick = onExportClick,
        )
        SettingsItem(
            title = stringResource(R.string.integrity_import_title),
            description = stringResource(R.string.integrity_import_desc),
            icon = Icons.Rounded.FileOpen,
            enabled = canImport,
            onClick = onImportClick,
        )
    }
}

@Composable
private fun RemoteSyncGroup(
    uiState: IntegrityUiState,
    onEditUrl: () -> Unit,
    onUpdateConfig: ((com.prismkit.toolbox.model.RemoteSyncConfig) -> com.prismkit.toolbox.model.RemoteSyncConfig) -> Unit,
    onCheckUpdates: () -> Unit,
    onSyncNow: () -> Unit,
) {
    val cfg = uiState.remoteSyncConfig
    val status = uiState.remoteSyncStatus
    val hasUrl = cfg.baseUrl.isNotBlank()
    val unsetShort = stringResource(R.string.integrity_patch_unset_short)

    RoundedCardContainer(title = stringResource(R.string.integrity_group_sync)) {
        SettingsItem(
            title = stringResource(R.string.integrity_sync_url_title),
            description =
                cfg.baseUrl.ifBlank {
                    stringResource(R.string.integrity_sync_url_unset)
                },
            icon = Icons.Rounded.Link,
            enabled = !uiState.isBusy,
            onClick = onEditUrl,
        )

        IconToggleItem(
            title = stringResource(R.string.integrity_sync_auto_pif_title),
            description = stringResource(R.string.integrity_sync_auto_pif_desc),
            icon = Icons.Rounded.PhoneAndroid,
            checked = cfg.autoUpdatePif,
            enabled = !uiState.isBusy,
            onCheckedChange = { checked -> onUpdateConfig { it.copy(autoUpdatePif = checked) } },
        )

        IconToggleItem(
            title = stringResource(R.string.integrity_sync_auto_patch_title),
            description = stringResource(R.string.integrity_sync_auto_patch_desc),
            icon = Icons.Rounded.CalendarMonth,
            checked = cfg.autoUpdatePatch,
            enabled = !uiState.isBusy,
            onCheckedChange = { checked -> onUpdateConfig { it.copy(autoUpdatePatch = checked) } },
        )

        IconToggleItem(
            title = stringResource(R.string.integrity_sync_auto_keybox_title),
            description = stringResource(R.string.integrity_sync_auto_keybox_desc),
            icon = Icons.Rounded.Key,
            checked = cfg.autoUpdateKeybox,
            enabled = !uiState.isBusy,
            onCheckedChange = { checked -> onUpdateConfig { it.copy(autoUpdateKeybox = checked) } },
        )

        SettingsItem(
            title = stringResource(R.string.integrity_sync_check_title),
            description =
                if (status.lastCheckedEpochMs > 0L || status.localDateVersion.isNotBlank()) {
                    stringResource(
                        R.string.integrity_sync_check_desc_version,
                        status.localDateVersion.ifBlank { unsetShort },
                        status.remoteDateVersion ?: unsetShort,
                    )
                } else {
                    stringResource(R.string.integrity_sync_check_desc_never)
                },
            valueText =
                when {
                    status.updateAvailable -> stringResource(R.string.integrity_sync_badge_update)
                    status.remoteDateVersion != null -> stringResource(R.string.integrity_sync_badge_current)
                    else -> null
                },
            icon = Icons.Rounded.CloudSync,
            showChevron = false,
            enabled = hasUrl && !uiState.isBusy,
            onClick = if (hasUrl) onCheckUpdates else null,
        )

        SettingsItem(
            title = stringResource(R.string.integrity_sync_now_title),
            description =
                stringResource(
                    R.string.integrity_sync_now_desc_cached,
                    if (status.cachedPifAvailable) "✓" else unsetShort,
                    status.cachedDeviceModelsCount,
                    status.cachedAppPropsCount,
                ),
            icon = Icons.Rounded.CloudDownload,
            showChevron = false,
            enabled = hasUrl && !uiState.isBusy,
            onClick = if (hasUrl) onSyncNow else null,
        )
    }
}

@Composable
private fun resolveFeedbackMessage(
    feedback: IntegrityFeedback?,
    detail: String?,
): String? =
    when (feedback) {
        null -> null
        IntegrityFeedback.REFRESHED -> stringResource(R.string.integrity_feedback_refreshed)
        IntegrityFeedback.PIF_SAVED -> stringResource(R.string.integrity_feedback_pif_saved)
        IntegrityFeedback.KEYBOX_SAVED -> stringResource(R.string.integrity_feedback_keybox_saved)
        IntegrityFeedback.KEYBOX_IMPORTED -> stringResource(R.string.integrity_feedback_keybox_imported)
        IntegrityFeedback.PATCH_SAVED -> stringResource(R.string.integrity_feedback_patch_saved)
        IntegrityFeedback.TARGETS_SAVED -> stringResource(R.string.integrity_feedback_targets_saved)
        IntegrityFeedback.FLAGS_SAVED -> stringResource(R.string.integrity_feedback_flags_saved)
        IntegrityFeedback.BACKUP_RESTORED -> stringResource(R.string.integrity_feedback_backup_restored)
        IntegrityFeedback.NO_BACKUP_FOUND -> stringResource(R.string.integrity_feedback_no_backup)
        IntegrityFeedback.BUNDLE_EXPORTED -> stringResource(R.string.integrity_feedback_bundle_exported)
        IntegrityFeedback.BUNDLE_IMPORTED -> stringResource(R.string.integrity_feedback_bundle_imported)
        IntegrityFeedback.REMOTE_CONFIG_SAVED -> stringResource(R.string.integrity_feedback_remote_saved)
        IntegrityFeedback.REMOTE_UP_TO_DATE -> stringResource(R.string.integrity_feedback_remote_up_to_date)
        IntegrityFeedback.REMOTE_UPDATE_FOUND -> stringResource(R.string.integrity_feedback_remote_update_found)
        IntegrityFeedback.REMOTE_SYNCED -> stringResource(R.string.integrity_feedback_remote_synced)
        IntegrityFeedback.ERROR ->
            stringResource(R.string.integrity_feedback_error, detail.orEmpty())
    }
