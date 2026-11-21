package com.prismkit.toolbox.feature.spoof

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prismkit.toolbox.model.AppSpoofProfile
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.AppToggleItem
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardLazyContainer
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

private enum class SpoofAppFilter {
    USER,
    SYSTEM,
    CONFIGURED,
}

private data class SpoofAppRow(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val isManualOnly: Boolean,
)

private val EditingTargetSaver: Saver<Pair<AppSpoofProfile, String>?, List<String>> =
    Saver(
        save = { pair ->
            if (pair == null) {
                emptyList()
            } else {
                listOf(Json.encodeToString(AppSpoofProfile.serializer(), pair.first), pair.second)
            }
        },
        restore = { saved ->
            if (saved.size != 2) {
                null
            } else {
                runCatching {
                    Json.decodeFromString(AppSpoofProfile.serializer(), saved[0]) to saved[1]
                }.getOrNull()
            }
        },
    )

@Composable
fun SpoofingAppScreen(
    viewModel: SpoofingAppViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val headerState = rememberPullTitleHeaderState(minHeight = 96.dp, maxHeight = 164.dp)
    val listState = rememberLazyListState()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SpoofAppFilter.USER) }
    var showManualDialog by rememberSaveable { mutableStateOf(false) }
    var editingTarget by rememberSaveable(stateSaver = EditingTargetSaver) {
        mutableStateOf<Pair<AppSpoofProfile, String>?>(null)
    }

    val iconCache = remember { LruCache<String, ImageBitmap>(128) }

    LaunchedEffect(Unit) {
        viewModel.loadInstalledAppsIfNeeded()
    }

    val summary = uiState.lastAutoImportSummary
    val feedbackMessage =
        when (uiState.feedback) {
            SpoofingFeedback.REFRESHED -> stringResource(R.string.spoof_feedback_refreshed)
            SpoofingFeedback.PROFILE_SAVED -> stringResource(R.string.spoof_feedback_profile_saved)
            SpoofingFeedback.PROFILE_REMOVED -> stringResource(R.string.spoof_feedback_profile_removed)
            SpoofingFeedback.PROFILE_TOGGLED -> stringResource(R.string.spoof_feedback_profile_toggled)
            SpoofingFeedback.AUTO_IMPORT_DONE ->
                stringResource(
                    R.string.spoof_feedback_auto_import_done,
                    summary?.matchedCount ?: 0,
                    summary?.totalRemoteCount ?: 0,
                )
            SpoofingFeedback.AUTO_IMPORT_NO_CACHE -> stringResource(R.string.spoof_feedback_auto_import_empty)
            SpoofingFeedback.ERROR -> stringResource(R.string.spoof_feedback_error, uiState.feedbackDetail.orEmpty())
            null -> null
        }

    LaunchedEffect(uiState.feedback, uiState.feedbackDetail, feedbackMessage) {
        val text = feedbackMessage ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedback()
    }

    val profileByPackage =
        remember(uiState.profiles) {
            uiState.profiles.associateBy { it.packageName }
        }

    val combinedRows =
        remember(uiState.installedApps, profileByPackage) {
            val installedMap = uiState.installedApps.associateBy { it.packageName }
            val installedRows =
                uiState.installedApps.map {
                    SpoofAppRow(
                        packageName = it.packageName,
                        label = it.label,
                        isSystemApp = it.isSystemApp,
                        isManualOnly = false,
                    )
                }
            val manualRows =
                profileByPackage.keys
                    .filter { it !in installedMap }
                    .sorted()
                    .map { pkg ->
                        SpoofAppRow(
                            packageName = pkg,
                            label = pkg,
                            isSystemApp = false,
                            isManualOnly = true,
                        )
                    }
            manualRows + installedRows
        }

    val filteredRows =
        remember(combinedRows, profileByPackage, filter, searchQuery) {
            val q = searchQuery.trim().lowercase(Locale.ROOT)
            combinedRows.filter { row ->
                val matchesFilter =
                    when (filter) {
                        SpoofAppFilter.USER -> !row.isSystemApp
                        SpoofAppFilter.SYSTEM -> row.isSystemApp
                        SpoofAppFilter.CONFIGURED -> row.packageName in profileByPackage
                    }
                val matchesSearch =
                    q.isEmpty() ||
                        row.label.lowercase(Locale.ROOT).contains(q) ||
                        row.packageName.lowercase(Locale.ROOT).contains(q)
                matchesFilter && matchesSearch
            }
        }

    val filterOptions =
        listOf(
            SpoofAppFilter.USER to stringResource(R.string.spoof_apps_filter_user),
            SpoofAppFilter.SYSTEM to stringResource(R.string.spoof_apps_filter_system),
            SpoofAppFilter.CONFIGURED to stringResource(R.string.spoof_apps_filter_configured),
        )

    val interactive = !uiState.isBusy
    val manualBadge = stringResource(R.string.spoof_apps_manual_badge)

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(top = contentPadding.calculateTopPadding()),
    ) {
        PullTitleHeader(
            title = stringResource(R.string.spoof_apps_title),
            caption = stringResource(R.string.spoof_apps_caption),
            state = headerState,
        )

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(stringResource(R.string.spoof_apps_search_hint)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.weight(1f),
            )

            FilledTonalIconButton(
                onClick = { showManualDialog = true },
                enabled = interactive,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.spoof_apps_add_manual_cd),
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedButton(
            onClick = viewModel::autoImportFromRemoteCache,
            enabled = interactive,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.CloudDownload,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text(
                text =
                    if (uiState.remoteAppPropsCount > 0) {
                        stringResource(R.string.spoof_apps_auto_import_cached, uiState.remoteAppPropsCount)
                    } else {
                        stringResource(R.string.spoof_apps_auto_import)
                    },
            )
        }

        Spacer(Modifier.height(10.dp))

        SegmentedPicker(
            items = filterOptions,
            selectedItem = filter,
            onItemSelected = { filter = it },
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        Spacer(Modifier.height(12.dp))

        RoundedCardLazyContainer(
            state = listState,
            title = stringResource(R.string.spoof_apps_group_packages, filteredRows.size),
            contentPadding = PaddingValues(bottom = 150.dp),
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp)
                    .nestedScroll(headerState.nestedScrollConnection),
        ) {
            if (filteredRows.isEmpty()) {
                item(key = "empty_spoof_apps") {
                    SettingsItem(
                        title = stringResource(R.string.spoof_apps_empty_title),
                        description = stringResource(R.string.spoof_apps_empty_desc),
                        icon = Icons.Rounded.Android,
                        showChevron = false,
                    )
                }
            } else {
                items(filteredRows, key = { it.packageName }) { row ->
                    val existing = profileByPackage[row.packageName]
                    SpoofAppListItem(
                        row = row,
                        existing = existing,
                        manualBadge = manualBadge,
                        interactive = interactive,
                        iconCache = iconCache,
                        onToggleEnabled = { checked ->
                            if (existing != null) {
                                viewModel.setProfileEnabled(row.packageName, checked)
                            } else if (checked) {
                                editingTarget = AppSpoofProfile(packageName = row.packageName, enabled = true) to row.label
                            }
                        },
                        onOpenEditor = {
                            val draft = existing ?: AppSpoofProfile(packageName = row.packageName, enabled = true)
                            editingTarget = draft to row.label
                        },
                        onRemove = { viewModel.removeProfile(row.packageName) },
                    )
                }
            }
        }
    }

    if (showManualDialog) {
        ManualPackageSpoofDialog(
            onConfirmPackage = { pkg ->
                showManualDialog = false
                val existing = profileByPackage[pkg]
                editingTarget = (existing ?: AppSpoofProfile(packageName = pkg, enabled = true)) to pkg
            },
            onDismiss = { showManualDialog = false },
        )
    }

    editingTarget?.let { (draft, label) ->
        val existsInConfig = draft.packageName in profileByPackage
        AppSpoofEditorDialog(
            initialProfile = draft,
            appLabel = label,
            isExistingProfile = existsInConfig,
            devicePresets = uiState.allDevicePresets,
            onSave = { updated ->
                editingTarget = null
                viewModel.saveProfile(updated)
            },
            onDelete =
                if (existsInConfig) {
                    {
                        editingTarget = null
                        viewModel.removeProfile(draft.packageName)
                    }
                } else {
                    null
                },
            onDismiss = { editingTarget = null },
        )
    }
}

@Composable
private fun SpoofAppListItem(
    row: SpoofAppRow,
    existing: AppSpoofProfile?,
    manualBadge: String,
    interactive: Boolean,
    iconCache: LruCache<String, ImageBitmap>,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenEditor: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val appIcon by
        produceState<ImageBitmap?>(
            initialValue = iconCache.get(row.packageName),
            key1 = row.packageName,
        ) {
            if (value == null && !row.isManualOnly) {
                val loaded =
                    withContext(Dispatchers.IO) {
                        loadSpoofAppIconBitmap(context, row.packageName)
                    }
                if (loaded != null) {
                    iconCache.put(row.packageName, loaded)
                    value = loaded
                }
            }
        }

    val propCount = existing?.props?.size ?: 0
    val description =
        when {
            existing != null && existing.presetName.isNotBlank() ->
                stringResource(
                    R.string.spoof_apps_row_desc_preset,
                    row.packageName,
                    existing.presetName,
                    propCount,
                )
            existing != null ->
                stringResource(
                    R.string.spoof_apps_row_desc_props,
                    row.packageName,
                    propCount,
                )
            row.isManualOnly -> "${row.packageName} • $manualBadge"
            else -> row.packageName
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.surfaceBright),
    ) {
        AppToggleItem(
            title = row.label,
            description = description,
            isChecked = existing?.enabled == true,
            onCheckedChange = onToggleEnabled,
            onLongClick = onOpenEditor,
            enabled = interactive,
            icon = appIcon,
            iconVector = if (appIcon == null) Icons.Rounded.Android else null,
            packageName = row.packageName,
            isSystemApp = row.isSystemApp,
        )

        AnimatedVisibility(visible = existing != null) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onRemove,
                    enabled = interactive,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    Text(stringResource(R.string.spoof_apps_action_remove))
                }
                FilledTonalButton(
                    onClick = onOpenEditor,
                    enabled = interactive,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(stringResource(R.string.spoof_apps_action_edit))
                }
            }
        }
    }
}

private fun loadSpoofAppIconBitmap(
    context: Context,
    packageName: String,
    targetSizePx: Int = 72,
): ImageBitmap? =
    runCatching {
        val drawable: Drawable = context.packageManager.getApplicationIcon(packageName)
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.width <= targetSizePx && bmp.height <= targetSizePx) {
                return@runCatching bmp.asImageBitmap()
            }
        }
        val width = drawable.intrinsicWidth.takeIf { it > 0 }?.coerceAtMost(targetSizePx) ?: targetSizePx
        val height = drawable.intrinsicHeight.takeIf { it > 0 }?.coerceAtMost(targetSizePx) ?: targetSizePx
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bitmap.asImageBitmap()
    }.getOrNull()
