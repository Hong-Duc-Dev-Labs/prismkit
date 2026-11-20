package com.prismkit.toolbox.feature.integrity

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
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import com.prismkit.toolbox.model.TargetMode
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.AppToggleItem
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardLazyContainer
import com.prismkit.toolbox.ui.core.pickers.SegmentedPicker
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class TargetFilter {
    ALL,
    USER,
    SYSTEM,
    SELECTED,
}

private data class TargetListRow(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val isManualOnly: Boolean,
)

@Composable
fun TargetListScreen(
    viewModel: IntegrityFixViewModel,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val headerState = rememberPullTitleHeaderState(minHeight = 96.dp, maxHeight = 164.dp)
    val listState = rememberLazyListState()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(TargetFilter.ALL) }
    var showManualDialog by rememberSaveable { mutableStateOf(false) }

    val iconCache = remember { LruCache<String, ImageBitmap>(128) }

    LaunchedEffect(Unit) {
        viewModel.loadInstalledAppsIfNeeded()
    }

    val feedbackMessage =
        when (uiState.feedback) {
            IntegrityFeedback.TARGETS_SAVED -> stringResource(R.string.integrity_feedback_targets_saved)
            IntegrityFeedback.ERROR ->
                stringResource(R.string.integrity_feedback_error, uiState.feedbackDetail.orEmpty())
            else -> null
        }
    LaunchedEffect(uiState.feedback, uiState.feedbackDetail, feedbackMessage) {
        val text = feedbackMessage ?: return@LaunchedEffect
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        viewModel.consumeFeedback()
    }

    val targetModeMap =
        remember(uiState.targets) {
            uiState.targets.associate { it.packageName to it.mode }
        }

    val combinedRows =
        remember(uiState.installedApps, targetModeMap) {
            val installedMap = uiState.installedApps.associateBy { it.packageName }
            val installedRows =
                uiState.installedApps.map {
                    TargetListRow(
                        packageName = it.packageName,
                        label = it.label,
                        isSystemApp = it.isSystemApp,
                        isManualOnly = false,
                    )
                }
            val manualRows =
                targetModeMap.keys
                    .filter { it !in installedMap }
                    .sorted()
                    .map { pkg ->
                        TargetListRow(
                            packageName = pkg,
                            label = pkg,
                            isSystemApp = false,
                            isManualOnly = true,
                        )
                    }
            manualRows + installedRows
        }

    val filteredRows =
        remember(combinedRows, targetModeMap, filter, searchQuery) {
            val q = searchQuery.trim().lowercase(Locale.ROOT)
            combinedRows.filter { row ->
                val matchesFilter =
                    when (filter) {
                        TargetFilter.ALL -> true
                        TargetFilter.USER -> !row.isSystemApp
                        TargetFilter.SYSTEM -> row.isSystemApp
                        TargetFilter.SELECTED -> row.packageName in targetModeMap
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
            TargetFilter.ALL to stringResource(R.string.targets_filter_all),
            TargetFilter.USER to stringResource(R.string.targets_filter_user),
            TargetFilter.SYSTEM to stringResource(R.string.targets_filter_system),
            TargetFilter.SELECTED to stringResource(R.string.targets_filter_selected),
        )

    val modeOptions =
        listOf(
            TargetMode.AUTO to stringResource(R.string.targets_mode_auto),
            TargetMode.LEAF to stringResource(R.string.targets_mode_leaf),
            TargetMode.GENERATE to stringResource(R.string.targets_mode_gen),
        )

    val canWrite = uiState.health.writable && !uiState.isBusy
    val manualBadge = stringResource(R.string.targets_manual_badge)

    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(top = contentPadding.calculateTopPadding()),
    ) {
        PullTitleHeader(
            title = stringResource(R.string.targets_title),
            caption = stringResource(R.string.targets_caption),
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
                placeholder = { Text(stringResource(R.string.targets_search_hint)) },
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
                enabled = canWrite,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.targets_add_package_cd),
                )
            }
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
            title = stringResource(R.string.targets_group_packages, filteredRows.size),
            contentPadding = PaddingValues(bottom = 150.dp),
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp)
                    .nestedScroll(headerState.nestedScrollConnection),
        ) {
            if (filteredRows.isEmpty()) {
                item(key = "empty_targets") {
                    SettingsItem(
                        title = stringResource(R.string.targets_empty_title),
                        description = stringResource(R.string.targets_empty_desc),
                        icon = Icons.Rounded.Android,
                        showChevron = false,
                    )
                }
            } else {
                items(filteredRows, key = { it.packageName }) { row ->
                    val currentMode = targetModeMap[row.packageName]
                    val isTargeted = currentMode != null
                    val appIcon by
                        produceState<ImageBitmap?>(
                            initialValue = iconCache.get(row.packageName),
                            key1 = row.packageName,
                        ) {
                            if (value == null && !row.isManualOnly) {
                                val loaded =
                                    withContext(Dispatchers.IO) {
                                        loadAppIconBitmap(context, row.packageName)
                                    }
                                if (loaded != null) {
                                    iconCache.put(row.packageName, loaded)
                                    value = loaded
                                }
                            }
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
                            description =
                                if (row.isManualOnly) {
                                    "${row.packageName} • $manualBadge"
                                } else {
                                    row.packageName
                                },
                            isChecked = isTargeted,
                            onCheckedChange = { checked ->
                                viewModel.setTargetEnabled(
                                    packageName = row.packageName,
                                    enabled = checked,
                                    mode = currentMode ?: TargetMode.AUTO,
                                )
                            },
                            enabled = canWrite,
                            icon = appIcon,
                            iconVector = if (appIcon == null) Icons.Rounded.Android else null,
                            packageName = row.packageName,
                            isSystemApp = row.isSystemApp,
                        )

                        AnimatedVisibility(visible = isTargeted) {
                            Box(
                                modifier =
                                    Modifier.padding(
                                        start = 16.dp,
                                        end = 16.dp,
                                        bottom = 12.dp,
                                    ),
                            ) {
                                SegmentedPicker(
                                    items = modeOptions,
                                    selectedItem = currentMode ?: TargetMode.AUTO,
                                    onItemSelected = { nextMode ->
                                        viewModel.setTargetMode(row.packageName, nextMode)
                                    },
                                    enabled = canWrite,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManualDialog) {
        ManualTargetDialog(
            onAddTarget = { pkg, mode ->
                showManualDialog = false
                viewModel.addManualTarget(pkg, mode)
            },
            onDismiss = { showManualDialog = false },
        )
    }
}

private fun loadAppIconBitmap(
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
