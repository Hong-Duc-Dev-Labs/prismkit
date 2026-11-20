package com.prismkit.toolbox.ui.components

import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import java.util.Locale
import com.prismkit.toolbox.core.ui.R
import com.prismkit.toolbox.ui.core.containers.RoundedCardContainer
import com.prismkit.toolbox.ui.theme.ExpressiveRadius
import com.prismkit.toolbox.utils.ColorUtil
import com.prismkit.toolbox.utils.HapticUtil

/**
 * UI state backing [DeviceHeroCard] so Phase 2+ diagnostics can supply live privilege and avatar metadata.
 */
data class DeviceHeroUiState(
    val modelName: String,
    val deviceSubtitle: String,
    val androidVersion: String,
    val securityPatch: String,
    val storageInfo: String,
    val privilegeBadge: String,
    val avatarUri: String? = null,
    val avatarCacheKey: Long = 0L,
)

@Composable
fun rememberDefaultDeviceHeroState(
    privilegeBadge: String = stringResource(R.string.device_privilege_standard),
    avatarUri: String? = null,
): DeviceHeroUiState {
    val storageUnavailable = stringResource(R.string.device_storage_unavailable)
    return remember(privilegeBadge, avatarUri, storageUnavailable) {
        val model = Build.MODEL
        val brand = Build.BRAND.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
        val modelName = if (model.contains(brand, ignoreCase = true)) model else "$brand $model"
        val deviceSubtitle = "${Build.DEVICE} • ${Build.HARDWARE}"
        val androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val securityPatch = Build.VERSION.SECURITY_PATCH.ifBlank { storageUnavailable }
        val storageInfo =
            try {
                val stat = StatFs(Environment.getDataDirectory().path)
                val totalGb = stat.totalBytes / (1024L * 1024L * 1024L)
                val freeGb = stat.availableBytes / (1024L * 1024L * 1024L)
                val usedGb = (totalGb - freeGb).coerceAtLeast(0L)
                "$usedGb GB / $totalGb GB"
            } catch (_: Exception) {
                storageUnavailable
            }

        DeviceHeroUiState(
            modelName = modelName,
            deviceSubtitle = deviceSubtitle,
            androidVersion = androidVersion,
            securityPatch = securityPatch,
            storageInfo = storageInfo,
            privilegeBadge = privilegeBadge,
            avatarUri = avatarUri,
        )
    }
}

@Composable
fun DeviceHeroCard(
    state: DeviceHeroUiState = rememberDefaultDeviceHeroState(),
    modifier: Modifier = Modifier,
    onCopySpec: ((label: String, value: String) -> Unit)? = null,
    onAvatarClick: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val modelLabel = stringResource(R.string.device_spec_model)
    val osLabel = stringResource(R.string.device_spec_os)
    val storageLabel = stringResource(R.string.device_spec_storage)
    val securityPatchLabel = stringResource(R.string.device_spec_security_patch)

    fun copyClick(
        label: String,
        value: String,
    ): (() -> Unit)? =
        onCopySpec?.let { callback ->
            {
                HapticUtil.performVirtualKeyHaptic(view)
                callback(label, value)
            }
        }

    RoundedCardContainer(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = ExpressiveRadius.Card,
        spacing = 2.dp,
    ) {
        DeviceBannerRow(
            state = state,
            onCopyBanner = copyClick(modelLabel, "${state.modelName} (${state.deviceSubtitle})"),
            onAvatarClick =
                onAvatarClick?.let { callback ->
                    {
                        HapticUtil.performVirtualKeyHaptic(view)
                        callback()
                    }
                },
        )

        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            SpecTile(
                label = osLabel,
                value = state.androidVersion,
                icon = Icons.Rounded.Android,
                colorKey = "Android",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = copyClick(osLabel, state.androidVersion),
            )
            SpecTile(
                label = storageLabel,
                value = state.storageInfo,
                icon = Icons.Rounded.SdStorage,
                colorKey = "Storage",
                modifier = Modifier.weight(1f).fillMaxHeight(),
                onClick = copyClick(storageLabel, state.storageInfo),
            )
        }

        SpecTile(
            label = securityPatchLabel,
            value = state.securityPatch,
            icon = Icons.Rounded.Security,
            colorKey = "SecurityPatch",
            modifier = Modifier.fillMaxWidth(),
            onClick = copyClick(securityPatchLabel, state.securityPatch),
        )
    }
}

@Composable
private fun DeviceBannerRow(
    state: DeviceHeroUiState,
    onCopyBanner: (() -> Unit)?,
    onAvatarClick: (() -> Unit)?,
) {
    val context = LocalContext.current

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.surfaceBright)
                .then(if (onCopyBanner != null) Modifier.clickable(onClick = onCopyBanner) else Modifier)
                .padding(20.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(ColorUtil.getPastelColorFor("Device"))
                        .then(if (onAvatarClick != null) Modifier.clickable(onClick = onAvatarClick) else Modifier),
                contentAlignment = Alignment.Center,
            ) {
                if (!state.avatarUri.isNullOrBlank()) {
                    AsyncImage(
                        model =
                            ImageRequest
                                .Builder(context)
                                .data(state.avatarUri)
                                .memoryCacheKey("${state.avatarUri}_${state.avatarCacheKey}")
                                .diskCacheKey("${state.avatarUri}_${state.avatarCacheKey}")
                                .crossfade(true)
                                .build(),
                        contentDescription = stringResource(R.string.cd_change_avatar),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(52.dp).clip(CircleShape),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PhoneAndroid,
                        contentDescription = if (onAvatarClick != null) stringResource(R.string.cd_change_avatar) else null,
                        tint = ColorUtil.getVibrantColorFor("Device"),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            Spacer(Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.modelName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = state.deviceSubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.width(8.dp))

            Box(
                modifier =
                    Modifier
                        .clip(RoundedCornerShape(ExpressiveRadius.Pill))
                        .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = state.privilegeBadge,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun SpecTile(
    label: String,
    value: String,
    icon: ImageVector,
    colorKey: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    Column(
        modifier =
            modifier
                .clip(MaterialTheme.shapes.extraSmall)
                .background(MaterialTheme.colorScheme.surfaceBright)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(ColorUtil.getPastelColorFor(colorKey)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ColorUtil.getVibrantColorFor(colorKey),
                modifier = Modifier.size(20.dp),
            )
        }
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
