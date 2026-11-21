package com.prismkit.toolbox.feature.payload

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Http
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.feature.payload.extractor.OutputLocation
import com.prismkit.toolbox.feature.payload.parser.ParsedOtaPayload
import com.prismkit.toolbox.feature.payload.parser.PartitionEntry
import com.prismkit.toolbox.feature.payload.service.PartitionDumpState
import com.prismkit.toolbox.feature.payload.service.PartitionDumpStatus
import com.prismkit.toolbox.feature.payload.service.PayloadShareHelper
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.cards.StatusBadge
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker
import com.prismkit.toolbox.ui.theme.EssentialsColorTokens
import com.prismkit.toolbox.ui.theme.ExpressiveRadius
import java.util.Locale

@Composable
fun PayloadDumperScreen(
    viewModel: PayloadDumperViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var showSettingsSheet by rememberSaveable { mutableStateOf(false) }
    var inspectedPartitionName by rememberSaveable { mutableStateOf<String?>(null) }
    var askedNotificationPermission by rememberSaveable { mutableStateOf(false) }
    var pendingBatchExtract by rememberSaveable { mutableStateOf(false) }
    var pendingSingleExtract by rememberSaveable { mutableStateOf<String?>(null) }

    val openPayloadPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                viewModel.selectLocalFile(uri)
            }
        }

    val openSaveFolderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                viewModel.setCustomSaveFolder(uri)
            }
        }

    val notificationPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            val single = pendingSingleExtract
            val batch = pendingBatchExtract
            pendingSingleExtract = null
            pendingBatchExtract = false
            when {
                single != null -> viewModel.startSingleExtraction(single)
                batch -> viewModel.startBatchExtraction()
            }
        }

    fun launchWithNotificationPermission(singlePartitionName: String? = null) {
        val needsPrompt =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !askedNotificationPermission &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        if (needsPrompt) {
            askedNotificationPermission = true
            pendingSingleExtract = singlePartitionName
            pendingBatchExtract = singlePartitionName == null
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (singlePartitionName != null) {
            viewModel.startSingleExtraction(singlePartitionName)
        } else {
            viewModel.startBatchExtraction()
        }
    }

    val feedbackMessage = resolvePayloadFeedbackMessage(uiState)
    LaunchedEffect(uiState.feedback, uiState.feedbackArg, uiState.feedbackCount, feedbackMessage) {
        val text = feedbackMessage ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedback()
    }

    val parsed = uiState.parsedPayload
    if (parsed == null) {
        PayloadUnparsedContent(
            uiState = uiState,
            modifier = modifier,
            contentPadding = contentPadding,
            onSelectMode = viewModel::setSourceMode,
            onPickLocalFile = {
                openPayloadPicker.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
            },
            onUpdateUrl = viewModel::updateRemoteUrl,
            onParse = viewModel::parsePayload,
            onOpenSettings = { showSettingsSheet = true },
        )
    } else {
        PayloadParsedContent(
            uiState = uiState,
            parsed = parsed,
            modifier = modifier,
            contentPadding = contentPadding,
            onSearchChange = viewModel::updateSearchQuery,
            onTogglePartition = viewModel::togglePartitionSelection,
            onSelectAllFiltered = viewModel::selectAllFiltered,
            onInspectPartition = { inspectedPartitionName = it },
            onExtractSelected = { launchWithNotificationPermission(null) },
            onCancelExtraction = viewModel::cancelExtraction,
            onClearSession = viewModel::clearSession,
            onOpenSettings = { showSettingsSheet = true },
            onShareLocation = { location -> shareExtractedLocation(context, location) },
        )
    }

    val inspectedEntry =
        inspectedPartitionName?.let { target ->
            parsed?.partitions?.firstOrNull { it.name == target }
        }
    if (inspectedEntry != null) {
        PartitionDetailsDialog(
            partition = inspectedEntry,
            dumpState = uiState.partitionStates[inspectedEntry.name],
            isBusy = uiState.isExtracting,
            onExtractOne = {
                inspectedPartitionName = null
                launchWithNotificationPermission(inspectedEntry.name)
            },
            onCopySha256 = { sha -> copyShaToClipboard(context, sha) },
            onShareImage = { location -> shareExtractedLocation(context, location) },
            onDismiss = { inspectedPartitionName = null },
        )
    }

    if (showSettingsSheet) {
        PayloadSettingsSheet(
            currentUserAgent = uiState.customUserAgent,
            currentFolderLabel = uiState.customSaveFolderLabel,
            onSaveUserAgent = viewModel::saveCustomUserAgent,
            onResetUserAgent = viewModel::resetUserAgent,
            onPickFolder = { openSaveFolderPicker.launch(null) },
            onResetFolder = viewModel::resetSaveFolder,
            onDismiss = { showSettingsSheet = false },
        )
    }
}

@Composable
private fun resolvePayloadFeedbackMessage(uiState: PayloadDumperUiState): String? =
    when (uiState.feedback) {
        PayloadFeedback.PICK_SOURCE_FIRST -> stringResource(R.string.payload_feedback_pick_source_first)
        PayloadFeedback.PARSE_SUCCESS -> stringResource(R.string.payload_feedback_parse_success, uiState.feedbackCount)
        PayloadFeedback.SESSION_CLEARED -> stringResource(R.string.payload_feedback_session_cleared)
        PayloadFeedback.CANNOT_CLEAR_WHILE_ACTIVE -> stringResource(R.string.payload_feedback_cannot_clear_active)
        PayloadFeedback.BUSY_EXTRACTING -> stringResource(R.string.payload_feedback_busy_extracting)
        PayloadFeedback.SELECT_PARTITION_FIRST -> stringResource(R.string.payload_feedback_select_partition_first)
        PayloadFeedback.DUMP_STARTED -> stringResource(R.string.payload_feedback_dump_started, uiState.feedbackCount)
        PayloadFeedback.DUMP_CANCELLED -> stringResource(R.string.payload_feedback_dump_cancelled)
        PayloadFeedback.SETTINGS_SAVED -> stringResource(R.string.payload_feedback_settings_saved)
        PayloadFeedback.ERROR -> stringResource(R.string.payload_feedback_error, uiState.feedbackArg.orEmpty())
        null -> null
    }

@Composable
private fun PayloadUnparsedContent(
    uiState: PayloadDumperUiState,
    modifier: Modifier,
    contentPadding: PaddingValues,
    onSelectMode: (PayloadSourceMode) -> Unit,
    onPickLocalFile: () -> Unit,
    onUpdateUrl: (String) -> Unit,
    onParse: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()
    val modeOptions =
        listOf(
            PayloadSourceMode.LOCAL to stringResource(R.string.payload_mode_local),
            PayloadSourceMode.URL to stringResource(R.string.payload_mode_url),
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
                title = stringResource(R.string.payload_title),
                caption = stringResource(R.string.payload_caption),
                state = headerState,
            )
        }

        item {
            SegmentedPicker(
                items = modeOptions,
                selectedItem = uiState.sourceMode,
                onItemSelected = onSelectMode,
                enabled = !uiState.isParsing,
            )
        }

        item {
            PayloadSourceCard(
                uiState = uiState,
                onPickLocalFile = onPickLocalFile,
                onUpdateUrl = onUpdateUrl,
                onParse = onParse,
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.payload_group_options)) {
                SettingsItem(
                    title = stringResource(R.string.payload_option_save_folder),
                    description =
                        uiState.customSaveFolderLabel
                            ?: stringResource(R.string.payload_option_save_folder_default),
                    icon = Icons.Rounded.FolderOpen,
                    enabled = !uiState.isParsing,
                    onClick = onOpenSettings,
                )
                SettingsItem(
                    title = stringResource(R.string.payload_option_user_agent),
                    description = uiState.customUserAgent,
                    icon = Icons.Rounded.Settings,
                    enabled = !uiState.isParsing,
                    onClick = onOpenSettings,
                )
            }
        }
    }
}

@Composable
private fun PayloadSourceCard(
    uiState: PayloadDumperUiState,
    onPickLocalFile: () -> Unit,
    onUpdateUrl: (String) -> Unit,
    onParse: () -> Unit,
) {
    RoundedCardContainer(title = stringResource(R.string.payload_group_source)) {
        if (uiState.sourceMode == PayloadSourceMode.LOCAL) {
            val desc =
                if (uiState.selectedLocalName != null) {
                    stringResource(
                        R.string.payload_pick_file_selected,
                        uiState.selectedLocalName,
                        formatByteSize(uiState.selectedLocalSizeBytes),
                    )
                } else {
                    stringResource(R.string.payload_pick_file_empty)
                }
            SettingsItem(
                title = stringResource(R.string.payload_pick_file_title),
                description = desc,
                icon = Icons.Rounded.FileOpen,
                enabled = !uiState.isParsing,
                onClick = onPickLocalFile,
            )
        } else {
            Card(
                shape = MaterialTheme.shapes.extraSmall,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = uiState.remoteUrl,
                    onValueChange = onUpdateUrl,
                    label = { Text(stringResource(R.string.payload_url_label)) },
                    placeholder = { Text(stringResource(R.string.payload_url_hint)) },
                    singleLine = true,
                    enabled = !uiState.isParsing,
                    leadingIcon = { Icon(imageVector = Icons.Rounded.Http, contentDescription = null) },
                    trailingIcon = {
                        if (uiState.remoteUrl.isNotEmpty()) {
                            IconButton(onClick = { onUpdateUrl("") }) {
                                Icon(imageVector = Icons.Rounded.Close, contentDescription = null)
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            }
        }

        Card(
            shape = MaterialTheme.shapes.extraSmall,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (uiState.isParsing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (!uiState.parseError.isNullOrBlank()) {
                    Text(
                        text = uiState.parseError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Button(
                    onClick = onParse,
                    enabled = !uiState.isParsing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Archive,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        text =
                            stringResource(
                                if (uiState.isParsing) R.string.payload_action_parsing else R.string.payload_action_parse,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun PayloadParsedContent(
    uiState: PayloadDumperUiState,
    parsed: ParsedOtaPayload,
    modifier: Modifier,
    contentPadding: PaddingValues,
    onSearchChange: (String) -> Unit,
    onTogglePartition: (String) -> Unit,
    onSelectAllFiltered: (List<String>) -> Unit,
    onInspectPartition: (String) -> Unit,
    onExtractSelected: () -> Unit,
    onCancelExtraction: () -> Unit,
    onClearSession: () -> Unit,
    onOpenSettings: () -> Unit,
    onShareLocation: (OutputLocation) -> Unit,
) {
    val headerState = rememberPullTitleHeaderState(minHeight = 72.dp, maxHeight = 124.dp)
    val listState = rememberLazyListState()

    val filteredPartitions =
        remember(parsed.partitions, uiState.searchQuery) {
            val q = uiState.searchQuery.trim().lowercase(Locale.ROOT)
            if (q.isEmpty()) parsed.partitions else parsed.partitions.filter { it.name.lowercase(Locale.ROOT).contains(q) }
        }

    val selectableFilteredNames =
        remember(filteredPartitions) {
            filteredPartitions.filter { it.safeNameValid && !it.hasUnsupportedOps }.map { it.name }
        }
    val allFilteredSelected =
        selectableFilteredNames.isNotEmpty() && selectableFilteredNames.all { it in uiState.selectedPartitions }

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
    ) {
        item(key = "header") {
            PullTitleHeader(
                title = stringResource(R.string.payload_title),
                caption = parsed.metadata.fileName,
                state = headerState,
            )
            Spacer(Modifier.height(8.dp))
        }

        item(key = "summary") {
            PayloadSummaryCard(
                uiState = uiState,
                parsed = parsed,
                onExtractSelected = onExtractSelected,
                onCancelExtraction = onCancelExtraction,
                onOpenSettings = onOpenSettings,
                onClearSession = onClearSession,
            )
            Spacer(Modifier.height(12.dp))
        }

        item(key = "search_bar") {
            PayloadSearchBar(
                searchQuery = uiState.searchQuery,
                allFilteredSelected = allFilteredSelected,
                controlsEnabled = !uiState.isExtracting && selectableFilteredNames.isNotEmpty(),
                onSearchChange = onSearchChange,
                onToggleSelectAll = { onSelectAllFiltered(selectableFilteredNames) },
            )
            Spacer(Modifier.height(12.dp))
        }

        item(key = "partitions_header") {
            Text(
                text = stringResource(R.string.payload_partitions_header, filteredPartitions.size),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        if (filteredPartitions.isEmpty()) {
            item(key = "empty_partitions") {
                RoundedCardContainer {
                    SettingsItem(
                        title = stringResource(R.string.payload_empty_filter_title),
                        description = stringResource(R.string.payload_empty_filter_desc),
                        icon = Icons.Rounded.Archive,
                        showChevron = false,
                    )
                }
            }
        } else {
            itemsIndexed(filteredPartitions, key = { _, entry -> entry.name }) { index, entry ->
                val shape = partitionCardShape(index = index, count = filteredPartitions.size)
                PartitionRowItem(
                    entry = entry,
                    checked = entry.name in uiState.selectedPartitions,
                    dumpState = uiState.partitionStates[entry.name],
                    selectionEnabled = !uiState.isExtracting && entry.safeNameValid && !entry.hasUnsupportedOps,
                    itemShape = shape,
                    onToggleSelection = { onTogglePartition(entry.name) },
                    onClickRow = { onInspectPartition(entry.name) },
                    onShareLocation = onShareLocation,
                )
                if (index < filteredPartitions.lastIndex) {
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

private fun partitionCardShape(
    index: Int,
    count: Int,
): Shape {
    val outer = ExpressiveRadius.Card
    val inner = ExpressiveRadius.Item
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
private fun PayloadSummaryCard(
    uiState: PayloadDumperUiState,
    parsed: ParsedOtaPayload,
    onExtractSelected: () -> Unit,
    onCancelExtraction: () -> Unit,
    onOpenSettings: () -> Unit,
    onClearSession: () -> Unit,
) {
    RoundedCardContainer(title = stringResource(R.string.payload_summary_title)) {
        Card(
            shape = MaterialTheme.shapes.extraSmall,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SummaryStat(
                    label = stringResource(R.string.payload_summary_file),
                    value = parsed.metadata.fileName,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SummaryStat(
                        label = stringResource(R.string.payload_summary_size),
                        value = formatByteSize(parsed.metadata.payloadSizeBytes),
                        modifier = Modifier.weight(1f),
                    )
                    SummaryStat(
                        label = stringResource(R.string.payload_summary_patch),
                        value =
                            parsed.metadata.securityPatchLevel
                                ?: stringResource(R.string.payload_summary_patch_unknown),
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text =
                        stringResource(
                            R.string.payload_summary_partitions,
                            parsed.metadata.partitionCount,
                            parsed.metadata.blockSize,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (parsed.metadata.isIncremental) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = EssentialsColorTokens.VibrantOrange,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text =
                                stringResource(
                                    R.string.payload_summary_incremental_warning,
                                    parsed.metadata.minorVersion,
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = EssentialsColorTokens.VibrantOrange,
                        )
                    }
                }

                if (uiState.isExtracting) {
                    val activeName = uiState.activePartitionName.orEmpty()
                    val pct = (uiState.activePartitionFraction * 100f).toInt().coerceIn(0, 100)
                    Text(
                        text =
                            stringResource(
                                R.string.payload_extracting_banner,
                                activeName,
                                uiState.activeIndex + 1,
                                uiState.totalToExtract.coerceAtLeast(1),
                                pct,
                            ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                    LinearProgressIndicator(
                        progress = { uiState.activePartitionFraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (uiState.isExtracting) {
                        FilledTonalButton(
                            onClick = onCancelExtraction,
                            colors =
                                ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cancel,
                                contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            Text(stringResource(R.string.payload_action_cancel_dump))
                        }
                    } else {
                        Button(
                            onClick = onExtractSelected,
                            enabled = uiState.selectedPartitions.isNotEmpty(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                            Text(
                                stringResource(
                                    R.string.payload_action_extract_selected,
                                    uiState.selectedPartitions.size,
                                ),
                            )
                        }
                    }

                    FilledTonalIconButton(
                        onClick = onOpenSettings,
                        enabled = !uiState.isExtracting,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.payload_settings_title),
                        )
                    }

                    FilledTonalIconButton(
                        onClick = onClearSession,
                        enabled = !uiState.isExtracting,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.payload_action_clear_session),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PayloadSearchBar(
    searchQuery: String,
    allFilteredSelected: Boolean,
    controlsEnabled: Boolean,
    onSearchChange: (String) -> Unit,
    onToggleSelectAll: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchChange,
            placeholder = {
                Text(
                    text = stringResource(R.string.payload_search_hint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = { Icon(imageVector = Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchChange("") }) {
                        Icon(imageVector = Icons.Rounded.Close, contentDescription = null)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.weight(1f),
        )

        TextButton(
            onClick = onToggleSelectAll,
            enabled = controlsEnabled,
        ) {
            Icon(
                imageVector = Icons.Rounded.ClearAll,
                contentDescription = null,
                modifier = Modifier.padding(end = 4.dp),
            )
            Text(
                text =
                    stringResource(
                        if (allFilteredSelected) {
                            R.string.payload_action_clear_selection
                        } else {
                            R.string.payload_action_select_all
                        },
                    ),
            )
        }
    }
}

@Composable
private fun SummaryStat(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PartitionRowItem(
    entry: PartitionEntry,
    checked: Boolean,
    dumpState: PartitionDumpState?,
    selectionEnabled: Boolean,
    itemShape: Shape,
    onToggleSelection: () -> Unit,
    onClickRow: () -> Unit,
    onShareLocation: (OutputLocation) -> Unit,
) {
    val compressionLabel = entry.compressionTypes.ifEmpty { listOf("NONE") }.joinToString("/")
    ListItem(
        leadingContent = {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggleSelection() },
                enabled = selectionEnabled,
            )
        },
        headlineContent = {
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text =
                        "${formatByteSize(entry.sizeBytes)} · " +
                            stringResource(R.string.payload_partition_ops, compressionLabel, entry.operationCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (!entry.safeNameValid) {
                    StatusBadge(
                        text = stringResource(R.string.payload_partition_unsafe_tag),
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (entry.hasUnsupportedOps) {
                    StatusBadge(
                        text = stringResource(R.string.payload_partition_unsupported_tag),
                        color = EssentialsColorTokens.VibrantOrange,
                    )
                }

                when (dumpState?.status) {
                    PartitionDumpStatus.QUEUED ->
                        StatusBadge(
                            text = stringResource(R.string.payload_badge_queued),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    PartitionDumpStatus.EXTRACTING ->
                        LinearProgressIndicator(
                            progress = { dumpState.progressFraction.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    PartitionDumpStatus.DONE ->
                        StatusBadge(
                            text =
                                stringResource(
                                    if (dumpState.verified) R.string.payload_badge_verified else R.string.payload_badge_done,
                                ),
                            color = EssentialsColorTokens.VibrantGreen,
                        )
                    PartitionDumpStatus.FAILED ->
                        StatusBadge(
                            text = dumpState.errorMessage ?: stringResource(R.string.payload_badge_failed),
                            color = MaterialTheme.colorScheme.error,
                        )
                    PartitionDumpStatus.CANCELLED ->
                        StatusBadge(
                            text = stringResource(R.string.payload_badge_cancelled),
                            color = EssentialsColorTokens.VibrantOrange,
                        )
                    PartitionDumpStatus.IDLE, null -> Unit
                }
            }
        },
        trailingContent = {
            val loc = dumpState?.outputLocation
            if (dumpState?.status == PartitionDumpStatus.DONE && loc != null) {
                IconButton(onClick = { onShareLocation(loc) }) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = stringResource(R.string.payload_action_share),
                    )
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceBright),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(itemShape)
                .clickable(onClick = onClickRow),
    )
}

internal fun formatByteSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

private fun copyShaToClipboard(
    context: Context,
    sha256: String,
) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("SHA-256", sha256))
    Toast.makeText(
        context,
        context.getString(R.string.payload_feedback_sha_copied),
        Toast.LENGTH_SHORT,
    ).show()
}

private fun shareExtractedLocation(
    context: Context,
    location: OutputLocation,
) {
    val started =
        PayloadShareHelper
            .buildShareChooserIntent(context, listOf(location), forNewTask = false)
            ?.let { intent -> runCatching { context.startActivity(intent) }.isSuccess } == true
    if (!started) {
        Toast.makeText(
            context,
            context.getString(R.string.payload_feedback_share_unavailable),
            Toast.LENGTH_SHORT,
        ).show()
    }
}
