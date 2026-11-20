package com.prismkit.toolbox.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.ui.components.DeviceHeroCard
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberDefaultDeviceHeroState
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer

@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onCopySpec: ((label: String, value: String) -> Unit)? = null,
    onOpenTools: (() -> Unit)? = null,
) {
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()
    val heroState = rememberDefaultDeviceHeroState()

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
            )
        }

        item {
            RoundedCardContainer(title = stringResource(R.string.home_group_diagnostics)) {
                SettingsItem(
                    title = stringResource(R.string.home_attestation_title),
                    description = stringResource(R.string.home_attestation_desc),
                    valueText = stringResource(R.string.home_attestation_badge),
                    icon = Icons.Rounded.VerifiedUser,
                    showChevron = false,
                )

                SettingsItem(
                    title = stringResource(R.string.home_modules_title),
                    description = stringResource(R.string.home_modules_desc),
                    valueText = stringResource(R.string.home_open_tools_action),
                    icon = Icons.Rounded.Build,
                    onClick = onOpenTools,
                )
            }
        }
    }
}
