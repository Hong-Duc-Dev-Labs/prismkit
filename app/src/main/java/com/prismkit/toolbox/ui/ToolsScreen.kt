package com.prismkit.toolbox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AppSettingsAlt
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.R
import com.prismkit.toolbox.model.RemoteSyncStatus
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer

enum class ToolDestination {
    INTEGRITY,
    INTEGRITY_TARGETS,
    SPOOF,
    SPOOF_APPS,
    PAYLOAD,
    OVERLAY,
}

@Composable
fun ToolsScreen(
    contentPadding: PaddingValues,
    remoteSyncStatus: RemoteSyncStatus,
    overlayRunning: Boolean,
    onSelectTool: (ToolDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()

    val syncBadge =
        when {
            remoteSyncStatus.updateAvailable -> stringResource(R.string.tools_integrity_update_badge)
            remoteSyncStatus.remoteDateVersion != null -> remoteSyncStatus.remoteDateVersion
            remoteSyncStatus.localDateVersion.isNotBlank() -> remoteSyncStatus.localDateVersion
            remoteSyncStatus.configured -> stringResource(R.string.tools_notif_sync_configured_badge)
            else -> stringResource(R.string.tools_notif_sync_unconfigured_badge)
        }

    val syncDescription =
        when {
            remoteSyncStatus.updateAvailable && !remoteSyncStatus.remoteDateVersion.isNullOrBlank() ->
                stringResource(
                    R.string.tools_notif_sync_update_desc,
                    remoteSyncStatus.remoteDateVersion.orEmpty(),
                    remoteSyncStatus.localDateVersion.ifBlank { "—" },
                )

            remoteSyncStatus.localDateVersion.isNotBlank() ->
                stringResource(
                    R.string.tools_notif_sync_current_desc,
                    remoteSyncStatus.localDateVersion,
                )

            remoteSyncStatus.configured ->
                stringResource(R.string.tools_notif_sync_ready_desc)

            else ->
                stringResource(R.string.tools_notif_sync_unconfigured_desc)
        }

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
                title = stringResource(R.string.tools_title),
                caption = stringResource(R.string.tools_caption),
                state = headerState,
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.tools_group_system)) {
                SettingsItem(
                    title = stringResource(R.string.tools_integrity_title),
                    description = stringResource(R.string.tools_integrity_desc),
                    valueText =
                        if (remoteSyncStatus.updateAvailable) {
                            stringResource(R.string.tools_integrity_update_badge)
                        } else {
                            null
                        },
                    icon = Icons.Rounded.Shield,
                    onClick = { onSelectTool(ToolDestination.INTEGRITY) },
                )
                SettingsItem(
                    title = stringResource(R.string.tools_features_title),
                    description = stringResource(R.string.tools_features_desc),
                    icon = Icons.Rounded.Tune,
                    onClick = { onSelectTool(ToolDestination.SPOOF) },
                )
                SettingsItem(
                    title = stringResource(R.string.tools_spoofing_app_title),
                    description = stringResource(R.string.tools_spoofing_app_desc),
                    icon = Icons.Rounded.AppSettingsAlt,
                    onClick = { onSelectTool(ToolDestination.SPOOF_APPS) },
                )
                SettingsItem(
                    title = stringResource(R.string.tools_payload_title),
                    description = stringResource(R.string.tools_payload_desc),
                    icon = Icons.Rounded.Archive,
                    onClick = { onSelectTool(ToolDestination.PAYLOAD) },
                )
                SettingsItem(
                    title = stringResource(R.string.tools_overlay_title),
                    description = stringResource(R.string.tools_overlay_desc),
                    valueText =
                        if (overlayRunning) {
                            stringResource(R.string.tools_overlay_active_badge)
                        } else {
                            null
                        },
                    icon = Icons.Rounded.Speed,
                    onClick = { onSelectTool(ToolDestination.OVERLAY) },
                )
            }
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.tools_group_notifications)) {
                SettingsItem(
                    title = stringResource(R.string.tools_notif_sync_title),
                    description = syncDescription,
                    valueText = syncBadge,
                    icon = Icons.Rounded.NotificationsActive,
                    onClick = { onSelectTool(ToolDestination.INTEGRITY) },
                )
            }
        }
    }
}
