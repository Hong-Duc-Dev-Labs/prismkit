package com.prismkit.toolbox.feature.home

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.core.ui.R as CoreUiR
import com.prismkit.toolbox.model.AttestationReport
import com.prismkit.toolbox.model.AttestationSecurityLevel
import com.prismkit.toolbox.model.PrivilegeMode
import com.prismkit.toolbox.model.RebootTarget
import com.prismkit.toolbox.model.SelinuxMode
import com.prismkit.toolbox.model.SpoofStorageMode
import com.prismkit.toolbox.model.VerifiedBootState
import com.prismkit.toolbox.ui.components.DeviceHeroCard
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.dialogs.PrismDialog
import com.prismkit.toolbox.ui.components.rememberDefaultDeviceHeroState
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onCopySpec: ((label: String, value: String) -> Unit)? = null,
    onOpenTools: (() -> Unit)? = null,
    onOpenIntegrity: (() -> Unit)? = null,
    onOpenSpoof: (() -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()

    var showAvatarDialog by rememberSaveable { mutableStateOf(false) }
    var showRebootDialog by rememberSaveable { mutableStateOf(false) }
    var showRebootUnavailableDialog by rememberSaveable { mutableStateOf(false) }

    val avatarPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
            if (uri != null) {
                viewModel.saveAvatarFromUri(uri)
            }
        }

    fun launchImagePicker() {
        avatarPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    val feedbackText =
        uiState.actionMessage?.let { feedback ->
            stringResource(feedbackStringRes(feedback))
        }

    LaunchedEffect(uiState.actionMessage, feedbackText) {
        val text = feedbackText ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.consumeActionMessage()
    }

    val privilegeBadge =
        when (uiState.privilegeStatus.activeMode) {
            PrivilegeMode.ROOT -> stringResource(CoreUiR.string.device_privilege_root)
            PrivilegeMode.SHIZUKU -> stringResource(CoreUiR.string.device_privilege_shizuku)
            PrivilegeMode.STANDARD -> stringResource(CoreUiR.string.device_privilege_standard)
        }

    val heroState =
        rememberDefaultDeviceHeroState(
            privilegeBadge = privilegeBadge,
            avatarUri = uiState.avatarPath,
        ).copy(avatarCacheKey = uiState.avatarVersion)

    val isRootActive =
        uiState.privilegeStatus.activeMode == PrivilegeMode.ROOT && uiState.privilegeStatus.rootGranted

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
                title = stringResource(R.string.home_title),
                caption = stringResource(R.string.home_caption),
                state = headerState,
            )
        }

        item {
            DeviceHeroCard(
                state = heroState,
                onCopySpec = onCopySpec,
                onAvatarClick = {
                    if (uiState.avatarPath.isNullOrBlank()) {
                        launchImagePicker()
                    } else {
                        showAvatarDialog = true
                    }
                },
            )
        }

        item {
            DiagnosticsCard(
                uiState = uiState,
                privilegeBadge = privilegeBadge,
                onCopySpec = onCopySpec,
                onOpenIntegrity = onOpenIntegrity,
                onOpenSpoof = onOpenSpoof,
            )
        }

        item {
            QuickActionsCard(
                isLoading = uiState.isLoading,
                isRebooting = uiState.isRebooting,
                isRootActive = isRootActive,
                onRefresh = viewModel::refreshDiagnostics,
                onOpenTools = onOpenTools,
                onRebootClick = {
                    if (isRootActive) {
                        showRebootDialog = true
                    } else {
                        showRebootUnavailableDialog = true
                    }
                },
            )
        }
    }

    if (showAvatarDialog) {
        AvatarActionsDialog(
            onChooseNew = {
                showAvatarDialog = false
                launchImagePicker()
            },
            onRemoveAvatar = {
                showAvatarDialog = false
                viewModel.removeAvatar()
            },
            onDismiss = { showAvatarDialog = false },
        )
    }

    if (showRebootDialog) {
        RebootConfirmationDialog(
            onConfirmReboot = { target ->
                showRebootDialog = false
                viewModel.reboot(target)
            },
            onDismiss = { showRebootDialog = false },
        )
    }

    if (showRebootUnavailableDialog) {
        PrismDialog(
            title = stringResource(R.string.home_reboot_unavailable_title),
            text = stringResource(R.string.home_reboot_unavailable_body),
            icon = Icons.Rounded.RestartAlt,
            confirmLabel = stringResource(CoreUiR.string.action_close),
            dismissLabel = null,
            onConfirm = { showRebootUnavailableDialog = false },
            onDismissRequest = { showRebootUnavailableDialog = false },
        )
    }
}

@Composable
private fun DiagnosticsCard(
    uiState: HomeUiState,
    privilegeBadge: String,
    onCopySpec: ((label: String, value: String) -> Unit)?,
    onOpenIntegrity: (() -> Unit)?,
    onOpenSpoof: (() -> Unit)?,
) {
    val attestation = uiState.attestation
    val diagnostics = uiState.diagnostics

    RoundedCardContainer(title = stringResource(R.string.home_group_diagnostics)) {
        val attestationBadge =
            when {
                uiState.isLoading && attestation == null -> stringResource(R.string.home_status_scanning)
                attestation == null -> stringResource(R.string.home_status_unknown)
                else -> attestationLevelLabel(attestation.securityLevel)
            }
        val attestationDescription = buildAttestationDescription(attestation, uiState.isLoading)
        val attestationLabel = stringResource(R.string.home_attestation_title)

        SettingsItem(
            title = attestationLabel,
            description = attestationDescription,
            valueText = attestationBadge,
            icon = Icons.Rounded.VerifiedUser,
            showChevron = false,
            onClick =
                if (onCopySpec != null && attestation != null) {
                    { onCopySpec(attestationLabel, "$attestationBadge — $attestationDescription") }
                } else {
                    null
                },
        )

        val bootLockedLabel =
            when (attestation?.bootloaderLocked) {
                true -> stringResource(R.string.home_bootloader_locked)
                false -> stringResource(R.string.home_bootloader_unlocked)
                null -> stringResource(R.string.home_status_unknown)
            }
        val verifiedBootLabel = verifiedBootStateLabel(attestation?.verifiedBootState ?: VerifiedBootState.UNKNOWN)
        val bootHash = attestation?.verifiedBootHashHex
        val truncatedHash =
            if (!bootHash.isNullOrBlank() && bootHash.length > 16) {
                "${bootHash.take(8)}…${bootHash.takeLast(8)}"
            } else {
                bootHash
            }
        val bootloaderDesc =
            if (!truncatedHash.isNullOrBlank()) {
                stringResource(R.string.home_bootloader_desc_with_hash, verifiedBootLabel, truncatedHash)
            } else {
                stringResource(R.string.home_bootloader_desc, verifiedBootLabel)
            }
        val bootloaderTitle = stringResource(R.string.home_bootloader_title)

        SettingsItem(
            title = bootloaderTitle,
            description = bootloaderDesc,
            valueText = bootLockedLabel,
            icon = if (attestation?.bootloaderLocked == true) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
            showChevron = false,
            onClick =
                onCopySpec?.let { callback ->
                    {
                        val copyValue =
                            if (!bootHash.isNullOrBlank()) {
                                "$bootLockedLabel ($verifiedBootLabel) • $bootHash"
                            } else {
                                "$bootLockedLabel ($verifiedBootLabel)"
                            }
                        callback(bootloaderTitle, copyValue)
                    }
                },
        )

        SettingsItem(
            title = stringResource(R.string.home_selinux_title),
            description = stringResource(R.string.home_selinux_desc),
            valueText = selinuxModeLabel(diagnostics?.selinuxMode ?: SelinuxMode.UNKNOWN),
            icon = Icons.Rounded.Security,
            showChevron = false,
        )

        val onText = stringResource(R.string.home_state_on)
        val offText = stringResource(R.string.home_state_off)
        SettingsItem(
            title = stringResource(R.string.home_dev_adb_title),
            description = stringResource(R.string.home_dev_adb_desc),
            valueText =
                stringResource(
                    R.string.home_dev_adb_value,
                    if (diagnostics?.developerOptionsEnabled == true) onText else offText,
                    if (diagnostics?.adbEnabled == true) onText else offText,
                ),
            icon = Icons.Rounded.DeveloperMode,
            showChevron = false,
        )

        val health = uiState.backendHealth
        val syncStatus = uiState.remoteSyncStatus
        val backendBadge =
            when {
                syncStatus.updateAvailable -> stringResource(R.string.home_backend_badge_update)
                health == null -> privilegeBadge
                !health.writable -> stringResource(R.string.home_backend_badge_root_needed)
                health.available -> stringResource(R.string.home_backend_badge_ready)
                else -> stringResource(R.string.home_backend_badge_missing)
            }
        val backendBaseDesc =
            if (health != null && health.writable) {
                stringResource(
                    R.string.home_backend_live_desc,
                    if (health.trickyStoreInstalled) onText else offText,
                    if (health.pifInstalled) onText else offText,
                    uiState.targetCount,
                )
            } else {
                health?.diagnosticsMessage ?: stringResource(R.string.home_backend_placeholder_desc)
            }
        val backendDesc =
            if (syncStatus.updateAvailable && !syncStatus.remoteDateVersion.isNullOrBlank()) {
                backendBaseDesc + stringResource(R.string.home_backend_update_suffix, syncStatus.remoteDateVersion.orEmpty())
            } else {
                backendBaseDesc
            }

        SettingsItem(
            title = stringResource(R.string.home_backend_title),
            description = backendDesc,
            valueText = backendBadge,
            icon = Icons.Rounded.Extension,
            showChevron = onOpenIntegrity != null,
            onClick = onOpenIntegrity,
        )

        val spoofHealth = uiState.spoofHealth
        val xposedBadge =
            when {
                uiState.isLoading && spoofHealth == null -> stringResource(R.string.home_status_scanning)
                spoofHealth?.hookActive == true -> stringResource(R.string.home_xposed_badge_active)
                else -> stringResource(R.string.home_xposed_badge_inactive)
            }
        val xposedStorageLabel =
            when (spoofHealth?.storageMode) {
                SpoofStorageMode.WORLD_READABLE -> stringResource(R.string.home_xposed_storage_world)
                SpoofStorageMode.SETTINGS_SECURE -> stringResource(R.string.home_xposed_storage_secure)
                else -> stringResource(R.string.home_xposed_storage_draft)
            }
        val xposedDesc =
            if (spoofHealth?.hookActive == true) {
                val fwLabel = spoofHealth.frameworkName ?: "LSPosed"
                stringResource(R.string.home_xposed_desc_active, fwLabel, xposedStorageLabel)
            } else {
                stringResource(R.string.home_xposed_desc_inactive, xposedStorageLabel)
            }

        SettingsItem(
            title = stringResource(R.string.home_xposed_title),
            description = xposedDesc,
            valueText = xposedBadge,
            icon = Icons.Rounded.Tune,
            showChevron = onOpenSpoof != null,
            onClick = onOpenSpoof,
        )
    }
}

@Composable
private fun QuickActionsCard(
    isLoading: Boolean,
    isRebooting: Boolean,
    isRootActive: Boolean,
    onRefresh: () -> Unit,
    onOpenTools: (() -> Unit)?,
    onRebootClick: () -> Unit,
) {
    RoundedCardContainer(title = stringResource(R.string.home_group_quick_actions)) {
        SettingsItem(
            title = stringResource(R.string.home_refresh_title),
            description = stringResource(R.string.home_refresh_desc),
            valueText = if (isLoading) stringResource(R.string.home_status_scanning) else null,
            icon = Icons.Rounded.Refresh,
            showChevron = false,
            onClick = onRefresh,
        )

        SettingsItem(
            title = stringResource(R.string.home_modules_title),
            description = stringResource(R.string.home_modules_desc),
            valueText = stringResource(R.string.home_open_tools_action),
            icon = Icons.Rounded.Build,
            onClick = onOpenTools,
        )

        SettingsItem(
            title = stringResource(R.string.home_reboot_title),
            description =
                if (isRootActive) {
                    stringResource(R.string.home_reboot_desc_root)
                } else {
                    stringResource(R.string.home_reboot_desc_non_root)
                },
            valueText =
                if (isRootActive) {
                    stringResource(R.string.home_reboot_ready)
                } else {
                    stringResource(R.string.home_reboot_root_required)
                },
            icon = Icons.Rounded.RestartAlt,
            enabled = !isRebooting,
            onClick = onRebootClick,
        )
    }
}

@Composable
private fun AvatarActionsDialog(
    onChooseNew: () -> Unit,
    onRemoveAvatar: () -> Unit,
    onDismiss: () -> Unit,
) {
    PrismDialog(
        title = stringResource(R.string.home_avatar_dialog_title),
        icon = Icons.Rounded.PhotoLibrary,
        confirmLabel = stringResource(R.string.home_avatar_choose_new),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = onChooseNew,
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.home_avatar_dialog_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = onRemoveAvatar,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.home_avatar_remove))
            }
        }
    }
}

@Composable
private fun RebootConfirmationDialog(
    onConfirmReboot: (RebootTarget) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTarget by rememberSaveable { mutableStateOf(RebootTarget.SYSTEM) }
    val rebootOptions =
        listOf(
            RebootTarget.SYSTEM to stringResource(R.string.home_reboot_target_system),
            RebootTarget.RECOVERY to stringResource(R.string.home_reboot_target_recovery),
            RebootTarget.BOOTLOADER to stringResource(R.string.home_reboot_target_bootloader),
        )

    PrismDialog(
        title = stringResource(R.string.home_reboot_dialog_title),
        icon = Icons.Rounded.RestartAlt,
        confirmLabel = stringResource(R.string.home_reboot_confirm),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        isDestructive = true,
        onConfirm = { onConfirmReboot(selectedTarget) },
        onDismissRequest = onDismiss,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.home_reboot_dialog_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            SegmentedPicker(
                items = rebootOptions,
                selectedItem = selectedTarget,
                onItemSelected = { selectedTarget = it },
            )
        }
    }
}

@Composable
private fun attestationLevelLabel(level: AttestationSecurityLevel): String =
    when (level) {
        AttestationSecurityLevel.STRONGBOX -> stringResource(R.string.home_attestation_strongbox)
        AttestationSecurityLevel.TRUSTED_ENVIRONMENT -> stringResource(R.string.home_attestation_tee)
        AttestationSecurityLevel.SOFTWARE -> stringResource(R.string.home_attestation_software)
        AttestationSecurityLevel.UNAVAILABLE -> stringResource(R.string.home_attestation_unavailable)
    }

@Composable
private fun buildAttestationDescription(
    report: AttestationReport?,
    isLoading: Boolean,
): String {
    val disclaimer = stringResource(R.string.home_attestation_local_note)
    if (report == null) {
        return if (isLoading) {
            "$disclaimer\n${stringResource(R.string.home_status_scanning)}"
        } else {
            disclaimer
        }
    }
    val error = report.error
    if (!error.isNullOrBlank()) {
        return "$disclaimer\n${stringResource(R.string.home_attestation_error_prefix, error)}"
    }
    val km = report.keymasterVersion?.toString() ?: stringResource(R.string.home_status_unknown)
    val patch = report.osPatchLevel ?: stringResource(R.string.home_status_unknown)
    val details = stringResource(R.string.home_attestation_details, km, patch, report.certificateChainSize)
    return "$disclaimer\n$details"
}

@Composable
private fun verifiedBootStateLabel(state: VerifiedBootState): String =
    when (state) {
        VerifiedBootState.VERIFIED -> stringResource(R.string.home_vboot_verified)
        VerifiedBootState.SELF_SIGNED -> stringResource(R.string.home_vboot_self_signed)
        VerifiedBootState.UNVERIFIED -> stringResource(R.string.home_vboot_unverified)
        VerifiedBootState.FAILED -> stringResource(R.string.home_vboot_failed)
        VerifiedBootState.UNKNOWN -> stringResource(R.string.home_status_unknown)
    }

@Composable
private fun selinuxModeLabel(mode: SelinuxMode): String =
    when (mode) {
        SelinuxMode.ENFORCING -> stringResource(R.string.home_selinux_enforcing)
        SelinuxMode.PERMISSIVE -> stringResource(R.string.home_selinux_permissive)
        SelinuxMode.DISABLED -> stringResource(R.string.home_selinux_disabled)
        SelinuxMode.UNKNOWN -> stringResource(R.string.home_status_unknown)
    }

private fun feedbackStringRes(feedback: HomeFeedback): Int =
    when (feedback) {
        HomeFeedback.AVATAR_SAVED -> R.string.home_avatar_saved
        HomeFeedback.AVATAR_SAVE_FAILED -> R.string.home_avatar_save_failed
        HomeFeedback.AVATAR_REMOVED -> R.string.home_avatar_removed
        HomeFeedback.REBOOT_TRIGGERED -> R.string.home_reboot_triggered
        HomeFeedback.REBOOT_REQUIRES_ROOT -> R.string.home_reboot_root_required
        HomeFeedback.REBOOT_FAILED -> R.string.home_reboot_failed
        HomeFeedback.DIAGNOSTICS_FAILED -> R.string.home_diagnostics_error
    }
