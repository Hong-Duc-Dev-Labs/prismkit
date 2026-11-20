package com.prismkit.toolbox.feature.spoof

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.ui.components.PullTitleHeader
import com.prismkit.toolbox.ui.components.rememberPullTitleHeaderState
import com.prismkit.toolbox.ui.core.cards.SettingsItem
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer

@Composable
fun SpoofPlaceholderScreen(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    val headerState = rememberPullTitleHeaderState()
    val listState = rememberLazyListState()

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
                title = stringResource(R.string.spoof_title),
                caption = stringResource(R.string.spoof_caption),
                state = headerState,
            )
        }
        item {
            RoundedCardContainer(title = stringResource(R.string.spoof_group_status)) {
                SettingsItem(
                    title = stringResource(R.string.spoof_placeholder_title),
                    description = stringResource(R.string.spoof_placeholder_desc),
                    valueText = stringResource(R.string.spoof_placeholder_badge),
                    icon = Icons.Rounded.Tune,
                    showChevron = false,
                )
            }
        }
    }
}
