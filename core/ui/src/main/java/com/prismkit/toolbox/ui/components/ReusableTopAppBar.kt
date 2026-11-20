package com.prismkit.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.core.ui.R
import com.prismkit.toolbox.ui.core.cards.FeatureTagIcon
import com.prismkit.toolbox.utils.HapticUtil

/**
 * Ported from sameerasw/essentials `ui/components/ReusableTopAppBar.kt`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReusableTopAppBar(
    title: String,
    hasBack: Boolean = false,
    hasSettings: Boolean = false,
    onBackClick: (() -> Unit)? = null,
    onSettingsClick: (() -> Unit)? = null,
    onHelpClick: (() -> Unit)? = null,
    hasHelp: Boolean = false,
    helpIcon: ImageVector = Icons.AutoMirrored.Rounded.HelpOutline,
    backIcon: ImageVector = Icons.AutoMirrored.Rounded.ArrowBack,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    subtitle: String? = null,
    isBeta: Boolean = false,
    isSmall: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    hasHelpBadge: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val view = LocalView.current

    val titleContent: @Composable () -> Unit = {
        if (subtitle != null) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isBeta) {
                        FeatureTagIcon(
                            icon = Icons.Rounded.Science,
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            contentDescription = stringResource(R.string.tag_beta),
                        )
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isBeta) {
                    FeatureTagIcon(
                        icon = Icons.Rounded.Science,
                        containerColor = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.primary,
                        contentDescription = stringResource(R.string.tag_beta),
                    )
                }
            }
        }
    }

    val navigationIconContent: @Composable () -> Unit = {
        if (hasBack) {
            IconButton(
                onClick = {
                    HapticUtil.performVirtualKeyHaptic(view)
                    onBackClick?.invoke()
                },
                colors =
                    IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceBright,
                    ),
            ) {
                Icon(
                    imageVector = backIcon,
                    contentDescription = stringResource(R.string.cd_back),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }

    val actionsContent: @Composable RowScope.() -> Unit = {
        actions()

        if (hasHelp) {
            IconButton(
                onClick = {
                    HapticUtil.performVirtualKeyHaptic(view)
                    onHelpClick?.invoke()
                },
                colors =
                    IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceBright,
                    ),
            ) {
                Box {
                    Icon(
                        imageVector = helpIcon,
                        contentDescription = stringResource(R.string.cd_help),
                        modifier = Modifier.size(24.dp),
                    )
                    if (hasHelpBadge) {
                        Box(
                            modifier =
                                Modifier
                                    .size(10.dp)
                                    .align(Alignment.TopEnd)
                                    .background(Color.Red, CircleShape),
                        )
                    }
                }
            }
        }

        if (hasHelp && hasSettings) {
            Spacer(modifier = Modifier.width(8.dp))
        }

        if (hasSettings) {
            IconButton(
                onClick = {
                    HapticUtil.performVirtualKeyHaptic(view)
                    onSettingsClick?.invoke()
                },
                colors =
                    IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceBright,
                    ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.cd_settings),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }

    if (isSmall) {
        TopAppBar(
            colors =
                TopAppBarDefaults.topAppBarColors(
                    containerColor = containerColor,
                ),
            modifier = Modifier.padding(horizontal = 8.dp),
            title = titleContent,
            navigationIcon = navigationIconContent,
            actions = actionsContent,
            scrollBehavior = scrollBehavior,
        )
    } else {
        LargeFlexibleTopAppBar(
            colors =
                TopAppBarDefaults.topAppBarColors(
                    containerColor = containerColor,
                ),
            modifier = Modifier.padding(horizontal = 8.dp),
            expandedHeight = if (subtitle != null) 152.dp else 120.dp,
            collapsedHeight = TopAppBarDefaults.LargeAppBarCollapsedHeight,
            title = titleContent,
            navigationIcon = navigationIconContent,
            actions = actionsContent,
            scrollBehavior = scrollBehavior,
        )
    }
}
