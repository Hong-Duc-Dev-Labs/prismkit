package com.prismkit.toolbox.feature.integrity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.backend.KeyboxXmlValidator
import com.prismkit.toolbox.backend.PifProfileCodec
import com.prismkit.toolbox.backend.SecurityPatchValidator
import com.prismkit.toolbox.backend.TargetListCodec
import com.prismkit.toolbox.core.ui.R as CoreUiR
import com.prismkit.toolbox.model.KeyboxSummary
import com.prismkit.toolbox.model.PifProfile
import com.prismkit.toolbox.model.SecurityPatchConfig
import com.prismkit.toolbox.model.SecurityPatchSource
import com.prismkit.toolbox.model.TargetMode
import com.prismkit.toolbox.ui.components.dialogs.PrismDialog
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker

private enum class PifEditMode {
    FIELDS,
    JSON,
}

@Composable
internal fun PifEditorDialog(
    initialProfile: PifProfile?,
    onSaveProfile: (PifProfile) -> Unit,
    onSaveRawJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val baseProfile = initialProfile ?: PifProfile()
    var mode by rememberSaveable { mutableStateOf(PifEditMode.FIELDS) }
    var manufacturer by rememberSaveable { mutableStateOf(baseProfile.manufacturer) }
    var model by rememberSaveable { mutableStateOf(baseProfile.model) }
    var product by rememberSaveable { mutableStateOf(baseProfile.product) }
    var device by rememberSaveable { mutableStateOf(baseProfile.device) }
    var fingerprint by rememberSaveable { mutableStateOf(baseProfile.fingerprint) }
    var securityPatch by rememberSaveable { mutableStateOf(baseProfile.securityPatch) }
    var initialSdk by rememberSaveable { mutableStateOf(baseProfile.deviceInitialSdkInt) }
    var extraProps by remember { mutableStateOf(baseProfile.extraProps) }
    var rawJson by rememberSaveable { mutableStateOf(PifProfileCodec.formatJson(baseProfile)) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun currentDraftProfile(): PifProfile =
        baseProfile.copy(
            manufacturer = manufacturer,
            model = model,
            product = product,
            device = device,
            fingerprint = fingerprint,
            securityPatch = securityPatch,
            deviceInitialSdkInt = initialSdk,
            extraProps = extraProps,
        )

    PrismDialog(
        title = stringResource(R.string.integrity_pif_editor_title),
        icon = Icons.Rounded.PhoneAndroid,
        confirmLabel = stringResource(R.string.action_save),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            errorMessage = null
            if (mode == PifEditMode.FIELDS) {
                val validated = PifProfileCodec.validate(currentDraftProfile())
                validated.fold(
                    onSuccess = onSaveProfile,
                    onFailure = { errorMessage = it.message },
                )
            } else {
                val parsed = PifProfileCodec.parseJson(rawJson)
                parsed.fold(
                    onSuccess = { profile ->
                        PifProfileCodec.validate(profile).fold(
                            onSuccess = { onSaveRawJson(rawJson) },
                            onFailure = { errorMessage = it.message },
                        )
                    },
                    onFailure = { errorMessage = it.message },
                )
            }
        },
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SegmentedPicker(
                items =
                    listOf(
                        PifEditMode.FIELDS to stringResource(R.string.integrity_pif_mode_fields),
                        PifEditMode.JSON to stringResource(R.string.integrity_pif_mode_json),
                    ),
                selectedItem = mode,
                onItemSelected = { nextMode ->
                    if (nextMode == PifEditMode.JSON) {
                        errorMessage = null
                        rawJson = PifProfileCodec.formatJson(currentDraftProfile())
                        mode = nextMode
                    } else {
                        PifProfileCodec.parseJson(rawJson).fold(
                            onSuccess = { parsed ->
                                errorMessage = null
                                manufacturer = parsed.manufacturer
                                model = parsed.model
                                product = parsed.product
                                device = parsed.device
                                fingerprint = parsed.fingerprint
                                securityPatch = parsed.securityPatch
                                initialSdk = parsed.deviceInitialSdkInt
                                extraProps = parsed.extraProps
                                mode = nextMode
                            },
                            onFailure = { err ->
                                errorMessage = err.message
                            },
                        )
                    }
                },
            )

            if (mode == PifEditMode.FIELDS) {
                OutlinedTextField(
                    value = manufacturer,
                    onValueChange = { manufacturer = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_manufacturer)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_model)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = product,
                    onValueChange = { product = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_product)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = device,
                    onValueChange = { device = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_device)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = fingerprint,
                    onValueChange = { fingerprint = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_fingerprint)) },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = securityPatch,
                    onValueChange = { securityPatch = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_security_patch)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = initialSdk,
                    onValueChange = { initialSdk = it },
                    label = { Text(stringResource(R.string.integrity_pif_field_sdk_int)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = { rawJson = it },
                    label = { Text(stringResource(R.string.integrity_pif_json_label)) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    minLines = 8,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            DialogErrorText(errorMessage)
        }
    }
}

@Composable
internal fun KeyboxEditorDialog(
    initialXml: String,
    summary: KeyboxSummary,
    onImportFile: () -> Unit,
    onSaveXml: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var rawXml by remember { mutableStateOf(initialXml) }
    var revealKeys by rememberSaveable { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val displayedText =
        remember(rawXml, revealKeys) {
            if (revealKeys) rawXml else KeyboxXmlValidator.redactForDisplay(rawXml)
        }

    val revealRequiredMessage = stringResource(R.string.integrity_keybox_reveal_required_error)

    PrismDialog(
        title = stringResource(R.string.integrity_keybox_title),
        icon = Icons.Rounded.Key,
        confirmLabel = stringResource(R.string.action_save),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            if (!revealKeys) {
                errorMessage = revealRequiredMessage
                return@PrismDialog
            }
            val result = KeyboxXmlValidator.validate(rawXml)
            if (!result.valid) {
                errorMessage = result.parseError ?: "Invalid Keybox XML"
            } else {
                errorMessage = null
                onSaveXml(rawXml)
            }
        },
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (summary.present && summary.valid) {
                Text(
                    text =
                        stringResource(
                            R.string.integrity_keybox_valid_summary,
                            summary.deviceId,
                            summary.keyCount,
                            summary.algorithms.joinToString("/"),
                            summary.certCount,
                        ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.integrity_keybox_reveal_label),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = revealKeys,
                    onCheckedChange = { revealKeys = it },
                )
            }

            OutlinedButton(
                onClick = onImportFile,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.integrity_keybox_import_file))
            }

            if (!revealKeys) {
                Text(
                    text = stringResource(R.string.integrity_keybox_masked_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedTextField(
                value = displayedText,
                onValueChange = {
                    if (revealKeys) {
                        rawXml = it
                        errorMessage = null
                    }
                },
                readOnly = !revealKeys,
                label = { Text(stringResource(R.string.integrity_keybox_xml_label)) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 6,
                maxLines = 12,
                modifier = Modifier.fillMaxWidth(),
            )

            DialogErrorText(errorMessage)
        }
    }
}

@Composable
internal fun SecurityPatchDialog(
    initialConfig: SecurityPatchConfig,
    pifSecurityPatch: String?,
    onApplyToday: () -> Unit,
    onApplyFromPif: () -> Unit,
    onSave: (SecurityPatchConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    var all by rememberSaveable { mutableStateOf(initialConfig.all) }
    var system by rememberSaveable { mutableStateOf(initialConfig.system) }
    var boot by rememberSaveable { mutableStateOf(initialConfig.boot) }
    var vendor by rememberSaveable { mutableStateOf(initialConfig.vendor) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    PrismDialog(
        title = stringResource(R.string.integrity_patch_dialog_title),
        icon = Icons.Rounded.CalendarMonth,
        confirmLabel = stringResource(R.string.action_save),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            val candidate =
                SecurityPatchConfig(
                    all = all,
                    system = system,
                    boot = boot,
                    vendor = vendor,
                    source = SecurityPatchSource.MANUAL,
                )
            SecurityPatchValidator.validateConfig(candidate).fold(
                onSuccess = { validated ->
                    errorMessage = null
                    onSave(validated)
                },
                onFailure = { errorMessage = it.message },
            )
        },
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onApplyToday,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.integrity_patch_action_today))
                }
                OutlinedButton(
                    onClick = onApplyFromPif,
                    enabled = !pifSecurityPatch.isNullOrBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.integrity_patch_action_from_pif))
                }
            }

            OutlinedTextField(
                value = all,
                onValueChange = { all = it; errorMessage = null },
                label = { Text(stringResource(R.string.integrity_patch_field_all)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = system,
                onValueChange = { system = it; errorMessage = null },
                label = { Text(stringResource(R.string.integrity_patch_field_system)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = boot,
                onValueChange = { boot = it; errorMessage = null },
                label = { Text(stringResource(R.string.integrity_patch_field_boot)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vendor,
                onValueChange = { vendor = it; errorMessage = null },
                label = { Text(stringResource(R.string.integrity_patch_field_vendor)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedButton(
                onClick = {
                    all = ""
                    system = ""
                    boot = ""
                    vendor = ""
                    errorMessage = null
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.integrity_patch_action_clear))
            }

            DialogErrorText(errorMessage)
        }
    }
}

@Composable
internal fun ExportBundleDialog(
    hasKeybox: Boolean,
    onExport: (includeKeybox: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var includeKeybox by rememberSaveable { mutableStateOf(false) }

    PrismDialog(
        title = stringResource(R.string.integrity_export_dialog_title),
        icon = Icons.Rounded.Backup,
        confirmLabel = stringResource(R.string.integrity_export_confirm),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = { onExport(includeKeybox) },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.integrity_export_dialog_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = includeKeybox,
                    onCheckedChange = { includeKeybox = it },
                    enabled = hasKeybox,
                )
                Text(
                    text = stringResource(R.string.integrity_export_include_keybox),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
internal fun RemoteSyncUrlDialog(
    initialUrl: String,
    onSaveUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by rememberSaveable { mutableStateOf(initialUrl) }

    PrismDialog(
        title = stringResource(R.string.integrity_sync_url_dialog_title),
        icon = Icons.Rounded.CloudSync,
        confirmLabel = stringResource(R.string.action_save),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = { onSaveUrl(url.trim()) },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text(stringResource(R.string.integrity_sync_url_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (url.isNotEmpty()) {
                OutlinedButton(
                    onClick = { url = "" },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.integrity_sync_clear))
                }
            }
        }
    }
}

@Composable
internal fun ManualTargetDialog(
    onAddTarget: (packageName: String, mode: TargetMode) -> Unit,
    onDismiss: () -> Unit,
) {
    var packageName by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(TargetMode.AUTO) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val modeItems =
        listOf(
            TargetMode.AUTO to stringResource(R.string.targets_mode_auto),
            TargetMode.LEAF to stringResource(R.string.targets_mode_leaf),
            TargetMode.GENERATE to stringResource(R.string.targets_mode_gen),
        )

    val invalidPackageMsg = stringResource(R.string.targets_add_invalid_package)

    PrismDialog(
        title = stringResource(R.string.targets_add_dialog_title),
        icon = Icons.Rounded.AddCircleOutline,
        confirmLabel = stringResource(R.string.action_save),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            val trimmed = packageName.trim()
            if (!TargetListCodec.isValidPackageName(trimmed)) {
                errorMessage = invalidPackageMsg
            } else {
                onAddTarget(trimmed, mode)
            }
        },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = packageName,
                onValueChange = { packageName = it; errorMessage = null },
                label = { Text(stringResource(R.string.targets_add_package_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(2.dp))
            SegmentedPicker(
                items = modeItems,
                selectedItem = mode,
                onItemSelected = { mode = it },
            )
            DialogErrorText(errorMessage)
        }
    }
}

@Composable
internal fun RestoreBackupDialog(
    onConfirmRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    PrismDialog(
        title = stringResource(R.string.integrity_restore_dialog_title),
        text = stringResource(R.string.integrity_restore_dialog_desc),
        icon = Icons.Rounded.Restore,
        confirmLabel = stringResource(R.string.integrity_restore_confirm),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        isDestructive = true,
        onConfirm = onConfirmRestore,
        onDismissRequest = onDismiss,
    )
}

@Composable
private fun DialogErrorText(message: String?) {
    if (message != null) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
