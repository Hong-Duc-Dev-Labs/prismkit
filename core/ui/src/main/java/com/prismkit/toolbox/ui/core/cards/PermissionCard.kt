package com.prismkit.toolbox.ui.core.cards

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.core.ui.R
import com.prismkit.toolbox.utils.HapticUtil

/**
 * Ported from sameerasw/essentials `ui/core/cards/PermissionCard.kt`.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PermissionCard(
    icon: ImageVector,
    title: String,
    dependentFeatures: List<String>,
    isGranted: Boolean,
    onActionClick: () -> Unit,
    modifier: Modifier = Modifier,
    actionLabel: String = stringResource(R.string.permission_action_grant),
    secondaryActionLabel: String? = null,
    onSecondaryActionClick: (() -> Unit)? = null,
    shizukuActionLabel: String? = null,
    shizukuActionEnabled: Boolean = false,
    onShizukuActionClick: (() -> Unit)? = null,
    instructions: String? = null,
    description: String? = null,
) {
    val grantedGreen = Color(0xFF4CAF50)
    val view = LocalView.current

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraSmall,
        colors =
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceBright,
            ),
    ) {
        Column(
            modifier = Modifier.padding(bottom = 12.dp, start = 4.dp, end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ListItem(
                modifier = Modifier.fillMaxWidth(),
                colors =
                    ListItemDefaults.colors(
                        containerColor = Color.Transparent,
                    ),
                leadingContent = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (isGranted) grantedGreen else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp),
                    )
                },
                headlineContent = {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                },
                supportingContent =
                    if (!description.isNullOrBlank() || dependentFeatures.isNotEmpty()) {
                        {
                            Column {
                                if (!description.isNullOrBlank()) {
                                    Text(
                                        text = description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (dependentFeatures.isNotEmpty()) {
                                    if (!description.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                    }
                                    Text(
                                        text = stringResource(R.string.permission_required_for),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    dependentFeatures.forEach { feature ->
                                        Text(
                                            text = "• $feature",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        null
                    },
            )

            Box(modifier = Modifier.padding(horizontal = 12.dp)) {
                if (isGranted) {
                    if (secondaryActionLabel != null && onSecondaryActionClick != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    HapticUtil.performVirtualKeyHaptic(view)
                                    onActionClick()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(actionLabel)
                            }

                            Button(
                                onClick = {
                                    HapticUtil.performVirtualKeyHaptic(view)
                                    onSecondaryActionClick()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(secondaryActionLabel)
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                HapticUtil.performVirtualKeyHaptic(view)
                                onActionClick()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(actionLabel)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (!instructions.isNullOrBlank()) {
                            Text(
                                text = instructions,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }

                        if (secondaryActionLabel != null && onSecondaryActionClick != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        HapticUtil.performVirtualKeyHaptic(view)
                                        onActionClick()
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(actionLabel)
                                }

                                Button(
                                    onClick = {
                                        HapticUtil.performVirtualKeyHaptic(view)
                                        onSecondaryActionClick()
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(secondaryActionLabel)
                                }
                            }
                        } else {
                            Button(
                                onClick = {
                                    HapticUtil.performVirtualKeyHaptic(view)
                                    onActionClick()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(actionLabel)
                            }
                        }

                        if (shizukuActionLabel != null && onShizukuActionClick != null) {
                            Button(
                                onClick = {
                                    HapticUtil.performVirtualKeyHaptic(view)
                                    onShizukuActionClick()
                                },
                                enabled = shizukuActionEnabled,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(shizukuActionLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}
