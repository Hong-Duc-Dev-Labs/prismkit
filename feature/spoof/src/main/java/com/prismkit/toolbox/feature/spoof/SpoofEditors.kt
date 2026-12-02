package com.prismkit.toolbox.feature.spoof

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.core.ui.R as CoreUiR
import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.model.DevicePreset
import com.prismkit.toolbox.model.SpoofValidation
import com.prismkit.toolbox.ui.components.dialogs.PrismDialog
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker
import java.util.Locale

private enum class SpoofEditTab {
    KEY_VALUE,
    RAW_JSON,
}

private data class PropRowDraft(
    val id: Long,
    val key: String,
    val value: String,
)

private val COMMON_BUILD_KEYS =
    listOf(
        "MODEL",
        "MANUFACTURER",
        "BRAND",
        "DEVICE",
        "PRODUCT",
        "HARDWARE",
        "FINGERPRINT",
        "SECURITY_PATCH",
    )

@Composable
internal fun AppSpoofEditorDialog(
    initialProfile: AppSpoofProfile,
    appLabel: String,
    isExistingProfile: Boolean,
    devicePresets: List<DevicePreset>,
    onSave: (AppSpoofProfile) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val resources = LocalResources.current
    var activeTab by rememberSaveable { mutableStateOf(SpoofEditTab.KEY_VALUE) }
    var enabled by rememberSaveable { mutableStateOf(initialProfile.enabled) }
    var presetName by rememberSaveable { mutableStateOf(initialProfile.presetName) }
    var nextRowId by rememberSaveable(initialProfile.packageName) {
        mutableLongStateOf(maxOf(1L, initialProfile.props.size.toLong()) + 1L)
    }

    fun allocateRowId(): Long = nextRowId++

    fun buildDraftRows(props: Map<String, String>): List<PropRowDraft> =
        if (props.isEmpty()) {
            listOf(PropRowDraft(allocateRowId(), "MODEL", ""))
        } else {
            props.map { (k, v) -> PropRowDraft(allocateRowId(), k, v) }
        }

    val rows =
        rememberSaveable(
            initialProfile.packageName,
            saver =
                listSaver<SnapshotStateList<PropRowDraft>, String>(
                    save = { list -> list.flatMap { listOf(it.id.toString(), it.key, it.value) } },
                    restore = { flat ->
                        mutableStateListOf<PropRowDraft>().apply {
                            var idx = 0
                            while (idx + 2 < flat.size) {
                                val id = flat[idx].toLongOrNull() ?: (idx + 1L)
                                add(PropRowDraft(id, flat[idx + 1], flat[idx + 2]))
                                idx += 3
                            }
                        }
                    },
                ),
        ) {
            mutableStateListOf<PropRowDraft>().apply {
                if (initialProfile.props.isEmpty()) {
                    add(PropRowDraft(1L, "MODEL", ""))
                } else {
                    initialProfile.props.entries.forEachIndexed { idx, (k, v) ->
                        add(PropRowDraft(idx + 1L, k, v))
                    }
                }
            }
        }
    var rawJson by rememberSaveable {
        mutableStateOf(SpoofPropKeyValidator.formatPropsJson(initialProfile.props))
    }
    var errorMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var showPresetPicker by rememberSaveable { mutableStateOf(false) }

    fun collectRowMap(requireNonEmpty: Boolean): Result<Map<String, String>> =
        runCatching {
            val map = linkedMapOf<String, String>()
            for (row in rows) {
                if (row.key.isBlank() && row.value.isBlank()) continue
                if (row.key.isBlank()) {
                    throw IllegalArgumentException(resources.getString(R.string.spoof_editor_blank_key_error))
                }
                val validKey =
                    SpoofPropKeyValidator.validateKey(row.key).getOrElse {
                        throw IllegalArgumentException(
                            resources.getString(R.string.spoof_editor_invalid_key_error, row.key.trim()),
                        )
                    }
                if (validKey in map) {
                    throw IllegalArgumentException(
                        resources.getString(R.string.spoof_editor_duplicate_key_error, validKey),
                    )
                }
                if (!SpoofValidation.isValidPropValue(row.value)) {
                    throw IllegalArgumentException(
                        resources.getString(R.string.spoof_editor_invalid_value_error, validKey),
                    )
                }
                map[validKey] = row.value
            }
            if (requireNonEmpty && map.isEmpty()) {
                throw IllegalArgumentException(resources.getString(R.string.spoof_editor_empty_error))
            }
            map
        }

    fun replaceRowsFromMap(props: Map<String, String>) {
        rows.clear()
        rows.addAll(buildDraftRows(props))
        rawJson = SpoofPropKeyValidator.formatPropsJson(props)
    }

    PrismDialog(
        title = appLabel,
        icon = Icons.Rounded.Tune,
        confirmLabel = stringResource(R.string.spoof_action_save),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            errorMessage = null
            val propsResult =
                if (activeTab == SpoofEditTab.KEY_VALUE) {
                    collectRowMap(requireNonEmpty = true)
                } else {
                    SpoofPropKeyValidator.parsePropsJson(rawJson).mapCatching { parsed ->
                        require(parsed.isNotEmpty()) { resources.getString(R.string.spoof_editor_empty_error) }
                        parsed
                    }
                }
            propsResult.fold(
                onSuccess = { validProps ->
                    onSave(
                        initialProfile.copy(
                            enabled = enabled,
                            presetName = presetName.trim(),
                            props = validProps,
                        ),
                    )
                },
                onFailure = { err ->
                    errorMessage = err.message ?: resources.getString(R.string.spoof_editor_invalid_json_error)
                },
            )
        },
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = initialProfile.packageName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.spoof_editor_enabled_label),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { enabled = it },
                )
            }

            OutlinedTextField(
                value = presetName,
                onValueChange = { presetName = it },
                label = { Text(stringResource(R.string.spoof_editor_preset_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedButton(
                onClick = { showPresetPicker = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Devices,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(stringResource(R.string.spoof_editor_pick_preset))
            }

            SegmentedPicker(
                items =
                    listOf(
                        SpoofEditTab.KEY_VALUE to stringResource(R.string.spoof_editor_tab_kv),
                        SpoofEditTab.RAW_JSON to stringResource(R.string.spoof_editor_tab_json),
                    ),
                selectedItem = activeTab,
                onItemSelected = { next ->
                    if (next == activeTab) return@SegmentedPicker
                    if (next == SpoofEditTab.RAW_JSON) {
                        collectRowMap(requireNonEmpty = false).fold(
                            onSuccess = { validMap ->
                                rawJson = SpoofPropKeyValidator.formatPropsJson(validMap)
                                errorMessage = null
                                activeTab = next
                            },
                            onFailure = { err ->
                                errorMessage = err.message
                            },
                        )
                    } else {
                        SpoofPropKeyValidator.parsePropsJson(rawJson).fold(
                            onSuccess = { parsed ->
                                replaceRowsFromMap(parsed)
                                errorMessage = null
                                activeTab = next
                            },
                            onFailure = { err ->
                                errorMessage = err.message ?: resources.getString(R.string.spoof_editor_invalid_json_error)
                            },
                        )
                    }
                },
            )

            if (activeTab == SpoofEditTab.KEY_VALUE) {
                KeyValuePropEditor(
                    rows = rows,
                    allocateRowId = ::allocateRowId,
                )
            } else {
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = { rawJson = it },
                    label = { Text(stringResource(R.string.spoof_editor_json_label)) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (isExistingProfile && onDelete != null) {
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text(
                        text = stringResource(R.string.spoof_editor_remove_profile),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            DialogErrorText(errorMessage)
        }
    }

    if (showPresetPicker) {
        DevicePresetPickerDialog(
            presets = devicePresets,
            onSelectPreset = { preset ->
                showPresetPicker = false
                presetName = preset.displayName
                replaceRowsFromMap(preset.props)
                errorMessage = null
            },
            onDismiss = { showPresetPicker = false },
        )
    }
}

@Composable
internal fun DevicePresetPickerDialog(
    presets: List<DevicePreset>,
    onSelectPreset: (DevicePreset) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val filtered =
        remember(presets, query) {
            val q = query.trim().lowercase(Locale.ROOT)
            if (q.isEmpty()) {
                presets
            } else {
                presets.filter { preset ->
                    preset.displayName.lowercase(Locale.ROOT).contains(q) ||
                        preset.id.lowercase(Locale.ROOT).contains(q) ||
                        preset.props.values.any { it.lowercase(Locale.ROOT).contains(q) }
                }
            }
        }

    PrismDialog(
        title = stringResource(R.string.spoof_preset_picker_title),
        icon = Icons.Rounded.Devices,
        confirmLabel = stringResource(CoreUiR.string.action_close),
        dismissLabel = null,
        onConfirm = onDismiss,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.spoof_preset_search_hint)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                    )
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 300.dp)
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (filtered.isEmpty()) {
                    Text(
                        text = stringResource(R.string.spoof_preset_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    filtered.forEachIndexed { idx, preset ->
                        val summary =
                            listOfNotNull(
                                preset.props["MANUFACTURER"],
                                preset.props["MODEL"],
                                preset.props["DEVICE"],
                            ).joinToString(" • ").ifBlank {
                                stringResource(R.string.spoof_prop_count_badge, preset.props.size)
                            }
                        Column(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onSelectPreset(preset) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = preset.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (idx < filtered.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ManualPackageSpoofDialog(
    onConfirmPackage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var packageName by rememberSaveable { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val invalidPkgMessage = stringResource(R.string.spoof_manual_pkg_invalid)

    PrismDialog(
        title = stringResource(R.string.spoof_manual_pkg_title),
        icon = Icons.Rounded.AddCircleOutline,
        confirmLabel = stringResource(R.string.spoof_manual_pkg_continue),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            val trimmed = packageName.trim()
            if (!SpoofValidation.isValidPackageName(trimmed)) {
                errorMessage = invalidPkgMessage
            } else {
                onConfirmPackage(trimmed)
            }
        },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.spoof_manual_pkg_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = packageName,
                onValueChange = {
                    packageName = it
                    errorMessage = null
                },
                label = { Text(stringResource(R.string.spoof_manual_pkg_hint)) },
                singleLine = true,
                isError = errorMessage != null,
                modifier = Modifier.fillMaxWidth(),
            )
            DialogErrorText(errorMessage)
        }
    }
}

@Composable
private fun KeyValuePropEditor(
    rows: MutableList<PropRowDraft>,
    allocateRowId: () -> Long,
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        COMMON_BUILD_KEYS.forEach { suggestion ->
            SuggestionChip(
                onClick = {
                    if (rows.none { it.key.trim() == suggestion }) {
                        val blankIdx = rows.indexOfFirst { it.key.isBlank() && it.value.isBlank() }
                        if (blankIdx >= 0) {
                            rows[blankIdx] = rows[blankIdx].copy(key = suggestion, value = "")
                        } else {
                            rows.add(PropRowDraft(allocateRowId(), suggestion, ""))
                        }
                    }
                },
                label = { Text(suggestion, style = MaterialTheme.typography.labelSmall) },
            )
        }
    }

    rows.forEachIndexed { index, row ->
        key(row.id) {
            val trimmedKey = row.key.trim()
            val keyInvalid = trimmedKey.isNotEmpty() && !SpoofValidation.isValidBuildPropKey(trimmedKey)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = row.key,
                    onValueChange = { updated ->
                        rows[index] = row.copy(key = updated.uppercase(Locale.ROOT))
                    },
                    label = { Text(stringResource(R.string.spoof_editor_key_hint)) },
                    isError = keyInvalid,
                    singleLine = true,
                    modifier = Modifier.weight(0.44f),
                )
                OutlinedTextField(
                    value = row.value,
                    onValueChange = { updated ->
                        rows[index] = row.copy(value = updated)
                    },
                    label = { Text(stringResource(R.string.spoof_editor_value_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(0.56f),
                )
                IconButton(
                    onClick = {
                        if (rows.size > 1) {
                            rows.removeAt(index)
                        } else {
                            rows[0] = rows[0].copy(key = "", value = "")
                        }
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.spoof_editor_delete_row_cd),
                    )
                }
            }
        }
    }

    OutlinedButton(
        onClick = { rows.add(PropRowDraft(allocateRowId(), "", "")) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            imageVector = Icons.Rounded.Add,
            contentDescription = null,
            modifier = Modifier.padding(end = 6.dp),
        )
        Text(stringResource(R.string.spoof_editor_add_row))
    }
}

@Composable
private fun DialogErrorText(message: String?) {
    if (!message.isNullOrBlank()) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
internal fun LSPosedSetupDialog(
    onDismiss: () -> Unit,
) {
    PrismDialog(
        title = stringResource(R.string.spoof_lsposed_guide_dialog_title),
        icon = Icons.Rounded.Info,
        confirmLabel = stringResource(CoreUiR.string.action_close),
        dismissLabel = null,
        onConfirm = onDismiss,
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
            Text(
                text = stringResource(R.string.spoof_lsposed_guide_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.spoof_lsposed_guide_step_1),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.spoof_lsposed_guide_step_2),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.spoof_lsposed_guide_step_3),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(R.string.spoof_lsposed_guide_step_4),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
internal fun FeatureInfoDialog(
    title: String,
    body: String,
    scopeHint: String,
    onDismiss: () -> Unit,
) {
    PrismDialog(
        title = title,
        icon = Icons.Rounded.Info,
        confirmLabel = stringResource(CoreUiR.string.action_close),
        dismissLabel = null,
        onConfirm = onDismiss,
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = scopeHint,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
internal fun ResetSpoofDefaultsDialog(
    configuredProfilesCount: Int,
    onConfirmReset: (clearPerAppProfiles: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var clearPerApp by rememberSaveable { mutableStateOf(false) }

    PrismDialog(
        title = stringResource(R.string.spoof_reset_dialog_title),
        icon = Icons.Rounded.RestartAlt,
        confirmLabel = stringResource(R.string.spoof_reset_confirm),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        isDestructive = true,
        onConfirm = { onConfirmReset(clearPerApp) },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.spoof_reset_dialog_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (configuredProfilesCount > 0) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable { clearPerApp = !clearPerApp },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = clearPerApp,
                        onCheckedChange = { clearPerApp = it },
                    )
                    Text(
                        text = stringResource(R.string.spoof_reset_include_profiles, configuredProfilesCount),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SetpropDialog(
    onApply: (key: String, value: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var key by rememberSaveable { mutableStateOf("") }
    var value by rememberSaveable { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val invalidKeyErr = stringResource(R.string.spoof_setprop_invalid_key)
    val invalidValueErr = stringResource(R.string.spoof_setprop_invalid_value)

    PrismDialog(
        title = stringResource(R.string.spoof_setprop_dialog_title),
        icon = Icons.Rounded.Terminal,
        confirmLabel = stringResource(R.string.spoof_setprop_apply),
        dismissLabel = stringResource(CoreUiR.string.action_cancel),
        onConfirm = {
            val trimmedKey = key.trim()
            when {
                !SpoofValidation.isValidSystemPropKey(trimmedKey) -> errorMessage = invalidKeyErr
                !SpoofValidation.isValidSystemPropValue(value) -> errorMessage = invalidValueErr
                else -> onApply(trimmedKey, value)
            }
        },
        onDismissRequest = onDismiss,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.spoof_setprop_dialog_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = key,
                onValueChange = {
                    key = it
                    errorMessage = null
                },
                label = { Text(stringResource(R.string.spoof_setprop_key_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = value,
                onValueChange = {
                    value = it
                    errorMessage = null
                },
                label = { Text(stringResource(R.string.spoof_setprop_value_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(2.dp))
            DialogErrorText(errorMessage)
        }
    }
}
