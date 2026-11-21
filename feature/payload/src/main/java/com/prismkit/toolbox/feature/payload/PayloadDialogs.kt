package com.prismkit.toolbox.feature.payload

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.feature.payload.extractor.OutputLocation
import com.prismkit.toolbox.feature.payload.parser.PartitionEntry
import com.prismkit.toolbox.feature.payload.service.PartitionDumpState
import com.prismkit.toolbox.feature.payload.service.PartitionDumpStatus
import com.prismkit.toolbox.ui.components.dialogs.PrismDialog
import com.prismkit.toolbox.ui.core.cards.StatusBadge
import com.prismkit.toolbox.ui.theme.EssentialsColorTokens

@Composable
internal fun PartitionDetailsDialog(
    partition: PartitionEntry,
    dumpState: PartitionDumpState?,
    isBusy: Boolean,
    onExtractOne: () -> Unit,
    onCopySha256: (String) -> Unit,
    onShareImage: (OutputLocation) -> Unit,
    onDismiss: () -> Unit,
) {
    val canExtract = !isBusy && partition.safeNameValid && !partition.hasUnsupportedOps
    val hashToCopy = dumpState?.sha256Hex ?: partition.expectedSha256Hex

    PrismDialog(
        title = partition.name,
        icon = Icons.Rounded.Memory,
        onDismissRequest = onDismiss,
        onConfirm = if (canExtract) onExtractOne else onDismiss,
        confirmLabel =
            stringResource(
                if (canExtract) R.string.payload_action_extract_one else R.string.payload_action_close,
            ),
        dismissLabel = if (canExtract) stringResource(R.string.payload_action_close) else null,
        content = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (dumpState?.status == PartitionDumpStatus.DONE) {
                    StatusBadge(
                        text =
                            stringResource(
                                if (dumpState.verified) {
                                    R.string.payload_badge_verified
                                } else {
                                    R.string.payload_badge_done
                                },
                            ),
                        color = EssentialsColorTokens.VibrantGreen,
                    )
                }

                DetailLine(
                    label = stringResource(R.string.payload_detail_size),
                    value = "${formatByteSize(partition.sizeBytes)} (${partition.sizeBytes} B)",
                )
                DetailLine(
                    label = stringResource(R.string.payload_detail_ops),
                    value = partition.operationCount.toString(),
                )
                DetailLine(
                    label = stringResource(R.string.payload_detail_compression),
                    value = partition.compressionTypes.ifEmpty { listOf("NONE") }.joinToString(", "),
                )
                DetailLine(
                    label = stringResource(R.string.payload_detail_expected_sha),
                    value = partition.expectedSha256Hex ?: stringResource(R.string.payload_detail_unavailable),
                    monospace = partition.expectedSha256Hex != null,
                )

                if (dumpState?.sha256Hex != null) {
                    DetailLine(
                        label = stringResource(R.string.payload_detail_actual_sha),
                        value = dumpState.sha256Hex,
                        monospace = true,
                    )
                }
                if (dumpState?.outputLocation != null) {
                    DetailLine(
                        label = stringResource(R.string.payload_detail_output),
                        value = dumpState.outputLocation.displayPath,
                    )
                }
                if (!dumpState?.errorMessage.isNullOrBlank()) {
                    Text(
                        text = dumpState.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                if (hashToCopy != null || dumpState?.outputLocation != null) {
                    PartitionActionRow(
                        hashToCopy = hashToCopy,
                        outputLocation = dumpState?.outputLocation,
                        onCopySha256 = onCopySha256,
                        onShareImage = onShareImage,
                    )
                }
            }
        },
    )
}

@Composable
private fun PartitionActionRow(
    hashToCopy: String?,
    outputLocation: OutputLocation?,
    onCopySha256: (String) -> Unit,
    onShareImage: (OutputLocation) -> Unit,
) {
    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (hashToCopy != null) {
            OutlinedButton(
                onClick = { onCopySha256(hashToCopy) },
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Text(stringResource(R.string.payload_action_copy_sha))
            }
        }
        if (outputLocation != null) {
            FilledTonalButton(
                onClick = { onShareImage(outputLocation) },
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 6.dp),
                )
                Text(stringResource(R.string.payload_action_share))
            }
        }
    }
}

@Composable
private fun DetailLine(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = value,
            style =
                if (monospace) {
                    MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                } else {
                    MaterialTheme.typography.bodyMedium
                },
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
internal fun PayloadSettingsSheet(
    currentUserAgent: String,
    currentFolderLabel: String?,
    onSaveUserAgent: (String) -> Unit,
    onResetUserAgent: () -> Unit,
    onPickFolder: () -> Unit,
    onResetFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var userAgentDraft by rememberSaveable(currentUserAgent) { mutableStateOf(currentUserAgent) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.payload_settings_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )

            OutlinedTextField(
                value = userAgentDraft,
                onValueChange = { userAgentDraft = it },
                label = { Text(stringResource(R.string.payload_settings_ua_label)) },
                placeholder = { Text(stringResource(R.string.payload_settings_ua_placeholder)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = {
                        onResetUserAgent()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    Text(stringResource(R.string.payload_settings_ua_reset))
                }
                Button(
                    onClick = {
                        onSaveUserAgent(userAgentDraft)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.payload_action_save))
                }
            }

            HorizontalDivider()

            Text(
                text = stringResource(R.string.payload_settings_folder_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = currentFolderLabel ?: stringResource(R.string.payload_option_save_folder_default),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(
                    onClick = onPickFolder,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(stringResource(R.string.payload_settings_folder_pick))
                }
                if (currentFolderLabel != null) {
                    OutlinedButton(
                        onClick = {
                            onResetFolder()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.payload_settings_folder_reset))
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}
