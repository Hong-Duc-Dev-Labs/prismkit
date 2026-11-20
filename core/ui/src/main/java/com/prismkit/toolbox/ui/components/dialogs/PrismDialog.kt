package com.prismkit.toolbox.ui.components.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.prismkit.toolbox.core.ui.R
import com.prismkit.toolbox.utils.ColorUtil
import com.prismkit.toolbox.utils.HapticUtil

/**
 * Material 3 Expressive alert / confirmation dialog wrapper styled to match sameerasw/essentials.
 */
@Composable
fun PrismDialog(
    title: String,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    text: String? = null,
    confirmLabel: String = stringResource(R.string.action_confirm),
    dismissLabel: String? = stringResource(R.string.action_cancel),
    isDestructive: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
    val view = LocalView.current

    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon =
            icon?.let { vector ->
                {
                    Box(
                        modifier =
                            Modifier
                                .size(48.dp)
                                .background(
                                    color =
                                        if (isDestructive) {
                                            MaterialTheme.colorScheme.errorContainer
                                        } else {
                                            ColorUtil.getPastelColorFor(title)
                                        },
                                    shape = CircleShape,
                                ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = vector,
                            contentDescription = null,
                            tint =
                                if (isDestructive) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    ColorUtil.getVibrantColorFor(title)
                                },
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text =
            when {
                content != null -> content
                text != null -> {
                    {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> null
            },
        confirmButton = {
            Button(
                onClick = {
                    HapticUtil.performVirtualKeyHaptic(view)
                    onConfirm()
                },
                colors =
                    if (isDestructive) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton =
            dismissLabel?.let { label ->
                {
                    TextButton(
                        onClick = {
                            HapticUtil.performVirtualKeyHaptic(view)
                            onDismissRequest()
                        },
                    ) {
                        Text(label)
                    }
                }
            },
    )
}
